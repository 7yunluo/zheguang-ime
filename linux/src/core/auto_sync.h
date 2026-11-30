// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 空闲时自动同步的判据：读 sync.conf、找 zheguang-sync、算这一轮该不该跑。
#ifndef ZG_CORE_AUTO_SYNC_H_
#define ZG_CORE_AUTO_SYNC_H_

#include <cstdint>
#include <string>
#include <vector>

namespace zg {

/** 同步配置文件（sync.conf）的路径。 */
std::string syncConfigFilePath();

/** sync.conf 里自动同步用得上的值。 */
struct SyncSettings {
  bool enabled = true;      // auto，缺省为开
  bool clipboard = false;   // clipboard，跨设备剪贴板同步，缺省关
  std::string mode = "none";
};

/** 解析 sync.conf 的文本。 */
SyncSettings parseSyncSettings(const std::string &text);

/** 读 sync.conf；文件不存在时模式按 none 算，也就是不跑。 */
SyncSettings loadSyncSettings();

/** 找 zheguang-sync 可执行文件；找不到返回空串。 */
std::string syncBinaryPath();

/** 单调时钟毫秒。 */
int64_t monotonicMs();

/** 一批文件（目录只看第一层）里最新的改动时间，毫秒；一个都没有时给 0。 */
int64_t newestChangeMs(const std::vector<std::string> &paths);

/** 自动同步要盯的目录与文件：rime 学到的词与 GUI 改的用户词库。 */
std::vector<std::string> autoSyncWatchPaths();

/** 同步状态文件，只有同步真的跑成功了才会写。 */
std::string syncStateFilePath();

/** rime 侧那几张词表，同步跑完只看它们变没变。 */
std::vector<std::string> rimeTablePaths();

/** 自动同步的判据输入。 */
struct AutoSyncInputs {
  int64_t nowMs = 0;
  int64_t lastKeyMs = 0;              // 最后一次按键
  int64_t lastRunMs = 0;              // 上次自动同步，0 表示还没跑过
  int64_t startupMs = 0;              // 插件启动
  bool pending = false;               // 本机词库变过，等着推
  int64_t idleMs = 90 * 1000;         // 打字停下多久算闲
  int64_t minGapMs = 5 * 60 * 1000;   // 两次自动同步至少隔多久
  int64_t hourlyMs = 60 * 60 * 1000;  // 没打字也定期拉一次的间隔
};

/** 现在该不该跑自动同步。 */
bool autoSyncDue(const AutoSyncInputs &inputs);

}  // namespace zg

#endif  // ZG_CORE_AUTO_SYNC_H_
