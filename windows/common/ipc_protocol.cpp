// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "ipc_protocol.h"

#include <cstring>

namespace zg::ipc {
namespace {

void writeU8(std::vector<uint8_t>& out, uint8_t v) { out.push_back(v); }

void writeU16(std::vector<uint8_t>& out, uint16_t v) {
  const auto* p = reinterpret_cast<const uint8_t*>(&v);
  out.insert(out.end(), p, p + sizeof(v));
}

void writeU32(std::vector<uint8_t>& out, uint32_t v) {
  const auto* p = reinterpret_cast<const uint8_t*>(&v);
  out.insert(out.end(), p, p + sizeof(v));
}

void writeI32(std::vector<uint8_t>& out, int32_t v) {
  const auto* p = reinterpret_cast<const uint8_t*>(&v);
  out.insert(out.end(), p, p + sizeof(v));
}

void writeU64(std::vector<uint8_t>& out, uint64_t v) {
  const auto* p = reinterpret_cast<const uint8_t*>(&v);
  out.insert(out.end(), p, p + sizeof(v));
}

void writeStr(std::vector<uint8_t>& out, std::string_view s) {
  const uint32_t len = static_cast<uint32_t>(s.size());
  writeU32(out, len);
  if (len > 0) {
    out.insert(out.end(), reinterpret_cast<const uint8_t*>(s.data()),
               reinterpret_cast<const uint8_t*>(s.data()) + len);
  }
}

class Reader {
 public:
  Reader(const uint8_t* data, size_t len) : data_(data), len_(len) {}

  bool readU8(uint8_t& out) {
    if (len_ - off_ < 1) return false;
    out = data_[off_++];
    return true;
  }

  bool readU16(uint16_t& out) {
    if (len_ - off_ < 2) return false;
    std::memcpy(&out, data_ + off_, 2);
    off_ += 2;
    return true;
  }

  bool readU32(uint32_t& out) {
    if (len_ - off_ < 4) return false;
    std::memcpy(&out, data_ + off_, 4);
    off_ += 4;
    return true;
  }

  bool readI32(int32_t& out) {
    if (len_ - off_ < 4) return false;
    std::memcpy(&out, data_ + off_, 4);
    off_ += 4;
    return true;
  }

  bool readU64(uint64_t& out) {
    if (len_ - off_ < 8) return false;
    std::memcpy(&out, data_ + off_, 8);
    off_ += 8;
    return true;
  }

  bool readStr(std::string& out) {
    uint32_t n = 0;
    if (!readU32(n)) return false;
    if (static_cast<size_t>(n) > len_ - off_) return false;
    out.assign(reinterpret_cast<const char*>(data_ + off_), n);
    off_ += n;
    return true;
  }

  size_t remaining() const { return len_ - off_; }

 private:
  const uint8_t* data_ = nullptr;
  size_t len_ = 0;
  size_t off_ = 0;
};

void appendReplacement(std::string& out) {
  out.push_back(static_cast<char>(0xEF));
  out.push_back(static_cast<char>(0xBF));
  out.push_back(static_cast<char>(0xBD));
}

}  // namespace

std::string sanitizeUtf8(std::string_view input) {
  std::string out;
  out.reserve(input.size());
  size_t i = 0;
  const size_t n = input.size();
  while (i < n) {
    const uint8_t b0 = static_cast<uint8_t>(input[i]);
    if (b0 == 0) {
      appendReplacement(out);
      ++i;
      continue;
    }
    if (b0 < 0x80u) {
      out.push_back(static_cast<char>(b0));
      ++i;
      continue;
    }
    if ((b0 & 0xE0u) == 0xC0u) {
      if (i + 1 < n) {
        const uint8_t b1 = static_cast<uint8_t>(input[i + 1]);
        if ((b1 & 0xC0u) == 0x80u && b0 >= 0xC2u) {
          out.push_back(static_cast<char>(b0));
          out.push_back(static_cast<char>(b1));
          i += 2;
          continue;
        }
      }
      appendReplacement(out);
      ++i;
      continue;
    }
    if ((b0 & 0xF0u) == 0xE0u) {
      if (i + 2 < n) {
        const uint8_t b1 = static_cast<uint8_t>(input[i + 1]);
        const uint8_t b2 = static_cast<uint8_t>(input[i + 2]);
        const bool okCont = (b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u;
        const bool overlong = (b0 == 0xE0u && b1 < 0xA0u);
        const bool surrogate = (b0 == 0xEDu && b1 >= 0xA0u);
        if (okCont && !overlong && !surrogate) {
          out.push_back(static_cast<char>(b0));
          out.push_back(static_cast<char>(b1));
          out.push_back(static_cast<char>(b2));
          i += 3;
          continue;
        }
      }
      appendReplacement(out);
      ++i;
      continue;
    }
    if ((b0 & 0xF8u) == 0xF0u && b0 <= 0xF4u) {
      if (i + 3 < n) {
        const uint8_t b1 = static_cast<uint8_t>(input[i + 1]);
        const uint8_t b2 = static_cast<uint8_t>(input[i + 2]);
        const uint8_t b3 = static_cast<uint8_t>(input[i + 3]);
        const bool okCont = (b1 & 0xC0u) == 0x80u &&
                            (b2 & 0xC0u) == 0x80u &&
                            (b3 & 0xC0u) == 0x80u;
        const bool overlong = (b0 == 0xF0u && b1 < 0x90u);
        const bool aboveMax = (b0 == 0xF4u && b1 > 0x8Fu);
        if (okCont && !overlong && !aboveMax) {
          out.push_back(static_cast<char>(b0));
          out.push_back(static_cast<char>(b1));
          out.push_back(static_cast<char>(b2));
          out.push_back(static_cast<char>(b3));
          i += 4;
          continue;
        }
      }
      appendReplacement(out);
      ++i;
      continue;
    }
    appendReplacement(out);
    ++i;
  }
  return out;
}

bool validateBodyLength(uint32_t bodyLen) {
  return bodyLen >= sizeof(MsgHeader) && bodyLen <= kMaxFrameBytes;
}

std::vector<uint8_t> encodeFrame(uint16_t op, uint16_t flags, uint64_t sessionId,
                                 const std::vector<uint8_t>& payload) {
  const uint32_t bodyLen = static_cast<uint32_t>(sizeof(MsgHeader) + payload.size());
  MsgHeader hdr;
  hdr.magic = kMagic;
  hdr.version = kProtocolVersion;
  hdr.op = op;
  hdr.flags = flags;
  hdr.sessionId = sessionId;

  std::vector<uint8_t> frame;
  frame.reserve(sizeof(uint32_t) + bodyLen);
  writeU32(frame, bodyLen);
  const auto* hp = reinterpret_cast<const uint8_t*>(&hdr);
  frame.insert(frame.end(), hp, hp + sizeof(hdr));
  frame.insert(frame.end(), payload.begin(), payload.end());
  return frame;
}

bool decodeBodyHeader(const uint8_t* body, size_t bodyLen, MsgHeader& outHdr,
                      const uint8_t*& outPayload, size_t& outPayloadLen) {
  if (body == nullptr || bodyLen < sizeof(MsgHeader) || bodyLen > kMaxFrameBytes) {
    return false;
  }
  std::memcpy(&outHdr, body, sizeof(MsgHeader));
  if (outHdr.magic != kMagic || outHdr.version != kProtocolVersion) {
    return false;
  }
  outPayload = body + sizeof(MsgHeader);
  outPayloadLen = bodyLen - sizeof(MsgHeader);
  return true;
}

std::vector<uint8_t> encodeHelloRequest(const HelloRequest& req) {
  std::vector<uint8_t> out;
  out.reserve(20 + (req.appId.empty() ? 0 : (4 + req.appId.size())));
  writeU32(out, req.pid);
  writeU16(out, req.arch);
  writeU16(out, req.uiLess);
  writeU64(out, req.clientNotifyHwnd);
  writeU32(out, req.clientNotifyMsg);
  if (!req.appId.empty()) {
    writeStr(out, req.appId);
  }
  return out;
}

bool decodeHelloRequest(const uint8_t* data, size_t len, HelloRequest& out) {
  Reader r(data, len);
  if (!r.readU32(out.pid) ||
      !r.readU16(out.arch) ||
      !r.readU16(out.uiLess) ||
      !r.readU64(out.clientNotifyHwnd) ||
      !r.readU32(out.clientNotifyMsg)) {
    return false;
  }
  if (r.remaining() >= 4) {
    if (!r.readStr(out.appId)) return false;
    out.appId = sanitizeUtf8(out.appId);
  } else {
    out.appId.clear();
  }
  return true;
}

std::vector<uint8_t> encodeHelloResponse(const HelloResponse& resp) {
  std::vector<uint8_t> out;
  out.reserve(11);
  writeU64(out, resp.sessionId);
  writeU16(out, resp.voiceHoldVk);
  writeU8(out, resp.voiceFlags);
  return out;
}

bool decodeHelloResponse(const uint8_t* data, size_t len, HelloResponse& out) {
  Reader r(data, len);
  if (!r.readU64(out.sessionId)) return false;
  if (r.remaining() >= 2) {
    if (!r.readU16(out.voiceHoldVk)) return false;
  } else {
    out.voiceHoldVk = 0;
  }
  if (r.remaining() >= 1) {
    if (!r.readU8(out.voiceFlags)) return false;
  } else {
    out.voiceFlags = 0;
  }
  return true;
}

std::vector<uint8_t> encodeKeyEvent(const WireKeyEvent& ev) {
  std::vector<uint8_t> out;
  out.reserve(32 + ev.surroundingBeforeUTF8.size() + ev.surroundingAfterUTF8.size());
  writeU16(out, ev.charCode);
  writeU16(out, ev.vkCode);
  writeU16(out, ev.mods);
  writeI32(out, ev.caret.left);
  writeI32(out, ev.caret.top);
  writeI32(out, ev.caret.right);
  writeI32(out, ev.caret.bottom);
  writeStr(out, ev.surroundingBeforeUTF8);
  writeStr(out, ev.surroundingAfterUTF8);
  writeU16(out, ev.hasSelection);
  return out;
}

bool decodeKeyEvent(const uint8_t* data, size_t len, WireKeyEvent& out) {
  Reader r(data, len);
  if (!r.readU16(out.charCode) ||
      !r.readU16(out.vkCode) ||
      !r.readU16(out.mods) ||
      !r.readI32(out.caret.left) ||
      !r.readI32(out.caret.top) ||
      !r.readI32(out.caret.right) ||
      !r.readI32(out.caret.bottom) ||
      !r.readStr(out.surroundingBeforeUTF8) ||
      !r.readStr(out.surroundingAfterUTF8) ||
      !r.readU16(out.hasSelection)) {
    return false;
  }
  out.surroundingBeforeUTF8 = sanitizeUtf8(out.surroundingBeforeUTF8);
  out.surroundingAfterUTF8 = sanitizeUtf8(out.surroundingAfterUTF8);
  return true;
}

std::vector<uint8_t> encodeKeyEventResponse(const KeyEventResponse& resp) {
  std::vector<uint8_t> out;
  out.reserve(24 + resp.commitTextUTF8.size() + resp.preeditUTF8.size());
  writeU8(out, resp.eaten);
  writeStr(out, resp.commitTextUTF8);
  writeStr(out, resp.preeditUTF8);
  writeU32(out, resp.preeditCaretBytes);
  writeI32(out, resp.cursorBackSteps);
  writeU8(out, resp.asciiMode);
  writeU8(out, resp.traditional);
  writeU8(out, resp.showPopup);
  return out;
}

bool decodeKeyEventResponse(const uint8_t* data, size_t len, KeyEventResponse& out) {
  Reader r(data, len);
  return r.readU8(out.eaten) &&
         r.readStr(out.commitTextUTF8) &&
         r.readStr(out.preeditUTF8) &&
         r.readU32(out.preeditCaretBytes) &&
         r.readI32(out.cursorBackSteps) &&
         r.readU8(out.asciiMode) &&
         r.readU8(out.traditional) &&
         r.readU8(out.showPopup);
}

std::vector<uint8_t> encodeFocusRequest(const FocusRequest& req) {
  std::vector<uint8_t> out;
  const bool hasExt = !req.appId.empty() || req.inputScopeFlags != kInputScopeNone;
  out.reserve(17 + (hasExt ? (8 + req.appId.size()) : 0));
  writeU8(out, req.focused);
  writeI32(out, req.caret.left);
  writeI32(out, req.caret.top);
  writeI32(out, req.caret.right);
  writeI32(out, req.caret.bottom);
  if (hasExt) {
    writeStr(out, req.appId);
    writeU32(out, req.inputScopeFlags);
  }
  return out;
}

bool decodeFocusRequest(const uint8_t* data, size_t len, FocusRequest& out) {
  Reader r(data, len);
  if (!r.readU8(out.focused) ||
      !r.readI32(out.caret.left) ||
      !r.readI32(out.caret.top) ||
      !r.readI32(out.caret.right) ||
      !r.readI32(out.caret.bottom)) {
    return false;
  }
  if (r.remaining() >= 4) {
    if (!r.readStr(out.appId)) return false;
    out.appId = sanitizeUtf8(out.appId);
  } else {
    out.appId.clear();
  }
  if (r.remaining() >= 4) {
    if (!r.readU32(out.inputScopeFlags)) return false;
  } else {
    out.inputScopeFlags = kInputScopeNone;
  }
  return true;
}

std::vector<uint8_t> encodeFocusResponse(const FocusResponse& resp) {
  return {resp.ack};
}

bool decodeFocusResponse(const uint8_t* data, size_t len, FocusResponse& out) {
  if (len == 0) {
    out.ack = 1;
    return true;
  }
  Reader r(data, len);
  return r.readU8(out.ack);
}

std::vector<uint8_t> encodeResetResponse(const ResetResponse& resp) {
  std::vector<uint8_t> out;
  writeStr(out, resp.commitOrClearUTF8);
  return out;
}

bool decodeResetResponse(const uint8_t* data, size_t len, ResetResponse& out) {
  if (len == 0) {
    out.commitOrClearUTF8.clear();
    return true;
  }
  Reader r(data, len);
  return r.readStr(out.commitOrClearUTF8);
}

std::vector<uint8_t> encodeToggleOptionRequest(const ToggleOptionRequest& req) {
  std::vector<uint8_t> out;
  writeStr(out, req.optionName);
  writeU8(out, req.value);
  return out;
}

bool decodeToggleOptionRequest(const uint8_t* data, size_t len, ToggleOptionRequest& out) {
  Reader r(data, len);
  if (!r.readStr(out.optionName) || !r.readU8(out.value)) {
    return false;
  }
  out.optionName = sanitizeUtf8(out.optionName);
  return true;
}

std::vector<uint8_t> encodeToggleOptionResponse(const ToggleOptionResponse& resp) {
  return {resp.asciiMode, resp.traditional};
}

bool decodeToggleOptionResponse(const uint8_t* data, size_t len, ToggleOptionResponse& out) {
  Reader r(data, len);
  return r.readU8(out.asciiMode) && r.readU8(out.traditional);
}

std::vector<uint8_t> encodePollPendingCommitResponse(const PollPendingCommitResponse& resp) {
  std::vector<uint8_t> out;
  writeStr(out, resp.commitTextUTF8);
  writeStr(out, resp.preeditUTF8);
  writeU8(out, resp.hasMore);
  return out;
}

bool decodePollPendingCommitResponse(const uint8_t* data, size_t len,
                                     PollPendingCommitResponse& out) {
  Reader r(data, len);
  if (!r.readStr(out.commitTextUTF8)) return false;
  if (r.remaining() >= 4) {
    if (!r.readStr(out.preeditUTF8)) return false;
  } else {
    out.preeditUTF8.clear();
  }
  if (r.remaining() >= 1) {
    if (!r.readU8(out.hasMore)) return false;
  } else {
    out.hasMore = 0;
  }
  return true;
}

std::vector<uint8_t> encodeGetPopupFrameRequest(const GetPopupFrameRequest& req) {
  std::vector<uint8_t> out;
  out.reserve(8);
  writeU64(out, req.lastRevision);
  return out;
}

bool decodeGetPopupFrameRequest(const uint8_t* data, size_t len, GetPopupFrameRequest& out) {
  if (len == 0) {
    out.lastRevision = 0;
    return true;
  }
  Reader r(data, len);
  return r.readU64(out.lastRevision);
}

std::vector<uint8_t> encodePopupFrameResponse(const PopupFrameResponse& resp) {
  std::vector<uint8_t> out;
  out.reserve(32 + resp.bgraPixels.size());
  writeU8(out, resp.visible);
  writeU8(out, resp.unchanged);
  writeU8(out, resp.windowAlpha);
  writeU8(out, resp.reserved);
  writeU64(out, resp.revision);
  writeI32(out, resp.left);
  writeI32(out, resp.top);
  writeI32(out, resp.width);
  writeI32(out, resp.height);
  const uint32_t pixLen = static_cast<uint32_t>(resp.bgraPixels.size());
  writeU32(out, pixLen);
  if (pixLen > 0) {
    out.insert(out.end(), resp.bgraPixels.begin(), resp.bgraPixels.end());
  }
  return out;
}

bool decodePopupFrameResponse(const uint8_t* data, size_t len, PopupFrameResponse& out) {
  Reader r(data, len);
  uint32_t pixLen = 0;
  if (!r.readU8(out.visible) ||
      !r.readU8(out.unchanged) ||
      !r.readU8(out.windowAlpha) ||
      !r.readU8(out.reserved) ||
      !r.readU64(out.revision) ||
      !r.readI32(out.left) ||
      !r.readI32(out.top) ||
      !r.readI32(out.width) ||
      !r.readI32(out.height) ||
      !r.readU32(pixLen)) {
    return false;
  }
  if (pixLen > r.remaining()) {
    return false;
  }
  if (out.visible != 0 && out.unchanged == 0) {
    if (out.width <= 0 || out.height <= 0 || out.width > 8192 || out.height > 4096) {
      return false;
    }
    const uint64_t expectedBytes =
        static_cast<uint64_t>(out.width) * static_cast<uint64_t>(out.height) * 4ull;
    if (expectedBytes != static_cast<uint64_t>(pixLen)) {
      return false;
    }
  }
  if (pixLen > 0) {
    const size_t offset = len - r.remaining();
    out.bgraPixels.assign(data + offset, data + offset + pixLen);
  } else {
    out.bgraPixels.clear();
  }
  return true;
}

std::vector<uint8_t> encodePopupMouseRequest(const PopupMouseRequest& req) {
  std::vector<uint8_t> out;
  out.reserve(11);
  writeU8(out, req.kind);
  writeU16(out, static_cast<uint16_t>(req.wheelDelta));
  writeI32(out, req.x);
  writeI32(out, req.y);
  return out;
}

bool decodePopupMouseRequest(const uint8_t* data, size_t len, PopupMouseRequest& out) {
  Reader r(data, len);
  uint16_t rawWheel = 0;
  if (!r.readU8(out.kind) || !r.readU16(rawWheel) || !r.readI32(out.x) || !r.readI32(out.y)) {
    return false;
  }
  out.wheelDelta = static_cast<int16_t>(rawWheel);
  return true;
}

std::vector<uint8_t> encodePopupMouseResponse(const PopupMouseResponse& resp) {
  return {resp.frameDirty};
}

bool decodePopupMouseResponse(const uint8_t* data, size_t len, PopupMouseResponse& out) {
  if (len == 0) {
    out.frameDirty = 0;
    return true;
  }
  Reader r(data, len);
  return r.readU8(out.frameDirty);
}

}  // namespace zg::ipc
