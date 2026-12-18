// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// user_words 的自测：词库加载、按方案编解码、置顶顺序。断言式 main，全通过退出码 0。
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

#include "paths.h"
#include "pipeline.h"
#include "syllable.h"
#include "text.h"
#include "user_words.h"
#include "wordset.h"

namespace {

int gChecks = 0;
int gFailures = 0;

void check(bool ok, const char *expr, int line) {
  ++gChecks;
  if (ok) {
    return;
  }
  ++gFailures;
  std::cout << "FAIL line " << line << ": " << expr << "\n";
}

#define CHECK(expr) check((expr), #expr, __LINE__)

void writeFile(const std::filesystem::path &path, const std::string &text) {
  std::filesystem::create_directories(path.parent_path());
  std::ofstream out(path);
  out << text;
}

std::filesystem::path makeFixture() {
  const std::filesystem::path root =
      std::filesystem::temp_directory_path() / "zg_test_user_words";
  std::filesystem::remove_all(root);
  std::filesystem::create_directories(root / "dicts");
  writeFile(root / "user_words.txt",
            "测试\tce shi\t5\n"
            "呜呜\twu wu\t20\n"
            "无望\twu wang\t2\n"
            "时候\tshi hou\t30\n"
            "适合\tshi he\t4\n"
            "市场\tshi chang\t3\n"
            "策\tce\t8\n"
            "测\tce\t3\n"
            "嫩\tnen\t500\n"
            "恁\tnen\t4\n"
            "能\tneng\t621\n"
            "死\tsi\t52\n"
            "事\tshi\t52\n"
            "能不能\tneng bu neng\t318\n"
            "能干\tneng gan\t12\n");
  writeFile(root / "learned.txt",
            "测试\tce shi\t9\n"
            "次\tci\t1\n");
  // 清单里 source = user 的那份进索引，download 的分类词库不进
  writeFile(root / "dicts.tsv",
            "user-imported\timported\t导入\t本地文件\tuser\t1\t1\t0\n"
            "dl-big\tbig\t下载\t本地文件\tdownload\t1\t1\t0\n");
  writeFile(root / "dicts" / "user-imported.txt",
            "词库\tci ku\t7\n");
  writeFile(root / "dicts" / "dl-big.txt",
            "大词库\tda ci ku\t9\n");
  return root;
}

zg::Candidates makeRaw() {
  zg::Candidates raw;
  for (const std::string &text : {"测", "侧", "策"}) {
    zg::Candidate item;
    item.text = text;
    item.comment = "ce";
    item.index = static_cast<int>(raw.size());
    raw.push_back(item);
  }
  return raw;
}

void testPriority() {
  zg::UserWords &words = zg::UserWords::instance();
  // 同键取次数大的那条：手动词 5、学习词 9，按 9 算
  const auto ce = words.priorityFor("ce", "zheguang_pinyin");
  CHECK(ce == (std::vector<std::string>{"策", "测"}));
  // 没命中
  CHECK(words.priorityFor("zzzz", "zheguang_pinyin").empty());
  // 空输入
  CHECK(words.priorityFor("", "zheguang_pinyin").empty());
  // 分隔符不影响命中
  CHECK(words.priorityFor("ce'shi", "zheguang_pinyin") ==
        (std::vector<std::string>{"测试"}));
  // 末音节单声母：全拼下按次数置顶
  CHECK(words.priorityFor("wu'w", "zheguang_pinyin") ==
        (std::vector<std::string>{"呜呜", "无望"}));
  CHECK(words.priorityFor("shih", "zheguang_pinyin") ==
        (std::vector<std::string>{"时候", "适合"}));
  CHECK(words.priorityFor("shich", "zheguang_pinyin") ==
        (std::vector<std::string>{"市场"}));
  // 导入的那份词库也参与置顶
  CHECK(words.priorityFor("ciku", "zheguang_pinyin") ==
        (std::vector<std::string>{"词库"}));
  // 下载的分类词库不参与置顶
  CHECK(words.priorityFor("daciku", "zheguang_pinyin").empty());
}

void testDoublePinyin() {
  zg::UserWords &words = zg::UserWords::instance();
  const std::string ce = zg::encodeDoublePinyin("ce", "zheguang_flypy");
  const std::string shi = zg::encodeDoublePinyin("shi", "zheguang_flypy");
  CHECK(!ce.empty());
  CHECK(!shi.empty());
  // 双拼按方案编的码命中
  CHECK(words.priorityFor(ce + shi, "zheguang_flypy") ==
        (std::vector<std::string>{"测试"}));
  // 双拼末音节单声母命中（wu'w -> 呜呜，ui'h -> 时候 > 适合）
  CHECK(words.priorityFor("wu'w", "zheguang_flypy") ==
        (std::vector<std::string>{"呜呜", "无望"}));
  CHECK(words.priorityFor("ui'h", "zheguang_flypy") ==
        (std::vector<std::string>{"时候", "适合"}));
  // 全拼码在双拼方案下不该命中
  CHECK(words.priorityFor("ceshi", "zheguang_flypy").empty());
}

void testPromoteInAssemble() {
  zg::AssembleOptions options;
  options.correction = false;
  options.rareChars = false;
  options.mixed = false;
  options.priorityWords = {"策", "新词"};
  const zg::Candidates out = zg::assemble(
      makeRaw(), "ce", options,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!out.empty());
  CHECK(out.front().text == "策");
  // 原候选里同名的「策」不再出现第二次
  int shown = 0;
  for (const auto &item : out) {
    if (item.text == "策") {
      ++shown;
    }
  }
  CHECK(shown == 1);
  // 字数多于输入音节数的用户词不置顶
  bool injected = false;
  for (const auto &item : out) {
    if (item.text == "新词") {
      injected = true;
    }
  }
  CHECK(!injected);

  // 长度对得上的用户词可以整条注入（引擎候选里没有也置顶）
  zg::AssembleOptions two;
  two.correction = false;
  two.rareChars = false;
  two.mixed = false;
  two.priorityWords = {"测试"};
  const zg::Candidates pair = zg::assemble(
      makeRaw(), "ce shi", two,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!pair.empty() && pair.front().text == "测试");
  CHECK(pair.size() > 1 && pair[1].text == "测");
}

void testAppendedCode() {
  // 已选的字留在 preedit 里，查用户词要按剩下的那段
  CHECK(zg::appendedCode("你hc", "nihc") == "hc");
  CHECK(zg::appendedCode("你hao", "nihao") == "hao");
  // 没选过字时就是整串输入
  CHECK(zg::appendedCode("nihao", "nihao") == "nihao");
  CHECK(zg::appendedCode("", "nihao") == "nihao");
  // 整串都选完了
  CHECK(zg::appendedCode("你好", "nihao").empty());
}

void testFuzzyPriority() {
  zg::UserWords &words = zg::UserWords::instance();
  // 没开模糊音时小鹤 nf 只命中精确编码
  CHECK(words.priorityFor("nf", "zheguang_flypy") ==
        (std::vector<std::string>{"嫩", "恁"}));
  // 开启 eng_en 后把近音编码 ng 下的「能」(621) 并入排序，排到「嫩」(500) 前面
  CHECK(words.priorityFor("nf", "zheguang_flypy", {"eng_en"}) ==
        (std::vector<std::string>{"能", "嫩", "恁"}));
  CHECK(words.priorityFor("nfbunf", "zheguang_flypy", {"eng_en"}) ==
        (std::vector<std::string>{"能不能"}));
  CHECK(words.priorityFor("nfg", "zheguang_flypy", {"eng_en"}) ==
        (std::vector<std::string>{"能干"}));

  // 全拼下同理，且次数完全相同时精确读音「死」排在近音「事」前面
  CHECK(words.priorityFor("nen", "zheguang_pinyin", {"eng_en"}) ==
        (std::vector<std::string>{"能", "嫩", "恁"}));
  CHECK(words.priorityFor("si", "zheguang_pinyin", {"sh_s"}) ==
        (std::vector<std::string>{"死", "事"}));
}

void testRecentLearning() {
  zg::UserWords &words = zg::UserWords::instance();
  words.upsert("甲", "jia", 4);
  words.upsert("乙", "jia", 6);
  CHECK(words.priorityFor("jia", "zheguang_pinyin") ==
        (std::vector<std::string>{"乙", "甲"}));
  CHECK(words.learn("甲", "jia", "zheguang_pinyin", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  // 甲变成 5 次，最近学习再加 3 分，压过 6 次的乙
  CHECK(words.priorityFor("jia", "zheguang_pinyin") ==
        (std::vector<std::string>{"甲", "乙"}));

  // 部分选字用候选拼音学习：两字词按「ni hao」写入
  CHECK(words.learnPinyin("拟好", "ni hao", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  CHECK(words.priorityFor("nihao", "zheguang_pinyin") ==
        (std::vector<std::string>{"拟好"}));
}

void testSentenceComposition() {
  zg::WordSet::instance().load(std::string(ZG_ASSETS_DIR) +
                               "/zheguang_pinyin_26.dict.yaml");
  CHECK(zg::WordSet::instance().loaded());

  zg::UserWords &words = zg::UserWords::instance();
  // 1. 实时学会非首选单字「喵」（小鹤双拼 mn -> miao）后，参与「不是喵」整句解码
  CHECK(words.learn("喵", "mn", "zheguang_flypy", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  zg::Candidates buuiRaw = {
      {"不是秒", "bu shi miao", 0, false},
      {"不是妙", "bu shi miao", 1, false},
      {"不是", "bu shi", 2, false},
      {"不", "bu", 3, false},
  };
  zg::AssembleOptions flypyOpts;
  flypyOpts.doublePinyin = true;
  flypyOpts.schema = "zheguang_flypy";
  flypyOpts.correction = false;
  flypyOpts.mixed = false;
  const zg::Candidates buuiOut = zg::assemble(
      buuiRaw, "buuimn", flypyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!buuiOut.empty() && buuiOut.front().text == "不是喵");

  // 全拼 bushimiao 同样首条出「不是喵」
  zg::AssembleOptions pyOpts;
  pyOpts.doublePinyin = false;
  pyOpts.schema = "zheguang_pinyin";
  pyOpts.correction = false;
  pyOpts.mixed = false;
  const zg::Candidates bushiOut = zg::assemble(
      buuiRaw, "bushimiao", pyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!bushiOut.empty() && bushiOut.front().text == "不是喵");

  // 2. 系统词典已有等长现成词（「疫苗」「一秒」）时，不拿「一喵」盖掉常用词
  zg::Candidates yimiaoRaw = {
      {"疫苗", "yi miao", 0, false},
      {"一秒", "yi miao", 1, false},
      {"一", "yi", 2, false},
  };
  const zg::Candidates yimiaoOut = zg::assemble(
      yimiaoRaw, "yimiao", pyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!yimiaoOut.empty() && yimiaoOut.front().text == "疫苗");

  // 句尾字已绑定在系统双字词「吃饭」内时，不拆成单字替换
  words.upsert("烦", "fan", 47);
  zg::Candidates chifanRaw = {
      {"我们去吃饭", "wo men qu chi fan", 0, false},
      {"我们", "wo men", 1, false},
  };
  const zg::Candidates chifanOut = zg::assemble(
      chifanRaw, "womenquchifan", pyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!chifanOut.empty() && chifanOut.front().text == "我们去吃饭");

  // 3. 「不对(204) > 部队(2)」+「喵(134) > 秒(71) > 妙(6)」：budvmn 首条应为「不对喵」而非「部队喵」
  words.upsert("不对", "bu dui", 204);
  words.upsert("部队", "bu dui", 2);
  words.upsert("喵", "miao", 134);
  words.upsert("秒", "miao", 71);
  words.upsert("妙", "miao", 6);
  zg::Candidates budvmnRaw = {
      {"部队喵", "bu dui miao", 0, false},
      {"部队妙", "bu dui miao", 1, false},
      {"不对秒", "bu dui miao", 2, false},
      {"不对", "bu dui", 3, false},
      {"部队", "bu dui", 4, false},
  };
  const zg::Candidates budvmnOut = zg::assemble(
      budvmnRaw, "budvmn", flypyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(budvmnOut.size() >= 2);
  CHECK(budvmnOut[0].text == "不对喵");

  // 4. 多字用户词参与长句组合（「我不认识李织烟」），且备选整句保留
  words.upsert("李织烟", "li zhi yan", 5);
  zg::Candidates longRaw = {
      {"我不认识李之眼", "wo bu ren shi li zhi yan", 0, false},
      {"我", "wo", 1, false},
  };
  const zg::Candidates longOut = zg::assemble(
      longRaw, "woburenshilizhiyan", pyOpts,
      [](const std::string &code) -> zg::Candidates {
        if (code == "woburenshi") {
          return {{"我不认识", "wo bu ren shi", -1, false}};
        }
        return {};
      });
  CHECK(longOut.size() >= 2);
  CHECK(longOut[0].text == "我不认识李织烟");
  CHECK(longOut[1].text == "我不认识李之眼");

  // 删掉「喵」之后整句回落
  words.remove("喵");
  const zg::Candidates afterRemove = zg::assemble(
      buuiRaw, "buuimn", flypyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!afterRemove.empty() && afterRemove.front().text == "不是秒");
}

void testHybridPromotionRules() {
  zg::UserWords &words = zg::UserWords::instance();
  CHECK(zg::WordSet::instance().loaded());

  // 1. 单字锁首：自动学习非首选单字「喵」可参与整句，但单敲 miao 绝不抢占单字首选置顶
  CHECK(words.learn("喵", "miao", "zheguang_pinyin", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  CHECK(words.priorityFor("miao", "zheguang_pinyin").empty());
  words.remove("喵", false);

  // 2. 词典外自造新词（如「晢珖」）：首次学习立即置顶
  CHECK(!zg::WordSet::instance().contains("晢珖"));
  CHECK(words.learnPinyin("晢珖", "zhe guang", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  CHECK(words.priorityFor("zheguang", "zheguang_pinyin") ==
        (std::vector<std::string>{"晢珖"}));
  words.remove("晢珖", false);

  // 3. 系统已有词（如「时常」）：默认首槽上屏无竞争时不污染词库；单次选第 2 槽不立即篡改首选；短时连续第 2 次选中才触发置顶
  CHECK(zg::WordSet::instance().contains("时常"));
  CHECK(!words.learnPinyin("时常", "shi chang", /*wasFirstSlot=*/true,
                           /*persist=*/false));
  CHECK(words.learnPinyin("时常", "shi chang", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  // 仅选 1 次：不置顶（fixture 里已有手动词「市场」count=3，时常不应排上去）
  CHECK(words.priorityFor("shichang", "zheguang_pinyin") ==
        (std::vector<std::string>{"市场"}));
  // 短时间内第 2 次主动选「时常」：触发 burst 准入，且 2 + 2.5 = 4.5 > 3（「市场」）
  CHECK(words.learnPinyin("时常", "shi chang", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  CHECK(words.priorityFor("shichang", "zheguang_pinyin") ==
        (std::vector<std::string>{"时常", "市场"}));
  // 未满 3 次时不允许末音节单声母（shich）提前抢位
  CHECK(words.priorityFor("shich", "zheguang_pinyin") ==
        (std::vector<std::string>{"市场"}));
  words.remove("时常", false);
}

void testRemovePersisted(const std::filesystem::path &root) {
  zg::UserWords &words = zg::UserWords::instance();
  CHECK(words.contains("测试"));
  CHECK(words.contains("词库"));
  words.remove("测试", true);
  CHECK(!words.contains("测试"));
  words.reset();
  words.load(zg::pathToUtf8(root));
  CHECK(!words.contains("测试"));
  CHECK(words.contains("词库"));
}

}  // namespace

int main() {
  const std::filesystem::path root = makeFixture();
  zg::UserWords::instance().reset();
  zg::UserWords::instance().load(zg::pathToUtf8(root));

  testPriority();
  testDoublePinyin();
  // 换了方案要按新方案重建索引
  testPriority();
  testPromoteInAssemble();
  testAppendedCode();
  testFuzzyPriority();
  testRecentLearning();
  testSentenceComposition();
  testHybridPromotionRules();
  testRemovePersisted(root);

  std::filesystem::remove_all(root);
  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
