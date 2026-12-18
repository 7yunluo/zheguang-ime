// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/clipboard_history.h"
#include "core/paths.h"

#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <string>
#include <vector>

#define ZG_CHECK(expr)                                                     \
  do {                                                                     \
    if (!(expr)) {                                                         \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      return 1;                                                            \
    }                                                                      \
  } while (0)

int main() {
  const std::filesystem::path tmpDir =
      std::filesystem::temp_directory_path() / "zg_test_clipboard_history";
  std::error_code ec;
  std::filesystem::remove_all(tmpDir, ec);
  std::filesystem::create_directories(tmpDir, ec);

  const std::string histPath = (tmpDir / "history.json").string();
  zg::ClipboardHistoryStore store(histPath);

  // 1. Record, escape special JSON chars & UTF-8, dedup and promote to front.
  ZG_CHECK(store.record("Hello \"World\"\nLine2\\Path", false, "WinPC", "win-1", 1000, 20));
  ZG_CHECK(store.record("GitHub access token for CI", false, "WinPC", "win-1", 2000, 20));
  ZG_CHECK(store.record("快递单号 SF123456", true, "Pixel 9", "and-1", 3000, 20));
  ZG_CHECK(store.record("my github token ready", false, "MacBook", "mac-1", 4000, 20));

  // Duplicate moves to top
  ZG_CHECK(store.record("Hello \"World\"\nLine2\\Path", false, "WinPC", "win-1", 5000, 20));

  auto loaded = store.load();
  ZG_CHECK(loaded.size() == 4);
  ZG_CHECK(loaded[0].text == "Hello \"World\"\nLine2\\Path");
  ZG_CHECK(loaded[0].timeMs == 5000);
  ZG_CHECK(loaded[2].fromCloud == true && loaded[2].device == "Pixel 9");

  // 2. Do not overwrite top cloud record when OS clipboard listener fires locally,
  //    even if cloud copy timestamp is older than 5s or ahead due to clock skew.
  ZG_CHECK(store.record("来自手机的验证码说明", true, "iPhone 16", "ios-1", 10000, 20));
  ZG_CHECK(store.record("来自手机的验证码说明", false, "WinPC", "win-1", 250000, 20));
  ZG_CHECK(store.record("来自手机的验证码说明", false, "WinPC", "win-1", 9000, 20));
  loaded = store.load();
  ZG_CHECK(loaded[0].text == "来自手机的验证码说明");
  ZG_CHECK(loaded[0].fromCloud == true && loaded[0].device == "iPhone 16");

  // 2b. JSON parser tolerates null fields (e.g. image entries or missing device) without truncating.
  {
    const std::string withNulls =
        "[\n"
        "  {\"text\":null,\"mime\":\"image/png\",\"time\":100,\"fromCloud\":false,\"device\":null},\n"
        "  {\"text\":\"after-null\",\"mime\":null,\"time\":null,\"fromCloud\":null,\"device\":null,\"deviceId\":null}\n"
        "]\n";
    auto parsed = zg::ClipboardHistoryStore::parseJson(withNulls);
    ZG_CHECK(parsed.size() == 1);
    ZG_CHECK(parsed[0].text == "after-null");
    ZG_CHECK(parsed[0].mime == "text/plain");
    ZG_CHECK(!parsed[0].fromCloud);
  }

  // 3. Multi-token case-insensitive search + exact phrase priority + device match.
  auto res1 = zg::ClipboardHistoryStore::search(loaded, "GitHub token");
  ZG_CHECK(res1.size() == 2);
  ZG_CHECK(res1[0].text == "my github token ready");
  ZG_CHECK(res1[1].text == "GitHub access token for CI");

  auto res2 = zg::ClipboardHistoryStore::search(loaded, "pixel sf123");
  ZG_CHECK(res2.size() == 1);
  ZG_CHECK(res2[0].text == "快递单号 SF123456");

  auto resEmpty = zg::ClipboardHistoryStore::search(loaded, "   ");
  ZG_CHECK(resEmpty.size() == loaded.size());

  // 4. Limit trimming (min limit 20).
  for (int i = 0; i < 25; ++i) {
    ZG_CHECK(store.record("item-" + std::to_string(i), false, "WinPC", "win-1", 20000 + i, 20));
  }
  loaded = store.load();
  ZG_CHECK(loaded.size() == 20);
  ZG_CHECK(loaded[0].text == "item-24");

  // 5. Remove and clear.
  ZG_CHECK(store.removeByText("item-24"));
  loaded = store.load();
  ZG_CHECK(loaded.size() == 19 && loaded[0].text == "item-23");
  ZG_CHECK(store.clear());
  ZG_CHECK(store.load().empty());

  // 6. Reapply marker roundtrip (consumed once within 6s, ignored when expired).
  {
    const char *prevHomeRaw = std::getenv("ZHEGUANG_HOME");
    const std::string prevHome = prevHomeRaw ? prevHomeRaw : "";
#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", tmpDir.string().c_str());
#else
    ::setenv("ZHEGUANG_HOME", tmpDir.string().c_str(), 1);
#endif
    const std::string markerPath =
        (std::filesystem::path(zg::clipboardHistoryFilePath()).parent_path() /
         "reapply_marker.txt")
            .string();
    ZG_CHECK(zg::writeFile(markerPath, "100000\nreapply-cloud-text"));
    ZG_CHECK(!zg::consumeClipboardReapplyMarker("other-text", 101000));
    ZG_CHECK(zg::consumeClipboardReapplyMarker("reapply-cloud-text", 101000));
    // Consumed once -> second call returns false.
    ZG_CHECK(!zg::consumeClipboardReapplyMarker("reapply-cloud-text", 101000));
    // Expired (> 6000ms) -> returns false and removes stale marker.
    ZG_CHECK(zg::writeFile(markerPath, "100000\nexpired-text"));
    ZG_CHECK(!zg::consumeClipboardReapplyMarker("expired-text", 110000));
#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", prevHome.c_str());
#else
    if (prevHome.empty()) {
      ::unsetenv("ZHEGUANG_HOME");
    } else {
      ::setenv("ZHEGUANG_HOME", prevHome.c_str(), 1);
    }
#endif
  }

  std::filesystem::remove_all(tmpDir, ec);
  std::printf("PASS test_clipboard_history\n");
  return 0;
}
