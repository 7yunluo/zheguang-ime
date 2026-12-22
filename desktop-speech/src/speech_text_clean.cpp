// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "speech_text_clean.h"

#include <algorithm>
#include <cstdint>
#include <optional>
#include <vector>

namespace zg::speech {
namespace {

uint32_t nextCodepoint(std::string_view s, size_t &i) {
  const unsigned char b0 = static_cast<unsigned char>(s[i]);
  if (b0 < 0x80u) {
    ++i;
    return b0;
  }
  if ((b0 & 0xE0u) == 0xC0u && i + 1 < s.size()) {
    const unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
    if ((b1 & 0xC0u) == 0x80u) {
      i += 2;
      return ((static_cast<uint32_t>(b0 & 0x1Fu)) << 6) | (b1 & 0x3Fu);
    }
  } else if ((b0 & 0xF0u) == 0xE0u && i + 2 < s.size()) {
    const unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
    const unsigned char b2 = static_cast<unsigned char>(s[i + 2]);
    if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
      i += 3;
      return ((static_cast<uint32_t>(b0 & 0x0Fu)) << 12) |
             ((static_cast<uint32_t>(b1 & 0x3Fu)) << 6) | (b2 & 0x3Fu);
    }
  } else if ((b0 & 0xF8u) == 0xF0u && i + 3 < s.size()) {
    const unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
    const unsigned char b2 = static_cast<unsigned char>(s[i + 2]);
    const unsigned char b3 = static_cast<unsigned char>(s[i + 3]);
    if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
      i += 4;
      return ((static_cast<uint32_t>(b0 & 0x07u)) << 18) |
             ((static_cast<uint32_t>(b1 & 0x3Fu)) << 12) |
             ((static_cast<uint32_t>(b2 & 0x3Fu)) << 6) | (b3 & 0x3Fu);
    }
  }
  ++i;
  return b0;
}

std::vector<uint32_t> decodeUtf8(std::string_view s) {
  std::vector<uint32_t> cps;
  cps.reserve(s.size());
  size_t i = 0;
  while (i < s.size()) {
    cps.push_back(nextCodepoint(s, i));
  }
  return cps;
}

void appendUtf8(uint32_t cp, std::string &out) {
  if (cp <= 0x7Fu) {
    out.push_back(static_cast<char>(cp));
  } else if (cp <= 0x7FFu) {
    out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  } else if (cp <= 0xFFFFu) {
    out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  } else if (cp <= 0x10FFFFu) {
    out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  }
}

bool isCjk(uint32_t cp) {
  return (cp >= 0x3040u && cp <= 0x30FFu) || (cp >= 0x3400u && cp <= 0x9FFFu) ||
         (cp >= 0xF900u && cp <= 0xFAFFu) || (cp >= 0x20000u && cp <= 0x3FFFFu);
}

bool isCjkIdeograph(uint32_t cp) {
  return (cp >= 0x3400u && cp <= 0x9FFFu) || (cp >= 0xF900u && cp <= 0xFAFFu) ||
         (cp >= 0x20000u && cp <= 0x3FFFFu);
}

bool isAsciiDigit(uint32_t cp) {
  return cp >= '0' && cp <= '9';
}

bool isAsciiUpper(uint32_t cp) {
  return cp >= 'A' && cp <= 'Z';
}

bool isAsciiLower(uint32_t cp) {
  return cp >= 'a' && cp <= 'z';
}

bool isAsciiAlphaNum(uint32_t cp) {
  return (cp >= '0' && cp <= '9') || (cp >= 'A' && cp <= 'Z') ||
         (cp >= 'a' && cp <= 'z');
}

bool isWhitespace(uint32_t cp) {
  switch (cp) {
    case ' ':
    case '\t':
    case '\n':
    case '\r':
    case '\f':
    case '\v':
    case 0x00A0u:
    case 0x1680u:
    case 0x2028u:
    case 0x2029u:
    case 0x202Fu:
    case 0x205Fu:
    case 0x3000u:
      return true;
    default:
      return cp >= 0x2000u && cp <= 0x200Au;
  }
}

bool isAnyPunctSpaceBefore(uint32_t cp) {
  switch (cp) {
    case 0xFF0Cu:  // ，
    case 0x3002u:  // 。
    case 0xFF1Fu:  // ？
    case 0xFF01u:  // ！
    case 0x3001u:  // 、
    case 0xFF1Bu:  // ；
    case 0xFF1Au:  // ：
    case ',':
    case '.':
    case '?':
    case '!':
    case ';':
    case ':':
      return true;
    default:
      return false;
  }
}

bool isCjkPunctSpaceAfter(uint32_t cp) {
  switch (cp) {
    case 0xFF0Cu:  // ，
    case 0x3002u:  // 。
    case 0xFF1Fu:  // ？
    case 0xFF01u:  // ！
    case 0x3001u:  // 、
    case 0xFF1Bu:  // ；
    case 0xFF1Au:  // ：
      return true;
    default:
      return false;
  }
}

bool isTrailingPunct(uint32_t cp) {
  switch (cp) {
    case 0x3002u:  // 。
    case 0xFF1Fu:  // ？
    case 0xFF01u:  // ！
    case 0xFF1Bu:  // ；
    case 0xFF1Au:  // ：
    case 0xFF0Cu:  // ，
    case 0x3001u:  // 、
    case '.':
    case '?':
    case '!':
    case ';':
    case ':':
    case ',':
      return true;
    default:
      return false;
  }
}

bool isSpeechPunct(uint32_t cp) {
  switch (cp) {
    case 0xFF0Cu:  // ，
    case 0x3002u:  // 。
    case 0xFF1Fu:  // ？
    case 0xFF01u:  // ！
    case 0x3001u:  // 、
    case 0xFF1Bu:  // ；
    case 0xFF1Au:  // ：
    case 0x201Cu:  // “
    case 0x201Du:  // ”
    case 0x2018u:  // ‘
    case 0x2019u:  // ’
    case 0xFF08u:  // （
    case 0xFF09u:  // ）
    case 0x3010u:  // 【
    case 0x3011u:  // 】
    case 0x300Au:  // 《
    case 0x300Bu:  // 》
    case ',':
    case '.':
    case '?':
    case '!':
    case ';':
    case ':':
    case '"':
    case '\'':
    case '(':
    case ')':
    case '[':
    case ']':
      return true;
    default:
      return false;
  }
}

bool isProtectedNumericPunct(const std::vector<uint32_t> &cps, size_t idx) {
  const uint32_t c = cps[idx];
  const bool hasAfter = idx + 1 < cps.size();
  if (c == '.') {
    // Decimal (3.14, .25, $.99) or dotted identifier/domain/version (v1.2, example.com)
    if (hasAfter && isAsciiDigit(cps[idx + 1])) return true;
    if (idx > 0 && hasAfter && isAsciiAlphaNum(cps[idx - 1]) && isAsciiAlphaNum(cps[idx + 1])) {
      return true;
    }
    return false;
  }
  if (c == ',' || c == ':' || c == 0xFF1Au) {  // 1,000 / 10:30 / 10：30
    return idx > 0 && hasAfter && isAsciiDigit(cps[idx - 1]) && isAsciiDigit(cps[idx + 1]);
  }
  return false;
}

bool isSingleCapital(const std::vector<uint32_t> &cps, size_t idx) {
  if (idx >= cps.size() || !isAsciiUpper(cps[idx])) return false;
  const bool leftOk = (idx == 0) || isWhitespace(cps[idx - 1]) || (cps[idx - 1] >= 0x80u);
  const bool rightOk =
      (idx + 1 >= cps.size()) || isWhitespace(cps[idx + 1]) || (cps[idx + 1] >= 0x80u);
  return leftOk && rightOk;
}

std::string encodeUtf8(const std::vector<uint32_t> &cps) {
  std::string out;
  out.reserve(cps.size() * 2);
  for (uint32_t cp : cps) appendUtf8(cp, out);
  return out;
}

std::string_view trimAsciiWs(std::string_view s) {
  size_t b = 0;
  while (b < s.size() && (s[b] == ' ' || s[b] == '\t' || s[b] == '\r' || s[b] == '\n')) ++b;
  size_t e = s.size();
  while (e > b && (s[e - 1] == ' ' || s[e - 1] == '\t' || s[e - 1] == '\r' || s[e - 1] == '\n')) {
    --e;
  }
  return s.substr(b, e - b);
}

bool iequalsAscii(std::string_view a, std::string_view b) {
  if (a.size() != b.size()) return false;
  for (size_t i = 0; i < a.size(); ++i) {
    unsigned char ca = static_cast<unsigned char>(a[i]);
    unsigned char cb = static_cast<unsigned char>(b[i]);
    if (ca >= 'A' && ca <= 'Z') ca = static_cast<unsigned char>(ca - 'A' + 'a');
    if (cb >= 'A' && cb <= 'Z') cb = static_cast<unsigned char>(cb - 'A' + 'a');
    if (ca != cb) return false;
  }
  return true;
}

bool icontainsAscii(std::string_view haystack, std::string_view needle) {
  if (needle.empty()) return true;
  if (haystack.size() < needle.size()) return false;
  for (size_t i = 0; i + needle.size() <= haystack.size(); ++i) {
    if (iequalsAscii(haystack.substr(i, needle.size()), needle)) return true;
  }
  return false;
}

std::string stripRichTags(std::string_view text) {
  std::string out;
  out.reserve(text.size());
  size_t i = 0;
  while (i < text.size()) {
    if (text[i] == '<' && i + 1 < text.size() && text[i + 1] == '|') {
      size_t j = i + 2;
      bool found = false;
      while (j + 1 < text.size()) {
        if (text[j] == '|') {
          if (text[j + 1] == '>' && j > i + 2) {
            i = j + 2;
            found = true;
          }
          break;
        }
        ++j;
      }
      if (found) continue;
    }
    out.push_back(text[i++]);
  }
  return out;
}

std::vector<uint32_t> trimCps(std::vector<uint32_t> cps) {
  size_t start = 0;
  while (start < cps.size() && isWhitespace(cps[start])) ++start;
  size_t end = cps.size();
  while (end > start && isWhitespace(cps[end - 1])) --end;
  if (start == 0 && end == cps.size()) return cps;
  return std::vector<uint32_t>(cps.begin() + static_cast<ptrdiff_t>(start),
                               cps.begin() + static_cast<ptrdiff_t>(end));
}

}  // namespace

SpeechPunctuationMode parseSpeechPunctuationMode(std::string_view raw) {
  const std::string_view trimmed = trimAsciiWs(raw);
  if (iequalsAscii(trimmed, "omit_trailing")) return SpeechPunctuationMode::OmitTrailing;
  if (iequalsAscii(trimmed, "omit_all")) return SpeechPunctuationMode::OmitAll;
  if (iequalsAscii(trimmed, "space")) return SpeechPunctuationMode::Space;
  return SpeechPunctuationMode::Auto;
}

std::string_view speechPunctuationModeKey(SpeechPunctuationMode mode) {
  switch (mode) {
    case SpeechPunctuationMode::Auto:
      return "auto";
    case SpeechPunctuationMode::OmitTrailing:
      return "omit_trailing";
    case SpeechPunctuationMode::OmitAll:
      return "omit_all";
    case SpeechPunctuationMode::Space:
      return "space";
  }
  return "auto";
}

std::string applySpeechPunctuation(std::string_view text, SpeechPunctuationMode mode) {
  if (text.empty()) return {};
  if (mode == SpeechPunctuationMode::Auto) return std::string(text);

  const auto cps = decodeUtf8(text);
  if (mode == SpeechPunctuationMode::OmitTrailing) {
    size_t end = cps.size();
    while (end > 0 && (isWhitespace(cps[end - 1]) || isTrailingPunct(cps[end - 1]))) {
      --end;
    }
    if (end == cps.size()) return std::string(text);
    std::string out;
    out.reserve(text.size());
    for (size_t k = 0; k < end; ++k) appendUtf8(cps[k], out);
    return out;
  }

  std::vector<uint32_t> stripped;
  stripped.reserve(cps.size());
  for (size_t k = 0; k < cps.size(); ++k) {
    const uint32_t c = cps[k];
    if (!isSpeechPunct(c) || isProtectedNumericPunct(cps, k)) {
      stripped.push_back(c);
    } else if (mode == SpeechPunctuationMode::Space) {
      stripped.push_back(' ');
    }
  }

  std::vector<uint32_t> collapsed;
  collapsed.reserve(stripped.size());
  bool inSpace = false;
  for (uint32_t c : stripped) {
    if (isWhitespace(c)) {
      if (!inSpace) {
        collapsed.push_back(' ');
        inSpace = true;
      }
    } else {
      collapsed.push_back(c);
      inSpace = false;
    }
  }
  collapsed = trimCps(std::move(collapsed));
  return encodeUtf8(collapsed);
}

std::string cleanSenseVoice(std::string_view text,
                            std::string_view detectedLanguage,
                            bool keepPunctuation) {
  return cleanSenseVoice(text, detectedLanguage, speechPunctuationFromLegacyBool(keepPunctuation));
}

std::string cleanSenseVoice(std::string_view text,
                            std::string_view detectedLanguage,
                            SpeechPunctuationMode punctuationMode) {
  std::string_view lang = detectedLanguage;
  if (lang.size() >= 2 && lang.substr(0, 2) == "<|") lang.remove_prefix(2);
  if (lang.size() >= 2 && lang.substr(lang.size() - 2) == "|>") lang.remove_suffix(2);
  if (iequalsAscii(lang, "nospeech") || icontainsAscii(text, "<|nospeech|>")) {
    return {};
  }
  const std::string plain = stripRichTags(text);
  return normalizeCjkSpacing(plain, punctuationMode);
}

std::string cleanStreaming(std::string_view text) {
  return normalizeCjkSpacing(text, SpeechPunctuationMode::Auto);
}

std::string normalizeCjkSpacing(std::string_view raw, bool keepPunctuation) {
  return normalizeCjkSpacing(raw, speechPunctuationFromLegacyBool(keepPunctuation));
}

std::string normalizeCjkSpacing(std::string_view raw, SpeechPunctuationMode punctuationMode) {
  if (raw.empty()) return {};
  const auto input = decodeUtf8(raw);
  bool anyNonBlank = false;
  for (uint32_t cp : input) {
    if (!isWhitespace(cp)) {
      anyNonBlank = true;
      break;
    }
  }
  if (!anyNonBlank) return {};

  std::vector<uint32_t> collapsed;
  collapsed.reserve(input.size());
  size_t i = 0;
  while (i < input.size()) {
    const uint32_t c = input[i];
    if (!isWhitespace(c)) {
      collapsed.push_back(c);
      ++i;
      continue;
    }
    size_t next = i + 1;
    while (next < input.size() && isWhitespace(input[next])) ++next;
    const bool hasLeft = !collapsed.empty();
    const bool hasRight = next < input.size();
    const uint32_t left = hasLeft ? collapsed.back() : 0;
    const uint32_t right = hasRight ? input[next] : 0;
    const bool tokenSpace = hasLeft && hasRight &&
                            ((isCjk(left) && (isCjk(right) || isAsciiDigit(right))) ||
                             (isAsciiDigit(left) && isCjk(right)));
    if (!tokenSpace && hasLeft && hasRight) {
      collapsed.push_back(' ');
    }
    i = next;
  }

  // Strip whitespace before punctuation.
  std::vector<uint32_t> pass1;
  pass1.reserve(collapsed.size());
  for (size_t k = 0; k < collapsed.size(); ++k) {
    if (isWhitespace(collapsed[k])) {
      size_t j = k;
      while (j < collapsed.size() && isWhitespace(collapsed[j])) ++j;
      if (j < collapsed.size() && isAnyPunctSpaceBefore(collapsed[j])) {
        k = j - 1;
        continue;
      }
    }
    pass1.push_back(collapsed[k]);
  }
  // Strip whitespace after CJK punctuation, close spaced single-capital initialisms ("P R" -> "PR"),
  // convert half-width .?!, right after CJK ideographs to full-width, and separate English sentences.
  std::vector<uint32_t> result;
  result.reserve(pass1.size() + 8);
  for (size_t k = 0; k < pass1.size(); ++k) {
    const uint32_t c = pass1[k];
    if (c == ' ' && k > 0 && k + 1 < pass1.size() &&
        isSingleCapital(pass1, k - 1) && isSingleCapital(pass1, k + 1)) {
      continue;
    }
    if ((c == '.' || c == '?' || c == '!' || c == ',') && !result.empty()) {
      const bool afterCjk = isCjkIdeograph(result.back());
      const bool isLeadingDecimal = (c == '.' && k + 1 < pass1.size() && isAsciiDigit(pass1[k + 1]));
      if (afterCjk && !isLeadingDecimal) {
        result.push_back(c == '.' ? 0x3002u : (c == '?' ? 0xFF1Fu : (c == '!' ? 0xFF01u : 0xFF0Cu)));
        while (k + 1 < pass1.size() && isWhitespace(pass1[k + 1])) ++k;
        continue;
      }
      const bool betweenSentences =
          c != ',' && isAsciiLower(result.back()) &&
          k + 1 < pass1.size() && isAsciiUpper(pass1[k + 1]);
      if (betweenSentences) {
        result.push_back(c);
        result.push_back(' ');
        continue;
      }
    }
    result.push_back(c);
    if (isCjkPunctSpaceAfter(c)) {
      while (k + 1 < pass1.size() && isWhitespace(pass1[k + 1])) {
        ++k;
      }
    }
  }

  result = trimCps(std::move(result));
  const std::string normalized = encodeUtf8(result);
  return applySpeechPunctuation(normalized, punctuationMode);
}

// ---- Chinese-to-Arabic number normalization (ITN, ported from MSIME voice::numbers) ----

namespace {

std::optional<uint64_t> cnDigitOf(uint32_t cp) {
  switch (cp) {
    case 0x96F6u:  // 零
    case 0x3007u:  // 〇
      return 0;
    case 0x4E00u:  // 一
      return 1;
    case 0x4E8Cu:  // 二
    case 0x4E24u:  // 两
      return 2;
    case 0x4E09u:  // 三
      return 3;
    case 0x56DBu:  // 四
      return 4;
    case 0x4E94u:  // 五
      return 5;
    case 0x516Du:  // 六
      return 6;
    case 0x4E03u:  // 七
      return 7;
    case 0x516Bu:  // 八
      return 8;
    case 0x4E5Du:  // 九
      return 9;
    default:
      return std::nullopt;
  }
}

std::optional<uint64_t> cnPlaceOf(uint32_t cp) {
  switch (cp) {
    case 0x5341u:  // 十
      return 10;
    case 0x767Eu:  // 百
      return 100;
    case 0x5343u:  // 千
      return 1000;
    default:
      return std::nullopt;
  }
}

constexpr uint32_t kCpWan = 0x4E07u;   // 万
constexpr uint32_t kCpYi = 0x4EBFu;    // 亿
constexpr uint32_t kCpDian = 0x70B9u;  // 点
constexpr uint32_t kCpLing = 0x96F6u;  // 零
constexpr uint32_t kCpLiang = 0x4E24u; // 两
constexpr uint32_t kCpShi = 0x5341u;   // 十

bool isCnNumeral(uint32_t cp) {
  return cnDigitOf(cp).has_value() || cnPlaceOf(cp).has_value() || cp == kCpWan || cp == kCpYi;
}

struct CnTextView {
  std::vector<uint32_t> cps;

  uint32_t at(size_t i) const { return i < cps.size() ? cps[i] : 0u; }

  bool hasCps(size_t idx, const std::vector<uint32_t> &pat) const {
    if (idx + pat.size() > cps.size()) return false;
    for (size_t k = 0; k < pat.size(); ++k) {
      if (cps[idx + k] != pat[k]) return false;
    }
    return true;
  }

  bool hasUtf8(size_t idx, std::string_view word) const {
    return hasCps(idx, decodeUtf8(word));
  }

  const std::vector<uint32_t> *hasAny(size_t idx,
                                      const std::vector<std::vector<uint32_t>> &list) const {
    for (const auto &pat : list) {
      if (hasCps(idx, pat)) return &pat;
    }
    return nullptr;
  }

  bool endsWithAny(size_t end, const std::vector<std::vector<uint32_t>> &list) const {
    for (const auto &pat : list) {
      if (end >= pat.size() && hasCps(end - pat.size(), pat)) return true;
    }
    return false;
  }

  size_t numeralEnd(size_t start) const {
    size_t e = start;
    while (e < cps.size() && isCnNumeral(cps[e])) ++e;
    return e;
  }

  size_t digitEnd(size_t start) const {
    size_t e = start;
    while (e < cps.size() && cnDigitOf(cps[e]).has_value()) ++e;
    return e;
  }

  std::string sliceUtf8(size_t start, size_t end) const {
    std::string out;
    out.reserve((end - start) * 3);
    for (size_t i = start; i < end && i < cps.size(); ++i) appendUtf8(cps[i], out);
    return out;
  }
};

std::vector<std::vector<uint32_t>> buildCpList(std::initializer_list<const char *> words) {
  std::vector<std::vector<uint32_t>> out;
  out.reserve(words.size());
  for (const char *w : words) out.push_back(decodeUtf8(w));
  return out;
}

const std::vector<std::vector<uint32_t>> &keepAsWrittenList() {
  static const auto kList = buildCpList({
      "二百五", "一五一十", "十全十美", "五十步笑百步", "三十而立", "四十不惑",
      "十万火急", "十万八千里", "七十二变", "三十六计", "十八般", "十有八九",
      "九九归一", "百分之百", "七零八落", "七零八碎", "零七八碎", "二八年华",
      "一百单八", "一千零一夜",
  });
  return kList;
}

const std::vector<std::vector<uint32_t>> &timesOfDayList() {
  static const auto kList = buildCpList({
      "凌晨", "早上", "早晨", "上午", "中午", "下午", "傍晚", "晚上", "夜里",
      "半夜", "今晚", "明早", "明晚",
  });
  return kList;
}

const std::vector<std::vector<uint32_t>> &weekdayPrefixList() {
  static const auto kList = buildCpList({"周", "星期", "礼拜"});
  return kList;
}

const std::vector<std::vector<uint32_t>> &decimalUnitsList() {
  static const auto kList = buildCpList({
      "万", "亿", "元", "块", "角", "毛", "米", "公里", "千米", "厘米", "毫米",
      "公斤", "千克", "克", "斤", "吨", "升", "毫升", "度", "秒", "倍", "寸",
      "英寸", "分",
  });
  return kList;
}

const std::vector<std::vector<uint32_t>> &measuresList() {
  static const auto kList = buildCpList({
      "个", "人", "位", "名", "次", "遍", "天", "年", "月", "日", "号", "岁",
      "分钟", "秒", "小时", "元", "块", "米", "公里", "斤", "公斤", "件", "条",
      "张", "本", "页", "家", "款", "台", "辆", "届", "期", "章", "节", "层",
      "楼", "点",
  });
  return kList;
}

std::optional<std::string> cnDigitString(const std::vector<uint32_t> &cps, size_t s, size_t e) {
  if (s >= e) return std::nullopt;
  std::string out;
  out.reserve(e - s);
  for (size_t i = s; i < e; ++i) {
    const auto d = cnDigitOf(cps[i]);
    if (!d.has_value()) return std::nullopt;
    out.push_back(static_cast<char>('0' + (*d % 10)));
  }
  return out;
}

std::optional<uint64_t> cnSectionValue(const std::vector<uint32_t> &cps, size_t s, size_t e) {
  if (s >= e) return std::nullopt;
  uint64_t total = 0;
  std::optional<uint64_t> pending;
  uint64_t lastPlace = 10000;
  bool zeroAfterPlace = false;
  for (size_t idx = s; idx < e; ++idx) {
    const uint32_t c = cps[idx];
    if (const auto place = cnPlaceOf(c); place.has_value()) {
      if (*place >= lastPlace) return std::nullopt;
      uint64_t count = 0;
      if (pending.has_value()) {
        count = *pending;
        pending.reset();
      } else if (*place == 10 && idx == s) {
        count = 1;
      } else {
        return std::nullopt;
      }
      total += count * (*place);
      lastPlace = *place;
      zeroAfterPlace = false;
    } else {
      const auto d = cnDigitOf(c);
      if (!d.has_value()) return std::nullopt;
      if (pending.has_value()) return std::nullopt;
      if (*d == 0) {
        if (zeroAfterPlace || lastPlace == 10000) return std::nullopt;
        zeroAfterPlace = true;
      } else {
        pending = *d;
      }
    }
  }
  if (!pending.has_value()) {
    if (zeroAfterPlace) return std::nullopt;
    return total;
  }
  if (lastPlace == 10000) return *pending;
  if (zeroAfterPlace || lastPlace == 10) return total + *pending;
  return total + (*pending) * (lastPlace / 10);
}

std::optional<uint64_t> cnCardinalValue(const std::vector<uint32_t> &cps, size_t s, size_t e) {
  if (s >= e) return std::nullopt;
  if (e - s == 1) {
    const auto d = cnDigitOf(cps[s]);
    if (d.has_value() && *d == 0) return 0ULL;
  }
  static constexpr std::pair<uint32_t, uint64_t> kBigUnits[] = {
      {kCpYi, 100000000ULL}, {kCpWan, 10000ULL}};
  for (const auto &[unitCp, unitVal] : kBigUnits) {
    size_t split = e;
    for (size_t i = s; i < e; ++i) {
      if (cps[i] == unitCp) {
        split = i;
        break;
      }
    }
    if (split < e) {
      // Reject repeated same-level big unit in tail before recursing (prevents stack blowup).
      for (size_t i = split + 1; i < e; ++i) {
        if (cps[i] == unitCp) return std::nullopt;
      }
      const auto high = cnCardinalValue(cps, s, split);
      if (!high.has_value() || *high == 0) return std::nullopt;
      uint64_t low = 0;
      const size_t restLen = e - (split + 1);
      if (restLen == 0) {
        low = 0;
      } else if (restLen == 1 && cnDigitOf(cps[split + 1]).has_value() &&
                 *cnDigitOf(cps[split + 1]) > 0) {
        low = (*cnDigitOf(cps[split + 1])) * (unitVal / 10);
      } else if (cps[split + 1] == kCpLing) {
        const auto tailVal = cnCardinalValue(cps, split + 2, e);
        if (!tailVal.has_value()) return std::nullopt;
        low = *tailVal;
      } else {
        const auto tailVal = cnCardinalValue(cps, split + 1, e);
        if (!tailVal.has_value()) return std::nullopt;
        low = *tailVal;
      }
      if (low >= unitVal) return std::nullopt;
      if (*high > (UINT64_MAX - low) / unitVal) return std::nullopt;
      return (*high) * unitVal + low;
    }
  }
  return cnSectionValue(cps, s, e);
}

std::optional<std::string> cnCardinalWritten(const std::vector<uint32_t> &cps, size_t s, size_t e) {
  const auto val = cnCardinalValue(cps, s, e);
  if (!val.has_value()) return std::nullopt;
  if (e > s + 1) {
    const uint32_t last = cps[e - 1];
    if (last == kCpWan || last == kCpYi) {
      bool bodyHasBig = false;
      for (size_t i = s; i < e - 1; ++i) {
        if (cps[i] == kCpWan || cps[i] == kCpYi) {
          bodyHasBig = true;
          break;
        }
      }
      if (!bodyHasBig) {
        const auto bodyVal = cnCardinalValue(cps, s, e - 1);
        if (bodyVal.has_value()) {
          std::string out = std::to_string(*bodyVal);
          appendUtf8(last, out);
          return out;
        }
      }
    }
  }
  return std::to_string(*val);
}

struct CnNumMatch {
  size_t end = 0;
  std::string written;
};

std::optional<CnNumMatch> matchCnPercent(const CnTextView &tv, size_t start) {
  const size_t numStart = start + 3;
  const size_t runEnd = tv.numeralEnd(numStart);
  if (runEnd == numStart) return std::nullopt;
  auto keepOrig = [&](size_t end) -> CnNumMatch {
    return CnNumMatch{end, tv.sliceUtf8(start, end)};
  };
  size_t end = runEnd;
  std::optional<std::string> frac;
  if (tv.at(end) == kCpDian) {
    const size_t fracEnd = tv.numeralEnd(end + 1);
    auto f = cnDigitString(tv.cps, end + 1, fracEnd);
    if (!f.has_value() || f->empty()) {
      return keepOrig(fracEnd);
    }
    end = fracEnd;
    frac = std::move(*f);
  }
  const uint32_t after = tv.at(end);
  if (after == 0x51E0u || after == 0x591Au || after == 0x6765u) {  // 几 多 来
    return keepOrig(end + 1);
  }
  const auto value = cnCardinalValue(tv.cps, numStart, runEnd);
  if (!value.has_value()) return keepOrig(end);
  std::string written = std::to_string(*value);
  if (frac.has_value()) {
    written.push_back('.');
    written += *frac;
  }
  written.push_back('%');
  return CnNumMatch{end, std::move(written)};
}

std::optional<CnNumMatch> matchCnYear(const CnTextView &tv, size_t start, size_t runEnd) {
  const size_t len = runEnd - start;
  if (len < 2 || len > 4) return std::nullopt;
  for (size_t i = start; i < runEnd; ++i) {
    if (tv.cps[i] == kCpLiang) return std::nullopt;
  }
  if (len == 2) {
    const auto a = cnDigitOf(tv.cps[start]);
    const auto b = cnDigitOf(tv.cps[start + 1]);
    if (a.has_value() && b.has_value() && *b == *a + 1) return std::nullopt;
  }
  const auto digits = cnDigitString(tv.cps, start, runEnd);
  if (!digits.has_value()) return std::nullopt;
  const bool afterYear = (tv.at(runEnd) == 0x5E74u) && !tv.hasUtf8(runEnd, "年级");  // 年
  const bool decade = (len == 2) && (tv.at(runEnd) == 0x540Eu || tv.hasUtf8(runEnd, "年代"));  // 后
  if (afterYear || decade) {
    return CnNumMatch{runEnd, *digits};
  }
  return std::nullopt;
}

std::optional<CnNumMatch> matchCnDate(const CnTextView &tv, size_t start, size_t runEnd) {
  const auto month = cnCardinalValue(tv.cps, start, runEnd);
  if (!month.has_value() || tv.at(runEnd) != 0x6708u || *month < 1 || *month > 12) {  // 月
    return std::nullopt;
  }
  const size_t dayStart = runEnd + 1;
  const size_t dayEnd = tv.numeralEnd(dayStart);
  const auto day = cnCardinalValue(tv.cps, dayStart, dayEnd);
  if (!day.has_value() || *day < 1 || *day > 31) return std::nullopt;
  const uint32_t mark = tv.at(dayEnd);
  if (mark != 0x65E5u && mark != 0x53F7u) return std::nullopt;  // 日 / 号
  std::string out = std::to_string(*month);
  out += "\xE6\x9C\x88";  // 月
  out += std::to_string(*day);
  appendUtf8(mark, out);
  return CnNumMatch{dayEnd + 1, std::move(out)};
}

std::optional<CnNumMatch> matchCnClockSuffix(const CnTextView &tv,
                                             size_t afterPoint,
                                             uint64_t hour,
                                             bool afterTimeOfDay) {
  const size_t minEnd = tv.numeralEnd(afterPoint);
  if (minEnd > afterPoint) {
    const size_t minLen = minEnd - afterPoint;
    const bool padded = (minLen > 1 && tv.cps[afterPoint] == kCpLing);
    const auto minute = cnCardinalValue(tv.cps, padded ? afterPoint + 1 : afterPoint, minEnd);
    if (!minute.has_value() || *minute >= 60) return std::nullopt;
    if (tv.at(minEnd) != 0x5206u || tv.hasUtf8(minEnd, "分钟")) return std::nullopt;  // 分
    if (minLen == 1 && tv.cps[afterPoint] == kCpShi && !afterTimeOfDay) return std::nullopt;
    std::string out = std::to_string(hour) + "\xE7\x82\xB9";  // 点
    if (padded && *minute < 10) out.push_back('0');
    out += std::to_string(*minute) + "\xE5\x88\x86";  // 分
    return CnNumMatch{minEnd + 1, std::move(out)};
  }
  const uint32_t mark = tv.at(afterPoint);
  if (mark == 0x534Au || mark == 0x6574u) {  // 半 / 整
    if (hour == 1 && !afterTimeOfDay) return std::nullopt;
    std::string out = std::to_string(hour) + "\xE7\x82\xB9";
    appendUtf8(mark, out);
    return CnNumMatch{afterPoint + 1, std::move(out)};
  }
  if (afterTimeOfDay) {
    return CnNumMatch{afterPoint, std::to_string(hour) + "\xE7\x82\xB9"};
  }
  return std::nullopt;
}

std::optional<CnNumMatch> matchCnClock(const CnTextView &tv, size_t start, size_t runEnd) {
  if (tv.at(runEnd) != kCpDian) return std::nullopt;
  const uint32_t first = tv.cps[start];
  const bool isWeekdayDigit =
      (first == 0x4E00u || first == 0x4E8Cu || first == 0x4E09u ||
       first == 0x56DBu || first == 0x4E94u || first == 0x516Du);
  const bool weekday = (runEnd > start + 1) && isWeekdayDigit &&
                       tv.endsWithAny(start, weekdayPrefixList());
  const size_t hourStart = start + (weekday ? 1 : 0);
  const auto hour = cnCardinalValue(tv.cps, hourStart, runEnd);
  if (!hour.has_value() || *hour > 24) return std::nullopt;
  const bool afterTimeOfDay = weekday || tv.endsWithAny(start, timesOfDayList());
  auto found = matchCnClockSuffix(tv, runEnd + 1, *hour, afterTimeOfDay);
  if (!found.has_value()) return std::nullopt;
  if (weekday) {
    std::string prefix;
    appendUtf8(first, prefix);
    found->written.insert(0, prefix);
  }
  return found;
}

std::optional<CnNumMatch> matchCnDecimal(const CnTextView &tv, size_t start, size_t runEnd) {
  const auto whole = cnCardinalValue(tv.cps, start, runEnd);
  if (!whole.has_value() || tv.at(runEnd) != kCpDian) return std::nullopt;
  const size_t fracEnd = tv.digitEnd(runEnd + 1);
  const auto frac = cnDigitString(tv.cps, runEnd + 1, fracEnd);
  if (!frac.has_value() || frac->empty()) return std::nullopt;
  const auto *unit = tv.hasAny(fracEnd, decimalUnitsList());
  if (unit != nullptr && unit->size() == 1 && (*unit)[0] == 0x5206u &&
      tv.hasUtf8(fracEnd, "分之")) {
    unit = nullptr;
  }
  if (unit == nullptr && tv.at(start) != kCpLing) return std::nullopt;
  std::string out = std::to_string(*whole) + "." + *frac;
  if (unit != nullptr && unit->size() == 1 && ((*unit)[0] == kCpWan || (*unit)[0] == kCpYi)) {
    appendUtf8((*unit)[0], out);
    return CnNumMatch{fracEnd + 1, std::move(out)};
  }
  return CnNumMatch{fracEnd, std::move(out)};
}

std::optional<CnNumMatch> matchCnDigitRun(const CnTextView &tv, size_t start, size_t runEnd) {
  const size_t len = runEnd - start;
  if (len < 3) return std::nullopt;
  for (size_t i = start; i < runEnd; ++i) {
    if (tv.cps[i] == kCpLiang) return std::nullopt;
  }
  if (len == 4 && tv.cps[start] == tv.cps[start + 1] && tv.cps[start + 2] == tv.cps[start + 3]) {
    return std::nullopt;
  }
  const auto digits = cnDigitString(tv.cps, start, runEnd);
  if (!digits.has_value()) return std::nullopt;
  return CnNumMatch{runEnd, *digits};
}

std::optional<CnNumMatch> matchCnCardinal(const CnTextView &tv, size_t start, size_t runEnd) {
  bool hasPlaceOrBig = false;
  for (size_t i = start; i < runEnd; ++i) {
    if (cnPlaceOf(tv.cps[i]).has_value() || tv.cps[i] == kCpWan || tv.cps[i] == kCpYi) {
      hasPlaceOrBig = true;
      break;
    }
  }
  if (!hasPlaceOrBig) return std::nullopt;
  const uint32_t before = start > 0 ? tv.cps[start - 1] : 0u;
  const uint32_t after = tv.at(runEnd);
  if (before == 0x51E0u || before == 0x6570u ||  // 几 / 数
      after == 0x51E0u || after == 0x6765u) {    // 几 / 来
    return std::nullopt;
  }
  const size_t len = runEnd - start;
  const bool teens = (tv.cps[start] == kCpShi && len <= 2);
  if (teens && tv.hasAny(runEnd, measuresList()) == nullptr && before != 0x7B2Cu) {  // 第
    return std::nullopt;
  }
  // Keep spoken decimal amounts intact: 三十六度五 / 二十块零五毛 / 三十块五
  if (after == 0x5EA6u || after == 0x5757u || after == 0x5143u) {  // 度 / 块 / 元
    const size_t tailStart = runEnd + 1;
    const size_t tailEnd = tv.numeralEnd(tailStart);
    const size_t tailLen = tailEnd - tailStart;
    bool spokenFrac = false;
    if (tailLen == 2 && tv.cps[tailStart] == kCpLing) {
      const auto d = cnDigitOf(tv.cps[tailStart + 1]);
      spokenFrac = d.has_value() && *d > 0;
    } else if (tailLen == 1) {
      const auto d = cnDigitOf(tv.cps[tailStart]);
      spokenFrac = d.has_value() && *d >= 2 && *d <= 9;
    }
    if (spokenFrac && tv.hasAny(tailEnd, measuresList()) == nullptr) {
      return std::nullopt;
    }
  }
  const auto written = cnCardinalWritten(tv.cps, start, runEnd);
  if (!written.has_value()) return std::nullopt;
  return CnNumMatch{runEnd, *written};
}

}  // namespace

std::string normalizeChineseNumbers(std::string_view text) {
  if (text.empty()) return {};
  CnTextView tv{decodeUtf8(text)};
  std::string out;
  out.reserve(text.size());
  size_t index = 0;
  const auto &keepList = keepAsWrittenList();
  while (index < tv.cps.size()) {
    if (const auto *kept = tv.hasAny(index, keepList)) {
      const bool endsWithNum = !kept->empty() && isCnNumeral(kept->back());
      const bool nextIsNum = isCnNumeral(tv.at(index + kept->size()));
      if (!endsWithNum || !nextIsNum) {
        out += tv.sliceUtf8(index, index + kept->size());
        index += kept->size();
        continue;
      }
    }
    if (tv.hasUtf8(index, "百分之")) {
      if (const auto found = matchCnPercent(tv, index)) {
        out += found->written;
        index = found->end;
        continue;
      }
    }
    if (!isCnNumeral(tv.cps[index])) {
      appendUtf8(tv.cps[index], out);
      ++index;
      continue;
    }
    const size_t runEnd = tv.numeralEnd(index);
    std::optional<CnNumMatch> found = matchCnYear(tv, index, runEnd);
    if (!found) found = matchCnDate(tv, index, runEnd);
    if (!found) found = matchCnClock(tv, index, runEnd);
    if (!found) found = matchCnDecimal(tv, index, runEnd);
    if (!found) found = matchCnDigitRun(tv, index, runEnd);
    if (!found) found = matchCnCardinal(tv, index, runEnd);
    if (found) {
      out += found->written;
      index = found->end;
    } else {
      out += tv.sliceUtf8(index, runEnd);
      index = runEnd;
    }
  }
  return out;
}

std::string joinSpeechText(std::string_view prefix, std::string_view segment) {
  return joinSpeechText(prefix, segment, SpeechPunctuationMode::Auto);
}

std::string joinSpeechText(std::string_view prefix,
                           std::string_view segment,
                           SpeechPunctuationMode mode) {
  if (prefix.empty()) return std::string(segment);
  if (segment.empty()) return std::string(prefix);
  const auto pCps = decodeUtf8(prefix);
  const auto sCps = decodeUtf8(segment);
  if (pCps.empty()) return std::string(segment);
  if (sCps.empty()) return std::string(prefix);
  const uint32_t left = pCps.back();
  const uint32_t right = sCps.front();
  const bool leftPunct = (left == ',' || left == '.' || left == '?' ||
                          left == '!' || left == ';' || left == ':');
  bool needSpace = left < 128u && right < 128u &&
                   (isAsciiAlphaNum(left) || leftPunct) &&
                   isAsciiAlphaNum(right);
  if (mode == SpeechPunctuationMode::Space && !isWhitespace(left) && !isWhitespace(right)) {
    needSpace = true;
  }
  std::string out;
  out.reserve(prefix.size() + segment.size() + (needSpace ? 1 : 0));
  out.append(prefix);
  if (needSpace) out.push_back(' ');
  out.append(segment);
  return out;
}

}  // namespace zg::speech
