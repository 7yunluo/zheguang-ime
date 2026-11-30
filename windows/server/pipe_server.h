// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Overlapped multi-client Named Pipe server (PIPE_TYPE_BYTE | PIPE_READMODE_BYTE)
// with AppContainer SDDL and IRpcDispatcher marshaling seam.

#ifndef ZG_WINDOWS_SERVER_PIPE_SERVER_H_
#define ZG_WINDOWS_SERVER_PIPE_SERVER_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "ipc_protocol.h"
#include "ipc_win32.h"

namespace zg::server {

class IRpcDispatcher {
 public:
  virtual ~IRpcDispatcher() = default;
  virtual std::vector<uint8_t> dispatchRequest(uint64_t connectionId,
                                               const zg::ipc::MsgHeader& hdr,
                                               const uint8_t* payload,
                                               size_t payloadLen) = 0;
  virtual void dispatchDisconnect(uint64_t connectionId) = 0;
};

class PipeServer {
 public:
  PipeServer(std::wstring pipeName, std::wstring sddl, IRpcDispatcher& dispatcher);
  ~PipeServer();

  PipeServer(const PipeServer&) = delete;
  PipeServer& operator=(const PipeServer&) = delete;

  bool start();
  void stop();
  void reapFinishedClients();

  const std::wstring& pipeName() const { return pipeName_; }

 private:
  struct ClientWorker {
    uint64_t connectionId = 0;
    std::thread thread;
    std::atomic<bool> finished{false};
  };

  HANDLE createPipeInstance(bool firstInstance = false);
  void acceptLoop(HANDLE firstPipe);
  void clientLoop(HANDLE hPipe, std::shared_ptr<ClientWorker> self);

  std::wstring pipeName_;
  std::wstring sddl_;
  IRpcDispatcher& dispatcher_;
  zg::ipc::PipeSecurityAttributes secAttrs_;

  HANDLE stopEvent_ = nullptr;
  std::atomic<bool> running_{false};
  std::atomic<uint64_t> nextConnectionId_{1};
  std::thread acceptThread_;

  std::mutex clientsMutex_;
  std::vector<std::shared_ptr<ClientWorker>> clients_;
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_PIPE_SERVER_H_
