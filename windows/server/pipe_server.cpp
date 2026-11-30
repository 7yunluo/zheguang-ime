// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "pipe_server.h"

#include <algorithm>
#include <utility>

namespace zg::server {
namespace {

constexpr DWORD kPipeBufferBytes = 64u * 1024u;

bool readExactOverlapped(HANDLE hPipe, void* dst, DWORD len, HANDLE stopEvent, HANDLE ioEvent) {
  auto* out = static_cast<uint8_t*>(dst);
  DWORD total = 0;
  while (total < len) {
    ResetEvent(ioEvent);
    OVERLAPPED ov{};
    ov.hEvent = ioEvent;
    DWORD got = 0;
    if (!ReadFile(hPipe, out + total, len - total, &got, &ov)) {
      const DWORD err = GetLastError();
      if (err != ERROR_IO_PENDING) {
        return false;
      }
      HANDLE waits[2] = {stopEvent, ioEvent};
      const DWORD waitRes = WaitForMultipleObjects(2, waits, FALSE, INFINITE);
      if (waitRes != WAIT_OBJECT_0 + 1) {
        CancelIoEx(hPipe, &ov);
        DWORD dummy = 0;
        GetOverlappedResult(hPipe, &ov, &dummy, TRUE);
        return false;
      }
      if (!GetOverlappedResult(hPipe, &ov, &got, FALSE)) {
        return false;
      }
    }
    if (got == 0) {
      return false;
    }
    total += got;
  }
  return true;
}

bool writeAllOverlapped(HANDLE hPipe, const void* src, DWORD len, HANDLE stopEvent, HANDLE ioEvent) {
  const auto* in = static_cast<const uint8_t*>(src);
  DWORD sent = 0;
  while (sent < len) {
    ResetEvent(ioEvent);
    OVERLAPPED ov{};
    ov.hEvent = ioEvent;
    DWORD wrote = 0;
    if (!WriteFile(hPipe, in + sent, len - sent, &wrote, &ov)) {
      const DWORD err = GetLastError();
      if (err != ERROR_IO_PENDING) {
        return false;
      }
      HANDLE waits[2] = {stopEvent, ioEvent};
      const DWORD waitRes = WaitForMultipleObjects(2, waits, FALSE, INFINITE);
      if (waitRes != WAIT_OBJECT_0 + 1) {
        CancelIoEx(hPipe, &ov);
        DWORD dummy = 0;
        GetOverlappedResult(hPipe, &ov, &dummy, TRUE);
        return false;
      }
      if (!GetOverlappedResult(hPipe, &ov, &wrote, FALSE)) {
        return false;
      }
    }
    if (wrote == 0) {
      return false;
    }
    sent += wrote;
  }
  return true;
}

}  // namespace

PipeServer::PipeServer(std::wstring pipeName, std::wstring sddl, IRpcDispatcher& dispatcher)
    : pipeName_(std::move(pipeName)),
      sddl_(std::move(sddl)),
      dispatcher_(dispatcher) {}

PipeServer::~PipeServer() { stop(); }

HANDLE PipeServer::createPipeInstance(bool firstInstance) {
  // CRITICAL: Use PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT so clients calling
  // ReadFile(&respLen, 4) before reading the frame body never fail with ERROR_MORE_DATA.
  const DWORD openMode = PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED |
                         (firstInstance ? FILE_FLAG_FIRST_PIPE_INSTANCE : 0u);
  return CreateNamedPipeW(
      pipeName_.c_str(),
      openMode,
      PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT,
      PIPE_UNLIMITED_INSTANCES,
      kPipeBufferBytes,
      kPipeBufferBytes,
      0,
      secAttrs_.get());
}

bool PipeServer::start() {
  if (running_.load()) {
    return true;
  }
  if (!secAttrs_.init(sddl_)) {
    return false;
  }
  stopEvent_ = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (stopEvent_ == nullptr) {
    return false;
  }
  HANDLE firstPipe = createPipeInstance(true);
  if (firstPipe == INVALID_HANDLE_VALUE) {
    CloseHandle(stopEvent_);
    stopEvent_ = nullptr;
    return false;
  }
  running_.store(true);
  acceptThread_ = std::thread([this, firstPipe]() { acceptLoop(firstPipe); });
  return true;
}

void PipeServer::stop() {
  if (!running_.exchange(false)) {
    if (acceptThread_.joinable()) {
      acceptThread_.join();
    }
    if (stopEvent_ != nullptr) {
      CloseHandle(stopEvent_);
      stopEvent_ = nullptr;
    }
    return;
  }
  if (stopEvent_ != nullptr) {
    SetEvent(stopEvent_);
  }
  if (acceptThread_.joinable()) {
    acceptThread_.join();
  }
  std::vector<std::shared_ptr<ClientWorker>> workers;
  {
    std::lock_guard<std::mutex> lock(clientsMutex_);
    workers.swap(clients_);
  }
  for (auto& w : workers) {
    if (w->thread.joinable()) {
      w->thread.join();
    }
  }
  if (stopEvent_ != nullptr) {
    CloseHandle(stopEvent_);
    stopEvent_ = nullptr;
  }
}

void PipeServer::reapFinishedClients() {
  std::vector<std::shared_ptr<ClientWorker>> finished;
  {
    std::lock_guard<std::mutex> lock(clientsMutex_);
    auto it = std::remove_if(clients_.begin(), clients_.end(),
                             [&](const std::shared_ptr<ClientWorker>& w) {
                               if (w->finished.load()) {
                                 finished.push_back(w);
                                 return true;
                               }
                               return false;
                             });
    clients_.erase(it, clients_.end());
  }
  for (auto& w : finished) {
    if (w->thread.joinable()) {
      w->thread.join();
    }
  }
}

void PipeServer::acceptLoop(HANDLE firstPipe) {
  HANDLE connectEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (connectEvent == nullptr) {
    if (firstPipe != INVALID_HANDLE_VALUE) {
      CloseHandle(firstPipe);
    }
    return;
  }

  HANDLE pendingPipe = firstPipe;
  while (running_.load()) {
    reapFinishedClients();

    if (pendingPipe == INVALID_HANDLE_VALUE) {
      pendingPipe = createPipeInstance();
      if (pendingPipe == INVALID_HANDLE_VALUE) {
        if (WaitForSingleObject(stopEvent_, 50) == WAIT_OBJECT_0) {
          break;
        }
        continue;
      }
    }

    ResetEvent(connectEvent);
    OVERLAPPED ov{};
    ov.hEvent = connectEvent;
    bool connected = false;
    if (ConnectNamedPipe(pendingPipe, &ov)) {
      connected = true;
    } else {
      const DWORD err = GetLastError();
      if (err == ERROR_PIPE_CONNECTED) {
        connected = true;
      } else if (err == ERROR_IO_PENDING) {
        HANDLE waits[2] = {stopEvent_, connectEvent};
        const DWORD waitRes = WaitForMultipleObjects(2, waits, FALSE, INFINITE);
        if (waitRes == WAIT_OBJECT_0 + 1) {
          DWORD dummy = 0;
          if (GetOverlappedResult(pendingPipe, &ov, &dummy, FALSE)) {
            connected = true;
          }
        } else {
          CancelIoEx(pendingPipe, &ov);
          DWORD dummy = 0;
          GetOverlappedResult(pendingPipe, &ov, &dummy, TRUE);
        }
      }
    }

    if (!running_.load()) {
      CloseHandle(pendingPipe);
      pendingPipe = INVALID_HANDLE_VALUE;
      break;
    }

    if (!connected) {
      CloseHandle(pendingPipe);
      pendingPipe = INVALID_HANDLE_VALUE;
      continue;
    }

    HANDLE clientPipe = pendingPipe;
    pendingPipe = createPipeInstance();

    auto worker = std::make_shared<ClientWorker>();
    worker->connectionId = nextConnectionId_.fetch_add(1);
    {
      std::lock_guard<std::mutex> lock(clientsMutex_);
      clients_.push_back(worker);
    }
    worker->thread = std::thread([this, clientPipe, worker]() {
      clientLoop(clientPipe, worker);
    });
  }

  if (pendingPipe != INVALID_HANDLE_VALUE) {
    CloseHandle(pendingPipe);
  }
  CloseHandle(connectEvent);
}

void PipeServer::clientLoop(HANDLE hPipe, std::shared_ptr<ClientWorker> self) {
  HANDLE ioEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (ioEvent != nullptr) {
    while (running_.load()) {
      uint32_t bodyLen = 0;
      if (!readExactOverlapped(hPipe, &bodyLen, sizeof(bodyLen), stopEvent_, ioEvent)) {
        break;
      }
      // Validate bounded frame size BEFORE allocating any heap buffer (T2-F07-02).
      if (!zg::ipc::validateBodyLength(bodyLen)) {
        break;
      }
      std::vector<uint8_t> body(bodyLen);
      if (!readExactOverlapped(hPipe, body.data(), bodyLen, stopEvent_, ioEvent)) {
        break;
      }
      zg::ipc::MsgHeader hdr{};
      const uint8_t* payload = nullptr;
      size_t payloadLen = 0;
      if (!zg::ipc::decodeBodyHeader(body.data(), body.size(), hdr, payload, payloadLen)) {
        break;
      }
      const std::vector<uint8_t> respFrame =
          dispatcher_.dispatchRequest(self->connectionId, hdr, payload, payloadLen);
      if (respFrame.empty()) {
        break;
      }
      if (!writeAllOverlapped(hPipe, respFrame.data(),
                              static_cast<DWORD>(respFrame.size()), stopEvent_, ioEvent)) {
        break;
      }
    }
    CloseHandle(ioEvent);
  }

  DisconnectNamedPipe(hPipe);
  CloseHandle(hPipe);
  if (running_.load()) {
    dispatcher_.dispatchDisconnect(self->connectionId);
  }
  self->finished.store(true);
}

}  // namespace zg::server
