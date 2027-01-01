// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 智能纠错的开关判据：这次输入该不该纠、试哪几种错法、原候选还算不算可信。
#ifndef ZG_CORE_CORRECTION_GATE_H_
#define ZG_CORE_CORRECTION_GATE_H_

#include <set>
#include <string>

#include "core/correction.h"
#include "core/syllable.h"

namespace zg {

/** 判断纠错要不要展开所需的全部事实。 */
struct CorrectionGateInputs {
  std::string code;         // 引擎编码（只有字母，不含分词符）
  std::string baseReading;  // 首选候选的拼写提示（音节用空格分隔），取不到时为空
  bool hasBase = false;     // 引擎这一档给没给候选
  bool hasLatinBase = false;// 候选里有拉丁词，说明可能在打英文
  bool baseIsWord = false;  // 首选候选是现成的词（全拼才判）
  bool doublePinyin = false;
  std::string schema;       // 双拼方案 id（空串按小鹤 zheguang_flypy 兜底）
  bool neighborEnabled = true;
  bool transpositionEnabled = true;
  bool extraEnabled = true;
  bool omissionEnabled = true;
  std::string strength = "careful";      // never / careful / standard / eager
  bool nativeCorrectionActive = false;   // 内核 02-smart-correction 已参与本轮候选
};

/** 这一轮要怎么纠。 */
struct CorrectionPlan {
  bool active = false;                  // 要不要展开纠错变体
  std::set<CorrectionKind> kinds;        // 要试的错法
  bool trustBase = true;                 // 原候选是否可信（可信时纠错候选只往后排）
  std::set<CorrectionKind> highFreqKinds;  // 原输入拼得通时，仅按词频倍率试的高频错法
  int leadMinRatio = 0;                  // 提拔到首位所需的变体/原词词频倍率
};

CorrectionPlan planCorrection(const CorrectionGateInputs &inputs);

/** 原码也合法时，邻键修正超过原词所需的最小词频倍率。0 表示禁止抢首。 */
int correctionLeadRatio(const std::string &strength);

/** 严格音节切分：整串都能切成常规音节，单字母乱码（womn）不算读得通。 */
bool strictSplits(const std::string &input);
/** 双拼码能否解成完整音节（默认小鹤，或按指定方案含微软双拼 `;` 校验）。 */
bool strictDoublePinyin(const std::string &code);
bool strictDoublePinyin(const std::string &code, const std::string &schemaId);
/** 连着两个相同字母（oo / hh）几乎一定是多按了一下；合法的双字母边界不算。 */
bool hasSuspiciousRepeat(const std::string &input);
/** 输入能不能按这条读音读出来：末音节打一半、剩余部分能接着读、或按简拼读。 */
bool readingCovers(const std::string &spelling, const std::string &input);

}  // namespace zg

#endif  // ZG_CORE_CORRECTION_GATE_H_
