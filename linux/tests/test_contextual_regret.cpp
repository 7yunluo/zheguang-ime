// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <filesystem>
#include <string>

#include "backspace_demote.h"
#include "contextual_regret.h"
#include "paths.h"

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

  // 6) BackspaceDemoteTracker 元数据联动
  zg::BackspaceDemoteTracker demote;
  demote.onTopCommitWithMeta("实施", "shishi", "尊重", "");
  check("退格两字触发整词替换元数据",
        demote.onBackspaceChars(1) && demote.onBackspaceChars(1));
  const auto replaced = demote.takeLastReplaced();
  check("takeLastReplaced 返回原错词/编码/上文",
        replaced.has_value() && replaced->word == "实施" &&
            replaced->code == "shishi" && replaced->context == "尊重");
  check("takeLastReplaced 消费后清空", !demote.takeLastReplaced().has_value());

  std::filesystem::remove_all(root);
  std::printf("test_contextual_regret: %d checks, %d failures\n", checks,
              failures);
  return failures == 0 ? 0 : 1;
}
