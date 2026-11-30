// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "session_manager.h"

namespace zg::server {

SessionState& SessionManager::createSession(uint64_t connectionId,
                                            const zg::ipc::HelloRequest& req) {
  uint64_t id = nextSessionId_++;
  if (id == 0) {
    id = nextSessionId_++;
  }
  SessionState state;
  state.sessionId = id;
  state.connectionId = connectionId;
  state.pid = req.pid;
  state.arch = req.arch;
  state.uiLess = (req.uiLess & zg::ipc::kHelloFlagUiLess) != 0;
  state.clientPopup = (req.uiLess & zg::ipc::kHelloFlagClientPopup) != 0;
  state.clientNotifyHwnd = req.clientNotifyHwnd;
  state.clientNotifyMsg = req.clientNotifyMsg;
  auto [it, inserted] = sessions_.emplace(id, std::move(state));
  return it->second;
}

SessionState* SessionManager::find(uint64_t sessionId) {
  const auto it = sessions_.find(sessionId);
  return it == sessions_.end() ? nullptr : &it->second;
}

const SessionState* SessionManager::find(uint64_t sessionId) const {
  const auto it = sessions_.find(sessionId);
  return it == sessions_.end() ? nullptr : &it->second;
}

bool SessionManager::remove(uint64_t sessionId) {
  return sessions_.erase(sessionId) > 0;
}

std::vector<uint64_t> SessionManager::sessionsForConnection(uint64_t connectionId) const {
  std::vector<uint64_t> ids;
  for (const auto& kv : sessions_) {
    if (kv.second.connectionId == connectionId) {
      ids.push_back(kv.first);
    }
  }
  return ids;
}

}  // namespace zg::server
