// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Pure C++20 Named Pipe IPC wire protocol definitions & serialization.
// Shared by x64 ZheGuangServer.exe and x64/x86 ZheGuangTSF*.dll.
// MUST NOT include <windows.h>, <rime_api.h>, or any server/core headers.

#ifndef ZG_WINDOWS_COMMON_IPC_PROTOCOL_H_
#define ZG_WINDOWS_COMMON_IPC_PROTOCOL_H_

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

namespace zg::ipc {

inline constexpr uint16_t kMagic = 0x5A47u;  // 'ZG'
inline constexpr uint16_t kProtocolVersion = 1u;
inline constexpr uint32_t kMaxFrameBytes = 4u * 1024u * 1024u;  // 4 MiB

inline constexpr uint16_t kFlagNone = 0x0000u;
inline constexpr uint16_t kFlagError = 0x0001u;

enum OpCode : uint16_t {
  OP_HELLO = 1,
  OP_KEY_EVENT = 2,
  OP_FOCUS = 3,
  OP_RESET = 4,
  OP_END_SESSION = 5,
  OP_TOGGLE_OPTION = 6,
  OP_POLL_PENDING_COMMIT = 7,
  OP_GET_POPUP_FRAME = 8,
  OP_POPUP_MOUSE = 9,
};

// Bit flags carried in HelloRequest::uiLess (low bit remains legacy uiLess=1).
inline constexpr uint16_t kHelloFlagUiLess = 0x0001u;
inline constexpr uint16_t kHelloFlagClientPopup = 0x0002u;

// Bit flags carried in FocusRequest::focused (low bit remains legacy focused=1).
inline constexpr uint8_t kFocusFlagFocused = 0x01u;
inline constexpr uint8_t kFocusFlagClientPopup = 0x02u;

// Bit flags describing the focused editor's semantic input scope (Windows ITfInputScope /
// ES_PASSWORD / ES_NUMBER, macOS IsSecureEventInputEnabled, Linux capabilityFlags).
enum InputScopeFlags : uint32_t {
  kInputScopeNone = 0u,
  kInputScopePassword = 1u << 0,
  kInputScopeUrl = 1u << 1,
  kInputScopeEmail = 1u << 2,
  kInputScopeNumber = 1u << 3,
  kInputScopeSearch = 1u << 4,
  kInputScopeCode = 1u << 5,
};

// WPARAM values for clientNotifyMsg PostMessageW notifications.
inline constexpr uint32_t kNotifyPendingCommit = 0u;
inline constexpr uint32_t kNotifyPopupFrame = 1u;
inline constexpr uint32_t kNotifyAsciiMode = 2u;
inline constexpr uint32_t kNotifyVoiceConfig = 3u;

// Bit layout for kNotifyVoiceConfig LPARAM (and HelloResponse::voiceFlags).
inline constexpr uint32_t kVoiceNotifyVkMask = 0xFFFFu;
inline constexpr uint32_t kVoiceNotifyTrackCaretBit = (1u << 16);
inline constexpr uint32_t kVoiceNotifyListeningBit = (1u << 17);
inline constexpr uint8_t kVoiceFlagTrackCaret = 0x01u;
inline constexpr uint8_t kVoiceFlagListening = 0x02u;

inline constexpr uint32_t packVoiceNotifyLParam(uint16_t holdVk,
                                                bool trackCaret,
                                                bool listening) {
  return static_cast<uint32_t>(holdVk) |
         (trackCaret ? kVoiceNotifyTrackCaretBit : 0u) |
         (listening ? kVoiceNotifyListeningBit : 0u);
}

enum PopupMouseKind : uint8_t {
  kPopupMouseMove = 1,
  kPopupMouseLeave = 2,
  kPopupMouseLButtonDown = 3,
  kPopupMouseLButtonUp = 4,
  kPopupMouseWheel = 5,
};

enum KeyMods : uint16_t {
  kModShift = 0x0001u,
  kModCtrl = 0x0002u,
  kModAlt = 0x0004u,
  kModShiftTap = 0x0008u,
  kModCtrlShiftF = 0x0010u,  // Legacy wire bit; traditional toggle is menu/custom shortcut driven.
  kModCapsLock = 0x0020u,
  kModKeyUp = 0x0040u,
  kModSuper = 0x0080u,
  kModCtrlTap = 0x0100u,
  kModKeyRepeat = 0x0200u,
  kModVoiceKey = 0x0400u,
};

#pragma pack(push, 1)
struct MsgHeader {
  uint16_t magic = kMagic;
  uint16_t version = kProtocolVersion;
  uint16_t op = 0;
  uint16_t flags = kFlagNone;
  uint64_t sessionId = 0;
};
#pragma pack(pop)

static_assert(sizeof(MsgHeader) == 16, "MsgHeader must be 16 bytes");

struct WireRect {
  int32_t left = 0;
  int32_t top = 0;
  int32_t right = 0;
  int32_t bottom = 0;
};

struct HelloRequest {
  uint32_t pid = 0;
  uint16_t arch = 64;
  uint16_t uiLess = 0;
  uint64_t clientNotifyHwnd = 0;
  uint32_t clientNotifyMsg = 0;
  // Optional trailing wire field (omitted on wire when empty for full backward compatibility).
  std::string appId;
};

struct HelloResponse {
  uint64_t sessionId = 0;
  uint16_t voiceHoldVk = 0;
  uint8_t voiceFlags = 0;
};

struct WireKeyEvent {
  uint16_t charCode = 0;
  uint16_t vkCode = 0;
  uint16_t mods = 0;
  WireRect caret{};
  std::string surroundingBeforeUTF8;
  std::string surroundingAfterUTF8;
  uint16_t hasSelection = 0;
};

struct KeyEventResponse {
  uint8_t eaten = 0;
  std::string commitTextUTF8;
  std::string preeditUTF8;
  uint32_t preeditCaretBytes = 0;
  // Signed UTF-16 step adjustment after inserting commitTextUTF8:
  //   > 0 : move caret backward by N UTF-16 code units (auto-pair)
  //   < 0 : move caret forward by -N UTF-16 code units (closing-punct skip, -1 = 0xFFFFFFFFu)
  //     0 : no caret adjustment
  int32_t cursorBackSteps = 0;
  uint8_t asciiMode = 0;
  uint8_t traditional = 0;
  uint8_t showPopup = 0;
};

struct FocusRequest {
  uint8_t focused = 0;
  WireRect caret{};
  // Optional trailing wire fields (omitted on wire when both are default for backward compatibility).
  std::string appId;
  uint32_t inputScopeFlags = kInputScopeNone;
};

struct FocusResponse {
  uint8_t ack = 1;
};

struct ResetResponse {
  std::string commitOrClearUTF8;
};

struct ToggleOptionRequest {
  std::string optionName;
  uint8_t value = 0;
};

struct ToggleOptionResponse {
  uint8_t asciiMode = 0;
  uint8_t traditional = 0;
};

struct PollPendingCommitResponse {
  std::string commitTextUTF8;
  std::string preeditUTF8;
  uint8_t hasMore = 0;
};

struct GetPopupFrameRequest {
  uint64_t lastRevision = 0;
};

struct PopupFrameResponse {
  uint8_t visible = 0;
  uint8_t unchanged = 0;
  uint8_t windowAlpha = 255;
  uint8_t reserved = 0;
  uint64_t revision = 0;
  int32_t left = 0;
  int32_t top = 0;
  int32_t width = 0;
  int32_t height = 0;
  std::vector<uint8_t> bgraPixels;
};

struct PopupMouseRequest {
  uint8_t kind = 0;
  int16_t wheelDelta = 0;
  int32_t x = 0;
  int32_t y = 0;
};

struct PopupMouseResponse {
  uint8_t frameDirty = 0;
};

// Replaces malformed UTF-8 byte sequences and NUL bytes with U+FFFD (EF BF BD).
std::string sanitizeUtf8(std::string_view input);

// Frame-level checks & framing ([uint32_t bodyLen][MsgHeader][payload]).
bool validateBodyLength(uint32_t bodyLen);
std::vector<uint8_t> encodeFrame(uint16_t op, uint16_t flags, uint64_t sessionId,
                                 const std::vector<uint8_t>& payload);
bool decodeBodyHeader(const uint8_t* body, size_t bodyLen, MsgHeader& outHdr,
                      const uint8_t*& outPayload, size_t& outPayloadLen);

// Per-operation codecs.
std::vector<uint8_t> encodeHelloRequest(const HelloRequest& req);
bool decodeHelloRequest(const uint8_t* data, size_t len, HelloRequest& out);

std::vector<uint8_t> encodeHelloResponse(const HelloResponse& resp);
bool decodeHelloResponse(const uint8_t* data, size_t len, HelloResponse& out);

std::vector<uint8_t> encodeKeyEvent(const WireKeyEvent& ev);
bool decodeKeyEvent(const uint8_t* data, size_t len, WireKeyEvent& out);

std::vector<uint8_t> encodeKeyEventResponse(const KeyEventResponse& resp);
bool decodeKeyEventResponse(const uint8_t* data, size_t len, KeyEventResponse& out);

std::vector<uint8_t> encodeFocusRequest(const FocusRequest& req);
bool decodeFocusRequest(const uint8_t* data, size_t len, FocusRequest& out);

std::vector<uint8_t> encodeFocusResponse(const FocusResponse& resp);
bool decodeFocusResponse(const uint8_t* data, size_t len, FocusResponse& out);

std::vector<uint8_t> encodeResetResponse(const ResetResponse& resp);
bool decodeResetResponse(const uint8_t* data, size_t len, ResetResponse& out);

std::vector<uint8_t> encodeToggleOptionRequest(const ToggleOptionRequest& req);
bool decodeToggleOptionRequest(const uint8_t* data, size_t len, ToggleOptionRequest& out);

std::vector<uint8_t> encodeToggleOptionResponse(const ToggleOptionResponse& resp);
bool decodeToggleOptionResponse(const uint8_t* data, size_t len, ToggleOptionResponse& out);

std::vector<uint8_t> encodePollPendingCommitResponse(const PollPendingCommitResponse& resp);
bool decodePollPendingCommitResponse(const uint8_t* data, size_t len,
                                     PollPendingCommitResponse& out);

std::vector<uint8_t> encodeGetPopupFrameRequest(const GetPopupFrameRequest& req);
bool decodeGetPopupFrameRequest(const uint8_t* data, size_t len, GetPopupFrameRequest& out);

std::vector<uint8_t> encodePopupFrameResponse(const PopupFrameResponse& resp);
bool decodePopupFrameResponse(const uint8_t* data, size_t len, PopupFrameResponse& out);

std::vector<uint8_t> encodePopupMouseRequest(const PopupMouseRequest& req);
bool decodePopupMouseRequest(const uint8_t* data, size_t len, PopupMouseRequest& out);

std::vector<uint8_t> encodePopupMouseResponse(const PopupMouseResponse& resp);
bool decodePopupMouseResponse(const uint8_t* data, size_t len, PopupMouseResponse& out);

}  // namespace zg::ipc

#endif  // ZG_WINDOWS_COMMON_IPC_PROTOCOL_H_
