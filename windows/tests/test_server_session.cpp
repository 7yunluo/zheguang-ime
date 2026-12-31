// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <cstdio>
#include <filesystem>
#include <set>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

#include "core/paths.h"
#include "core/pipeline.h"
#include "core/schema_kind.h"
#include "core/sentence_guess_engine.h"
#include "core/text.h"
#include "core/typing_stats.h"
#include "core/user_words.h"
#include "ipc_protocol.h"
#include "popup_presenter.h"
#include "server_engine.h"

#define ZG_CHECK(expr)                                                            \
  do {                                                                            \
    if (!(expr)) {                                                                \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr);        \
      throw std::runtime_error(#expr);                                            \
    }                                                                             \
  } while (0)

using namespace zg::ipc;
using namespace zg::server;

namespace {

struct TestEnvGuard {
  std::filesystem::path root;
  std::wstring prevHome;
  bool hadPrev = false;

  TestEnvGuard() {
    wchar_t tmp[MAX_PATH]{};
    GetTempPathW(MAX_PATH, tmp);
    root = std::filesystem::path(tmp) /
           (L"zg_srv_test_" + std::to_wstring(GetCurrentProcessId()) + L"_" +
            std::to_wstring(GetTickCount64()));
    std::filesystem::create_directories(root / "shared");
    std::filesystem::create_directories(root / "data");
    std::filesystem::create_directories(root / "user");
    std::filesystem::create_directories(root / "config");

    // Copy Rime shared assets & data tables
    const std::filesystem::path assetsSrc = zg::utf8Path(ZG_TEST_SHARED_DIR);
    if (std::filesystem::exists(assetsSrc)) {
      std::filesystem::copy(assetsSrc, root / "shared",
                            std::filesystem::copy_options::recursive |
                                std::filesystem::copy_options::overwrite_existing);
    }
    const auto copyTable = [&](const char* dir, const char* file) {
      const std::filesystem::path src = zg::utf8Path(dir) / file;
      if (std::filesystem::exists(src)) {
        std::filesystem::copy_file(src, root / "data" / file,
                                   std::filesystem::copy_options::overwrite_existing);
      }
    };
    copyTable(ZG_TEST_CORE_DATA_DIR, "han_t2s.tsv.gz");
    copyTable(ZG_TEST_CORE_DATA_DIR, "han_s2t.tsv.gz");
    copyTable(ZG_TEST_CORE_DATA_DIR, "symbol_names.tsv");
    copyTable(ZG_TEST_CORE_DATA_DIR, "assoc_zh.tsv.gz");
    copyTable(ZG_TEST_CORE_DATA_DIR, "assoc_char.tsv.gz");
    copyTable(ZG_TEST_ENGINE_DATA_DIR, "rare_chars.tsv.gz");
    copyTable(ZG_TEST_ENGINE_DATA_DIR, "common_chars.txt");

    DWORD len = GetEnvironmentVariableW(L"ZHEGUANG_HOME", nullptr, 0);
    if (len > 0) {
      hadPrev = true;
      prevHome.resize(len);
      GetEnvironmentVariableW(L"ZHEGUANG_HOME", prevHome.data(), len);
    }
    SetEnvironmentVariableW(L"ZHEGUANG_HOME", root.wstring().c_str());
  }

  ~TestEnvGuard() {
    if (hadPrev) {
      SetEnvironmentVariableW(L"ZHEGUANG_HOME", prevHome.c_str());
    } else {
      SetEnvironmentVariableW(L"ZHEGUANG_HOME", nullptr);
    }
    std::error_code ec;
    std::filesystem::remove_all(root, ec);
  }
};

class RecordingPopup final : public IPopupPresenter {
 public:
  void update(const PopupState& s) override {
    lastState = s;
    visible = s.visible;
    updateCount++;
  }
  void hide() override {
    visible = false;
    hideCount++;
  }
  void onSkinSettingsChanged() override { skinChangedCount++; }

  PopupState lastState{};
  bool visible = false;
  int updateCount = 0;
  int hideCount = 0;
  int skinChangedCount = 0;
};

uint64_t sendHello(ServerEngine& eng, uint64_t connId, uint64_t notifyHwnd = 0,
                   uint32_t notifyMsg = 0, const std::string& appId = "") {
  HelloRequest req{GetCurrentProcessId(), 64, 0, notifyHwnd, notifyMsg, appId};
  const auto p = encodeHelloRequest(req);
  MsgHeader hdr{kMagic, kProtocolVersion, OP_HELLO, kFlagNone, 0};
  const auto frame = eng.handleRequest(connId, hdr, p.data(), p.size());
  ZG_CHECK(frame.size() >= 4 + sizeof(MsgHeader) + 8);
  MsgHeader rh{};
  const uint8_t* rp = nullptr;
  size_t rlen = 0;
  ZG_CHECK(decodeBodyHeader(frame.data() + 4, frame.size() - 4, rh, rp, rlen));
  ZG_CHECK(rh.flags == kFlagNone);
  HelloResponse hr{};
  ZG_CHECK(decodeHelloResponse(rp, rlen, hr));
  ZG_CHECK(hr.sessionId != 0);
  return hr.sessionId;
}

KeyEventResponse sendKey(ServerEngine& eng, uint64_t connId, uint64_t sid,
                         uint16_t ch, uint16_t vk, uint16_t mods = 0,
                         const std::string& before = "", const std::string& after = "",
                         bool expectError = false) {
  WireKeyEvent ev;
  ev.charCode = ch;
  ev.vkCode = vk;
  ev.mods = mods;
  ev.surroundingBeforeUTF8 = before;
  ev.surroundingAfterUTF8 = after;
  const auto p = encodeKeyEvent(ev);
  MsgHeader hdr{kMagic, kProtocolVersion, OP_KEY_EVENT, kFlagNone, sid};
  const auto frame = eng.handleRequest(connId, hdr, p.data(), p.size());
  ZG_CHECK(!frame.empty());
  MsgHeader rh{};
  const uint8_t* rp = nullptr;
  size_t rlen = 0;
  ZG_CHECK(decodeBodyHeader(frame.data() + 4, frame.size() - 4, rh, rp, rlen));
  if (expectError) {
    ZG_CHECK(rh.flags == kFlagError);
    return {};
  }
  ZG_CHECK(rh.flags == kFlagNone);
  KeyEventResponse resp{};
  ZG_CHECK(decodeKeyEventResponse(rp, rlen, resp));
  return resp;
}

FocusResponse sendFocus(ServerEngine& eng, uint64_t connId, uint64_t sid, uint8_t focused,
                        const std::string& appId = "",
                        uint32_t inputScopeFlags = kInputScopeNone) {
  FocusRequest req{focused, {}, appId, inputScopeFlags};
  const auto p = encodeFocusRequest(req);
  MsgHeader hdr{kMagic, kProtocolVersion, OP_FOCUS, kFlagNone, sid};
  const auto frame = eng.handleRequest(connId, hdr, p.data(), p.size());
  ZG_CHECK(!frame.empty());
  MsgHeader rh{};
  const uint8_t* rp = nullptr;
  size_t rlen = 0;
  ZG_CHECK(decodeBodyHeader(frame.data() + 4, frame.size() - 4, rh, rp, rlen));
  ZG_CHECK(rh.flags == kFlagNone);
  FocusResponse resp{};
  ZG_CHECK(decodeFocusResponse(rp, rlen, resp));
  return resp;
}

ToggleOptionResponse sendToggleOption(ServerEngine& eng, uint64_t connId, uint64_t sid,
                                      const std::string& optionName, uint8_t value) {
  ToggleOptionRequest req{optionName, value};
  const auto p = encodeToggleOptionRequest(req);
  MsgHeader hdr{kMagic, kProtocolVersion, OP_TOGGLE_OPTION, kFlagNone, sid};
  const auto frame = eng.handleRequest(connId, hdr, p.data(), p.size());
  ZG_CHECK(!frame.empty());
  MsgHeader rh{};
  const uint8_t* rp = nullptr;
  size_t rlen = 0;
  ZG_CHECK(decodeBodyHeader(frame.data() + 4, frame.size() - 4, rh, rp, rlen));
  ZG_CHECK(rh.flags == kFlagNone);
  ToggleOptionResponse resp{};
  ZG_CHECK(decodeToggleOptionResponse(rp, rlen, resp));
  return resp;
}

void sendEnd(ServerEngine& eng, uint64_t connId, uint64_t sid) {
  MsgHeader hdr{kMagic, kProtocolVersion, OP_END_SESSION, kFlagNone, sid};
  const auto frame = eng.handleRequest(connId, hdr, nullptr, 0);
  ZG_CHECK(!frame.empty());
}

void waitDeployIdle(ServerEngine& eng) {
  for (int i = 0; i < 100 && eng.isDeployRunning(); ++i) {
    Sleep(50);
  }
  ZG_CHECK(!eng.isDeployRunning());
}

}  // namespace

int runTests() {
  TestEnvGuard env;
  ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                       "schema=zheguang_pinyin\n"
                       "skin_mode=dark\n"
                       "skin_preset=qingci\n"));

  ServerEngine eng;
  auto popupHolder = std::make_unique<RecordingPopup>();
  RecordingPopup* popup = popupHolder.get();
  eng.setPopupPresenter(std::move(popupHolder));
  ZG_CHECK(eng.initialize());

  // 未下载预测模型的全新安装，普通候选直接使用内置模型。
  {
    ZG_CHECK(zg::OnnxSentenceGuessRunner::loadBundledReranker(zg::sharedDir()));
    zg::AssembleOptions opts;
    opts.correction = false;
    opts.mixed = false;
    opts.schema = "zheguang_pinyin";
    opts.doublePinyin = false;
    const zg::Candidates input = {{"实施", "shi shi", 0}, {"事实", "shi shi", 1},
                                  {"试试", "shi shi", 2}};
    opts.precedingContext = "我来";
    auto ranked = zg::assemble(input, "shishi", opts, {});
    ZG_CHECK(ranked.front().text == "试试" && ranked.front().index == 2);
    opts.precedingContext = "我们要尊重";
    ranked = zg::assemble(input, "shishi", opts, {});
    ZG_CHECK(ranked.front().text == "事实" && ranked.front().index == 1);
    // 补出的词要直接上屏，原候选仍可通过原下标选择。
    opts.precedingContext = "咖啡会不会";
    const zg::Candidates single = {{"和错", "he cuo", 0}};
    ranked = zg::assemble(single, "hecuo", opts, {});
    ZG_CHECK(ranked.size() >= 2 && ranked.front().text == "喝错");
    ZG_CHECK(ranked.front().index == -1 && ranked.front().comment == "he cuo");
    ZG_CHECK(ranked[1].text == "和错" && ranked[1].index == 0);
    opts.blocked.insert("喝错");
    ranked = zg::assemble(single, "hecuo", opts, {});
    ZG_CHECK(ranked.front().text == "和错");
    opts.precedingContext = "我们要尊重";
    opts.priorityWords = {"实施"};
    ranked = zg::assemble(input, "shishi", opts, {});
    ZG_CHECK(ranked.front().text == "实施");
  }
  ZG_CHECK(eng.deploySyncNow(false));

  // 1. Multi-session isolation, embed_preedit=false (default: popup preedit) & basic commit
  {
    const uint64_t s1 = sendHello(eng, 1);
    const uint64_t s2 = sendHello(eng, 2);
    ZG_CHECK(s1 != s2);

    // Note: vkCode intentionally matches charCode ('n' = VK_DECIMAL) to verify charCode priority
    for (char c : std::string("nihao")) {
      auto r = sendKey(eng, 1, s1, static_cast<uint16_t>(c), static_cast<uint16_t>(c));
      ZG_CHECK(r.eaten == 1 && r.showPopup == 1);
      ZG_CHECK(r.preeditUTF8.empty());
    }
    ZG_CHECK(popup->visible && popup->lastState.preedit == "ni'hao");

    auto r2 = sendKey(eng, 2, s2, 'w', 'w');
    ZG_CHECK(r2.eaten == 1 && r2.preeditUTF8.empty());
    ZG_CHECK(popup->visible && popup->lastState.preedit.find("w") != std::string::npos);
    ZG_CHECK(popup->lastState.preedit.find("ni") == std::string::npos);

    auto commit1 = sendKey(eng, 1, s1, 0, VK_SPACE);
    ZG_CHECK(commit1.commitTextUTF8 == "你好");

    // Unknown sessionId returns kFlagError cleanly
    sendKey(eng, 1, 0xDEADBEEFULL, 'n', 'n', 0, "", "", true);

    sendEnd(eng, 1, s1);
    sendEnd(eng, 2, s2);
  }

  // 全拼逐键输入和空格上屏必须使用刚才显示的重排结果。
  {
    const uint64_t sid = sendHello(eng, 11);
    for (const auto &keys : {"wolai", "shishi"}) {
      for (char c : std::string(keys)) sendKey(eng, 11, sid, c, c);
      const std::string shown = popup->lastState.candidates.front().text;
      const auto committed = sendKey(eng, 11, sid, 0, VK_SPACE);
      ZG_CHECK(committed.commitTextUTF8 == shown);
      ZG_CHECK(shown == (std::string(keys) == "wolai" ? "我来" : "试试"));
    }
    sendEnd(eng, 11, sid);
  }

  // 1b. embed_preedit=true routes preedit to TSF textbox and hides popup preedit row
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "embed_preedit=true\n"
                         "skin_mode=dark\n"
                         "skin_preset=qingci\n"));
    const uint64_t sEmb = sendHello(eng, 10);
    auto r = sendKey(eng, 10, sEmb, 'w', 'w');
    ZG_CHECK(r.eaten == 1 && r.showPopup == 1);
    ZG_CHECK(r.preeditUTF8.find("w") != std::string::npos);
    ZG_CHECK(popup->visible && popup->lastState.preedit.empty());
    sendKey(eng, 10, sEmb, 0, VK_ESCAPE);
    sendEnd(eng, 10, sEmb);

    // Restore default embed_preedit=false
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "skin_mode=dark\n"
                         "skin_preset=qingci\n"));
  }

  // 2. Shift tap, default Ctrl+Shift+F pass-through, menu traditional toggle (preserving skin_*), & literals
  {
    const uint64_t s = sendHello(eng, 3);
    // Shift down -> not eaten, Shift up quickly -> toggles ascii_mode
    auto sd = sendKey(eng, 3, s, 0, VK_SHIFT, kModShift);
    ZG_CHECK(sd.eaten == 0);
    auto su = sendKey(eng, 3, s, 0, VK_SHIFT, kModKeyUp);
    ZG_CHECK(su.eaten == 1 && su.asciiMode == 1);

    // Shift tap back to Chinese
    auto st = sendKey(eng, 3, s, 0, 0, kModShiftTap);
    ZG_CHECK(st.eaten == 1 && st.asciiMode == 0);

    // By default (traditional_shortcut=none), Ctrl+Shift+F MUST NOT be eaten!
    auto csf = sendKey(eng, 3, s, 0, 'F', kModCtrl | kModShift);
    ZG_CHECK(csf.eaten == 0 && csf.traditional == 0);

    // Tray menu toggle -> traditional=1 & preserves skin_preset=qingci
    eng.toggleTraditionalFromMenu();
    const std::string savedConf = zg::readFile(zg::settingsFilePath());
    ZG_CHECK(savedConf.find("skin_preset=qingci") != std::string::npos);
    ZG_CHECK(savedConf.find("traditional=true") != std::string::npos);

    // Default capital_english_compose=true: leading Shift+A enters capitalized English word mode
    auto leadUpper = sendKey(eng, 3, s, 'A', 'A', kModShift);
    ZG_CHECK(leadUpper.eaten == 1 && popup->visible && popup->lastState.preedit == "A");
    for (char c : std::string("pple")) sendKey(eng, 3, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.preedit == "Apple");
    ZG_CHECK(!popup->lastState.candidates.empty() &&
             popup->lastState.candidates.front().text == "Apple");
    auto spApple = sendKey(eng, 3, s, 0, VK_SPACE);
    ZG_CHECK(spApple.commitTextUTF8 == "Apple" && !popup->visible);

    // Learned OOV word in English word mode reappears on next prefix
    sendKey(eng, 3, s, 'Z', 'Z', kModShift);
    for (char c : std::string("he")) sendKey(eng, 3, s, c, c);
    sendKey(eng, 3, s, 'G', 'G', kModShift);
    for (char c : std::string("uang")) sendKey(eng, 3, s, c, c);
    auto retZg = sendKey(eng, 3, s, 0, VK_RETURN);
    ZG_CHECK(retZg.commitTextUTF8 == "ZheGuang" && !popup->visible);
    sendKey(eng, 3, s, 'Z', 'Z', kModShift);
    for (char c : std::string("he")) sendKey(eng, 3, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty() &&
             popup->lastState.candidates.front().text == "ZheGuang");
    auto escZg = sendKey(eng, 3, s, 0, VK_ESCAPE);
    ZG_CHECK(escZg.eaten == 1 && !popup->visible);

    // CapsLock A still passes straight through even when capital_english_compose=true
    auto capsUpper = sendKey(eng, 3, s, 'A', 'A', kModCapsLock);
    ZG_CHECK(capsUpper.eaten == 0 && capsUpper.preeditUTF8.empty() && !popup->visible);

    // Interleaved uppercase literal + LIFO backspace
    for (char c : std::string("ni")) sendKey(eng, 3, s, c, c);
    auto lit = sendKey(eng, 3, s, 'A', 'A', kModShift);
    ZG_CHECK(lit.eaten == 1 && lit.preeditUTF8.empty());
    ZG_CHECK(popup->visible && popup->lastState.preedit.find("A") != std::string::npos);
    // Backspace deletes 'A', re-type 'A' and finish "nihao"
    auto bs = sendKey(eng, 3, s, 0, VK_BACK);
    ZG_CHECK(bs.eaten == 1 && popup->lastState.preedit.find("A") == std::string::npos);
    sendKey(eng, 3, s, 'A', 'A', kModShift);
    for (char c : std::string("hao")) sendKey(eng, 3, s, c, c);
    auto sp = sendKey(eng, 3, s, 0, VK_SPACE);
    ZG_CHECK(sp.commitTextUTF8 == "你A好");

    // Toggle back to simplified via tray menu
    eng.toggleTraditionalFromMenu();
    sendEnd(eng, 3, s);

    // With capital_english_compose=false, leading Shift+A passes straight through
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "capital_english_compose=false\n"
                         "skin_preset=qingci\n"));
    eng.onIdleTick();
    const uint64_t sOff = sendHello(eng, 31);
    auto leadOff = sendKey(eng, 31, sOff, 'A', 'A', kModShift);
    ZG_CHECK(leadOff.eaten == 0 && leadOff.preeditUTF8.empty() && !popup->visible);
    sendEnd(eng, 31, sOff);
  }

  // 3. Punctuation: auto-pair, digit guard, closing-punct skip, invalid UTF-8
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "auto_pair=true\n"
                         "skin_mode=dark\n"
                         "skin_preset=qingci\n"));
    const uint64_t s = sendHello(eng, 4);
    auto pOpen = sendKey(eng, 4, s, '(', '9', kModShift);
    ZG_CHECK(pOpen.commitTextUTF8 == "（）" && pOpen.cursorBackSteps == 1);

    // Chinese keyboard symbol shortcuts (including Shift+digit fallback when charCode == 0)
    auto pYuan = sendKey(eng, 4, s, '$', '4', kModShift);
    ZG_CHECK(pYuan.eaten == 1 && pYuan.commitTextUTF8 == "￥");
    auto pEllipsisKey = sendKey(eng, 4, s, 0, '6', kModShift);
    ZG_CHECK(pEllipsisKey.eaten == 1 && pEllipsisKey.commitTextUTF8 == "……");
    auto pDash = sendKey(eng, 4, s, '_', VK_OEM_MINUS, kModShift);
    ZG_CHECK(pDash.eaten == 1 && pDash.commitTextUTF8 == "——");
    auto pBacktick = sendKey(eng, 4, s, '`', VK_OEM_3, 0);
    ZG_CHECK(pBacktick.eaten == 1 && pBacktick.commitTextUTF8 == "·");

    auto pDigit = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "11", "");
    ZG_CHECK(pDigit.commitTextUTF8 == "." && pDigit.cursorBackSteps == 0);

    // Backspace after smart ASCII '.' restores normal Chinese '。'
    auto pBs1 = sendKey(eng, 4, s, 0, VK_BACK, 0, "11.", "");
    ZG_CHECK(pBs1.eaten == 0);
    auto pAfterBs1 = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "11", "");
    ZG_CHECK(pAfterBs1.commitTextUTF8 == "。");

    // English word before '.' / ',' -> ASCII '.' / ',' and stays ASCII on continuous punctuation;
    // only Backspace restores Chinese '。' / '，'
    auto pWww = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "www", "");
    ZG_CHECK(pWww.commitTextUTF8 == ".");
    auto pWww2 = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "www.", "");
    ZG_CHECK(pWww2.commitTextUTF8 == ".");
    auto pWww3 = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "www..", "");
    ZG_CHECK(pWww3.commitTextUTF8 == ".");
    auto pWwwComma = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "www...", "");
    ZG_CHECK(pWwwComma.commitTextUTF8 == ",");
    sendKey(eng, 4, s, 0, VK_BACK, 0, "www...,", "");
    auto pWwwAfterBs = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "www...", "");
    ZG_CHECK(pWwwAfterBs.commitTextUTF8 == "，");
    auto pWwwAfterBs2 = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "www...，", "");
    ZG_CHECK(pWwwAfterBs2.commitTextUTF8 == "，");

    auto pEnComma = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "hello", "");
    ZG_CHECK(pEnComma.commitTextUTF8 == ",");
    auto pEnComma2 = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "hello,", "");
    ZG_CHECK(pEnComma2.commitTextUTF8 == ",");
    sendKey(eng, 4, s, 0, VK_BACK, 0, "hello,,", "");
    auto pEnCommaAfterBs = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "hello,", "");
    ZG_CHECK(pEnCommaAfterBs.commitTextUTF8 == "，");

    // Typing a new digit after Backspace re-enables smart ASCII punctuation
    sendKey(eng, 4, s, 0, VK_BACK, 0, "11", "");
    sendKey(eng, 4, s, '2', '2', 0, "1", "");
    auto pReenabled = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "12", "");
    ZG_CHECK(pReenabled.commitTextUTF8 == ".");

    // Composing typo Backspace does NOT suppress smart punct; works even without surroundingText
    for (char c : std::string("wwwx")) sendKey(eng, 4, s, c, c);
    sendKey(eng, 4, s, 0, VK_BACK);  // deletes 'x' inside composition
    auto pRawWww = sendKey(eng, 4, s, 0, VK_RETURN);
    ZG_CHECK(pRawWww.commitTextUTF8 == "www");
    auto pFallbackDot = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "", "");
    ZG_CHECK(pFallbackDot.commitTextUTF8 == ".");
    auto pFallbackDot2 = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "", "");
    ZG_CHECK(pFallbackDot2.commitTextUTF8 == ".");
    auto pFallbackComma = sendKey(eng, 4, s, ',', VK_OEM_COMMA, 0, "", "");
    ZG_CHECK(pFallbackComma.commitTextUTF8 == ",");
    sendKey(eng, 4, s, 0, VK_BACK, 0, "", "");
    auto pFallbackAfterBs = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "", "");
    ZG_CHECK(pFallbackAfterBs.commitTextUTF8 == "。");
    auto pFallbackAfterBs2 = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "", "");
    ZG_CHECK(pFallbackAfterBs2.commitTextUTF8 == "。");

    // Composing Chinese word right after stale surrounding digits commits Chinese '。'
    sendKey(eng, 4, s, 'n', 'n');
    sendKey(eng, 4, s, 'i', 'i');
    auto pNiDot = sendKey(eng, 4, s, '.', VK_OEM_PERIOD, 0, "123", "");
    ZG_CHECK(pNiDot.commitTextUTF8 == "你。");

    // Auto-pair closing skip still wins for ')' and '\'' after English letters
    auto pSkip = sendKey(eng, 4, s, ')', 0, 0, "abc", "）");
    ZG_CHECK(pSkip.eaten == 1 && pSkip.commitTextUTF8.empty() && pSkip.cursorBackSteps == -1);
    auto pSkipQuote = sendKey(eng, 4, s, '\'', VK_OEM_7, 0, "abc", "’");
    ZG_CHECK(pSkipQuote.eaten == 1 && pSkipQuote.commitTextUTF8.empty() && pSkipQuote.cursorBackSteps == -1);
    auto pApostrophe = sendKey(eng, 4, s, '\'', VK_OEM_7, 0, "don", "");
    ZG_CHECK(pApostrophe.commitTextUTF8 == "'");

    const std::string bad4k(4096, '\xFF');
    auto pInvalid = sendKey(eng, 4, s, 'n', 'n', 0, bad4k, "");
    ZG_CHECK(pInvalid.eaten == 1);
    sendEnd(eng, 4, s);
  }

  // 4. Hot-reload schema to Xiaohe DP & active-session fuzzy enable -> disable (.custom.yaml delete)
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_flypy\n"
                         "fuzzy_enabled=false\n"
                         "skin_mode=dark\n"
                         "skin_preset=qingci\n"));
    const uint64_t s = sendHello(eng, 5);
    for (char c : std::string("nihc")) sendKey(eng, 5, s, c, c);
    auto sp = sendKey(eng, 5, s, 0, VK_SPACE);
    ZG_CHECK(sp.commitTextUTF8 == "你好");
    // 逐键输入，核对窗口首选与空格实际提交的文本，覆盖合法双拼邻键和同音句尾。
    const auto checkSentence = [&](const std::string& keys, const std::string& expected) {
      for (char c : keys) sendKey(eng, 5, s, c, c);
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.candidates.front().text == expected);
      ZG_CHECK(sendKey(eng, 5, s, 0, VK_SPACE).commitTextUTF8 == expected);
    };
    checkSentence("qiuiwoxlmktkiuquwj", "其实我想明天出去玩");
    checkSentence("qiuiwoxlmktmiuquwj", "其实我想明天出去玩");
    checkSentence("qiuiwoxlmktkiuquwjyixx", "其实我想明天出去玩一下");
    checkSentence("wolduiuikj", "我来试试看");
    checkSentence("woxllduiuikj", "我想来试试看");
    checkSentence("vuychduikjzijiba", "主要还是看自己吧");
    checkSentence("zdgwwoyiba", "再给我一把");
    sendEnd(eng, 5, s);

    // Switch back to full pinyin with fuzzy disabled; check "zongguo" -> "总过" WITHOUT committing
    // Turn off context reordering during this test, as it also owns a schema patch.
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"));
    const uint64_t sFuz = sendHello(eng, 5);
    for (char c : std::string("zongguo")) sendKey(eng, 5, sFuz, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "总过");
    sendKey(eng, 5, sFuz, 0, VK_ESCAPE);

    // Compose "ni" and turn on fuzzy zh_z -> deploy MUST defer!
    sendKey(eng, 5, sFuz, 'n', 'n');
    sendKey(eng, 5, sFuz, 'i', 'i');
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=true\n"
                         "fuzzy_rules=zh_z\n"
                         "correction=false\n"));
    eng.onIdleTick();
    Sleep(1050);
    eng.onIdleTick();
    ZG_CHECK(!eng.isDeployRunning());
    auto rH = sendKey(eng, 5, sFuz, 'h', 'h');
    ZG_CHECK(rH.eaten == 1 && popup->visible &&
             (popup->lastState.preedit.find("ni'h") != std::string::npos ||
              popup->lastState.preedit.find("ni h") != std::string::npos ||
              popup->lastState.preedit.find("nih") != std::string::npos));

    // Clear composition and let idle deploy run
    sendKey(eng, 5, sFuz, 0, VK_ESCAPE);
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);

    const std::filesystem::path customYaml =
        zg::utf8Path(zg::userDir() + "/zheguang_pinyin.custom.yaml");
    ZG_CHECK(std::filesystem::exists(customYaml));

    // Check "zongguo" -> "中国" on active session WITHOUT committing yet (VK_ESCAPE)
    for (char c : std::string("zongguo")) sendKey(eng, 5, sFuz, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "中国");
    sendKey(eng, 5, sFuz, 0, VK_ESCAPE);

    // Disable fuzzy while sFuz remains open -> .custom.yaml deleted & active session reverts to "总过"
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    ZG_CHECK(!std::filesystem::exists(customYaml));

    for (char c : std::string("zongguo")) sendKey(eng, 5, sFuz, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "总过");
    auto zgDisableCommit = sendKey(eng, 5, sFuz, 0, VK_SPACE);
    ZG_CHECK(zgDisableCommit.commitTextUTF8 == "总过");

    const uint64_t sFresh = sendHello(eng, 5);
    for (char c : std::string("zongguo")) sendKey(eng, 5, sFresh, c, c);
    auto zgFreshCommit = sendKey(eng, 5, sFresh, 0, VK_SPACE);
    ZG_CHECK(zgFreshCommit.commitTextUTF8 == "总过");

    sendEnd(eng, 5, sFresh);
    sendEnd(eng, 5, sFuz);
  }

  // 4b. ascii_mode & traditional preservation across background deploy, deploySyncNow,
  //     schemaChanged, and IPC during active deployRunning_
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "traditional=false\n"));
    const uint64_t sEn = sendHello(eng, 7);
    const uint64_t sZh = sendHello(eng, 7);
    auto st = sendKey(eng, 7, sEn, 0, 0, kModShiftTap);
    ZG_CHECK(st.eaten == 1 && st.asciiMode == 1);

    // Trigger background deploy and exercise OP_HELLO, OP_FOCUS, OP_KEY_EVENT immediately
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=true\n"
                         "fuzzy_rules=zh_z\n"
                         "traditional=false\n"));
    Sleep(1050);
    eng.onIdleTick();

    const uint64_t sDuring = sendHello(eng, 7);
    auto foc = sendFocus(eng, 7, sDuring, 1);
    ZG_CHECK(foc.ack == 1);
    if (eng.isDeployRunning()) {
      // Idle tick & composingAnywhere() must return immediately without blocking on RimeEngine mutex.
      ZG_CHECK(!eng.composingAnywhere());
      eng.onIdleTick();
    }
    auto rEnDuring = sendKey(eng, 7, sEn, 'a', 'a');
    ZG_CHECK(rEnDuring.eaten == 0 && rEnDuring.asciiMode == 1 && rEnDuring.preeditUTF8.empty());
    auto rDuring = sendKey(eng, 7, sDuring, 'n', 'n');
    ZG_CHECK(rDuring.eaten == 1 && rDuring.asciiMode == 0 &&
             popup->visible && popup->lastState.preedit.find("n") != std::string::npos);
    sendKey(eng, 7, sDuring, 0, VK_ESCAPE);
    sendEnd(eng, 7, sDuring);
    waitDeployIdle(eng);

    // After background deploy finishes: sEn stays English, sZh stays Chinese, fresh sNew starts Chinese
    auto rEnAfter = sendKey(eng, 7, sEn, 'a', 'a');
    ZG_CHECK(rEnAfter.eaten == 0 && rEnAfter.asciiMode == 1 && rEnAfter.preeditUTF8.empty());
    auto rZhAfter = sendKey(eng, 7, sZh, 'n', 'n');
    ZG_CHECK(rZhAfter.eaten == 1 && rZhAfter.asciiMode == 0 &&
             popup->visible && popup->lastState.preedit.find("n") != std::string::npos);
    sendKey(eng, 7, sZh, 0, VK_ESCAPE);

    const uint64_t sNew = sendHello(eng, 7);
    auto rNew = sendKey(eng, 7, sNew, 'n', 'n');
    ZG_CHECK(rNew.eaten == 1 && rNew.asciiMode == 0);
    sendKey(eng, 7, sNew, 0, VK_ESCAPE);
    sendEnd(eng, 7, sNew);

    // schemaChanged preserves sEn ascii_mode == 1
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_flypy\n"
                         "fuzzy_enabled=false\n"
                         "traditional=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    auto rEnSchema = sendKey(eng, 7, sEn, 'a', 'a');
    ZG_CHECK(rEnSchema.eaten == 0 && rEnSchema.asciiMode == 1);

    // Per-session traditional toggled via OP_TOGGLE_OPTION survives deploySyncNow alongside asciiMode
    auto tog = sendToggleOption(eng, 7, sEn, "traditional", 1);
    ZG_CHECK(tog.asciiMode == 1 && tog.traditional == 1);
    ZG_CHECK(eng.deploySyncNow(false));
    auto rEnSync = sendKey(eng, 7, sEn, 'a', 'a');
    ZG_CHECK(rEnSync.eaten == 0 && rEnSync.asciiMode == 1 && rEnSync.traditional == 1);

    sendEnd(eng, 7, sEn);
    sendEnd(eng, 7, sZh);
  }

  // 4c. Single-syllable "shi" fetchLimit paging past index 40 (pages 4, 5, 6 distinct candidates)
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "traditional=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);

    const uint64_t s = sendHello(eng, 8);
    for (char c : std::string("shi")) sendKey(eng, 8, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.hasNextPage);

    std::set<std::string> seen;
    for (const auto& c : popup->lastState.candidates) {
      seen.insert(c.text);
    }
    for (int page = 1; page <= 6; ++page) {
      auto pg = sendKey(eng, 8, s, '=', VK_OEM_PLUS);
      ZG_CHECK(pg.eaten == 1 && pg.showPopup == 1);
      ZG_CHECK(popup->visible && popup->lastState.page == page);
      ZG_CHECK(!popup->lastState.candidates.empty());
      size_t newlySeen = 0;
      for (const auto& c : popup->lastState.candidates) {
        if (seen.insert(c.text).second) {
          ++newlySeen;
        }
      }
      ZG_CHECK(newlySeen > 0);
    }
    ZG_CHECK(seen.size() >= 55);
    sendKey(eng, 8, s, 0, VK_ESCAPE);
    sendEnd(eng, 8, s);
  }

  // 4d. Mid-composition custom traditional_shortcut & OP_TOGGLE_OPTION on "zhognguo" refreshes correction & commits "中國"
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "traditional=false\n"
                         "traditional_shortcut=Ctrl+Alt+T\n"
                         "skin_mode=dark\n"
                         "skin_preset=qingci\n"));
    const uint64_t s = sendHello(eng, 9);
    for (char c : std::string("zhognguo")) sendKey(eng, 9, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "中国");

    // Ctrl+Shift+F is still NOT eaten when custom shortcut is Ctrl+Alt+T
    auto csf = sendKey(eng, 9, s, 0, 'F', kModCtrl | kModShift);
    ZG_CHECK(csf.eaten == 0 && csf.traditional == 0);

    // Custom shortcut Ctrl+Alt+T toggles traditional mid-composition
    auto tr = sendKey(eng, 9, s, 0, 'T', kModCtrl | kModAlt);
    ZG_CHECK(tr.eaten == 1 && tr.traditional == 1 && tr.showPopup == 1);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "中國");

    // OP_TOGGLE_OPTION mid-composition also refreshes popup & probe cache
    auto togOff = sendToggleOption(eng, 9, s, "traditional", 0);
    ZG_CHECK(togOff.traditional == 0);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "中国");

    auto togOn = sendToggleOption(eng, 9, s, "traditional", 1);
    ZG_CHECK(togOn.traditional == 1);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "中國");

    auto commitTrad = sendKey(eng, 9, s, 0, VK_SPACE);
    ZG_CHECK(commitTrad.commitTextUTF8 == "中國");

    sendKey(eng, 9, s, 0, 'T', kModCtrl | kModAlt);
    sendEnd(eng, 9, s);
  }

  // 5. Popup click + reverse commit + destroyed notify HWND safety
  {
    const uint64_t s = sendHello(eng, 6, 0x12345678ULL, WM_APP + 77);
    for (char c : std::string("nihao")) sendKey(eng, 6, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    eng.selectCandidateFromPopup(s, 0);
    MsgHeader pollHdr{kMagic, kProtocolVersion, OP_POLL_PENDING_COMMIT, kFlagNone, s};
    const auto frame = eng.handleRequest(6, pollHdr, nullptr, 0);
    MsgHeader rh{};
    const uint8_t* rp = nullptr;
    size_t rlen = 0;
    ZG_CHECK(decodeBodyHeader(frame.data() + 4, frame.size() - 4, rh, rp, rlen));
    PollPendingCommitResponse pr{};
    ZG_CHECK(decodePollPendingCommitResponse(rp, rlen, pr));
    ZG_CHECK(pr.commitTextUTF8 == "你好");

    // Abrupt disconnect cleanup
    eng.onConnectionDisconnected(6);
    ZG_CHECK(eng.sessionCount() == 0);
  }

  // 5b. Linux input behavior parity: BackspaceDemote, Ctrl+Delete, page_size guard, full_shape
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "page_size=5\n"
                         "delete_candidate_shortcut=both\n"
                         "full_shape=false\n"));
    const uint64_t s = sendHello(eng, 10);

    // (a) page_size=5: digit '6' must be swallowed without selecting off-page candidate
    for (char c : std::string("shi")) sendKey(eng, 10, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() == 5);
    auto r6 = sendKey(eng, 10, s, '6', '6');
    ZG_CHECK(r6.eaten == 1 && r6.commitTextUTF8.empty() && popup->visible);
    sendKey(eng, 10, s, 0, VK_ESCAPE);

    // (b) BackspaceDemote:
    //   1) When multiple same-length words exist ("shishi"), top word demotes to another 2-char word.
    for (char c : std::string("shishi")) sendKey(eng, 10, s, c, c);
    auto cTop = sendKey(eng, 10, s, 0, VK_SPACE);
    ZG_CHECK(zg::utf8Length(cTop.commitTextUTF8) == 2);
    sendKey(eng, 10, s, 0, VK_BACK);
    sendKey(eng, 10, s, 0, VK_BACK);
    for (char c : std::string("shishi")) sendKey(eng, 10, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text != cTop.commitTextUTF8);
    ZG_CHECK(zg::utf8Length(popup->lastState.candidates.front().text) == 2);
    sendKey(eng, 10, s, 0, VK_ESCAPE);

    //   2) Backspacing "你好" must NEVER promote a single-char prefix ("你") into slot 0:
    //      with native correction enabled, only another full-length (2-char) word may take slot 0;
    //      with correction=false (when only one 2-char word exists), "你好" stays in slot 0.
    for (char c : std::string("nihao")) sendKey(eng, 10, s, c, c);
    auto cNiHao = sendKey(eng, 10, s, 0, VK_SPACE);
    ZG_CHECK(cNiHao.commitTextUTF8 == "你好");
    sendKey(eng, 10, s, 0, VK_BACK);
    sendKey(eng, 10, s, 0, VK_BACK);
    for (char c : std::string("nihao")) sendKey(eng, 10, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(zg::utf8Length(popup->lastState.candidates.front().text) == 2);
    sendKey(eng, 10, s, 0, VK_ESCAPE);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "page_size=5\n"
                         "delete_candidate_shortcut=both\n"
                         "full_shape=false\n"
                         "correction=false\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 10, s, c, c);
    auto cNiHaoExact = sendKey(eng, 10, s, 0, VK_SPACE);
    ZG_CHECK(cNiHaoExact.commitTextUTF8 == "你好");
    sendKey(eng, 10, s, 0, VK_BACK);
    sendKey(eng, 10, s, 0, VK_BACK);
    for (char c : std::string("nihao")) sendKey(eng, 10, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "你好");
    sendKey(eng, 10, s, 0, VK_ESCAPE);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "page_size=5\n"
                         "delete_candidate_shortcut=both\n"
                         "full_shape=false\n"));
    eng.onIdleTick();

    // (c) Ctrl+Delete blocks current top candidate and refreshes immediately
    for (char c : std::string("ceshi")) sendKey(eng, 10, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    const std::string topBefore = popup->lastState.candidates.front().text;
    auto delResp = sendKey(eng, 10, s, 0, VK_DELETE, kModCtrl);
    ZG_CHECK(delResp.eaten == 1 && popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text != topBefore);
    sendKey(eng, 10, s, 0, VK_ESCAPE);

    // (d) full_shape=true converts space/digits to full-width
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "full_shape=true\n"));
    eng.onIdleTick();
    auto fwDigit = sendKey(eng, 10, s, '1', '1');
    ZG_CHECK(fwDigit.eaten == 1 && fwDigit.commitTextUTF8 == "\xEF\xBC\x91");  // １
    auto fwSpace = sendKey(eng, 10, s, ' ', VK_SPACE);
    ZG_CHECK(fwSpace.eaten == 1 && fwSpace.commitTextUTF8 == "\xE3\x80\x80");  // 全角空格

    sendEnd(eng, 10, s);
  }

  // 6. Verify TypingStats flushed to disk
  {
    const zg::TypingStatsRepository repo(zg::typingStatsDir());
    const auto st = repo.read(zg::TypingStatsSession::defaultToday());
    ZG_CHECK(st.committed > 0 && st.keystrokes > 0 && st.commits > 0);
  }

  // 7. Verify show_tray_icon hot-reload callback & preservation across menu toggles
  {
    std::vector<bool> trayEvents;
    eng.setTrayVisibilityCallback([&trayEvents](bool visible) {
      trayEvents.push_back(visible);
    });
    ZG_CHECK(eng.showTrayIcon() == true);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "show_tray_icon=false\n"));
    eng.onIdleTick();
    ZG_CHECK(eng.showTrayIcon() == false);
    ZG_CHECK(trayEvents.size() == 1 && trayEvents.back() == false);

    // Menu toggle preserves show_tray_icon=false
    eng.toggleTraditionalFromMenu();
    ZG_CHECK(eng.showTrayIcon() == false);
    const std::string saved = zg::readFile(zg::settingsFilePath());
    ZG_CHECK(saved.find("show_tray_icon=false") != std::string::npos);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "show_tray_icon=true\n"));
    eng.onIdleTick();
    ZG_CHECK(eng.showTrayIcon() == true);
    ZG_CHECK(trayEvents.size() == 2 && trayEvents.back() == true);
    eng.setTrayVisibilityCallback({});
  }

  // 8. Verify switch_behavior on OP_RESET (commit_raw / commit_composing / commit_preview / clear)
  {
    const auto sendReset = [&](uint64_t connId, uint64_t sid) -> std::string {
      const auto f = encodeFrame(OP_RESET, kFlagNone, sid, {});
      MsgHeader h{};
      const uint8_t* pl = nullptr;
      size_t plLen = 0;
      ZG_CHECK(decodeBodyHeader(f.data() + 4, f.size() - 4, h, pl, plLen));
      const auto rf = eng.handleRequest(connId, h, pl, plLen);
      ZG_CHECK(!rf.empty());
      MsgHeader rh{};
      const uint8_t* rpl = nullptr;
      size_t rplLen = 0;
      ZG_CHECK(decodeBodyHeader(rf.data() + 4, rf.size() - 4, rh, rpl, rplLen));
      ResetResponse rr{};
      ZG_CHECK(decodeResetResponse(rpl, rplLen, rr));
      return rr.commitOrClearUTF8;
    };

    const uint64_t s = sendHello(eng, 11);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "switch_behavior=commit_raw\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 11, s, c, c);
    ZG_CHECK(sendReset(11, s) == "nihao");

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "switch_behavior=commit_composing\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 11, s, c, c);
    const std::string compOut = sendReset(11, s);
    ZG_CHECK(compOut == "ni'hao");

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "switch_behavior=commit_preview\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 11, s, c, c);
    ZG_CHECK(sendReset(11, s) == "你好");

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "switch_behavior=clear\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 11, s, c, c);
    ZG_CHECK(sendReset(11, s).empty());

    sendEnd(eng, 11, s);
  }

  // 9. Status bar click toggles work even with zero active sessions & carry into new sessions
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "chinese_punct=true\n"
                         "traditional=false\n"
                         "full_shape=false\n"));
    eng.onIdleTick();

    TrayMenuState latestSb{};
    int sbUpdates = 0;
    eng.setStatusBarCallbacks(
        [&](const TrayMenuState& st) {
          latestSb = st;
          ++sbUpdates;
        },
        {});
    ZG_CHECK(sbUpdates >= 1);
    ZG_CHECK(latestSb.asciiMode == false);
    ZG_CHECK(latestSb.chinesePunct == true);
    ZG_CHECK(latestSb.traditional == false);
    ZG_CHECK(latestSb.fullShape == false);

    // Toggle all 4 status bar modes with ZERO active TSF sessions
    eng.switchInputModeFromMenu(/*asciiMode=*/true, {});
    ZG_CHECK(eng.trayMenuStateThreadSafe().asciiMode == true);
    ZG_CHECK(latestSb.asciiMode == true);

    eng.toggleChinesePunctFromMenu();
    ZG_CHECK(latestSb.chinesePunct == false);

    eng.toggleTraditionalFromMenu();
    ZG_CHECK(latestSb.traditional == true);

    eng.toggleFullShapeFromMenu();
    ZG_CHECK(latestSb.fullShape == true);

    // A newly connected session inherits asciiMode=true + full_shape=true toggled on the status bar
    const uint64_t sAfter = sendHello(eng, 12);
    auto rEnFull = sendKey(eng, 12, sAfter, 'a', 'a');
    ZG_CHECK(rEnFull.eaten == 1 && rEnFull.asciiMode == 1 && rEnFull.commitTextUTF8 == "ａ");

    // Toggle full_shape back to half-width -> English letter passes through directly
    eng.toggleFullShapeFromMenu();
    ZG_CHECK(latestSb.fullShape == false);
    auto rEnHalf = sendKey(eng, 12, sAfter, 'a', 'a');
    ZG_CHECK(rEnHalf.eaten == 0 && rEnHalf.asciiMode == 1);

    // Toggle back to Chinese while active -> immediately composes Chinese
    eng.switchInputModeFromMenu(/*asciiMode=*/false, {});
    ZG_CHECK(latestSb.asciiMode == false);
    auto rZh = sendKey(eng, 12, sAfter, 'n', 'n');
    ZG_CHECK(rZh.eaten == 1 && rZh.asciiMode == 0);

    // Toggle to English mid-composition -> commits raw via pendingCommits and hides popup
    eng.switchInputModeFromMenu(/*asciiMode=*/true, {});
    ZG_CHECK(!popup->visible);
    {
      const auto f = encodeFrame(OP_POLL_PENDING_COMMIT, kFlagNone, sAfter, {});
      MsgHeader h{};
      const uint8_t* pl = nullptr;
      size_t plLen = 0;
      ZG_CHECK(decodeBodyHeader(f.data() + 4, f.size() - 4, h, pl, plLen));
      const auto rf = eng.handleRequest(12, h, pl, plLen);
      ZG_CHECK(!rf.empty());
      MsgHeader rh{};
      const uint8_t* rpl = nullptr;
      size_t rplLen = 0;
      ZG_CHECK(decodeBodyHeader(rf.data() + 4, rf.size() - 4, rh, rpl, rplLen));
      PollPendingCommitResponse pr{};
      ZG_CHECK(decodePollPendingCommitResponse(rpl, rplLen, pr));
      ZG_CHECK(pr.commitTextUTF8 == "n");
    }

    // Restore defaults cleanly (fullShape is already false)
    eng.switchInputModeFromMenu(/*asciiMode=*/false, {});
    eng.toggleChinesePunctFromMenu();
    eng.toggleTraditionalFromMenu();
    ZG_CHECK(latestSb.asciiMode == false && latestSb.chinesePunct == true &&
             latestSb.traditional == false && latestSb.fullShape == false);
    sendEnd(eng, 12, sAfter);
    eng.setStatusBarCallbacks({}, {});
  }

  // 10. Custom ascii_mode_shortcut (Shift_L / Ctrl / Ctrl+Space / none)
  {
    const uint64_t s = sendHello(eng, 13);

    // (a) Shift_L: left Shift tap toggles; right Shift tap does not
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "ascii_mode_shortcut=Shift_L\n"));
    eng.onIdleTick();
    auto lTap = sendKey(eng, 13, s, 0, VK_LSHIFT, kModShiftTap);
    ZG_CHECK(lTap.eaten == 1 && lTap.asciiMode == 1);
    auto rTap = sendKey(eng, 13, s, 0, VK_RSHIFT, kModShiftTap);
    ZG_CHECK(rTap.eaten == 0 && rTap.asciiMode == 1);
    auto lTapBack = sendKey(eng, 13, s, 0, VK_LSHIFT, kModShiftTap);
    ZG_CHECK(lTapBack.eaten == 1 && lTapBack.asciiMode == 0);

    // (b) Ctrl: Ctrl tap toggles; Shift tap does not
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "ascii_mode_shortcut=Ctrl\n"));
    eng.onIdleTick();
    auto shTap = sendKey(eng, 13, s, 0, VK_LSHIFT, kModShiftTap);
    ZG_CHECK(shTap.eaten == 0 && shTap.asciiMode == 0);
    auto ctrlTap = sendKey(eng, 13, s, 0, VK_LCONTROL, kModCtrlTap);
    ZG_CHECK(ctrlTap.eaten == 1 && ctrlTap.asciiMode == 1);
    auto ctrlRawDown = sendKey(eng, 13, s, 0, VK_RCONTROL, kModCtrl);
    ZG_CHECK(ctrlRawDown.eaten == 0);
    auto ctrlRawUp = sendKey(eng, 13, s, 0, VK_RCONTROL, kModKeyUp);
    ZG_CHECK(ctrlRawUp.eaten == 1 && ctrlRawUp.asciiMode == 0);

    // (c) Ctrl+Space combo: combo toggles; Shift tap does not
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "ascii_mode_shortcut=Ctrl+Space\n"));
    eng.onIdleTick();
    auto shIgnored = sendKey(eng, 13, s, 0, 0, kModShiftTap);
    ZG_CHECK(shIgnored.eaten == 0 && shIgnored.asciiMode == 0);
    auto csOn = sendKey(eng, 13, s, ' ', VK_SPACE, kModCtrl);
    ZG_CHECK(csOn.eaten == 1 && csOn.asciiMode == 1);
    auto csOff = sendKey(eng, 13, s, ' ', VK_SPACE, kModCtrl);
    ZG_CHECK(csOff.eaten == 1 && csOff.asciiMode == 0);

    // (d) none: neither Shift tap nor Ctrl tap toggles
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "ascii_mode_shortcut=none\n"));
    eng.onIdleTick();
    auto noneShift = sendKey(eng, 13, s, 0, 0, kModShiftTap);
    ZG_CHECK(noneShift.eaten == 0 && noneShift.asciiMode == 0);
    auto noneCtrl = sendKey(eng, 13, s, 0, 0, kModCtrlTap);
    ZG_CHECK(noneCtrl.eaten == 0 && noneCtrl.asciiMode == 0);

    // (e) full_shape_shortcut=Shift+Space & custom delete_candidate_shortcut=Ctrl+Alt+D
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "full_shape=false\n"
                         "full_shape_shortcut=Shift+Space\n"
                         "delete_candidate_shortcut=Ctrl+Alt+D\n"));
    eng.onIdleTick();
    auto fsToggleOn = sendKey(eng, 13, s, ' ', VK_SPACE, kModShift);
    ZG_CHECK(fsToggleOn.eaten == 1);
    auto fsDigit = sendKey(eng, 13, s, '1', '1');
    ZG_CHECK(fsDigit.eaten == 1 && fsDigit.commitTextUTF8 == "\xEF\xBC\x91");
    auto fsToggleOff = sendKey(eng, 13, s, ' ', VK_SPACE, kModShift);
    ZG_CHECK(fsToggleOff.eaten == 1);
    for (char c : std::string("nihao")) sendKey(eng, 13, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    const std::string delTopBefore = popup->lastState.candidates.front().text;
    auto customDel = sendKey(eng, 13, s, 'D', 'D', kModCtrl | kModAlt);
    ZG_CHECK(customDel.eaten == 1 && popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text != delTopBefore);
    sendKey(eng, 13, s, 0, VK_ESCAPE);

    // Restore default Shift
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "ascii_mode_shortcut=Shift\n"
                         "delete_candidate_shortcut=Ctrl+Delete\n"
                         "full_shape_shortcut=none\n"));
    eng.onIdleTick();
    sendEnd(eng, 13, s);
  }

  // 11. Arrow-key candidate selection (Horizontal Left/Right, Vertical Up/Down, cross-page, Space/Punct commit, Ctrl+Delete, paging priority)
  {
    const uint64_t s = sendHello(eng, 14);

    // (a) Horizontal mode: Right/Left moves highlightedIndex across page boundary; Up/Down swallowed; Space commits highlighted
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "skin_orientation=horizontal\n"
                         "page_size=3\n"
                         "page_prev_shortcuts=Minus\n"
                         "page_next_shortcuts=Equal\n"
                         "delete_candidate_shortcut=Ctrl+Delete\n"));
    eng.onIdleTick();
    // Idle arrows pass through
    auto idleLeft = sendKey(eng, 14, s, 0, VK_LEFT);
    ZG_CHECK(idleLeft.eaten == 0);
    for (char c : std::string("ni")) sendKey(eng, 14, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() == 3);
    ZG_CHECK(popup->lastState.page == 0 && popup->lastState.highlightedIndex == 0);

    // Up/Down swallowed in horizontal mode without moving highlight
    auto hUp = sendKey(eng, 14, s, 0, VK_UP);
    ZG_CHECK(hUp.eaten == 1 && popup->lastState.highlightedIndex == 0);
    auto hDown = sendKey(eng, 14, s, 0, VK_DOWN);
    ZG_CHECK(hDown.eaten == 1 && popup->lastState.highlightedIndex == 0);

    // Move right 3 times: 0->1->2->(page 1, idx 0)
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1);
    ZG_CHECK(popup->lastState.page == 0 && popup->lastState.highlightedIndex == 1);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1);
    ZG_CHECK(popup->lastState.page == 0 && popup->lastState.highlightedIndex == 2);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1);
    ZG_CHECK(popup->lastState.page == 1 && popup->lastState.highlightedIndex == 0);
    const std::string page1First = popup->lastState.candidates[0].text;

    // Move left back to page 0 last item, then right back to page 1 item 0 and Space commits it
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_LEFT).eaten == 1);
    ZG_CHECK(popup->lastState.page == 0 && popup->lastState.highlightedIndex == 2);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1);
    ZG_CHECK(popup->lastState.page == 1 && popup->lastState.highlightedIndex == 0);
    auto spaceCommit = sendKey(eng, 14, s, ' ', VK_SPACE);
    ZG_CHECK(spaceCommit.eaten == 1 && spaceCommit.commitTextUTF8 == page1First);

    // Punctuation commits highlighted candidate + punctuation
    for (char c : std::string("ni")) sendKey(eng, 14, s, c, c);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1);
    ZG_CHECK(popup->lastState.highlightedIndex == 1);
    const std::string secondCand = popup->lastState.candidates[1].text;
    auto punctCommit = sendKey(eng, 14, s, ',', VK_OEM_COMMA);
    ZG_CHECK(punctCommit.eaten == 1 &&
             punctCommit.commitTextUTF8 == secondCand + "\xEF\xBC\x8C");

    // Ctrl+Delete deletes highlighted multi-char candidate (2+ Hanzi word)
    for (char c : std::string("shijie")) sendKey(eng, 14, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1);
    ZG_CHECK(popup->lastState.highlightedIndex == 1);
    const std::string secondWord = popup->lastState.candidates[1].text;
    auto delSecond = sendKey(eng, 14, s, 0, VK_DELETE, kModCtrl);
    ZG_CHECK(delSecond.eaten == 1 && popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(popup->lastState.candidates[1].text != secondWord);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_ESCAPE).eaten == 1);

    // (b) Vertical mode: Down/Up moves highlightedIndex; Left/Right swallowed
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "skin_orientation=vertical\n"
                         "page_size=3\n"
                         "page_prev_shortcuts=Minus\n"
                         "page_next_shortcuts=Equal\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 14, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.highlightedIndex == 0);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_LEFT).eaten == 1 && popup->lastState.highlightedIndex == 0);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_RIGHT).eaten == 1 && popup->lastState.highlightedIndex == 0);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_DOWN).eaten == 1 && popup->lastState.highlightedIndex == 1);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_UP).eaten == 1 && popup->lastState.highlightedIndex == 0);
    sendKey(eng, 14, s, 0, VK_ESCAPE);

    // (c) Configured paging shortcuts (Up/Down) take priority over vertical candidate movement
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "skin_orientation=vertical\n"
                         "page_size=3\n"
                         "page_prev_shortcuts=Up\n"
                         "page_next_shortcuts=Down\n"));
    eng.onIdleTick();
    for (char c : std::string("nihao")) sendKey(eng, 14, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.page == 0);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_DOWN).eaten == 1);
    ZG_CHECK(popup->lastState.page == 1 && popup->lastState.highlightedIndex == 0);
    ZG_CHECK(sendKey(eng, 14, s, 0, VK_UP).eaten == 1);
    ZG_CHECK(popup->lastState.page == 0 && popup->lastState.highlightedIndex == 0);
    sendKey(eng, 14, s, 0, VK_ESCAPE);

    // Restore defaults cleanly
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "skin_orientation=horizontal\n"
                         "page_size=9\n"
                         "page_prev_shortcuts=Minus\n"
                         "page_next_shortcuts=Equal\n"
                         "ascii_mode_shortcut=Shift\n"
                         "delete_candidate_shortcut=Ctrl+Delete\n"
                         "full_shape_shortcut=none\n"));
    eng.onIdleTick();
    sendEnd(eng, 14, s);
  }

  // 15. End-to-end learning: newly composed OOV phrase ("鱼八股"), punctuation commit, and single char
  {
    const uint64_t s = sendHello(eng, 15);
    sendFocus(eng, 15, s, true);

    auto pickWordOnAnyPage = [&](const std::string& target) -> std::string {
      for (int pageAttempt = 0; pageAttempt < 20; ++pageAttempt) {
        for (size_t i = 0; i < popup->lastState.candidates.size(); ++i) {
          if (popup->lastState.candidates[i].text == target) {
            const char key = static_cast<char>('1' + i);
            auto resp = sendKey(eng, 15, s, key, key);
            ZG_CHECK(resp.eaten == 1);
            return resp.commitTextUTF8;
          }
        }
        auto next = sendKey(eng, 15, s, '=', VK_OEM_PLUS);
        if (next.eaten != 1) break;
      }
      return {};
    };

    // (a) Type "yubagu", pick "鱼", then pick "八股" -> commits "鱼八股"
    for (char c : std::string("yubagu")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    (void)pickWordOnAnyPage("\xE9\xB1\xBC");  // 鱼
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    const std::string committedPhrase = pickWordOnAnyPage("\xE5\x85\xAB\xE8\x82\xA1");  // 八股
    ZG_CHECK(committedPhrase == "\xE9\xB1\xBC\xE5\x85\xAB\xE8\x82\xA1");  // 鱼八股

    // Retype "yubagu": "鱼八股" must appear immediately on page 1 at slot #1
    for (char c : std::string("yubagu")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(popup->lastState.candidates[0].text == "\xE9\xB1\xBC\xE5\x85\xAB\xE8\x82\xA1");
    sendKey(eng, 15, s, 0, VK_ESCAPE);

    // (b) Type "yubaba", pick "鱼", then commit "爸爸" via ',' -> also learns "鱼爸爸"
    for (char c : std::string("yubaba")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    (void)pickWordOnAnyPage("\xE9\xB1\xBC");  // 鱼
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    auto punctComposed = sendKey(eng, 15, s, ',', VK_OEM_COMMA);
    ZG_CHECK(punctComposed.eaten == 1 &&
             punctComposed.commitTextUTF8 == "\xE9\xB1\xBC\xE7\x88\xB8\xE7\x88\xB8\xEF\xBC\x8C");  // 鱼爸爸，
    for (char c : std::string("yubaba")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(popup->lastState.candidates[0].text == "\xE9\xB1\xBC\xE7\x88\xB8\xE7\x88\xB8");  // 鱼爸爸
    sendKey(eng, 15, s, 0, VK_ESCAPE);

    // (c) Single character learning: "鱼" was picked twice during partial selection so it's now at slot #1 on "yu";
    // and picking a fresh low-freq character once from page 2 on "ma" protects system top at slot #1
    // while promoting the freshly picked character to the 30-min slot #2 hot-slot!
    for (char c : std::string("yu")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(popup->lastState.candidates[0].text == "\xE9\xB1\xBC");  // 鱼
    sendKey(eng, 15, s, 0, VK_ESCAPE);

    // Finish sentence with '。' so preceding context is empty before measuring pure learned ranking
    sendKey(eng, 15, s, '.', VK_OEM_PERIOD);
    for (char c : std::string("ma")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    const std::string originalTopMa = popup->lastState.candidates[0].text;
    ZG_CHECK(sendKey(eng, 15, s, '=', VK_OEM_PLUS).eaten == 1);
    ZG_CHECK(popup->lastState.page == 1 && !popup->lastState.candidates.empty());
    const std::string page2Char = popup->lastState.candidates[0].text;
    ZG_CHECK(page2Char != originalTopMa);
    auto pickChar = sendKey(eng, 15, s, '1', '1');
    ZG_CHECK(pickChar.eaten == 1 && pickChar.commitTextUTF8 == page2Char);
    sendKey(eng, 15, s, '.', VK_OEM_PERIOD);

    // Retype "ma" in a fresh sentence: system top stays protected at slot #1, freshly picked page-2 char rises to slot #2 hot-slot!
    for (char c : std::string("ma")) sendKey(eng, 15, s, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(popup->lastState.candidates[0].text == originalTopMa);
    ZG_CHECK(popup->lastState.candidates[1].text == page2Char);
    sendKey(eng, 15, s, 0, VK_ESCAPE);

    sendEnd(eng, 15, s);
  }

  // 16. Partial emoji selection keeps remaining syllables in preedit (both Flypy & Full Pinyin)
  {
    const std::string kBookEmoji = "\xF0\x9F\x93\x96";          // 📖
    const std::string kZaiNa = "\xE5\x9C\xA8\xE5\x93\xAA";      // 在哪

    auto pickTargetOnAnyPage = [&](uint64_t conn, uint64_t sid, const std::string& target,
                                   KeyEventResponse& outResp) -> bool {
      for (int pageAttempt = 0; pageAttempt < 20; ++pageAttempt) {
        for (size_t i = 0; i < popup->lastState.candidates.size(); ++i) {
          if (popup->lastState.candidates[i].text == target) {
            const char key = static_cast<char>('1' + i);
            outResp = sendKey(eng, conn, sid, key, key);
            return true;
          }
        }
        auto next = sendKey(eng, conn, sid, '=', VK_OEM_PLUS);
        if (next.eaten != 1) break;
      }
      return false;
    };

    // (a) Flypy double pinyin: "uuzdna" (书在哪) -> pick 📖 -> preedit keeps "📖zd'na" -> pick "在哪" -> commits "📖在哪"
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_flypy\n"
                         "emoji=true\n"
                         "page_size=9\n"));
    eng.onIdleTick();
    const uint64_t sFly = sendHello(eng, 16);
    sendFocus(eng, 16, sFly, true);
    for (char c : std::string("uuzdna")) sendKey(eng, 16, sFly, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    KeyEventResponse pickEmojiResp{};
    ZG_CHECK(pickTargetOnAnyPage(16, sFly, kBookEmoji, pickEmojiResp));
    ZG_CHECK(pickEmojiResp.eaten == 1);
    ZG_CHECK(pickEmojiResp.commitTextUTF8.empty());
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.preedit == kBookEmoji + "zd'na");

    KeyEventResponse pickRestResp{};
    ZG_CHECK(pickTargetOnAnyPage(16, sFly, kZaiNa, pickRestResp));
    ZG_CHECK(pickRestResp.eaten == 1);
    ZG_CHECK(pickRestResp.commitTextUTF8 == kBookEmoji + kZaiNa);
    ZG_CHECK(!popup->visible);

    // (b) Enter (commitRaw) after partial emoji selection preserves emoji prefix ("📖zdna")
    for (char c : std::string("uuzdna")) sendKey(eng, 16, sFly, c, c);
    ZG_CHECK(pickTargetOnAnyPage(16, sFly, kBookEmoji, pickEmojiResp));
    ZG_CHECK(popup->visible && popup->lastState.preedit == kBookEmoji + "zd'na");
    auto rawEnter = sendKey(eng, 16, sFly, 0, VK_RETURN);
    ZG_CHECK(rawEnter.eaten == 1);
    ZG_CHECK(rawEnter.commitTextUTF8 == kBookEmoji + "zdna");
    ZG_CHECK(!popup->visible);

    // (c) Single syllable "uu" -> pick 📖 commits immediately
    for (char c : std::string("uu")) sendKey(eng, 16, sFly, c, c);
    ZG_CHECK(pickTargetOnAnyPage(16, sFly, kBookEmoji, pickEmojiResp));
    ZG_CHECK(pickEmojiResp.eaten == 1 && pickEmojiResp.commitTextUTF8 == kBookEmoji);
    ZG_CHECK(!popup->visible);

    sendEnd(eng, 16, sFly);

    // (d) Full pinyin: "shuzaina" -> pick 📖 -> preedit keeps "📖zai'na" -> pick "在哪" -> commits "📖在哪"
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "emoji=true\n"
                         "page_size=9\n"));
    eng.onIdleTick();
    const uint64_t sFull = sendHello(eng, 17);
    sendFocus(eng, 17, sFull, true);
    for (char c : std::string("shuzaina")) sendKey(eng, 17, sFull, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(pickTargetOnAnyPage(17, sFull, kBookEmoji, pickEmojiResp));
    ZG_CHECK(pickEmojiResp.eaten == 1 && pickEmojiResp.commitTextUTF8.empty());
    ZG_CHECK(popup->visible && popup->lastState.preedit == kBookEmoji + "zai'na");
    ZG_CHECK(pickTargetOnAnyPage(17, sFull, kZaiNa, pickRestResp));
    ZG_CHECK(pickRestResp.eaten == 1 && pickRestResp.commitTextUTF8 == kBookEmoji + kZaiNa);
    ZG_CHECK(!popup->visible);

    sendEnd(eng, 17, sFull);
  }

  // 17. Real editor surrounding context, per-app CN/EN memory, and InputScope forced ASCII
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "correction=false\n"
                         "mixed_input=false\n"));
    eng.onIdleTick();

    // (a) Real editor surrounding context drives candidate ranking without prior Rime commits
    const uint64_t sDoc = sendHello(eng, 18, 0, 0, "notepad.exe");
    sendFocus(eng, 18, sDoc, 1, "notepad.exe", kInputScopeNone);
    // First key carries editor surrounding text "我们要尊重", subsequent keys carry empty (mid-word)
    sendKey(eng, 18, sDoc, 's', 's', 0, "我们要尊重", "");
    for (char c : std::string("hishi")) sendKey(eng, 18, sDoc, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "事实");
    sendKey(eng, 18, sDoc, 0, VK_ESCAPE);

    // Switching editor context to "我来" ranks "试试" at #1
    sendKey(eng, 18, sDoc, 's', 's', 0, "我来", "");
    for (char c : std::string("hishi")) sendKey(eng, 18, sDoc, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text == "试试");
    sendKey(eng, 18, sDoc, 0, VK_ESCAPE);
    sendEnd(eng, 18, sDoc);

    // (b) Terminal / IDE apps default to EN; manual Shift remembers per-app preference
    const uint64_t sTerm = sendHello(eng, 19, 0, 0, "WindowsTerminal.exe");
    const uint64_t sCode = sendHello(eng, 20, 0, 0, "Code.exe");
    const uint64_t sChat = sendHello(eng, 21, 0, 0, "WeChat.exe");
    const uint64_t sMacTerm = sendHello(eng, 22, 0, 0, "com.apple.Terminal");

    auto rTerm = sendKey(eng, 19, sTerm, 'a', 'a');
    ZG_CHECK(rTerm.eaten == 0 && rTerm.asciiMode == 1);
    auto rCode = sendKey(eng, 20, sCode, 'a', 'a');
    ZG_CHECK(rCode.eaten == 0 && rCode.asciiMode == 1);
    auto rMac = sendKey(eng, 22, sMacTerm, 'a', 'a');
    ZG_CHECK(rMac.eaten == 0 && rMac.asciiMode == 1);
    auto rChat = sendKey(eng, 21, sChat, 'n', 'n');
    ZG_CHECK(rChat.eaten == 1 && rChat.asciiMode == 0);
    sendKey(eng, 21, sChat, 0, VK_ESCAPE);

    // Manual Shift inside Code.exe switches to CN and persists across a new Code.exe session
    auto shiftCode = sendKey(eng, 20, sCode, 0, 0, kModShiftTap);
    ZG_CHECK(shiftCode.eaten == 1 && shiftCode.asciiMode == 0);
    const uint64_t sCode2 = sendHello(eng, 23, 0, 0, "code.exe");
    auto rCode2 = sendKey(eng, 23, sCode2, 'n', 'n');
    ZG_CHECK(rCode2.eaten == 1 && rCode2.asciiMode == 0);
    sendKey(eng, 23, sCode2, 0, VK_ESCAPE);
    // WindowsTerminal.exe still defaults to EN
    const uint64_t sTerm2 = sendHello(eng, 24, 0, 0, "windowsterminal.exe");
    auto rTerm2 = sendKey(eng, 24, sTerm2, 'a', 'a');
    ZG_CHECK(rTerm2.eaten == 0 && rTerm2.asciiMode == 1);

    sendEnd(eng, 19, sTerm);
    sendEnd(eng, 20, sCode);
    sendEnd(eng, 21, sChat);
    sendEnd(eng, 22, sMacTerm);
    sendEnd(eng, 23, sCode2);
    sendEnd(eng, 24, sTerm2);

    // (c) InputScope forced temporary ASCII (URL / Email / Number / Password) and restore
    const uint64_t sBrowser = sendHello(eng, 25, 0, 0, "chrome.exe");
    sendFocus(eng, 25, sBrowser, 1, "chrome.exe", kInputScopeNone);
    auto rNormal = sendKey(eng, 25, sBrowser, 'n', 'n');
    ZG_CHECK(rNormal.eaten == 1 && rNormal.asciiMode == 0);
    sendKey(eng, 25, sBrowser, 0, VK_ESCAPE);

    // Focusing URL bar forces temporary ASCII
    sendFocus(eng, 25, sBrowser, 1, "chrome.exe", kInputScopeUrl);
    auto rUrl = sendKey(eng, 25, sBrowser, 'h', 'h');
    ZG_CHECK(rUrl.eaten == 0 && rUrl.asciiMode == 1);

    // Focusing Password field forces ASCII and suppresses context caching
    sendFocus(eng, 25, sBrowser, 1, "chrome.exe", kInputScopePassword);
    auto rPwd = sendKey(eng, 25, sBrowser, 's', 's', 0, "我们要尊重", "");
    ZG_CHECK(rPwd.eaten == 0 && rPwd.asciiMode == 1);

    // Leaving scope back to normal field restores CN mode cleanly
    sendFocus(eng, 25, sBrowser, 1, "chrome.exe", kInputScopeNone);
    auto rRestored = sendKey(eng, 25, sBrowser, 'n', 'n');
    ZG_CHECK(rRestored.eaten == 1 && rRestored.asciiMode == 0);
    sendKey(eng, 25, sBrowser, 0, VK_ESCAPE);

    sendEnd(eng, 25, sBrowser);
  }

  // 18. Wave 2B desktop intelligence wiring: 1-shot ContextualRegret, SmartHelpers, rightContext & TopicCache
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "correction=false\n"
                         "mixed_input=false\n"));
    eng.onIdleTick();

    const uint64_t sIntel = sendHello(eng, 26, 0, 0, "notepad.exe");
    sendFocus(eng, 26, sIntel, 1, "notepad.exe", kInputScopeNone);

    // (a) SmartHelpers: typing "riqi" keeps "日期" at slot #1 and injects formatted date at slot #2
    for (char c : std::string("riqi")) sendKey(eng, 26, sIntel, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    ZG_CHECK(popup->lastState.candidates[0].text == "\xE6\x97\xA5\xE6\x9C\x9F");  // 日期
    ZG_CHECK(popup->lastState.candidates[1].text.find("\xE5\xB9\xB4") != std::string::npos ||
             popup->lastState.candidates[1].text.find('-') != std::string::npos);
    sendKey(eng, 26, sIntel, 0, VK_ESCAPE);

    // (b) 1-shot ContextualRegret: commit slot #1, backspace-delete it, pick slot #2, commit intervening word,
    // then retype same code in same context -> replacement stays at #1!
    sendKey(eng, 26, sIntel, 'j', 'j', 0, "\xE4\xBB\x8A\xE5\xA4\xA9", "");  // 今天
    for (char c : std::string("iashi")) sendKey(eng, 26, sIntel, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    const std::string wrongTop = popup->lastState.candidates[0].text;
    const std::string rightAlt = popup->lastState.candidates[1].text;
    ZG_CHECK(wrongTop != rightAlt);
    auto cWrong = sendKey(eng, 26, sIntel, ' ', VK_SPACE);
    ZG_CHECK(cWrong.eaten == 1 && cWrong.commitTextUTF8 == wrongTop);
    // Backspace out the 2-char committed word
    sendKey(eng, 26, sIntel, 0, VK_BACK);
    sendKey(eng, 26, sIntel, 0, VK_BACK);
    // Retype "jiashi" and pick the replacement (already demoted to #1 or pick it explicitly)
    sendKey(eng, 26, sIntel, 'j', 'j', 0, "\xE4\xBB\x8A\xE5\xA4\xA9", "");
    for (char c : std::string("iashi")) sendKey(eng, 26, sIntel, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    size_t rightSlot = 0;
    for (size_t i = 0; i < popup->lastState.candidates.size(); ++i) {
      if (popup->lastState.candidates[i].text == rightAlt) {
        rightSlot = i;
        break;
      }
    }
    const char pickDigit = static_cast<char>('1' + rightSlot);
    auto cRight = sendKey(eng, 26, sIntel, pickDigit, pickDigit);
    ZG_CHECK(cRight.eaten == 1 && cRight.commitTextUTF8 == rightAlt);
    // Commit an intervening unrelated sentence to clear ephemeral BackspaceDemoteTracker
    for (char c : std::string("haode")) sendKey(eng, 26, sIntel, c, c);
    sendKey(eng, 26, sIntel, ' ', VK_SPACE);
    sendKey(eng, 26, sIntel, '.', VK_OEM_PERIOD);
    // Retype "jiashi" under same context "今天": ContextualRegret keeps rightAlt at #1!
    sendKey(eng, 26, sIntel, 'j', 'j', 0, "\xE4\xBB\x8A\xE5\xA4\xA9", "");
    for (char c : std::string("iashi")) sendKey(eng, 26, sIntel, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == rightAlt);
    sendKey(eng, 26, sIntel, 0, VK_ESCAPE);

    // (c) Bidirectional rightContext passed through OP_KEY_EVENT disambiguates candidates
    sendKey(eng, 26, sIntel, 's', 's', 0, "\xE6\x88\x91\xE4\xBB\xAC\xE8\xA6\x81", "\xE8\xBF\x99\xE4\xB8\xAA\xE6\x96\xB9\xE6\xA1\x88");
    for (char c : std::string("hishi")) sendKey(eng, 26, sIntel, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "\xE5\xAE\x9E\xE6\x96\xBD");  // 实施 (我们要__这个方案)
    sendKey(eng, 26, sIntel, 0, VK_ESCAPE);

    sendEnd(eng, 26, sIntel);
  }

  // 19. Pangu auto-spacing toggle: default OFF, opt-in ON, suppressed in CodeTerminal
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "mixed_input=true\n"
                         "skin_preset=qingci\n"));
    eng.onIdleTick();
    // Default OFF: committing Chinese after ASCII "Python" does NOT insert leading space
    const uint64_t sOff = sendHello(eng, 27, 0, 0, "notepad.exe");
    sendFocus(eng, 27, sOff, 1, "notepad.exe", kInputScopeNone);
    sendKey(eng, 27, sOff, 'c', 'c', 0, "Python", "");
    for (char c : std::string("eshi")) sendKey(eng, 27, sOff, c, c);
    auto cOff = sendKey(eng, 27, sOff, ' ', VK_SPACE);
    ZG_CHECK(cOff.eaten == 1 && !cOff.commitTextUTF8.empty() &&
             cOff.commitTextUTF8[0] != ' ');
    sendEnd(eng, 27, sOff);

    // Explicitly enabled: committing Chinese after ASCII "Python" inserts a single leading space
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "mixed_input=true\n"
                         "pangu_auto_space=true\n"
                         "skin_preset=qingci\n"));
    eng.onIdleTick();
    const uint64_t sOn = sendHello(eng, 28, 0, 0, "notepad.exe");
    sendFocus(eng, 28, sOn, 1, "notepad.exe", kInputScopeNone);
    sendKey(eng, 28, sOn, 'c', 'c', 0, "Python", "");
    for (char c : std::string("eshi")) sendKey(eng, 28, sOn, c, c);
    auto cOn = sendKey(eng, 28, sOn, ' ', VK_SPACE);
    ZG_CHECK(cOn.eaten == 1 && cOn.commitTextUTF8.size() > 1 &&
             cOn.commitTextUTF8[0] == ' ');
    sendEnd(eng, 28, sOn);

    // Even when enabled and manually in CN mode, CodeTerminal (code.exe) suppresses auto-spacing
    const uint64_t sCode = sendHello(eng, 29, 0, 0, "code.exe");
    sendFocus(eng, 29, sCode, 1, "code.exe", kInputScopeNone);
    sendKey(eng, 29, sCode, 'c', 'c', 0, "Python", "");
    for (char c : std::string("eshi")) sendKey(eng, 29, sCode, c, c);
    auto cCode = sendKey(eng, 29, sCode, ' ', VK_SPACE);
    ZG_CHECK(cCode.eaten == 1 && !cCode.commitTextUTF8.empty() &&
             cCode.commitTextUTF8[0] != ' ');
    sendEnd(eng, 29, sCode);

    // Full bidirectional Pangu live user flows (with empty surrounding text to verify tracked context too!):
    {
      const uint64_t sLive = sendHello(eng, 290, 0, 0, "notepad.exe");
      sendFocus(eng, 290, sLive, 1, "notepad.exe", kInputScopeNone);

      // (1) 你好 -> raw Enter `pangu` -> 的 => `你好 pangu 的` (BOTH left & right!)
      std::string doc1;
      for (char c : std::string("nihao")) sendKey(eng, 290, sLive, c, c);
      doc1 += sendKey(eng, 290, sLive, ' ', VK_SPACE).commitTextUTF8;
      for (char c : std::string("pangu")) sendKey(eng, 290, sLive, c, c);
      doc1 += sendKey(eng, 290, sLive, 0, VK_RETURN).commitTextUTF8;
      for (char c : std::string("de")) sendKey(eng, 290, sLive, c, c);
      doc1 += sendKey(eng, 290, sLive, ' ', VK_SPACE).commitTextUTF8;
      ZG_CHECK(doc1 == "\xE4\xBD\xA0\xE5\xA5\xBD pangu \xE7\x9A\x84");  // 你好 pangu 的

      // Reset context via navigation key
      sendKey(eng, 290, sLive, 0, VK_END);

      // (2) 你好 -> direct digits `123` -> 个 => `你好 123 个`
      std::string doc2;
      for (char c : std::string("nihao")) sendKey(eng, 290, sLive, c, c);
      doc2 += sendKey(eng, 290, sLive, ' ', VK_SPACE).commitTextUTF8;
      for (char d : std::string("123")) {
        auto r = sendKey(eng, 290, sLive, static_cast<uint16_t>(d), static_cast<uint16_t>(d));
        if (r.eaten) {
          doc2 += r.commitTextUTF8;
        } else {
          doc2.push_back(d);
        }
      }
      for (char c : std::string("ge")) sendKey(eng, 290, sLive, c, c);
      doc2 += sendKey(eng, 290, sLive, ' ', VK_SPACE).commitTextUTF8;
      ZG_CHECK(doc2 == "\xE4\xBD\xA0\xE5\xA5\xBD 123 \xE4\xB8\xAA");  // 你好 123 个

      sendKey(eng, 290, sLive, 0, VK_END);

      // (3) 你好 -> ASCII mode `abc` -> CN `世界` => `你好 abc 世界`
      std::string doc3;
      for (char c : std::string("nihao")) sendKey(eng, 290, sLive, c, c);
      doc3 += sendKey(eng, 290, sLive, ' ', VK_SPACE).commitTextUTF8;
      auto toEn = sendKey(eng, 290, sLive, 0, 0, kModShiftTap);
      ZG_CHECK(toEn.eaten == 1 && toEn.asciiMode == 1);
      for (char a : std::string("abc")) {
        auto r = sendKey(eng, 290, sLive, static_cast<uint16_t>(a),
                         static_cast<uint16_t>(a - 'a' + 'A'));
        if (r.eaten) {
          doc3 += r.commitTextUTF8;
        } else {
          doc3.push_back(a);
        }
      }
      auto toZh = sendKey(eng, 290, sLive, 0, 0, kModShiftTap);
      ZG_CHECK(toZh.eaten == 1 && toZh.asciiMode == 0);
      for (char c : std::string("shijie")) sendKey(eng, 290, sLive, c, c);
      doc3 += sendKey(eng, 290, sLive, ' ', VK_SPACE).commitTextUTF8;
      ZG_CHECK(doc3 == "\xE4\xBD\xA0\xE5\xA5\xBD abc \xE4\xB8\x96\xE7\x95\x8C");  // 你好 abc 世界

      sendKey(eng, 290, sLive, 0, VK_END);

      // (4) Mid-sentence insert: `你好|世界` + Shift+GitHub => `" GitHub "` -> `你好 GitHub 世界`
      sendKey(eng, 290, sLive, 'G', 'G', kModShift, "\xE4\xBD\xA0\xE5\xA5\xBD",
              "\xE4\xB8\x96\xE7\x95\x8C");
      for (char c : std::string("it")) sendKey(eng, 290, sLive, c, c);
      sendKey(eng, 290, sLive, 'H', 'H', kModShift);
      for (char c : std::string("ub")) sendKey(eng, 290, sLive, c, c);
      auto midCommit = sendKey(eng, 290, sLive, 0, VK_RETURN);
      ZG_CHECK(midCommit.eaten == 1 && midCommit.commitTextUTF8 == " GitHub ");

      // (5) URL / password scope suppresses direct-key & commit Pangu spaces completely
      sendFocus(eng, 290, sLive, 1, "chrome.exe", kInputScopeUrl);
      auto urlA = sendKey(eng, 290, sLive, 'a', 'A', 0, "\xE4\xBD\xA0\xE5\xA5\xBD", "");
      ZG_CHECK(urlA.eaten == 0 && urlA.commitTextUTF8.empty());
      sendFocus(eng, 290, sLive, 1, "chrome.exe", kInputScopePassword);
      auto pwd1 = sendKey(eng, 290, sLive, '1', '1', 0, "\xE4\xBD\xA0\xE5\xA5\xBD", "");
      ZG_CHECK(pwd1.eaten == 0 && pwd1.commitTextUTF8.empty());

      sendEnd(eng, 290, sLive);
    }
  }

  // 20. Abbreviation toggle: full_pinyin_abbrev defaults true, double_pinyin_abbrev defaults false;
  //     toggling double_pinyin_abbrev=true enables flypy udyx -> 稍等一下 cleanly via hot-reload redeploy
  {
    // (a) Verify default settings persistence (full_pinyin_abbrev=true, double_pinyin_abbrev=false)
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_flypy\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"
                         "mixed_input=false\n"));
    const zg::Settings defSettings = zg::Settings::load();
    ZG_CHECK(defSettings.fullPinyinAbbrev == true);
    ZG_CHECK(defSettings.doublePinyinAbbrev == false);
    ZG_CHECK(defSettings.abbrevEnabledFor(false) == true);
    ZG_CHECK(defSettings.abbrevEnabledFor(true) == false);

    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);

    const std::filesystem::path flypyCustomYaml =
        zg::utf8Path(zg::userDir() + "/zheguang_flypy.custom.yaml");
    const std::filesystem::path pinyinCustomYaml =
        zg::utf8Path(zg::userDir() + "/zheguang_pinyin.custom.yaml");
    ZG_CHECK(!std::filesystem::exists(flypyCustomYaml));
    ZG_CHECK(!std::filesystem::exists(pinyinCustomYaml));

    const uint64_t sAbbrev = sendHello(eng, 30, 0, 0, "notepad.exe");
    sendFocus(eng, 30, sAbbrev, 1, "notepad.exe", kInputScopeNone);
    // 断句清空上一测试段残留的 precedingContext，验证无上文双拼简拼首选
    sendKey(eng, 30, sAbbrev, '.', VK_OEM_PERIOD);

    const auto hasCandidate = [&](const std::string& target) -> bool {
      for (const auto& c : popup->lastState.candidates) {
        if (c.text == target) return true;
      }
      return false;
    };

    // (b) Default Double Pinyin has abbrev OFF: flypy "udyx" must NOT produce "稍等一下"
    for (char c : std::string("udyx")) sendKey(eng, 30, sAbbrev, c, c);
    ZG_CHECK(!hasCandidate("\xE7\xA8\x8D\xE7\xAD\x89\xE4\xB8\x80\xE4\xB8\x8B"));  // 稍等一下
    sendKey(eng, 30, sAbbrev, 0, VK_ESCAPE);

    // (c) Turn on double_pinyin_abbrev=true -> writes flypy .custom.yaml & redeploys -> "udyx" yields "稍等一下"
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_flypy\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"
                         "mixed_input=false\n"
                         "double_pinyin_abbrev=true\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    ZG_CHECK(std::filesystem::exists(flypyCustomYaml));
    ZG_CHECK(zg::readFile(zg::pathToUtf8(flypyCustomYaml))
                 .find("- abbrev/^([a-z]).+$/$1/") != std::string::npos);

    for (char c : std::string("udyx")) sendKey(eng, 30, sAbbrev, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates.front().text ==
             "\xE7\xA8\x8D\xE7\xAD\x89\xE4\xB8\x80\xE4\xB8\x8B");  // 稍等一下
    sendKey(eng, 30, sAbbrev, 0, VK_ESCAPE);

    // (d) Turn double_pinyin_abbrev back off -> deletes flypy .custom.yaml -> "udyx" no longer yields "稍等一下"
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_flypy\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"
                         "mixed_input=false\n"
                         "double_pinyin_abbrev=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    ZG_CHECK(!std::filesystem::exists(flypyCustomYaml));
    for (char c : std::string("udyx")) sendKey(eng, 30, sAbbrev, c, c);
    ZG_CHECK(!hasCandidate("\xE7\xA8\x8D\xE7\xAD\x89\xE4\xB8\x80\xE4\xB8\x8B"));  // 稍等一下
    sendKey(eng, 30, sAbbrev, 0, VK_ESCAPE);

    // (e) Full Pinyin default abbrev ON ("nh" -> "你好"), turning full_pinyin_abbrev=false disables it cleanly
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"
                         "mixed_input=false\n"
                         "full_pinyin_abbrev=true\n"
                         "double_pinyin_abbrev=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    for (char c : std::string("nh")) sendKey(eng, 30, sAbbrev, c, c);
    ZG_CHECK(popup->visible && hasCandidate("\xE4\xBD\xA0\xE5\xA5\xBD"));  // 你好
    sendKey(eng, 30, sAbbrev, 0, VK_ESCAPE);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"
                         "mixed_input=false\n"
                         "full_pinyin_abbrev=false\n"
                         "double_pinyin_abbrev=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    ZG_CHECK(std::filesystem::exists(pinyinCustomYaml));
    ZG_CHECK(zg::readFile(zg::pathToUtf8(pinyinCustomYaml)).find("abbrev/") ==
             std::string::npos);
    for (char c : std::string("nh")) sendKey(eng, 30, sAbbrev, c, c);
    ZG_CHECK(!hasCandidate("\xE4\xBD\xA0\xE5\xA5\xBD"));  // 你好
    sendKey(eng, 30, sAbbrev, 0, VK_ESCAPE);
    // Full spelling "nihao" still works normally when abbrev is OFF
    for (char c : std::string("nihao")) sendKey(eng, 30, sAbbrev, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty() &&
             popup->lastState.candidates.front().text == "\xE4\xBD\xA0\xE5\xA5\xBD");
    sendKey(eng, 30, sAbbrev, 0, VK_ESCAPE);

    // Restore default settings
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "full_pinyin_abbrev=true\n"
                         "double_pinyin_abbrev=false\n"));
    Sleep(1050);
    eng.onIdleTick();
    waitDeployIdle(eng);
    ZG_CHECK(!std::filesystem::exists(pinyinCustomYaml));

    sendEnd(eng, 30, sAbbrev);
  }

  // 21. TypingStats integrity: Ctrl+V clipboard paste, quick phrases & password fields MUST NOT count;
  //     regular typed candidates MUST still count accurately.
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_pinyin\n"
                         "fuzzy_enabled=false\n"
                         "correction=false\n"
                         "mixed_input=true\n"
                         "full_pinyin_abbrev=true\n"
                         "double_pinyin_abbrev=false\n"));
    ZG_CHECK(zg::writeFile(
        zg::userDir() + "/quick_phrase_pinyin.txt",
        "# Rime table\n"
        "#@db_name\tquick_phrase_pinyin\n"
        "#@db_type\ttabledb\n"
        "\xE5\x8C\x97\xE4\xBA\xAC\xE5\xB8\x82\xE6\xB5\xB7\xE6\xB7\x80\xE5\x8C\xBA""10\xE5\x8F\xB7\tdz\t100\n"
        "13800138000\tsj\t100\n"
        "\xE9\x82\xAE\xE7\xAE\xB1:test@example.com\tyx\t100\n"));
    ZG_CHECK(eng.deploySyncNow(/*fullCheck=*/true, /*resetRuntime=*/true));

    const zg::TypingStatsRepository repo(zg::typingStatsDir());
    const std::string today = zg::TypingStatsSession::defaultToday();
    const auto readToday = [&]() { return repo.read(today); };

    // Flush any prior section stats via end-session baseline
    const uint64_t sBase = sendHello(eng, 31, 0, 0, "notepad.exe");
    sendEnd(eng, 31, sBase);

    // (a) Clipboard paste shortcut (Ctrl down -> Ctrl+V -> V up -> Ctrl up) adds 0 to stats
    const auto beforePaste = readToday();
    const uint64_t sStats = sendHello(eng, 32, 0, 0, "notepad.exe");
    sendFocus(eng, 32, sStats, 1, "notepad.exe", kInputScopeNone);
    auto ctrlDown = sendKey(eng, 32, sStats, 0, VK_LCONTROL, kModCtrl);
    ZG_CHECK(ctrlDown.eaten == 0);
    auto ctrlV = sendKey(eng, 32, sStats, 0, 'V', kModCtrl);
    ZG_CHECK(ctrlV.eaten == 0 && ctrlV.commitTextUTF8.empty());
    sendKey(eng, 32, sStats, 0, 'V', kModKeyUp | kModCtrl);
    sendKey(eng, 32, sStats, 0, VK_LCONTROL, kModKeyUp);
    sendEnd(eng, 32, sStats);
    const auto afterPaste = readToday();
    ZG_CHECK(afterPaste.committed == beforePaste.committed);
    ZG_CHECK(afterPaste.commits == beforePaste.commits);
    ZG_CHECK(afterPaste.keystrokes == beforePaste.keystrokes);
    ZG_CHECK(afterPaste.typingMs == beforePaste.typingMs);

    // (b) Quick phrase candidates from quick_phrase_pinyin.txt commit text but do NOT count in TypingStats
    const uint64_t sQp = sendHello(eng, 33, 0, 0, "notepad.exe");
    sendFocus(eng, 33, sQp, 1, "notepad.exe", kInputScopeNone);
    const auto beforeQp = readToday();
    for (char c : std::string("dz")) sendKey(eng, 33, sQp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    int dzSlot = -1;
    const std::string kHaidian =
        "\xE5\x8C\x97\xE4\xBA\xAC\xE5\xB8\x82\xE6\xB5\xB7\xE6\xB7\x80\xE5\x8C\xBA""10\xE5\x8F\xB7";  // 北京市海淀区10号
    for (size_t i = 0; i < popup->lastState.candidates.size(); ++i) {
      if (popup->lastState.candidates[i].text == kHaidian) {
        dzSlot = static_cast<int>(i);
        break;
      }
    }
    ZG_CHECK(dzSlot >= 0);
    const char dzDigit = static_cast<char>('1' + dzSlot);
    auto qpResp = sendKey(eng, 33, sQp, dzDigit, dzDigit);
    ZG_CHECK(qpResp.eaten == 1 && qpResp.commitTextUTF8 == kHaidian);

    // Pure-digit quick phrase ("sj" -> "13800138000") also commits without counting
    for (char c : std::string("sj")) sendKey(eng, 33, sQp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    int sjSlot = -1;
    for (size_t i = 0; i < popup->lastState.candidates.size(); ++i) {
      if (popup->lastState.candidates[i].text == "13800138000") {
        sjSlot = static_cast<int>(i);
        break;
      }
    }
    ZG_CHECK(sjSlot >= 0);
    const char sjDigit = static_cast<char>('1' + sjSlot);
    auto sjResp = sendKey(eng, 33, sQp, sjDigit, sjDigit);
    ZG_CHECK(sjResp.eaten == 1 && sjResp.commitTextUTF8 == "13800138000");

    // Mixed Han+ASCII quick phrase ("yx" -> "邮箱:test@example.com") also commits without counting
    const std::string kEmailQp = "\xE9\x82\xAE\xE7\xAE\xB1:test@example.com";
    for (char c : std::string("yx")) sendKey(eng, 33, sQp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    int yxSlot = -1;
    for (size_t i = 0; i < popup->lastState.candidates.size(); ++i) {
      if (popup->lastState.candidates[i].text == kEmailQp) {
        yxSlot = static_cast<int>(i);
        break;
      }
    }
    ZG_CHECK(yxSlot >= 0);
    const char yxDigit = static_cast<char>('1' + yxSlot);
    auto yxResp = sendKey(eng, 33, sQp, yxDigit, yxDigit);
    ZG_CHECK(yxResp.eaten == 1 && yxResp.commitTextUTF8 == kEmailQp);

    // Also test SmartHelper date candidate ("riqi" -> slot #2) is excluded from TypingStats
    for (char c : std::string("riqi")) sendKey(eng, 33, sQp, c, c);
    ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 2);
    auto dateResp = sendKey(eng, 33, sQp, '2', '2');
    ZG_CHECK(dateResp.eaten == 1 &&
             (dateResp.commitTextUTF8.find("\xE5\xB9\xB4") != std::string::npos ||
              dateResp.commitTextUTF8.find('-') != std::string::npos));
    sendEnd(eng, 33, sQp);
    const auto afterQp = readToday();
    ZG_CHECK(afterQp.committed == beforeQp.committed);
    ZG_CHECK(afterQp.commits == beforeQp.commits);
    ZG_CHECK(afterQp.wordCounts.count(kHaidian) == 0);
    ZG_CHECK(afterQp.wordCounts.count("13800138000") == 0);
    ZG_CHECK(afterQp.wordCounts.count(kEmailQp) == 0);

    // (c) Normal typed candidate ("nihao" -> "你好") STILL counts +2 chars and +1 commit
    const uint64_t sNorm = sendHello(eng, 34, 0, 0, "notepad.exe");
    sendFocus(eng, 34, sNorm, 1, "notepad.exe", kInputScopeNone);
    for (char c : std::string("nihao")) sendKey(eng, 34, sNorm, c, c);
    auto normCommit = sendKey(eng, 34, sNorm, ' ', VK_SPACE);
    ZG_CHECK(normCommit.eaten == 1 && normCommit.commitTextUTF8 == "\xE4\xBD\xA0\xE5\xA5\xBD");
    sendEnd(eng, 34, sNorm);
    const auto afterNorm = readToday();
    ZG_CHECK(afterNorm.committed == afterQp.committed + 2);
    ZG_CHECK(afterNorm.commits == afterQp.commits + 1);

    // (d) Password field MUST NOT record keystrokes or commits
    const uint64_t sPwd = sendHello(eng, 35, 0, 0, "chrome.exe");
    sendFocus(eng, 35, sPwd, 1, "chrome.exe", kInputScopePassword);
    for (char c : std::string("secret")) sendKey(eng, 35, sPwd, c, c);
    sendEnd(eng, 35, sPwd);
    const auto afterPwd = readToday();
    ZG_CHECK(afterPwd.committed == afterNorm.committed);
    ZG_CHECK(afterPwd.keystrokes == afterNorm.keystrokes);
    ZG_CHECK(afterPwd.commits == afterNorm.commits);
  }

  // 22. End-to-end Wubi86 (pure & mixed) session tests: lookup, 4-code auto-select,
  //     5-code push-commit, empty-code Space clear, z reverse lookup, semicolon/apostrophe select,
  //     patch hot-reload, tray schema switching, and zero UserWords pollution.
  {
    const std::string learnedPath = zg::userDataDir() + "/userdict/learned.txt";
    const std::string learnedBefore = zg::readFile(learnedPath);

    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                         "schema=zheguang_wubi86\n"
                         "show_pinyin=false\n"
                         "wubi_auto_select=true\n"
                         "wubi_auto_clear=max_length\n"
                         "wubi_code_hint=true\n"
                         "wubi_user_dict=false\n"
                         "wubi_single_char_first=false\n"
                         "wubi_semicolon_select=false\n"
                         "embed_preedit=false\n"));
    eng.onIdleTick();
    waitDeployIdle(eng);

    const uint64_t sWb = sendHello(eng, 36, 0, 0, "notepad.exe");
    sendFocus(eng, 36, sWb, 1, "notepad.exe", kInputScopeNone);

    // (a) Single / 2 / 3-code Wubi lookup without apostrophe splitting in preedit
    {
      auto rA = sendKey(eng, 36, sWb, 'a', 'A');
      ZG_CHECK(rA.eaten == 1 && rA.showPopup == 1 && rA.commitTextUTF8.empty());
      ZG_CHECK(popup->visible && popup->lastState.preedit == "a");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE5\xB7\xA5");  // 工
      auto spA = sendKey(eng, 36, sWb, ' ', VK_SPACE);
      ZG_CHECK(spA.eaten == 1 && spA.commitTextUTF8 == "\xE5\xB7\xA5" && !popup->visible);

      auto rG = sendKey(eng, 36, sWb, 'g', 'G');
      ZG_CHECK(rG.eaten == 1 && popup->visible &&
               !popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE4\xB8\x80");  // 一
      auto rGd = sendKey(eng, 36, sWb, 'd', 'D');
      ZG_CHECK(rGd.eaten == 1 && popup->visible && popup->lastState.preedit == "gd");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE5\xA4\xA9");  // 天
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      for (char c : std::string("khk")) sendKey(eng, 36, sWb, c, c);
      ZG_CHECK(popup->visible && popup->lastState.preedit == "khk");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE4\xB8\xAD");  // 中
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      for (char c : std::string("rrh")) sendKey(eng, 36, sWb, c, c);
      ZG_CHECK(popup->visible && popup->lastState.preedit == "rrh");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE6\x8A\x98");  // 折
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);
    }

    // (b) 4-code unique auto-select commits directly on the 4th keypress!
    {
      for (char c : std::string("trw")) {
        auto r = sendKey(eng, 36, sWb, c, c);
        ZG_CHECK(r.eaten == 1 && r.commitTextUTF8.empty() && r.showPopup == 1);
      }
      auto r4 = sendKey(eng, 36, sWb, 'u', 'U');
      ZG_CHECK(r4.eaten == 1);
      ZG_CHECK(r4.commitTextUTF8 == "\xE6\x88\x91\xE4\xBB\xAC");  // 我们
      ZG_CHECK(r4.showPopup == 0 && !popup->visible);
    }

    // (c) 5-code push-commit: commits the 4-code word AND keeps the 5th letter composing
    //     on the SAME keypress (tested for both embed_preedit=false and embed_preedit=true)!
    {
      for (char c : std::string("khlg")) {
        auto r = sendKey(eng, 36, sWb, c, c);
        ZG_CHECK(r.eaten == 1 && r.commitTextUTF8.empty() && r.showPopup == 1);
      }
      ZG_CHECK(popup->visible && popup->lastState.preedit == "khlg");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE4\xB8\xAD\xE5\x9B\xBD");  // 中国
      auto push5 = sendKey(eng, 36, sWb, 'a', 'A');
      ZG_CHECK(push5.eaten == 1);
      ZG_CHECK(push5.commitTextUTF8 == "\xE4\xB8\xAD\xE5\x9B\xBD");  // 中国
      ZG_CHECK(push5.showPopup == 1 && push5.preeditUTF8.empty());
      ZG_CHECK(popup->visible && popup->lastState.preedit == "a");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE5\xB7\xA5");  // 工
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      // Verify embed_preedit=true also returns BOTH commitTextUTF8 and preeditUTF8 together
      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "embed_preedit=true\n"));
      eng.onIdleTick();
      for (char c : std::string("khlg")) sendKey(eng, 36, sWb, c, c);
      auto push5Emb = sendKey(eng, 36, sWb, 'a', 'A');
      ZG_CHECK(push5Emb.eaten == 1);
      ZG_CHECK(push5Emb.commitTextUTF8 == "\xE4\xB8\xAD\xE5\x9B\xBD");  // 中国
      ZG_CHECK(push5Emb.showPopup == 1 && push5Emb.preeditUTF8 == "a");
      ZG_CHECK(popup->visible && popup->lastState.preedit.empty());
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE5\xB7\xA5");  // 工
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "embed_preedit=false\n"));
      eng.onIdleTick();
    }

    // (d) Empty code + Space clears composition (does NOT commit raw letters),
    //     and 5th key auto-clear replaces invalid 4-code cleanly.
    {
      for (char c : std::string("qxqx")) sendKey(eng, 36, sWb, c, c);
      ZG_CHECK(popup->visible && popup->lastState.candidates.empty());
      auto spEmpty = sendKey(eng, 36, sWb, ' ', VK_SPACE);
      ZG_CHECK(spEmpty.eaten == 1 && spEmpty.commitTextUTF8.empty() &&
               spEmpty.showPopup == 0 && !popup->visible);

      for (char c : std::string("qxqx")) sendKey(eng, 36, sWb, c, c);
      auto clear5 = sendKey(eng, 36, sWb, 'a', 'A');
      ZG_CHECK(clear5.eaten == 1 && clear5.commitTextUTF8.empty() && clear5.showPopup == 1);
      ZG_CHECK(popup->visible && popup->lastState.preedit == "a");
      ZG_CHECK(!popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE5\xB7\xA5");  // 工
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);
    }

    // (e) z repeat-last & z + pinyin reverse lookup (including 5+ letter "zzhongguo")
    //     with Wubi code comments visible even when show_pinyin=false AND wubi_code_hint=false!
    {
      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "wubi_code_hint=false\n"));
      eng.onIdleTick();

      // Repeat last commit via 'z'
      sendKey(eng, 36, sWb, 'a', 'A');
      auto cGong = sendKey(eng, 36, sWb, ' ', VK_SPACE);
      ZG_CHECK(cGong.commitTextUTF8 == "\xE5\xB7\xA5");  // 工
      auto rZ = sendKey(eng, 36, sWb, 'z', 'Z');
      ZG_CHECK(rZ.eaten == 1 && popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.candidates[0].text == "\xE5\xB7\xA5");  // 工
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      // z + short pinyin ("zwo") -> 我 with Wubi code comment visible
      for (char c : std::string("zwo")) {
        auto r = sendKey(eng, 36, sWb, c, c);
        ZG_CHECK(r.eaten == 1 && r.commitTextUTF8.empty());
      }
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.showPinyin == true);
      bool foundWoWithCode = false;
      for (const auto& c : popup->lastState.candidates) {
        if (c.text == "\xE6\x88\x91" && c.comment.find("trn") != std::string::npos) {
          foundWoWithCode = true;
          break;
        }
      }
      ZG_CHECK(foundWoWithCode);
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      // z + 8-letter pinyin ("zzhongguo") -> NEVER auto-commits at 4 chars, shows 中国 + khlg!
      for (char c : std::string("zzhongguo")) {
        auto r = sendKey(eng, 36, sWb, c, c);
        ZG_CHECK(r.eaten == 1 && r.commitTextUTF8.empty());
      }
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.showPinyin == true);
      bool foundZgWithCode = false;
      for (const auto& c : popup->lastState.candidates) {
        if (c.text == "\xE4\xB8\xAD\xE5\x9B\xBD" &&
            c.comment.find("khlg") != std::string::npos) {
          foundZgWithCode = true;
          break;
        }
      }
      ZG_CHECK(foundZgWithCode);
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);
    }

    // (f) ';' / '\'' selects 2nd / 3rd candidate when wubi_semicolon_select=true
    {
      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "wubi_code_hint=true\n"
                           "wubi_semicolon_select=true\n"));
      eng.onIdleTick();

      sendKey(eng, 36, sWb, 'a', 'A');
      ZG_CHECK(popup->visible && popup->lastState.candidates.size() >= 3);
      const std::string c0 = popup->lastState.candidates[0].text;
      const std::string c1 = popup->lastState.candidates[1].text;
      const std::string c2 = popup->lastState.candidates[2].text;
      auto rSemi = sendKey(eng, 36, sWb, ';', VK_OEM_1);
      ZG_CHECK(rSemi.eaten == 1 && rSemi.commitTextUTF8 == c1 && !popup->visible);

      sendKey(eng, 36, sWb, 'a', 'A');
      auto rApos = sendKey(eng, 36, sWb, '\'', VK_OEM_7);
      ZG_CHECK(rApos.eaten == 1 && rApos.commitTextUTF8 == c2 && !popup->visible);

      // When wubi_semicolon_select=false, ';' commits top candidate + Chinese '；'
      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "wubi_semicolon_select=false\n"));
      eng.onIdleTick();
      sendKey(eng, 36, sWb, 'a', 'A');
      auto rSemiPunct = sendKey(eng, 36, sWb, ';', VK_OEM_1);
      ZG_CHECK(rSemiPunct.eaten == 1 && rSemiPunct.commitTextUTF8 == c0 + "\xEF\xBC\x9B");
    }

    // (g) Wubi patch hot-reload: wubi_user_dict=true + wubi_single_char_first=true +
    //     embed_preedit=false + pangu_auto_space=true + emoji=true writes custom.yaml,
    //     deploys, puts 输 before 办理 on lwgj, AND still auto-commits "trwu" -> 我们 on 4th key!
    {
      const std::string wubiCustomYamlStr = zg::userDir() + "/zheguang_wubi86.custom.yaml";
      const std::string wubiBuiltSchemaStr =
          zg::userDir() + "/build/zheguang_wubi86.schema.yaml";
      const std::filesystem::path wubiCustomYaml = zg::utf8Path(wubiCustomYamlStr);
      ZG_CHECK(!std::filesystem::exists(wubiCustomYaml));

      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "wubi_user_dict=true\n"
                           "wubi_single_char_first=true\n"
                           "embed_preedit=false\n"
                           "pangu_auto_space=true\n"
                           "emoji=true\n"));
      Sleep(1050);
      eng.onIdleTick();
      waitDeployIdle(eng);
      ZG_CHECK(std::filesystem::exists(wubiCustomYaml));
      const std::string customYamlText = zg::readFile(wubiCustomYamlStr);
      ZG_CHECK(customYamlText.find("enable_user_dict: true") != std::string::npos);
      ZG_CHECK(customYamlText.find("single_char_filter") != std::string::npos);
      const std::string builtSchemaText = zg::readFile(wubiBuiltSchemaStr);
      ZG_CHECK(builtSchemaText.find("enable_user_dict: true") != std::string::npos);
      ZG_CHECK(builtSchemaText.find("single_char_filter") != std::string::npos);

      // 4-code unique auto-select with user_dict + single_char_first + pangu + emoji enabled:
      // 't' 'r' 'w' 'u' -> commits "我们" directly on the 4th key!
      {
        auto r1 = sendKey(eng, 36, sWb, 't', 'T');
        auto r2 = sendKey(eng, 36, sWb, 'r', 'R');
        auto r3 = sendKey(eng, 36, sWb, 'w', 'W');
        ZG_CHECK(r1.commitTextUTF8.empty() && r2.commitTextUTF8.empty() &&
                 r3.commitTextUTF8.empty());
        auto r4 = sendKey(eng, 36, sWb, 'u', 'U');
        ZG_CHECK(r4.eaten == 1);
        ZG_CHECK(r4.commitTextUTF8 == "\xE6\x88\x91\xE4\xBB\xAC");  // 我们
        ZG_CHECK(!popup->visible);
      }

      for (char c : std::string("lwgj")) sendKey(eng, 36, sWb, c, c);
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.candidates[0].text == "\xE8\xBE\x93");  // 输
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      // Turning them back off deletes zheguang_wubi86.custom.yaml cleanly
      ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_wubi86\n"
                           "show_pinyin=false\n"
                           "wubi_user_dict=false\n"
                           "wubi_single_char_first=false\n"));
      Sleep(1050);
      eng.onIdleTick();
      waitDeployIdle(eng);
      ZG_CHECK(!std::filesystem::exists(wubiCustomYaml));
    }

    // (h) zheguang_wubi86_pinyin mixed mode: both Wubi codes & long pinyin words + Wubi code hints
    {
      eng.switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_wubi86_pinyin");
      ZG_CHECK(eng.trayMenuStateThreadSafe().schema == "zheguang_wubi86_pinyin");
      ZG_CHECK(zg::readFile(zg::settingsFilePath()).find("last_wubi_schema=zheguang_wubi86_pinyin") !=
               std::string::npos);

      // Wubi 1-code 'a' -> 工
      sendKey(eng, 36, sWb, 'a', 'A');
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE5\xB7\xA5");  // 工
      sendKey(eng, 36, sWb, 0, VK_ESCAPE);

      // Wubi 4-code 'khlg' does NOT auto-select in mixed mode; Space commits 中国
      for (char c : std::string("khlg")) {
        auto r = sendKey(eng, 36, sWb, c, c);
        ZG_CHECK(r.eaten == 1 && r.commitTextUTF8.empty());
      }
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty() &&
               popup->lastState.candidates[0].text == "\xE4\xB8\xAD\xE5\x9B\xBD");  // 中国
      auto spKhlg = sendKey(eng, 36, sWb, ' ', VK_SPACE);
      ZG_CHECK(spKhlg.eaten == 1 && spKhlg.commitTextUTF8 == "\xE4\xB8\xAD\xE5\x9B\xBD");

      // Long pinyin "zhongguo" -> 中国 with Wubi code comment ("khlg") visible even when show_pinyin=false
      for (char c : std::string("zhongguo")) {
        auto r = sendKey(eng, 36, sWb, c, c);
        ZG_CHECK(r.eaten == 1 && r.commitTextUTF8.empty());
      }
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.showPinyin == true);
      ZG_CHECK(popup->lastState.candidates[0].text == "\xE4\xB8\xAD\xE5\x9B\xBD");  // 中国
      ZG_CHECK(popup->lastState.candidates[0].comment.find("khlg") != std::string::npos);
      auto spZg = sendKey(eng, 36, sWb, ' ', VK_SPACE);
      ZG_CHECK(spZg.eaten == 1 && spZg.commitTextUTF8 == "\xE4\xB8\xAD\xE5\x9B\xBD");

      // Long pinyin "zheguang" -> 折光 with Wubi code comment ("rriq")
      for (char c : std::string("zheguang")) sendKey(eng, 36, sWb, c, c);
      ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
      ZG_CHECK(popup->lastState.candidates[0].text == "\xE6\x8A\x98\xE5\x85\x89");  // 折光
      ZG_CHECK(popup->lastState.candidates[0].comment.find("rriq") != std::string::npos);
      auto spZhe = sendKey(eng, 36, sWb, ' ', VK_SPACE);
      ZG_CHECK(spZhe.eaten == 1 && spZhe.commitTextUTF8 == "\xE6\x8A\x98\xE5\x85\x89");
    }

    // (i) Zero UserWords (learned.txt) pollution from ALL Wubi commits above!
    {
      const std::string learnedAfter = zg::readFile(learnedPath);
      ZG_CHECK(learnedAfter == learnedBefore);
      ZG_CHECK(!zg::UserWords::instance().contains("\xE6\x88\x91\xE4\xBB\xAC"));  // 我们
      ZG_CHECK(!zg::UserWords::instance().contains("\xE6\x8A\x98\xE5\x85\x89"));  // 折光
    }

    // (j) Tray menu switch back to zheguang_wubi86 & restore zheguang_pinyin cleanly
    eng.switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_wubi86");
    ZG_CHECK(eng.trayMenuStateThreadSafe().schema == "zheguang_wubi86");
    ZG_CHECK(zg::readFile(zg::settingsFilePath()).find("last_wubi_schema=zheguang_wubi86") !=
             std::string::npos);
    eng.switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_pinyin");
    ZG_CHECK(eng.trayMenuStateThreadSafe().schema == "zheguang_pinyin");

    sendEnd(eng, 36, sWb);
  }

  // 25. Android-aligned QuickPhraseTyping via config/phrases.tsv:
  //     - Instant zero-deploy live reload (no Rime deploy needed)
  //     - Pure ASCII email/URL & long pure-Han phrases MUST appear at slot #1
  //       (never stripped by placeMixed or demoted by shapeByLength)
  //     - Multiline & >24-char phrases show single-line preview (<=24+…) and commit full text
  //     - Double Pinyin encodes Han title by active scheme while keeping ASCII verbatim
  //     - Capital ASCII ("QQ") also matches quick phrases in Chinese mode
  //     - Zero TypingStats / UserWords / EnglishLearned pollution
  //     - quick_phrase_typing=false disables quick phrase injection immediately
  {
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_pinyin\n"
                           "fuzzy_enabled=false\n"
                           "correction=false\n"
                           "mixed_input=true\n"
                           "quick_phrase_typing=true\n"
                           "full_pinyin_abbrev=true\n"
                           "double_pinyin_abbrev=false\n"
                           "capital_english_compose=true\n"));
    eng.onConfigFileChanged();

    std::string thirtyOnes;
    for (int i = 0; i < 30; ++i) thirtyOnes += "\xE4\xB8\x80";  // 一 * 30
    std::string expectedTwentyFourOnes;
    for (int i = 0; i < 24; ++i) expectedTwentyFourOnes += "\xE4\xB8\x80";
    expectedTwentyFourOnes += "\xE2\x80\xA6";  // …

    const std::string kStudio =
        "\xE6\x99\xA2\xE7\x8F\x96\xE8\xBE\x93\xE5\x85\xA5\xE6\xB3\x95\xE5\xB7\xA5\xE4\xBD\x9C\xE5\xAE\xA4";  // 晢珖输入法工作室
    const std::string kMultilineFull =
        "\xE7\xAC\xAC\xE4\xB8\x80\xE8\xA1\x8C\n\xE7\xAC\xAC\xE4\xBA\x8C\xE8\xA1\x8C";  // 第一行\n第二行
    const std::string kMultilinePreview =
        "\xE7\xAC\xAC\xE4\xB8\x80\xE8\xA1\x8C \xE7\xAC\xAC\xE4\xBA\x8C\xE8\xA1\x8C";  // 第一行 第二行

    // Write config/phrases.tsv directly WITHOUT any Rime deploy!
    ZG_CHECK(zg::writeFile(
        zg::phrasesFilePath(),
        "\xE9\x82\xAE\xE7\xAE\xB1\ttest@example.com\n"                     // 邮箱 -> test@example.com
        "yx\twork@example.com\n"                                           // yx -> work@example.com
        "\xE5\x85\xAC\xE5\x8F\xB8\t" + kStudio + "\n"                      // 公司 -> 晢珖输入法工作室
        "\xE5\xA4\x9A\xE8\xA1\x8C\t\xE7\xAC\xAC\xE4\xB8\x80\xE8\xA1\x8C\\n\xE7\xAC\xAC\xE4\xBA\x8C\xE8\xA1\x8C\n"  // 多行
        "\xE9\x95\xBF\t" + thirtyOnes + "\n"                               // 长 -> 一*30
        "qq\t123456789\n"                                                  // qq -> 123456789
        "\xE6\x88\x91\xE7\x9A\x84QQ\t987654321\n"                          // 我的QQ -> 987654321
        "\t\xE6\x97\xA0\xE5\x90\x8D\xE7\xA7\xB0\xE7\x9F\xAD\xE8\xAF\xAD\n"));  // 无名称短语

    const zg::TypingStatsRepository statsRepo(zg::typingStatsDir());
    const std::string today = zg::TypingStatsSession::defaultToday();
    const uint64_t sBase = sendHello(eng, 37, 0, 0, "notepad.exe");
    sendEnd(eng, 37, sBase);
    const auto statsBefore = statsRepo.read(today);

    const uint64_t sQp2 = sendHello(eng, 38, 0, 0, "notepad.exe");
    sendFocus(eng, 38, sQp2, 1, "notepad.exe", kInputScopeNone);

    // (a) Pure ASCII email with Han title ("youxiang") at slot #1
    for (char c : std::string("youxiang")) sendKey(eng, 38, sQp2, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "test@example.com");
    auto rMail = sendKey(eng, 38, sQp2, ' ', VK_SPACE);
    ZG_CHECK(rMail.eaten == 1 && rMail.commitTextUTF8 == "test@example.com");

    // (b) Pure ASCII email with ASCII title ("yx") at slot #1 (overrides old quick_phrase_pinyin.txt!)
    for (char c : std::string("yx")) sendKey(eng, 38, sQp2, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "work@example.com");
    auto rYx = sendKey(eng, 38, sQp2, '1', '1');
    ZG_CHECK(rYx.eaten == 1 && rYx.commitTextUTF8 == "work@example.com");

    // (c) 8-char pure Han phrase ("gongsi") at slot #1 (never demoted by shapeByLength!)
    for (char c : std::string("gongsi")) sendKey(eng, 38, sQp2, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == kStudio);
    auto rStudio = sendKey(eng, 38, sQp2, ' ', VK_SPACE);
    ZG_CHECK(rStudio.eaten == 1 && rStudio.commitTextUTF8 == kStudio);

    // (d) Multiline phrase ("duohang"): single-line preview in popup, full multiline commit!
    for (char c : std::string("duohang")) sendKey(eng, 38, sQp2, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == kMultilinePreview);
    auto rMulti = sendKey(eng, 38, sQp2, ' ', VK_SPACE);
    ZG_CHECK(rMulti.eaten == 1 && rMulti.commitTextUTF8 == kMultilineFull);

    // (e) Long >24-char phrase ("chang"): 24+… in popup, all 30 chars on commit!
    for (char c : std::string("chang")) sendKey(eng, 38, sQp2, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == expectedTwentyFourOnes);
    auto rLong = sendKey(eng, 38, sQp2, ' ', VK_SPACE);
    ZG_CHECK(rLong.eaten == 1 && rLong.commitTextUTF8 == thirtyOnes);

    // (f) Mixed Han+ASCII title ("wodeqq") & Shift-capital ASCII ("QQ")
    for (char c : std::string("wodeqq")) sendKey(eng, 38, sQp2, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "987654321");
    auto rMix = sendKey(eng, 38, sQp2, ' ', VK_SPACE);
    ZG_CHECK(rMix.eaten == 1 && rMix.commitTextUTF8 == "987654321");

    sendKey(eng, 38, sQp2, 'Q', 'Q', kModShift);
    sendKey(eng, 38, sQp2, 'Q', 'Q', kModShift);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "123456789");
    auto rCapQq = sendKey(eng, 38, sQp2, ' ', VK_SPACE);
    ZG_CHECK(rCapQq.eaten == 1 && rCapQq.commitTextUTF8 == "123456789");

    // (g) Zero TypingStats / UserWords / EnglishLearned pollution
    sendEnd(eng, 38, sQp2);
    const auto statsAfter = statsRepo.read(today);
    ZG_CHECK(statsAfter.committed == statsBefore.committed);
    ZG_CHECK(statsAfter.commits == statsBefore.commits);
    ZG_CHECK(!zg::UserWords::instance().contains(kStudio));
    ZG_CHECK(!zg::EnglishLearned::instance().contains("test@example.com"));

    // (h) Xiaohe Double Pinyin ("gssi" -> 晢珖输入法工作室, "yzxl" -> test@example.com, "gongsi" does NOT match)
    eng.switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_flypy");
    const uint64_t sQpDp = sendHello(eng, 39, 0, 0, "notepad.exe");
    sendFocus(eng, 39, sQpDp, 1, "notepad.exe", kInputScopeNone);
    for (char c : std::string("gssi")) sendKey(eng, 39, sQpDp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == kStudio);
    sendKey(eng, 39, sQpDp, 0, VK_ESCAPE);

    for (char c : std::string("yzxl")) sendKey(eng, 39, sQpDp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "test@example.com");
    sendKey(eng, 39, sQpDp, 0, VK_ESCAPE);

    for (char c : std::string("gongsi")) sendKey(eng, 39, sQpDp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text != kStudio);
    sendKey(eng, 39, sQpDp, 0, VK_ESCAPE);

    // (i) Live hot-edit phrases.tsv (update yx, delete 公司) without deploy!
    eng.switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_pinyin");
    ZG_CHECK(zg::writeFile(zg::phrasesFilePath(), "yx\tupdated@example.com\n"));
    zg::QuickPhraseLookup::instance().reset();
    for (char c : std::string("yx")) sendKey(eng, 39, sQpDp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text == "updated@example.com");
    sendKey(eng, 39, sQpDp, 0, VK_ESCAPE);

    for (char c : std::string("gongsi")) sendKey(eng, 39, sQpDp, c, c);
    ZG_CHECK(popup->visible && !popup->lastState.candidates.empty());
    ZG_CHECK(popup->lastState.candidates[0].text != kStudio);
    sendKey(eng, 39, sQpDp, 0, VK_ESCAPE);

    // (j) Turning off quick_phrase_typing=false disables quick phrase injection immediately
    ZG_CHECK(zg::writeFile(zg::settingsFilePath(),
                           "schema=zheguang_pinyin\n"
                           "fuzzy_enabled=false\n"
                           "correction=false\n"
                           "mixed_input=true\n"
                           "quick_phrase_typing=false\n"));
    eng.onConfigFileChanged();
    for (char c : std::string("yx")) sendKey(eng, 39, sQpDp, c, c);
    ZG_CHECK(popup->visible);
    for (const auto& c : popup->lastState.candidates) {
      ZG_CHECK(c.text != "updated@example.com");
    }
    sendKey(eng, 39, sQpDp, 0, VK_ESCAPE);

    sendEnd(eng, 39, sQpDp);
    zg::removeFile(zg::phrasesFilePath());
  }

  eng.shutdown();
  std::printf("test_server_session: all assertions passed\n");
  return 0;
}

int main() {
  try {
    return runTests();
  } catch (const std::exception& e) {
    std::fprintf(stderr, "test_server_session exception: %s\n", e.what());
    return 1;
  }
}
