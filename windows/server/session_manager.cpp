// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "session_manager.h"

namespace zg::server {

std::string SessionManager::normalizeAppId(const std::string& raw) {
  if (raw.empty()) {
    return {};
  }
  size_t start = 0;
  size_t end = raw.size();
  while (start < end && static_cast<unsigned char>(raw[start]) <= 0x20u) {
    ++start;
  }
  while (end > start && static_cast<unsigned char>(raw[end - 1]) <= 0x20u) {
    --end;
  }
  std::string trimmed = raw.substr(start, end - start);
  const size_t slash = trimmed.find_last_of("\\/");
  if (slash != std::string::npos) {
    trimmed = trimmed.substr(slash + 1);
  }
  std::string out;
  out.reserve(trimmed.size());
  for (unsigned char c : trimmed) {
    if (c < 0x20u || c == '\t' || c == '\r' || c == '\n') {
      continue;
    }
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else {
      out.push_back(static_cast<char>(c));
    }
  }
  return out;
}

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
  state.appId = normalizeAppId(req.appId);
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
