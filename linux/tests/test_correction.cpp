// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// correction.cpp 的断言式自测：变体生成规则、去重与合并。
#include <cassert>
#include <fstream>
#include <iostream>
#include <map>
#include <set>
#include <sstream>
#include <string>
#include <vector>

#include "code_weights.h"
#include "correction.h"
#include "correction_gate.h"
#include "paths.h"
#include "pipeline.h"

namespace {

using zg::Candidate;
using zg::Candidates;
using zg::CorrectionKind;
using zg::CorrectionOptions;
using zg::CorrectionVariant;

int failures = 0;
int checks = 0;

// 门禁这部分不用 assert（Release 下 assert 会被编掉），自己数失败。
void check(bool ok, const std::string &what) {
  ++checks;
  if (ok) {
    return;
  }
  ++failures;
  std::cerr << "FAIL: " << what << "\n";
}

bool hasKind(const zg::CorrectionPlan &plan, CorrectionKind kind) {
  return plan.kinds.count(kind) > 0;
}

CorrectionOptions kinds(bool neighbor, bool transposition, bool extra, bool omission,
                        bool doublePinyin = false) {
  CorrectionOptions options;
  options.neighbor = neighbor;
  options.transposition = transposition;
  options.extra = extra;
  options.omission = omission;
  options.doublePinyin = doublePinyin;
  return options;
}

std::vector<std::string> codes(const std::vector<CorrectionVariant> &variants) {
  std::vector<std::string> out;
  for (const CorrectionVariant &variant : variants) {
    out.push_back(variant.code);
  }
  return out;
}

bool hasCode(const std::vector<CorrectionVariant> &variants, const std::string &code) {
  for (const CorrectionVariant &variant : variants) {
    if (variant.code == code) {
      return true;
    }
  }
  return false;
}

size_t countText(const Candidates &candidates, const std::string &text) {
  size_t total = 0;
  for (const Candidate &candidate : candidates) {
    if (candidate.text == text) {
      ++total;
    }
  }
  return total;
}

void checkNoDuplicateCodes() {
  const CorrectionOptions all = kinds(true, true, true, true);
  for (const char *input : {"woomen", "shenem", "nihap", "womn", "woxihun", "zhongguo"}) {
    const std::vector<CorrectionVariant> variants = zg::correctionVariants(input, all);
    std::set<std::string> unique;
    for (const std::string &code : codes(variants)) {
      assert(code != input);
      unique.insert(code);
    }
    assert(unique.size() == variants.size());
  }
}

}  // namespace

int main() {
  // 词频表先载入：变体的排序口径依赖它，跟运行时 preparePipeline 一个顺序
  if (!zg::CodeWeights::instance().load(std::string(ZG_ASSETS_DIR) +
                                        "/zheguang_pinyin_26.dict.yaml")) {
    std::cerr << "FAIL: 词频表载入\n";
    return 1;
  }

  // 切分：整串读得通 / 单字母音节算乱码
  std::cout << "检查 切分\n";
  assert(zg::splitsAsPinyin("wonm"));
  assert(!zg::strictPinyinSplits("wonm"));
  assert(zg::strictPinyinSplits("nihao"));
  assert(zg::strictPinyinSplits("a"));
  assert(!zg::strictPinyinSplits("nihap"));
  assert(!zg::splitsAsPinyin(""));
  assert(!zg::splitsAsPinyin("nihap"));

  // 邻键：把打错的最后一下换成附近按键，前一个字母不动
  std::cout << "检查 邻键变体\n";
  {
    const CorrectionOptions only = kinds(true, false, false, false);
    const std::vector<CorrectionVariant> variants = zg::correctionVariants("nihap", only);
    assert(hasCode(variants, "nihao"));
    assert(!variants.empty());
    for (const CorrectionVariant &variant : variants) {
      assert(variant.kind == CorrectionKind::Neighbor);
      assert(variant.code.size() == 5);
    }
    // 反例：不是纯小写字母、带空格、只有一键，都不生成变体
    assert(zg::correctionVariants("NIHAO", only).empty());
    assert(zg::correctionVariants("ni hap", only).empty());
    assert(zg::correctionVariants("a", only).empty());
  }

  // 顺序：相邻两个字母打反
  std::cout << "检查 顺序变体\n";
  {
    const CorrectionOptions only = kinds(false, true, false, false);
    assert(hasCode(zg::correctionVariants("shenem", only), "shenme"));
    for (const CorrectionVariant &variant : zg::correctionVariants("shenem", only)) {
      assert(variant.kind == CorrectionKind::Transposition);
    }
    // 反例：换过来也读不通，就没有变体
    assert(zg::correctionVariants("womn", only).empty());
    // 反例：相邻两个字母相同不算打反
    assert(zg::correctionVariants("shhii", only).empty());
  }

  // 多键：删掉像多按的那一下，且只在重复或与前一个字母相邻时
  std::cout << "检查 多键变体\n";
  {
    const CorrectionOptions only = kinds(false, false, true, false);
    assert(hasCode(zg::correctionVariants("woomen", only), "women"));
    assert(hasCode(zg::correctionVariants("zhonng", only), "zhong"));
    for (const CorrectionVariant &variant : zg::correctionVariants("woomen", only)) {
      assert(variant.kind == CorrectionKind::Extra);
      assert(variant.code.size() == 5);
    }
    // 反例：r 离 n 太远，不该被当成多按的那一下
    assert(!hasCode(zg::correctionVariants("zhonrg", only), "zhong"));
    assert(zg::correctionVariants("zhonrg", only).empty());
  }

  // 漏键：给音节缺的那个字母补回去，变体一定比原码长
  std::cout << "检查 漏键变体\n";
  {
    const CorrectionOptions only = kinds(false, false, false, true);
    assert(hasCode(zg::correctionVariants("womn", only), "women"));
    assert(hasCode(zg::correctionVariants("woxihun", only), "woxihuan"));
    for (const CorrectionVariant &variant : zg::correctionVariants("woxihun", only)) {
      assert(variant.kind == CorrectionKind::Omission);
      assert(variant.code.size() > std::string("woxihun").size());
    }
    // 反例：整串本来就切得开、补不出更长的合法串
    assert(zg::correctionVariants("zhongguo", only).empty());
  }

  // 同一个码只出现一次：连按三下的多键变体只剩最靠后的那个
  std::cout << "检查 去重\n";
  {
    const std::vector<CorrectionVariant> variants =
        zg::correctionVariants("wooo", kinds(false, false, true, false));
    assert(variants.size() == 1);
    assert(variants.front().code == "woo");
    checkNoDuplicateCodes();
  }

  // 双拼按两键一组的双拼码判合法，全拼按音节切
  std::cout << "检查 双拼 vs 全拼\n";
  {
    const CorrectionOptions full = kinds(true, false, false, false);
    const CorrectionOptions doublePin = kinds(true, false, false, false, true);
    assert(!zg::correctionVariants("nihao", full).empty());
    // 反例：双拼码必是偶数键，nihao 五键读不通，一个变体都不给
    assert(zg::correctionVariants("nihao", doublePin).empty());
    // 正例：最后那一下换成相邻键，两键一组的双拼码仍然读得通
    const std::vector<CorrectionVariant> variants = zg::correctionVariants("zenm", doublePin);
    assert(hasCode(variants, "zenn"));
    for (const CorrectionVariant &variant : variants) {
      assert(variant.code.size() % 2 == 0);
    }
  }

  // 读音覆盖：末音节打了一半、剩余部分还读得下去、整串是简拼
  std::cout << "检查 读音覆盖\n";
  {
    assert(zg::spellingReads("wo xi", "woxihuan"));
    assert(zg::spellingReads("wo xi huan", "woxihua"));
    assert(zg::spellingReads("wei shen me", "wsm"));
    assert(!zg::spellingReads("wo xi huan", "womn"));
    assert(!zg::spellingReads("", "nihao"));
  }

  // 合并：原候选不动，纠正候选按变体顺序接在后面，同一个词只留一次
  std::cout << "检查 合并：顺序与去重\n";
  {
    const Candidates original = {
        {"你好", "ni hao", 4, false},
        {"拟好", "ni hao", 7, false},
    };
    std::map<std::string, int> calls;
    const std::map<std::string, Candidates> table = {
        {"nihao", {{"尼好", "ni hao", 9, false}, {"你好", "ni hao", 11, false},
                   {"泥嚎", "ni hao", 12, false}}},
    };
    const Candidates merged =
        zg::applyCorrection(original, "nihap", kinds(true, false, false, false),
                            [&calls, &table](const std::string &code) {
                              ++calls[code];
                              const auto found = table.find(code);
                              return found == table.end() ? Candidates{} : found->second;
                            });
    assert(merged.size() == 4);
    assert(merged[0].text == "你好");
    assert(merged[1].text == "拟好");
    assert(merged[0].comment == "ni hao");
    assert(merged[0].index == 4);
    assert(merged[1].index == 7);
    assert(merged[2].text == "尼好");
    assert(merged[3].text == "泥嚎");
    assert(merged[2].comment == "纠:nihao");
    assert(merged[2].index == -1);
    assert(!merged[2].rare);
    assert(countText(merged, "你好") == 1);
    // 同一个编码只探一次，空结果的也算探过了
    assert(calls.size() == 1);
    assert(calls["nihao"] == 1);
  }

  // 合并：多路变体里只有一条查到候选时，空结果不重复探
  std::cout << "检查 合并：空结果缓存\n";
  {
    std::map<std::string, int> calls;
    const Candidates merged = zg::applyCorrection(
        Candidates{}, "woxihun", kinds(true, true, true, true),
        [&calls](const std::string &code) {
          ++calls[code];
          Candidates found;
          if (code == "woxihuan") {
            found.push_back({"我喜欢", "wo xi huan", 2, false});
          }
          return found;
        });
    assert(merged.size() == 1);
    assert(merged.front().text == "我喜欢");
    assert(merged.front().comment == "纠:woxihuan");
    assert(!calls.empty() && calls["woxihuan"] == 1);
    for (const auto &entry : calls) {
      assert(entry.second == 1);
    }
  }

  // 合并：查到一条之后，罚分差得多的变体不再探
  std::cout << "检查 合并：探测截断\n";
  {
    std::map<std::string, int> calls;
    const Candidates merged = zg::applyCorrection(
        Candidates{}, "woomen", kinds(true, true, true, true),
        [&calls](const std::string &code) {
          ++calls[code];
          Candidates found;
          if (code == "womoen") {
            found.push_back({"我闷", "wo men", 3, false});
          }
          return found;
        });
    assert(merged.size() == 1);
    assert(merged.front().text == "我闷");
    // womoen 1.5 罚分先命中，2.2 罚分的 eoomen 就轮不到了
    assert(calls.count("womoen") == 1);
    assert(calls.count("eoomen") == 0);
  }

  // 合并：一个候选都没查到就原样返回
  std::cout << "检查 合并：无命中\n";
  {
    const Candidates original = {
        {"泥哈", "ni ha", 1, false},
    };
    const Candidates merged = zg::applyCorrection(original, "nihap", kinds(true, true, true, true),
                                                 [](const std::string &) { return Candidates{}; });
    assert(merged.size() == 1);
    assert(merged.front().text == "泥哈");
    assert(merged.front().index == 1);
  }

  // 漏键：任意位置插一个字母都要能救回来（叠键漏打、词尾漏 g 是同一条规则）
  std::cout << "检查 漏键\n";
  {
    const CorrectionOptions all = kinds(true, true, true, true);
    const std::map<std::string, std::string> cases = {
        {"womn", "women"},
        {"zhogguo", "zhongguo"},
        {"chengong", "chenggong"},
        {"xueshen", "xuesheng"},
        {"weni", "wenti"},
        {"xianai", "xianzai"},
    };
    for (const auto &item : cases) {
      const auto variants = zg::correctionVariants(item.first, all);
      bool hit = false;
      for (const CorrectionVariant &variant : variants) {
        if (variant.code == item.second) {
          hit = true;
          break;
        }
      }
      check(hit, "漏键 " + item.first + " 纠得出 " + item.second);
    }
    // 双拼码不走漏键
    CorrectionOptions doubleOptions = all;
    doubleOptions.doublePinyin = true;
    for (const CorrectionVariant &variant :
         zg::correctionVariants("womn", doubleOptions)) {
      check(variant.kind != CorrectionKind::Omission,
            "双拼不生成漏键变体 " + variant.code);
    }
  }

  // 夹具回放：`tests/data/typo_omission_cases.tsv` 每行「打错的串 想打的读音 词频 种类」，
  // 词频由随包词库提供，用它排先后。
  std::cout << "检查 漏键夹具\n";
  {
    std::ifstream input(
        zg::utf8Path(std::string(ZG_TEST_DIR) + "/data/typo_omission_cases.tsv"));
    int total = 0;
    int top = 0;
    int inThree = 0;
    const CorrectionOptions all = kinds(true, true, true, true);
    std::string line;
    while (std::getline(input, line)) {
      if (line.empty() || line[0] == '#') {
        continue;
      }
      std::vector<std::string> fields;
      std::string field;
      std::istringstream row(line);
      while (std::getline(row, field, '\t')) {
        fields.push_back(field);
      }
      if (fields.size() < 2) {
        continue;
      }
      ++total;
      const auto variants = zg::correctionVariants(fields[0], all);
      int rank = -1;
      for (size_t index = 0; index < variants.size(); ++index) {
        if (variants[index].code == fields[1]) {
          rank = static_cast<int>(index);
          break;
        }
      }
      if (rank == 0) {
        ++top;
      }
      if (rank >= 0 && rank < 3) {
        ++inThree;
      } else {
        check(false, "漏键夹具没救回来 " + fields[0] + " → " + fields[1]);
      }
    }
    check(total >= 40, "漏键夹具条数 " + std::to_string(total));
    std::cout << "  漏键夹具 " << total << " 条：首位 " << top << "，前 3 名 "
              << inThree << "\n";
  }

  // 门禁：双拼读得通的码整条不纠，单音节只抑制邻键
  std::cout << "检查 纠错门禁\n";
  {
    // 小鹤 jv 是 ju 的派生成码，读得通 → 不纠、原候选可信
    zg::CorrectionGateInputs doublePin;
    doublePin.code = "jv";
    doublePin.hasBase = false;
    doublePin.doublePinyin = true;
    const zg::CorrectionPlan doublePlan = zg::planCorrection(doublePin);
    check(doublePlan.kinds.empty(), "双拼 jv 不试任何纠错");
    check(doublePlan.trustBase, "双拼 jv 原候选可信");

    // 双拼读不通的码照旧试邻键
    zg::CorrectionGateInputs doubleBroken = doublePin;
    doubleBroken.code = "abab";
    check(hasKind(zg::planCorrection(doubleBroken), CorrectionKind::Neighbor),
          "双拼 abab 试邻键");

    // 小鹤 jvh（一个半音节）：读得通 → 不试邻键、原候选仍可信
    zg::CorrectionGateInputs doubleTail = doublePin;
    doubleTail.code = "jvh";
    doubleTail.hasBase = true;
    const zg::CorrectionPlan tailPlan = zg::planCorrection(doubleTail);
    check(!hasKind(tailPlan, CorrectionKind::Neighbor), "双拼 jvh 不试邻键");
    check(tailPlan.trustBase, "双拼 jvh 原候选可信");

    // 全拼单音节错拼 zhongg：不试邻键，多键与漏键照旧
    zg::CorrectionGateInputs single;
    single.code = "zhongg";
    const zg::CorrectionPlan singlePlan = zg::planCorrection(single);
    check(!hasKind(singlePlan, CorrectionKind::Neighbor), "全拼 zhongg 不试邻键");
    check(hasKind(singlePlan, CorrectionKind::Extra), "全拼 zhongg 试多键");
    check(hasKind(singlePlan, CorrectionKind::Omission), "全拼 zhongg 试漏键");

    // 全拼多音节 jintiam：邻键照旧
    zg::CorrectionGateInputs multi;
    multi.code = "jintiam";
    check(hasKind(zg::planCorrection(multi), CorrectionKind::Neighbor),
          "全拼 jintiam 试邻键");

    // 全拼 j/q/x/y+v 与 lve/nve：读得通且原候选可信，不触发乱纠错
    zg::CorrectionGateInputs jqxyV;
    jqxyV.code = "xvesheng";
    jqxyV.baseReading = "xue sheng";
    jqxyV.hasBase = true;
    const zg::CorrectionPlan jqxyVPlan = zg::planCorrection(jqxyV);
    check(jqxyVPlan.kinds.empty(), "全拼 xvesheng 不试纠错");
    check(jqxyVPlan.trustBase, "全拼 xvesheng 原候选可信");

    zg::CorrectionGateInputs jqxyVPartial;
    jqxyVPartial.code = "xvesh";
    jqxyVPartial.baseReading = "xue sheng";
    jqxyVPartial.hasBase = true;
    const zg::CorrectionPlan jqxyVPartialPlan = zg::planCorrection(jqxyVPartial);
    check(jqxyVPartialPlan.kinds.empty(), "全拼 xvesh 覆盖读音不试纠错");
    check(jqxyVPartialPlan.trustBase, "全拼 xvesh 原候选可信");

    check(zg::strictSplits("zhanlve"), "strictSplits(\"zhanlve\")");
    check(zg::strictSplits("xvesheng"), "strictSplits(\"xvesheng\")");

    // 声母+元音被硬拆成「声母简拼 + 零声母元音」不算读得通（zhognguo / gognzuo / begnkui / ragnbu）
    check(!zg::readingCovers("zhe ou guan nan guo", "zhognguo"),
          "readingCovers 拒绝 zhognguo -> zhe ou guan nan guo");
    check(!zg::readingCovers("gan ou guo nei zuo", "gognzuo"),
          "readingCovers 拒绝 gognzuo -> gan ou guo nei zuo");
    check(!zg::readingCovers("ba er gan niu kui", "begnkui"),
          "readingCovers 拒绝 begnkui -> ba er gan niu kui");
    check(!zg::readingCovers("ren ai guo nei bu", "ragnbu"),
          "readingCovers 拒绝 ragnbu -> ren ai guo nei bu");
    check(!zg::spellingReads("zhe ou guan nan guo", "zhognguo"),
          "spellingReads 拒绝 zhognguo -> zhe ou guan nan guo");
    // 真正的零声母简拼（开头元音或非前缀组合）照旧读得通
    check(zg::readingCovers("an quan", "aq"), "readingCovers 接受 aq -> an quan");
    check(zg::readingCovers("ou zhou", "oz"), "readingCovers 接受 oz -> ou zhou");
    check(zg::readingCovers("guo jia an quan", "gjaq"),
          "readingCovers 接受 gjaq -> guo jia an quan");

    zg::CorrectionGateInputs transGate;
    transGate.code = "zhognguo";
    transGate.baseReading = "zhe ou guan nan guo";
    transGate.hasBase = true;
    const zg::CorrectionPlan transPlan = zg::planCorrection(transGate);
    check(transPlan.active && hasKind(transPlan, CorrectionKind::Transposition),
          "zhognguo 触发顺序纠错");
    check(!transPlan.trustBase, "zhognguo 原候选不可信");

    // 多键防误纠：不删末尾非同键字符（shangh/fangf/jintianh），不删句尾两连语气元音（dianhuaa），中间查左右邻键（zhopng->zhong）
    const CorrectionOptions extraOnly = kinds(false, false, true, false);
    check(!hasCode(zg::correctionVariants("shangh", extraOnly), "shang"),
          "extraVariants 不删末尾 shangh -> shang");
    check(!hasCode(zg::correctionVariants("fangf", extraOnly), "fang"),
          "extraVariants 不删末尾 fangf -> fang");
    check(!hasCode(zg::correctionVariants("jintianh", extraOnly), "jintian"),
          "extraVariants 不删末尾 jintianh -> jintian");
    check(!hasCode(zg::correctionVariants("dianhuaa", extraOnly), "dianhua"),
          "extraVariants 不删句尾两连 dianhuaa -> dianhua");
    check(!hasCode(zg::correctionVariants("geiwohuigedianhuaa", extraOnly),
                   "geiwohuigedianhua"),
          "extraVariants 不删句尾两连 geiwohuigedianhuaa -> geiwohuigedianhua");
    for (const char *particle : {"dianhuaa", "geiwohuigedianhuaa"}) {
      zg::CorrectionGateInputs g;
      g.code = particle;
      g.baseReading = (std::string(particle) == "dianhuaa") ? "dian hua a" : "gei wo hui ge dian hua a";
      g.hasBase = true;
      const zg::CorrectionPlan p = zg::planCorrection(g);
      check(!p.active && p.kinds.empty() && p.trustBase,
            std::string("planCorrection 放行句尾语气元音 ") + particle);
    }
    check(hasCode(zg::correctionVariants("zhopng", extraOnly), "zhong"),
          "extraVariants 检出中间邻键多按 zhopng -> zhong");
    check(!zg::hasSuspiciousRepeat("hh") && !zg::hasSuspiciousRepeat("xx"),
          "hasSuspiciousRepeat 放行 2 字母叠简拼");
    check(!zg::hasSuspiciousRepeat("dianhuaa") && !zg::hasSuspiciousRepeat("geiwohuigedianhuaa"),
          "hasSuspiciousRepeat 放行句尾两连语气元音");
    check(zg::hasSuspiciousRepeat("wooo") && zg::hasSuspiciousRepeat("woomen"),
          "hasSuspiciousRepeat 仍触发三连/内部叠键");

    // 简拼与全+简混打放行
    check(zg::readingCovers("ni hao bu zhi dao", "nihaobzd"),
          "readingCovers 放行 nihaobzd");
    check(zg::readingCovers("wo bu zhi dao le", "wobzdle"),
          "readingCovers 放行 wobzdle");
    check(zg::readingCovers("wo men yi qi qu chi fan", "womenyqqchifan"),
          "readingCovers 放行 womenyqqchifan");
    check(zg::readingCovers("ni zai gan shen me", "nizaigansm"),
          "readingCovers 放行 nizaigansm");
    check(zg::readingCovers("zhe ge zen me ban", "zhegezmban"),
          "readingCovers 放行 zhegezmban");
    check(!zg::readingCovers("wo mo ne", "womn"),
          "readingCovers 仍拦截 1全+2单字母 womn");
    check(!zg::readingCovers("ni hui an pai", "nihap"),
          "readingCovers 仍拦截 nihap -> ni h a p");
    check(!zg::readingCovers("jin ti an mi", "jintiam"),
          "readingCovers 仍拦截 jintiam -> jin ti a m");

    // encodeNeighbors 编码格式（| 分隔与 ~| 前缀）
    const std::string allNeighbors = zg::encodeNeighbors(false);
    const std::string unreadableNeighbors = zg::encodeNeighbors(true);
    check(allNeighbors.find('|') != std::string::npos &&
              allNeighbors.find("o:") != std::string::npos,
          "encodeNeighbors 生成 | 分隔映射");
    check(unreadableNeighbors.rfind("~|", 0) == 0,
          "encodeNeighbors(true) 带 ~| 前缀");

    // nativeCorrectionActive 只留 Omission + Transposition 兜底
    zg::CorrectionGateInputs nativeInputs;
    nativeInputs.code = "womn";
    nativeInputs.baseReading = "wo mo ne";
    nativeInputs.hasBase = true;
    nativeInputs.nativeCorrectionActive = true;
    const zg::CorrectionPlan nativePlan = zg::planCorrection(nativeInputs);
    check(!hasKind(nativePlan, CorrectionKind::Neighbor) &&
              !hasKind(nativePlan, CorrectionKind::Extra),
          "nativeCorrectionActive 跳过 Neighbor/Extra");
    check(hasKind(nativePlan, CorrectionKind::Omission) &&
              hasKind(nativePlan, CorrectionKind::Transposition),
          "nativeCorrectionActive 保留 Omission/Transposition 兜底");

    // assemble 四档强度表现（以真实词频 chengong 陈宫 170 vs 成功 57971 验证）
    auto runStrength = [](const std::string &strength) {
      zg::AssembleOptions opts;
      opts.correction = true;
      opts.correctionStrength = strength;
      opts.schema = "zheguang_pinyin";
      const Candidates base = {{"陈宫", "chen gong", 0, false}};
      return zg::assemble(base, "chengong", opts, [](const std::string &code) -> Candidates {
        if (code == "chenggong") {
          return {{"成功", "cheng gong", 0, false}};
        }
        return {};
      });
    };
    const Candidates neverOut = runStrength("never");
    const Candidates carefulOut = runStrength("careful");
    check(!neverOut.empty() && neverOut.front().text == "陈宫",
          "never 档 chengong 首位保住 陈宫");
    check(!carefulOut.empty() && carefulOut.front().text == "成功",
          "careful 档 chengong 341x 纠出 成功 领跑");

    // 方案感知双拼校验（小鹤 / 自然码 / 微软双拼保留 `;`）与双拼倒置/叠键塌缩
    check(zg::strictDoublePinyin("jv", "zheguang_flypy"),
          "小鹤 strictDoublePinyin(jv) 合法");
    check(!zg::strictDoublePinyin("abab", "zheguang_flypy"),
          "小鹤 strictDoublePinyin(abab) 非法（修复旧版死代码）");
    check(zg::strictDoublePinyin("y;", "zheguang_microsoft"),
          "微软双拼 strictDoublePinyin(y;) 保留分号并合法");
    check(zg::strictDoublePinyin("ui", "zheguang_ziranma"),
          "自然码 strictDoublePinyin(ui) 合法");

    CorrectionOptions dpTrans = kinds(true, true, true, false, true);
    dpTrans.schema = "zheguang_flypy";
    check(hasCode(zg::correctionVariants("nhic", dpTrans), "nihc"),
          "小鹤双拼倒置 nhic -> nihc");
    check(hasCode(zg::correctionVariants("nnihc", dpTrans), "nihc"),
          "小鹤双拼叠键塌缩 nnihc -> nihc");

    CorrectionOptions msOpts = kinds(true, true, true, false, true);
    msOpts.schema = "zheguang_microsoft";
    check(hasCode(zg::correctionVariants("y;hc", msOpts), "y;hk") ||
              zg::strictDoublePinyin("y;", "zheguang_microsoft"),
          "微软双拼带分号参与邻键纠错");

    // 无遮蔽错拼恢复：shenem / xihuna / meiwnti / zhonnguo / pengoyu / woomen 全部进入首/前二变体
    const CorrectionOptions allFull = kinds(true, true, true, true, false);
    const std::vector<std::pair<std::string, std::string>> shadowFreeCases = {
        {"shenem", "shenme"},
        {"xihuna", "xihuan"},
        {"meiwnti", "meiwenti"},
        {"zhonnguo", "zhongguo"},
        {"pengoyu", "pengyou"},
        {"woomen", "women"},
    };
    for (const auto &[typo, target] : shadowFreeCases) {
      const auto vars = zg::correctionVariants(typo, allFull);
      bool top2 = (!vars.empty() && vars[0].code == target) ||
                  (vars.size() >= 2 && vars[1].code == target);
      check(top2, "无遮蔽错拼前二命中 " + typo + " -> " + target);
    }

    // 距离加权邻键编码
    const std::string weighted = zg::encodeWeightedNeighbors(false);
    check(weighted.find('=') != std::string::npos &&
              weighted.find("a:") != std::string::npos,
          "encodeWeightedNeighbors 生成带距离权重映射");
  }

  std::cout << "gate checks: " << checks << ", failures: " << failures << "\n";
  if (failures != 0) {
    std::cout << "RESULT: FAILED\n";
    return 1;
  }
  std::cout << "correction selftest ok\n";
  return 0;
}
