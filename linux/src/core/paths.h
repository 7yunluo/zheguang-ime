// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 晢珖在桌面上的路径约定：一份独立的 shared / user / data 三目录。
#ifndef ZG_CORE_PATHS_H_
#define ZG_CORE_PATHS_H_

#include <filesystem>
#include <string>

namespace zg {

/** 将 UTF-8 路径串转为 std::filesystem::path（Windows 上避免走 ANSI 代码页）。 */
std::filesystem::path utf8Path(const std::string &path);
/** 将 std::filesystem::path 转为 UTF-8 字符串。 */
std::string pathToUtf8(const std::filesystem::path &path);
/** 删除文件（按 UTF-8 路径，忽略不存在）。 */
bool removeFile(const std::string &path);

/** 数据根目录：$ZHEGUANG_HOME > $XDG_DATA_HOME/zheguang > ~/.local/share/zheguang（Windows 为 %APPDATA%\ZheGuang）。 */
std::string homeDir();
/** rime 随包资源（只读）：用户目录下那份优先，其次系统安装目录。 */
std::string sharedDir();
/** rime 用户目录（部署产物、自定义补丁、用户词典表）。 */
std::string userDir();
/** 应用层要读的数据表（繁简、生僻字、音节、快捷短语等）。 */
std::string dataDir();
/** 用户可写数据目录：<home>/data（设备 ID、输入统计、同步状态等）。 */
std::string userDataDir();
/**
 * 数据表 <name> 的实际路径：dataDir 里有就用它，没有就回落到系统安装目录。
 * 用户目录里可能只有旧版装进去的几张表（比如没有后来加的 symbol_names.tsv），
 * 不能因为凑巧有一张就把整套表都当成这里的。
 */
std::string dataFile(const std::string &dataDir, const std::string &name);
/** 系统级安装目录，发行版打包时用。 */
std::string systemSharedDir();
std::string systemDataDir();
/** 配置根目录：$XDG_CONFIG_HOME/zheguang > ~/.config/zheguang（Windows 为 <home>\config）。 */
std::string configDir();
/** 插件开关文件（settings.conf）。 */
std::string settingsFilePath();
/** 快捷短语文件（phrases.tsv）。 */
std::string phrasesFilePath();
/** 持久化本机设备 ID 文件：<home>/data/device_id.txt。 */
std::string deviceIdFilePath();
/** 每日输入统计目录：<home>/data/typing_stats。 */
std::string typingStatsDir();
/** 本地剪贴板历史文件：<home>/data/clipboard/history.json。 */
std::string clipboardHistoryFilePath();
/** 桌面端离线语音模型根目录：<home>/models/speech。 */
std::string speechModelsDir();
/** 用户自定义语音纠错规则文件：<home>/data/voice_correction_rules.txt。 */
std::string voiceCorrectionRulesFilePath();
/** 自动生成的语音热词表文件：<home>/data/speech_hotwords.txt。 */
std::string speechHotwordsFilePath();

/**
 * 保证 rime 的三张文本表存在（空表也要有表头）。
 *
 * 方案里引用了 custom_phrase / zheguang_synced / quick_phrase，缺任何一个文件
 * deploy 都会失败、整个输入法没有候选，所以部署前必须先把它们铺好。
 */
void ensureWordTables(const std::string &userDir);

/** 逐级创建目录，已存在不算错。 */
bool ensureDir(const std::string &path);
/** 读整个文件；不存在返回空串。 */
std::string readFile(const std::string &path);
/** 写整个文件（父目录会自动创建）。 */
bool writeFile(const std::string &path, const std::string &content);

}  // namespace zg

#endif  // ZG_CORE_PATHS_H_
