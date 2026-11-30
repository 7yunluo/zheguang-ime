// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 可选中文语法模型（内置白霜墨奇 / 外置万象 LTS 大模型）与二进制头校验。
#ifndef ZG_CORE_GRAMMAR_MODEL_H_
#define ZG_CORE_GRAMMAR_MODEL_H_

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>

namespace zg {

struct Settings;

/** 中文语法模型选项。 */
enum class GrammarModelId {
  Builtin,
  WanxiangLts,
};

/** 写进 `<schema>.custom.yaml` 的语法模型补丁参数。 */
struct GrammarPatch {
  std::string language;
  int collocationMaxLength = 5;
  int collocationMinLength = 2;
  int collocationPenalty = -14;
  int nonCollocationPenalty = -6;
  int weakCollocationPenalty = -100;
  int rearPenalty = -18;
};

constexpr size_t kGrammarHeaderBytes = 44;
constexpr uint64_t kWanxiangMinValidBytes = 50ULL * 1024 * 1024;
constexpr uint64_t kWanxiangApproxBytes = 390786092ULL;
constexpr uint64_t kLargeGrammarThresholdBytes = 32ULL * 1024 * 1024;
constexpr const char *kWanxiangFileName = "wanxiang-lts-zh-hans.gram";

/** 解析配置里的模型标识；不认识的取值回落到 Builtin。 */
GrammarModelId parseGrammarModelId(const std::string &code);
/** 模型标识转配置串（"builtin" / "wanxiang_lts"）。 */
std::string grammarModelIdToString(GrammarModelId id);

/** 外置语法模型持久化目录：<home>/grammar/models（独立于 shared/user，升级与同步不触碰）。 */
std::string grammarModelsDir();
/** 模型对应的 .gram 文件路径；Builtin 返回空串。 */
std::string grammarModelFilePath(GrammarModelId id);

/**
 * 校验 librime-octagram `.gram` 文件头（44 字节 MappedFile 元数据 + Darts 双数组边界）。
 *
 * 与 Android `GrammarHeader` 与 Rust `grammar_model` 保持字节级一致。
 */
bool isValidGrammarHeader(const uint8_t *header, size_t len, uint64_t fileSize);

/** 校验磁盘上的 `.gram` 文件是否完整有效。 */
bool isValidGrammarFile(const std::string &path,
                        uint64_t minBytes = kWanxiangMinValidBytes);

/**
 * 计算写进 `grammar/language` 的路径（不带 `.gram` 后缀，使用 `/` 分隔）。
 *
 * 优先使用相对 `userDir` 的路径（生产环境固定为 `../grammar/models/wanxiang-lts-zh-hans`），
 * 避免在 Windows 上创建符号链接所需的管理员/开发者模式权限。
 */
std::string grammarLanguageForUserDir(const std::string &userDir,
                                      const std::string &gramFilePath);

/**
 * 按当前设置与磁盘文件状态决定生效的外置语法补丁；
 * 选中内置模型或外置模型缺失/损坏时返回 std::nullopt（回落随包 zh-moqi.gram）。
 */
std::optional<GrammarPatch> resolveActiveGrammarPatch(
    const Settings &settings, const std::string &userDir);

/** 使用指定模型文件路径解析语法补丁（便于单元测试与隔离环境调用）。 */
std::optional<GrammarPatch> resolveGrammarPatchForFile(
    GrammarModelId id, const std::string &userDir,
    const std::string &gramFilePath,
    uint64_t minBytes = kWanxiangMinValidBytes);

}  // namespace zg

#endif  // ZG_CORE_GRAMMAR_MODEL_H_
