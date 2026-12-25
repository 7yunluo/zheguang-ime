// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 「智能预测」联合打分器：BERT 字级 logits、词典边界保护与按键/语音距离联合重打分。
#ifndef ZG_CORE_SENTENCE_GUESS_SCORER_H_
#define ZG_CORE_SENTENCE_GUESS_SCORER_H_

#include <cstdint>
#include <functional>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

#include "core/guess_model.h"
#include "core/types.h"

namespace zg {

/** 词库中某音节串对应的词条与权重（供 V5 键盘邻键词格召回使用）。 */
struct GuessSyllableWord {
  std::string word;
  uint64_t weight = 0;
};

/** 单字规范无声调全拼读音表与音节词格索引，从随包 `zheguang_pinyin_26.dict.yaml` 单次扫描构建。 */
class CharReadings {
 public:
  static CharReadings &instance();

  bool loadFromDictBuffer(std::string_view data);
  bool loaded() const { return loaded_; }

  std::vector<std::string> readingsOf(uint32_t codepoint) const;
  /** 返回某规范无声调音节按词库词频排序的前 [maxCount] 个常用单汉字。 */
  std::vector<std::string> topCharsForSyllable(const std::string &syllable,
                                               size_t maxCount = 24) const;
  /** 返回规范无声调音节串（空格分隔，2~4 字）按词频排序的前 [maxCount] 个词条。 */
  std::vector<GuessSyllableWord> wordsForSyllables(const std::string &sylKey,
                                                   size_t maxCount = 6) const;

 private:
  std::unordered_map<uint32_t, std::vector<std::string>> table_;
  std::unordered_map<std::string, std::vector<std::string>> syllableToChars_;
  std::unordered_map<std::string, std::vector<GuessSyllableWord>> wordsBySyllables_;
  bool loaded_ = false;
};

struct GuessTokenChoice {
  std::string ch;
  float logProb = -20.0f;
};

struct GuessPositionLogits {
  float origLogProb = -20.0f;
  bool collapsedNonHan = false;
  std::vector<GuessTokenChoice> topK;
};

struct SentenceGuessRequest {
  std::string candidate;
  std::string rawInput;
  std::string reading;
  std::string precedingContext;
  std::string rightContext;
  std::string schema = "zheguang_pinyin";
  bool doublePinyin = false;
  bool traditional = false;
  std::set<std::string> protectedWords;
};

struct SentenceGuessResult {
  std::string text;
  double score = 0.0;
  int edits = 0;
};

struct EncodedGuessInput {
  std::vector<int64_t> inputIds;
  std::vector<int64_t> attentionMask;
  std::vector<int64_t> tokenTypeIds;
  size_t candidateOffset = 1;
  std::vector<std::string> simplifiedChars;
  std::string simplifiedCandidate;
};

using ReadingsProviderFn = std::function<std::vector<std::string>(uint32_t)>;
using WordExistsFn = std::function<bool(const std::string &)>;

struct GuessSpanLogits {
  size_t startIndex = 0;
  GuessPositionLogits first;
  GuessPositionLogits second;
};

/** 阶段一（CSC / 词库）产出的单个候选改写整句，交由阶段二 msime 重排模型终审。 */
struct GuessProposal {
  std::string text;
  double totalKeyCost = 0.0;
  int edits = 0;
  double lexAdj = 0.0;
  double cscConfidence = 0.0;
  CandidateSource source = CandidateSource::MacBert;
  bool trustedDictionaryHit = false;
};

/** 阶段二 msime 终审的详细结果（保留最优增量与拒绝原因，便于 trace 与评测统计）。 */
struct GuessRerankSelection {
  std::optional<SentenceGuessResult> result;
  double bestDelta = 0.0;
  std::optional<GuessProposal> winningProposal;
  std::string rejectedReason;
};

/** 快速前置门禁：满足 ≥2 个音节与 ≥2 个汉字且长度在窗口内才异步触发。 */
bool shouldTriggerSentenceGuess(const std::string &rawInput,
                                const std::string &candidate,
                                bool doublePinyin);

/** 截取光标前最近一段从句内上文（遇句末标点截断，转简体）。 */
std::string extractTrailingGuessContext(
    const std::string &preceding, int maxChars = kGuessMaxContextChars);

/** 编成 `[CLS] + context + candidate (+ 。) + [SEP]` 单字 BERT 序列。 */
EncodedGuessInput encodeSentenceGuessInput(const BertVocab &vocab,
                                           const std::string &candidate,
                                           const std::string &precedingContext,
                                           bool appendTrailingPeriod = true);

/**
 * 从单个位置的词表 logits 向量中计算汉字子词表 log-softmax，
 * 提取原字对数概率、非汉字坍缩标记以及全局 Top-64 单汉字候选。
 */
GuessPositionLogits extractGuessPositionTopK(const float *logitsRow,
                                             size_t vocabDim,
                                             int32_t origTokenId,
                                             const BertVocab &vocab,
                                             int topK = 12,
                                             float minExtraGain = 1.0f);

/**
 * 计算受保护汉字掩码：覆盖 ≥3 字词库专名/常用词（如「明日方舟」「王者荣耀」）
 * 以及用户自定义保护词中的每个位置，防止语言模型误改专有名词。
 */
std::vector<bool> computeGuessProtectedMask(
    const std::vector<std::string> &simplifiedChars,
    const std::set<std::string> &protectedWords = {},
    const WordExistsFn &wordExistsFn = {});

/** 从首轮预测中筛选置信度偏低或坍缩到非汉字标记的可疑汉字下标，供二阶段 `[MASK]` 批量探测。 */
std::vector<size_t> selectSuspiciousGuessPositions(
    const std::vector<std::string> &simplifiedChars,
    const std::vector<GuessPositionLogits> &pass1Positions,
    size_t maxPositions = 3,
    const std::vector<bool> &protectedMask = {});

/** 从可疑位置中挑出最多 [maxSpans] 个相邻双字跨度 `(i, i+1)`，用于二阶段 `[MASK][MASK]` 词级纠错。 */
std::vector<size_t> selectSuspiciousGuessSpans(
    const std::vector<std::string> &simplifiedChars,
    const std::vector<size_t> &suspicious,
    const std::vector<bool> &protectedMask = {},
    size_t maxSpans = 2);

/** 计算两个规范无声调音节之间的最小按键/近音代价。 */
double guessSyllablePairCost(const std::string &src, const std::string &alt,
                             bool doublePinyin, const std::string &schemaId);

/** 计算当前位置替换为 [altReadings] 所需的最小按键/近音代价。 */
double guessKeystrokeCost(const std::string &typedSyl,
                          const std::vector<std::string> &origReadings,
                          const std::vector<std::string> &altReadings,
                          bool doublePinyin, const std::string &schemaId);

/** 联合打分输出最终预测整句（与 Android `SentenceGuessScorer.score` 算法一致）。 */
std::optional<SentenceGuessResult> scoreSentenceGuess(
    const SentenceGuessRequest &request,
    const std::vector<GuessPositionLogits> &positions,
    const ReadingsProviderFn &readingsFn = {},
    bool maskPass = false,
    const WordExistsFn &wordExistsFn = {});

/** 评估二阶段 `[MASK][MASK]` 双字跨度，识别强耦合双字误打（如「挑起→天气」）并要求结果成词。 */
std::optional<SentenceGuessResult> scoreSentenceGuessSpans(
    const SentenceGuessRequest &request,
    const std::vector<GuessSpanLogits> &spans,
    const ReadingsProviderFn &readingsFn = {},
    const WordExistsFn &wordExistsFn = {});

/** 阶段一（V4 双模型模式）：宽松召回 Pass 1 候选改写整句（单字及双字组合）。 */
std::vector<GuessProposal> proposeSentenceGuessPass1(
    const SentenceGuessRequest &request,
    const std::vector<GuessPositionLogits> &positions,
    const ReadingsProviderFn &readingsFn = {},
    const WordExistsFn &wordExistsFn = {});

/** 阶段一（V4 双模型模式）：宽松召回二阶段单字 `[MASK]` 与双字 `[MASK][MASK]` 候选改写整句。 */
std::vector<GuessProposal> proposeSentenceGuessPass2(
    const SentenceGuessRequest &request,
    const std::vector<GuessPositionLogits> &singleMaskPositions,
    const std::vector<GuessSpanLogits> &spans,
    const ReadingsProviderFn &readingsFn = {},
    const WordExistsFn &wordExistsFn = {});

/** 阶段一（零模型延迟）：对非保护位按同音高频字探测能新成 2～4 字词库词的改写（外卖/奶茶/游戏名纠错）。 */
std::vector<GuessProposal> proposeHomophoneLexiconCandidates(
    const SentenceGuessRequest &request,
    const ReadingsProviderFn &readingsFn = {},
    const WordExistsFn &wordExistsFn = {});

using SyllableWordsProviderFn =
    std::function<std::vector<GuessSyllableWord>(const std::string &)>;

/**
 * 阶段一（V5 零模型延迟键盘词格召回）：
 * 基于真实双拼原始键码或全拼音节，在 2 字（及 3~4 字专名）滑动窗口内生成同音词、
 * 单键邻键/模糊音词替换以及分词错位回补（如「明廷→明天」「挑起→天气」「匿名听→你明天」「河北奶茶→喝杯奶茶」），
 * 按窗口均衡配额输出，避免高频词挤占其他窗口的候选名额。
 */
std::vector<GuessProposal> proposeKeyboardLatticeCandidates(
    const SentenceGuessRequest &request,
    const ReadingsProviderFn &readingsFn = {},
    const WordExistsFn &wordExistsFn = {},
    const SyllableWordsProviderFn &wordsProviderFn = {});

/**
 * 阶段二（V4 双模型终审）：结合 `msime` 现代中文重排模型输出的每字平均对数概率
 * （`meanLogProbs[0]` 为原句，`meanLogProbs[1..K]` 对应 `proposals[0..K-1]`）
 * 与按键代价、词典边界加分，选出最优预测整句。
 */
std::optional<SentenceGuessResult> selectBestRerankedGuess(
    const SentenceGuessRequest &request,
    const std::vector<GuessProposal> &proposals,
    const std::vector<float> &meanLogProbs);

/** 保留既有全部数值阈值，返回最优增量、胜出提案与拒绝原因。 */
GuessRerankSelection selectBestRerankedGuessDetailed(
    const SentenceGuessRequest &request,
    const std::vector<GuessProposal> &proposals,
    const std::vector<float> &meanLogProbs);

}  // namespace zg

#endif  // ZG_CORE_SENTENCE_GUESS_SCORER_H_
