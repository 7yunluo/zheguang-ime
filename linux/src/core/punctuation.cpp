// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "punctuation.h"

#include "core/text.h"

namespace zg {
namespace {

// 半角标点到中文标点的对照。
struct Change {
  const char *from;
  const char *to;
};

const Change kToChinese[] = {
    {",", "，"}, {".", "。"}, {"?", "？"}, {"!", "！"}, {":", "："},
    {";", "；"}, {"'", "‘"}, {"\"", "“"}, {"(", "（"}, {")", "）"},
    {"[", "【"}, {"]", "】"}, {"<", "《"}, {">", "》"}, {"~", "～"},
    // \ 是顿号，| 与 ` 是间隔号（如 乔治·华盛顿），$ 是 ￥，^ 是 ……，_ 是 ——
    {"\\", "、"}, {"|", "·"}, {"`", "·"}, {"$", "￥"}, {"^", "……"},
    {"_", "——"},
};

// 左半边标点到该补的右半边。
struct Pair {
  const char *open;
  const char *close;
};

const Pair kPairs[] = {
    {"(", ")"},   {"（", "）"}, {"[", "]"},  {"【", "】"}, {"〔", "〕"},
    {"{", "}"},   {"｛", "｝"}, {"<", ">"},  {"《", "》"}, {"〈", "〉"},
    {"「", "」"}, {"『", "』"}, {"‘", "’"}, {"“", "”"},
};

/** 这个字符对应的中文标点；没有对应时返回空。 */
const char *chineseOf(const std::string &ch) {
  for (const auto &change : kToChinese) {
    if (ch == change.from) {
      return change.to;
    }
  }
  return nullptr;
}

}  // namespace

std::string convertPunctuation(const std::string &text, bool chineseMode) {
  if (text.empty() || !chineseMode) {
    return text;
  }
  if (text == "...") {
    return "…";
  }
  std::string result;
  result.reserve(text.size() * 2);
  for (const auto &ch : utf8Split(text)) {
    const char *target = chineseOf(ch);
    if (target != nullptr) {
      result += target;
    } else {
      result += ch;
    }
  }
  return result;
}

std::string closingPunctOf(const std::string &text) {
  const auto chars = utf8Split(text);
  if (chars.size() != 1) {
    return {};
  }
  for (const auto &pair : kPairs) {
    if (chars[0] == pair.open) {
      return pair.close;
    }
  }
  return {};
}

bool isClosingPunct(const std::string &text) {
  const auto chars = utf8Split(text);
  if (chars.size() != 1) {
    return false;
  }
  for (const auto &pair : kPairs) {
    if (chars[0] == pair.close) {
      return true;
    }
  }
  return false;
}

bool isContextAsciiPunct(uint32_t sym) {
  switch (sym) {
    case '.':
    case ',':
    case ':':
    case ';':
    case '\\':
    case '|':
    case '~':
    case '?':
    case '!':
    case '\'':
      return true;
    default:
      return false;
  }
}

namespace {

bool isAsciiAlphaNumByte(unsigned char b) {
  return (b >= '0' && b <= '9') || (b >= 'A' && b <= 'Z') ||
         (b >= 'a' && b <= 'z');
}

char trailingAsciiChar(const std::string &utf8) {
  if (utf8.empty()) {
    return '\0';
  }
  const unsigned char last = static_cast<unsigned char>(utf8.back());
  return (last >= 0x20u && last <= 0x7Eu) ? static_cast<char>(last) : '\0';
}

}  // namespace

bool endsWithAsciiAlphaNum(const std::string &utf8) {
  if (utf8.empty()) {
    return false;
  }
  return isAsciiAlphaNumByte(static_cast<unsigned char>(utf8.back()));
}

bool SmartPunctTracker::shouldKeepHalf(
    uint32_t sym, const std::string &justCommittedUTF8, bool surroundingValid,
    const std::string &surroundingBeforeUTF8) {
  const bool suppressed = suppressedAfterBackspace_;
  suppressedAfterBackspace_ = false;
  if (suppressed || !isContextAsciiPunct(sym)) {
    keepHalfChain_ = false;
    return false;
  }
  bool keep = false;
  if (!justCommittedUTF8.empty()) {
    keep = endsWithAsciiAlphaNum(justCommittedUTF8);
  } else if (surroundingValid) {
    if (endsWithAsciiAlphaNum(surroundingBeforeUTF8)) {
      keep = true;
    } else if (keepHalfChain_) {
      const char prev = trailingAsciiChar(surroundingBeforeUTF8);
      keep = (prev != '\0' &&
              isContextAsciiPunct(static_cast<unsigned char>(prev)));
    }
  } else {
    keep = isAsciiAlphaNumByte(static_cast<unsigned char>(lastAsciiChar_)) ||
           keepHalfChain_;
  }
  keepHalfChain_ = keep;
  return keep;
}

void SmartPunctTracker::onPunctuationCommitted(
    const std::string &committedUTF8) {
  suppressedAfterBackspace_ = false;
  lastAsciiChar_ = trailingAsciiChar(committedUTF8);
  if (committedUTF8.size() != 1 ||
      !isContextAsciiPunct(static_cast<unsigned char>(committedUTF8[0]))) {
    keepHalfChain_ = false;
  }
}

void SmartPunctTracker::onTextCommitted(const std::string &committedUTF8) {
  if (committedUTF8.empty()) {
    return;
  }
  suppressedAfterBackspace_ = false;
  keepHalfChain_ = false;
  lastAsciiChar_ = trailingAsciiChar(committedUTF8);
}

void SmartPunctTracker::onComposingInput() {
  suppressedAfterBackspace_ = false;
}

void SmartPunctTracker::onPassThroughKey(uint32_t sym) {
  suppressedAfterBackspace_ = false;
  keepHalfChain_ = false;
  // 兼容 X11 / fcitx5 小键盘数字键（FcitxKey_KP_0..KP_9 = 0xFFB0..0xFFB9）
  if (sym >= 0xFFB0u && sym <= 0xFFB9u) {
    lastAsciiChar_ = static_cast<char>('0' + (sym - 0xFFB0u));
    return;
  }
  if (sym >= 0x20u && sym <= 0x7Eu) {
    lastAsciiChar_ = static_cast<char>(sym);
    return;
  }
  // 方向键、回车、Tab、Delete 等移动或非打印键清空前文兜底
  lastAsciiChar_ = '\0';
}

void SmartPunctTracker::onBackspace() {
  suppressedAfterBackspace_ = true;
  keepHalfChain_ = false;
  lastAsciiChar_ = '\0';
}

void SmartPunctTracker::reset() {
  suppressedAfterBackspace_ = false;
  keepHalfChain_ = false;
  lastAsciiChar_ = '\0';
}

PunctuationResult punctuationOutput(const std::string &symbol, bool asciiMode,
                                    bool chinesePunct, bool autoPair) {
  PunctuationResult result;
  result.text = symbol;
  // 英文模式（ascii_mode）下标点原样上屏：不转中文、也不做成对补全
  if (asciiMode) {
    return result;
  }
  if (chinesePunct) {
    result.text = convertPunctuation(symbol, true);
  }
  if (autoPair) {
    const std::string closing = closingPunctOf(result.text);
    if (!closing.empty()) {
      // commitStringWithCursor 要的是字符数，不是字节数
      result.cursor = utf8Length(result.text);
      result.cursorInside = true;
      result.text += closing;
    }
  }
  return result;
}

}  // namespace zg
