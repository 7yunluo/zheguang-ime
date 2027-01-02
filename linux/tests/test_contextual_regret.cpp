// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <filesystem>
#include <string>

#include "backspace_demote.h"
#include "contextual_regret.h"
#include "paths.h"
#include "wordset.h"

namespace {

int checks = 0;
int failures = 0;

void check(const std::string &name, bool ok) {
  ++checks;
  if (!ok) {
    ++failures;
    std::printf("FAIL: %s\n", name.c_str());
  }
}

}  // namespace

int main() {
  const auto root =
      std::filesystem::temp_directory_path() / "zg-contextual-regret-test";
  std::filesystem::remove_all(root);
  const std::string path = zg::pathToUtf8(root / "contextual_regret.tsv");

  zg::ContextualRegret cr;
  cr.load(path);
  const int64_t t0 = 1700000000;

  // 1) 1-shot 退格重选：立即产生强负分/强正分差
  cr.recordBackspaceReplace("尊重", "shishi", "实施", "事实", t0);
  const float wrongDelta = cr.netDelta("尊重", "shishi", "实施", t0 + 1);
  const float rightDelta = cr.netDelta("尊重", "shishi", "事实", t0 + 1);
  check("退格重选压制错词", wrongDelta < -2.0f);
  check("退格重选强提权改选词", rightDelta > 2.0f);
  check("1-shot 净分差超过 4.0", (rightDelta - wrongDelta) > 4.0f);

  // 跨上文也保留弱化全局纠偏
  const float crossWrong = cr.netDelta("另外", "shishi", "实施", t0 + 2);
  const float crossRight = cr.netDelta("另外", "shishi", "事实", t0 + 2);
  check("跨上文保留全局弱纠偏", crossRight > 0.3f && crossWrong < -0.3f);

  // 2) 跳过首位记录：仅在非空上下文下温和微调（boost=0.35, regret=0.10），绝不写全局或空上下文
  cr.recordSkipTop1("明天", "kaishi", "开始", "凯时", t0 + 5);
  const float skipChosen = cr.netDelta("明天", "kaishi", "凯时", t0 + 6);
  const float skipTop = cr.netDelta("明天", "kaishi", "开始", t0 + 6);
  check("跳过首位在同上下文温和提权选中词",
        skipChosen > 0.25f && skipChosen < 0.50f);
  check("跳过首位在同上下文轻微压制原首位",
        skipTop < -0.05f && skipTop > -0.20f);
  check("跳过首位不泄漏到空上下文/全局",
        cr.netDelta("", "kaishi", "凯时", t0 + 6) == 0.0f &&
            cr.netDelta("另外", "kaishi", "凯时", t0 + 6) == 0.0f);

  cr.recordSkipTop1("", "uih", "时候", "适合", t0 + 7);
  check("空上下文跳过首位不写入任何全局偏置",
        cr.netDelta("", "uih", "适合", t0 + 8) == 0.0f &&
            cr.netDelta("", "uih", "时候", t0 + 8) == 0.0f);

  // 3) 主动选词清除旧后悔惩罚
  cr.recordIntentionalPick("尊重", "shishi", "实施", t0 + 10);
  check("主动重选清除后悔惩罚",
        cr.netDelta("尊重", "shishi", "实施", t0 + 11) >= -0.01f);

  // 4) 21 天半衰期衰减
  const float after21d =
      cr.netDelta("尊重", "shishi", "事实", t0 + 21LL * 86400);
  check("21 天后净增益约衰减一半",
        after21d > 0.8f && after21d < rightDelta * 0.65f);

  // 5) 持久化落盘与重载
  cr.recordBackspaceReplace("测试", "ceshi", "侧室", "测试", 0);
  check("flush 原子写盘成功", cr.flush(true));
  zg::ContextualRegret reloaded;
  reloaded.load(path);
  check("重载后保留 1-shot 纠偏",
        reloaded.netDelta("测试", "ceshi", "测试") > 2.0f &&
            reloaded.netDelta("测试", "ceshi", "侧室") < -2.0f);

  // 6) BackspaceDemoteTracker 元数据联动 + 严格跨码/超时防护
  zg::BackspaceDemoteTracker demote;
  demote.onTopCommitWithMeta("实施", "shishi", "尊重", "", 1000);
  check("退格两字触发整词替换元数据",
        demote.onBackspaceChars(1, 1200) && demote.onBackspaceChars(1, 1400));
  const auto replaced = demote.takeLastReplaced();
  check("takeLastReplaced 返回原错词/编码/上文",
        replaced.has_value() && replaced->word == "实施" &&
            replaced->code == "shishi" && replaced->context == "尊重");
  check("takeLastReplaced 消费后清空", !demote.takeLastReplaced().has_value());

  // 同码 15s 内成功配对
  demote.onTopCommitWithMeta("实施", "shishi", "尊重", "", 2000);
  demote.onBackspaceWholeWord(2500);
  const auto evOk = demote.consumeReplaceEvent("事实", "shishi", "尊重", 5000);
  check("同码 15s 内产出 ReplaceEvent",
        evOk.has_value() && evOk->code == "shishi" && evOk->wrongWord == "实施" &&
            evOk->rightWord == "事实");

  // 超过 15s 窗口拒绝配对
  demote.onTopCommitWithMeta("实施", "shishi", "尊重", "", 2000);
  demote.onBackspaceWholeWord(2500);
  check("超过 15s 窗口不产出 ReplaceEvent",
        !demote.consumeReplaceEvent("事实", "shishi", "尊重", 20000).has_value());

  // 无关跨码改写（anvl->uhir、na->wo、df->dfwo）绝不产出 ReplaceEvent
  demote.onTopCommitWithMeta("安装", "anvl", "正在", "", 1000);
  demote.onBackspaceWholeWord(1500);
  check("安装(anvl) 删后改打 上传(uhir) 不产出 ReplaceEvent",
        !demote.consumeReplaceEvent("上传", "uhir", "正在", 2000).has_value());

  demote.onTopCommitWithMeta("那", "na", "好的", "", 1000);
  demote.onBackspaceWholeWord(1500);
  check("那(na) 删后改打 我(wo) 不产出 ReplaceEvent",
        !demote.consumeReplaceEvent("我", "wo", "好的", 2000).has_value());

  demote.onTopCommitWithMeta("灯", "df", "把", "", 1000);
  demote.onBackspaceWholeWord(1500);
  check("灯(df) 删后改打 等我(dfwo) 不产出 ReplaceEvent",
        !demote.consumeReplaceEvent("等我", "dfwo", "把", 2000).has_value());

  // 7) ContextualRegret 脏条目拦截（写入与加载）+ removeWord 清理
  zg::WordSet dict;
  dict.load(std::string(ZG_TEST_DIR) +
            "/../../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml");
  zg::ContextualRegret guarded;
  guarded.recordBackspaceReplace("正在", "anvl", "安装", "上传", t0, &dict);
  guarded.recordBackspaceReplace("好的", "na", "那", "我", t0, &dict);
  guarded.recordBackspaceReplace("把", "df", "灯", "等我", t0, &dict);
  check("码词明显错配的脏记录写入被拦截", guarded.size() == 0);

  const std::string dirtyTsv =
      "正在\tanvl\t上传\t0.0\t2.2\t" + std::to_string(t0) + "\n"
      "好的\tna\t我\t0.0\t2.2\t" + std::to_string(t0) + "\n"
      "把\tdf\t等我\t0.0\t2.2\t" + std::to_string(t0) + "\n"
      "尊重\tshishi\t事实\t0.0\t2.2\t" + std::to_string(t0) + "\n";
  guarded.parseFromText(dirtyTsv, t0 + 1, &dict);
  check("加载时自动滤掉脏条目并保留合法条目",
        guarded.size() == 1 &&
            guarded.netDelta("尊重", "shishi", "事实", t0 + 1) > 2.0f &&
            guarded.netDelta("正在", "anvl", "上传", t0 + 1) == 0.0f);

  check("removeWord 清除指定词的全部悔恨/提权条目",
        guarded.removeWord("事实") && guarded.size() == 0);

  // 8) 单字复合模糊音（声母 zh_z + 韵母 ang_an：zhang <-> zan / 小鹤 vh <-> zj）合法放行
  check("单字复合模糊音全拼 zan -> 张 合法放行",
        zg::ContextualRegret::isPlausibleCodeForWord("zan", "张", &dict));
  check("单字复合模糊音双拼 zj -> 张 合法放行",
        zg::ContextualRegret::isPlausibleCodeForWord("zj", "张", &dict));
  check("单字无关编码 na -> 我 依然被拒绝",
        !zg::ContextualRegret::isPlausibleCodeForWord("na", "我", &dict));

  std::filesystem::remove_all(root);
  std::printf("test_contextual_regret: %d checks, %d failures\n", checks,
              failures);
  return failures == 0 ? 0 : 1;
}
