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

namespace {

bool isAsciiDigitByte(unsigned char b) { return b >= '0' && b <= '9'; }

bool isAsciiAlphaByte(unsigned char b) {
  return (b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z');
}

std::string lowerAsciiToken(const std::string &s) {
  std::string out = s;
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  return out;
}

std::string trailingAsciiRun(const std::string &utf8) {
  size_t pos = utf8.size();
  while (pos > 0) {
    const unsigned char b = static_cast<unsigned char>(utf8[pos - 1]);
    if (b >= 0x21u && b <= 0x7Eu) {
      --pos;
    } else {
      break;
    }
  }
  return utf8.substr(pos);
}

bool hasHanBeforeAsciiRun(const std::string &utf8, size_t asciiRunLen) {
  if (asciiRunLen >= utf8.size()) return false;
  const std::string prefix = utf8.substr(0, utf8.size() - asciiRunLen);
  for (const auto &ch : utf8Split(prefix)) {
    if (isHan(utf8Codepoint(ch))) return true;
  }
  return false;
}

bool isUnitPrefix(const std::string &incoming) {
  if (incoming.empty()) return false;
  const auto chars = utf8Split(incoming);
  if (chars.empty()) return false;
  const std::string &first = chars.front();
  return first == "%" || first == "％" || first == "℃" || first == "℉" ||
         first == "°" || first == "‰";
}

}  // namespace

bool isStructuredAsciiPunctContext(uint32_t sym, const std::string &beforeUTF8) {
  if (beforeUTF8.empty() || !isContextAsciiPunct(sym)) {
    return false;
  }
  const std::string run = trailingAsciiRun(beforeUTF8);
  if (run.empty()) return false;
  const std::string low = lowerAsciiToken(run);

  // 网址协议或域名前缀（http / https / ftp / ws / wss / www / mailto / file）
  if (sym == ':') {
    if (low == "http" || low == "https" || low == "ftp" || low == "ftps" ||
        low == "ws" || low == "wss" || low == "mailto" || low == "file" ||
        low == "localhost") {
      return true;
    }
    // 时间（12:30 / 9:05）：前文是 1..2 位数字
    if (run.size() <= 2 && isAsciiDigitByte(static_cast<unsigned char>(run.back()))) {
      bool allDigits = true;
      for (unsigned char b : run) {
        if (!isAsciiDigitByte(b)) allDigits = false;
      }
      if (allDigits) return true;
    }
    // 端口号或域名后冒号（foo.com:8080 / 127.0.0.1:）
    if (run.find('.') != std::string::npos) return true;
  }

  if (sym == '.') {
    // 小数或版本号或 IP（3.14 / v1.2 / 192.168）
    if (isAsciiDigitByte(static_cast<unsigned char>(run.back()))) {
      return true;
    }
    // 常见域名前缀或已包含协议/点/斜杠的网址/路径
    if (low == "www" || low.find("://") != std::string::npos ||
        run.find('.') != std::string::npos || run.find('/') != std::string::npos ||
        run.find('_') != std::string::npos) {
      return true;
    }
  }

  if (sym == ',') {
    // 千分位数字（1,000）
    if (isAsciiDigitByte(static_cast<unsigned char>(run.back()))) {
      bool allNum = true;
      for (unsigned char b : run) {
        if (!isAsciiDigitByte(b) && b != ',') allNum = false;
      }
      if (allNum) return true;
    }
  }

  if (sym == '\'' && isAsciiAlphaByte(static_cast<unsigned char>(run.back()))) {
    // 英文缩写 don't / it's / I'm
    return true;
  }

  if (sym == '\\' || sym == '|' || sym == '~' || sym == ';') {
    if (run.find("://") != std::string::npos ||
        run.find('/') != std::string::npos ||
        run.find('\\') != std::string::npos ||
        run.find('_') != std::string::npos) {
      return true;
    }
  }

  // 网址/路径/标识符内的 ? !（如 https://a.com/x?）
  if ((sym == '?' || sym == '!') &&
      (low.find("://") != std::string::npos ||
       run.find('/') != std::string::npos ||
       run.find('.') != std::string::npos)) {
    return true;
  }
  return false;
}

bool isEmptyAutoPair(const std::string &beforeUTF8,
                     const std::string &afterUTF8) {
  if (beforeUTF8.empty() || afterUTF8.empty()) return false;
  const auto beforeChars = utf8Split(beforeUTF8);
  const auto afterChars = utf8Split(afterUTF8);
  if (beforeChars.empty() || afterChars.empty()) return false;
  const std::string closing = closingPunctOf(beforeChars.back());
  return !closing.empty() && closing == afterChars.front();
}

std::string autoSpaceBetween(const std::string &beforeUTF8,
                             const std::string &incomingUTF8,
                             InputScene scene,
                             bool enabled) {
  if (!enabled || beforeUTF8.empty() || incomingUTF8.empty()) {
    return incomingUTF8;
  }
  if (scene == InputScene::CodeTerminal || scene == InputScene::UrlBrowser ||
      scene == InputScene::Email || scene == InputScene::Password ||
      scene == InputScene::NumericForm) {
    return incomingUTF8;
  }
  if (isUnitPrefix(incomingUTF8)) {
    return incomingUTF8;
  }
  const auto beforeChars = utf8Split(beforeUTF8);
  const auto inChars = utf8Split(incomingUTF8);
  if (beforeChars.empty() || inChars.empty()) {
    return incomingUTF8;
  }
  const std::string &prev = beforeChars.back();
  const std::string &next = inChars.front();
  const bool prevHan = isHan(utf8Codepoint(prev));
  const bool nextHan = isHan(utf8Codepoint(next));
  const bool prevAsciiAlnum =
      prev.size() == 1 &&
      isAsciiAlphaNumByte(static_cast<unsigned char>(prev[0]));
  const bool nextAsciiAlnum =
      next.size() == 1 &&
      isAsciiAlphaNumByte(static_cast<unsigned char>(next[0]));
  if ((prevHan && nextAsciiAlnum) || (prevAsciiAlnum && nextHan)) {
    return " " + incomingUTF8;
  }
  return incomingUTF8;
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

bool SmartPunctTracker::shouldKeepHalfWithScene(
    uint32_t sym, const std::string &justCommittedUTF8, bool surroundingValid,
    const std::string &surroundingBeforeUTF8, InputScene scene) {
  const bool suppressed = suppressedAfterBackspace_;
  suppressedAfterBackspace_ = false;
  if (suppressed || !isContextAsciiPunct(sym)) {
    keepHalfChain_ = false;
    return false;
  }
  const std::string effectiveBefore =
      !justCommittedUTF8.empty()
          ? (surroundingValid ? (surroundingBeforeUTF8 + justCommittedUTF8)
                              : justCommittedUTF8)
          : (surroundingValid ? surroundingBeforeUTF8 : std::string());

  if (scene == InputScene::CodeTerminal || scene == InputScene::UrlBrowser ||
      scene == InputScene::Email || scene == InputScene::NumericForm) {
    if (!effectiveBefore.empty() &&
        (endsWithAsciiAlphaNum(effectiveBefore) ||
         isStructuredAsciiPunctContext(sym, effectiveBefore))) {
      keepHalfChain_ = true;
      return true;
    }
  }

  if (!effectiveBefore.empty()) {
    if (isStructuredAsciiPunctContext(sym, effectiveBefore)) {
      keepHalfChain_ = true;
      return true;
    }
    if (endsWithAsciiAlphaNum(effectiveBefore)) {
      const std::string run = trailingAsciiRun(effectiveBefore);
      // 中文散文里夹杂纯英文词/型号（如「我用Python」「买了iPhone16」）后跟句末逗号/句号/问号/感叹号时，
      // 不应被误判成英文标点；纯英文句或代码符号仍保持半角。
      const bool proseEndPunct =
          (sym == ',' || sym == '.' || sym == '?' || sym == '!');
      if (proseEndPunct && hasHanBeforeAsciiRun(effectiveBefore, run.size()) &&
          !isStructuredAsciiPunctContext(sym, effectiveBefore)) {
        keepHalfChain_ = false;
        return false;
      }
      keepHalfChain_ = true;
      return true;
    }
    if (keepHalfChain_) {
      const char prev = trailingAsciiChar(effectiveBefore);
      const bool keep = (prev != '\0' &&
                         isContextAsciiPunct(static_cast<unsigned char>(prev)));
      keepHalfChain_ = keep;
      return keep;
    }
    keepHalfChain_ = false;
    return false;
  }

  const bool keep =
      isAsciiAlphaNumByte(static_cast<unsigned char>(lastAsciiChar_)) ||
      keepHalfChain_;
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
