// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// HKCU Run logon autostart helpers for ZheGuangServer.exe.

#ifndef ZG_WINDOWS_SERVER_AUTOSTART_H_
#define ZG_WINDOWS_SERVER_AUTOSTART_H_

#include <string>

namespace zg::server {

bool registerAutostart(const std::wstring& exePath);
bool unregisterAutostart();
bool isAutostartRegistered();

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_AUTOSTART_H_
