// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 候选在应用层流动的公共类型。
#ifndef ZG_CORE_TYPES_H_
#define ZG_CORE_TYPES_H_

#include <cstdint>
#include <map>
#include <sstream>
#include <string>
#include <vector>

namespace zg {

/** 候选来源枚举（用于调试、评测与门控；不单独决定能否参与重排）。 */
enum class CandidateSource {
  RimeDictionary,
  RimeLattice,
  RimeCorrected,
  UserPinned,
  UserLearned,
  QuickPhrase,
  AssociationCompletion,
  PredictionPersonal,
  MacBert,
  KeyboardLattice,
  HomophoneLexicon,
};

inline const char *candidateSourceName(CandidateSource source) {
  switch (source) {
    case CandidateSource::RimeDictionary:
      return "RIME_DICTIONARY";
    case CandidateSource::RimeLattice:
      return "RIME_LATTICE";
    case CandidateSource::RimeCorrected:
      return "RIME_CORRECTED";
    case CandidateSource::UserPinned:
      return "USER_PINNED";
    case CandidateSource::UserLearned:
      return "USER_LEARNED";
    case CandidateSource::QuickPhrase:
      return "QUICK_PHRASE";
    case CandidateSource::AssociationCompletion:
      return "ASSOCIATION_COMPLETION";
    case CandidateSource::PredictionPersonal:
      return "PREDICTION_PERSONAL";
    case CandidateSource::MacBert:
      return "MACBERT";
    case CandidateSource::KeyboardLattice:
      return "KEYBOARD_LATTICE";
    case CandidateSource::HomophoneLexicon:
      return "HOMOPHONE_LEXICON";
  }
  return "UNKNOWN";
}

/** 协同重排运行模式（用于四组对照评测与灰度切换）。 */
enum class RerankMode {
  BaselineRime,
  CurrentMsime,
  CoordinatedV1,
  CoordinatedV2,
  MsimeOff,
};

inline const char *rerankModeName(RerankMode mode) {
  switch (mode) {
    case RerankMode::BaselineRime:
      return "baseline_rime";
    case RerankMode::CurrentMsime:
      return "current_msime";
    case RerankMode::CoordinatedV1:
      return "coordinated_v1";
    case RerankMode::CoordinatedV2:
      return "coordinated_v2";
    case RerankMode::MsimeOff:
      return "msime_off";
  }
  return "current_msime";
}

/** 随候选在装配与重排链路间传递的统一证据对象。 */
struct CandidateEvidence {
  std::string text;
  std::string spelling;
  int originalIndex = -1;
  CandidateSource source = CandidateSource::RimeLattice;
  bool coversWholeInput = false;
  bool corrected = false;
  bool trustedDictionaryHit = false;
  uint64_t dictionaryWeight = 0;
  bool userPinned = false;
  bool userLearned = false;
  bool completion = false;
  int userLearnedCount = 0;
  float editCost = 0.0f;
  bool fuzzyMatched = false;
  uint64_t readingWeight = 0;
  uint64_t maxWordWeight = 0;
  bool ctxCompoundReadingMatch = false;
};

using CandidateEvidenceList = std::vector<CandidateEvidence>;

/** 单次重排的结构化 trace（生产环境仅在诊断开关打开时格式化输出）。 */
struct RerankTrace {
  std::string rerankKind = "composition";
  size_t contextChars = 0;
  size_t candidateCount = 0;
  size_t eligibleCount = 0;
  bool trustedTop = false;
  bool pinnedTop = false;
  bool modelCalled = false;
  std::string modelResult = "skipped";
  CandidateSource winnerSource = CandidateSource::RimeLattice;
  bool hasWinnerSource = false;
  int winnerOriginalRank = 0;
  int64_t evidenceUs = 0;
  int64_t modelUs = 0;
  int64_t totalUs = 0;
  bool trustedTopChanged = false;
  bool untrustedOverTrusted = false;
  bool pinnedChanged = false;
  bool correctedPromoted = false;
  std::map<std::string, int> beforeSources;
  std::map<std::string, int> afterSources;

  std::string formatTrace() const {
    std::ostringstream os;
    auto fmtSources = [](const std::map<std::string, int> &m) {
      std::string out;
      for (const auto &[k, v] : m) {
        if (!out.empty()) out.push_back(',');
        out += k;
        out.push_back(':');
        out += std::to_string(v);
      }
      return out;
    };
    os << "rerank_kind=" << rerankKind
       << " context_chars=" << contextChars
       << " candidate_count=" << candidateCount
       << " eligible_count=" << eligibleCount
       << " trusted_top=" << (trustedTop ? "true" : "false")
       << " model_called=" << (modelCalled ? "true" : "false")
       << " model_result=" << modelResult
       << " winner_source=" << (hasWinnerSource ? candidateSourceName(winnerSource) : "NONE")
       << " winner_original_rank=" << winnerOriginalRank;
    if (!beforeSources.empty()) {
      os << " before_sources=" << fmtSources(beforeSources);
    }
    if (!afterSources.empty()) {
      os << " after_sources=" << fmtSources(afterSources);
    }
    os << " evidence_us=" << evidenceUs
       << " model_us=" << modelUs
       << " total_us=" << totalUs;
    return os.str();
  }
};

/** 一条候选：词面、拼音注释、rime 侧全局序号（用来回指选词）、是否算生僻，以及是否由内核纠错产出。 */
struct Candidate {
  std::string text;
  std::string comment;
  int index = -1;
  bool rare = false;
  bool corrected = false;
  bool guessed = false;
  int correctedConsumed = -1;
  CandidateSource source = CandidateSource::RimeLattice;
  bool coversWholeInput = false;
  bool trustedDictionaryHit = false;
  uint64_t dictionaryWeight = 0;
  bool userPinned = false;
  bool userLearned = false;
  bool completion = false;
  /** 实际要上屏的完整文本（为空时等同于 text；快捷短语用它区分 24 字单行预览与多行/长文本原文）。 */
  std::string commitText;
  int userLearnedCount = 0;

  const std::string &effectiveCommitText() const {
    return commitText.empty() ? text : commitText;
  }
};

using Candidates = std::vector<Candidate>;

}  // namespace zg

#endif  // ZG_CORE_TYPES_H_
