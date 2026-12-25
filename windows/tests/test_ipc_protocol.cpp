// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "ipc_protocol.h"

#define ZG_CHECK(expr)                                                            \
  do {                                                                            \
    if (!(expr)) {                                                                \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr);        \
      std::exit(1);                                                               \
    }                                                                             \
  } while (0)

using namespace zg::ipc;

namespace {

void testFrameValidationAndHeader() {
  ZG_CHECK(!validateBodyLength(0));
  ZG_CHECK(!validateBodyLength(15));
  ZG_CHECK(validateBodyLength(16));
  ZG_CHECK(validateBodyLength(kMaxFrameBytes));
  ZG_CHECK(!validateBodyLength(kMaxFrameBytes + 1));
  ZG_CHECK(!validateBodyLength(64u * 1024u * 1024u));

  const auto frame = encodeFrame(OP_HELLO, kFlagNone, 42, {1, 2, 3, 4});
  ZG_CHECK(frame.size() == 4 + 16 + 4);
  uint32_t bodyLen = 0;
  std::memcpy(&bodyLen, frame.data(), 4);
  ZG_CHECK(bodyLen == 20);

  MsgHeader hdr{};
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  ZG_CHECK(decodeBodyHeader(frame.data() + 4, bodyLen, hdr, payload, payloadLen));
  ZG_CHECK(hdr.magic == kMagic);
  ZG_CHECK(hdr.version == kProtocolVersion);
  ZG_CHECK(hdr.op == OP_HELLO);
  ZG_CHECK(hdr.flags == kFlagNone);
  ZG_CHECK(hdr.sessionId == 42);
  ZG_CHECK(payloadLen == 4);
  ZG_CHECK(payload[0] == 1 && payload[3] == 4);

  // Bad magic
  std::vector<uint8_t> badMagic(frame.begin() + 4, frame.end());
  badMagic[0] = 0xDE;
  badMagic[1] = 0xAD;
  ZG_CHECK(!decodeBodyHeader(badMagic.data(), badMagic.size(), hdr, payload, payloadLen));

  // Bad version
  std::vector<uint8_t> badVer(frame.begin() + 4, frame.end());
  badVer[2] = 99;
  badVer[3] = 0;
  ZG_CHECK(!decodeBodyHeader(badVer.data(), badVer.size(), hdr, payload, payloadLen));

  // Truncated header
  ZG_CHECK(!decodeBodyHeader(badVer.data(), 10, hdr, payload, payloadLen));
}

void testHelloAndControlCodecs() {
  HelloRequest hReq{12345, 32, 1, 0x123456789ABCDEF0ULL, 0x804D};
  const auto hBytes = encodeHelloRequest(hReq);
  ZG_CHECK(hBytes.size() == 20);
  HelloRequest hOut{};
  ZG_CHECK(decodeHelloRequest(hBytes.data(), hBytes.size(), hOut));
  ZG_CHECK(hOut.pid == 12345);
  ZG_CHECK(hOut.arch == 32);
  ZG_CHECK(hOut.uiLess == 1);
  ZG_CHECK(hOut.clientNotifyHwnd == 0x123456789ABCDEF0ULL);
  ZG_CHECK(hOut.clientNotifyMsg == 0x804D);

  // Truncated hello
  ZG_CHECK(!decodeHelloRequest(hBytes.data(), 19, hOut));

  // Optional trailing appId on HelloRequest (backward compatible with legacy 20-byte frame)
  HelloRequest hExt{12345, 64, 0, 0, 0, "code.exe"};
  const auto hExtBytes = encodeHelloRequest(hExt);
  ZG_CHECK(hExtBytes.size() > 20);
  HelloRequest hExtOut{};
  ZG_CHECK(decodeHelloRequest(hExtBytes.data(), hExtBytes.size(), hExtOut));
  ZG_CHECK(hExtOut.pid == 12345 && hExtOut.appId == "code.exe");
  HelloRequest hLegacyFromExt{};
  ZG_CHECK(decodeHelloRequest(hBytes.data(), hBytes.size(), hLegacyFromExt));
  ZG_CHECK(hLegacyFromExt.appId.empty());

  HelloResponse hr{9876543210ULL};
  const auto hrBytes = encodeHelloResponse(hr);
  HelloResponse hrOut{};
  ZG_CHECK(decodeHelloResponse(hrBytes.data(), hrBytes.size(), hrOut));
  ZG_CHECK(hrOut.sessionId == 9876543210ULL);

  FocusRequest fReq{1, {10, 20, 30, 40}};
  const auto fBytes = encodeFocusRequest(fReq);
  ZG_CHECK(fBytes.size() == 17);
  FocusRequest fOut{};
  ZG_CHECK(decodeFocusRequest(fBytes.data(), fBytes.size(), fOut));
  ZG_CHECK(fOut.focused == 1 && fOut.caret.left == 10 && fOut.caret.bottom == 40);
  ZG_CHECK(fOut.appId.empty() && fOut.inputScopeFlags == kInputScopeNone);

  // Optional trailing appId + inputScopeFlags on FocusRequest
  FocusRequest fExt{1, {1, 2, 3, 4}, "chrome.exe", kInputScopeUrl | kInputScopeSearch};
  const auto fExtBytes = encodeFocusRequest(fExt);
  ZG_CHECK(fExtBytes.size() > 17);
  FocusRequest fExtOut{};
  ZG_CHECK(decodeFocusRequest(fExtBytes.data(), fExtBytes.size(), fExtOut));
  ZG_CHECK(fExtOut.focused == 1 && fExtOut.appId == "chrome.exe");
  ZG_CHECK(fExtOut.inputScopeFlags == (kInputScopeUrl | kInputScopeSearch));

  // Scope-only FocusRequest (empty appId, non-zero inputScopeFlags)
  FocusRequest fScopeOnly{1, {}, "", kInputScopePassword};
  const auto fScopeBytes = encodeFocusRequest(fScopeOnly);
  FocusRequest fScopeOut{};
  ZG_CHECK(decodeFocusRequest(fScopeBytes.data(), fScopeBytes.size(), fScopeOut));
  ZG_CHECK(fScopeOut.appId.empty() && fScopeOut.inputScopeFlags == kInputScopePassword);

  ToggleOptionRequest tReq{"traditional", 1};
  const auto tBytes = encodeToggleOptionRequest(tReq);
  ToggleOptionRequest tOut{};
  ZG_CHECK(decodeToggleOptionRequest(tBytes.data(), tBytes.size(), tOut));
  ZG_CHECK(tOut.optionName == "traditional" && tOut.value == 1);

  ToggleOptionResponse tr{1, 0};
  const auto trBytes = encodeToggleOptionResponse(tr);
  ToggleOptionResponse trOut{};
  ZG_CHECK(decodeToggleOptionResponse(trBytes.data(), trBytes.size(), trOut));
  ZG_CHECK(trOut.asciiMode == 1 && trOut.traditional == 0);

  PollPendingCommitResponse pResp{"你好", "ni", 1};
  const auto pBytes = encodePollPendingCommitResponse(pResp);
  PollPendingCommitResponse pOut{};
  ZG_CHECK(decodePollPendingCommitResponse(pBytes.data(), pBytes.size(), pOut));
  ZG_CHECK(pOut.commitTextUTF8 == "你好" && pOut.preeditUTF8 == "ni" && pOut.hasMore == 1);

  GetPopupFrameRequest gfReq{77};
  const auto gfBytes = encodeGetPopupFrameRequest(gfReq);
  GetPopupFrameRequest gfOut{};
  ZG_CHECK(decodeGetPopupFrameRequest(gfBytes.data(), gfBytes.size(), gfOut));
  ZG_CHECK(gfOut.lastRevision == 77);

  PopupFrameResponse pfResp{};
  pfResp.visible = 1;
  pfResp.unchanged = 0;
  pfResp.windowAlpha = 240;
  pfResp.revision = 78;
  pfResp.left = 100;
  pfResp.top = 200;
  pfResp.width = 2;
  pfResp.height = 2;
  pfResp.bgraPixels.assign(16, 0xABu);
  const auto pfBytes = encodePopupFrameResponse(pfResp);
  PopupFrameResponse pfOut{};
  ZG_CHECK(decodePopupFrameResponse(pfBytes.data(), pfBytes.size(), pfOut));
  ZG_CHECK(pfOut.visible == 1 && pfOut.unchanged == 0 && pfOut.windowAlpha == 240);
  ZG_CHECK(pfOut.revision == 78 && pfOut.left == 100 && pfOut.top == 200);
  ZG_CHECK(pfOut.width == 2 && pfOut.height == 2 && pfOut.bgraPixels.size() == 16);
  ZG_CHECK(pfOut.bgraPixels[0] == 0xABu && pfOut.bgraPixels[15] == 0xABu);

  // Dimension/pixel-length mismatch must fail cleanly
  PopupFrameResponse badPf = pfResp;
  badPf.bgraPixels.resize(8);
  const auto badPfBytes = encodePopupFrameResponse(badPf);
  ZG_CHECK(!decodePopupFrameResponse(badPfBytes.data(), badPfBytes.size(), pfOut));

  PopupMouseRequest pmReq{kPopupMouseWheel, -120, 42, 18};
  const auto pmBytes = encodePopupMouseRequest(pmReq);
  PopupMouseRequest pmOut{};
  ZG_CHECK(decodePopupMouseRequest(pmBytes.data(), pmBytes.size(), pmOut));
  ZG_CHECK(pmOut.kind == kPopupMouseWheel && pmOut.wheelDelta == -120 && pmOut.x == 42 && pmOut.y == 18);

  PopupMouseResponse pmResp{1};
  const auto pmrBytes = encodePopupMouseResponse(pmResp);
  PopupMouseResponse pmrOut{};
  ZG_CHECK(decodePopupMouseResponse(pmrBytes.data(), pmrBytes.size(), pmrOut));
  ZG_CHECK(pmrOut.frameDirty == 1);
}

void testKeyEventCodecsAndBounds() {
  WireKeyEvent ev;
  ev.charCode = 'A';
  ev.vkCode = 0x41;
  ev.mods = kModShift;
  ev.caret = {100, 200, 102, 220};
  ev.surroundingBeforeUTF8 = "测试1";
  ev.surroundingAfterUTF8 = "）";
  ev.hasSelection = 0;

  const auto bytes = encodeKeyEvent(ev);
  WireKeyEvent out{};
  ZG_CHECK(decodeKeyEvent(bytes.data(), bytes.size(), out));
  ZG_CHECK(out.charCode == 'A');
  ZG_CHECK(out.vkCode == 0x41);
  ZG_CHECK(out.mods == kModShift);
  ZG_CHECK(out.caret.left == 100 && out.caret.bottom == 220);
  ZG_CHECK(out.surroundingBeforeUTF8 == "测试1");
  ZG_CHECK(out.surroundingAfterUTF8 == "）");

  // Malformed oversized string length inside payload must fail cleanly without OOM
  std::vector<uint8_t> malicious = bytes;
  const uint32_t hugeLen = 0x7FFFFFFFu;
  std::memcpy(malicious.data() + 22, &hugeLen, 4);
  ZG_CHECK(!decodeKeyEvent(malicious.data(), malicious.size(), out));

  // KeyEventResponse signed cursorBackSteps (+1 and -1)
  KeyEventResponse kr;
  kr.eaten = 1;
  kr.commitTextUTF8 = "（）";
  kr.preeditUTF8 = "";
  kr.preeditCaretBytes = 0;
  kr.cursorBackSteps = -1;
  kr.asciiMode = 0;
  kr.traditional = 1;
  kr.showPopup = 0;
  const auto krBytes = encodeKeyEventResponse(kr);
  KeyEventResponse krOut{};
  ZG_CHECK(decodeKeyEventResponse(krBytes.data(), krBytes.size(), krOut));
  ZG_CHECK(krOut.eaten == 1);
  ZG_CHECK(krOut.commitTextUTF8 == "（）");
  ZG_CHECK(krOut.cursorBackSteps == -1);
  ZG_CHECK(krOut.traditional == 1);
}

void testUtf8Sanitizer() {
  // Valid ASCII + CJK + 4-byte emoji preserved identically
  const std::string valid = "hello你好😄";
  ZG_CHECK(sanitizeUtf8(valid) == valid);

  // Embedded NUL byte is replaced with U+FFFD (EF BF BD)
  ZG_CHECK(sanitizeUtf8(std::string_view("a\0b", 3)) == std::string("a\xEF\xBF\xBD" "b"));

  // Overlong, surrogate, stray continuation, truncated, and 4KB 0xFF
  const std::string bad4k(4096, '\xFF');
  const std::string cleaned4k = sanitizeUtf8(bad4k);
  ZG_CHECK(cleaned4k.size() == 4096 * 3);
  for (size_t i = 0; i < cleaned4k.size(); i += 3) {
    ZG_CHECK(static_cast<uint8_t>(cleaned4k[i]) == 0xEF);
    ZG_CHECK(static_cast<uint8_t>(cleaned4k[i + 1]) == 0xBF);
    ZG_CHECK(static_cast<uint8_t>(cleaned4k[i + 2]) == 0xBD);
  }

  const std::string mixedBad = std::string("a\xC0\xAF") + "中\xED\xA0\x80" + "9";
  const std::string cleanedMixed = sanitizeUtf8(mixedBad);
  ZG_CHECK(cleanedMixed.front() == 'a');
  ZG_CHECK(cleanedMixed.back() == '9');
  ZG_CHECK(cleanedMixed.find("中") != std::string::npos);

  // Wire decode sanitizes invalid surrounding UTF-8
  WireKeyEvent ev;
  ev.charCode = 'n';
  ev.surroundingBeforeUTF8 = bad4k;
  const auto enc = encodeKeyEvent(ev);
  WireKeyEvent dec{};
  ZG_CHECK(decodeKeyEvent(enc.data(), enc.size(), dec));
  ZG_CHECK(dec.surroundingBeforeUTF8 == cleaned4k);
}

}  // namespace

int main() {
  testFrameValidationAndHeader();
  testHelloAndControlCodecs();
  testKeyEventCodecsAndBounds();
  testUtf8Sanitizer();
  std::printf("test_ipc_protocol: all assertions passed\n");
  return 0;
}
