// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 与 Android 端语义一致的候选证据门控、上下文提取与协同重排器。
#ifndef ZG_CORE_CANDIDATE_GATE_H_
#define ZG_CORE_CANDIDATE_GATE_H_

#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "core/types.h"

namespace zg {

constexpr size_t kRerankerMaxContextChars = 64;
constexpr size_t kRerankerMaxPool = 8;
constexpr size_t kRerankerMaxCompletions = 2;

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

/** 清洗原始编码（全拼去除分隔符，微软双拼保留 `;`）。 */
std::string cleanRawCodeForGate(const std::string &rawInput,
                                bool doublePinyin,
                                const std::string &schemaId);

/** 判断候选是否完整覆盖当前输入编码（不采用字数近似；支持按开关启闭简拼匹配）。 */
bool candidateCoversWholeInput(const std::string &candidateText,
                               const std::string &spelling,
                               const std::string &rawInput,
                               bool doublePinyin,
                               const std::string &schemaId,
                               bool corrected = false,
                               int correctedConsumed = -1,
                               const std::string &correctedSourceCode = {},
                               bool allowAbbreviation = false);

/** 可信词典命中判定：完整覆盖、未纠错、非补词且命中词典。 */
bool isTrustedDictionaryHit(const std::string &text,
                            bool coversWholeInput,
                            bool corrected,
                            bool completion,
                            bool dictExists,
                            uint64_t dictWeight = 0);

/** 校验候选文本是否允许送入 MSIME（长度、常见汉字、非拉丁/表情、非保护词、词表内）。 */
bool isEligibleCandidateText(
    const std::string &text,
    const std::unordered_set<std::string> &protectedWords = {},
    const std::function<bool(const std::string &)> &inVocab = nullptr);

/** 与 Android `CandidateGate.shouldRerank` 1:1 对齐的门控决策（v2 支持跨读音与无上文 N-best 整句消歧）。 */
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

/**
 * 基于统一证据与门控策略执行候选重排：
 * - 完整保留移动后每个 Candidate 的原始 `index`（Rime 选词索引）；
 * - 保持与 Android 一致的 4 种模式、Rule 5 纠错首位保护、Rule 10 同分稳定排序及表情锚定；
 * - 支持跨读音（简拼/模糊音/纠错/N-best 整句）竞争、无上文长句消歧及 Topic/Regret/AppWords 附加增益。
 */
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

}  // namespace zg

#endif  // ZG_CORE_CANDIDATE_GATE_H_
