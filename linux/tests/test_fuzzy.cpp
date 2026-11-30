// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 模糊音：规则展开、方案 algebra 解析、补丁插入位置。
#include <algorithm>
#include <cstdio>
#include <set>
#include <string>
#include <vector>

#include "fuzzy.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

const char *kSchema = R"(schema:
  schema_id: zheguang_pinyin
speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
  algebra:
    - erase/^xx$/
    - erase/^n$/
    - abbrev/^([a-z]).+$/$1/
translator:
  dictionary: zheguang_pinyin_26
)";

}  // namespace

int main() {
  // 11 组都在，顺序稳定
  check("组数 11", zg::fuzzyGroups().size() == 11);
  check("第一组是 zh_z", std::string(zg::fuzzyGroups().front().id) == "zh_z");

  // 规则展开：两个方向都写，derive 换成 fuzz
  const auto rules = zg::fuzzyAlgebraRules({"zh_z", "ang_an"});
  check("两组 4 条规则", rules.size() == 4);
  check("声母规则转成 fuzz", rules[0] == "fuzz/^zh/z/");
  check("反向规则带分组", rules[1] == "fuzz/^z([^h])/zh$1/");
  check("韵母规则", rules[2] == "fuzz/(^|[^iu])ang$/$1an/");

  // 空集合没有规则
  check("空集合", zg::fuzzyAlgebraRules({}).empty());

  // 不认识的 id 被忽略
  check("归一化丢掉未知 id",
        zg::normalizeFuzzyIds({"zh_z", "不存在"}).size() == 1);

  // 方案正文里取 algebra
  const auto base = zg::parseAlgebra(kSchema);
  check("解析出 3 条", base.size() == 3);
  check("第一条是 erase", base.front() == "erase/^xx$/");
  check("最后一条是 abbrev", base.back() == "abbrev/^([a-z]).+$/$1/");

  // 补丁插在 erase 之后、abbrev 之前
  const std::string patch = zg::fuzzyPatch(base, {"fuzz/^zh/z/"});
  check("补丁有表头", patch.find("patch:\n  speller/algebra:\n") != std::string::npos);
  check("补丁保留 erase", patch.find("- erase/^n$/") != std::string::npos);
  check("补丁保留 abbrev", patch.find("- abbrev/") != std::string::npos);
  const size_t erasePos = patch.find("- erase/^n$/");
  const size_t fuzzyPos = patch.find("- fuzz/^zh/z/");
  const size_t abbrevPos = patch.find("- abbrev/");
  check("fuzz 在 erase 之后", fuzzyPos > erasePos);
  check("fuzz 在 abbrev 之前", fuzzyPos < abbrevPos);

  // 没有规则时不出补丁
  check("空规则不出补丁", zg::fuzzyPatch(base, {}).empty());

  // 近音读法展开（声母先、韵母后，ang_an 不碰 iang/uang）
  const auto nenAlts = zg::fuzzyAlternativeReadings("nen", {"eng_en"});
  check("nen -> neng", nenAlts == std::vector<std::string>{"neng"});
  const auto angAlts = zg::fuzzyAlternativeReadings("ang", {"ang_an"});
  check("ang -> an", angAlts == std::vector<std::string>{"an"});
  check("iang 不吃 ang_an",
        zg::fuzzyAlternativeReadings("jiang", {"ang_an"}).empty());
  const auto zhuangAlts =
      zg::fuzzyAlternativeReadings("zhuang", {"zh_z", "uang_uan"});
  check("zhuang 同时换声韵母",
        std::find(zhuangAlts.begin(), zhuangAlts.end(), "zuan") !=
            zhuangAlts.end());

  if (failures == 0) {
    std::puts("OK: 模糊音用例全部通过");
  }
  return failures == 0 ? 0 : 1;
}
