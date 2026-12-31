// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 模糊音：把选中的近音规则写成方案的 custom.yaml 补丁。
#ifndef ZG_CORE_FUZZY_H_
#define ZG_CORE_FUZZY_H_

#include <optional>
#include <set>
#include <string>
#include <vector>

#include "core/grammar_model.h"

namespace zg {

struct Settings;

/** 一组模糊音开关：id 与显示名。 */
struct FuzzyGroup {
  const char *id;
  const char *label;
};

/** 11 组开关，顺序与设置页一致。 */
const std::vector<FuzzyGroup> &fuzzyGroups();

/** 这组开关对应的 derive 规则（近音两个方向都写）；不认识的 id 返回空。 */
std::vector<std::string> fuzzyRulesOf(const std::string &id);

/** 已开启的开关对应的 fuzz 规则，按 fuzzyGroups() 的顺序展开。 */
std::vector<std::string> fuzzyAlgebraRules(const std::set<std::string> &ids);

/** 只保留认识的 id。 */
std::set<std::string> normalizeFuzzyIds(const std::set<std::string> &ids);

/** 返回 [reading] 在 [ids] 规则下的近音写法（不含原读音，按声母先、韵母后的规则展开）。 */
std::vector<std::string> fuzzyAlternativeReadings(const std::string &reading,
                                                  const std::set<std::string> &ids);

/** 从方案正文里取出 speller/algebra 的规则列表。 */
std::vector<std::string> parseAlgebra(const std::string &schemaText);

/** 从方案正文里取出 engine/filters 的过滤器列表。 */
std::vector<std::string> parseEngineFilters(const std::string &schemaText);

/**
 * 生成补丁正文：fuzz 规则插在原列表开头的 erase 规则之后，其余规则原样保留。
 *
 * 没有规则时返回空串，调用方据此删掉补丁文件。
 */
std::string fuzzyPatch(const std::vector<std::string> &base,
                       const std::vector<std::string> &rules);

/** 方案补丁对 speller/algebra 中简拼规则的调整方式。 */
enum class AbbrevPatchMode {
  KeepBase,            // 保持方案基础规则不变（全拼默认开、双拼默认关）
  StripAbbrev,         // 去掉全部 abbrev/ 规则（全拼关闭简拼）
  AppendDoubleAbbrev,  // 在 xlit 后追加 abbrev/^([a-z]).+$/$1/（双拼开启简拼）
};

/** 简拼开关配置（全拼与双拼各自独立持久化）。 */
struct SchemaAbbrevOptions {
  bool fullPinyinAbbrev = true;
  bool doublePinyinAbbrev = false;
};

/**
 * 生成模糊音、简拼与外置语言模型补丁。三者均与基础方案一致时返回空串，调用方据此删除旧补丁。
 */
std::string schemaPatch(const std::vector<std::string> &base,
                        const std::vector<std::string> &rules,
                        const std::optional<GrammarPatch> &grammar,
                        AbbrevPatchMode abbrevMode = AbbrevPatchMode::KeepBase);

struct SchemaPatchResult {
  int written = 0;
  bool anyDeleted = false;
  bool anyChanged = false;
};

/**
 * 给四个拼音方案统一写模糊音、简拼与语言模型补丁（或删掉空补丁）。
 * 仅在内容与磁盘现有补丁不同时重写，避免无变化时刷新 mtime 触发多余部署。
 */
SchemaPatchResult writeSchemaPatches(const std::string &sharedDir,
                                     const std::string &userDir,
                                     const std::set<std::string> &ids,
                                     const std::optional<GrammarPatch> &grammar,
                                     SchemaAbbrevOptions abbrev = {});

/**
 * 生成指定五笔方案的 custom.yaml 补丁正文；全部为默认值时返回空串。
 */
std::string wubiSchemaPatch(const std::string &schemaId,
                            const std::vector<std::string> &baseFilters,
                            const Settings &settings);

/**
 * 给五笔 86 方案（纯五笔 / 五笔拼音混输）写或删 custom.yaml 补丁。
 * 仅在对应基础方案存在且补丁内容有变化时写入，避免刷新 mtime 触发多余部署。
 */
SchemaPatchResult writeWubiSchemaPatches(const std::string &sharedDir,
                                         const std::string &userDir,
                                         const Settings &settings);

/**
 * 给四个拼音方案写补丁（或删掉）；返回写了几个文件。
 *
 * 规矩：规则为空时删补丁；方案文件缺失时跳过。
 */
int writeFuzzyPatches(const std::string &sharedDir, const std::string &userDir,
                      const std::set<std::string> &ids);

}  // namespace zg

#endif  // ZG_CORE_FUZZY_H_
