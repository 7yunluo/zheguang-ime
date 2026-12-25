// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "voice_lm_corrector.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <utility>

#include "core/text.h"

namespace zg::speech {
namespace {

constexpr size_t kMinRunChars = 3;
constexpr size_t kDirectWindowMaxChars = 24;
constexpr size_t kSlideWindowChars = 20;
constexpr size_t kSlideStrideChars = 14;
constexpr size_t kMaxContextChars = 48;
constexpr size_t kMaxProposalsPerRound = 32;
constexpr int kMaxRoundsPerWindow = 2;

const std::vector<std::string> *confusionGroupFor(const std::string &ch) {
  static const std::vector<std::vector<std::string>> kGroups = {
      {"的", "得", "地"},
      {"在", "再"},
      {"做", "作"},
      {"他", "她", "它"},
      {"哪", "那"},
      {"像", "向", "象"},
      {"已", "以"},
      {"因", "应"},
      {"即", "既"},
      {"带", "代", "待"},
  };
  static const std::unordered_map<std::string, const std::vector<std::string> *> kLookup = [] {
    std::unordered_map<std::string, const std::vector<std::string> *> m;
    for (const auto &g : kGroups) {
      for (const auto &c : g) m.emplace(c, &g);
    }
    return m;
  }();
  const auto it = kLookup.find(ch);
  return it == kLookup.end() ? nullptr : it->second;
}

bool isPronounConfusionChar(std::string_view ch) {
  return ch == "他" || ch == "她" || ch == "它";
}

bool isDeParticleChar(std::string_view ch) {
  return ch == "的" || ch == "得" || ch == "地";
}

bool isHanBasicCp(uint32_t cp) {
  return cp >= 0x4E00u && cp <= 0x9FFFu;
}

bool isChineseContextPunct(uint32_t cp) {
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

bool isAspectTailChar(std::string_view ch) {
  return ch == "了" || ch == "过" || ch == "着";
}

bool isExtendedAspectChar(std::string_view ch) {
  return ch == "了" || ch == "过" || ch == "着" || ch == "的" || ch == "得" ||
         ch == "地" || ch == "吗" || ch == "呢" || ch == "吧" || ch == "啊" ||
         ch == "呀";
}

std::pair<std::string_view, std::string_view> splitInitialFinal(std::string_view syl) {
  static constexpr std::string_view kInitials[] = {
      "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l",
      "g",  "k",  "h",  "j", "q", "x", "r", "z", "c", "s", "y", "w",
  };
  for (std::string_view ini : kInitials) {
    if (syl.size() >= ini.size() && syl.substr(0, ini.size()) == ini) {
      return {ini, syl.substr(ini.size())};
    }
  }
  return {"", syl};
}

bool isPairIn(std::string_view a,
              std::string_view b,
              const std::pair<std::string_view, std::string_view> *pairs,
              size_t count) {
  for (size_t i = 0; i < count; ++i) {
    if ((a == pairs[i].first && b == pairs[i].second) ||
        (a == pairs[i].second && b == pairs[i].first)) {
      return true;
    }
  }
  return false;
}

bool isFuzzyInitial(std::string_view a, std::string_view b) {
  static constexpr std::pair<std::string_view, std::string_view> kPairs[] = {
      {"zh", "z"}, {"ch", "c"}, {"sh", "s"}, {"n", "l"}, {"f", "h"}, {"r", "l"},
  };
  return isPairIn(a, b, kPairs, std::size(kPairs));
}

bool isAspirationInitial(std::string_view a, std::string_view b) {
  static constexpr std::pair<std::string_view, std::string_view> kPairs[] = {
      {"zh", "ch"}, {"z", "c"}, {"b", "p"}, {"d", "t"}, {"g", "k"}, {"j", "q"},
  };
  return isPairIn(a, b, kPairs, std::size(kPairs));
}

bool isFuzzyFinal(std::string_view a, std::string_view b) {
  static constexpr std::pair<std::string_view, std::string_view> kPairs[] = {
      {"an", "ang"}, {"en", "eng"}, {"in", "ing"}, {"ian", "iang"}, {"uan", "uang"},
  };
  return isPairIn(a, b, kPairs, std::size(kPairs));
}

bool isCloseFinal(std::string_view a, std::string_view b) {
  static constexpr std::pair<std::string_view, std::string_view> kPairs[] = {
      {"u", "uo"},   {"u", "ou"},   {"uo", "ou"},  {"i", "ie"},   {"e", "ei"},
      {"a", "ai"},   {"a", "ao"},   {"en", "un"},  {"in", "vn"},  {"an", "uan"},
      {"ong", "eng"}, {"ia", "ie"}, {"ua", "uo"},  {"ao", "ou"},
  };
  return isPairIn(a, b, kPairs, std::size(kPairs));
}

bool isSonorantInitial(std::string_view ini) {
  return ini.empty() || ini == "y" || ini == "r" || ini == "l" || ini == "w";
}

std::string joinChars(const std::vector<std::string> &chars, size_t start, size_t len) {
  std::string out;
  const size_t end = std::min(chars.size(), start + len);
  out.reserve((end - start) * 3);
  for (size_t i = start; i < end; ++i) out += chars[i];
  return out;
}

std::string replaceRange(const std::vector<std::string> &chars,
                         size_t start,
                         size_t len,
                         std::string_view replacement) {
  std::string out;
  out.reserve(chars.size() * 3 + replacement.size());
  for (size_t i = 0; i < start; ++i) out += chars[i];
  out.append(replacement.data(), replacement.size());
  for (size_t i = start + len; i < chars.size(); ++i) out += chars[i];
  return out;
}

std::string tailUtf8Chars(const std::vector<std::string> &ctxChars, size_t maxChars) {
  if (ctxChars.empty()) return {};
  const size_t start = (ctxChars.size() > maxChars) ? (ctxChars.size() - maxChars) : 0;
  return joinChars(ctxChars, start, ctxChars.size() - start);
}

bool isSingleCharBeforeAspect(const std::vector<std::string> &origChars,
                              const std::vector<std::string> &candChars) {
  if (origChars.size() != candChars.size()) return false;
  size_t diffIdx = origChars.size();
  int diffCount = 0;
  for (size_t i = 0; i < origChars.size(); ++i) {
    if (origChars[i] != candChars[i]) {
      diffIdx = i;
      ++diffCount;
      if (diffCount > 1) return false;
    }
  }
  return diffCount == 1 && diffIdx + 1 < origChars.size() &&
         isExtendedAspectChar(origChars[diffIdx + 1]);
}

std::vector<std::string> splitSpaces(std::string_view sv) {
  std::vector<std::string> out;
  size_t i = 0;
  while (i < sv.size()) {
    while (i < sv.size() && sv[i] == ' ') ++i;
    const size_t start = i;
    while (i < sv.size() && sv[i] != ' ') ++i;
    if (i > start) out.emplace_back(sv.substr(start, i - start));
  }
  return out;
}

}  // namespace

VoiceLmCorrector::VoiceLmCorrector(std::shared_ptr<const VoiceDictLexicon> lexicon,
                                   std::shared_ptr<const VoicePersonalWordPairs> personalPairs,
                                   std::unordered_set<std::string> protectedWords,
                                   ScoreBatchFn scorer,
                                   InVocabFn inVocab)
    : lexicon_(std::move(lexicon)),
      personalPairs_(std::move(personalPairs)),
      protectedWords_(std::move(protectedWords)),
      scorer_(std::move(scorer)),
      inVocab_(std::move(inVocab)) {
  buildNearSyllableMap();
}

float VoiceLmCorrector::acousticCost(std::string_view a, std::string_view b) {
  if (a.empty() || b.empty()) return 9.9f;
  if (a == b) return 0.0f;
  const auto [ia, fa] = splitInitialFinal(a);
  const auto [ib, fb] = splitInitialFinal(b);
  if (ia == ib) {
    if (isFuzzyFinal(fa, fb)) return 0.35f;
    if (isCloseFinal(fa, fb)) return 0.55f;
    return 9.9f;
  }
  if (fa == fb) {
    if (isFuzzyInitial(ia, ib)) return 0.35f;
    if (isAspirationInitial(ia, ib)) return 0.45f;
    return 9.9f;
  }
  if (isFuzzyInitial(ia, ib) && isFuzzyFinal(fa, fb)) return 0.65f;
  if (isFuzzyInitial(ia, ib) && isCloseFinal(fa, fb)) return 0.75f;
  return 9.9f;
}

float VoiceLmCorrector::pairLooseAcousticCost(std::string_view a, std::string_view b) {
  const float c = acousticCost(a, b);
  if (c < 9.0f) return c;
  const auto [ia, fa] = splitInitialFinal(a);
  const auto [ib, fb] = splitInitialFinal(b);
  if (isCloseFinal(fa, fb) && isSonorantInitial(ia) && isSonorantInitial(ib)) {
    return 0.75f;
  }
  return 9.9f;
}

void VoiceLmCorrector::buildNearSyllableMap() {
  nearMap_.clear();
  if (!lexicon_) return;
  const auto &allSyls = lexicon_->allSyllables();
  nearMap_.reserve(allSyls.size());
  for (const std::string &s : allSyls) {
    std::vector<std::pair<std::string, float>> list;
    list.emplace_back(s, 0.0f);
    for (const std::string &t : allSyls) {
      if (t == s) continue;
      const float c = acousticCost(s, t);
      // Generic near-homophone map stays tightly bounded to classic fuzzy pinyin + aspiration.
      if (c <= 0.45f) {
        list.emplace_back(t, c);
      }
    }
    std::sort(list.begin(), list.end(),
              [](const auto &x, const auto &y) {
                if (std::fabs(x.second - y.second) > 1e-6f) return x.second < y.second;
                return x.first < y.first;
              });
    nearMap_.emplace(s, std::move(list));
  }
}

std::vector<VoiceLmCorrector::BaselineSpan> VoiceLmCorrector::segmentBaseline(
    const std::vector<std::string> &chars) const {
  const size_t n = chars.size();
  const float kNegInf = -std::numeric_limits<float>::infinity();
  std::vector<float> dp(n + 1, kNegInf);
  std::vector<int> prev(n + 1, -1);
  std::vector<uint32_t> wtAt(n + 1, 0u);
  dp[0] = 0.0f;

  for (size_t i = 0; i < n; ++i) {
    if (dp[i] == kNegInf) continue;
    if (dp[i] > dp[i + 1]) {
      dp[i + 1] = dp[i];
      prev[i + 1] = static_cast<int>(i);
      wtAt[i + 1] = 0u;
    }
    const size_t maxL = std::min<size_t>(4, n - i);
    for (size_t len = 2; len <= maxL; ++len) {
      const std::string w = joinChars(chars, i, len);
      const uint32_t wt = lexicon_->wordWeight(w);
      if (wt == 0u) continue;
      // Do not let low/mid-weight verb+aspect 2-char entries (e.g. 暗了 wt=103) lock an adjacent
      // misrecognized syllable (e.g. 涨暗了 -> 长按了).
      if (len == 2 && isAspectTailChar(chars[i + 1]) && wt < 5000u) continue;
      const float sc = 4.0f * static_cast<float>(len - 1) + 0.12f * std::log1p(static_cast<float>(wt));
      if (dp[i] + sc > dp[i + len]) {
        dp[i + len] = dp[i] + sc;
        prev[i + len] = static_cast<int>(i);
        wtAt[i + len] = wt;
      }
    }
  }

  std::vector<BaselineSpan> spans;
  int c = static_cast<int>(n);
  while (c > 0) {
    const int p = prev[static_cast<size_t>(c)];
    if (p < 0) break;
    if (c - p >= 2) {
      spans.push_back(BaselineSpan{
          static_cast<size_t>(p),
          static_cast<size_t>(c),
          wtAt[static_cast<size_t>(c)],
      });
    }
    c = p;
  }
  std::reverse(spans.begin(), spans.end());
  return spans;
}

std::vector<std::string> VoiceLmCorrector::resolveSyllables(
    const std::vector<std::string> &chars,
    const std::vector<BaselineSpan> &spans) const {
  std::vector<std::string> syls(chars.size());
  for (size_t i = 0; i < chars.size(); ++i) {
    syls[i] = lexicon_->pinyinOf(chars[i]);
  }
  for (const auto &sp : spans) {
    const std::string w = joinChars(chars, sp.start, sp.end - sp.start);
    const std::string wpy = lexicon_->exactWordPinyin(w);
    if (wpy.empty()) continue;
    const auto parts = splitSpaces(wpy);
    if (parts.size() == sp.end - sp.start) {
      for (size_t k = 0; k < parts.size(); ++k) {
        syls[sp.start + k] = parts[k];
      }
    }
  }
  return syls;
}

std::string VoiceLmCorrector::repairWindow(const std::vector<std::string> &initChars,
                                           const std::string &context) const {
  std::vector<std::string> curChars = initChars;
  std::string cur = joinChars(curChars, 0, curChars.size());
  if (curChars.size() < kMinRunChars) return cur;

  auto maxCoveredBaselineWeight = [](const std::vector<BaselineSpan> &spans, size_t start, size_t end) {
    uint32_t mx = 0u;
    for (const auto &sp : spans) {
      if (sp.start < end && start < sp.end) {
        mx = std::max(mx, sp.weight);
      }
    }
    return mx;
  };

  auto proposalPriority = [](const ProposalMeta &m) -> int {
    if (m.collocated) return 0;
    if (m.fourCharIdiom) return 1;
    if (m.confusionSet && !m.pronounConfusion) return 2;
    return 3;
  };

  for (int round = 0; round < kMaxRoundsPerWindow; ++round) {
    const size_t n = curChars.size();
    const auto baseSpans = segmentBaseline(curChars);
    const auto syls = resolveSyllables(curChars, baseSpans);

    // Mask OOV chars (e.g. `珖` in `晢珖`) & protected personal/manual/contact words so neural LM
    // never reverts them AND never aborts the entire window due to a single rare char.
    std::vector<bool> protMask(n, false);
    if (inVocab_) {
      for (size_t i = 0; i < n; ++i) {
        if (!inVocab_(curChars[i])) protMask[i] = true;
      }
    }
    if (!protectedWords_.empty()) {
      for (size_t i = 0; i < n; ++i) {
        const size_t maxL = std::min<size_t>(6, n - i);
        for (size_t len = 2; len <= maxL; ++len) {
          if (protectedWords_.find(joinChars(curChars, i, len)) != protectedWords_.end()) {
            for (size_t k = i; k < i + len; ++k) protMask[k] = true;
          }
        }
      }
    }

    std::unordered_map<std::string, ProposalMeta> props;
    auto addProp = [&](std::string cand, const std::string &replacement, float cost, int edits,
                       uint32_t ow, uint32_t cw, bool collocated, bool confusionSet = false,
                       bool pronounConfusion = false, bool fourCharIdiom = false) {
      if (cand == cur) return;
      if (inVocab_ && !inVocab_(replacement)) return;
      auto it = props.find(cand);
      if (it == props.end() || cost < it->second.cost ||
          (std::fabs(cost - it->second.cost) <= 1e-6f && collocated && !it->second.collocated)) {
        props[std::move(cand)] = ProposalMeta{
            cost, edits, ow, cw, collocated, confusionSet, pronounConfusion, fourCharIdiom};
      }
    };

    // 1. 2-char windows: exact/near homophone words + collocation-backed phonetic recall.
    for (size_t i = 0; i + 1 < n; ++i) {
      if (protMask[i] || protMask[i + 1]) continue;
      const std::string &sa = syls[i];
      const std::string &sb = syls[i + 1];
      if (sa.empty() || sb.empty()) continue;

      const std::string origW = curChars[i] + curChars[i + 1];
      const uint32_t directOw = lexicon_->wordWeight(origW);
      const uint32_t ow = std::max(directOw, maxCoveredBaselineWeight(baseSpans, i, i + 2));
      const bool exactOnly = (ow > 0u);

      std::vector<std::pair<std::string, float>> exactA = {{sa, 0.0f}};
      std::vector<std::pair<std::string, float>> exactB = {{sb, 0.0f}};
      const auto itA = nearMap_.find(sa);
      const auto itB = nearMap_.find(sb);
      const auto &listA = (!exactOnly && itA != nearMap_.end()) ? itA->second : exactA;
      const auto &listB = (!exactOnly && itB != nearMap_.end()) ? itB->second : exactB;

      for (const auto &[a, ca] : listA) {
        for (const auto &[b, cb] : listB) {
          if (ca > 0.0f && cb > 0.0f) continue;
          const float tc = ca + cb;
          if (tc > 0.45f) continue;
          const auto &hits = lexicon_->topWordsForPinyin(a + " " + b);
          const size_t lim = std::min<size_t>(4, hits.size());
          for (size_t h = 0; h < lim; ++h) {
            const auto &hw = hits[h];
            if (hw.word == origW || hw.weight < 300u) continue;
            if (tc == 0.0f && ow >= 2000u && hw.weight < 1000u) continue;
            const auto wChars = zg::utf8Split(hw.word);
            if (wChars.size() != 2) continue;
            const int edits =
                (wChars[0] != curChars[i] ? 1 : 0) + (wChars[1] != curChars[i + 1] ? 1 : 0);
            addProp(replaceRange(curChars, i, 2, hw.word), hw.word, tc, edits, ow, hw.weight, false);
          }
        }
      }

      // 1b. Collocation-backed phonetic recall (personal bigrams + 4-char dict words + static assoc).
      if (i >= 2) {
        const std::string prev2 = curChars[i - 2] + curChars[i - 1];
        std::vector<std::string> colCands;
        std::unordered_set<std::string> seenCol;
        auto pushCol = [&](const std::vector<std::string> &src) {
          for (const std::string &pw : src) {
            if (pw == origW || !seenCol.insert(pw).second) continue;
            colCands.push_back(pw);
            if (colCands.size() >= 10) break;
          }
        };
        if (personalPairs_) pushCol(personalPairs_->topTwoCharNext(prev2, 2, 8));
        if (colCands.size() < 10) pushCol(lexicon_->fourCharSuffixesForPrefix2(prev2));
        if (colCands.size() < 10) pushCol(lexicon_->assocTwoCharNext(prev2, 12));

        for (const std::string &pw : colCands) {
          std::string pa, pb;
          const std::string ppy = lexicon_->exactWordPinyin(pw);
          if (!ppy.empty()) {
            const auto parts = splitSpaces(ppy);
            if (parts.size() != 2) continue;
            pa = parts[0];
            pb = parts[1];
          } else {
            const auto pChars = zg::utf8Split(pw);
            if (pChars.size() != 2) continue;
            pa = lexicon_->pinyinOf(pChars[0]);
            pb = lexicon_->pinyinOf(pChars[1]);
          }
          if (pa.empty() || pb.empty()) continue;
          const float c1 = pairLooseAcousticCost(sa, pa);
          const float c2 = pairLooseAcousticCost(sb, pb);
          if (c1 <= 0.80f && c2 <= 0.80f && (c1 + c2) <= 1.55f) {
            const auto pChars = zg::utf8Split(pw);
            if (pChars.size() != 2) continue;
            const int edits =
                (pChars[0] != curChars[i] ? 1 : 0) + (pChars[1] != curChars[i + 1] ? 1 : 0);
            const uint32_t cw = std::max(std::max<uint32_t>(lexicon_->wordWeight(pw), 500u),
                                         lexicon_->wordWeight(prev2 + pw));
            addProp(replaceRange(curChars, i, 2, pw), pw, (c1 + c2) * 0.45f, edits, ow, cw, true);
          }
        }
      }
    }

    // 2. 3-char exact homophone standard words.
    for (size_t i = 0; i + 2 < n; ++i) {
      if (protMask[i] || protMask[i + 1] || protMask[i + 2]) continue;
      if (syls[i].empty() || syls[i + 1].empty() || syls[i + 2].empty()) continue;
      const std::string origW = curChars[i] + curChars[i + 1] + curChars[i + 2];
      const uint32_t ow =
          std::max(lexicon_->wordWeight(origW), maxCoveredBaselineWeight(baseSpans, i, i + 3));
      const auto &hits = lexicon_->topWordsForPinyin(syls[i] + " " + syls[i + 1] + " " + syls[i + 2]);
      const size_t lim = std::min<size_t>(3, hits.size());
      for (size_t h = 0; h < lim; ++h) {
        const auto &hw = hits[h];
        if (hw.word == origW || hw.weight < 300u) continue;
        const auto wChars = zg::utf8Split(hw.word);
        if (wChars.size() != 3) continue;
        int edits = 0;
        for (size_t k = 0; k < 3; ++k) {
          if (wChars[k] != curChars[i + k]) ++edits;
        }
        addProp(replaceRange(curChars, i, 3, hw.word), hw.word, 0.0f, edits, ow, hw.weight, false);
      }
    }

    // 2b. 4-char exact & 1-syllable near-homophone idiom proposals.
    for (size_t i = 0; i + 3 < n; ++i) {
      if (protMask[i] || protMask[i + 1] || protMask[i + 2] || protMask[i + 3]) continue;
      if (syls[i].empty() || syls[i + 1].empty() || syls[i + 2].empty() || syls[i + 3].empty()) continue;
      const std::string origW = curChars[i] + curChars[i + 1] + curChars[i + 2] + curChars[i + 3];
      const uint32_t direct4 = lexicon_->wordWeight(origW);
      const auto &exactHits = lexicon_->topWordsForPinyin(
          syls[i] + " " + syls[i + 1] + " " + syls[i + 2] + " " + syls[i + 3]);
      for (size_t h = 0; h < std::min<size_t>(3, exactHits.size()); ++h) {
        const auto &hw = exactHits[h];
        if (hw.word == origW || hw.weight < 300u) continue;
        const auto wChars = zg::utf8Split(hw.word);
        if (wChars.size() != 4) continue;
        int edits = 0;
        for (size_t k = 0; k < 4; ++k) {
          if (wChars[k] != curChars[i + k]) ++edits;
        }
        if (edits < 1 || edits > 3) continue;
        addProp(replaceRange(curChars, i, 4, hw.word), hw.word, 0.0f, edits, direct4, hw.weight,
                false, false, false, true);
      }
      if (direct4 == 0u) {
        const std::string baseSyls[4] = {syls[i], syls[i + 1], syls[i + 2], syls[i + 3]};
        for (size_t p = 0; p < 4; ++p) {
          const auto nit = nearMap_.find(baseSyls[p]);
          if (nit == nearMap_.end()) continue;
          for (const auto &[altSyl, ac] : nit->second) {
            if (ac <= 0.0f || ac > 0.45f) continue;
            std::string altKey;
            for (size_t k = 0; k < 4; ++k) {
              if (k > 0) altKey.push_back(' ');
              altKey += (k == p) ? altSyl : baseSyls[k];
            }
            const auto &nearHits = lexicon_->topWordsForPinyin(altKey);
            for (size_t h = 0; h < std::min<size_t>(2, nearHits.size()); ++h) {
              const auto &hw = nearHits[h];
              if (hw.word == origW || hw.weight < 500u) continue;
              const auto wChars = zg::utf8Split(hw.word);
              if (wChars.size() != 4) continue;
              int edits = 0;
              for (size_t k = 0; k < 4; ++k) {
                if (wChars[k] != curChars[i + k]) ++edits;
              }
              if (edits < 1 || edits > 2) continue;
              addProp(replaceRange(curChars, i, 4, hw.word), hw.word, ac, edits, 0u, hw.weight,
                      false, false, false, true);
            }
          }
        }
      }
    }

    // 3. Single-char exact homophone forming an adjacent standard word + curated confusion-set repairs.
    for (size_t i = 0; i < n; ++i) {
      if (protMask[i]) continue;
      const uint32_t ow = maxCoveredBaselineWeight(baseSpans, i, i + 1);

      if (const auto *group = confusionGroupFor(curChars[i])) {
        const bool isPron = isPronounConfusionChar(curChars[i]);
        for (const std::string &alt : *group) {
          if (alt == curChars[i]) continue;
          float cost = 0.0f;
          if (!(isDeParticleChar(curChars[i]) && isDeParticleChar(alt))) {
            const std::string altSyl = lexicon_->pinyinOf(alt);
            if (syls[i].empty() || syls[i] != altSyl) {
              const float ac = acousticCost(syls[i], altSyl);
              cost = (ac < 1.0f) ? std::min(ac, 0.25f) : 0.25f;
            }
          }
          addProp(replaceRange(curChars, i, 1, alt), alt, cost, 1, ow, 2000u, false, true, isPron,
                  false);
        }
      }

      if (syls[i].empty()) continue;
      const auto &charsForSyl = lexicon_->topCharsForSyllable(syls[i]);
      const size_t lim = std::min<size_t>(8, charsForSyl.size());
      for (size_t k = 0; k < lim; ++k) {
        const std::string &ch = charsForSyl[k];
        if (ch == curChars[i]) continue;
        uint32_t cw = 0u;
        if (i > 0) {
          const uint32_t lw = lexicon_->wordWeight(curChars[i - 1] + ch);
          if (lw >= 300u) cw = std::max(cw, lw);
        }
        if (i + 1 < n) {
          const uint32_t rw = lexicon_->wordWeight(ch + curChars[i + 1]);
          if (rw >= 300u) cw = std::max(cw, rw);
        }
        if (cw == 0u) continue;
        addProp(replaceRange(curChars, i, 1, ch), ch, 0.0f, 1, ow, cw, false);
      }
    }

    if (props.empty()) break;

    std::vector<std::pair<std::string, ProposalMeta>> ranked;
    ranked.reserve(props.size());
    for (auto &kv : props) ranked.emplace_back(kv.first, kv.second);
    std::sort(ranked.begin(), ranked.end(), [&](const auto &a, const auto &b) {
      const int pa = proposalPriority(a.second);
      const int pb = proposalPriority(b.second);
      if (pa != pb) return pa < pb;
      if (std::fabs(a.second.cost - b.second.cost) > 1e-6f) return a.second.cost < b.second.cost;
      if (a.second.origWeight != b.second.origWeight) return a.second.origWeight < b.second.origWeight;
      if (a.second.candWeight != b.second.candWeight) return a.second.candWeight > b.second.candWeight;
      return a.first < b.first;
    });
    if (ranked.size() > kMaxProposalsPerRound) ranked.resize(kMaxProposalsPerRound);

    std::vector<std::string> batch;
    batch.reserve(1 + ranked.size());
    batch.push_back(cur);
    for (const auto &item : ranked) batch.push_back(item.first);

    const std::vector<float> scores = scorer_(context, batch);
    if (scores.size() != batch.size() || !std::isfinite(scores[0])) break;

    const float base = scores[0] * static_cast<float>(n);
    std::string bestCand;
    float bestNet = 0.0f;
    for (size_t idx = 0; idx < ranked.size(); ++idx) {
      const float sc = scores[idx + 1];
      if (!std::isfinite(sc)) continue;
      const auto &meta = ranked[idx].second;
      const float delta = sc * static_cast<float>(n) - base;
      float minDelta = 4.2f;
      if (meta.collocated) {
        minDelta = 4.0f + 1.1f * meta.cost + (meta.origWeight >= 500u ? 0.5f : 0.0f);
      } else if (meta.fourCharIdiom) {
        const float baseIdiom = (meta.origWeight >= 3000u) ? 9.5f : 6.5f;
        minDelta = baseIdiom + 1.8f * meta.cost + (meta.edits >= 3 ? 1.0f : 0.0f);
      } else if (meta.confusionSet) {
        const float baseConf =
            meta.pronounConfusion
                ? 7.5f
                : (meta.origWeight >= 3000u ? 7.8f : (meta.origWeight >= 500u ? 5.2f : 3.8f));
        minDelta = baseConf + 1.5f * meta.cost;
      } else if (meta.cost == 0.0f) {
        minDelta = (meta.origWeight < 300u) ? 3.8f : (meta.origWeight < 3000u ? 5.4f : 7.5f);
        if (meta.edits >= 2) {
          minDelta += (meta.origWeight >= 3000u ? 2.0f : 0.8f);
        }
      } else {
        minDelta = 4.5f + 1.8f * meta.cost;
      }
      if (!meta.collocated && !meta.confusionSet) {
        const auto candChars = zg::utf8Split(ranked[idx].first);
        if (isSingleCharBeforeAspect(curChars, candChars)) {
          minDelta += 2.0f;
        }
      }
      const float net = delta - 2.0f * meta.cost;
      if (delta >= minDelta && net > bestNet) {
        bestNet = net;
        bestCand = ranked[idx].first;
      }
    }

    if (bestCand.empty()) break;
    cur = std::move(bestCand);
    curChars = zg::utf8Split(cur);
  }

  return cur;
}

std::string VoiceLmCorrector::repairRun(const std::vector<std::string> &chars,
                                        const std::string &context) const {
  if (chars.size() < kMinRunChars) return joinChars(chars, 0, chars.size());
  if (chars.size() <= kDirectWindowMaxChars) {
    return repairWindow(chars, context);
  }
  std::vector<std::string> cur = chars;
  const std::vector<std::string> baseCtx = zg::utf8Split(context);
  size_t pos = 0;
  while (pos < cur.size()) {
    const size_t end = std::min(cur.size(), pos + kSlideWindowChars);
    if (end - pos < 4) break;
    std::vector<std::string> winCtx = baseCtx;
    winCtx.insert(winCtx.end(), cur.begin(), cur.begin() + static_cast<ptrdiff_t>(pos));
    std::vector<std::string> winChars(cur.begin() + static_cast<ptrdiff_t>(pos),
                                      cur.begin() + static_cast<ptrdiff_t>(end));
    const std::string repaired = repairWindow(winChars, tailUtf8Chars(winCtx, kMaxContextChars));
    const auto repChars = zg::utf8Split(repaired);
    if (repChars.size() == winChars.size()) {
      for (size_t k = 0; k < repChars.size(); ++k) cur[pos + k] = repChars[k];
    }
    if (end == cur.size()) break;
    pos += kSlideStrideChars;
  }
  return joinChars(cur, 0, cur.size());
}

std::string VoiceLmCorrector::correct(std::string_view text,
                                      std::string_view initialContext) const {
  if (!available() || text.size() < 6) return std::string(text);
  const auto allChars = zg::utf8Split(std::string(text));
  if (allChars.size() < kMinRunChars) return std::string(text);

  std::string out;
  out.reserve(text.size() + 16);
  std::vector<std::string> ctxChars;
  ctxChars.reserve(kMaxContextChars * 2);
  if (!initialContext.empty()) {
    const auto initCtxChars = zg::utf8Split(std::string(initialContext));
    for (const auto &ch : initCtxChars) {
      const uint32_t cp = zg::utf8Codepoint(ch);
      if (isHanBasicCp(cp) || isChineseContextPunct(cp)) {
        ctxChars.push_back(ch);
      }
    }
    if (ctxChars.size() > kMaxContextChars) {
      ctxChars.erase(ctxChars.begin(),
                     ctxChars.end() - static_cast<ptrdiff_t>(kMaxContextChars));
    }
  }

  size_t i = 0;
  while (i < allChars.size()) {
    const uint32_t cp = zg::utf8Codepoint(allChars[i]);
    if (!isHanBasicCp(cp)) {
      out += allChars[i];
      if (isChineseContextPunct(cp)) {
        ctxChars.push_back(allChars[i]);
        if (ctxChars.size() > kMaxContextChars * 2) {
          ctxChars.erase(ctxChars.begin(),
                         ctxChars.end() - static_cast<ptrdiff_t>(kMaxContextChars));
        }
      }
      ++i;
      continue;
    }
    size_t runEnd = i + 1;
    while (runEnd < allChars.size() && isHanBasicCp(zg::utf8Codepoint(allChars[runEnd]))) {
      ++runEnd;
    }
    std::vector<std::string> runChars(allChars.begin() + static_cast<ptrdiff_t>(i),
                                      allChars.begin() + static_cast<ptrdiff_t>(runEnd));
    const std::string repaired =
        (runChars.size() >= kMinRunChars)
            ? repairRun(runChars, tailUtf8Chars(ctxChars, kMaxContextChars))
            : joinChars(runChars, 0, runChars.size());
    out += repaired;
    const auto repChars = zg::utf8Split(repaired);
    ctxChars.insert(ctxChars.end(), repChars.begin(), repChars.end());
    if (ctxChars.size() > kMaxContextChars * 2) {
      ctxChars.erase(ctxChars.begin(),
                     ctxChars.end() - static_cast<ptrdiff_t>(kMaxContextChars));
    }
    i = runEnd;
  }
  return out;
}

}  // namespace zg::speech
