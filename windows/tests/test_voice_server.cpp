// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <memory>
#include <string>
#include <thread>
#include <vector>

#include "core/paths.h"
#include "core/settings.h"
#include "core/shortcut.h"
#include "core/typing_stats.h"
#include "d2d_status_bar.h"
#include "d2d_voice_ball.h"
#include "ipc_protocol.h"
#include "server_engine.h"
#include "speech_bridge.h"
#include "voice_ball_presenter.h"
#include "win32_speech_bridge.h"

namespace {

int g_failures = 0;

#define ZG_CHECK(cond)                                                          \
  do {                                                                          \
    if (!(cond)) {                                                              \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);      \
      ++g_failures;                                                             \
    }                                                                           \
  } while (0)

struct MockSpeechBridge final : public zg::server::ISpeechBridge {
  int warmupCount = 0;
  int lastIdleTimeoutSec = -1;
  int prewarmCount = 0;
  int startCount = 0;
  int stopCount = 0;
  int cancelCount = 0;
  int unloadCount = 0;
  uint64_t lastPrewarmSid = 0;
  zg::server::SpeechStartConfig lastWarmupCfg{};
  zg::server::SpeechStartConfig lastStartCfg{};

  void setEventCallback(std::function<void(const zg::server::SpeechEvent&)>) override {}
  bool warmupModels(const zg::server::SpeechStartConfig& cfg, int idleTimeoutSec) override {
    ++warmupCount;
    lastWarmupCfg = cfg;
    lastIdleTimeoutSec = idleTimeoutSec;
    return true;
  }
  void setIdleTimeoutSec(int idleTimeoutSec) override { lastIdleTimeoutSec = idleTimeoutSec; }
  bool prewarm(uint64_t sessionId, const std::string&) override {
    ++prewarmCount;
    lastPrewarmSid = sessionId;
    return true;
  }
  bool start(const zg::server::SpeechStartConfig& cfg) override {
    ++startCount;
    lastStartCfg = cfg;
    return true;
  }
  void stop(uint64_t) override { ++stopCount; }
  void cancel(uint64_t) override { ++cancelCount; }
  void unloadModels() override { ++unloadCount; }
  void onShutdown() override {}
};

struct MockVoiceBall final : public zg::server::IVoiceBallPresenter {
  zg::server::VoiceBallView lastView{};
  int presentCount = 0;
  int hideCount = 0;
  bool visible = false;

  void present(const zg::server::VoiceBallView& view) override {
    lastView = view;
    ++presentCount;
    visible = (view.mode != zg::server::VoiceBallMode::Hidden);
  }
  void hide() override {
    ++hideCount;
    visible = false;
    lastView.mode = zg::server::VoiceBallMode::Hidden;
  }
  void onSkinSettingsChanged() override {}
  void setHiddenForFullscreen(bool) override {}
};

std::vector<uint8_t> callEngine(zg::server::ServerEngine& engine,
                                uint64_t connId,
                                uint16_t op,
                                uint64_t sid,
                                const std::vector<uint8_t>& payload,
                                zg::ipc::MsgHeader& outHdr,
                                std::vector<uint8_t>& outPayload) {
  zg::ipc::MsgHeader reqHdr{};
  reqHdr.op = op;
  reqHdr.sessionId = sid;
  auto frame = engine.handleRequest(connId, reqHdr, payload.data(), payload.size());
  ZG_CHECK(frame.size() >= 4 + sizeof(zg::ipc::MsgHeader));
  if (frame.size() < 4 + sizeof(zg::ipc::MsgHeader)) return {};
  const uint8_t* p = nullptr;
  size_t plen = 0;
  ZG_CHECK(zg::ipc::decodeBodyHeader(frame.data() + 4, frame.size() - 4, outHdr, p, plen));
  outPayload.assign(p, p + plen);
  return frame;
}

void testWireAndJsonCodecs() {
  // 1. HelloResponse trailing voice fields + legacy decode
  zg::ipc::HelloResponse hr;
  hr.sessionId = 42;
  hr.voiceHoldVk = VK_RMENU;
  hr.voiceFlags = zg::ipc::kVoiceFlagTrackCaret | zg::ipc::kVoiceFlagListening;
  const auto enc = zg::ipc::encodeHelloResponse(hr);
  ZG_CHECK(enc.size() == 11);
  zg::ipc::HelloResponse dec{};
  ZG_CHECK(zg::ipc::decodeHelloResponse(enc.data(), enc.size(), dec));
  ZG_CHECK(dec.sessionId == 42);
  ZG_CHECK(dec.voiceHoldVk == VK_RMENU);
  ZG_CHECK(dec.voiceFlags == (zg::ipc::kVoiceFlagTrackCaret | zg::ipc::kVoiceFlagListening));

  // Legacy 8-byte payload still decodes cleanly
  zg::ipc::HelloResponse legacy{};
  ZG_CHECK(zg::ipc::decodeHelloResponse(enc.data(), 8, legacy));
  ZG_CHECK(legacy.sessionId == 42);
  ZG_CHECK(legacy.voiceHoldVk == 0);
  ZG_CHECK(legacy.voiceFlags == 0);

  // 2. Voice shortcut normalization & VK mapping
  ZG_CHECK(zg::normalizeVoiceHoldKey("ralt") == "Alt_R");
  ZG_CHECK(zg::voiceHoldKeyToWinVk("Alt_R") == VK_RMENU);
  ZG_CHECK(zg::voiceHoldKeyToWinVk("Ctrl_R") == VK_RCONTROL);
  ZG_CHECK(zg::voiceHoldKeyToWinVk("F4") == VK_F4);
  ZG_CHECK(zg::voiceHoldKeyToWinVk("CapsLock") == VK_CAPITAL);
  ZG_CHECK(zg::voiceHoldKeyToWinVk("Space") == VK_SPACE);
  ZG_CHECK(zg::voiceHoldKeyToWinVk("none") == 0);

  // 3. Win32SpeechBridge JSON command & event parsing
  zg::server::SpeechStartConfig cfg;
  cfg.sessionId = 7;
  cfg.mode = "two_pass";
  cfg.offlineMode = "qwen3_asr";
  cfg.provider = "cpu";
  cfg.punctuationMode = "omit_trailing";
  cfg.correctionRules = "语音->语意\n";
  const std::string cmdJson = zg::server::Win32SpeechBridge::buildCommandJsonForTest(cfg);
  ZG_CHECK(cmdJson.find("\"cmd\":\"start\"") != std::string::npos);
  ZG_CHECK(cmdJson.find("\"mode\":\"two_pass\"") != std::string::npos);
  ZG_CHECK(cmdJson.find("\"offline_mode\":\"qwen3_asr\"") != std::string::npos);
  ZG_CHECK(cmdJson.find("\"punctuation_mode\":\"omit_trailing\"") != std::string::npos);
  ZG_CHECK(cmdJson.find("\"keep_punctuation\":true") != std::string::npos);

  zg::server::SpeechStartConfig cfgOmitAll;
  cfgOmitAll.sessionId = 8;
  cfgOmitAll.punctuationMode = "omit_all";
  const std::string cmdJsonOmitAll = zg::server::Win32SpeechBridge::buildCommandJsonForTest(cfgOmitAll);
  ZG_CHECK(cmdJsonOmitAll.find("\"punctuation_mode\":\"omit_all\"") != std::string::npos);
  ZG_CHECK(cmdJsonOmitAll.find("\"keep_punctuation\":false") != std::string::npos);

  zg::server::SpeechEvent ev;
  ZG_CHECK(zg::server::Win32SpeechBridge::parseEventLineForTest(
      "{\"event\":\"partial\",\"session_id\":7,\"text\":\"你好世界\"}", ev));
  ZG_CHECK(ev.kind == zg::server::SpeechEventKind::Partial);
  ZG_CHECK(ev.sessionId == 7);
  ZG_CHECK(ev.text == "你好世界");

  ZG_CHECK(zg::server::Win32SpeechBridge::parseEventLineForTest(
      "{\"event\":\"amplitude\",\"session_id\":7,\"rms\":0.65}", ev));
  ZG_CHECK(ev.kind == zg::server::SpeechEventKind::Amplitude);
  ZG_CHECK(ev.rms > 0.6f && ev.rms < 0.7f);

  ZG_CHECK(zg::server::Win32SpeechBridge::parseEventLineForTest(
      "{\"event\":\"final\",\"session_id\":7,\"text\":\"\\u4f60\\u597d\",\"full_text\":\"你好\"}", ev));
  ZG_CHECK(ev.kind == zg::server::SpeechEventKind::Final);
  ZG_CHECK(ev.text == "你好");
}

void testStatusBarMicButton() {
  struct MockSbActions final : public zg::server::IStatusBarActions {
    int voiceClicks = 0;
    void onStatusBarToggleAscii() override {}
    void onStatusBarTogglePunct() override {}
    void onStatusBarToggleTraditional() override {}
    void onStatusBarToggleFullShape() override {}
    void onStatusBarToggleVoiceMode() override { ++voiceClicks; }
    void onStatusBarOpenAppearance() override {}
    void onStatusBarOpenSettings() override {}
    void onStatusBarHide() override {}
    void onStatusBarPositionChanged(int, int) override {}
  };

  MockSbActions actions;
  zg::server::D2dStatusBarWindow sb(actions, GetModuleHandleW(nullptr));
  sb.setFullscreenDetectorForTest([](HMONITOR) { return false; });
  zg::server::StatusBarUiState st{};
  st.imeActive = true;
  st.voiceShowMic = true;
  st.voiceModeActive = true;
  sb.updateState(st);
  if (sb.buttonCount() > 0) {
    bool foundVoice = false;
    for (size_t i = 0; i < sb.buttonCount(); ++i) {
      if (sb.buttonRole(i) == "voice") foundVoice = true;
    }
    ZG_CHECK(foundVoice);
  }
}

void testVoiceBallMultilineAndScroll() {
  struct DummyBallActions final : public zg::server::IVoiceBallActions {
    void onVoiceBallPressDown() override {}
    void onVoiceBallShortClick() override {}
    void onVoiceBallHoldStart() override {}
    void onVoiceBallHoldRelease(bool) override {}
    void onVoiceBallFinishClick() override {}
    void onVoiceBallCancelClick() override {}
    void onVoiceBallExitModeClick() override {}
    void onVoiceBallOpenSettingsClick() override {}
  };

  DummyBallActions actions;
  zg::server::D2dVoiceBallWindow ball(actions, GetModuleHandleW(nullptr));
  zg::server::VoiceBallView v;
  v.mode = zg::server::VoiceBallMode::ListeningPtt;
  v.hasValidCaret = true;
  v.caret = {100, 100, 102, 124};

  // 1. Empty draft -> compact single-row capsule
  ball.present(v);
  const int hCompact = ball.heightPxForTest();
  const int wCompact = ball.widthPxForTest();
  ZG_CHECK(hCompact > 0 && wCompact > 0);
  ZG_CHECK(ball.draftLineCountForTest() == 0);
  ZG_CHECK(ball.draftScrollTargetForTest() == 0.0f);

  // 2. Short 1-line draft
  v.draftTextUTF8 = "今天天气真好";
  ball.present(v);
  const int hOneLine = ball.heightPxForTest();
  ZG_CHECK(hOneLine > hCompact);
  ZG_CHECK(ball.draftLineCountForTest() == 1);
  ZG_CHECK(ball.draftScrollTargetForTest() == 0.0f);

  // 3. Medium multi-line draft (2..3 lines) -> expands both width and height cleanly
  v.draftTextUTF8 =
      "明天上午十点半我们开个会，讨论一下二零二六年第三季度的产品规划和语音输入法准确率优化方案。";
  ball.present(v);
  const int hTwoPlus = ball.heightPxForTest();
  const int wExpanded = ball.widthPxForTest();
  ZG_CHECK(wExpanded > wCompact);
  ZG_CHECK(hTwoPlus > hOneLine);
  ZG_CHECK(ball.draftLineCountForTest() >= 2);

  // 4. Very long draft (> 4 lines) -> caps viewport height at 4 lines and enables continuous scroll
  v.draftTextUTF8 =
      "这是一段非常非常长的实时流式语音预识别测试文本，用来验证悬浮语音胶囊在用户连续说话超过四行之后，"
      "能够自动扩展宽度、自动换到下一行，并且在内容超出四行可视高度上限时自动连续向下滚动到最新识别出的文字，"
      "绝不会像以前那样被单行省略号直接截断而看不到后面说的内容。";
  ball.present(v);
  const int hCapped = ball.heightPxForTest();
  ZG_CHECK(hCapped >= hTwoPlus);
  ZG_CHECK(ball.draftLineCountForTest() > 4);
  ZG_CHECK(ball.draftScrollTargetForTest() > 10.0f);

  // Adding even more text keeps height capped while advancing scroll target monotonically
  const float scrollBefore = ball.draftScrollTargetForTest();
  v.draftTextUTF8 += "继续补充更多语音内容确认滚动目标持续推进，始终展示最新说出的每一句话。";
  ball.present(v);
  ZG_CHECK(ball.heightPxForTest() == hCapped);
  ZG_CHECK(ball.draftScrollTargetForTest() > scrollBefore);

  ball.hide();
}

void testServerVoiceStateMachine() {
  namespace fs = std::filesystem;
  const fs::path tmpHome =
      fs::temp_directory_path() / ("zg_test_voice_" + std::to_string(GetCurrentProcessId()));
  std::error_code ec;
  fs::remove_all(tmpHome, ec);
  fs::create_directories(tmpHome / "config", ec);
  fs::create_directories(tmpHome / "user", ec);
  fs::create_directories(tmpHome / "data", ec);
  SetEnvironmentVariableW(L"ZHEGUANG_HOME", tmpHome.wstring().c_str());

  // Prepare settings: hold key = Alt_R, threshold = 200ms, embed_preedit = true
  zg::Settings s;
  s.voiceEnabled = true;
  s.voiceHoldKey = "Alt_R";
  s.voiceHoldThresholdMs = 200;
  s.embedPreedit = true;
  s.voiceEngineMode = "two_pass";
  s.voiceOfflineEngineMode = "qwen3_asr";
  s.voicePunctuationMode = "omit_trailing";
  ZG_CHECK(s.save());

  // Default settings check: denoise defaults to false, model residency defaults to true.
  ZG_CHECK(!s.voiceDenoiseEnabled);
  ZG_CHECK(s.voiceKeepModelResident);

  // Copy shared assets if available so Rime initializes cleanly
  const fs::path sharedSrc(ZG_TEST_SHARED_DIR);
  if (fs::is_directory(sharedSrc)) {
    fs::copy(sharedSrc, tmpHome / "shared",
             fs::copy_options::recursive | fs::copy_options::overwrite_existing, ec);
  }

  zg::server::ServerEngine engine;
  auto mockSpeech = std::make_unique<MockSpeechBridge>();
  auto* speechRaw = mockSpeech.get();
  auto mockBall = std::make_unique<MockVoiceBall>();
  auto* ballRaw = mockBall.get();
  bool simulatedHoldDown = true;
  std::vector<std::pair<uint32_t, uint32_t>> clientNotifs;

  engine.setSpeechBridge(std::move(mockSpeech));
  engine.setVoiceBallPresenter(std::move(mockBall));
  engine.setAsyncKeyDownCheckForTest([&](uint16_t) { return simulatedHoldDown; });
  engine.setClientNotifyCallback([&](uint64_t, uint32_t kind, uint32_t param) {
    clientNotifs.emplace_back(kind, param);
  });
  ZG_CHECK(engine.initialize(/*deferStartupWork=*/false));

  // Connect a client session
  zg::ipc::HelloRequest hreq;
  hreq.pid = 1234;
  hreq.arch = 64;
  zg::ipc::MsgHeader hdr{};
  std::vector<uint8_t> respPayload;
  callEngine(engine, 1, zg::ipc::OP_HELLO, 0, zg::ipc::encodeHelloRequest(hreq), hdr, respPayload);
  zg::ipc::HelloResponse hresp{};
  ZG_CHECK(zg::ipc::decodeHelloResponse(respPayload.data(), respPayload.size(), hresp));
  ZG_CHECK(hresp.sessionId != 0);
  ZG_CHECK(hresp.voiceHoldVk == VK_RMENU);
  ZG_CHECK(hresp.voiceFlags == 0);
  const uint64_t sid = hresp.sessionId;

  // Focus client with valid caret
  zg::ipc::FocusRequest freq;
  freq.focused = zg::ipc::kFocusFlagFocused;
  freq.caret = {100, 200, 102, 224};
  callEngine(engine, 1, zg::ipc::OP_FOCUS, sid, zg::ipc::encodeFocusRequest(freq), hdr, respPayload);

  // B-plan: ball is HIDDEN during normal state
  ZG_CHECK(!ballRaw->visible);

  // Enter voice mode -> IdleBall shows
  engine.toggleVoiceMode();
  ZG_CHECK(engine.isVoiceModeActive());
  ZG_CHECK(ballRaw->visible);
  ZG_CHECK(ballRaw->lastView.mode == zg::server::VoiceBallMode::IdleBall);

  // Normal typing hides IdleBall automatically
  zg::ipc::WireKeyEvent typeA;
  typeA.charCode = 'a';
  typeA.vkCode = 'A';
  callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(typeA), hdr, respPayload);
  ZG_CHECK(!ballRaw->visible);

  // Clear composing state with Esc before starting voice hold test
  zg::ipc::WireKeyEvent escClear;
  escClear.vkCode = VK_ESCAPE;
  callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(escClear), hdr, respPayload);

  // Exit voice mode and test hold-to-talk with Alt_R
  engine.setVoiceModeActive(false);
  simulatedHoldDown = true;
  zg::ipc::WireKeyEvent altDown;
  altDown.vkCode = VK_RMENU;
  altDown.mods = zg::ipc::kModAlt | zg::ipc::kModVoiceKey;
  altDown.caret = {120, 240, 122, 264};
  callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(altDown), hdr, respPayload);
  zg::ipc::KeyEventResponse kresp{};
  ZG_CHECK(zg::ipc::decodeKeyEventResponse(respPayload.data(), respPayload.size(), kresp));
  ZG_CHECK(kresp.eaten == 1);
  ZG_CHECK(speechRaw->prewarmCount == 1);
  ZG_CHECK(speechRaw->startCount == 0);

  // Wait past 200ms threshold and tick
  std::this_thread::sleep_for(std::chrono::milliseconds(220));
  engine.onVoiceTick();
  ZG_CHECK(speechRaw->startCount == 1);
  ZG_CHECK(speechRaw->lastStartCfg.mode == "two_pass");
  ZG_CHECK(speechRaw->lastStartCfg.offlineMode == "qwen3_asr");
  ZG_CHECK(speechRaw->lastStartCfg.punctuationMode == "omit_trailing");
  ZG_CHECK(ballRaw->visible);

  // Partial streaming event updates inline preedit via OP_POLL_PENDING_COMMIT
  zg::server::SpeechEvent partialEv;
  partialEv.kind = zg::server::SpeechEventKind::Partial;
  partialEv.sessionId = speechRaw->lastStartCfg.sessionId;
  partialEv.text = "测试语音";
  engine.onSpeechEvent(partialEv);
  callEngine(engine, 1, zg::ipc::OP_POLL_PENDING_COMMIT, sid, {}, hdr, respPayload);
  zg::ipc::PollPendingCommitResponse pollResp{};
  ZG_CHECK(zg::ipc::decodePollPendingCommitResponse(respPayload.data(), respPayload.size(), pollResp));
  ZG_CHECK(pollResp.commitTextUTF8.empty());
  ZG_CHECK(pollResp.preeditUTF8 == "测试语音");

  // SegmentFinal commits mid-sentence and clears preedit
  zg::server::SpeechEvent segEv;
  segEv.kind = zg::server::SpeechEventKind::SegmentFinal;
  segEv.sessionId = speechRaw->lastStartCfg.sessionId;
  segEv.text = "测试语音，";
  engine.onSpeechEvent(segEv);
  callEngine(engine, 1, zg::ipc::OP_POLL_PENDING_COMMIT, sid, {}, hdr, respPayload);
  ZG_CHECK(zg::ipc::decodePollPendingCommitResponse(respPayload.data(), respPayload.size(), pollResp));
  ZG_CHECK(pollResp.commitTextUTF8 == "测试语音，");
  ZG_CHECK(pollResp.preeditUTF8.empty());

  // Second segment Partial carries ONLY the uncommitted draft (never repeats committed SegmentFinal!)
  zg::server::SpeechEvent partial2Ev;
  partial2Ev.kind = zg::server::SpeechEventKind::Partial;
  partial2Ev.sessionId = speechRaw->lastStartCfg.sessionId;
  partial2Ev.text = "效果很";
  partial2Ev.fullText = "测试语音，效果很";
  engine.onSpeechEvent(partial2Ev);
  callEngine(engine, 1, zg::ipc::OP_POLL_PENDING_COMMIT, sid, {}, hdr, respPayload);
  ZG_CHECK(zg::ipc::decodePollPendingCommitResponse(respPayload.data(), respPayload.size(), pollResp));
  ZG_CHECK(pollResp.commitTextUTF8.empty());
  ZG_CHECK(pollResp.preeditUTF8 == "效果很");

  // Anti-stuck KeyUp recovery: physical key lifted without TSF KeyUp
  simulatedHoldDown = false;
  std::this_thread::sleep_for(std::chrono::milliseconds(110));
  engine.onVoiceTick();
  ZG_CHECK(speechRaw->stopCount == 1);

  // Final event commits tail and hides capsule
  zg::server::SpeechEvent finalEv;
  finalEv.kind = zg::server::SpeechEventKind::Final;
  finalEv.sessionId = speechRaw->lastStartCfg.sessionId;
  finalEv.text = "效果很好。";
  engine.onSpeechEvent(finalEv);
  callEngine(engine, 1, zg::ipc::OP_POLL_PENDING_COMMIT, sid, {}, hdr, respPayload);
  ZG_CHECK(zg::ipc::decodePollPendingCommitResponse(respPayload.data(), respPayload.size(), pollResp));
  ZG_CHECK(pollResp.commitTextUTF8 == "效果很好。");
  ZG_CHECK(!engine.isVoiceBusy());
  ZG_CHECK(!ballRaw->visible);

  // Voice ball short-click continuous mode + Enter finishes
  engine.onVoiceBallShortClick();
  ZG_CHECK(speechRaw->startCount == 2);
  ZG_CHECK(ballRaw->lastView.mode == zg::server::VoiceBallMode::Loading);
  zg::server::SpeechEvent readyEv;
  readyEv.kind = zg::server::SpeechEventKind::Ready;
  readyEv.sessionId = speechRaw->lastStartCfg.sessionId;
  engine.onSpeechEvent(readyEv);
  ZG_CHECK(ballRaw->lastView.mode == zg::server::VoiceBallMode::ListeningToggle);

  zg::ipc::WireKeyEvent enterEv;
  enterEv.vkCode = VK_RETURN;
  callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(enterEv), hdr, respPayload);
  ZG_CHECK(zg::ipc::decodeKeyEventResponse(respPayload.data(), respPayload.size(), kresp));
  ZG_CHECK(kresp.eaten == 1);
  ZG_CHECK(speechRaw->stopCount == 2);

  // Finish the toggle session cleanly
  zg::server::SpeechEvent finalToggleEv;
  finalToggleEv.kind = zg::server::SpeechEventKind::Final;
  finalToggleEv.sessionId = speechRaw->lastStartCfg.sessionId;
  finalToggleEv.text = "手动结束";
  engine.onSpeechEvent(finalToggleEv);
  ZG_CHECK(!engine.isVoiceBusy());

  // Shared key test: set both asciiModeShortcut and voiceHoldKey to Ctrl_R
  {
    zg::Settings s2 = zg::Settings::load();
    s2.asciiModeShortcut = "Ctrl_R";
    s2.voiceHoldKey = "Ctrl_R";
    s2.voiceHoldThresholdMs = 200;
    ZG_CHECK(s2.save());
    engine.onConfigFileChanged();
    ZG_CHECK(engine.effectiveVoiceHoldVk() == VK_RCONTROL);

    // Short tap (< 200ms) -> cancels prewarm and toggles ASCII mode
    simulatedHoldDown = true;
    zg::ipc::WireKeyEvent ctrlDown;
    ctrlDown.vkCode = VK_RCONTROL;
    ctrlDown.mods = zg::ipc::kModCtrl | zg::ipc::kModVoiceKey;
    callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(ctrlDown), hdr, respPayload);
    ZG_CHECK(zg::ipc::decodeKeyEventResponse(respPayload.data(), respPayload.size(), kresp));
    ZG_CHECK(kresp.eaten == 0);  // Ctrl press never blocked during arming

    zg::ipc::WireKeyEvent ctrlUp;
    ctrlUp.vkCode = VK_RCONTROL;
    ctrlUp.mods = zg::ipc::kModKeyUp | zg::ipc::kModCtrlTap | zg::ipc::kModVoiceKey;
    callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(ctrlUp), hdr, respPayload);
    ZG_CHECK(zg::ipc::decodeKeyEventResponse(respPayload.data(), respPayload.size(), kresp));
    ZG_CHECK(kresp.eaten == 1);
    ZG_CHECK(kresp.asciiMode == 1);  // Switched to ASCII!
    ZG_CHECK(speechRaw->startCount == 2);  // Did NOT start voice

    // Long hold (>= 200ms) -> starts voice and release does NOT toggle ASCII back
    callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(ctrlDown), hdr, respPayload);
    std::this_thread::sleep_for(std::chrono::milliseconds(220));
    engine.onVoiceTick();
    ZG_CHECK(speechRaw->startCount == 3);
    callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(ctrlUp), hdr, respPayload);
    ZG_CHECK(zg::ipc::decodeKeyEventResponse(respPayload.data(), respPayload.size(), kresp));
    ZG_CHECK(kresp.eaten == 1);
    ZG_CHECK(kresp.asciiMode == 1);  // Still ASCII, did NOT toggle!
    ZG_CHECK(speechRaw->stopCount == 3);

    // Escape during Finishing cancels cleanly
    const int cancelsBeforeEsc = speechRaw->cancelCount;
    zg::ipc::WireKeyEvent escFinish;
    escFinish.vkCode = VK_ESCAPE;
    callEngine(engine, 1, zg::ipc::OP_KEY_EVENT, sid, zg::ipc::encodeKeyEvent(escFinish), hdr, respPayload);
    ZG_CHECK(zg::ipc::decodeKeyEventResponse(respPayload.data(), respPayload.size(), kresp));
    ZG_CHECK(kresp.eaten == 1);
    ZG_CHECK(!engine.isVoiceBusy());
    ZG_CHECK(speechRaw->cancelCount == cancelsBeforeEsc + 1);

    // Orphan voice ball pressDown cancelled via WM_CAPTURECHANGED releases prewarm
    const int prewarmsBefore = speechRaw->prewarmCount;
    const int cancelsBeforeBall = speechRaw->cancelCount;
    engine.onVoiceBallPressDown();
    ZG_CHECK(speechRaw->prewarmCount == prewarmsBefore + 1);
    engine.onVoiceBallPressCancelled();
    ZG_CHECK(speechRaw->cancelCount == cancelsBeforeBall + 1);

    // Toggling voiceKeepModelResident switches idle timeout between 300s and 0s + triggers warmup
    zg::Settings s3 = zg::Settings::load();
    s3.voiceKeepModelResident = false;
    ZG_CHECK(s3.save());
    engine.onConfigFileChanged();
    ZG_CHECK(speechRaw->lastIdleTimeoutSec == 300);

    const int warmupsBefore = speechRaw->warmupCount;
    s3.voiceKeepModelResident = true;
    ZG_CHECK(s3.save());
    engine.onConfigFileChanged();
    ZG_CHECK(speechRaw->lastIdleTimeoutSec == 0);
    ZG_CHECK(speechRaw->warmupCount == warmupsBefore + 1);
  }

  // TypingStats verification for voice input:
  //   1) Long (>24 chars) voice utterance + prior segments count accurately with realistic typingMs,
  //      and Partial drafts never double-count;
  //   2) Voice dictation into a password field MUST NOT count into TypingStats.
  {
    // Long (>24 chars) utterance over >= 300ms speaking duration
    engine.onVoiceBallShortClick();
    zg::server::SpeechEvent readyLong;
    readyLong.kind = zg::server::SpeechEventKind::Ready;
    readyLong.sessionId = speechRaw->lastStartCfg.sessionId;
    engine.onSpeechEvent(readyLong);
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    engine.onVoiceBallFinishClick();
    zg::server::SpeechEvent finalLong;
    finalLong.kind = zg::server::SpeechEventKind::Final;
    finalLong.sessionId = speechRaw->lastStartCfg.sessionId;
    // 27 non-space Chinese chars (> kMaxCommitLength = 24)
    finalLong.text = "今天下午三点在会议室讨论一下接下来的产品需求规划和排期";
    engine.onSpeechEvent(finalLong);
    ZG_CHECK(!engine.isVoiceBusy());
    // Drain all previously queued pending commits (e.g. from finalToggleEv & finalLong)
    for (int i = 0; i < 8; ++i) {
      callEngine(engine, 1, zg::ipc::OP_POLL_PENDING_COMMIT, sid, {}, hdr, respPayload);
      zg::ipc::PollPendingCommitResponse drainResp{};
      if (!zg::ipc::decodePollPendingCommitResponse(
              respPayload.data(), respPayload.size(), drainResp) ||
          drainResp.hasMore == 0) {
        break;
      }
    }

    // Voice final commit with pangu_auto_space=true formats internal CN/EN spacing cleanly
    {
      zg::Settings sPangu = zg::Settings::load();
      sPangu.panguAutoSpace = true;
      ZG_CHECK(sPangu.save());
      engine.onConfigFileChanged();

      engine.onVoiceBallShortClick();
      zg::server::SpeechEvent finalPangu;
      finalPangu.kind = zg::server::SpeechEventKind::Final;
      finalPangu.sessionId = speechRaw->lastStartCfg.sessionId;
      finalPangu.text = "打开GitHub";
      engine.onSpeechEvent(finalPangu);
      callEngine(engine, 1, zg::ipc::OP_POLL_PENDING_COMMIT, sid, {}, hdr, respPayload);
      zg::ipc::PollPendingCommitResponse panguPoll{};
      ZG_CHECK(zg::ipc::decodePollPendingCommitResponse(
          respPayload.data(), respPayload.size(), panguPoll));
      ZG_CHECK(panguPoll.commitTextUTF8 == "打开 GitHub");

      sPangu.panguAutoSpace = false;
      ZG_CHECK(sPangu.save());
      engine.onConfigFileChanged();
    }

    // Password-scoped session: voice final commit MUST NOT increment TypingStats
    zg::ipc::FocusRequest pwdFocus;
    pwdFocus.focused = zg::ipc::kFocusFlagFocused;
    pwdFocus.caret = {100, 200, 102, 224};
    pwdFocus.inputScopeFlags = zg::ipc::kInputScopePassword;
    callEngine(engine, 1, zg::ipc::OP_FOCUS, sid,
               zg::ipc::encodeFocusRequest(pwdFocus), hdr, respPayload);

    engine.onVoiceBallShortClick();
    std::this_thread::sleep_for(std::chrono::milliseconds(150));
    engine.onVoiceBallFinishClick();
    zg::server::SpeechEvent finalPwd;
    finalPwd.kind = zg::server::SpeechEventKind::Final;
    finalPwd.sessionId = speechRaw->lastStartCfg.sessionId;
    finalPwd.text = "机密密码口令";
    engine.onSpeechEvent(finalPwd);
    ZG_CHECK(!engine.isVoiceBusy());
  }

  engine.shutdown();
  {
    const zg::TypingStatsRepository repo(zg::typingStatsDir());
    const zg::TypingStats todayStats =
        repo.read(zg::TypingStatsSession::defaultToday());
    // Counted voice commits:
    //   "测试语音，" (5) + "效果很好。" (5) + "手动结束" (4) + 27-char long utterance (27) + "打开GitHub" (8) = 49 chars
    //   Password field "机密密码口令" (6) MUST be excluded; Partial drafts MUST NOT double-count!
    ZG_CHECK(todayStats.committed == 49);
    ZG_CHECK(todayStats.commits == 5);
    ZG_CHECK(todayStats.typingMs >= 250);
  }
  fs::remove_all(tmpHome, ec);
}

}  // namespace

int main() {
  testWireAndJsonCodecs();
  testStatusBarMicButton();
  testVoiceBallMultilineAndScroll();
  testServerVoiceStateMachine();
  if (g_failures == 0) {
    std::printf("OK: Windows voice state machine, IPC & UI tests passed\n");
    return 0;
  }
  std::fprintf(stderr, "FAILED: %d assertions failed\n", g_failures);
  return 1;
}
