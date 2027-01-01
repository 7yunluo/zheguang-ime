// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 跨平台统一的候选证据门控、上下文提取与协同重排器（桌面端与 Android 共享单一真源）。
#ifndef ZG_CORE_CANDIDATE_GATE_H_
#define ZG_CORE_CANDIDATE_GATE_H_

#include <cstddef>
#include <cstdint>
#include <functional>
#include <set>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "core/contextual_regret.h"
#include "core/types.h"
#include "core/wordset.h"

namespace zg {

constexpr size_t kRerankerMaxContextChars = 64;
constexpr size_t kRerankerMaxCandidateChars = 48;
constexpr size_t kRerankerMaxPool = 8;
constexpr size_t kRerankerMaxCompletions = 2;
constexpr uint64_t kHighWeightProperNounLock = 10000;

enum class GateInputKind {
  FullPinyin,
  DoublePinyin,
  NineKey,
  Other,
};

using CandidateScoreFn = std::function<std::vector<float>(
    const std::string &context, const std::vector<std::string> &texts)>;
using CandidateCompletionFn = std::function<std::vector<std::string>(
    size_t maxCompletions, bool collocationOnly)>;

struct CandidateGateDecision {
  bool shouldCallModel = false;
  bool lockTopSlot = false;
  bool allowCompletions = false;
  std::vector<size_t> eligibleIndices;
  bool trustedTop = false;
  bool pinnedTop = false;
  bool hasTrustedExactHit = false;
  std::string reason;
  bool hardLockTop = false;
  bool collocationOnlyCompletions = false;
  bool allowLatticeChallenge = false;
  bool crossReadingEnabled = false;
};

struct CandidateGateOptions {
  std::unordered_set<std::string> protectedWords;
  std::function<bool(const std::string &)> inVocab;
  size_t maxPool = kRerankerMaxPool;
  bool tieredMode = false;
  std::string rawInput;
  GateInputKind inputKind = GateInputKind::FullPinyin;
  std::string doublePinyinSchema = "zheguang_flypy";
  std::set<std::string> fuzzyIds;
  bool allowCrossReading = false;
  bool allowZeroContextNBest = false;
  bool allowLatticeOverTrusted = false;
  bool allowAbbreviation = false;
  const WordSet *wordSet = nullptr;
};

struct CandidateRerankOptions {
  RerankMode mode = RerankMode::CoordinatedV2;
  std::unordered_set<std::string> protectedWords;
  std::function<bool(const std::string &)> inVocab;
  CandidateCompletionFn completionFn;
  bool traditional = false;
  std::string rawInput;
  GateInputKind inputKind = GateInputKind::FullPinyin;
  std::string doublePinyinSchema = "zheguang_flypy";
  std::set<std::string> fuzzyIds;
  bool allowCrossReading = false;
  bool allowZeroContextNBest = false;
  bool allowLatticeOverTrusted = false;
  bool allowAbbreviation = false;
  bool allowCompletions = true;
  std::unordered_map<std::string, float> extraBoosts;
  std::unordered_map<std::string, float> explicitRegretBoosts;
  const WordSet *wordSet = nullptr;
};

/** 合并两段可能首尾重叠的 UTF-8 文本（如编辑器前文与本会话连续上屏文本）。 */
std::string mergeOverlappingContext(const std::string &left,
                                    const std::string &right);

/** 提取末尾最多 maxChars 个简体常见汉字（遇句末标点截断，私密/禁学习返回空串）。 */
std::string extractContextForReranker(
    const std::string &editorContext,
    const std::string &recentChinese = {},
    const std::string &pickedText = {},
    bool privateInput = false,
    bool noPersonalized = false,
    size_t maxChars = kRerankerMaxContextChars,
    const std::function<bool(const std::string &)> &isKnownChar = nullptr);

/** 提取光标右侧最多 maxChars 个连续简体常见汉字（遇标点/空格/非汉字即停，供双向重排使用）。 */
std::string extractRightContextForReranker(
    const std::string &rightContext,
    bool privateInput = false,
    bool noPersonalized = false,
    size_t maxChars = 4,
    const std::function<bool(const std::string &)> &isKnownChar = nullptr);

/** 规整拼音串为小写、音节以单引号分隔的形式。 */
std::string normalizeCandidateSpelling(const std::string &spelling);

/** 清洗原始编码（全拼去除分隔符，微软双拼保留 `;`，九键保留 `0-9`）。 */
std::string cleanRawCodeForGate(const std::string &rawInput,
                                bool doublePinyin,
                                const std::string &schemaId);

std::string cleanRawCodeForGateKind(const std::string &rawInput,
                                    GateInputKind inputKind,
                                    const std::string &schemaId = "zheguang_flypy");

/** 判断候选是否完整覆盖当前输入编码（不采用字数近似；支持全拼/双拼/九键、模糊音与简拼）。 */
bool candidateCoversWholeInput(const std::string &candidateText,
                               const std::string &spelling,
                               const std::string &rawInput,
                               bool doublePinyin,
                               const std::string &schemaId,
                               bool corrected = false,
                               int correctedConsumed = -1,
                               const std::string &correctedSourceCode = {},
                               bool allowAbbreviation = false);

bool candidateCoversWholeInputEx(const std::string &candidateText,
                                 const std::string &spelling,
                                 const std::string &rawInput,
                                 GateInputKind inputKind,
                                 const std::string &schemaId = "zheguang_flypy",
                                 bool corrected = false,
                                 int correctedConsumed = -1,
                                 const std::string &correctedSourceCode = {},
                                 const std::set<std::string> &fuzzyIds = {},
                                 bool allowAbbreviation = false);

/** 跨读音输入等价门控（精确同音、简拼、模糊音、九键同数字与显式 editCost 纠错）。 */
bool matchesInputEquivalence(const CandidateEvidence &ev,
                             const std::string &normalizedExpected,
                             const std::string &rawInput = {},
                             GateInputKind inputKind = GateInputKind::FullPinyin,
                             const std::string &schemaId = "zheguang_flypy",
                             const std::set<std::string> &fuzzyIds = {},
                             bool allowCrossReading = false,
                             bool allowAbbreviation = false);

/** 可信词典命中判定：完整覆盖、未纠错、非补词且命中词典。 */
bool isTrustedDictionaryHit(const std::string &text,
                            bool coversWholeInput,
                            bool corrected,
                            bool completion,
                            bool dictExists,
                            uint64_t dictWeight = 0);

/** 校验候选文本是否允许送入重排器（长度、常见汉字、非拉丁/表情、非保护词、词表内）。 */
bool isEligibleCandidateText(
    const std::string &text,
    const std::unordered_set<std::string> &protectedWords = {},
    const std::function<bool(const std::string &)> &inVocab = nullptr);

/** 统一门控决策（完整选项版，支持桌面端与 Android 全特性）。 */
CandidateGateDecision evaluateCandidateGateEx(
    const CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    const CandidateGateOptions &options);

/** 与历史桌面端签名兼容的门控决策重载。 */
CandidateGateDecision evaluateCandidateGate(
    const CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    const std::unordered_set<std::string> &protectedWords = {},
    const std::function<bool(const std::string &)> &inVocab = nullptr,
    size_t maxPool = kRerankerMaxPool,
    bool tieredMode = false,
    bool allowCrossReading = false,
    bool allowZeroContextNBest = false);

/** 统一协同重排入口（完整选项版）。 */
RerankTrace rerankCandidatesWithGateEx(
    Candidates &candidates,
    CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    const CandidateScoreFn &scoreFn,
    const CandidateRerankOptions &options);

/** 与历史桌面端签名兼容的重排入口重载。 */
RerankTrace rerankCandidatesWithGate(
    Candidates &candidates,
    CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &expectedReading,
    RerankMode mode,
    const CandidateScoreFn &scoreFn,
    const std::unordered_set<std::string> &protectedWords = {},
    const std::function<bool(const std::string &)> &inVocab = nullptr,
    const CandidateCompletionFn &completionFn = nullptr,
    bool traditional = false,
    bool allowCrossReading = false,
    bool allowZeroContextNBest = false,
    const std::unordered_map<std::string, float> &extraBoosts = {},
    const std::unordered_map<std::string, float> &explicitRegretBoosts = {});

/** 过滤环境主题/应用软加分，防止残缺前缀或空上文停用词不对称劫持首位。 */
std::unordered_map<std::string, float> filterAmbientBoosts(
    const CandidateEvidenceList &evidences,
    const std::unordered_map<std::string, float> &rawBoosts,
    const std::string &context,
    bool completeInput,
    bool topIsStopWord = false);

/** 离线/跳过神经重排时的悔恨表安全重排入口（对齐 Android CandidateGate.rerankWithRegret）。 */
CandidateEvidenceList rerankWithRegret(
    const ContextualRegret &regret,
    const CandidateEvidenceList &evidences,
    const std::string &context,
    const std::string &code,
    bool completeInput,
    int64_t nowSec = 0);

}  // namespace zg

#endif  // ZG_CORE_CANDIDATE_GATE_H_
