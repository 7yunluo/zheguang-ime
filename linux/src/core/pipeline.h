// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 候选装配的对外入口：把引擎原始候选拼成用户看到的那一列。
#ifndef ZG_CORE_PIPELINE_H_
#define ZG_CORE_PIPELINE_H_

#include <cstdint>
#include <functional>
#include <set>
#include <string>
#include <unordered_map>
#include <vector>

#include "core/candidate_gate.h"
#include "core/quick_phrases.h"
#include "core/shape.h"
#include "core/types.h"

namespace zg {

struct AssembleOptions {
  bool doublePinyin = false;  // 当前方案是双拼
  bool enableAbbreviation = true;  // 允许简拼输入（按当前全拼/双拼方案解析）
  std::string schema = "zheguang_pinyin";  // 当前方案 id
  std::string uncommittedInput;  // 尚未选字的那段编码（空串表示整串 input）
  std::set<std::string> fuzzyRules;  // 当前生效的模糊音规则
  bool correction = true;     // 开智能纠错
  bool rareChars = false;     // 生僻字候选
  bool mixed = false;         // 中英混输：拉丁候选摆回中文候选里
  bool mixedPinyinValid = true;  // 整串输入读得成合法拼音
  std::vector<std::string> learnedEnglish;  // 当前编码命中的自学习英文词（保留大小写）
  std::set<std::string> blocked;  // 屏蔽掉的词，装配后过滤
  std::vector<std::string> priorityWords;  // 需要强置顶的手动用户词，按优先级排好，提到最前
  std::vector<LearnedCandidate> learnedCandidates;  // 自动学习词，按永久选中次数软前移（最高到第 2 位）
  std::vector<std::string> demoted;  // 退格后临时往后挪 1 位的首位候选
  bool *demotedApplied = nullptr;  // 可选输出：本轮装配是否真的把首位候选往后挪了
  bool neighbor = true;       // 纠错：邻键
  bool transposition = true;  // 纠错：顺序
  bool extra = true;          // 纠错：多键
  bool omission = true;       // 纠错：漏键
  std::string correctionStrength = "careful";  // 纠错强度：never / careful / standard / eager
  bool hasNativeCorrection = false;  // librime 内核本轮已带 \x02 纠错结果
  std::string precedingContext;      // 本会话刚上屏的连续中文上文（最多末 64 字）
  std::string editorContext;         // 编辑器光标前实时文本（最多 64 字，与 precedingContext / pickedText 三源合并）
  std::string pickedText;            // 本轮组字已选中的前段中文文本
  std::string rightContext;          // 编辑器光标后实时文本（用于 1-4 字双向重排）
  std::string appId;                 // 前景应用标识（Windows exe / Linux program / macOS bundleId）
  uint32_t inputScopeFlags = 0;      // 输入域标志（见 app_scene.h InputScopeFlags）
  bool privateInput = false;         // 隐私/密码输入域：禁止个性化上下文与缓存读取
  bool noPersonalized = false;       // 禁学习模式
  bool allowZeroContextNBest = true; // 无上文时放行 4+ 字多整句 N-best 重排
  bool enableSmartHelpers = true;    // 启用算式/日期/大写金额/单位/邮箱助手（槽位 #2/#3，永不抢占 #1）
  bool quickPhraseTyping = true;     // 启用快捷短语打名称出内容（对齐安卓端 quick_phrase_typing）
  bool stripRimeQuickPhrases = false;  // 剔除 Rime quick_phrase_*.txt 旧表候选（由 phrases.tsv 接管或关闭开关时）
  std::vector<QuickPhraseEntry> quickPhrases;  // 命中当前整串编码的快捷短语，摆在候选最前（对齐安卓 BarCandidates.withPhrases）
  std::unordered_map<std::string, float> extraBoosts;  // 外部附加增益（与 Topic/Regret/AppWords 累加）
  int64_t nowEpochSec = 0;           // 可选时钟注入（0 表示系统时间，供单测固定日期/时间）
  std::string guessCandidate;        // 「猜你想打」产出的整句候选（摆在候选二号位）
  bool traditional = false;         // 补出的同音整句按当前字形显示
  RerankMode rerankMode = RerankMode::CoordinatedV2;  // 重排运行模式（默认启用 coordinated_v2，保留其余模式用于回退与对比）
  CandidateEvidenceList *evidencesOut = nullptr;     // 可选输出：与返回候选一一对应的证据列表
  RerankTrace *rerankTraceOut = nullptr;             // 可选输出：本次普通候选重排的结构化 trace
  CandidateScoreFn customRerankerFn;                 // 可选注入：测试用自定义打分函数
};

/** 纠错时用来向引擎要某个编码的候选（返回空表示这编码没有词）。 */
using ProbeFn = std::function<Candidates(const std::string &code)>;

/** 载入运行时数据表（繁简、生僻字、常用字），重复调用只生效一次。 */
void preparePipeline(const std::string &dataDir,
                     const std::string &sharedDir);

/** 输入音节数与输入串算出来的预期字数。 */
int expectedSyllables(const std::string &input, bool doublePinyin);

/** 整串编码是否完整闭合（全拼按严格音节切分，双拼按两键一音节判断；残缺前缀返回 false）。 */
bool isCompleteCode(const std::string &input, bool doublePinyin);

/** 拼装候选：长度裁剪 → 中英混输摆放 → 生僻字后置 → 纠错追加 → 用户词置顶 → 表情挂回。 */
Candidates assemble(const Candidates &raw, const std::string &input,
                    const AssembleOptions &options, const ProbeFn &probe);

/** 五笔方案候选装配：保留 Rime 原始词序，仅做表情分离/挂回、屏蔽词过滤与临时退格后移。 */
Candidates assembleWubi(const Candidates &raw, const std::string &input,
                        const AssembleOptions &options);

/** 将「猜你想打」整句插到候选二号位（一号位保持引擎原首选；若猜测词已靠后则提至二号位去重）。 */
Candidates insertGuessCandidate(Candidates items, const std::string &guess);
}  // namespace zg

#endif  // ZG_CORE_PIPELINE_H_
