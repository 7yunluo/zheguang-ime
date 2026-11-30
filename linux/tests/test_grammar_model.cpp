// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 可选中文语言模型：44 字节二进制头校验、相对路径计算、统一方案补丁生成与 settings.conf 存取。
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <optional>
#include <set>
#include <string>
#include <vector>

#include "core/fuzzy.h"
#include "core/grammar_model.h"
#include "core/paths.h"
#include "core/settings.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

void writeU32LE(uint8_t *buf, size_t off, uint32_t v) {
  buf[off] = static_cast<uint8_t>(v & 0xFFu);
  buf[off + 1] = static_cast<uint8_t>((v >> 8) & 0xFFu);
  buf[off + 2] = static_cast<uint8_t>((v >> 16) & 0xFFu);
  buf[off + 3] = static_cast<uint8_t>((v >> 24) & 0xFFu);
}

std::vector<uint8_t> makeValidGramHeader(uint32_t arraySize, int32_t arrayOffset) {
  std::vector<uint8_t> hdr(zg::kGrammarHeaderBytes, 0);
  const char *fmt = "Rime::Grammar/1.0";
  std::memcpy(hdr.data(), fmt, std::strlen(fmt));
  writeU32LE(hdr.data(), 32, 0x12345678u);
  writeU32LE(hdr.data(), 36, arraySize);
  writeU32LE(hdr.data(), 40, static_cast<uint32_t>(arrayOffset));
  return hdr;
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
  // 1. Model ID parse / format
  check("builtin 解析", zg::parseGrammarModelId("builtin") == zg::GrammarModelId::Builtin);
  check("wanxiang_lts 解析",
        zg::parseGrammarModelId("wanxiang_lts") == zg::GrammarModelId::WanxiangLts);
  check("未知模型回落 builtin",
        zg::parseGrammarModelId("unknown") == zg::GrammarModelId::Builtin);
  check("toString 一致",
        zg::grammarModelIdToString(zg::GrammarModelId::WanxiangLts) == "wanxiang_lts" &&
            zg::grammarModelIdToString(zg::GrammarModelId::Builtin) == "builtin");

  // 2. Binary 44-byte header validation
  {
    const auto valid = makeValidGramHeader(16, 4);  // arrayStart = 44, arrayBytes = 64 -> total >= 108
    check("合法 .gram 头通过", zg::isValidGrammarHeader(valid.data(), valid.size(), 108));
    check("文件截断拒绝", !zg::isValidGrammarHeader(valid.data(), valid.size(), 107));

    auto badMagic = valid;
    badMagic[0] = 'X';
    check("非法魔数拒绝", !zg::isValidGrammarHeader(badMagic.data(), badMagic.size(), 256));

    const auto zeroSize = makeValidGramHeader(0, 4);
    check("空双数组拒绝", !zg::isValidGrammarHeader(zeroSize.data(), zeroSize.size(), 256));

    const auto badOff = makeValidGramHeader(16, 0);  // arrayStart = 40 < 44
    check("偏移指向头部内拒绝", !zg::isValidGrammarHeader(badOff.data(), badOff.size(), 256));
  }

  // 3. Relative grammar/language path (no symlinks required on Windows or Linux)
  {
    const std::string lang = zg::grammarLanguageForUserDir(
        "/tmp/zg_home/user",
        "/tmp/zg_home/grammar/models/wanxiang-lts-zh-hans.gram");
    check("相对路径不带 .gram 且用 / 分隔",
          lang == "../grammar/models/wanxiang-lts-zh-hans");
  }

  // 4. Unified schemaPatch: fuzzy only, grammar only, both, neither
  {
    const auto base = zg::parseAlgebra(kSchema);
    zg::GrammarPatch gram;
    gram.language = "../grammar/models/wanxiang-lts-zh-hans";

    check("两者都空返回空串", zg::schemaPatch(base, {}, std::nullopt).empty());

    const std::string fuzzyOnly = zg::schemaPatch(base, {"fuzz/^zh/z/"}, std::nullopt);
    check("仅模糊音沿用原表头",
          fuzzyOnly.find("# 模糊音补丁：由设置生成") == 0 &&
              fuzzyOnly.find("speller/algebra:") != std::string::npos &&
              fuzzyOnly.find("grammar/language:") == std::string::npos);

    const std::string gramOnly = zg::schemaPatch(base, {}, gram);
    check("仅语言模型不写 speller/algebra",
          gramOnly.find("speller/algebra:") == std::string::npos &&
              gramOnly.find("grammar/language: ../grammar/models/wanxiang-lts-zh-hans") !=
                  std::string::npos &&
              gramOnly.find("grammar/collocation_max_length: 5") != std::string::npos &&
              gramOnly.find("grammar/collocation_penalty: -14") != std::string::npos &&
              gramOnly.find("grammar/weak_collocation_penalty: -100") != std::string::npos &&
              gramOnly.find("grammar/rear_penalty: -18") != std::string::npos);

    const std::string both = zg::schemaPatch(base, {"fuzz/^zh/z/"}, gram);
    check("模糊音与语言模型共存于同一补丁",
          both.find("speller/algebra:") != std::string::npos &&
              both.find("- fuzz/^zh/z/") != std::string::npos &&
              both.find("grammar/language: ../grammar/models/wanxiang-lts-zh-hans") !=
                  std::string::npos);
  }

  // 5. Real disk file check + writeSchemaPatches diff/delete behavior
  {
    const auto tmpRoot =
        std::filesystem::temp_directory_path() / "zg_test_grammar_model";
    std::error_code ec;
    std::filesystem::remove_all(tmpRoot, ec);
    const auto shared = tmpRoot / "shared";
    const auto user = tmpRoot / "user";
    const auto models = tmpRoot / "grammar" / "models";
    std::filesystem::create_directories(shared, ec);
    std::filesystem::create_directories(user, ec);
    std::filesystem::create_directories(models, ec);

    zg::writeFile(zg::pathToUtf8(shared / "zheguang_pinyin.schema.yaml"), kSchema);

    const auto gramFile = models / zg::kWanxiangFileName;
    auto blob = makeValidGramHeader(64, 4);
    blob.resize(44 + 64 * 4, 0);
    {
      std::ofstream out(gramFile, std::ios::binary);
      out.write(reinterpret_cast<const char *>(blob.data()),
                static_cast<std::streamsize>(blob.size()));
    }

    check("真文件最小体积门槛生效",
          !zg::isValidGrammarFile(zg::pathToUtf8(gramFile), 1024));
    check("合法文件通过校验",
          zg::isValidGrammarFile(zg::pathToUtf8(gramFile), 128));

    const auto resolved = zg::resolveGrammarPatchForFile(
        zg::GrammarModelId::WanxiangLts, zg::pathToUtf8(user),
        zg::pathToUtf8(gramFile), 128);
    check("resolveGrammarPatchForFile 返回相对路径补丁",
          resolved.has_value() &&
              resolved->language == "../grammar/models/wanxiang-lts-zh-hans");

    const auto w1 = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {"zh_z"}, resolved);
    check("首次写入标记 anyChanged", w1.written == 1 && w1.anyChanged && !w1.anyDeleted);

    const auto w2 = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {"zh_z"}, resolved);
    check("内容相同重复写入不标记 anyChanged",
          w2.written == 1 && !w2.anyChanged && !w2.anyDeleted);

    const auto w3 = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt);
    check("清空补丁时删除文件并标记 anyDeleted",
          w3.written == 0 && w3.anyDeleted && w3.anyChanged &&
              !std::filesystem::exists(user / "zheguang_pinyin.custom.yaml", ec));

    const auto w4 = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt, true);
    const std::string ctxPatch =
        zg::readFile(zg::pathToUtf8(user / "zheguang_pinyin.custom.yaml"));
    check("仅开启上文调序时写入 translator/contextual_suggestions",
          w4.written == 1 && w4.anyChanged && !w4.anyDeleted &&
              ctxPatch.find("translator/contextual_suggestions: true") != std::string::npos);

    const auto w5 = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt, true);
    check("上文调序未变化时不标记 anyChanged",
          w5.written == 1 && !w5.anyChanged && !w5.anyDeleted);

    const auto w6 = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt, false);
    check("关闭上文调序后删除补丁文件",
          w6.written == 0 && w6.anyDeleted && w6.anyChanged &&
              !std::filesystem::exists(user / "zheguang_pinyin.custom.yaml", ec));

    std::filesystem::remove_all(tmpRoot, ec);
  }

  // 6. Real built-in zh-moqi.gram in repository passes binary header validation
  {
    const std::string moqiPath = std::string(ZG_ASSETS_DIR) + "/zh-moqi.gram";
    check("仓库内置 zh-moqi.gram 通过二进制头校验",
          zg::isValidGrammarFile(moqiPath, 1024 * 1024));
  }

  if (failures == 0) {
    std::puts("OK: 语言模型核心用例全部通过");
  }
  return failures == 0 ? 0 : 1;
}
