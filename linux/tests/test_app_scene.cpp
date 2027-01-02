// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <filesystem>
#include <string>

#include "app_scene.h"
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
  using zg::AppModeMemory;
  using zg::AppSceneClassifier;
  using zg::AppWords;
  using zg::InputScene;

  // 1) 跨平台应用 ID 归一化与场景分类
  check("Windows 路径归一",
        AppSceneClassifier::normalizeAppId("C:\\Program Files\\VSCode\\Code.exe") ==
            "code");
  check("macOS Bundle ID 归一",
        AppSceneClassifier::normalizeAppId("com.microsoft.VSCode") == "code");
  check("VS Code 判为 CodeTerminal",
        AppSceneClassifier::classify("Code.exe") == InputScene::CodeTerminal);
  check("WindowsTerminal 判为 CodeTerminal",
        AppSceneClassifier::classify("WindowsTerminal.exe") ==
            InputScene::CodeTerminal);
  check("WeChat 判为 Chat",
        AppSceneClassifier::classify("com.tencent.xinWeChat") == InputScene::Chat);
  check("Chrome 判为 UrlBrowser",
        AppSceneClassifier::classify("chrome.exe") == InputScene::UrlBrowser);
  check("密码框标志优先于应用名",
        AppSceneClassifier::classify("wechat", zg::kScopePassword) ==
            InputScene::Password);
  check("URL 输入域标志强制英文",
        AppSceneClassifier::isForcedAsciiScope(zg::kScopeUrl));

  // 2) 应用中英文记忆与持久化
  const auto root =
      std::filesystem::temp_directory_path() / "zg-app-scene-test";
  std::filesystem::remove_all(root);
  const std::string modePath = zg::pathToUtf8(root / "app_modes.tsv");
  const std::string wordsPath = zg::pathToUtf8(root / "app_words.tsv");

  AppModeMemory modes;
  modes.load(modePath);
  check("终端默认种子为英文",
        modes.resolveAsciiMode("windowsterminal.exe", zg::kScopeNone, false));
  check("微信默认种子为中文",
        !modes.resolveAsciiMode("wechat", zg::kScopeNone, true));
  check("密码框临时强制英文",
        modes.resolveAsciiMode("wechat", zg::kScopePassword, false));
  modes.rememberMode("code.exe", false);
  check("手动切中文后记住 VS Code 偏好",
        !modes.resolveAsciiMode("code.exe", zg::kScopeNone, true));

  AppModeMemory reloadedModes;
  reloadedModes.load(modePath);
  check("重载 app_modes.tsv 保留偏好",
        reloadedModes.savedMode("code").has_value() &&
            !*reloadedModes.savedMode("code"));

  // 3) AppWords PMI/Lift 门控（区分专属术语 vs 跨应用通用词）
  AppWords appWords;
  appWords.load(wordsPath);
  const int64_t t0 = 1700000000;
  // 跨应用通用词「今天」在 code 和 wechat 都频繁出现 -> lift 低，不给偏置
  for (int i = 0; i < 6; ++i) {
    appWords.record("code", "今天", "jintian", t0 + i);
    appWords.record("wechat", "今天", "jintian", t0 + i);
  }
  // 专属词「协程」只在 code 里出现 -> 高 lift，获得增益与按码召回
  for (int i = 0; i < 4; ++i) {
    appWords.record("code", "协程", "xiecheng", t0 + 10 + i);
    appWords.record("wechat", "晚饭", "wanfan", t0 + 10 + i);
  }
  check("通用词在多应用间被 PMI/Lift 过滤",
        appWords.boostFor("code", "今天", t0 + 20) == 0.0f);
  check("IDE 专属词通过 Lift 门控获正增益",
        appWords.boostFor("code", "协程", t0 + 20) > 0.5f);
  check("聊天专属词在 IDE 中不串词",
        appWords.boostFor("code", "晚饭", t0 + 20) == 0.0f);
  const auto codeHits = appWords.candidatesFor("code", "xiecheng", 4, t0 + 20);
  check("按编码召回应用专属词",
        codeHits.size() == 1 && codeHits.front() == "协程");

  // 用当前时间戳写一条记录验证落盘与重载
  for (int i = 0; i < 3; ++i) {
    appWords.record("code", "并发", "bingfa", 0);
  }
  check("AppWords 写盘成功", appWords.flush(true));
  AppWords reloadedWords;
  reloadedWords.load(wordsPath);
  check("AppWords 重载后保留数据",
        !reloadedWords.candidatesFor("code", "bingfa", 4).empty());

  // 4) removeWord 清理跨应用残留并落盘
  check("AppWords::removeWord 移除已删词",
        reloadedWords.removeWord("并发") &&
            reloadedWords.candidatesFor("code", "bingfa", 4).empty());

  // 5) PreserveRaw 策略保留 Android 完整包名 + lookupByCode + 3/5 列 TSV 兼容
  AppWords androidWords(zg::AppIdPolicy::PreserveRaw);
  for (int i = 0; i < 4; ++i) {
    androidWords.record("com.tencent.mm", "林晓峰", "linxiaofeng", t0 + i);
    androidWords.record("com.termux", "Kubernetes", "kubernetes", t0 + i);
  }
  const auto wxHits =
      androidWords.lookupByCode("com.tencent.mm", "linxiaofeng", 4, 2.0, 0.7, t0 + 10);
  check("PreserveRaw 保留包名并按码召回",
        wxHits.size() == 1 && wxHits.front().word == "林晓峰");
  const auto kubeHits =
      androidWords.lookupByCode("com.termux", "kube", 4, 2.0, 0.7, t0 + 10);
  check("英文技术词前缀召回",
        kubeHits.size() == 1 && kubeHits.front().word == "Kubernetes");
  AppWords restoredAndroid(zg::AppIdPolicy::PreserveRaw);
  restoredAndroid.parseFromText(androidWords.toText(t0 + 10), t0 + 10);
  check("Android TSV 往返保留数据",
        restoredAndroid.top("com.tencent.mm", 2, 1, t0 + 10).size() == 1);

  // 6) PreserveRaw 小时间戳往返解析不误判为桌面列序
  const int64_t tSmall = 1000;
  AppWords smallTsWords(zg::AppIdPolicy::PreserveRaw);
  for (int i = 0; i < 3; ++i) {
    smallTsWords.record("com.example.chat", "星澜", "xinglan", tSmall);
  }
  AppWords restoredSmall(zg::AppIdPolicy::PreserveRaw);
  restoredSmall.parseFromText(smallTsWords.toText(tSmall), tSmall);
  check("PreserveRaw 小时间戳往返保留原词与编码",
        restoredSmall.lookupByCode("com.example.chat", "xinglan", 4, 2.0, 0.7, tSmall).size() == 1);

  std::filesystem::remove_all(root);
  std::printf("test_app_scene: %d checks, %d failures\n", checks, failures);
  return failures == 0 ? 0 : 1;
}
