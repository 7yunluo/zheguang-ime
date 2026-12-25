// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <string>
#include <vector>

#include "smart_helpers.h"

namespace {

int checks = 0;
int failures = 0;

void check(const std::string &name, bool ok) {
  ++checks;
  if (!ok) {
    ++failures;
    std::printf("FAIL: %s\n", name.c_str());
  }
}

bool hasText(const std::vector<zg::SmartHelperCandidate> &list,
             const std::string &target) {
  for (const auto &c : list) {
    if (c.text == target) return true;
  }
  return false;
}

}  // namespace

int main() {
  // 1) FormulaCalc
  {
    const auto f1 = zg::previewFormula("128*3");
    check("128*3 -> =384", f1.has_value() && *f1 == "=384");
    const auto f2 = zg::previewFormula("128*3=");
    check("128*3= -> 384", f2.has_value() && *f2 == "384");
    const auto f3 = zg::previewFormula("合计(12＋8)×5");
    check("中文前文+全角运算符 (12＋8)×5 -> =100",
          f3.has_value() && *f3 == "=100");
    const auto f4 = zg::previewFormula("200*15%");
    check("百分比 200*15% -> =30", f4.has_value() && *f4 == "=30");
    const auto f5 = zg::previewFormula("2^3^2");
    check("右结合幂运算 2^3^2 -> =512", f5.has_value() && *f5 == "=512");
    check("纯负数 -5 不算算式", !zg::previewFormula("-5").has_value());
    check("版本号 v1.2+3 视为词内连接符不触发",
          !zg::previewFormula("v1.2+3").has_value());
    check("时间 12:30+1 不误触发算式",
          !zg::previewFormula("12:30+1").has_value());
    check("除零安全返回空", !zg::previewFormula("10/0").has_value());
  }

  // 2) SmartConversions（日期 / 时间 / 星期 / 大写金额 / 单位 / 进制）
  {
    // 固定时间：2026-06-15 14:30:05 UTC（按本地时区至少校验年月与格式）
    const int64_t fixedTs = 1781533805;
    const auto rq = zg::smartConversionCandidates("rq", {}, fixedTs);
    check("rq 输出日期候选",
          !rq.empty() && rq[0].text.find("年") != std::string::npos &&
              rq[0].text.find("日") != std::string::npos);
    const auto sj = zg::smartConversionCandidates("sj", {}, fixedTs);
    check("sj 输出时间 HH:MM",
          !sj.empty() && sj[0].text.find(':') != std::string::npos);
    const auto xq = zg::smartConversionCandidates("xq", {}, fixedTs);
    check("xq 输出星期",
          !xq.empty() && xq[0].text.find("星期") != std::string::npos);
    const auto jintian = zg::smartConversionCandidates("jintian", {}, fixedTs);
    const auto mingtian = zg::smartConversionCandidates("mingtian", {}, fixedTs);
    check("jintian 与 mingtian 日期不同",
          !jintian.empty() && !mingtian.empty() &&
              jintian[0].text != mingtian[0].text);

    check("500rmb -> 伍佰元整",
          hasText(zg::smartConversionCandidates("500rmb", {}, fixedTs),
                  "伍佰元整"));
    check("1234.5rmb -> 壹仟贰佰叁拾肆元伍角",
          hasText(zg::smartConversionCandidates("1234.5rmb", {}, fixedTs),
                  "壹仟贰佰叁拾肆元伍角"));
    check("100km -> 62.14 mi",
          hasText(zg::smartConversionCandidates("100km", {}, fixedTs),
                  "62.14 mi"));
    check("60mph -> 96.56 km/h",
          hasText(zg::smartConversionCandidates("60mph", {}, fixedTs),
                  "96.56 km/h"));
    check("100kmh -> 62.14 mph",
          hasText(zg::smartConversionCandidates("100kmh", {}, fixedTs),
                  "62.14 mph"));
    check("180cm -> 1.8 m",
          hasText(zg::smartConversionCandidates("180cm", {}, fixedTs), "1.8 m"));
    check("0xff -> 255",
          hasText(zg::smartConversionCandidates("0xff", {}, fixedTs), "255"));
    check("0b1010 -> 10",
          hasText(zg::smartConversionCandidates("0b1010", {}, fixedTs), "10"));
    check("255hex -> 0xFF",
          hasText(zg::smartConversionCandidates("255hex", {}, fixedTs), "0xFF"));
  }

  // 3) EmailSuffixes + EmailDomainMemory
  {
    zg::EmailDomainMemory::instance().reset();
    const auto m1 = zg::matchEmailSuffixes("alice@");
    check("alice@ 匹配默认邮箱后缀且首位为 qq.com",
          m1.has_value() && !m1->suffixes.empty() &&
              m1->suffixes.front() == "qq.com");
    const auto m2 = zg::matchEmailSuffixes("alice@g");
    check("alice@g 匹配 gmail.com",
          m2.has_value() && !m2->suffixes.empty() &&
              m2->suffixes.front() == "gmail.com");
    const auto comp = zg::emailCompletion("g", "gmail.com");
    check("emailCompletion(g, gmail.com) 补 mail.com",
          comp.deleteBefore == 0 && comp.insertText == "mail.com");
    check("@@ 不误匹配邮箱", !zg::matchEmailSuffixes("@@q").has_value());

    zg::EmailDomainMemory::instance().record("company.io");
    zg::EmailDomainMemory::instance().record("company.io");
    const auto m3 = zg::matchEmailSuffixes("bob@");
    check("自学习邮箱域名跃居前列",
          m3.has_value() && !m3->suffixes.empty() &&
              m3->suffixes.front() == "company.io");
    zg::EmailDomainMemory::instance().reset();
  }

  // 4) collectSmartHelperCandidates 组合入口
  {
    const auto helpers = zg::collectSmartHelperCandidates("@q", "", {}, 0);
    check("@q 返回 @qq.com", hasText(helpers, "@qq.com"));
    const auto partialEmail =
        zg::collectSmartHelperCandidates("m", "alice@g", {}, 0);
    check("alice@g + m 补全为 mail.com 而非重复的 gmail.com",
          hasText(partialEmail, "mail.com") &&
              !hasText(partialEmail, "gmail.com"));
  }

  std::printf("test_smart_helpers: %d checks, %d failures\n", checks, failures);
  return failures == 0 ? 0 : 1;
}
