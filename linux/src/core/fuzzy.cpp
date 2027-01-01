// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/fuzzy.h"

#include <algorithm>
#include <cstddef>
#include <cstdio>
#include <filesystem>
#include <system_error>

#include "core/paths.h"
#include "core/schema_kind.h"
#include "core/settings.h"
#include "core/text.h"

namespace zg {
namespace {

/** 四个拼音方案，模糊音只对它们有意义。 */
const std::vector<std::string> kSchemas = {"zheguang_pinyin", "zheguang_flypy",
                                           "zheguang_ziranma",
                                           "zheguang_microsoft"};

/** 两个桌面五笔 86 方案。 */
const std::vector<std::string> kWubiSchemas = {"zheguang_wubi86",
                                               "zheguang_wubi86_pinyin"};

}  // namespace

std::vector<std::string> fuzzyAlgebraRules(const std::set<std::string> &ids) {
  std::vector<std::string> rules;
  for (const auto &group : fuzzyGroups()) {
    if (ids.count(group.id) == 0) {
      continue;
    }
    for (auto rule : fuzzyRulesOf(group.id)) {
      // 同一个动作，只是换成 fuzz：近音拼写降权而不是等价
      const size_t at = rule.find("derive/");
      if (at == 0) {
        rule.replace(0, 7, "fuzz/");
      }
      rules.push_back(rule);
    }
  }
  return rules;
}

std::vector<std::string> parseAlgebra(const std::string &schemaText) {
  std::vector<std::string> rules;
  bool inAlgebra = false;
  for (const auto &raw : splitKeepEmpty(schemaText, '\n')) {
    const std::string line =
        (!raw.empty() && raw.back() == '\r') ? raw.substr(0, raw.size() - 1) : raw;
    if (!inAlgebra) {
      if (trim(line) == "algebra:") {
        inAlgebra = true;
      }
      continue;
    }
    if (trim(line).empty()) {
      continue;
    }
    size_t indent = 0;
    while (indent < line.size() && line[indent] == ' ') {
      ++indent;
    }
    if (indent < 4) {
      break;
    }
    const std::string item = trim(line);
    if (item.rfind("- ", 0) == 0) {
      rules.push_back(trim(item.substr(2)));
    }
  }
  return rules;
}

std::vector<std::string> parseEngineFilters(const std::string &schemaText) {
  std::vector<std::string> filters;
  bool inEngine = false;
  bool inFilters = false;
  size_t filtersIndent = 0;
  for (const auto &raw : splitKeepEmpty(schemaText, '\n')) {
    const std::string line =
        (!raw.empty() && raw.back() == '\r') ? raw.substr(0, raw.size() - 1) : raw;
    const std::string trimmed = trim(line);
    if (trimmed.empty() || trimmed[0] == '#') {
      continue;
    }
    size_t indent = 0;
    while (indent < line.size() && line[indent] == ' ') {
      ++indent;
    }
    if (!inEngine) {
      if (indent == 0 && trimmed == "engine:") {
        inEngine = true;
      }
      continue;
    }
    if (indent == 0) {
      break;
    }
    if (!inFilters) {
      if (trimmed == "filters:") {
        inFilters = true;
        filtersIndent = indent;
      }
      continue;
    }
    if (indent < filtersIndent ||
        (indent == filtersIndent && trimmed.rfind("- ", 0) != 0)) {
      break;
    }
    if (trimmed.rfind("- ", 0) == 0) {
      std::string item = trim(trimmed.substr(2));
      const size_t commentPos = item.find(" #");
      if (commentPos != std::string::npos) {
        item = trim(item.substr(0, commentPos));
      }
      if (!item.empty()) {
        filters.push_back(std::move(item));
      }
    }
  }
  return filters;
}

std::string schemaPatch(const std::vector<std::string> &base,
                        const std::vector<std::string> &rules,
                        const std::optional<GrammarPatch> &grammar,
                        AbbrevPatchMode abbrevMode) {
  constexpr const char *kDoubleAbbrevRule = "abbrev/^([a-z]).+$/$1/";
  std::vector<std::string> adjusted = base;
  bool abbrevChanged = false;
  if (abbrevMode == AbbrevPatchMode::StripAbbrev) {
    adjusted.clear();
    adjusted.reserve(base.size());
    for (const auto &rule : base) {
      if (startsWith(rule, "abbrev/")) {
        abbrevChanged = true;
      } else {
        adjusted.push_back(rule);
      }
    }
  } else if (abbrevMode == AbbrevPatchMode::AppendDoubleAbbrev) {
    bool hasRule = false;
    size_t insertPos = adjusted.size();
    for (size_t i = 0; i < adjusted.size(); ++i) {
      if (adjusted[i] == kDoubleAbbrevRule) {
        hasRule = true;
        break;
      }
      if (startsWith(adjusted[i], "xlit/")) {
        insertPos = i + 1;
      }
    }
    if (!hasRule && !adjusted.empty()) {
      adjusted.insert(adjusted.begin() + static_cast<std::ptrdiff_t>(insertPos),
                      kDoubleAbbrevRule);
      abbrevChanged = true;
    }
  }

  const bool needAlgebra = !rules.empty() || abbrevChanged;
  if (!needAlgebra && !grammar.has_value()) {
    return {};
  }
  std::string text;
  if (grammar.has_value() || abbrevChanged) {
    text = "# 方案补丁：由设置生成（模糊音 / 简拼 / 语言模型），改动后需要重新部署\n";
  } else {
    text = "# 模糊音补丁：由设置生成，改动后需要重新部署\n";
  }
  text += "patch:\n";
  if (needAlgebra) {
    if (!rules.empty()) {
      size_t insertAt = adjusted.size();
      for (size_t i = 0; i < adjusted.size(); ++i) {
        if (adjusted[i].rfind("erase/", 0) != 0) {
          insertAt = i;
          break;
        }
      }
      adjusted.insert(adjusted.begin() + static_cast<std::ptrdiff_t>(insertAt),
                      rules.begin(), rules.end());
    }
    text += "  speller/algebra:\n";
    for (const auto &rule : adjusted) {
      text += "    - " + rule + "\n";
    }
  }
  if (grammar.has_value()) {
    text += "  grammar/language: " + grammar->language + "\n";
    text += "  grammar/collocation_max_length: " +
            std::to_string(grammar->collocationMaxLength) + "\n";
    text += "  grammar/collocation_min_length: " +
            std::to_string(grammar->collocationMinLength) + "\n";
    text += "  grammar/collocation_penalty: " +
            std::to_string(grammar->collocationPenalty) + "\n";
    text += "  grammar/non_collocation_penalty: " +
            std::to_string(grammar->nonCollocationPenalty) + "\n";
    text += "  grammar/weak_collocation_penalty: " +
            std::to_string(grammar->weakCollocationPenalty) + "\n";
    text += "  grammar/rear_penalty: " +
            std::to_string(grammar->rearPenalty) + "\n";
  }
  return text;
}

std::string fuzzyPatch(const std::vector<std::string> &base,
                       const std::vector<std::string> &rules) {
  return schemaPatch(base, rules, std::nullopt, AbbrevPatchMode::KeepBase);
}

SchemaPatchResult writeSchemaPatches(const std::string &sharedDir,
                                     const std::string &userDir,
                                     const std::set<std::string> &ids,
                                     const std::optional<GrammarPatch> &grammar,
                                     SchemaAbbrevOptions abbrev) {
  SchemaPatchResult result;
  const std::set<std::string> normalized = normalizeFuzzyIds(ids);
  const std::vector<std::string> rules = fuzzyAlgebraRules(normalized);
  std::error_code ec;
  for (const auto &schema : kSchemas) {
    const std::string patchPath = userDir + "/" + schema + ".custom.yaml";
    const bool existed = std::filesystem::exists(utf8Path(patchPath), ec);
    const bool isFullPinyin = (schema == "zheguang_pinyin");
    const AbbrevPatchMode abbrevMode =
        isFullPinyin
            ? (abbrev.fullPinyinAbbrev ? AbbrevPatchMode::KeepBase
                                       : AbbrevPatchMode::StripAbbrev)
            : (abbrev.doublePinyinAbbrev ? AbbrevPatchMode::AppendDoubleAbbrev
                                         : AbbrevPatchMode::KeepBase);
    const bool needAlgebra =
        !rules.empty() || abbrevMode != AbbrevPatchMode::KeepBase;
    if (!needAlgebra && !grammar.has_value()) {
      if (existed && removeFile(patchPath)) {
        result.anyDeleted = true;
        result.anyChanged = true;
      }
      continue;
    }
    std::vector<std::string> base;
    if (needAlgebra) {
      const std::string schemaText =
          readTextFile(sharedDir + "/" + schema + ".schema.yaml");
      if (schemaText.empty()) {
        continue;
      }
      base = parseAlgebra(schemaText);
    } else {
      // 仅写语言模型补丁时也确认目标方案存在，避免写入无对应方案的孤立补丁
      if (!std::filesystem::exists(
              utf8Path(sharedDir + "/" + schema + ".schema.yaml"), ec)) {
        continue;
      }
    }
    const std::string patch =
        schemaPatch(base, rules, grammar, abbrevMode);
    if (patch.empty()) {
      if (existed && removeFile(patchPath)) {
        result.anyDeleted = true;
        result.anyChanged = true;
      }
      continue;
    }
    if (existed && readFile(patchPath) == patch) {
      ++result.written;
      continue;
    }
    if (writeFile(patchPath, patch)) {
      ++result.written;
      result.anyChanged = true;
    }
  }
  return result;
}

std::string wubiSchemaPatch(const std::string &schemaId,
                            const std::vector<std::string> &baseFilters,
                            const Settings &settings) {
  if (!isWubiSchema(schemaId)) {
    return {};
  }
  const bool pure = isPureWubiSchema(schemaId);
  std::vector<std::string> lines;
  if (pure && !settings.wubiAutoSelect) {
    lines.push_back("  speller/auto_select: false");
  }
  const std::string autoClear = normalizeWubiAutoClear(settings.wubiAutoClear);
  if (autoClear != "max_length") {
    lines.push_back("  speller/auto_clear: " + autoClear);
  }
  if (settings.wubiUserDict) {
    lines.push_back("  translator/enable_user_dict: true");
  }
  if (!settings.wubiAutoEncode) {
    lines.push_back("  translator/enable_encoder: false");
    lines.push_back("  translator/encode_commit_history: false");
  }
  if (settings.wubiSingleCharFirst) {
    std::vector<std::string> filters = baseFilters;
    if (filters.empty()) {
      if (pure) {
        filters = {"simplifier@emoji", "simplifier@traditional", "uniquifier"};
      } else {
        filters = {"reverse_lookup_filter@wubi_reverse_lookup",
                   "simplifier@emoji", "simplifier@traditional", "uniquifier"};
      }
    }
    const bool alreadyPresent =
        std::find(filters.begin(), filters.end(), "single_char_filter") !=
        filters.end();
    if (!alreadyPresent) {
      // single_char_filter 必须放在 simplifier@emoji 之前，否则 1 码点表情会被当作单字提到首位
      auto insertIt = std::find_if(
          filters.begin(), filters.end(), [](const std::string &f) {
            return startsWith(f, "simplifier@") || f == "simplifier";
          });
      if (insertIt == filters.end()) {
        insertIt = std::find(filters.begin(), filters.end(), "uniquifier");
      }
      filters.insert(insertIt, "single_char_filter");
    }
    lines.push_back("  engine/filters:");
    for (const auto &filter : filters) {
      lines.push_back("    - " + filter);
    }
  }
  if (lines.empty()) {
    return {};
  }
  std::string text = "# 五笔方案补丁：由设置生成，改动后需要重新部署\npatch:\n";
  for (const auto &line : lines) {
    text += line + "\n";
  }
  return text;
}

SchemaPatchResult writeWubiSchemaPatches(const std::string &sharedDir,
                                         const std::string &userDir,
                                         const Settings &settings) {
  SchemaPatchResult result;
  std::error_code ec;
  for (const auto &schema : kWubiSchemas) {
    const std::string schemaPath = sharedDir + "/" + schema + ".schema.yaml";
    if (!std::filesystem::exists(utf8Path(schemaPath), ec)) {
      continue;
    }
    const std::string patchPath = userDir + "/" + schema + ".custom.yaml";
    const bool existed = std::filesystem::exists(utf8Path(patchPath), ec);
    std::vector<std::string> baseFilters;
    if (settings.wubiSingleCharFirst) {
      const std::string schemaText = readTextFile(schemaPath);
      if (!schemaText.empty()) {
        baseFilters = parseEngineFilters(schemaText);
      }
    }
    const std::string patch = wubiSchemaPatch(schema, baseFilters, settings);
    if (patch.empty()) {
      if (existed && removeFile(patchPath)) {
        result.anyDeleted = true;
        result.anyChanged = true;
      }
      continue;
    }
    if (existed && readFile(patchPath) == patch) {
      ++result.written;
      continue;
    }
    if (writeFile(patchPath, patch)) {
      ++result.written;
      result.anyChanged = true;
    }
  }
  return result;
}

int writeFuzzyPatches(const std::string &sharedDir, const std::string &userDir,
                      const std::set<std::string> &ids) {
  return writeSchemaPatches(sharedDir, userDir, ids, std::nullopt, {}).written;
}

}  // namespace zg
