// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 智能纠错：按打错的种类生成编码变体，并把探测到的纠正候选并进原候选。
#ifndef ZG_ENGINE_CORRECTION_H_
#define ZG_ENGINE_CORRECTION_H_

#include <functional>
#include <string>
#include <vector>

#include "core/types.h"

namespace zg {

/** 打错的种类，设置里按种类分开开关。 */
enum class CorrectionKind { Neighbor, Transposition, Extra, Omission };

/** 标准键盘上与该键相邻的字母，按距离从近到远排列。 */
const std::vector<char> &neighborKeys(char key);
bool isNeighborLetter(char before, char after);
/** 返回两个按键在标准 QWERTY 键盘上的归一化距离罚分（同键 0，近邻 ~0.6..1.1，非邻键 2.0）。 */
double neighborDistancePenalty(char before, char after);

/** 要试哪几种错法；doublePinyin 表示输入是双拼码，按当前双拼方案键位判合法性。 */
struct CorrectionOptions {
  bool neighbor = true;
  bool transposition = true;
  bool extra = true;
  bool omission = true;
  bool doublePinyin = false;
  std::string schema;  // 双拼方案 id（空串按小鹤 zheguang_flypy 兜底，兼容旧调用方）
};

/** 一条要喂给引擎的变体编码与它的来路。 */
struct CorrectionVariant {
  std::string code;
  CorrectionKind kind;
};

/** 按优先级生成变体编码，不含原码本身；同一个码只出现一次。 */
std::vector<CorrectionVariant> correctionVariants(const std::string &input,
                                                  const CorrectionOptions &options);

/** 把纠正候选并进原候选：原候选顺序不动，纠正候选按变体顺序接在其后，同一个词只留一次。 */
Candidates applyCorrection(const Candidates &original, const std::string &input,
                           const CorrectionOptions &options,
                           const std::function<Candidates(const std::string &code)> &probe);

/** 整个输入能否切成合法音节（n、m、ng 这类单字母音节也算）。 */
bool splitsAsPinyin(const std::string &input);

/** 切出来的每个音节都是两个字母以上（a / e / o 除外），用来把乱码和读得通的输入分开。 */
bool strictPinyinSplits(const std::string &input);

/** 这串读音能否解释整串输入：末音节打了一半、剩余部分还读得下去，或者整串是简拼。 */
bool spellingReads(const std::string &spelling, const std::string &input);

/** 把 26 键相邻键映射编成给 librime 属性 `zg_neighbors` 使用的串（`|` 分隔，~| 前缀仅纠拼不通）。 */
std::string encodeNeighbors(bool unreadableOnly = false);

/** 带距离权重的邻键映射编码（`k:n1=0.60,n2=1.00|...`，兼容新版 02-smart-correction.patch）。 */
std::string encodeWeightedNeighbors(bool unreadableOnly = false);

}  // namespace zg

#endif  // ZG_ENGINE_CORRECTION_H_
