// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/candidate_gate.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <limits>
#include <map>
#include <string>
#include <utility>
#include <vector>

#include "core/fuzzy_rules.h"
#include "core/han_variant.h"
#include "core/shape.h"
#include "core/syllable.h"
#include "core/text.h"
#include "core/wordset.h"

namespace zg {
namespace {

constexpr float kTieEpsilon = 1e-4f;
constexpr float kEditCostPenalty = 1.6f;
constexpr float kFuzzyMatchPenalty = 0.35f;
constexpr float kLatticeOverTrustedMinGain = 2.2f;
constexpr float kEditOverTrustedMinGain = 2.2f;

bool isCommonHanCp(uint32_t cp) {
  return cp >= 0x4E00 && cp <= 0x9FFF;
}

bool containsAsciiLatin(const std::string &text) {
  for (unsigned char c : text) {
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
      return true;
    }
  }
  return false;
}

bool isSentenceStopChar(const std::string &ch) {
  return ch == "。" || ch == "！" || ch == "？" || ch == "；" ||
         ch == "\n" || ch == "\r" || ch == "." || ch == "!" ||
         ch == "?" || ch == ";";
}

bool endsWithChars(const std::vector<std::string> &haystack,
                   const std::vector<std::string> &needle) {
  if (needle.size() > haystack.size()) return false;
  const size_t offset = haystack.size() - needle.size();
  for (size_t i = 0; i < needle.size(); ++i) {
    if (haystack[offset + i] != needle[i]) return false;
  }
  return true;
}

bool startsWithChars(const std::vector<std::string> &haystack,
                     const std::vector<std::string> &needle) {
  if (needle.size() > haystack.size()) return false;
  for (size_t i = 0; i < needle.size(); ++i) {
    if (haystack[i] != needle[i]) return false;
  }
  return true;
}

std::string joinChars(const std::vector<std::string> &chars, size_t start = 0) {
  std::string out;
  for (size_t i = start; i < chars.size(); ++i) {
    out += chars[i];
  }
  return out;
}

std::string toSimplifiedIfLoaded(const std::string &text) {
  if (text.empty()) return {};
  return HanVariant::instance().loaded()
             ? HanVariant::instance().toSimplified(text)
             : text;
}

std::map<std::string, int> countEvidenceSources(
    const CandidateEvidenceList &evidences) {
  std::map<std::string, int> counts;
  for (const auto &ev : evidences) {
    ++counts[candidateSourceName(ev.source)];
  }
  return counts;
}

bool isTiePreferred(const CandidateEvidence &cand,
                    const CandidateEvidence &incumbent) {
  if (cand.userLearned != incumbent.userLearned) {
    return cand.userLearned;
  }
  if (cand.userLearned && incumbent.userLearned &&
      cand.userLearnedCount != incumbent.userLearnedCount) {
    return cand.userLearnedCount > incumbent.userLearnedCount;
  }
  if (cand.dictionaryWeight != incumbent.dictionaryWeight) {
    return cand.dictionaryWeight > incumbent.dictionaryWeight;
  }
  return cand.originalIndex >= 0 && incumbent.originalIndex >= 0 &&
         cand.originalIndex < incumbent.originalIndex;
}

int64_t elapsedUs(std::chrono::steady_clock::time_point start) {
  return std::chrono::duration_cast<std::chrono::microseconds>(
             std::chrono::steady_clock::now() - start)
      .count();
}

bool isDigraphPrefix(const std::string &syl) {
  return syl.size() >= 2 && syl[1] == 'h' &&
         (syl[0] == 'z' || syl[0] == 'c' || syl[0] == 's');
}

std::vector<std::string> fullSyllableForms(const std::string &syl,
                                           const std::set<std::string> &activeFuzzy) {
  const std::string clean = asciiLetters(syl);
  if (clean.empty()) return {};
  std::vector<std::string> forms;
  auto pushUnique = [&](const std::string &s) {
    if (!s.empty() && std::find(forms.begin(), forms.end(), s) == forms.end()) {
      forms.push_back(s);
    }
  };
  pushUnique(clean);
  pushUnique(canonicalFullPinyin(clean));
  if (clean == "lve") {
    pushUnique("lue");
  } else if (clean == "lue") {
    pushUnique("lve");
  } else if (clean == "nve") {
    pushUnique("nue");
  } else if (clean == "nue") {
    pushUnique("nve");
  }
  if (clean.size() >= 2 &&
      (clean[0] == 'j' || clean[0] == 'q' || clean[0] == 'x' || clean[0] == 'y')) {
    if (clean[1] == 'u') {
      pushUnique(std::string(1, clean[0]) + "v" + clean.substr(2));
    } else if (clean[1] == 'v') {
      pushUnique(std::string(1, clean[0]) + "u" + clean.substr(2));
    }
  }
  if (!activeFuzzy.empty()) {
    for (const auto &alt : fuzzyAlternativeReadings(clean, activeFuzzy)) {
      pushUnique(alt);
    }
  }
  return forms;
}

bool matchesFullPinyinInput(const std::string &cleanRaw,
                            const std::vector<std::string> &syllables,
                            const std::set<std::string> &activeFuzzy,
                            bool allowAbbreviation) {
  const size_t m = syllables.size();
  const size_t n = cleanRaw.size();
  if (m == 0 || n < m) return false;
  std::vector<std::vector<std::string>> forms(m);
  for (size_t i = 0; i < m; ++i) {
    forms[i] = fullSyllableForms(syllables[i], activeFuzzy);
    if (forms[i].empty()) return false;
  }
  std::vector<bool> next(n + 1, false);
  next[n] = true;
  for (size_t sIdx = m; sIdx-- > 0;) {
    std::vector<bool> row(n + 1, false);
    const auto &sForms = forms[sIdx];
    for (size_t pos = 0; pos < n; ++pos) {
      const size_t avail = n - pos;
      bool ok = false;
      for (const auto &f : sForms) {
        if (f.size() <= avail &&
            cleanRaw.compare(pos, f.size(), f) == 0 &&
            next[pos + f.size()]) {
          ok = true;
          break;
        }
        if (allowAbbreviation) {
          if (f.size() > 2 && avail >= 2 && isDigraphPrefix(f) &&
              cleanRaw.compare(pos, 2, f, 0, 2) == 0 &&
              next[pos + 2]) {
            ok = true;
            break;
          }
          if (f.size() > 1 && cleanRaw[pos] == f[0] && next[pos + 1]) {
            ok = true;
            break;
          }
        }
      }
      row[pos] = ok;
    }
    next = std::move(row);
  }
  return next[0];
}

bool matchesDoublePinyinInput(const std::string &cleanRaw,
                              const std::vector<std::string> &syllables,
                              const std::string &schemaId,
                              const std::set<std::string> &activeFuzzy,
                              bool allowAbbreviation) {
  const size_t m = syllables.size();
  const size_t n = cleanRaw.size();
  if (m == 0 || n < m || n > m * 2) return false;
  std::vector<std::vector<std::string>> pairForms(m);
  for (size_t i = 0; i < m; ++i) {
    auto &dst = pairForms[i];
    for (const auto &form : fullSyllableForms(syllables[i], activeFuzzy)) {
      const std::string pair = encodeDoublePinyin(form, schemaId);
      if (pair.size() == 2 &&
          std::find(dst.begin(), dst.end(), pair) == dst.end()) {
        dst.push_back(pair);
      }
    }
    if (dst.empty()) return false;
  }
  if (n == m * 2) {
    for (size_t i = 0; i < m; ++i) {
      const std::string slice = cleanRaw.substr(i * 2, 2);
      if (std::find(pairForms[i].begin(), pairForms[i].end(), slice) ==
          pairForms[i].end()) {
        return false;
      }
    }
    return true;
  }
  if (!allowAbbreviation) return false;
  std::vector<bool> next(n + 1, false);
  next[n] = true;
  for (size_t sIdx = m; sIdx-- > 0;) {
    std::vector<bool> row(n + 1, false);
    const auto &codes = pairForms[sIdx];
    for (size_t pos = 0; pos < n; ++pos) {
      bool ok = false;
      for (const auto &code : codes) {
        if (pos + 2 <= n && cleanRaw.compare(pos, 2, code) == 0 && next[pos + 2]) {
          ok = true;
          break;
        }
        if (cleanRaw[pos] == code[0] && next[pos + 1]) {
          ok = true;
          break;
        }
      }
      row[pos] = ok;
    }
    next = std::move(row);
  }
  return next[0];
}

bool matchesNineKeyFuzzy(const std::string &cleanRaw,
                         const std::vector<std::string> &syllables,
                         const std::set<std::string> &activeFuzzy) {
  const size_t m = syllables.size();
  const size_t n = cleanRaw.size();
  if (m == 0 || n < m) return false;
  std::vector<std::vector<std::string>> digitForms(m);
  for (size_t i = 0; i < m; ++i) {
    auto &dst = digitForms[i];
    for (const auto &form : fullSyllableForms(syllables[i], activeFuzzy)) {
      const std::string digits = nineKeyCode(form);
      if (!digits.empty() &&
          std::find(dst.begin(), dst.end(), digits) == dst.end()) {
        dst.push_back(digits);
      }
    }
    if (dst.empty()) return false;
  }
  std::vector<bool> next(n + 1, false);
  next[n] = true;
  for (size_t sIdx = m; sIdx-- > 0;) {
    std::vector<bool> row(n + 1, false);
    const auto &forms = digitForms[sIdx];
    for (size_t pos = 0; pos < n; ++pos) {
      const size_t avail = n - pos;
      bool ok = false;
      for (const auto &digits : forms) {
        if (digits.size() <= avail &&
            cleanRaw.compare(pos, digits.size(), digits) == 0 &&
            next[pos + digits.size()]) {
          ok = true;
          break;
        }
      }
      row[pos] = ok;
    }
    next = std::move(row);
  }
  return next[0];
}

bool isBuCollisionTail(const std::string &ch) {
  return ch == "部" || ch == "步" || ch == "补" || ch == "布" ||
         ch == "捕" || ch == "埠";
}

bool isValidPolarAt(const std::vector<std::string> &chars, size_t i,
                    const WordSet *dict) {
  const bool hasDict = dict != nullptr && dict->loaded();
  if (i + 3 >= chars.size() || chars[i] != chars[i + 2]) return false;
  if (chars[i + 1] == "不" && i + 4 < chars.size() && chars[i + 3] == "得") {
    return !hasDict || dict->weightOf(chars[i + 4]) >= 500;
  }
  if ((chars[i + 1] == "不" || chars[i + 1] == "没") && chars[i + 3] != "的") {
    return !hasDict || dict->weightOf(chars[i + 2] + chars[i + 3]) >= 200;
  }
  return false;
}

int findPolarSpan(const std::vector<std::string> &chars, const WordSet *dict) {
  if (chars.size() < 4) return -1;
  for (size_t i = 0; i + 3 < chars.size(); ++i) {
    if (isValidPolarAt(chars, i, dict)) return static_cast<int>(i);
  }
  return -1;
}

bool isPolarNoiseSibling(const std::vector<std::string> &topChars,
                         int topPolarStart,
                         const std::vector<std::string> &candChars,
                         const WordSet *dict) {
  const bool hasDict = dict != nullptr && dict->loaded();
  if (topPolarStart < 0 || candChars.size() != topChars.size()) return false;
  const size_t p = static_cast<size_t>(topPolarStart);
  if (p + 3 >= candChars.size() || isValidPolarAt(candChars, p, dict)) {
    return false;
  }
  const std::string &topMid = topChars[p + 1];
  const std::string &candMid = candChars[p + 1];
  if (topMid == "不" && isBuCollisionTail(candMid)) {
    return true;
  }
  if (candMid == topMid) {
    const bool mismatchHead = candChars[p] != candChars[p + 2];
    const bool wrongDe =
        topMid == "不" && p + 4 < topChars.size() &&
        topChars[p + 3] == "得" && candChars[p + 3] == "的";
    return hasDict || mismatchHead || wrongDe;
  }
  return false;
}

/**
 * 第一性原理单字多音字伪友护栏：
 * 当 1 字挑战候选在当前音节属于非主读音（`readingWeight * 5 < maxWeight`，如 哪@ne、说@shui、没@mo、还@huan）时，
 * 禁止仅靠无读音感知的字符级 ONNX LM 将其提拔到首位，除非：
 * 1) 存在用户显式退格纠偏（regretDelta >= 1.5）；或
 * 2) `ctxLastChar + ch` 在词典中构成末音节严格匹配当前读音的合法词（如 淹没@yan mo、归还@gui huan、首都@shou du、不了@bu liao、供给@gong ji），
 *    同时自动排除异读伪搭配（如 还没@hai mei 在还+mo 下不放行）。
 */
bool isBlockedRareSinglePolyphone(const CandidateEvidence &candEv,
                                  const std::string &ctxLastCharSimp,
                                  const std::string &fallbackReading,
                                  float regretDelta,
                                  const WordSet *dict) {
  if (regretDelta >= ContextualRegret::kExplicitBackspaceSwapThreshold) {
    return false;
  }
  if (utf8Length(candEv.text) != 1) {
    return false;
  }
  const std::string candSimp = toSimplifiedIfLoaded(candEv.text);
  std::string syl = normalizeCandidateSpelling(candEv.spelling);
  if (syl.empty()) {
    syl = fallbackReading;
  }
  // 去掉任何多音节意外拼接，只取单音节
  if (syl.find('\'') != std::string::npos) {
    return false;
  }

  uint64_t readW = 0;
  uint64_t maxW = 0;
  if (candEv.maxWordWeight > 0) {
    readW = candEv.readingWeight;
    maxW = candEv.maxWordWeight;
  } else if (dict != nullptr && dict->loaded() && !syl.empty()) {
    maxW = static_cast<uint64_t>(std::max(0, dict->weightOf(candSimp)));
    readW = static_cast<uint64_t>(
        std::max(0, dict->weightOfReading(candSimp, syl)));
  } else {
    return false;
  }

  if (maxW == 0 || readW * 5ull >= maxW) {
    return false;
  }

  // 非主读音多音字：仅当上文末字与该字构成「读音匹配的词典二字词」时放行
  if (candEv.ctxCompoundReadingMatch) {
    return false;
  }
  if (!ctxLastCharSimp.empty() && !syl.empty() &&
      dict != nullptr && dict->loaded() &&
      dict->hasCompoundReading(ctxLastCharSimp, candSimp, syl)) {
    return false;
  }
  return true;
}

}  // namespace

std::string mergeOverlappingContext(const std::string &left,
                                    const std::string &right) {
  if (left.empty()) return right;
  if (right.empty()) return left;
  const auto lc = utf8Split(left);
  const auto rc = utf8Split(right);
  if (endsWithChars(lc, rc)) return left;
  if (endsWithChars(rc, lc) || startsWithChars(rc, lc)) return right;
  const size_t maxOverlap = std::min(lc.size(), rc.size());
  for (size_t len = maxOverlap; len >= 1; --len) {
    bool match = true;
    const size_t lStart = lc.size() - len;
    for (size_t i = 0; i < len; ++i) {
      if (lc[lStart + i] != rc[i]) {
        match = false;
        break;
      }
    }
    if (match) {
      return left + joinChars(rc, len);
    }
  }
  return left + right;
}

std::string extractContextForReranker(
    const std::string &editorContext,
    const std::string &recentChinese,
    const std::string &pickedText,
    bool privateInput,
    bool noPersonalized,
    size_t maxChars,
    const std::function<bool(const std::string &)> &isKnownChar) {
  if (privateInput || noPersonalized || maxChars == 0) {
    return {};
  }
  std::string merged = mergeOverlappingContext(editorContext, recentChinese);
  if (!pickedText.empty()) {
    merged = mergeOverlappingContext(merged, pickedText);
  }
  if (merged.empty()) {
    return {};
  }
  const auto chars = utf8Split(merged);
  size_t start = chars.size();
  while (start > 0) {
    if (isSentenceStopChar(chars[start - 1])) break;
    --start;
  }
  const std::string slice = trim(joinChars(chars, start));
  if (slice.empty()) {
    return {};
  }
  const auto simpChars = utf8Split(toSimplifiedIfLoaded(slice));
  std::vector<std::string> kept;
  kept.reserve(std::min(simpChars.size(), maxChars));
  for (size_t i = simpChars.size(); i > 0; --i) {
    const std::string &ch = simpChars[i - 1];
    if (!isCommonHanCp(utf8Codepoint(ch))) continue;
    if (isKnownChar && !isKnownChar(ch)) continue;
    kept.push_back(ch);
    if (kept.size() >= maxChars) break;
  }
  std::string out;
  for (size_t i = kept.size(); i > 0; --i) {
    out += kept[i - 1];
  }
  return out;
}

std::string extractRightContextForReranker(
    const std::string &rightContext,
    bool privateInput,
    bool noPersonalized,
    size_t maxChars,
    const std::function<bool(const std::string &)> &isKnownChar) {
  if (privateInput || noPersonalized || maxChars == 0 || rightContext.empty()) {
    return {};
  }
  const auto simpChars = utf8Split(toSimplifiedIfLoaded(rightContext));
  std::string out;
  size_t count = 0;
  for (const auto &ch : simpChars) {
    if (!isCommonHanCp(utf8Codepoint(ch))) break;
    if (isKnownChar && !isKnownChar(ch)) break;
    out += ch;
    if (++count >= maxChars) break;
  }
  return out;
}

std::string normalizeCandidateSpelling(const std::string &spelling) {
  if (spelling.empty()) return {};
  std::string out;
  out.reserve(spelling.size());
  for (char raw : spelling) {
    char c = raw;
    if (c >= 'A' && c <= 'Z') {
      c = static_cast<char>(c - 'A' + 'a');
    }
    if (c == ' ' || c == '\'') {
      c = '\'';
    }
    if (!((c >= 'a' && c <= 'z') || c == '\'')) continue;
    if (c == '\'' && (out.empty() || out.back() == '\'')) continue;
    out.push_back(c);
  }
  while (!out.empty() && out.back() == '\'') {
    out.pop_back();
  }
  return out;
}

std::string cleanRawCodeForGateKind(const std::string &rawInput,
                                    GateInputKind inputKind,
                                    const std::string &schemaId) {
  if (rawInput.empty()) return {};
  const bool keepSemi = (inputKind == GateInputKind::DoublePinyin) &&
                        (schemaId == "zheguang_microsoft");
  std::string out;
  out.reserve(rawInput.size());
  for (char raw : rawInput) {
    if (inputKind == GateInputKind::NineKey) {
      if (raw >= '0' && raw <= '9') out.push_back(raw);
    } else {
      char c = raw;
      if (c >= 'A' && c <= 'Z') {
        c = static_cast<char>(c - 'A' + 'a');
      }
      if ((c >= 'a' && c <= 'z') || (keepSemi && c == ';')) {
        out.push_back(c);
      }
    }
  }
  return out;
}

std::string cleanRawCodeForGate(const std::string &rawInput,
                                bool doublePinyin,
                                const std::string &schemaId) {
  return cleanRawCodeForGateKind(
      rawInput,
      doublePinyin ? GateInputKind::DoublePinyin : GateInputKind::FullPinyin,
      schemaId);
}

bool candidateCoversWholeInputEx(const std::string &candidateText,
                                 const std::string &spelling,
                                 const std::string &rawInput,
                                 GateInputKind inputKind,
                                 const std::string &schemaId,
                                 bool corrected,
                                 int correctedConsumed,
                                 const std::string &correctedSourceCode,
                                 const std::set<std::string> &fuzzyIds,
                                 bool allowAbbreviation) {
  if (candidateText.empty() || inputKind == GateInputKind::Other) return false;
  const std::string cleanRaw =
      cleanRawCodeForGateKind(rawInput, inputKind, schemaId);
  if (cleanRaw.empty()) return false;
  const std::string normalized = normalizeCandidateSpelling(spelling);
  if (normalized.empty()) return false;
  const auto syllables = splitKeepEmpty(normalized, '\'');
  if (syllables.empty()) return false;
  for (const auto &syl : syllables) {
    if (syl.empty()) return false;
  }
  if (utf8Length(candidateText) != syllables.size()) return false;

  std::string encoded;
  if (inputKind == GateInputKind::NineKey) {
    encoded = nineKeyDigits(syllables);
  } else {
    for (const auto &syl : syllables) {
      if (inputKind == GateInputKind::DoublePinyin) {
        const std::string pair = encodeDoublePinyin(syl, schemaId);
        if (pair.empty()) return false;
        encoded += pair;
      } else {
        encoded += canonicalFullPinyin(syl);
      }
    }
  }
  if (encoded.empty()) return false;
  if (corrected) {
    if (correctedConsumed > 0) {
      return static_cast<size_t>(correctedConsumed) == cleanRaw.size();
    }
    if (!correctedSourceCode.empty()) {
      return encoded ==
             cleanRawCodeForGateKind(correctedSourceCode, inputKind, schemaId);
    }
    return encoded == cleanRaw;
  }
  if (encoded == cleanRaw) return true;
  const std::set<std::string> activeFuzzy =
      fuzzyIds.empty() ? std::set<std::string>{} : normalizeFuzzyIds(fuzzyIds);
  if (activeFuzzy.empty() && !allowAbbreviation) return false;
  if (inputKind == GateInputKind::FullPinyin) {
    return matchesFullPinyinInput(cleanRaw, syllables, activeFuzzy,
                                  allowAbbreviation);
  }
  if (inputKind == GateInputKind::DoublePinyin) {
    return matchesDoublePinyinInput(cleanRaw, syllables, schemaId, activeFuzzy,
                                    allowAbbreviation);
  }
  if (inputKind == GateInputKind::NineKey) {
    return !activeFuzzy.empty() &&
           matchesNineKeyFuzzy(cleanRaw, syllables, activeFuzzy);
  }
  return false;
}

bool candidateCoversWholeInput(const std::string &candidateText,
                               const std::string &spelling,
                               const std::string &rawInput,
                               bool doublePinyin,
                               const std::string &schemaId,
                               bool corrected,
                               int correctedConsumed,
                               const std::string &correctedSourceCode,
                               bool allowAbbreviation) {
  return candidateCoversWholeInputEx(
      candidateText, spelling, rawInput,
      doublePinyin ? GateInputKind::DoublePinyin : GateInputKind::FullPinyin,
      schemaId, corrected, correctedConsumed, correctedSourceCode, {},
      allowAbbreviation);
}

bool matchesInputEquivalence(const CandidateEvidence &ev,
                             const std::string &normalizedExpected,
                             const std::string &rawInput,
                             GateInputKind inputKind,
                             const std::string &schemaId,
                             const std::set<std::string> &fuzzyIds,
                             bool allowCrossReading,
                             bool allowAbbreviation) {
  const std::string candSpelling = normalizeCandidateSpelling(ev.spelling);
  if (!normalizedExpected.empty() && candSpelling == normalizedExpected) {
    return true;
  }
  if (!allowCrossReading) return false;

  if ((ev.corrected || ev.source == CandidateSource::KeyboardLattice ||
       ev.editCost > 0.0f) &&
      ev.coversWholeInput) {
    return true;
  }
  if (ev.fuzzyMatched && ev.coversWholeInput) return true;
  if (!fuzzyIds.empty() && !normalizedExpected.empty() &&
      !candSpelling.empty()) {
    if (spellingsFuzzyRelated(candSpelling, normalizedExpected, fuzzyIds, '\'')) {
      return true;
    }
  }
  if (!rawInput.empty()) {
    if (candSpelling.empty()) return ev.coversWholeInput;
    return candidateCoversWholeInputEx(
        ev.text, candSpelling, rawInput, inputKind, schemaId, ev.corrected, -1,
        {}, fuzzyIds, allowAbbreviation);
  }
  if (candSpelling.empty() || normalizedExpected.empty()) return false;
  const auto candSyls = splitKeepEmpty(candSpelling, '\'');
  const auto expSyls = splitKeepEmpty(normalizedExpected, '\'');
  if (candSyls.size() != expSyls.size()) return false;
  if (inputKind == GateInputKind::NineKey) {
    const std::string candDigits = nineKeyDigits(candSyls);
    const std::string expDigits = nineKeyDigits(expSyls);
    if (!candDigits.empty() && candDigits == expDigits) return true;
  }
  if (allowAbbreviation) {
    bool sameInit = true;
    for (size_t i = 0; i < candSyls.size(); ++i) {
      if (candSyls[i].empty() || expSyls[i].empty() ||
          candSyls[i][0] != expSyls[i][0]) {
        sameInit = false;
        break;
      }
    }
    if (sameInit) return true;
  }
  return false;
}

bool isTrustedDictionaryHit(const std::string &text,
                            bool coversWholeInput,
                            bool corrected,
                            bool completion,
                            bool dictExists,
                            uint64_t dictWeight) {
  if (text.empty() || !coversWholeInput || corrected || completion) {
    return false;
  }
  return dictExists || dictWeight > 0;
}

bool isEligibleCandidateText(
    const std::string &text,
    const std::unordered_set<std::string> &protectedWords,
    const std::function<bool(const std::string &)> &inVocab) {
  const size_t len = utf8Length(text);
  if (len == 0 || len > kRerankerMaxCandidateChars) {
    return false;
  }
  if (isEmoji(text) || containsAsciiLatin(text)) return false;
  if (protectedWords.count(text) > 0) return false;
  const std::string simplified = toSimplifiedIfLoaded(text);
  if (protectedWords.count(simplified) > 0) return false;
  for (const auto &ch : utf8Split(simplified)) {
    if (!isCommonHanCp(utf8Codepoint(ch))) return false;
    if (inVocab && !inVocab(ch)) return false;
  }
  return true;
}

CandidateGateDecision evaluateCandidateGateEx(
    const CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    const CandidateGateOptions &options) {
  CandidateGateDecision out;
  out.crossReadingEnabled = options.allowCrossReading;
  if (evidences.empty()) {
    out.reason = "empty";
    return out;
  }
  const auto &first = evidences.front();
  out.pinnedTop = first.userPinned;
  out.trustedTop = first.trustedDictionaryHit && first.coversWholeInput &&
                   !first.corrected && !first.completion;
  for (const auto &ev : evidences) {
    if (ev.trustedDictionaryHit && ev.coversWholeInput &&
        !ev.corrected && !ev.completion) {
      out.hasTrustedExactHit = true;
      break;
    }
  }
  const std::string normalizedExpected =
      normalizeCandidateSpelling(expectedReading);
  const size_t length = utf8Length(first.text);
  if (length == 0 || length > kRerankerMaxCandidateChars) {
    out.lockTopSlot = out.pinnedTop || out.trustedTop;
    out.hardLockTop = out.lockTopSlot;
    out.reason = "length";
    return out;
  }
  if (length < 3 && context.empty()) {
    out.lockTopSlot = out.pinnedTop || out.trustedTop;
    out.hardLockTop = out.lockTopSlot;
    out.reason = "short_no_context";
    return out;
  }
  if (out.pinnedTop) {
    out.lockTopSlot = true;
    out.hardLockTop = true;
    out.reason = "pinned_top";
    return out;
  }
  if (first.source == CandidateSource::QuickPhrase) {
    out.lockTopSlot = true;
    out.hardLockTop = true;
    out.reason = "quick_phrase_top";
    return out;
  }
  if (!first.coversWholeInput) {
    out.reason = "top_not_whole_input";
    return out;
  }
  if (!isEligibleCandidateText(first.text, options.protectedWords,
                               options.inVocab)) {
    out.reason = "top_ineligible";
    return out;
  }
  if (normalizedExpected.empty() && !options.allowCrossReading) {
    out.lockTopSlot = out.trustedTop;
    out.hardLockTop = out.lockTopSlot;
    out.reason = "missing_reading";
    return out;
  }

  const bool strictEquivCheck =
      !options.rawInput.empty() || !options.fuzzyIds.empty() ||
      options.inputKind == GateInputKind::NineKey || options.allowAbbreviation;
  const size_t capBase = std::clamp<size_t>(64 / length, 2, kRerankerMaxPool);
  const size_t effectiveLimit =
      std::min(std::max<size_t>(options.maxPool, 2), capBase);
  const size_t scanLimit = std::min<size_t>(24, evidences.size());
  out.eligibleIndices.reserve(effectiveLimit);
  for (size_t i = 0; i < scanLimit; ++i) {
    const auto &ev = evidences[i];
    if (ev.userPinned) break;
    if (!ev.coversWholeInput || ev.source == CandidateSource::QuickPhrase) {
      continue;
    }
    const size_t evLen = utf8Length(ev.text);
    if (!options.allowCrossReading) {
      if (evLen != length) continue;
      if (normalizeCandidateSpelling(ev.spelling) != normalizedExpected) {
        continue;
      }
    } else if (strictEquivCheck) {
      const bool sentenceFlex =
          length >= 4 && !out.trustedTop &&
          evLen + 1 >= length && evLen <= length + 1;
      if (evLen != length && !sentenceFlex) continue;
      if (evLen == length &&
          !matchesInputEquivalence(ev, normalizedExpected, options.rawInput,
                                   options.inputKind,
                                   options.doublePinyinSchema, options.fuzzyIds,
                                   true, options.allowAbbreviation)) {
        continue;
      }
    } else {
      // 跨读音模式（简拼 / 模糊音 / 纠错 / N-best 整句）：
      // 1-3 字短词要求等字长覆盖整码，4+ 字非词典整句允许 ±1 字长度差
      const bool sentenceFlex =
          length >= 4 && !out.trustedTop &&
          evLen + 1 >= length && evLen <= length + 1;
      if (evLen != length && !sentenceFlex) continue;
    }
    if (!isEligibleCandidateText(ev.text, options.protectedWords,
                                 options.inVocab)) {
      continue;
    }
    out.eligibleIndices.push_back(i);
    if (out.eligibleIndices.size() >= effectiveLimit) break;
  }

  const bool isProtectedTop =
      options.protectedWords.count(first.text) > 0 ||
      options.protectedWords.count(toSimplifiedIfLoaded(first.text)) > 0;
  bool hasOtherTrusted = false;
  bool hasOtherStrongTrusted = false;
  bool hasLatticeChallenger = false;
  bool hasScoredEditChallenger = false;
  for (size_t k = 1; k < out.eligibleIndices.size(); ++k) {
    const auto &ev = evidences[out.eligibleIndices[k]];
    if (ev.trustedDictionaryHit && ev.coversWholeInput &&
        !ev.corrected && !ev.completion) {
      hasOtherTrusted = true;
      if (ev.dictionaryWeight >= 300) {
        hasOtherStrongTrusted = true;
      }
    }
    if (ev.source == CandidateSource::RimeLattice && !ev.corrected &&
        ev.coversWholeInput) {
      hasLatticeChallenger = true;
    }
    if (options.allowCrossReading &&
        (ev.corrected || ev.source == CandidateSource::KeyboardLattice) &&
        ev.editCost > 0.0f) {
      hasScoredEditChallenger = true;
    }
  }
  const bool allowLatticeChallenge =
      options.tieredMode && length >= 3 && out.trustedTop && !out.pinnedTop &&
      first.source != CandidateSource::QuickPhrase && !isProtectedTop &&
      hasLatticeChallenger &&
      (options.allowLatticeOverTrusted ||
       first.dictionaryWeight < kHighWeightProperNounLock);
  out.allowLatticeChallenge = allowLatticeChallenge;
  const bool strongUniqueLong =
      length >= 3 && out.trustedTop && first.dictionaryWeight >= 300 &&
      !hasOtherStrongTrusted;

  if (!options.tieredMode) {
    out.lockTopSlot = out.trustedTop;
    out.allowCompletions = !out.hasTrustedExactHit && !out.trustedTop &&
                           !out.pinnedTop && !first.corrected &&
                           !context.empty() && length >= 2 && length <= 6;
    out.collocationOnlyCompletions = false;
  } else {
    const bool uniqueTrusted = out.trustedTop && !hasOtherTrusted;
    const bool hardLocked = out.pinnedTop ||
                            first.source == CandidateSource::QuickPhrase ||
                            isProtectedTop;
    out.lockTopSlot =
        hardLocked ||
        (!allowLatticeChallenge && !hasScoredEditChallenger &&
         (uniqueTrusted || strongUniqueLong));
    const bool canTryComp = !out.pinnedTop &&
                            first.source != CandidateSource::QuickPhrase &&
                            !first.corrected && !isProtectedTop &&
                            !context.empty() && length >= 2 && length <= 6;
    if (!canTryComp) {
      out.allowCompletions = false;
      out.collocationOnlyCompletions = false;
    } else if (!out.hasTrustedExactHit) {
      out.allowCompletions = true;
      out.collocationOnlyCompletions = false;
    } else if (!(length >= 3 && out.trustedTop && first.dictionaryWeight >= 300)) {
      out.allowCompletions = true;
      out.collocationOnlyCompletions = true;
    } else {
      out.allowCompletions = false;
      out.collocationOnlyCompletions = false;
    }
  }
  out.hardLockTop = out.lockTopSlot;

  const size_t movableCount =
      out.lockTopSlot && !out.eligibleIndices.empty()
          ? out.eligibleIndices.size() - 1
          : out.eligibleIndices.size();
  const bool enoughNative = movableCount >= 2;
  const bool zeroCtxNBestReady =
      options.allowZeroContextNBest && context.empty() && length >= 4 &&
      !out.lockTopSlot && out.eligibleIndices.size() >= 2;
  out.shouldCallModel =
      enoughNative || zeroCtxNBestReady ||
      (out.allowCompletions && !out.eligibleIndices.empty());
  if (zeroCtxNBestReady && !enoughNative) {
    out.reason = "rerank_zero_context_nbest";
  } else if (out.shouldCallModel && allowLatticeChallenge) {
    out.reason = "rerank_lattice_challenge";
  } else if (out.shouldCallModel && options.allowCrossReading &&
             !out.lockTopSlot && strictEquivCheck) {
    out.reason = "rerank_cross_reading";
  } else if (out.shouldCallModel && out.lockTopSlot && out.allowCompletions &&
             out.collocationOnlyCompletions) {
    out.reason = "rerank_with_collocation";
  } else if (out.shouldCallModel && out.lockTopSlot) {
    out.reason = "rerank_tail";
  } else if (out.shouldCallModel && out.allowCompletions &&
             out.eligibleIndices.size() < 2) {
    out.reason = "rerank_with_completion";
  } else if (out.shouldCallModel && options.tieredMode && out.trustedTop &&
             !out.lockTopSlot) {
    out.reason = "rerank_homophone_tiered";
  } else if (out.shouldCallModel) {
    out.reason = "rerank_full";
  } else if (evidences.size() < 2) {
    out.reason = "too_few_candidates";
  } else if (out.lockTopSlot) {
    out.reason = "trusted_top_only_one_tail";
  } else {
    out.reason = "too_few_eligible";
  }
  return out;
}

CandidateGateDecision evaluateCandidateGate(
    const CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    const std::unordered_set<std::string> &protectedWords,
    const std::function<bool(const std::string &)> &inVocab,
    size_t maxPool,
    bool tieredMode,
    bool allowCrossReading,
    bool allowZeroContextNBest) {
  CandidateGateOptions opts;
  opts.protectedWords = protectedWords;
  opts.inVocab = inVocab;
  opts.maxPool = maxPool;
  opts.tieredMode = tieredMode;
  opts.allowCrossReading = allowCrossReading;
  opts.allowZeroContextNBest = allowZeroContextNBest;
  return evaluateCandidateGateEx(evidences, context, expectedReading, opts);
}

RerankTrace rerankCandidatesWithGateEx(
    Candidates &candidates,
    CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    const CandidateScoreFn &scoreFn,
    const CandidateRerankOptions &options) {
  const auto totalStart = std::chrono::steady_clock::now();
  const WordSet *dict =
      (options.wordSet != nullptr) ? options.wordSet : &WordSet::instance();
  RerankTrace trace;
  trace.rerankKind = "composition";
  trace.contextChars = utf8Length(context);
  trace.candidateCount = evidences.size();
  trace.beforeSources = countEvidenceSources(evidences);
  trace.afterSources = trace.beforeSources;

  const auto finishUnchanged = [&](size_t eligibleCount, bool modelCalled,
                                   const std::string &result,
                                   int64_t modelUs = 0) {
    trace.eligibleCount = eligibleCount;
    trace.modelCalled = modelCalled;
    trace.modelResult = result;
    trace.modelUs = modelUs;
    if (!evidences.empty()) {
      trace.winnerSource = evidences.front().source;
      trace.hasWinnerSource = true;
      trace.winnerOriginalRank = 1;
    }
    trace.totalUs = elapsedUs(totalStart);
    return trace;
  };

  if (candidates.empty() || candidates.size() != evidences.size()) {
    return finishUnchanged(0, false, "skipped");
  }
  const auto &first = evidences.front();
  trace.trustedTop = first.trustedDictionaryHit && first.coversWholeInput &&
                     !first.corrected && !first.completion;
  trace.pinnedTop = first.userPinned;

  if (options.mode == RerankMode::BaselineRime ||
      options.mode == RerankMode::MsimeOff || !scoreFn) {
    return finishUnchanged(0, false, "skipped");
  }

  const std::string normalizedReading =
      normalizeCandidateSpelling(expectedReading);
  const size_t length = utf8Length(first.text);

  // 预先提取上文最后一个简体汉字，供单字多音字词典二字词校验使用
  std::string ctxLastCharSimp;
  if (!context.empty()) {
    const auto ctxChars = utf8Split(toSimplifiedIfLoaded(context));
    if (!ctxChars.empty()) {
      ctxLastCharSimp = ctxChars.back();
    }
  }

  auto applySwaps = [&](const std::vector<size_t> &slots,
                        const std::vector<size_t> &order,
                        const Candidates &origCands,
                        const CandidateEvidenceList &origEvs,
                        int64_t modelUs) {
    Candidates nextCands = origCands;
    CandidateEvidenceList nextEvs = origEvs;
    for (size_t i = 0; i < slots.size(); ++i) {
      nextCands[slots[i]] = origCands[slots[order[i]]];
      nextEvs[slots[i]] = origEvs[slots[order[i]]];
    }
    // 表情候选随原锚词一起移动，并同步证据顺序。
    size_t emojiIdx = origCands.size();
    for (size_t i = 0; i < origCands.size(); ++i) {
      if (isEmoji(origCands[i].text)) {
        emojiIdx = i;
        break;
      }
    }
    if (emojiIdx > 0 && emojiIdx < origCands.size() &&
        std::find(slots.begin(), slots.end(), emojiIdx - 1) != slots.end()) {
      const std::string anchorText = origCands[emojiIdx - 1].text;
      Candidate emojiCand = std::move(nextCands[emojiIdx]);
      CandidateEvidence emojiEv = std::move(nextEvs[emojiIdx]);
      nextCands.erase(nextCands.begin() + static_cast<ptrdiff_t>(emojiIdx));
      nextEvs.erase(nextEvs.begin() + static_cast<ptrdiff_t>(emojiIdx));
      size_t anchorPos = emojiIdx;
      for (size_t i = 0; i < nextCands.size(); ++i) {
        if (nextCands[i].text == anchorText) {
          anchorPos = i + 1;
          break;
        }
      }
      anchorPos = std::min(anchorPos, nextCands.size());
      nextCands.insert(nextCands.begin() + static_cast<ptrdiff_t>(anchorPos),
                       std::move(emojiCand));
      nextEvs.insert(nextEvs.begin() + static_cast<ptrdiff_t>(anchorPos),
                     std::move(emojiEv));
    }

    const bool promoted = nextEvs.front().text != origEvs.front().text;
    int winnerOrigRank = 0;
    for (size_t i = 0; i < origEvs.size(); ++i) {
      if (origEvs[i].text == nextEvs.front().text) {
        winnerOrigRank = static_cast<int>(i + 1);
        break;
      }
    }
    bool pinnedChanged = false;
    for (size_t i = 0; i < origEvs.size(); ++i) {
      if (origEvs[i].userPinned && nextEvs[i].text != origEvs[i].text) {
        pinnedChanged = true;
        break;
      }
    }
    candidates = std::move(nextCands);
    evidences = std::move(nextEvs);

    trace.eligibleCount = slots.size();
    trace.modelCalled = true;
    trace.modelResult = promoted ? "promoted" : "reordered";
    trace.winnerSource = evidences.front().source;
    trace.hasWinnerSource = true;
    trace.winnerOriginalRank = winnerOrigRank;
    trace.afterSources = countEvidenceSources(evidences);
    trace.modelUs = modelUs;
    trace.totalUs = elapsedUs(totalStart);
    trace.trustedTopChanged = trace.trustedTop && promoted;
    trace.untrustedOverTrusted =
        trace.trustedTop && promoted &&
        !evidences.front().trustedDictionaryHit &&
        !evidences.front().completion;
    trace.pinnedChanged = pinnedChanged;
    trace.correctedPromoted = promoted && evidences.front().corrected;
    return trace;
  };

  auto insertPromotedCompletion = [&](const std::string &simpText,
                                      int64_t modelUs,
                                      size_t eligibleCount) {
    const std::string display =
        (options.traditional && HanVariant::instance().loaded())
            ? HanVariant::instance().toTraditional(simpText)
            : simpText;
    Candidate inserted;
    inserted.text = display;
    inserted.comment = candidates.front().comment;
    inserted.index = -1;
    inserted.source = CandidateSource::AssociationCompletion;
    inserted.coversWholeInput = true;
    inserted.completion = true;
    inserted.dictionaryWeight =
        (dict != nullptr && dict->loaded())
            ? static_cast<uint64_t>(std::max(0, dict->weightOf(simpText)))
            : 0;

    CandidateEvidence insertedEv;
    insertedEv.text = display;
    insertedEv.spelling = normalizedReading;
    insertedEv.originalIndex = -1;
    insertedEv.source = CandidateSource::AssociationCompletion;
    insertedEv.coversWholeInput = true;
    insertedEv.completion = true;
    insertedEv.dictionaryWeight = inserted.dictionaryWeight;

    candidates.insert(candidates.begin(), std::move(inserted));
    evidences.insert(evidences.begin(), std::move(insertedEv));

    trace.eligibleCount = eligibleCount;
    trace.modelCalled = true;
    trace.modelResult = "promoted";
    trace.winnerSource = CandidateSource::AssociationCompletion;
    trace.hasWinnerSource = true;
    trace.winnerOriginalRank = 0;
    trace.afterSources = countEvidenceSources(evidences);
    trace.modelUs = modelUs;
    trace.totalUs = elapsedUs(totalStart);
    trace.trustedTopChanged = trace.trustedTop;
    trace.pinnedChanged = trace.pinnedTop;
    return trace;
  };

  if (options.mode == RerankMode::CurrentMsime) {
    if (normalizedReading.empty() || length == 0 ||
        length > kRerankerMaxCandidateChars ||
        (length < 3 && context.empty()) || first.corrected || trace.pinnedTop) {
      return finishUnchanged(0, false, "skipped");
    }
    const size_t limit = std::clamp<size_t>(64 / length, 2, kRerankerMaxPool);
    std::vector<size_t> slots;
    std::vector<std::string> texts;
    bool anyPinned = false;
    for (const auto &ev : evidences) {
      if (ev.userPinned) anyPinned = true;
    }
    const size_t scanLimit = std::min<size_t>(24, evidences.size());
    for (size_t i = 0; i < scanLimit && slots.size() < limit; ++i) {
      const auto &ev = evidences[i];
      if (ev.userPinned) break;
      if (ev.corrected || candidates[i].rare ||
          ev.source == CandidateSource::QuickPhrase ||
          normalizeCandidateSpelling(ev.spelling) != normalizedReading ||
          hanCount(ev.text) != static_cast<int>(length) ||
          utf8Length(ev.text) != length) {
        if (i == 0) return finishUnchanged(0, false, "skipped");
        continue;
      }
      slots.push_back(i);
      texts.push_back(toSimplifiedIfLoaded(ev.text));
    }
    const size_t nativeCount = slots.size();
    if (nativeCount == 0) return finishUnchanged(0, false, "skipped");
    if (options.allowCompletions && !anyPinned && options.completionFn &&
        !context.empty() && length >= 2 && length <= 6 && nativeCount < limit) {
      const auto extras = options.completionFn(limit - nativeCount, false);
      for (const auto &w : extras) {
        if (texts.size() >= limit) break;
        if (std::find(texts.begin(), texts.end(), w) == texts.end()) {
          texts.push_back(w);
        }
      }
    }
    if (texts.size() < 2) {
      return finishUnchanged(nativeCount, false, "skipped");
    }
    const auto modelStart = std::chrono::steady_clock::now();
    const auto scores = scoreFn(context, texts);
    const int64_t modelUs = elapsedUs(modelStart);
    if (scores.empty()) {
      return finishUnchanged(nativeCount, true, "timeout", modelUs);
    }
    if (scores.size() != texts.size()) {
      return finishUnchanged(nativeCount, true, "invalid", modelUs);
    }
    for (float s : scores) {
      if (!std::isfinite(s)) {
        return finishUnchanged(nativeCount, true, "invalid", modelUs);
      }
    }
    if (texts.size() > nativeCount) {
      const auto boundary =
          scores.begin() + static_cast<ptrdiff_t>(nativeCount);
      const auto best = std::max_element(boundary, scores.end());
      const float original = *std::max_element(scores.begin(), boundary);
      if (*best >= -6.5f && (*best - original) * static_cast<float>(length) > 2.0f) {
        return insertPromotedCompletion(
            texts[static_cast<size_t>(best - scores.begin())], modelUs,
            nativeCount);
      }
    }
    std::vector<size_t> order(nativeCount);
    for (size_t i = 0; i < nativeCount; ++i) order[i] = i;
    const bool hasContext = !context.empty();
    const size_t positions =
        hasContext ? std::min<size_t>(3, nativeCount - 1) : 1;
    bool changed = false;
    for (size_t pos = 0; pos < positions; ++pos) {
      size_t best = pos;
      float lead = hasContext ? 0.65f : 1.6f;
      const float penalty = (pos == 0 && hasContext) ? 0.25f : 0.35f;
      for (size_t i = pos + 1; i < nativeCount; ++i) {
        const size_t distance =
            (pos == 0 && length == 1) ? std::min<size_t>(i, 4) : (i - pos);
        const float gain = (scores[order[i]] - scores[order[pos]]) *
                               static_cast<float>(length) -
                           penalty * static_cast<float>(distance);
        if (gain > lead) {
          lead = gain;
          best = i;
        }
      }
      if (best == pos) continue;
      const size_t winner = order[best];
      for (size_t i = best; i > pos; --i) order[i] = order[i - 1];
      order[pos] = winner;
      changed = true;
      if (pos == 0) break;
    }
    if (!changed) {
      return finishUnchanged(nativeCount, true, "kept", modelUs);
    }
    return applySwaps(slots, order, candidates, evidences, modelUs);
  }

  // COORDINATED_V1 / COORDINATED_V2
  const bool tiered = (options.mode == RerankMode::CoordinatedV2);
  auto lookupFromMap = [&](const std::unordered_map<std::string, float> &table,
                           const CandidateEvidence &ev) -> float {
    if (table.empty()) return 0.0f;
    if (const auto it = table.find(ev.text); it != table.end()) {
      return std::isfinite(it->second) ? it->second : 0.0f;
    }
    const std::string simp = toSimplifiedIfLoaded(ev.text);
    if (const auto it = table.find(simp); it != table.end()) {
      return std::isfinite(it->second) ? it->second : 0.0f;
    }
    return 0.0f;
  };
  auto lookupAmbientBoost = [&](const CandidateEvidence &ev) -> float {
    return lookupFromMap(options.extraBoosts, ev);
  };
  auto lookupRegretBoost = [&](const CandidateEvidence &ev) -> float {
    return lookupFromMap(options.explicitRegretBoosts, ev);
  };
  auto lookupBoost = [&](const CandidateEvidence &ev) -> float {
    return lookupAmbientBoost(ev) + lookupRegretBoost(ev);
  };

  auto tryBoostOnlyReorder = [&]() -> bool {
    if (!tiered || trace.pinnedTop ||
        first.source == CandidateSource::QuickPhrase ||
        evidences.size() < 2) {
      return false;
    }
    // 残缺前缀（如双拼 3 键 uih、全拼残前缀 shih）严禁靠 boost 改写首位
    if (!first.coversWholeInput) {
      return false;
    }
    const bool hasContext = !context.empty();
    const bool hasRegret = !options.explicitRegretBoosts.empty();
    const bool allowAmbient = hasContext && !options.extraBoosts.empty();
    if (!hasRegret && !allowAmbient) {
      return false;
    }
    const size_t headLen = utf8Length(first.text);
    const bool canCrossReading = options.allowCrossReading && hasContext;
    const std::string firstReading =
        !normalizedReading.empty() ? normalizedReading
                                   : normalizeCandidateSpelling(first.spelling);
    std::vector<size_t> slots;
    const size_t scan = std::min<size_t>(12, evidences.size());
    for (size_t i = 0; i < scan; ++i) {
      const auto &ev = evidences[i];
      if (ev.userPinned) break;
      if (ev.source == CandidateSource::QuickPhrase) continue;
      if (!ev.coversWholeInput) continue;
      if (i > 0) {
        if (headLen > 0 && utf8Length(ev.text) != headLen) {
          continue;
        }
        if (!canCrossReading) {
          const std::string evReading = normalizeCandidateSpelling(ev.spelling);
          if (firstReading.empty() || evReading != firstReading) {
            continue;
          }
        }
      }
      slots.push_back(i);
    }
    if (slots.size() < 2) return false;

    size_t bestIdx = 0;
    // 1) 强显式退格纠偏（>= 1.5f）：允许在无上文或门控跳过时立即 1-shot 生效
    if (hasRegret) {
      const float topReg = lookupRegretBoost(evidences[slots[0]]);
      float bestRegDiff = ContextualRegret::kExplicitBackspaceSwapThreshold;
      for (size_t k = 1; k < slots.size(); ++k) {
        const auto &ev = evidences[slots[k]];
        if (ev.corrected && trace.trustedTop) continue;
        const float diff = lookupRegretBoost(ev) - topReg;
        if (diff >= bestRegDiff) {
          bestRegDiff = diff;
          bestIdx = k;
        }
      }
    }
    // 2) 环境主题/应用词增益（SessionTopicCache + AppWords）：严格限定在非空上文且同读音消歧内生效
    if (bestIdx == 0 && allowAmbient && !firstReading.empty()) {
      const float topB = lookupBoost(evidences[slots[0]]);
      const float topReg = lookupRegretBoost(evidences[slots[0]]);
      float bestDiff = 0.85f;
      for (size_t k = 1; k < slots.size(); ++k) {
        const auto &ev = evidences[slots[k]];
        if (ev.corrected && trace.trustedTop) continue;
        if (trace.trustedTop && !ev.trustedDictionaryHit) continue;
        if (normalizeCandidateSpelling(ev.spelling) != firstReading) continue;
        const float regDelta = lookupRegretBoost(ev) - topReg;
        if (headLen == 1 &&
            isBlockedRareSinglePolyphone(ev, ctxLastCharSimp, firstReading,
                                         regDelta, dict)) {
          continue;
        }
        const float diff = lookupBoost(ev) - topB;
        if (diff > bestDiff) {
          bestDiff = diff;
          bestIdx = k;
        }
      }
    }
    if (bestIdx == 0) return false;
    std::vector<size_t> order(slots.size());
    for (size_t i = 0; i < slots.size(); ++i) order[i] = i;
    const size_t winner = order[bestIdx];
    for (size_t i = bestIdx; i > 0; --i) order[i] = order[i - 1];
    order[0] = winner;
    trace = applySwaps(slots, order, candidates, evidences, 0);
    trace.modelCalled = false;
    trace.modelResult = "boost_reordered";
    return true;
  };

  CandidateGateOptions gateOpts;
  gateOpts.protectedWords = options.protectedWords;
  gateOpts.inVocab = options.inVocab;
  gateOpts.maxPool = kRerankerMaxPool;
  gateOpts.tieredMode = tiered;
  gateOpts.rawInput = options.rawInput;
  gateOpts.inputKind = options.inputKind;
  gateOpts.doublePinyinSchema = options.doublePinyinSchema;
  gateOpts.fuzzyIds = options.fuzzyIds;
  gateOpts.allowCrossReading = options.allowCrossReading;
  gateOpts.allowZeroContextNBest = options.allowZeroContextNBest;
  gateOpts.allowLatticeOverTrusted = options.allowLatticeOverTrusted;
  gateOpts.allowAbbreviation = options.allowAbbreviation;
  gateOpts.wordSet = dict;

  const auto decision =
      evaluateCandidateGateEx(evidences, context, expectedReading, gateOpts);
  trace.evidenceUs = elapsedUs(totalStart);
  const auto &slots = decision.eligibleIndices;
  if (!decision.shouldCallModel || slots.empty()) {
    if (tryBoostOnlyReorder()) return trace;
    return finishUnchanged(slots.size(), false, "skipped");
  }
  std::vector<std::string> texts;
  texts.reserve(slots.size() + kRerankerMaxCompletions);
  for (size_t idx : slots) {
    texts.push_back(toSimplifiedIfLoaded(evidences[idx].text));
  }
  size_t addedCompletions = 0;
  if (options.allowCompletions && decision.allowCompletions &&
      options.completionFn && length >= 2 && length <= 6 &&
      slots.size() < kRerankerMaxPool) {
    const size_t cap =
        std::min(kRerankerMaxCompletions, kRerankerMaxPool - slots.size());
    const auto extras =
        options.completionFn(cap, decision.collocationOnlyCompletions);
    for (const auto &w : extras) {
      if (addedCompletions >= cap) break;
      if (std::find(texts.begin(), texts.end(), w) != texts.end()) continue;
      if (!isEligibleCandidateText(w, options.protectedWords, options.inVocab)) {
        continue;
      }
      texts.push_back(w);
      ++addedCompletions;
    }
  }
  const size_t movableCount =
      (decision.lockTopSlot && !slots.empty()) ? (slots.size() - 1)
                                               : slots.size();
  if (texts.size() < 2 ||
      (decision.lockTopSlot && movableCount < 2 && addedCompletions == 0)) {
    if (tryBoostOnlyReorder()) return trace;
    return finishUnchanged(slots.size(), false, "skipped");
  }

  const auto modelStart = std::chrono::steady_clock::now();
  const auto scores = scoreFn(context, texts);
  const int64_t modelUs = elapsedUs(modelStart);
  if (scores.empty()) {
    if (tryBoostOnlyReorder()) return trace;
    return finishUnchanged(slots.size(), true, "timeout", modelUs);
  }
  if (scores.size() != texts.size()) {
    return finishUnchanged(slots.size(), true, "invalid", modelUs);
  }
  for (float s : scores) {
    if (!std::isfinite(s)) {
      return finishUnchanged(slots.size(), true, "invalid", modelUs);
    }
  }

  bool allowCompPromotion = false;
  if (addedCompletions > 0) {
    if (!decision.hasTrustedExactHit && !decision.lockTopSlot) {
      allowCompPromotion = true;
    } else if (tiered && decision.collocationOnlyCompletions &&
               !trace.pinnedTop &&
               first.source != CandidateSource::QuickPhrase) {
      allowCompPromotion = true;
    }
  }
  if (allowCompPromotion) {
    const auto boundary = scores.begin() + static_cast<ptrdiff_t>(slots.size());
    const auto best = std::max_element(boundary, scores.end());
    const float original = *std::max_element(scores.begin(), boundary);
    const float minBestScore =
        decision.collocationOnlyCompletions ? -5.5f : -6.5f;
    const float minDeltaGain =
        decision.collocationOnlyCompletions ? 2.8f : 2.0f;
    if (*best >= minBestScore &&
        (*best - original) * static_cast<float>(length) > minDeltaGain) {
      return insertPromotedCompletion(
          texts[static_cast<size_t>(best - scores.begin())], modelUs,
          slots.size());
    }
  }

  std::vector<size_t> order(slots.size());
  for (size_t i = 0; i < slots.size(); ++i) order[i] = i;
  // 若存在强显式退格纠偏信号（>= 1.5f）且首位非置顶/非保护短语，允许重排首位
  bool effectiveLockTop = decision.lockTopSlot;
  if (tiered && effectiveLockTop && !trace.pinnedTop &&
      first.source != CandidateSource::QuickPhrase &&
      options.protectedWords.count(first.text) == 0 &&
      !options.explicitRegretBoosts.empty()) {
    const float topReg = lookupRegretBoost(evidences[slots[0]]);
    for (size_t k = 1; k < slots.size(); ++k) {
      if (lookupRegretBoost(evidences[slots[k]]) - topReg >=
          ContextualRegret::kExplicitBackspaceSwapThreshold) {
        effectiveLockTop = false;
        break;
      }
    }
  }
  const size_t startPos = effectiveLockTop ? 1 : 0;
  const bool hasContext = !context.empty();
  const size_t contextLen = utf8Length(context);
  const bool zeroContextNBest =
      !hasContext && tiered && options.allowZeroContextNBest && length >= 4 &&
      !trace.trustedTop;
  const size_t maxPos =
      (hasContext || zeroContextNBest) ? std::min<size_t>(3, slots.size() - 1) : 1;
  bool changed = false;
  const bool topIsPolar =
      !evidences[slots[0]].corrected && evidences[slots[0]].coversWholeInput &&
      length >= 4 &&
      findPolarSpan(utf8Split(toSimplifiedIfLoaded(evidences[slots[0]].text)),
                    dict) >= 0;

  for (size_t pos = startPos; pos < maxPos; ++pos) {
    const auto &topEv = evidences[slots[order[pos]]];
    const std::string topReading = normalizeCandidateSpelling(topEv.spelling);
    const float topAmbient = lookupAmbientBoost(topEv);
    const float topRegret = lookupRegretBoost(topEv);
    size_t best = pos;
    float lead = 0.65f;
    if (!hasContext) {
      if (zeroContextNBest) {
        lead = (pos == 0) ? ((length >= 5) ? 0.85f : 1.15f) : 0.45f;
      } else {
        lead = tiered ? 1.8f : 1.6f;
      }
    } else if (tiered && pos == 0 && trace.trustedTop && contextLen == 1) {
      lead = 1.05f;
    }
    const float penalty = (pos == 0 && hasContext) ? 0.25f : 0.35f;
    for (size_t i = pos + 1; i < slots.size(); ++i) {
      const auto &candEv = evidences[slots[order[i]]];
      const float regretDelta = lookupRegretBoost(candEv) - topRegret;
      const bool isScoredEditChallenge =
          tiered && decision.crossReadingEnabled &&
          (candEv.corrected ||
           candEv.source == CandidateSource::KeyboardLattice) &&
          candEv.editCost > 0.0f;
      // 环境主题/应用词增益仅用于同读音上下文消歧，避免跨读音停用词不对称劫持（如 shih 下的 时候 vs 适合）
      const bool sameReading =
          !topReading.empty() &&
          normalizeCandidateSpelling(candEv.spelling) == topReading;
      const float ambientDelta =
          (hasContext && sameReading)
              ? (lookupAmbientBoost(candEv) - topAmbient)
              : 0.0f;
      const float boostDelta = regretDelta + ambientDelta;
      const float scoreDiff = scores[order[i]] - scores[order[pos]];

      // 单字罕见多音字伪友护栏：禁止字符级 ONNX LM 把非主读音多音字（哪@ne / 说@shui / 没@mo 等）提拔至首位
      if (pos == 0 && length == 1 &&
          isBlockedRareSinglePolyphone(candEv, ctxLastCharSimp,
                                       normalizedReading, regretDelta, dict)) {
        continue;
      }

      // 规则 5：无显式 editCost 的纠错候选在存在可信精确命中时禁止抢首位；
      // 4+ 字无纠错完整整句只有当整句纠错带来显著字均困惑度降幅（>= 0.48 nat/字）时才放行
      if (pos == 0 && candEv.corrected) {
        if (decision.hasTrustedExactHit && !isScoredEditChallenge) continue;
        if (!topEv.corrected && topEv.coversWholeInput && length >= 4 &&
            !candEv.trustedDictionaryHit && !isScoredEditChallenge) {
          if (topIsPolar || scoreDiff < 0.48f) continue;
        }
      }
      // 保护经结构精修/精确命中成形的 A不AB / A没AB / A不A得B 首位
      if (pos == 0 && topIsPolar &&
          !candEv.trustedDictionaryHit && !candEv.userLearned &&
          !candEv.userPinned &&
          regretDelta < ContextualRegret::kExplicitBackspaceSwapThreshold) {
        const auto candChars = utf8Split(toSimplifiedIfLoaded(candEv.text));
        if (findPolarSpan(candChars, dict) < 0) {
          continue;
        }
      }
      // 保护用户学习词：非学习候选不得把已前移到次选位的学习词或词典外自造首选顶下去
      if (topEv.userLearned && !candEv.userLearned &&
          regretDelta < ContextualRegret::kExplicitBackspaceSwapThreshold &&
          (pos > 0 || !topEv.trustedDictionaryHit)) {
        continue;
      }
      // v2 分级保护：可信词典首位严禁被非可信词典词（如组句碎片）抢占，
      // 除非满足 3+ 字高置信多词 RIME_LATTICE、显式 editCost 挑战或强显式退格纠偏
      const bool isLatticeOverTrusted =
          tiered && pos == 0 && trace.trustedTop &&
          !candEv.trustedDictionaryHit && decision.allowLatticeChallenge &&
          candEv.source == CandidateSource::RimeLattice && !candEv.corrected;
      if (tiered && pos == 0 && trace.trustedTop &&
          !candEv.trustedDictionaryHit && !isLatticeOverTrusted &&
          !isScoredEditChallenge &&
          regretDelta < ContextualRegret::kExplicitBackspaceSwapThreshold) {
        continue;
      }
      const size_t distance =
          (pos == 0 && length == 1) ? std::min<size_t>(i, 4) : (i - pos);
      const float editDelta =
          (candEv.editCost - topEv.editCost) * kEditCostPenalty;
      const float fuzzyDelta =
          (candEv.fuzzyMatched ? kFuzzyMatchPenalty : 0.0f) -
          (topEv.fuzzyMatched ? kFuzzyMatchPenalty : 0.0f);
      float gain = scoreDiff * static_cast<float>(length) -
                   penalty * static_cast<float>(distance) + boostDelta -
                   editDelta - fuzzyDelta;
      if (candEv.corrected && !topEv.corrected && candEv.editCost <= 0.0f) {
        gain -= (pos == 0 && topEv.coversWholeInput && length >= 4) ? 2.0f : 0.85f;
      }
      if (tiered && pos == 0 && trace.trustedTop &&
          candEv.trustedDictionaryHit) {
        if (topEv.dictionaryWeight > 0 && candEv.dictionaryWeight > 0) {
          const double logRatio = std::clamp(
              std::log((static_cast<double>(topEv.dictionaryWeight) + 10.0) /
                       (static_cast<double>(candEv.dictionaryWeight) + 10.0)),
              -1.5, 4.0);
          gain -= static_cast<float>(logRatio * 0.12);
        }
        const float baseLearnedAdj = (topEv.userLearned ? 0.35f : 0.0f) -
                                     (candEv.userLearned ? 0.25f : 0.0f);
        float countAdj = 0.0f;
        if (topEv.userLearnedCount > 0 || candEv.userLearnedCount > 0) {
          const double topCnt = static_cast<double>(
              topEv.userLearnedCount > 0 ? topEv.userLearnedCount
                                         : (topEv.userLearned ? 1 : 0));
          const double candCnt = static_cast<double>(
              candEv.userLearnedCount > 0 ? candEv.userLearnedCount
                                          : (candEv.userLearned ? 1 : 0));
          const double countLogRatio = std::clamp(
              std::log((topCnt + 1.0) / (candCnt + 1.0)), -2.0, 5.0);
          countAdj = static_cast<float>(countLogRatio * 0.25);
        }
        gain -= (baseLearnedAdj + countAdj);
      }
      float requiredLead = lead;
      if (isLatticeOverTrusted) {
        requiredLead = std::max(requiredLead, kLatticeOverTrustedMinGain);
      } else if (isScoredEditChallenge && pos == 0 &&
                 decision.hasTrustedExactHit) {
        requiredLead = std::max(requiredLead, kEditOverTrustedMinGain);
      }
      if (gain > requiredLead) {
        lead = gain;
        best = i;
      } else if (std::fabs(gain - lead) <= kTieEpsilon && best != pos &&
                 gain >= requiredLead) {
        if (isTiePreferred(candEv, evidences[slots[order[best]]])) {
          best = i;
        }
      }
    }
    if (best == pos) continue;
    const size_t winner = order[best];
    for (size_t i = best; i > pos; --i) order[i] = order[i - 1];
    order[pos] = winner;
    changed = true;
    if (pos == 0 && !zeroContextNBest) break;
  }

  // 在 applySwaps 移动表情之前先记录每条参与重排候选的得分，防止表情换位造成下标错位
  std::unordered_map<std::string, float> slotScoreByText;
  if (tiered && length >= 4 && slots.size() >= 2) {
    slotScoreByText.reserve(slots.size() * 2);
    for (size_t k = 0; k < slots.size(); ++k) {
      slotScoreByText.emplace(evidences[slots[k]].text, scores[k]);
    }
  }

  RerankTrace outTrace =
      changed ? applySwaps(slots, order, candidates, evidences, modelUs)
              : finishUnchanged(slots.size(), true, "kept", modelUs);

  // 清除候选栏前排不通顺的整句噪声
  if (tiered && length >= 4 && !slotScoreByText.empty()) {
    std::vector<size_t> activeSlots;
    activeSlots.reserve(slots.size());
    for (size_t i = 0; i < evidences.size() && activeSlots.size() < slots.size(); ++i) {
      if (isEmoji(evidences[i].text)) continue;
      if (slotScoreByText.find(evidences[i].text) != slotScoreByText.end()) {
        activeSlots.push_back(i);
      }
    }
    const size_t blockEnd = activeSlots.empty() ? 0 : activeSlots.back();
    bool hasShorterPrefix = false;
    if (activeSlots.size() >= 2 && blockEnd + 1 < evidences.size()) {
      for (size_t i = blockEnd + 1; i < evidences.size(); ++i) {
        if (!evidences[i].coversWholeInput && !isEmoji(evidences[i].text)) {
          hasShorterPrefix = true;
          break;
        }
      }
    }
    if (hasShorterPrefix) {
      const auto &topEv = evidences[activeSlots[0]];
      const auto topChars = utf8Split(toSimplifiedIfLoaded(topEv.text));
      const size_t topLen = topChars.size();
      const int finalTopPolarStart =
          (!topEv.corrected && topEv.coversWholeInput && topLen >= 4)
              ? findPolarSpan(topChars, dict)
              : -1;
      const bool finalTopIsPolar = finalTopPolarStart >= 0;
      const float topTotal =
          slotScoreByText[topEv.text] * static_cast<float>(topLen);
      std::vector<bool> demoteMask(evidences.size(), false);
      bool anyDemoted = false;
      for (size_t k = 1; k < activeSlots.size(); ++k) {
        const size_t idx = activeSlots[k];
        const auto &ev = evidences[idx];
        if (ev.trustedDictionaryHit || ev.userPinned || ev.userLearned ||
            ev.source == CandidateSource::QuickPhrase ||
            ev.source == CandidateSource::AssociationCompletion) {
          continue;
        }
        const auto candChars = utf8Split(toSimplifiedIfLoaded(ev.text));
        const size_t candLen = candChars.size();
        if (candLen == 0) continue;
        const float candTotal =
            slotScoreByText[ev.text] * static_cast<float>(candLen);
        const float gap = topTotal - candTotal;
        const float avgGap = gap / static_cast<float>(candLen);
        const bool implausible =
            (gap >= 3.5f && avgGap >= 0.45f) ||
            (gap >= 3.2f && avgGap >= 0.75f) ||
            gap >= 8.5f;
        const bool noisyCorr =
            !topEv.corrected && ev.corrected &&
            (finalTopIsPolar || gap >= -2.5f ||
             (-gap / static_cast<float>(candLen)) < 0.48f);
        const bool polarNoise =
            finalTopIsPolar && !ev.corrected &&
            isPolarNoiseSibling(topChars, finalTopPolarStart, candChars, dict);
        if (implausible || noisyCorr || polarNoise) {
          demoteMask[idx] = true;
          if (idx + 1 < evidences.size() && isEmoji(evidences[idx + 1].text)) {
            demoteMask[idx + 1] = true;
          }
          anyDemoted = true;
        }
      }
      if (anyDemoted) {
        Candidates keptCands;
        CandidateEvidenceList keptEvs;
        Candidates demotedCands;
        CandidateEvidenceList demotedEvs;
        keptCands.reserve(candidates.size());
        keptEvs.reserve(evidences.size());
        size_t prefixesAfterBlock = 0;
        bool inserted = false;
        for (size_t i = 0; i < candidates.size(); ++i) {
          if (demoteMask[i]) {
            demotedCands.push_back(std::move(candidates[i]));
            demotedEvs.push_back(std::move(evidences[i]));
            continue;
          }
          if (!inserted && i > blockEnd) {
            if (!evidences[i].coversWholeInput && !isEmoji(evidences[i].text)) {
              ++prefixesAfterBlock;
            }
          }
          keptCands.push_back(std::move(candidates[i]));
          keptEvs.push_back(std::move(evidences[i]));
          if (!inserted && prefixesAfterBlock >= 8) {
            const bool nextIsEmoji =
                (i + 1 < candidates.size() && !demoteMask[i + 1] &&
                 isEmoji(evidences[i + 1].text));
            if (!nextIsEmoji) {
              for (size_t d = 0; d < demotedCands.size(); ++d) {
                keptCands.push_back(std::move(demotedCands[d]));
                keptEvs.push_back(std::move(demotedEvs[d]));
              }
              demotedCands.clear();
              demotedEvs.clear();
              inserted = true;
            }
          }
        }
        if (!inserted) {
          for (size_t d = 0; d < demotedCands.size(); ++d) {
            keptCands.push_back(std::move(demotedCands[d]));
            keptEvs.push_back(std::move(demotedEvs[d]));
          }
        }
        candidates = std::move(keptCands);
        evidences = std::move(keptEvs);
        if (outTrace.modelResult == "kept") {
          outTrace.modelResult = "reordered";
        }
        outTrace.afterSources = countEvidenceSources(evidences);
        outTrace.totalUs = elapsedUs(totalStart);
      }
    }
  }
  return outTrace;
}

RerankTrace rerankCandidatesWithGate(
    Candidates &candidates,
    CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    RerankMode mode,
    const CandidateScoreFn &scoreFn,
    const std::unordered_set<std::string> &protectedWords,
    const std::function<bool(const std::string &)> &inVocab,
    const CandidateCompletionFn &completionFn,
    bool traditional,
    bool allowCrossReading,
    bool allowZeroContextNBest,
    const std::unordered_map<std::string, float> &extraBoosts,
    const std::unordered_map<std::string, float> &explicitRegretBoosts) {
  CandidateRerankOptions opts;
  opts.mode = mode;
  opts.protectedWords = protectedWords;
  opts.inVocab = inVocab;
  opts.completionFn = completionFn;
  opts.traditional = traditional;
  opts.allowCrossReading = allowCrossReading;
  opts.allowZeroContextNBest = allowZeroContextNBest;
  opts.extraBoosts = extraBoosts;
  opts.explicitRegretBoosts = explicitRegretBoosts;
  return rerankCandidatesWithGateEx(candidates, evidences, context,
                                    expectedReading, scoreFn, opts);
}

std::unordered_map<std::string, float> filterAmbientBoosts(
    const CandidateEvidenceList &evidences,
    const std::unordered_map<std::string, float> &rawBoosts,
    const std::string &context,
    bool completeInput,
    bool topIsStopWord) {
  std::unordered_map<std::string, float> out;
  if (rawBoosts.empty() || evidences.empty() || !completeInput) return out;
  const auto &first = evidences.front();
  if (!first.coversWholeInput || first.userPinned ||
      first.source == CandidateSource::QuickPhrase) {
    return out;
  }
  if (context.empty() && topIsStopWord) return out;
  const std::string topReading = normalizeCandidateSpelling(first.spelling);
  for (const auto &ev : evidences) {
    const auto it = rawBoosts.find(ev.text);
    if (it == rawBoosts.end() || it->second == 0.0f || !ev.coversWholeInput) {
      continue;
    }
    if (context.empty()) {
      const std::string candReading = normalizeCandidateSpelling(ev.spelling);
      if (topReading.empty() || candReading != topReading) continue;
    }
    out[ev.text] = it->second;
  }
  return out;
}

CandidateEvidenceList rerankWithRegret(
    const ContextualRegret &regret,
    const CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &code,
    bool completeInput,
    int64_t nowSec) {
  if (!completeInput || evidences.size() < 2) return evidences;
  const auto &first = evidences.front();
  if (!first.coversWholeInput || first.userPinned ||
      first.source == CandidateSource::QuickPhrase) {
    return evidences;
  }
  std::vector<std::string> words;
  words.reserve(evidences.size());
  std::unordered_map<std::string, const CandidateEvidence *> evByText;
  evByText.reserve(evidences.size() * 2);
  for (const auto &ev : evidences) {
    words.push_back(ev.text);
    evByText.emplace(ev.text, &ev);
  }
  const std::string topReading = normalizeCandidateSpelling(first.spelling);
  const auto reordered = regret.rerank(
      context, code, words, nowSec,
      [&](const std::string &w) {
        const auto it = evByText.find(w);
        if (it == evByText.end()) return false;
        const auto *ev = it->second;
        return ev->coversWholeInput && !ev->userPinned &&
               ev->source != CandidateSource::QuickPhrase;
      },
      [&](const std::string &, const std::string &challenger, double spread) {
        const auto it = evByText.find(challenger);
        const bool sameReading =
            !topReading.empty() && it != evByText.end() &&
            normalizeCandidateSpelling(it->second->spelling) == topReading;
        return sameReading ||
               spread >= ContextualRegret::kExplicitBackspaceSwapThreshold;
      });
  if (reordered == words) return evidences;
  CandidateEvidenceList out;
  out.reserve(reordered.size());
  for (const auto &w : reordered) {
    const auto it = evByText.find(w);
    if (it != evByText.end()) out.push_back(*it->second);
  }
  return out;
}

}  // namespace zg
