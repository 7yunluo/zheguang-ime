// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 候选的长度裁剪、表情挂回、生僻字后置、用户词置顶与屏蔽过滤。
#ifndef ZG_PORT_SHAPE_H_
#define ZG_PORT_SHAPE_H_

#include <cstdint>
#include <functional>
#include <map>
#include <set>
#include <string>
#include <vector>

#include "core/types.h"

namespace zg {

/** 长度裁剪后至少要留几条「不超长」的候选才算可信。 */
constexpr int kMinShaped = 3;

/** 多音节输入下最多保留几条原生多字词（用户词与学习词不计入上限）。 */
constexpr int kMaxNativeWords = 12;

/** 超长前缀补全候选最多保留几条。 */
constexpr int kMaxOverWords = 4;

/** 自动学习词永久加分上限与饱和拐点（与 Android UserPriorityOrder 对齐）。 */
constexpr double kLearnedBoostMax = 4.0;
constexpr double kLearnedBoostPivot = 2.0;

/** 一条参与候选栏个人排序的自动学习/导入用户词。 */
struct LearnedCandidate {
  std::string word;
  int count = 0;
  int64_t recentAt = 0;
  double score = 0.0;
  bool exactMatch = true;
};

/** 个人学习词排序选项：残缺前缀保护与可选系统词典权重查询器。 */
struct LearnedRankOptions {
  bool incompletePrefix = false;
  std::function<int64_t(const std::string &)> systemWeightOf;
};

/** 按永久选中次数计算饱和加分，不随时间衰减。 */
double permanentLearnedBoost(int count);

/** 候选字数不超过 expectedSyllables；含非汉字字符的候选一律算「不超长」。 */
bool candidateFitsLength(const std::string &text, int expectedSyllables);

/** 不超长的在前、超长的整体挪后面，不删候选；前段不足 kMinShaped 条时原样返回。 */
Candidates shapeByLength(Candidates items, int expectedSyllables);

/** 裁剪后还剩几条「不超长」的候选，调用方据此判断是否要往后多读。 */
int shapedCount(const Candidates &items, int expectedSyllables);

/** 整条都由表情与符号区字符组成（汉字混进去就不算）。 */
bool isEmoji(const std::string &text);

/** 表情候选从它那个词后面摘出来，按词面归类（保留原始 Candidate 及 rime index）。 */
struct EmojiSplit {
  Candidates words;                              // 不含表情候选
  std::map<std::string, Candidate> emojiByWord;  // 词面 → 表情候选（含原始 rime index）
};

/** 摘出表情候选；表情前面没有词就丢掉，同一个词只留第一条表情。 */
EmojiSplit splitEmoji(const Candidates &items);

/** 排完序把表情挂回它那个词后面，整表只挂一条；词不在了就不挂。 */
Candidates attachEmoji(Candidates items, const std::map<std::string, Candidate> &emojiByWord);

/** 生僻字候选整体后置：命中常用字表或用户词的留在前段，其余挪后面，顺序稳定。 */
Candidates partitionRare(Candidates items, const std::set<std::string> &commonChars,
                         const std::set<std::string> &userWords);

/**
 * 按平滑对数几率效用调整学习词与系统候选顺序（兼顾首位肌肉记忆保护与第 2 位热槽）：
 * - 30 分钟近期热槽仅作第 2 位热槽或同分打破器，绝不越过更高长期效用的守擂词劫持第 1 位；
 * - 词典已加载或传入 systemWeightOf 时，未学高频系统词与学习词在同一效用标尺下公平竞争；
 * - 残缺前缀查询（incompletePrefix 或 !exactMatch，如双拼 3 键 uih）严禁靠热槽/余温/OOV 劫持第 1 位，
 *   也禁止低次 OOV 词抢在常见系统词前。
 */
Candidates rankWithLearnedBoost(Candidates items,
                                const std::vector<LearnedCandidate> &learned,
                                const LearnedRankOptions &options = {});

/** 用户词置顶：priorityWords 按给定顺序提到最前，其余保持原序并去重。 */
Candidates promote(Candidates items, const std::vector<std::string> &priorityWords);

/** 屏蔽过滤：词面或它的简体形式在 blocked 里就摘掉。 */
Candidates filterBlocked(Candidates items, const std::set<std::string> &blocked,
                         const std::function<std::string(const std::string &)> &toSimplified);

/** 限制原生词库的同音多字词与超长补全数量；单字、用户词与学习词不受限制。 */
Candidates trimNativeCandidates(Candidates items, int expectedSyllables,
                                const std::set<std::string> &userWords);

}  // namespace zg

#endif  // ZG_PORT_SHAPE_H_
