// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 模糊音：规则展开、方案 algebra 解析、补丁插入位置。
#include <algorithm>
#include <cstdio>
#include <filesystem>
#include <set>
#include <string>
#include <vector>

#include "fuzzy.h"
#include "paths.h"
#include "text.h"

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

const char *kFullSchemaTwoAbbrev = R"(schema:
  schema_id: zheguang_pinyin
speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
  algebra:
    - erase/^xx$/
    - erase/^n$/
    - derive/^([jqxy])u/$1v/
    - abbrev/^([a-z]).+$/$1/
    - abbrev/^([zcs]h).+$/$1/
translator:
  dictionary: zheguang_pinyin_26
)";

const char *kDoubleSchema = R"(schema:
  schema_id: zheguang_flypy
speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
  algebra:
    - erase/^xx$/
    - xform/^zh/V/
    - xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/abcdefghijklmnopqrstuvwxyz/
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
  const auto huaAlts = zg::fuzzyAlternativeReadings("hua", {"f_hu"});
  check("f_hu: hua -> fa", huaAlts == std::vector<std::string>{"fa"});
  const auto lvAlts = zg::fuzzyAlternativeReadings("lve", {"v_u"});
  check("v_u: lve -> lue", lvAlts == std::vector<std::string>{"lue"});

  // 简拼补丁：全拼关闭时剥离全部 abbrev/，双拼开启时在 xlit 后追加 abbrev/^([a-z]).+$/$1/
  {
    const auto fullBase = zg::parseAlgebra(kFullSchemaTwoAbbrev);
    const std::string stripPatch = zg::schemaPatch(
        fullBase, {}, std::nullopt, zg::AbbrevPatchMode::StripAbbrev);
    check("全拼关闭简拼产出补丁", !stripPatch.empty());
    check("全拼关闭简拼保留 derive",
          stripPatch.find("- derive/^([jqxy])u/$1v/") != std::string::npos);
    check("全拼关闭简拼移除全部 abbrev/",
          stripPatch.find("abbrev/") == std::string::npos);

    const std::string stripWithFuzzy = zg::schemaPatch(
        fullBase, {"fuzz/^zh/z/"}, std::nullopt, zg::AbbrevPatchMode::StripAbbrev);
    check("全拼关简拼+开模糊音同时生效",
          stripWithFuzzy.find("- fuzz/^zh/z/") != std::string::npos &&
              stripWithFuzzy.find("abbrev/") == std::string::npos);

    const auto dpBase = zg::parseAlgebra(kDoubleSchema);
    check("双拼默认不产补丁",
          zg::schemaPatch(dpBase, {}, std::nullopt, zg::AbbrevPatchMode::KeepBase)
              .empty());
    const std::string dpAbbrevPatch = zg::schemaPatch(
        dpBase, {}, std::nullopt, zg::AbbrevPatchMode::AppendDoubleAbbrev);
    const size_t xlitPos =
        dpAbbrevPatch.find("- xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/abcdefghijklmnopqrstuvwxyz/");
    const size_t dpAbbrevPos =
        dpAbbrevPatch.find("- abbrev/^([a-z]).+$/$1/");
    check("双拼开简拼在 xlit 后追加 abbrev",
          xlitPos != std::string::npos && dpAbbrevPos != std::string::npos &&
              dpAbbrevPos > xlitPos);

    // 磁盘多方案写/删联动验证
    const auto tmpRoot =
        std::filesystem::temp_directory_path() / "zg_test_fuzzy_abbrev_patch";
    std::error_code ec;
    std::filesystem::remove_all(tmpRoot, ec);
    const auto shared = tmpRoot / "shared";
    const auto user = tmpRoot / "user";
    std::filesystem::create_directories(shared, ec);
    std::filesystem::create_directories(user, ec);
    zg::writeFile(zg::pathToUtf8(shared / "zheguang_pinyin.schema.yaml"),
                  kFullSchemaTwoAbbrev);
    zg::writeFile(zg::pathToUtf8(shared / "zheguang_flypy.schema.yaml"),
                  kDoubleSchema);

    const auto rDefault = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt,
        zg::SchemaAbbrevOptions{true, false});
    check("默认(全拼开/双拼关)不写任何 custom.yaml",
          rDefault.written == 0 && !rDefault.anyChanged &&
              !std::filesystem::exists(user / "zheguang_pinyin.custom.yaml", ec) &&
              !std::filesystem::exists(user / "zheguang_flypy.custom.yaml", ec));

    const auto rFullOff = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt,
        zg::SchemaAbbrevOptions{false, false});
    check("仅关全拼简拼只写 zheguang_pinyin.custom.yaml",
          rFullOff.written == 1 && rFullOff.anyChanged &&
              std::filesystem::exists(user / "zheguang_pinyin.custom.yaml", ec) &&
              !std::filesystem::exists(user / "zheguang_flypy.custom.yaml", ec));
    check("磁盘 zheguang_pinyin.custom.yaml 不含 abbrev/",
          zg::readFile(zg::pathToUtf8(user / "zheguang_pinyin.custom.yaml"))
                  .find("abbrev/") == std::string::npos);

    const auto rDpOn = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt,
        zg::SchemaAbbrevOptions{true, true});
    check("全拼恢复开+双拼开简拼：删 pinyin 补丁并写 flypy 补丁",
          rDpOn.written == 1 && rDpOn.anyChanged && rDpOn.anyDeleted &&
              !std::filesystem::exists(user / "zheguang_pinyin.custom.yaml", ec) &&
              std::filesystem::exists(user / "zheguang_flypy.custom.yaml", ec));
    check("磁盘 zheguang_flypy.custom.yaml 含 abbrev/^([a-z]).+$/$1/",
          zg::readFile(zg::pathToUtf8(user / "zheguang_flypy.custom.yaml"))
                  .find("- abbrev/^([a-z]).+$/$1/") != std::string::npos);

    const auto rRestore = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt,
        zg::SchemaAbbrevOptions{true, false});
    check("恢复默认时删掉 flypy 补丁",
          rRestore.written == 0 && rRestore.anyDeleted && rRestore.anyChanged &&
              !std::filesystem::exists(user / "zheguang_flypy.custom.yaml", ec));

    std::filesystem::remove_all(tmpRoot, ec);
  }

  if (failures == 0) {
    std::puts("OK: 模糊音用例全部通过");
  }
  return failures == 0 ? 0 : 1;
}
