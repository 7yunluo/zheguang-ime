// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 智能输入助手：算式实时求值、日期/时间/大写金额/单位/进制换算、邮箱后缀补全（三端桌面共用）。
#ifndef ZG_CORE_SMART_HELPERS_H_
#define ZG_CORE_SMART_HELPERS_H_

#include <cstddef>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <unordered_map>
#include <vector>

namespace zg {

struct SmartHelperCandidate {
  std::string text;   // 上屏文本（如 "=384"、"2026年12月25日"、"伍佰元整"、"@qq.com"）
  std::string label;  // 轻量提示注释（如 "计算"、"日期"、"大写"、"换算"、"邮箱"）
  std::string kind;   // "formula" / "datetime" / "rmb" / "unit" / "radix" / "email"
};

struct FormulaResult {
  std::string expression;
  double value = 0.0;
  bool afterEquals = false;
  std::string display;  // afterEquals 为真时为 "384"，否则为 "=384"
};

struct EmailMatch {
  std::string prefix;                // '@' 之后已输入的域名前缀（可能为空）
  std::vector<std::string> suffixes; // 按常用度与个人习惯排序的完整域名（如 "qq.com"）
};

struct EmailCompletion {
  size_t deleteBefore = 0;
  std::string insertText;
};

/** 算式识别与求值（与 Android `FormulaCalc` 规则一致，支持全角符号与百分比）。 */
std::optional<FormulaResult> trailingFormula(const std::string &beforeText,
                                             bool truncated = false);

/** 求单段算式的值（无效或溢出返回 nullopt）。 */
std::optional<double> evaluateFormulaValue(const std::string &expression);

/** 格式化算式数值（最多 12 位有效数字，去尾零）。 */
std::string formatFormulaNumber(double value);

/** 候选栏可直接展示的算式结果（已有 `=` 返回结果本身，否则带 `=` 前缀）。 */
std::optional<std::string> previewFormula(const std::string &beforeText,
                                          bool truncated = false);

/** 人民币金额转中文财务大写（如 500 -> "伍佰元整"，1234.5 -> "壹仟贰佰叁拾肆元伍角"）。 */
std::string formatRmbUppercase(double amount);

/** 针对当前组字编码或顶部候选文本生成日期/时间/星期/金额大写/单位/进制候选。 */
std::vector<SmartHelperCandidate> smartConversionCandidates(
    const std::string &input,
    const std::vector<std::string> &topCandidateTexts = {},
    int64_t nowEpochSec = 0);

/** 个人常用邮箱域名记忆（可选持久化至 email_domains.tsv）。 */
class EmailDomainMemory {
 public:
  static EmailDomainMemory &instance();
  static const std::vector<std::string> &defaultSuffixes();

  void load(const std::string &path);
  bool flush(bool force = true);
  void reset();
  void record(const std::string &domain, int64_t nowSec = 0);

  std::vector<std::string> rankedDomains(const std::string &prefix = {},
                                         size_t limit = 8,
                                         int64_t nowSec = 0) const;

 private:
  struct DomainStat {
    double count = 0.0;
    int64_t lastSec = 0;
  };
  mutable std::mutex mutex_;
  std::string path_;
  std::unordered_map<std::string, DomainStat> stats_;
  bool dirty_ = false;
};

/** 匹配光标前 `@` 或 `@前缀`，返回匹配的邮箱后缀列表。 */
std::optional<EmailMatch> matchEmailSuffixes(
    const std::string &beforeCursor,
    const std::vector<std::string> &candidates = {});

/** 计算选中某条邮箱后缀后需删除的前缀字数与待补全文本。 */
EmailCompletion emailCompletion(const std::string &prefix,
                                const std::string &suffix);

/** 汇总可用于候选栏第 2/3 位的智能助手候选（绝不抢占第 1 位）。 */
std::vector<SmartHelperCandidate> collectSmartHelperCandidates(
    const std::string &input,
    const std::string &editorBeforeText,
    const std::vector<std::string> &topCandidateTexts = {},
    int64_t nowEpochSec = 0);

}  // namespace zg

#endif  // ZG_CORE_SMART_HELPERS_H_
