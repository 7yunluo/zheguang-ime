// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// M5 Cloud & Clipboard sync extension seam.

#ifndef ZG_WINDOWS_SERVER_SYNC_BRIDGE_H_
#define ZG_WINDOWS_SERVER_SYNC_BRIDGE_H_

namespace zg::server {

class ISyncBridge {
 public:
  virtual ~ISyncBridge() = default;
  virtual void onKeyActivity() = 0;
  virtual void onTick(bool composingAnywhere, bool& outRequestDeploy) = 0;
  virtual void onClipboardUpdate() = 0;
  virtual void onShutdown() = 0;
};

class NullSyncBridge final : public ISyncBridge {
 public:
  void onKeyActivity() override {}
  void onTick(bool, bool&) override {}
  void onClipboardUpdate() override {}
  void onShutdown() override {}
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_SYNC_BRIDGE_H_
