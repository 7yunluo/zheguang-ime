// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/sentence_guess_scorer.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <limits>
#include <set>
#include <utility>

#include "core/correction.h"
#include "core/han_variant.h"
#include "core/syllable.h"
#include "core/text.h"
#include "core/wordset.h"

namespace zg {
namespace {

constexpr double kMinLmGain = 1.5;
constexpr double kKeyCostWeight = 1.5;
constexpr double kShortAcceptThreshold = 2.8;
constexpr double kShortMinAltProb = 0.25;
constexpr double kShortMaxKeyCost = 1.4;
constexpr double kLongAcceptThreshold = 2.0;
constexpr double kLongMinAltProb = 0.05;
constexpr double kLongMaxKeyCost = 2.0;
constexpr double kMaskMinLmGain = 2.5;
constexpr double kMaskKeyCostWeight = 1.6;
constexpr double kMaskAcceptThreshold = 2.8;
constexpr double kMaskMinAltProb = 0.06;
constexpr double kMaskMaxKeyCost = 1.5;
constexpr double kSuspiciousOrigProbThreshold = 0.62;
constexpr double kLexFormWordBonus = 0.6;
constexpr double kLexBreakWordPenaltyPass1 = -1.2;
constexpr double kLexBreakWordPenaltyMask = -1.5;
constexpr double kSpanMinCharGain = 2.0;
constexpr double kSpanMinCharProb = 0.004;
constexpr double kSpanMaxCharCost = 1.2;
constexpr double kSpanMaxPairCost = 1.25;
constexpr double kSpanCostWeight = 2.4;
constexpr double kSpanOrigWordPenalty = 1.5;
constexpr double kSpanDualAcceptThreshold = 6.5;
constexpr double kSpanSingleAcceptThreshold = 3.5;
constexpr double kUnrelatedKeyCost = 4.5;

std::pair<std::string, std::string> splitInitialFinal(const std::string &syl) {
  const std::string init = syllableInitial(syl);
  if (init.empty() || init.size() >= syl.size()) {
    return {"", syl};
  }
  return {init, syl.substr(init.size())};
}

bool isFuzzyInitialPair(const std::string &a, const std::string &b) {
  return (a == "z" && b == "zh") || (a == "zh" && b == "z") ||
         (a == "c" && b == "ch") || (a == "ch" && b == "c") ||
         (a == "s" && b == "sh") || (a == "sh" && b == "s") ||
         (a == "l" && b == "n") || (a == "n" && b == "l") ||
         (a == "f" && b == "h") || (a == "h" && b == "f") ||
         (a == "r" && b == "l") || (a == "l" && b == "r");
}

bool isFuzzyFinalPair(const std::string &a, const std::string &b) {
  return (a == "an" && b == "ang") || (a == "ang" && b == "an") ||
         (a == "en" && b == "eng") || (a == "eng" && b == "en") ||
         (a == "in" && b == "ing") || (a == "ing" && b == "in") ||
         (a == "ian" && b == "iang") || (a == "iang" && b == "ian") ||
         (a == "uan" && b == "uang") || (a == "uang" && b == "uan");
}

bool isFuzzyPair(const std::string &a, const std::string &b) {
  const auto [ia, fa] = splitInitialFinal(a);
  const auto [ib, fb] = splitInitialFinal(b);
  if (ia == ib && isFuzzyFinalPair(fa, fb)) return true;
  if (fa == fb && isFuzzyInitialPair(ia, ib)) return true;
  if (isFuzzyInitialPair(ia, ib) && isFuzzyFinalPair(fa, fb)) return true;
  return false;
}

int damerauDistance(const std::string &a, const std::string &b) {
  const size_t m = a.size();
  const size_t n = b.size();
  std::vector<std::vector<int>> dp(m + 1, std::vector<int>(n + 1, 0));
  for (size_t i = 0; i <= m; ++i) dp[i][0] = static_cast<int>(i);
  for (size_t j = 0; j <= n; ++j) dp[0][j] = static_cast<int>(j);
  for (size_t i = 1; i <= m; ++i) {
    for (size_t j = 1; j <= n; ++j) {
      const int cost = (a[i - 1] == b[j - 1]) ? 0 : 1;
      int best = std::min({dp[i - 1][j] + 1, dp[i][j - 1] + 1,
                           dp[i - 1][j - 1] + cost});
      if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
        best = std::min(best, dp[i - 2][j - 2] + 1);
      }
      dp[i][j] = best;
    }
  }
  return dp[m][n];
}

double fullPinyinEditCost(const std::string &a, const std::string &b) {
  if (a == b) return 0.0;
  const int lenDiff =
      std::abs(static_cast<int>(a.size()) - static_cast<int>(b.size()));
  if (lenDiff > 2) return kUnrelatedKeyCost;

  if (a.size() == b.size()) {
    size_t diff1 = 0;
    size_t diff2 = 0;
    int diffs = 0;
    for (size_t i = 0; i < a.size(); ++i) {
      if (a[i] != b[i]) {
        ++diffs;
        if (diffs == 1) diff1 = i;
        else if (diffs == 2) diff2 = i;
        else break;
      }
    }
    if (diffs == 1) {
      return isNeighborLetter(a[diff1], b[diff1]) ? 0.70 : 1.35;
    }
    if (diffs == 2 && diff2 == diff1 + 1 && a[diff1] == b[diff2] &&
        a[diff2] == b[diff1]) {
      return 0.75;
    }
  }

  if (lenDiff == 1) {
    const std::string &shorter = a.size() < b.size() ? a : b;
    const std::string &longer = a.size() < b.size() ? b : a;
    size_t i = 0;
    size_t j = 0;
    int skipped = 0;
    while (i < shorter.size() && j < longer.size()) {
      if (shorter[i] == longer[j]) {
        ++i;
        ++j;
      } else {
        ++skipped;
        if (skipped > 1) break;
        ++j;
      }
    }
    if (skipped <= 1) return 0.85;
  }

  if (!a.empty() && !b.empty() && a[0] == b[0]) {
    if (damerauDistance(a, b) == 2) return 1.95;
  }
  return kUnrelatedKeyCost;
}

double doublePinyinCodeCost(const std::string &a, const std::string &b) {
  if (a == b) return 0.0;
  if (a.size() != 2 || b.size() != 2) return kUnrelatedKeyCost;
  if (a[0] == b[1] && a[1] == b[0]) return 0.75;
  if (a[0] == b[0]) {
    return isNeighborLetter(a[1], b[1]) ? 0.55 : 2.6;
  }
  if (a[1] == b[1]) {
    return isNeighborLetter(a[0], b[0]) ? 0.55 : 2.6;
  }
  return kUnrelatedKeyCost;
}

std::vector<std::string> parseAlignedSyllables(const std::string &reading,
                                               int expectedHan) {
  if (reading.empty() || expectedHan <= 0) return {};
  std::vector<std::string> parts;
  std::string cur;
  auto flush = [&] {
    if (!cur.empty()) {
      const std::string clean = canonicalFullPinyin(asciiLetters(cur));
      if (!clean.empty()) parts.push_back(clean);
      cur.clear();
    }
  };
  for (char ch : reading) {
    if (ch == ' ' || ch == '\'' || ch == '\t') {
      flush();
    } else {
      cur.push_back(ch);
    }
  }
  flush();
  if (static_cast<int>(parts.size()) != expectedHan) {
    return {};
  }
  return parts;
}

bool isSentenceStop(const std::string &ch) {
  return ch == "。" || ch == "！" || ch == "？" || ch == "；" || ch == "\n" ||
         ch == "\r" || ch == "." || ch == "!" || ch == "?" || ch == ";";
}

bool hasDictionaryBackend(const WordExistsFn &wordExistsFn) {
  return static_cast<bool>(wordExistsFn) || WordSet::instance().loaded();
}

bool queryWordExists(const std::string &word, const WordExistsFn &wordExistsFn) {
  if (wordExistsFn) return wordExistsFn(word);
  if (WordSet::instance().loaded()) return WordSet::instance().contains(word);
  return false;
}

bool formsKnownWordAt(const std::vector<std::string> &chars, size_t idx,
                      const std::string &replacement,
                      const WordExistsFn &wordExistsFn) {
  if (!hasDictionaryBackend(wordExistsFn)) return false;
  const size_t n = chars.size();
  const size_t minStart = (idx >= 3) ? (idx - 3) : 0;
  for (size_t start = minStart; start <= idx; ++start) {
    for (size_t len = 2; len <= 4 && start + len <= n; ++len) {
      if (start + len <= idx) continue;
      std::string sub;
      for (size_t k = start; k < start + len; ++k) {
        sub += (k == idx) ? replacement : chars[k];
      }
      if (queryWordExists(sub, wordExistsFn)) return true;
    }
  }
  return false;
}

}  // namespace

CharReadings &CharReadings::instance() {
  static CharReadings inst;
  return inst;
}

bool CharReadings::loadFromDictBuffer(std::string_view data) {
  if (loaded_) return true;
  if (data.empty()) return false;
  table_.clear();
  syllableToChars_.clear();
  wordsBySyllables_.clear();
  table_.reserve(16384);
  std::unordered_map<std::string, std::vector<std::pair<uint64_t, std::string>>>
      sylWeighted;
  sylWeighted.reserve(512);
  std::unordered_map<std::string, std::vector<GuessSyllableWord>> wordWeighted;
  wordWeighted.reserve(65536);

  size_t pos = 0;
  const size_t n = data.size();
  std::string sylKeyBuf;
  sylKeyBuf.reserve(48);
  while (pos < n) {
    size_t end = data.find('\n', pos);
    if (end == std::string_view::npos) end = n;
    std::string_view line = data.substr(pos, end - pos);
    pos = end + 1;
    if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
    if (line.empty() || line[0] == '#') continue;
    const size_t tab1 = line.find('\t');
    if (tab1 == std::string_view::npos || tab1 == 0 || tab1 > 16) continue;
    const std::string word(line.substr(0, tab1));
    const size_t charLen = utf8Length(word);
    if (charLen < 1 || charLen > 4) continue;
    const size_t tab2 = line.find('\t', tab1 + 1);
    const std::string_view col1 =
        (tab2 == std::string_view::npos)
            ? line.substr(tab1 + 1)
            : line.substr(tab1 + 1, tab2 - tab1 - 1);
    if (col1.empty()) continue;
    uint64_t weight = 0;
    if (tab2 != std::string_view::npos) {
      for (size_t k = tab2 + 1; k < line.size(); ++k) {
        const char c = line[k];
        if (c >= '0' && c <= '9') {
          weight = weight * 10u + static_cast<uint64_t>(c - '0');
        } else if (c == '\t' || c == ' ') {
          break;
        }
      }
    }

    if (charLen == 1) {
      if (col1.find(' ') != std::string_view::npos) continue;
      const uint32_t cp = utf8Codepoint(word);
      if (!isCommonHanCodepoint(cp)) continue;
      const std::string syl = canonicalFullPinyin(asciiLetters(std::string(col1)));
      if (syl.empty()) continue;
      auto &list = table_[cp];
      if (std::find(list.begin(), list.end(), syl) == list.end()) {
        list.push_back(syl);
      }
      sylWeighted[syl].emplace_back(weight, word);
    } else if (charLen == 2 || (charLen == 3 && weight >= 200) || weight >= 300) {
      // 仅索引纯常用汉字的 2 字词及高频 3~4 字词，兼顾加载速度与内存占用
      bool allHan = true;
      for (const auto &ch : utf8Split(word)) {
        if (!isCommonHanCodepoint(utf8Codepoint(ch))) {
          allHan = false;
          break;
        }
      }
      if (!allHan) continue;
      sylKeyBuf.clear();
      size_t sylCnt = 0;
      size_t sp = 0;
      bool badSyl = false;
      while (sp < col1.size()) {
        while (sp < col1.size() && col1[sp] == ' ') ++sp;
        if (sp >= col1.size()) break;
        size_t ep = col1.find(' ', sp);
        if (ep == std::string_view::npos) ep = col1.size();
        const std::string c = canonicalFullPinyin(
            asciiLetters(std::string(col1.substr(sp, ep - sp))));
        sp = ep;
        if (c.empty()) {
          badSyl = true;
          break;
        }
        if (!sylKeyBuf.empty()) sylKeyBuf.push_back(' ');
        sylKeyBuf += c;
        ++sylCnt;
      }
      if (badSyl || sylCnt != charLen) continue;
      wordWeighted[sylKeyBuf].push_back({word, weight});
    }
  }
  for (auto &kv : sylWeighted) {
    auto &vec = kv.second;
    std::stable_sort(vec.begin(), vec.end(),
                     [](const auto &a, const auto &b) { return a.first > b.first; });
    auto &dest = syllableToChars_[kv.first];
    dest.reserve(std::min<size_t>(vec.size(), 32));
    for (const auto &item : vec) {
      if (std::find(dest.begin(), dest.end(), item.second) == dest.end()) {
        dest.push_back(item.second);
        if (dest.size() >= 32) break;
      }
    }
  }
  wordsBySyllables_.reserve(wordWeighted.size());
  for (auto &kv : wordWeighted) {
    auto &vec = kv.second;
    std::stable_sort(vec.begin(), vec.end(),
                     [](const GuessSyllableWord &a, const GuessSyllableWord &b) {
                       return a.weight > b.weight;
                     });
    const size_t cap = (kv.first.find(' ') == kv.first.rfind(' ')) ? 10 : 4;
    auto &dest = wordsBySyllables_[kv.first];
    dest.reserve(std::min<size_t>(vec.size(), cap));
    for (auto &item : vec) {
      bool dup = false;
      for (const auto &d : dest) {
        if (d.word == item.word) {
          dup = true;
          break;
        }
      }
      if (!dup) {
        dest.push_back(std::move(item));
        if (dest.size() >= cap) break;
      }
    }
  }
  loaded_ = !table_.empty();
  return loaded_;
}

std::vector<std::string> CharReadings::readingsOf(uint32_t codepoint) const {
  const auto it = table_.find(codepoint);
  if (it == table_.end()) return {};
  return it->second;
}

std::vector<std::string> CharReadings::topCharsForSyllable(
    const std::string &syllable, size_t maxCount) const {
  const auto it = syllableToChars_.find(syllable);
  if (it == syllableToChars_.end()) return {};
  if (it->second.size() <= maxCount) return it->second;
  return std::vector<std::string>(it->second.begin(),
                                  it->second.begin() + static_cast<ptrdiff_t>(maxCount));
}

std::vector<GuessSyllableWord> CharReadings::wordsForSyllables(
    const std::string &sylKey, size_t maxCount) const {
  const auto it = wordsBySyllables_.find(sylKey);
  if (it == wordsBySyllables_.end()) return {};
  if (it->second.size() <= maxCount) return it->second;
  return std::vector<GuessSyllableWord>(
      it->second.begin(),
      it->second.begin() + static_cast<ptrdiff_t>(maxCount));
}

bool shouldTriggerSentenceGuess(const std::string &rawInput,
                                const std::string &candidate,
                                bool doublePinyin) {
  if (rawInput.empty() || candidate.empty()) return false;
  const std::vector<std::string> chars = utf8Split(candidate);
  if (static_cast<int>(chars.size()) > kGuessMaxCandidateChars) return false;
  int han = 0;
  for (const auto &ch : chars) {
    if (isCommonHanCodepoint(utf8Codepoint(ch))) ++han;
  }
  if (han < kGuessMinSyllables) return false;
  if (doublePinyin) {
    int count = 0;
    for (char c : rawInput) {
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == ';') {
        ++count;
      }
    }
    return count >= kGuessMinSyllables * 2;
  }
  int letters = 0;
  for (char c : rawInput) {
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) ++letters;
  }
  return letters >= 2;
}

std::string extractTrailingGuessContext(const std::string &preceding,
                                        int maxChars) {
  if (preceding.empty() || maxChars <= 0) return {};
  const std::vector<std::string> chars = utf8Split(preceding);
  size_t start = chars.size();
  int kept = 0;
  while (start > 0 && kept < maxChars) {
    if (isSentenceStop(chars[start - 1])) break;
    --start;
    ++kept;
  }
  std::string slice;
  for (size_t i = start; i < chars.size(); ++i) slice += chars[i];
  slice = trim(slice);
  if (slice.empty()) return {};
  return HanVariant::instance().loaded()
             ? HanVariant::instance().toSimplified(slice)
             : slice;
}

EncodedGuessInput encodeSentenceGuessInput(
    const BertVocab &vocab, const std::string &candidate,
    const std::string &precedingContext, bool appendTrailingPeriod) {
  EncodedGuessInput out;
  out.simplifiedCandidate =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(candidate)
          : candidate;
  out.simplifiedChars = utf8Split(out.simplifiedCandidate);
  const std::string context = extractTrailingGuessContext(precedingContext);
  const std::vector<std::string> ctxChars = utf8Split(context);
  const bool needPeriod =
      appendTrailingPeriod && vocab.periodId() >= 0 &&
      !out.simplifiedChars.empty() && !isSentenceStop(out.simplifiedChars.back());

  const size_t seqLen =
      1 + ctxChars.size() + out.simplifiedChars.size() + (needPeriod ? 1 : 0) + 1;
  out.inputIds.reserve(seqLen);
  out.attentionMask.assign(seqLen, 1);
  out.tokenTypeIds.assign(seqLen, 0);

  out.inputIds.push_back(vocab.clsId());
  for (const auto &ch : ctxChars) {
    out.inputIds.push_back(vocab.idOfChar(ch));
  }
  out.candidateOffset = out.inputIds.size();
  for (const auto &ch : out.simplifiedChars) {
    out.inputIds.push_back(vocab.idOfChar(ch));
  }
  if (needPeriod) {
    out.inputIds.push_back(vocab.periodId());
  }
  out.inputIds.push_back(vocab.sepId());
  return out;
}

GuessPositionLogits extractGuessPositionTopK(const float *logitsRow,
                                             size_t vocabDim,
                                             int32_t origTokenId,
                                             const BertVocab &vocab, int topK,
                                             float minExtraGain) {
  (void)minExtraGain;
  GuessPositionLogits out;
  const size_t n = std::min(vocabDim, vocab.size());
  if (logitsRow == nullptr || n == 0) {
    return out;
  }
  const auto &hanMask = vocab.singleHanMask();
  float maxAll = -std::numeric_limits<float>::infinity();
  size_t argmaxAll = 0;
  float maxHan = -std::numeric_limits<float>::infinity();
  for (size_t i = 0; i < n; ++i) {
    const float v = logitsRow[i];
    if (v > maxAll) {
      maxAll = v;
      argmaxAll = i;
    }
    if (hanMask[i] && v > maxHan) {
      maxHan = v;
    }
  }
  out.collapsedNonHan = !hanMask[argmaxAll];
  if (!std::isfinite(maxHan)) {
    return out;
  }

  // 全局单汉字子词表精确 log-softmax，同时用 maxHan - 12.0f 过滤出高概率汉字再 partial_sort，
  // 杜绝早先按词表下标截断 96 条导致靠后汉字（如「天」「气」）被丢弃的问题。
  const size_t maxKeep = static_cast<size_t>(std::max(64, std::clamp(topK, 1, 64)));
  const float keepFloor = maxHan - 12.0f;
  double sumHan = 0.0;
  std::vector<std::pair<float, size_t>> scored;
  scored.reserve(256);
  for (size_t i = 0; i < n; ++i) {
    if (!hanMask[i]) continue;
    const float v = logitsRow[i];
    sumHan += std::exp(static_cast<double>(v - maxHan));
    if (v >= keepFloor) {
      scored.emplace_back(v, i);
    }
  }
  if (scored.size() < std::min<size_t>(maxKeep, static_cast<size_t>(std::clamp(topK, 1, 64)))) {
    scored.clear();
    for (size_t i = 0; i < n; ++i) {
      if (hanMask[i]) {
        scored.emplace_back(logitsRow[i], i);
      }
    }
  }

  const float logZHan =
      static_cast<float>(static_cast<double>(maxHan) + std::log(sumHan));
  const bool validOrig =
      origTokenId >= 0 && static_cast<size_t>(origTokenId) < n;
  const float origRaw = validOrig ? logitsRow[origTokenId] : (maxHan - 20.0f);
  out.origLogProb = validOrig ? (origRaw - logZHan) : -20.0f;

  const size_t keep = std::min(maxKeep, scored.size());
  if (keep < scored.size()) {
    std::partial_sort(scored.begin(),
                      scored.begin() + static_cast<ptrdiff_t>(keep),
                      scored.end(),
                      [](const auto &a, const auto &b) { return a.first > b.first; });
    scored.resize(keep);
  } else {
    std::sort(scored.begin(), scored.end(),
              [](const auto &a, const auto &b) { return a.first > b.first; });
  }

  const auto &tokens = vocab.idToToken();
  out.topK.reserve(scored.size());
  for (const auto &item : scored) {
    out.topK.push_back({tokens[item.second], item.first - logZHan});
  }
  return out;
}

std::vector<bool> computeGuessProtectedMask(
    const std::vector<std::string> &simplifiedChars,
    const std::set<std::string> &protectedWords,
    const WordExistsFn &wordExistsFn) {
  const size_t n = simplifiedChars.size();
  std::vector<bool> prot(n, false);
  const bool hasDict = hasDictionaryBackend(wordExistsFn);
  if (n == 0 || (!hasDict && protectedWords.empty())) {
    return prot;
  }
  for (size_t i = 0; i < n; ++i) {
    std::string sub;
    for (size_t len = 1; len <= 8 && i + len <= n; ++len) {
      sub += simplifiedChars[i + len - 1];
      const bool hitUser = (len >= 2) && (protectedWords.count(sub) > 0);
      bool hitDict = false;
      if (len >= 4) {
        hitDict = hasDict && queryWordExists(sub, wordExistsFn);
      } else if (len == 3 && hasDict) {
        if (wordExistsFn) {
          hitDict = wordExistsFn(sub);
        } else if (WordSet::instance().loaded()) {
          // 「向来 + 是」「我想 + 在」这类常用双字词接高频单字的临时组合
          // 允许重新切分，避免跨词搭配被当作三字专名锁死。
          const auto &dict = WordSet::instance();
          const int weight = dict.weightOf(sub);
          const bool looseEnding = weight < 1000 &&
              dict.weightOf(simplifiedChars[i] + simplifiedChars[i + 1]) >= 1000 &&
              dict.weightOf(simplifiedChars[i + 2]) >= 100000;
          hitDict = weight >= 300 && !looseEnding;
        }
      }
      if (hitUser || hitDict) {
        for (size_t k = i; k < i + len; ++k) {
          prot[k] = true;
        }
      }
    }
  }
  return prot;
}

std::vector<size_t> selectSuspiciousGuessPositions(
    const std::vector<std::string> &simplifiedChars,
    const std::vector<GuessPositionLogits> &pass1Positions,
    size_t maxPositions,
    const std::vector<bool> &protectedMask) {
  std::vector<std::pair<double, size_t>> ranked;
  const size_t n = std::min(simplifiedChars.size(), pass1Positions.size());
  const bool useMask = (protectedMask.size() == n);
  for (size_t i = 0; i < n; ++i) {
    if (useMask && protectedMask[i]) continue;
    if (!isCommonHanCodepoint(utf8Codepoint(simplifiedChars[i]))) continue;
    const auto &pos = pass1Positions[i];
    const double origProb = std::exp(static_cast<double>(pos.origLogProb));
    const bool notTop = !pos.topK.empty() && pos.topK.front().ch != simplifiedChars[i];
    if (pos.collapsedNonHan || notTop || origProb < kSuspiciousOrigProbThreshold) {
      ranked.emplace_back(pos.collapsedNonHan ? -1.0 : origProb, i);
    }
  }
  std::sort(ranked.begin(), ranked.end(),
            [](const auto &a, const auto &b) { return a.first < b.first; });
  if (ranked.size() > maxPositions) {
    ranked.resize(maxPositions);
  }
  std::vector<size_t> indices;
  indices.reserve(ranked.size());
  for (const auto &item : ranked) {
    indices.push_back(item.second);
  }
  return indices;
}

std::vector<size_t> selectSuspiciousGuessSpans(
    const std::vector<std::string> &simplifiedChars,
    const std::vector<size_t> &suspicious,
    const std::vector<bool> &protectedMask,
    size_t maxSpans) {
  std::vector<size_t> spans;
  const size_t n = simplifiedChars.size();
  if (n < 3 || suspicious.empty() || maxSpans == 0) return spans;
  const bool useMask = (protectedMask.size() == n);
  auto validPair = [&](size_t i) -> bool {
    if (i + 1 >= n) return false;
    if (useMask && (protectedMask[i] || protectedMask[i + 1])) return false;
    return isCommonHanCodepoint(utf8Codepoint(simplifiedChars[i])) &&
           isCommonHanCodepoint(utf8Codepoint(simplifiedChars[i + 1]));
  };
  auto isSusp = [&](size_t idx) -> bool {
    return std::find(suspicious.begin(), suspicious.end(), idx) != suspicious.end();
  };
  for (size_t i = 0; i + 1 < n && spans.size() < maxSpans; ++i) {
    if (validPair(i) && isSusp(i) && isSusp(i + 1)) {
      spans.push_back(i);
    }
  }
  if (spans.empty()) {
    const size_t s0 = suspicious.front();
    if (validPair(s0) && spans.size() < maxSpans) {
      spans.push_back(s0);
    }
    if (s0 > 0 && validPair(s0 - 1) && spans.size() < maxSpans) {
      spans.push_back(s0 - 1);
    }
  }
  return spans;
}

double guessSyllablePairCost(const std::string &src, const std::string &alt,
                             bool doublePinyin, const std::string &schemaId) {
  if (src == alt) return 0.0;
  double best = kUnrelatedKeyCost;
  if (isFuzzyPair(src, alt)) {
    best = std::min(best, 0.35);
  }
  if (!doublePinyin) {
    best = std::min(best, fullPinyinEditCost(src, alt));
    return best;
  }
  // 双拼模式严格按双拼键位邻近度计分，防止全拼的跨键替换（如 qi↔di、tiao↔jiao）误穿透；
  // 仅对同声母单字母漏键（如 hua↔huai）保留中等容错代价。
  const std::string effectiveSchema =
      schemaId.empty() ? std::string("zheguang_flypy") : schemaId;
  const std::string dpSrc = encodeDoublePinyin(src, effectiveSchema);
  const std::string dpAlt = encodeDoublePinyin(alt, effectiveSchema);
  best = std::min(best, doublePinyinCodeCost(dpSrc, dpAlt));
  if (syllableInitial(src) == syllableInitial(alt) &&
      fullPinyinEditCost(src, alt) <= 0.90) {
    best = std::min(best, 1.15);
  }
  return best;
}

double guessKeystrokeCost(const std::string &typedSyl,
                          const std::vector<std::string> &origReadings,
                          const std::vector<std::string> &altReadings,
                          bool doublePinyin, const std::string &schemaId) {
  if (altReadings.empty()) return kUnrelatedKeyCost;
  double best = kUnrelatedKeyCost;
  // 已对齐的实际读音优先，多音字的其他读音不能把远键改写算成同音。
  const auto consider = [&](const std::string &src) {
    for (const auto &alt : altReadings) {
      best = std::min(best, guessSyllablePairCost(src, alt, doublePinyin, schemaId));
    }
  };
  if (!typedSyl.empty()) {
    consider(typedSyl);
  } else {
    for (const auto &src : origReadings) {
      if (!src.empty()) consider(src);
    }
  }
  return best;
}

std::optional<SentenceGuessResult> scoreSentenceGuess(
    const SentenceGuessRequest &request,
    const std::vector<GuessPositionLogits> &positions,
    const ReadingsProviderFn &readingsFn,
    bool maskPass,
    const WordExistsFn &wordExistsFn) {
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  if (request.protectedWords.count(simplified) > 0 ||
      request.protectedWords.count(request.candidate) > 0) {
    return std::nullopt;
  }
  std::vector<std::string> chars = utf8Split(simplified);
  if (chars.size() != positions.size()) {
    return std::nullopt;
  }
  int han = 0;
  for (const auto &ch : chars) {
    if (isCommonHanCodepoint(utf8Codepoint(ch))) ++han;
  }
  if (han < kGuessMinSyllables || han > kGuessMaxCandidateChars) {
    return std::nullopt;
  }

  const std::vector<bool> protectedMask =
      computeGuessProtectedMask(chars, request.protectedWords, wordExistsFn);
  const auto lookupReadings = [&](uint32_t cp) -> std::vector<std::string> {
    if (readingsFn) return readingsFn(cp);
    return CharReadings::instance().readingsOf(cp);
  };

  const std::vector<std::string> aligned =
      parseAlignedSyllables(request.reading, han);
  const bool isShort = (han == 2);
  const double minLmGain = maskPass ? kMaskMinLmGain : kMinLmGain;
  const double keyWeight = maskPass ? kMaskKeyCostWeight : kKeyCostWeight;
  const double acceptThreshold =
      maskPass ? kMaskAcceptThreshold
               : (isShort ? kShortAcceptThreshold : kLongAcceptThreshold);
  const double minAltProb =
      maskPass ? kMaskMinAltProb
               : (isShort ? kShortMinAltProb : kLongMinAltProb);
  const double maxKeyCost =
      maskPass ? kMaskMaxKeyCost
               : (isShort ? kShortMaxKeyCost : kLongMaxKeyCost);
  const double breakPenalty =
      maskPass ? kLexBreakWordPenaltyMask : kLexBreakWordPenaltyPass1;

  struct Edit {
    size_t index;
    std::string replacement;
    double jointScore;
  };
  std::vector<Edit> edits;
  size_t hanCursor = 0;
  for (size_t i = 0; i < chars.size(); ++i) {
    const uint32_t origCp = utf8Codepoint(chars[i]);
    if (!isCommonHanCodepoint(origCp)) continue;
    const std::string typedSyl =
        hanCursor < aligned.size() ? aligned[hanCursor] : std::string();
    ++hanCursor;
    if (protectedMask[i]) continue;

    const auto &pos = positions[i];
    if (pos.topK.empty()) continue;
    const std::vector<std::string> origReadings = lookupReadings(origCp);
    const bool origInWord = formsKnownWordAt(chars, i, chars[i], wordExistsFn);
    std::string bestChar;
    double bestJoint = -std::numeric_limits<double>::infinity();

    for (const auto &choice : pos.topK) {
      if (choice.ch == chars[i]) continue;
      const uint32_t altCp = utf8Codepoint(choice.ch);
      if (!isCommonHanCodepoint(altCp)) continue;
      const double lmGain =
          static_cast<double>(choice.logProb - pos.origLogProb);
      if (lmGain < minLmGain) continue;
      const double altProb = std::exp(static_cast<double>(choice.logProb));
      if (altProb < minAltProb) continue;

      const std::vector<std::string> altReadings = lookupReadings(altCp);
      const double cost = guessKeystrokeCost(
          typedSyl, origReadings, altReadings, request.doublePinyin,
          request.schema);
      if (cost > maxKeyCost) continue;
      const bool altInWord = formsKnownWordAt(chars, i, choice.ch, wordExistsFn);
      const double lexAdj = (altInWord && !origInWord)
                                ? kLexFormWordBonus
                                : ((!altInWord && origInWord) ? breakPenalty : 0.0);
      const double joint = lmGain - keyWeight * cost + lexAdj;
      if (joint >= acceptThreshold && joint > bestJoint) {
        bestJoint = joint;
        bestChar = choice.ch;
      }
    }
    if (!bestChar.empty()) {
      edits.push_back({i, std::move(bestChar), bestJoint});
    }
  }

  if (edits.empty()) return std::nullopt;
  const size_t maxEdits = (han <= 3) ? 1 : (han <= 8 ? 2 : 3);
  std::sort(edits.begin(), edits.end(),
            [](const Edit &a, const Edit &b) {
              return a.jointScore > b.jointScore;
            });
  if (edits.size() > maxEdits) edits.resize(maxEdits);

  double scoreSum = 0.0;
  for (const auto &edit : edits) {
    chars[edit.index] = edit.replacement;
    scoreSum += edit.jointScore;
  }
  std::string guessedSimplified;
  for (const auto &ch : chars) guessedSimplified += ch;
  if (guessedSimplified == simplified) return std::nullopt;

  const std::string finalText =
      (request.traditional && HanVariant::instance().loaded())
          ? HanVariant::instance().toTraditional(guessedSimplified)
          : guessedSimplified;
  if (finalText == request.candidate) return std::nullopt;

  SentenceGuessResult res;
  res.text = finalText;
  res.score = scoreSum / static_cast<double>(edits.size());
  res.edits = static_cast<int>(edits.size());
  return res;
}

std::optional<SentenceGuessResult> scoreSentenceGuessSpans(
    const SentenceGuessRequest &request,
    const std::vector<GuessSpanLogits> &spans,
    const ReadingsProviderFn &readingsFn,
    const WordExistsFn &wordExistsFn) {
  if (spans.empty() || !hasDictionaryBackend(wordExistsFn)) {
    return std::nullopt;
  }
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  if (request.protectedWords.count(simplified) > 0 ||
      request.protectedWords.count(request.candidate) > 0) {
    return std::nullopt;
  }
  std::vector<std::string> chars = utf8Split(simplified);
  const size_t n = chars.size();
  int han = 0;
  std::vector<int> hanIndexOfChar(n, -1);
  for (size_t i = 0; i < n; ++i) {
    if (isCommonHanCodepoint(utf8Codepoint(chars[i]))) {
      hanIndexOfChar[i] = han++;
    }
  }
  if (han < 3 || han > kGuessMaxCandidateChars) {
    return std::nullopt;
  }

  const std::vector<bool> protectedMask =
      computeGuessProtectedMask(chars, request.protectedWords, wordExistsFn);
  const std::vector<std::string> aligned =
      parseAlignedSyllables(request.reading, han);
  const auto lookupReadings = [&](uint32_t cp) -> std::vector<std::string> {
    if (readingsFn) return readingsFn(cp);
    return CharReadings::instance().readingsOf(cp);
  };

  struct SlotCand {
    std::string ch;
    double gain = 0.0;
    double cost = 0.0;
  };
  auto gatherSlot = [&](size_t idx, const GuessPositionLogits &pos) {
    std::vector<SlotCand> list;
    const std::string &orig = chars[idx];
    const uint32_t origCp = utf8Codepoint(orig);
    list.push_back({orig, 0.0, 0.0});
    if (!isCommonHanCodepoint(origCp) || pos.topK.empty()) return list;
    const int hi = hanIndexOfChar[idx];
    const std::string typedSyl =
        (hi >= 0 && static_cast<size_t>(hi) < aligned.size())
            ? aligned[static_cast<size_t>(hi)]
            : std::string();
    const auto origReadings = lookupReadings(origCp);
    for (const auto &choice : pos.topK) {
      if (choice.ch == orig) continue;
      const uint32_t altCp = utf8Codepoint(choice.ch);
      if (!isCommonHanCodepoint(altCp)) continue;
      const double gain = static_cast<double>(choice.logProb - pos.origLogProb);
      const double prob = std::exp(static_cast<double>(choice.logProb));
      if (gain < kSpanMinCharGain || prob < kSpanMinCharProb) continue;
      const double cost = guessKeystrokeCost(
          typedSyl, origReadings, lookupReadings(altCp), request.doublePinyin,
          request.schema);
      if (cost <= kSpanMaxCharCost) {
        list.push_back({choice.ch, gain, cost});
      }
    }
    return list;
  };

  double bestScore = -std::numeric_limits<double>::infinity();
  size_t bestStart = 0;
  std::string bestC0;
  std::string bestC1;
  int bestEdits = 0;

  for (const auto &span : spans) {
    const size_t sp = span.startIndex;
    if (sp + 1 >= n || protectedMask[sp] || protectedMask[sp + 1]) continue;
    const auto c0s = gatherSlot(sp, span.first);
    const auto c1s = gatherSlot(sp + 1, span.second);
    const bool origWasWord = queryWordExists(chars[sp] + chars[sp + 1], wordExistsFn);
    for (const auto &a : c0s) {
      for (const auto &b : c1s) {
        const int changed = (a.ch != chars[sp] ? 1 : 0) +
                            (b.ch != chars[sp + 1] ? 1 : 0);
        if (changed == 0) continue;
        const double pairCost = a.cost + b.cost;
        if (pairCost > kSpanMaxPairCost) continue;
        if (!queryWordExists(a.ch + b.ch, wordExistsFn)) continue;
        const double pairScore =
            (a.gain + b.gain) - kSpanCostWeight * pairCost -
            (origWasWord ? kSpanOrigWordPenalty : 0.0);
        const double minReq = (changed == 2) ? kSpanDualAcceptThreshold
                                             : kSpanSingleAcceptThreshold;
        if (pairScore >= minReq && pairScore > bestScore) {
          bestScore = pairScore;
          bestStart = sp;
          bestC0 = a.ch;
          bestC1 = b.ch;
          bestEdits = changed;
        }
      }
    }
  }

  if (bestEdits == 0) return std::nullopt;
  chars[bestStart] = bestC0;
  chars[bestStart + 1] = bestC1;
  std::string guessedSimplified;
  for (const auto &ch : chars) guessedSimplified += ch;
  if (guessedSimplified == simplified) return std::nullopt;

  const std::string finalText =
      (request.traditional && HanVariant::instance().loaded())
          ? HanVariant::instance().toTraditional(guessedSimplified)
          : guessedSimplified;
  if (finalText == request.candidate) return std::nullopt;

  SentenceGuessResult res;
  res.text = finalText;
  res.score = bestScore;
  res.edits = bestEdits;
  return res;
}

std::vector<GuessProposal> proposeSentenceGuessPass1(
    const SentenceGuessRequest &request,
    const std::vector<GuessPositionLogits> &positions,
    const ReadingsProviderFn &readingsFn,
    const WordExistsFn &wordExistsFn) {
  std::vector<GuessProposal> out;
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  if (request.protectedWords.count(simplified) > 0 ||
      request.protectedWords.count(request.candidate) > 0) {
    return out;
  }
  const std::vector<std::string> chars = utf8Split(simplified);
  if (chars.size() != positions.size()) return out;
  int han = 0;
  for (const auto &ch : chars) {
    if (isCommonHanCodepoint(utf8Codepoint(ch))) ++han;
  }
  if (han < kGuessMinSyllables || han > kGuessMaxCandidateChars) return out;

  const std::vector<bool> protectedMask =
      computeGuessProtectedMask(chars, request.protectedWords, wordExistsFn);
  const std::vector<std::string> aligned =
      parseAlignedSyllables(request.reading, han);
  const auto lookupReadings = [&](uint32_t cp) -> std::vector<std::string> {
    if (readingsFn) return readingsFn(cp);
    return CharReadings::instance().readingsOf(cp);
  };
  const double maxKeyCost = (han == 2) ? kShortMaxKeyCost : kLongMaxKeyCost;

  struct SingleEdit {
    size_t idx = 0;
    std::string ch;
    double cost = 0.0;
    double cscScore = 0.0;
    double lex = 0.0;
  };
  std::vector<SingleEdit> singles;
  size_t hanCursor = 0;
  for (size_t i = 0; i < chars.size(); ++i) {
    const uint32_t origCp = utf8Codepoint(chars[i]);
    if (!isCommonHanCodepoint(origCp)) continue;
    const std::string typedSyl =
        hanCursor < aligned.size() ? aligned[hanCursor] : std::string();
    ++hanCursor;
    if (protectedMask[i]) continue;

    const auto &pos = positions[i];
    if (pos.topK.empty()) continue;
    const auto origReadings = lookupReadings(origCp);
    const bool origInWord = formsKnownWordAt(chars, i, chars[i], wordExistsFn);
    int addedAtI = 0;
    for (const auto &choice : pos.topK) {
      if (choice.ch == chars[i]) continue;
      const uint32_t altCp = utf8Codepoint(choice.ch);
      if (!isCommonHanCodepoint(altCp)) continue;
      const double gain = static_cast<double>(choice.logProb - pos.origLogProb);
      const double prob = std::exp(static_cast<double>(choice.logProb));
      if (gain < 0.8 || prob < 0.02) continue;
      const double cost = guessKeystrokeCost(
          typedSyl, origReadings, lookupReadings(altCp), request.doublePinyin,
          request.schema);
      if (cost > maxKeyCost) continue;
      const bool altInWord = formsKnownWordAt(chars, i, choice.ch, wordExistsFn);
      const double lex = (altInWord && !origInWord)
                             ? kLexFormWordBonus
                             : ((!altInWord && origInWord) ? -1.0 : 0.0);
      const double cscScore = gain - kKeyCostWeight * cost + lex;
      auto next = chars;
      next[i] = choice.ch;
      std::string txt;
      for (const auto &x : next) txt += x;
      const bool trusted = queryWordExists(txt, wordExistsFn);
      out.push_back({std::move(txt), cost, 1, lex, cscScore,
                     CandidateSource::MacBert, trusted});
      singles.push_back({i, choice.ch, cost, cscScore, lex});
      if (++addedAtI >= 2) break;
    }
  }

  std::sort(singles.begin(), singles.end(), [](const SingleEdit &a, const SingleEdit &b) {
    return a.cscScore > b.cscScore;
  });
  if (singles.size() >= 2 && han >= 4) {
    for (size_t b = 1; b < std::min<size_t>(4, singles.size()); ++b) {
      if (singles[b].idx != singles[0].idx &&
          singles[0].cost + singles[b].cost <= 2.2) {
        auto next = chars;
        next[singles[0].idx] = singles[0].ch;
        next[singles[b].idx] = singles[b].ch;
        std::string txt;
        for (const auto &x : next) txt += x;
        const bool trusted = queryWordExists(txt, wordExistsFn);
        out.push_back({std::move(txt), singles[0].cost + singles[b].cost, 2,
                       singles[0].lex + singles[b].lex,
                       (singles[0].cscScore + singles[b].cscScore) * 0.5,
                       CandidateSource::MacBert, trusted});
        break;
      }
    }
  }
  return out;
}

std::vector<GuessProposal> proposeSentenceGuessPass2(
    const SentenceGuessRequest &request,
    const std::vector<GuessPositionLogits> &singleMaskPositions,
    const std::vector<GuessSpanLogits> &spans,
    const ReadingsProviderFn &readingsFn,
    const WordExistsFn &wordExistsFn) {
  std::vector<GuessProposal> out;
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  if (request.protectedWords.count(simplified) > 0 ||
      request.protectedWords.count(request.candidate) > 0) {
    return out;
  }
  const std::vector<std::string> chars = utf8Split(simplified);
  const size_t n = chars.size();
  int han = 0;
  std::vector<int> hanIndexOfChar(n, -1);
  for (size_t i = 0; i < n; ++i) {
    if (isCommonHanCodepoint(utf8Codepoint(chars[i]))) {
      hanIndexOfChar[i] = han++;
    }
  }
  if (han < 3 || han > kGuessMaxCandidateChars) return out;

  const std::vector<bool> protectedMask =
      computeGuessProtectedMask(chars, request.protectedWords, wordExistsFn);
  const std::vector<std::string> aligned =
      parseAlignedSyllables(request.reading, han);
  const auto lookupReadings = [&](uint32_t cp) -> std::vector<std::string> {
    if (readingsFn) return readingsFn(cp);
    return CharReadings::instance().readingsOf(cp);
  };

  if (singleMaskPositions.size() == n) {
    for (size_t i = 0; i < n; ++i) {
      if (protectedMask[i] || hanIndexOfChar[i] < 0) continue;
      const auto &pos = singleMaskPositions[i];
      if (pos.topK.empty()) continue;
      const uint32_t origCp = utf8Codepoint(chars[i]);
      const std::string typedSyl =
          static_cast<size_t>(hanIndexOfChar[i]) < aligned.size()
              ? aligned[static_cast<size_t>(hanIndexOfChar[i])]
              : std::string();
      const auto origReadings = lookupReadings(origCp);
      const bool origInWord = formsKnownWordAt(chars, i, chars[i], wordExistsFn);
      int added = 0;
      for (const auto &choice : pos.topK) {
        if (choice.ch == chars[i]) continue;
        const uint32_t altCp = utf8Codepoint(choice.ch);
        if (!isCommonHanCodepoint(altCp)) continue;
        const double gain = static_cast<double>(choice.logProb - pos.origLogProb);
        const double prob = std::exp(static_cast<double>(choice.logProb));
        if (gain < 1.5 || prob < 0.02) continue;
        const double cost = guessKeystrokeCost(
            typedSyl, origReadings, lookupReadings(altCp), request.doublePinyin,
            request.schema);
        if (cost > kMaskMaxKeyCost) continue;
        const bool altInWord = formsKnownWordAt(chars, i, choice.ch, wordExistsFn);
        const double lex = (altInWord && !origInWord)
                               ? kLexFormWordBonus
                               : ((!altInWord && origInWord) ? -1.0 : 0.0);
        auto next = chars;
        next[i] = choice.ch;
        std::string txt;
        for (const auto &x : next) txt += x;
        const bool trusted = queryWordExists(txt, wordExistsFn);
        out.push_back({std::move(txt), cost, 1, lex, gain - kMaskKeyCostWeight * cost + lex,
                       CandidateSource::MacBert, trusted});
        if (++added >= 3) break;
      }
    }
  }

  if (hasDictionaryBackend(wordExistsFn)) {
    struct SlotCand {
      std::string ch;
      double gain = 0.0;
      double cost = 0.0;
    };
    auto gatherSlot = [&](size_t idx, const GuessPositionLogits &pos) {
      std::vector<SlotCand> list;
      list.push_back({chars[idx], 0.0, 0.0});
      if (hanIndexOfChar[idx] < 0 || pos.topK.empty()) return list;
      const uint32_t origCp = utf8Codepoint(chars[idx]);
      const std::string typedSyl =
          static_cast<size_t>(hanIndexOfChar[idx]) < aligned.size()
              ? aligned[static_cast<size_t>(hanIndexOfChar[idx])]
              : std::string();
      const auto origReadings = lookupReadings(origCp);
      for (const auto &choice : pos.topK) {
        if (choice.ch == chars[idx]) continue;
        const uint32_t altCp = utf8Codepoint(choice.ch);
        if (!isCommonHanCodepoint(altCp)) continue;
        const double gain = static_cast<double>(choice.logProb - pos.origLogProb);
        const double prob = std::exp(static_cast<double>(choice.logProb));
        if (gain < 1.5 || prob < 0.002) continue;
        const double cost = guessKeystrokeCost(
            typedSyl, origReadings, lookupReadings(altCp), request.doublePinyin,
            request.schema);
        if (cost <= kSpanMaxCharCost) {
          list.push_back({choice.ch, gain, cost});
        }
      }
      return list;
    };

    for (const auto &span : spans) {
      const size_t sp = span.startIndex;
      if (sp + 1 >= n || protectedMask[sp] || protectedMask[sp + 1]) continue;
      const auto c0s = gatherSlot(sp, span.first);
      const auto c1s = gatherSlot(sp + 1, span.second);
      const bool origWasWord = queryWordExists(chars[sp] + chars[sp + 1], wordExistsFn);
      for (const auto &a : c0s) {
        for (const auto &b : c1s) {
          const int changed = (a.ch != chars[sp] ? 1 : 0) +
                              (b.ch != chars[sp + 1] ? 1 : 0);
          if (changed == 0) continue;
          const double pairCost = a.cost + b.cost;
          if (pairCost > kSpanMaxPairCost) continue;
          if (!queryWordExists(a.ch + b.ch, wordExistsFn)) continue;
          auto next = chars;
          next[sp] = a.ch;
          next[sp + 1] = b.ch;
          std::string txt;
          for (const auto &x : next) txt += x;
          const bool trusted = queryWordExists(txt, wordExistsFn);
          out.push_back({std::move(txt), pairCost, changed,
                         origWasWord ? -0.6 : kLexFormWordBonus,
                         (a.gain + b.gain) - kSpanCostWeight * pairCost,
                         CandidateSource::MacBert, trusted});
        }
      }
    }
  }
  return out;
}

std::vector<GuessProposal> proposeHomophoneLexiconCandidates(
    const SentenceGuessRequest &request,
    const ReadingsProviderFn &readingsFn,
    const WordExistsFn &wordExistsFn) {
  std::vector<GuessProposal> out;
  if (!hasDictionaryBackend(wordExistsFn) || !CharReadings::instance().loaded()) {
    return out;
  }
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  if (request.protectedWords.count(simplified) > 0 ||
      request.protectedWords.count(request.candidate) > 0) {
    return out;
  }
  const std::vector<std::string> chars = utf8Split(simplified);
  int han = 0;
  for (const auto &ch : chars) {
    if (isCommonHanCodepoint(utf8Codepoint(ch))) ++han;
  }
  if (han < 3 || han > kGuessMaxCandidateChars) return out;

  const std::vector<bool> protectedMask =
      computeGuessProtectedMask(chars, request.protectedWords, wordExistsFn);
  const std::vector<std::string> aligned =
      parseAlignedSyllables(request.reading, han);
  const auto lookupReadings = [&](uint32_t cp) -> std::vector<std::string> {
    if (readingsFn) return readingsFn(cp);
    return CharReadings::instance().readingsOf(cp);
  };

  size_t hanCursor = 0;
  for (size_t i = 0; i < chars.size(); ++i) {
    const uint32_t origCp = utf8Codepoint(chars[i]);
    if (!isCommonHanCodepoint(origCp)) continue;
    const std::string typedSyl =
        hanCursor < aligned.size() ? aligned[hanCursor] : std::string();
    ++hanCursor;
    if (protectedMask[i]) continue;

    const auto syls = typedSyl.empty() ? lookupReadings(origCp)
                                       : std::vector<std::string>{typedSyl};
    const bool origInWord = formsKnownWordAt(chars, i, chars[i], wordExistsFn);
    int addedAtI = 0;
    for (const auto &syl : syls) {
      for (const auto &alt : CharReadings::instance().topCharsForSyllable(syl, 24)) {
        if (alt == chars[i]) continue;
        if (!formsKnownWordAt(chars, i, alt, wordExistsFn)) continue;
        auto next = chars;
        next[i] = alt;
        std::string txt;
        for (const auto &x : next) txt += x;
        const bool trusted = queryWordExists(txt, wordExistsFn);
        out.push_back({std::move(txt), 0.0, 1,
                       origInWord ? 0.0 : kLexFormWordBonus, 0.0,
                       CandidateSource::HomophoneLexicon, trusted});
        if (++addedAtI >= 3) break;
      }
      if (addedAtI >= 3) break;
    }
  }
  return out;
}

std::vector<GuessProposal> proposeKeyboardLatticeCandidates(
    const SentenceGuessRequest &request,
    const ReadingsProviderFn &readingsFn,
    const WordExistsFn &wordExistsFn,
    const SyllableWordsProviderFn &wordsProviderFn) {
  std::vector<GuessProposal> out;
  if (!wordsProviderFn && !CharReadings::instance().loaded()) {
    return out;
  }
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  if (request.protectedWords.count(simplified) > 0 ||
      request.protectedWords.count(request.candidate) > 0) {
    return out;
  }
  const std::vector<std::string> chars = utf8Split(simplified);
  const size_t n = chars.size();
  size_t han = 0;
  std::vector<int> hanIndexOfChar(n, -1);
  for (size_t i = 0; i < n; ++i) {
    if (isCommonHanCodepoint(utf8Codepoint(chars[i]))) {
      hanIndexOfChar[i] = static_cast<int>(han++);
    }
  }
  if (han < static_cast<size_t>(kGuessMinSyllables) ||
      han > static_cast<size_t>(kGuessMaxCandidateChars)) {
    return out;
  }

  const std::vector<bool> protectedMask =
      computeGuessProtectedMask(chars, request.protectedWords, wordExistsFn);
  const auto lookupReadings = [&](uint32_t cp) -> std::vector<std::string> {
    if (readingsFn) return readingsFn(cp);
    return CharReadings::instance().readingsOf(cp);
  };
  const auto lookupWords = [&](const std::string &sylKey) -> std::vector<GuessSyllableWord> {
    if (wordsProviderFn) return wordsProviderFn(sylKey);
    return CharReadings::instance().wordsForSyllables(sylKey, 5);
  };

  // 清洗原始键码（微软双拼保留 `;`）
  std::string cleanRaw;
  cleanRaw.reserve(request.rawInput.size());
  const bool keepSemicolon =
      request.doublePinyin && (request.schema == "zheguang_microsoft");
  for (char ch : request.rawInput) {
    if (ch >= 'A' && ch <= 'Z') {
      cleanRaw.push_back(static_cast<char>(ch - 'A' + 'a'));
    } else if ((ch >= 'a' && ch <= 'z') || (keepSemicolon && ch == ';')) {
      cleanRaw.push_back(ch);
    }
  }

  // 解析每字对应的规范全拼音节与（双拼下）精确两键原码
  std::vector<std::string> syls(n);
  std::vector<std::string> rawDp(n);
  const bool alignedDp = request.doublePinyin && (cleanRaw.size() == 2 * han);
  const std::vector<std::string> alignedReading =
      parseAlignedSyllables(request.reading, static_cast<int>(han));
  std::vector<std::string> splitFull;
  if (!request.doublePinyin && alignedReading.empty() && !cleanRaw.empty()) {
    auto seg = splitFullPinyin(cleanRaw);
    if (seg.size() == han) {
      for (auto &s : seg) s = canonicalFullPinyin(s);
      splitFull = std::move(seg);
    }
  }

  for (size_t i = 0; i < n; ++i) {
    if (hanIndexOfChar[i] < 0) continue;
    const size_t h = static_cast<size_t>(hanIndexOfChar[i]);
    const auto rds = lookupReadings(utf8Codepoint(chars[i]));
    std::string s;
    if (alignedDp) {
      rawDp[i] = cleanRaw.substr(2 * h, 2);
      const auto dpSyls = doublePinyinSyllablesOf(rawDp[i], request.schema);
      for (const auto &r : rds) {
        if (std::find(dpSyls.begin(), dpSyls.end(), r) != dpSyls.end()) {
          s = r;
          break;
        }
      }
      if (s.empty() && !dpSyls.empty()) s = canonicalFullPinyin(dpSyls.front());
    } else if (h < alignedReading.size() && !alignedReading[h].empty()) {
      s = alignedReading[h];
    } else if (h < splitFull.size() && !splitFull[h].empty()) {
      s = splitFull[h];
    }
    if (s.empty() && !rds.empty()) s = rds.front();
    syls[i] = std::move(s);
  }

  // 为每个汉字位构建低代价音节邻域（含双拼原始两键邻键直比，如 xv -> xb 命中 许晴->心情）
  struct NearSyl {
    std::string syl;
    double cost = 0.0;
  };
  const double maxSylCost = request.doublePinyin ? 0.76 : 1.40;
  const auto &validSyls = allSyllables();
  std::vector<std::vector<NearSyl>> nearSyls(n);
  for (size_t i = 0; i < n; ++i) {
    if (syls[i].empty()) continue;
    nearSyls[i].push_back({syls[i], 0.0});
    for (const auto &alt : validSyls) {
      if (alt == syls[i]) continue;
      double c = guessSyllablePairCost(syls[i], alt, request.doublePinyin, request.schema);
      if (request.doublePinyin && rawDp[i].size() == 2) {
        const std::string altDp = encodeDoublePinyin(alt, request.schema);
        if (altDp.size() == 2) {
          if (rawDp[i] == altDp) {
            c = 0.0;
          } else if (rawDp[i][0] == altDp[0] && isNeighborLetter(rawDp[i][1], altDp[1])) {
            c = std::min(c, 0.55);
          } else if (rawDp[i][1] == altDp[1] && isNeighborLetter(rawDp[i][0], altDp[0])) {
            c = std::min(c, 0.60);
          }
        }
      }
      if (c <= maxSylCost) {
        nearSyls[i].push_back({alt, c});
      }
    }
    std::stable_sort(nearSyls[i].begin(), nearSyls[i].end(),
              [](const NearSyl &a, const NearSyl &b) { return a.cost < b.cost; });
    if (nearSyls[i].size() > 14) nearSyls[i].resize(14);
  }

  struct RankedProp {
    GuessProposal prop;
    double rankScore = 0.0;
    std::string w0;
    std::string w1;
  };

  std::vector<std::vector<RankedProp>> homoBuckets;
  std::vector<std::vector<RankedProp>> neighBuckets;
  const bool hasWordWeights = (!wordExistsFn && WordSet::instance().loaded());

  // 保留有明显词频优势的局部修复，供整句重排时同时处理两个独立错误。
  struct Repair {
    size_t start;
    std::vector<std::string> replacement;
    double cost;
    int edits;
    double gain;
  };
  std::vector<Repair> repairs;
  const auto remember = [&](size_t start, const std::vector<std::string> &replacement,
                            uint64_t weight, uint64_t original, double cost, int edits) {
    if (n < 4 || weight < 300 || cost > 0.7) return;
    const double gain = std::log((weight + 100.0) / (original + 100.0)) - 3.0 * cost;
    if (gain < 1.0) return;
    repairs.push_back({start, replacement, cost, edits, gain});
  };

  // 1. 2 字滑动窗口：同音词替换 + 单键邻键/模糊音词替换 + 分词错位回补（如 匿名听 -> 你明天）
  for (size_t i = 0; i + 1 < n; ++i) {
    if (hanIndexOfChar[i] < 0 || hanIndexOfChar[i + 1] < 0) continue;
    if (protectedMask[i] && protectedMask[i + 1]) continue;
    const std::string origPair = chars[i] + chars[i + 1];
    const uint64_t origWeight =
        hasWordWeights ? static_cast<uint64_t>(WordSet::instance().weightOf(origPair)) : 0;
    const bool origWasWord = queryWordExists(origPair, wordExistsFn);
    const bool prevWasWord =
        (i > 0 && queryWordExists(chars[i - 1] + chars[i], wordExistsFn));
    const bool nextWasWord =
        (i + 2 < n && queryWordExists(chars[i + 1] + chars[i + 2], wordExistsFn));

    std::vector<RankedProp> winHomo;
    std::vector<RankedProp> winNeigh;
    for (const auto &a : nearSyls[i]) {
      for (const auto &b : nearSyls[i + 1]) {
        if (a.cost > 0.0 && b.cost > 0.0) continue;
        const double totalCost = a.cost + b.cost;
        if (totalCost > maxSylCost) continue;
        const auto words = lookupWords(a.syl + " " + b.syl);
        if (words.empty()) continue;
        const size_t lim = std::min<size_t>(words.size(), (totalCost == 0.0) ? 3 : 4);
        for (size_t k = 0; k < lim; ++k) {
          const auto &w = words[k];
          if (totalCost == 0.0 && origWeight > 0 && w.weight * 50 < origWeight) continue;
          const auto wChars = utf8Split(w.word);
          if (wChars.size() != 2) continue;
          if ((protectedMask[i] && wChars[0] != chars[i]) ||
              (protectedMask[i + 1] && wChars[1] != chars[i + 1])) continue;
          const int edits = (wChars[0] != chars[i] ? 1 : 0) +
                            (wChars[1] != chars[i + 1] ? 1 : 0);
          if (edits == 0) continue;
          if (k == 0 && (totalCost == 0.0 || (edits == 1 && origWasWord))) {
            remember(i, wChars, w.weight, origWeight, totalCost, edits);
          }
          std::string cand;
          cand.reserve(simplified.size() + 6);
          for (size_t p = 0; p < n; ++p) {
            cand += (p == i ? wChars[0] : (p == i + 1 ? wChars[1] : chars[p]));
          }
          const double lexAdj =
              !origWasWord
                  ? kLexFormWordBonus
                  : ((totalCost > 0.0 && origWeight >= 1000 &&
                      origWeight >= w.weight * 3)
                         ? -1.5
                         : 0.0);
          const double rank =
              static_cast<double>(w.weight + 1) / (1.0 + 2.0 * totalCost);
          const bool trusted = queryWordExists(cand, wordExistsFn);
          RankedProp rp{
              {std::move(cand), totalCost, edits, lexAdj, 0.0,
               CandidateSource::KeyboardLattice, trusted},
              rank,
              wChars[0],
              wChars[1],
          };
          if (totalCost <= 0.01) {
            winHomo.push_back(std::move(rp));
          } else {
            winNeigh.push_back(std::move(rp));
          }
        }
      }
    }

    auto sortDedup = [](std::vector<RankedProp> &vec, size_t cap) {
      std::sort(vec.begin(), vec.end(),
                [](const RankedProp &a, const RankedProp &b) {
                  return a.rankScore > b.rankScore;
                });
      std::vector<RankedProp> clean;
      for (auto &item : vec) {
        bool dup = false;
        for (const auto &d : clean) {
          if (d.prop.text == item.prop.text) {
            dup = true;
            break;
          }
        }
        if (!dup) {
          clean.push_back(std::move(item));
          if (clean.size() >= cap) break;
        }
      }
      vec = std::move(clean);
    };
    sortDedup(winHomo, 2);
    sortDedup(winNeigh, 4);

    // Viterbi 分词错位回补：当修复 (i,i+1) 拆开了前/后粘连伪词（如 匿名听 -> 匿+明天），
    // 同时尝试把被拆出的残留单字（匿）替换为其同音高频字（你 -> 你明天）
    auto addBoundaryRepairs = [&](std::vector<RankedProp> &bucket, size_t maxSeeds) {
      const size_t seeds = std::min(bucket.size(), maxSeeds);
      std::vector<RankedProp> extras;
      for (size_t s = 0; s < seeds; ++s) {
        const auto &seed = bucket[s];
        if (prevWasWord && seed.w0 != chars[i] && !protectedMask[i - 1] &&
            !syls[i - 1].empty()) {
          const auto topPrev =
              CharReadings::instance().topCharsForSyllable(syls[i - 1], 2);
          for (const auto &altPrev : topPrev) {
            if (altPrev == chars[i - 1]) continue;
            std::string cand2;
            cand2.reserve(simplified.size() + 6);
            for (size_t p = 0; p < n; ++p) {
              if (p == i - 1) cand2 += altPrev;
              else if (p == i) cand2 += seed.w0;
              else if (p == i + 1) cand2 += seed.w1;
              else cand2 += chars[p];
            }
            const bool trusted = queryWordExists(cand2, wordExistsFn);
            extras.push_back({{std::move(cand2), seed.prop.totalKeyCost,
                               seed.prop.edits + 1, seed.prop.lexAdj, 0.0,
                               CandidateSource::KeyboardLattice, trusted},
                              seed.rankScore * 0.9, seed.w0, seed.w1});
          }
        }
        if (nextWasWord && seed.w1 != chars[i + 1] && !protectedMask[i + 2] &&
            !syls[i + 2].empty()) {
          const auto topNext =
              CharReadings::instance().topCharsForSyllable(syls[i + 2], 2);
          for (const auto &altNext : topNext) {
            if (altNext == chars[i + 2]) continue;
            std::string cand2;
            cand2.reserve(simplified.size() + 6);
            for (size_t p = 0; p < n; ++p) {
              if (p == i) cand2 += seed.w0;
              else if (p == i + 1) cand2 += seed.w1;
              else if (p == i + 2) cand2 += altNext;
              else cand2 += chars[p];
            }
            const bool trusted = queryWordExists(cand2, wordExistsFn);
            extras.push_back({{std::move(cand2), seed.prop.totalKeyCost,
                               seed.prop.edits + 1, seed.prop.lexAdj, 0.0,
                               CandidateSource::KeyboardLattice, trusted},
                              seed.rankScore * 0.9, seed.w0, seed.w1});
          }
        }
      }
      for (auto &ex : extras) bucket.push_back(std::move(ex));
    };
    if (CharReadings::instance().loaded()) {
      addBoundaryRepairs(winNeigh, 2);
      addBoundaryRepairs(winHomo, 1);
    }

    if (!winHomo.empty()) homoBuckets.push_back(std::move(winHomo));
    if (!winNeigh.empty()) neighBuckets.push_back(std::move(winNeigh));

    // 低频词可能是两个独立的高频字（如「地铁站/箭靶」），叠词也可能没有整词词条。
    // 只召回同音组合，交给整句模型判断。
    if (hasWordWeights && n >= 4 && !protectedMask[i] && !protectedMask[i + 1]) {
      std::vector<RankedProp> alternatives;
      const auto addPair = [&](const std::string &first, const std::string &second) {
        const int edits = (first != chars[i]) + (second != chars[i + 1]);
        if (!edits) return;
        auto next = chars;
        next[i] = first;
        next[i + 1] = second;
        std::string text;
        for (const auto &ch : next) text += ch;
        const bool trusted = queryWordExists(text, wordExistsFn);
        alternatives.push_back({{std::move(text), 0.0, edits, -0.6, 0.0,
                                 CandidateSource::KeyboardLattice, trusted},
                                0, {}, {}});
      };
      const auto &readings = CharReadings::instance();
      if (origWeight > 0 && origWeight < 300) {
        const auto first = readings.topCharsForSyllable(syls[i], 1);
        const auto second = readings.topCharsForSyllable(syls[i + 1], 1);
        if (!first.empty() && !second.empty()) addPair(first.front(), second.front());
      } else if (!origWasWord && chars[i] == chars[i + 1] && syls[i] == syls[i + 1]) {
        for (const auto &ch : readings.topCharsForSyllable(syls[i], 3)) {
          addPair(ch, ch);
        }
      }
      if (!alternatives.empty()) homoBuckets.push_back(std::move(alternatives));
    }
  }

  // 2. 3~4 字窗口：修复同音/单键误打的专名与常用长词（如 明日方周->明日方舟、王者容耀->王者荣耀）
  for (size_t len = 3; len <= 4; ++len) {
    if (n < len) continue;
    for (size_t i = 0; i + len <= n; ++i) {
      bool allHan = true;
      bool allProt = true;
      std::string origSpan;
      for (size_t k = 0; k < len; ++k) {
        if (hanIndexOfChar[i + k] < 0 || syls[i + k].empty()) {
          allHan = false;
          break;
        }
        if (!protectedMask[i + k]) allProt = false;
        origSpan += chars[i + k];
      }
      if (!allHan || allProt) continue;
      const auto origWeight = hasWordWeights ? WordSet::instance().weightOf(origSpan) : 0;
      if (origWeight >= 300) continue;

      std::vector<RankedProp> winLong;
      auto trySpanKey = [&](const std::string &key, double cost) {
        const auto words = lookupWords(key);
        if (words.empty()) return;
        const auto &w = words.front();
        if (w.word == origSpan) return;
        const auto wChars = utf8Split(w.word);
        if (wChars.size() != len) return;
        int edits = 0;
        for (size_t k = 0; k < len; ++k) {
          if (wChars[k] == chars[i + k]) continue;
          if (protectedMask[i + k]) return;
          ++edits;
        }
        if (edits == 0 || edits > 2) return;
        remember(i, wChars, w.weight, origWeight, cost, edits);
        std::string cand;
        for (size_t p = 0; p < n; ++p) {
          if (p >= i && p < i + len) cand += wChars[p - i];
          else cand += chars[p];
        }
        const bool trusted = queryWordExists(cand, wordExistsFn);
        winLong.push_back({{std::move(cand), cost, edits, kLexFormWordBonus, 0.0,
                            CandidateSource::KeyboardLattice, trusted},
                           static_cast<double>(w.weight + 1), {}, {}});
      };

      // 精确同音长词
      std::string exactKey;
      for (size_t k = 0; k < len; ++k) {
        if (k > 0) exactKey.push_back(' ');
        exactKey += syls[i + k];
      }
      trySpanKey(exactKey, 0.0);

      // 单位置低代价邻键/模糊音长词
      for (size_t mod = 0; mod < len; ++mod) {
        for (const auto &alt : nearSyls[i + mod]) {
          if (alt.cost <= 0.0 || alt.cost > 0.65) continue;
          std::string key;
          for (size_t k = 0; k < len; ++k) {
            if (k > 0) key.push_back(' ');
            key += (k == mod ? alt.syl : syls[i + k]);
          }
          trySpanKey(key, alt.cost);
        }
      }
      if (!winLong.empty()) {
        std::sort(winLong.begin(), winLong.end(),
                  [](const RankedProp &a, const RankedProp &b) {
                    return a.rankScore > b.rankScore;
                  });
        if (winLong.size() > 2) winLong.resize(2);
        if (winLong.front().prop.totalKeyCost <= 0.01) {
          homoBuckets.push_back(std::move(winLong));
        } else {
          neighBuckets.push_back(std::move(winLong));
        }
      }
    }
  }

  // 3. 最多四条组合，不超过一个邻键。沿用同一批推理及原有的总候选预算。
  std::unordered_map<std::string, size_t> seen;
  std::stable_sort(repairs.begin(), repairs.end(), [](const Repair &a, const Repair &b) {
    return a.gain > b.gain;
  });
  const size_t limit = std::min<size_t>(repairs.size(), 8);
  for (size_t i = 0; i < limit && out.size() < 4; ++i) {
    const auto &a = repairs[i];
    for (size_t j = i + 1; j < limit && out.size() < 4; ++j) {
      const auto &b = repairs[j];
      if (a.cost > 0 && b.cost > 0) continue;
      if (a.start + a.replacement.size() > b.start &&
          b.start + b.replacement.size() > a.start) continue;
      auto merged = chars;
      std::copy(a.replacement.begin(), a.replacement.end(), merged.begin() + a.start);
      std::copy(b.replacement.begin(), b.replacement.end(), merged.begin() + b.start);
      std::string text;
      for (const auto &ch : merged) text += ch;
      if (seen.emplace(text, out.size()).second) {
        const bool trusted = queryWordExists(text, wordExistsFn);
        out.push_back({std::move(text), a.cost + b.cost, a.edits + b.edits, 0.0, 0.0,
                       CandidateSource::KeyboardLattice, trusted});
      }
    }
  }

  // 4. 各窗口轮流出词，避免靠前的高频词占完名额。
  auto drainRoundRobin = [&](std::vector<std::vector<RankedProp>> &buckets,
                             size_t limit) {
    size_t added = 0;
    for (size_t rank = 0; added < limit; ++rank) {
      bool any = false;
      for (auto &b : buckets) {
        if (rank >= b.size()) continue;
        any = true;
        auto &p = b[rank].prop;
        if (p.text.empty() || p.text == simplified) continue;
        auto it = seen.find(p.text);
        if (it == seen.end()) {
          seen[p.text] = out.size();
          out.push_back(std::move(p));
          if (++added >= limit) break;
        } else if (p.totalKeyCost < out[it->second].totalKeyCost) {
          out[it->second] = std::move(p);
        }
      }
      if (!any) break;
    }
  };
  drainRoundRobin(homoBuckets, 10);
  drainRoundRobin(neighBuckets, 28 - out.size());
  return out;
}

std::optional<SentenceGuessResult> selectBestRerankedGuess(
    const SentenceGuessRequest &request,
    const std::vector<GuessProposal> &proposals,
    const std::vector<float> &meanLogProbs) {
  return selectBestRerankedGuessDetailed(request, proposals, meanLogProbs).result;
}

GuessRerankSelection selectBestRerankedGuessDetailed(
    const SentenceGuessRequest &request,
    const std::vector<GuessProposal> &proposals,
    const std::vector<float> &meanLogProbs) {
  GuessRerankSelection sel;
  if (proposals.empty()) {
    sel.rejectedReason = "empty_proposals";
    return sel;
  }
  if (meanLogProbs.size() < proposals.size() + 1) {
    sel.rejectedReason = "invalid_scores";
    return sel;
  }
  const std::string simplified =
      HanVariant::instance().loaded()
          ? HanVariant::instance().toSimplified(request.candidate)
          : request.candidate;
  const size_t candLen = utf8Length(simplified);
  if (candLen < static_cast<size_t>(kGuessMinSyllables)) {
    sel.rejectedReason = "too_short";
    return sel;
  }
  const bool isShort = (candLen == 2);
  const double baseMean = static_cast<double>(meanLogProbs[0]);

  double bestDelta = -std::numeric_limits<double>::infinity();
  const GuessProposal *bestDeltaProp = nullptr;
  bool anyPassedMinDelta = false;
  double bestFinal = -std::numeric_limits<double>::infinity();
  const GuessProposal *bestProp = nullptr;
  for (size_t i = 0; i < proposals.size(); ++i) {
    const auto &p = proposals[i];
    if (p.text.empty() || p.text == simplified) continue;
    const double dTotal =
        (static_cast<double>(meanLogProbs[i + 1]) - baseMean) *
        static_cast<double>(candLen);
    if (dTotal > bestDelta) {
      bestDelta = dTotal;
      bestDeltaProp = &p;
    }
    // 同音单字不需要假设误触，长句中可以接受较小的语义优势。
    const bool homophone = candLen >= 4 && p.edits == 1 && p.totalKeyCost == 0 &&
                           p.lexAdj >= 0;
    struct Thresholds {
      double minDelta;
      double minScore;
    };
    Thresholds required{2.5, 2.8};
    if (isShort) {
      required = {3.5, 3.8};
    } else if (homophone) {
      required = {2.0, 2.1};
    } else if (p.edits >= 3) {
      required = {6.5, 7.0};
    } else if (p.edits == 2) {
      required = {4.8, 5.0};
    }
    if (dTotal < required.minDelta) continue;
    anyPassedMinDelta = true;
    const double finalScore = dTotal - 2.1 * p.totalKeyCost + p.lexAdj;
    if (finalScore >= required.minScore && finalScore > bestFinal) {
      bestFinal = finalScore;
      bestProp = &p;
    }
  }
  sel.bestDelta = std::isfinite(bestDelta) ? bestDelta : 0.0;
  if (bestProp == nullptr) {
    if (bestDeltaProp != nullptr) sel.winningProposal = *bestDeltaProp;
    sel.rejectedReason = anyPassedMinDelta ? "below_threshold" : "below_min_delta";
    return sel;
  }
  sel.winningProposal = *bestProp;

  const std::string finalText =
      (request.traditional && HanVariant::instance().loaded())
          ? HanVariant::instance().toTraditional(bestProp->text)
          : bestProp->text;
  if (finalText == request.candidate) {
    sel.rejectedReason = "unchanged";
    return sel;
  }

  SentenceGuessResult res;
  res.text = finalText;
  res.score = bestFinal;
  res.edits = bestProp->edits;
  sel.result = std::move(res);
  sel.rejectedReason = "accepted";
  return sel;
}

}  // namespace zg
