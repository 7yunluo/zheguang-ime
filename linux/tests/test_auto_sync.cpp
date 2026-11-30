// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// auto_sync 的自测：sync.conf 的解析与空闲触发判据。断言式 main，全通过退出码 0。
#include <cstdint>
#include <cstdio>
#include <string>

#include "core/auto_sync.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

constexpr int64_t kMinute = 60 * 1000;
constexpr int64_t kHour = 60 * kMinute;

}  // namespace

int main() {
  // sync.conf：auto 缺省为开，写 false 才关；mode 决定要不要跑
  const zg::SyncSettings defaults = zg::parseSyncSettings("");
  check("默认开", defaults.enabled);
  check("默认剪贴板关", !defaults.clipboard);
  check("默认 mode none", defaults.mode == "none");

  const zg::SyncSettings configured =
      zg::parseSyncSettings("# 注释\nmode=cloud\nauto=true\nclipboard=true\n");
  check("读到 mode", configured.mode == "cloud");
  check("auto=true", configured.enabled);
  check("clipboard=true", configured.clipboard);

  const zg::SyncSettings disabled = zg::parseSyncSettings("mode=webdav\nauto=false\n");
  check("auto=false", !disabled.enabled);
  check("读到 webdav", disabled.mode == "webdav");

  // 启动后要先闲够 idleMs 才跑第一次
  {
    zg::AutoSyncInputs inputs;
    inputs.pending = true;
    inputs.startupMs = 0;
    inputs.lastKeyMs = 0;
    inputs.nowMs = inputs.idleMs - 1000;
    check("启动后还没闲够不跑", !zg::autoSyncDue(inputs));
    inputs.nowMs = inputs.idleMs + 1000;
    check("启动后闲够了就跑", zg::autoSyncDue(inputs));
  }

  // 打字中（最后一键离得太近）不跑，哪怕有变化等着推
  {
    zg::AutoSyncInputs inputs;
    inputs.pending = true;
    inputs.nowMs = 10 * kMinute;
    inputs.startupMs = 0;
    inputs.lastKeyMs = inputs.nowMs - 10 * 1000;
    check("刚打完字不跑", !zg::autoSyncDue(inputs));
    inputs.lastKeyMs = inputs.nowMs - 3 * kMinute;
    check("打字停下够久就跑", zg::autoSyncDue(inputs));
  }

  // 两次自动同步至少隔 minGapMs
  {
    zg::AutoSyncInputs inputs;
    inputs.pending = true;
    inputs.nowMs = 60 * kMinute;
    inputs.startupMs = 0;
    inputs.lastKeyMs = inputs.nowMs - 10 * kMinute;
    inputs.lastRunMs = inputs.nowMs - kMinute;
    check("离上次太近不跑", !zg::autoSyncDue(inputs));
    inputs.lastRunMs = inputs.nowMs - 6 * kMinute;
    check("隔够时间就跑", zg::autoSyncDue(inputs));
  }

  // 本机没变化时按每小时兜底拉一次
  {
    zg::AutoSyncInputs inputs;
    inputs.pending = false;
    inputs.nowMs = 5 * kHour;
    inputs.startupMs = 0;
    inputs.lastKeyMs = inputs.nowMs - 2 * kHour;
    inputs.lastRunMs = inputs.nowMs - 30 * kMinute;
    check("没到一小时且没变化不跑", !zg::autoSyncDue(inputs));
    inputs.lastRunMs = inputs.nowMs - 2 * kHour;
    check("到点就拉一次", zg::autoSyncDue(inputs));
    inputs.lastKeyMs = inputs.nowMs - 10 * 1000;
    check("到点了但在打字也不跑", !zg::autoSyncDue(inputs));
  }

  if (failures > 0) {
    std::printf("%d 项失败\n", failures);
    return 1;
  }
  std::printf("auto_sync 全部通过\n");
  return 0;
}
