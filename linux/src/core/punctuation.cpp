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

bool isWhitespaceChar(const std::string &ch) {
  if (ch.empty()) return true;
  if (ch.size() == 1) {
    const unsigned char c = static_cast<unsigned char>(ch[0]);
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\v' ||
           c == '\f';
  }
  const uint32_t cp = utf8Codepoint(ch);
  return cp == 0x3000u || cp == 0x00A0u;
}

bool isAttachedUnitChar(const std::string &ch) {
  return ch == "%" || ch == "％" || ch == "℃" || ch == "℉" || ch == "°" ||
         ch == "‰" || ch == "‱" || ch == "′" || ch == "″";
}

bool isPrefixSymbolChar(const std::string &ch) {
  return ch == "￥" || ch == "¥" || ch == "$" || ch == "＄" || ch == "€" ||
         ch == "£" || ch == "№";
}

bool isOrdinalPrefixSingle(const std::string &ch) {
  return ch == "第" || ch == "初" || ch == "周" || ch == "大" || ch == "高" ||
         ch == "小";
}

bool isOrdinalSuffixChar(const std::string &ch) {
  static const char *const kSuffixes[] = {
      "个", "天", "次", "名", "章", "节", "页", "步", "位", "条", "种", "集",
      "季", "期", "排", "行", "列", "题", "版", "代", "层", "楼", "号", "届",
      "年", "月", "日", "周", "回", "遍", "轮", "场", "局", "关", "级", "等",
      "组", "队", "班", "部", "篇", "卷", "人", "套", "件", "批", "项", "款",
      "点", "分", "秒",
  };
  for (const char *s : kSuffixes) {
    if (ch == s) return true;
  }
  return false;
}

bool isCompactDigitHanUnit(const std::string &ch) {
  static const char *const kUnits[] = {
      "年", "月", "日", "号", "时", "分", "秒", "点", "元",
      "块", "角", "毛", "度", "斤", "两", "克", "米", "岁",
  };
  for (const char *u : kUnits) {
    if (ch == u) return true;
  }
  return false;
}

bool isDateTimeConnectorChar(const std::string &ch) {
  return ch == "年" || ch == "月" || ch == "点" || ch == "时" || ch == "分";
}

bool isDateTimeConnector(const std::vector<std::string> &leftChars) {
  if (leftChars.size() < 2) return false;
  const std::string &last = leftChars.back();
  const std::string &prev = leftChars[leftChars.size() - 2];
  return isDateTimeConnectorChar(last) && prev.size() == 1 &&
         isAsciiDigitByte(static_cast<unsigned char>(prev[0]));
}

bool isOrdinalPrefixChars(const std::vector<std::string> &chars, size_t len) {
  if (len == 0) return false;
  if (len >= 2 && chars[len - 2] == "星" && chars[len - 1] == "期") {
    return true;
  }
  const std::string &last = chars[len - 1];
  if (!isOrdinalPrefixSingle(last)) return false;
  // 「大/高/小」只在单独成年级称谓或前无汉字时抑制，避免误伤「大小3个」
  if (last == "大" || last == "高" || last == "小") {
    return len == 1 || !isHan(utf8Codepoint(chars[len - 2]));
  }
  return true;
}

bool endsWithOrdinalNumber(const std::vector<std::string> &leftChars) {
  size_t i = leftChars.size();
  while (i > 0 && leftChars[i - 1].size() == 1 &&
         isAsciiDigitByte(static_cast<unsigned char>(leftChars[i - 1][0]))) {
    --i;
  }
  if (i == leftChars.size() || i == 0) return false;
  return isOrdinalPrefixChars(leftChars, i);
}

bool precededByAsciiLetter(const std::vector<std::string> &leftChars) {
  size_t i = leftChars.size();
  while (i > 0 && leftChars[i - 1].size() == 1 &&
         isAsciiDigitByte(static_cast<unsigned char>(leftChars[i - 1][0]))) {
    --i;
  }
  return i > 0 && leftChars[i - 1].size() == 1 &&
         isAsciiAlphaByte(static_cast<unsigned char>(leftChars[i - 1][0]));
}

std::string leadingAsciiRun(const std::string &utf8) {
  size_t pos = 0;
  while (pos < utf8.size()) {
    const unsigned char b = static_cast<unsigned char>(utf8[pos]);
    if (b >= 0x21u && b <= 0x7Eu) {
      ++pos;
    } else {
      break;
    }
  }
  return utf8.substr(0, pos);
}

bool isStructuredAsciiToken(const std::string &rawToken) {
  if (rawToken.size() < 3) return false;
  // 去掉首尾普通标点外壳（如引号/括号）再判断主体是否为网址/邮箱/版本号/路径
  size_t begin = 0;
  size_t end = rawToken.size();
  while (begin < end &&
         (rawToken[begin] == '(' || rawToken[begin] == '[' ||
          rawToken[begin] == '<' || rawToken[begin] == '"' ||
          rawToken[begin] == '\'')) {
    ++begin;
  }
  while (end > begin &&
         (rawToken[end - 1] == ')' || rawToken[end - 1] == ']' ||
          rawToken[end - 1] == '>' || rawToken[end - 1] == '"' ||
          rawToken[end - 1] == '\'' || rawToken[end - 1] == ',' ||
          rawToken[end - 1] == '.' || rawToken[end - 1] == ';' ||
          rawToken[end - 1] == ':' || rawToken[end - 1] == '!' ||
          rawToken[end - 1] == '?')) {
    --end;
  }
  if (end - begin < 3) return false;
  const std::string token = rawToken.substr(begin, end - begin);
  const std::string low = lowerAsciiToken(token);

  // 1. URL (https://..., http://..., ftp://..., ws://..., www.xxx...)
  if (low.find("://") != std::string::npos ||
      (low.rfind("www.", 0) == 0 && low.size() > 4)) {
    return true;
  }

  // 2. Email (a@b.com / user@host)
  const size_t at = token.find('@');
  if (at != std::string::npos && at > 0 && at + 2 < token.size() &&
      token.find('.', at + 1) != std::string::npos) {
    return true;
  }

  // 3. Version (v1.2 / V2.0.1 / 1.0.0)
  if ((token[0] == 'v' || token[0] == 'V') && token.size() >= 4 &&
      isAsciiDigitByte(static_cast<unsigned char>(token[1]))) {
    const size_t dot = token.find('.');
    if (dot != std::string::npos && dot > 1 && dot + 1 < token.size() &&
        isAsciiDigitByte(static_cast<unsigned char>(token[dot + 1]))) {
      return true;
    }
  }
  {
    int dotCount = 0;
    bool allVerChars = true;
    bool prevDot = true;
    for (unsigned char b : token) {
      if (isAsciiDigitByte(b)) {
        prevDot = false;
      } else if (b == '.') {
        if (prevDot) {
          allVerChars = false;
          break;
        }
        ++dotCount;
        prevDot = true;
      } else {
        allVerChars = false;
        break;
      }
    }
    if (allVerChars && !prevDot && dotCount >= 2) {
      return true;
    }
  }

  // 4. Filesystem path (/usr/bin, C:\Users, ./foo, src/main.cpp)
  const size_t slash = token.find('/');
  const size_t backslash = token.find('\\');
  if ((slash != std::string::npos && token.size() >= 3 &&
       (slash == 0 || (slash > 0 && slash + 1 < token.size()))) ||
      (backslash != std::string::npos && token.size() >= 3)) {
    return true;
  }
  return false;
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

bool isAutoSpaceSceneDisabled(InputScene scene) {
  return scene == InputScene::CodeTerminal || scene == InputScene::UrlBrowser ||
         scene == InputScene::Email || scene == InputScene::Password ||
         scene == InputScene::NumericForm;
}

bool needsAutoSpaceBoundary(const std::string &leftUTF8,
                            const std::string &rightUTF8) {
  if (leftUTF8.empty() || rightUTF8.empty()) {
    return false;
  }
  const auto leftChars = utf8Split(leftUTF8);
  const auto rightChars = utf8Split(rightUTF8);
  if (leftChars.empty() || rightChars.empty()) {
    return false;
  }
  const std::string &l = leftChars.back();
  const std::string &r = rightChars.front();
  if (isWhitespaceChar(l) || isWhitespaceChar(r)) {
    return false;
  }
  if (isPrefixSymbolChar(l) || isAttachedUnitChar(r)) {
    return false;
  }

  const bool lHan = isHan(utf8Codepoint(l));
  const bool rHan = isHan(utf8Codepoint(r));
  const bool lAlnum =
      l.size() == 1 && isAsciiAlphaNumByte(static_cast<unsigned char>(l[0]));
  const bool rAlnum =
      r.size() == 1 && isAsciiAlphaNumByte(static_cast<unsigned char>(r[0]));

  // 汉字 + 字母/数字
  if (lHan && rAlnum) {
    const unsigned char rc = static_cast<unsigned char>(r[0]);
    if (isAsciiDigitByte(rc)) {
      if (isOrdinalPrefixChars(leftChars, leftChars.size())) {
        return false;
      }
      if (isDateTimeConnector(leftChars)) {
        return false;
      }
    }
    if (isStructuredAsciiToken(leadingAsciiRun(rightUTF8))) {
      return false;
    }
    return true;
  }

  // 字母/数字 + 汉字
  if (lAlnum && rHan) {
    const unsigned char lc = static_cast<unsigned char>(l[0]);
    if (isAsciiDigitByte(lc)) {
      if (isOrdinalSuffixChar(r) && endsWithOrdinalNumber(leftChars)) {
        return false;
      }
      if (isCompactDigitHanUnit(r) && !precededByAsciiLetter(leftChars)) {
        return false;
      }
    }
    if (isStructuredAsciiToken(trailingAsciiRun(leftUTF8))) {
      return false;
    }
    return true;
  }

  return false;
}

AutoSpacePlan planAutoSpacing(const std::string &beforeCursorUTF8,
                              const std::string &insertingUTF8,
                              const std::string &afterCursorUTF8,
                              bool enabled,
                              bool sceneDisabled) {
  AutoSpacePlan plan;
  plan.text = insertingUTF8;
  if (!enabled || sceneDisabled || insertingUTF8.empty()) {
    return plan;
  }

  // 1. 先处理 insertingUTF8 内部的中英/数字交界空格（如 写Python -> 写 Python）
  const auto chars = utf8Split(insertingUTF8);
  std::vector<size_t> offsets;
  offsets.reserve(chars.size());
  size_t off = 0;
  for (const auto &ch : chars) {
    offsets.push_back(off);
    off += ch.size();
  }
  std::string formatted;
  formatted.reserve(insertingUTF8.size() + 8);
  for (size_t i = 0; i < chars.size(); ++i) {
    if (!formatted.empty()) {
      const std::string rightTail = insertingUTF8.substr(offsets[i]);
      if (needsAutoSpaceBoundary(formatted, rightTail)) {
        formatted.push_back(' ');
        plan.internalSpaceAdded = true;
      }
    }
    formatted += chars[i];
  }

  // 2. 左侧交界：beforeCursorUTF8 | formatted
  const bool lead = needsAutoSpaceBoundary(beforeCursorUTF8, formatted);
  const std::string combinedLeft =
      lead ? (beforeCursorUTF8 + " " + formatted)
           : (beforeCursorUTF8 + formatted);

  // 3. 右侧交界：combinedLeft | afterCursorUTF8
  const bool trail = needsAutoSpaceBoundary(combinedLeft, afterCursorUTF8);

  plan.leadingSpaceAdded = lead;
  plan.trailingSpaceAdded = trail;
  plan.text.clear();
  plan.text.reserve(formatted.size() + (lead ? 1u : 0u) + (trail ? 1u : 0u));
  if (lead) {
    plan.text.push_back(' ');
  }
  plan.text += formatted;
  if (trail) {
    plan.text.push_back(' ');
  }
  return plan;
}

std::string autoSpaceBetween(const std::string &beforeUTF8,
                             const std::string &incomingUTF8,
                             InputScene scene,
                             bool enabled,
                             const std::string &afterUTF8) {
  return planAutoSpacing(beforeUTF8, incomingUTF8, afterUTF8, enabled,
                         isAutoSpaceSceneDisabled(scene))
      .text;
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
