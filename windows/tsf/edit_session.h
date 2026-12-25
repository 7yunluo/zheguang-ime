// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_EDIT_SESSION_H_
#define ZG_WINDOWS_TSF_EDIT_SESSION_H_

#include <msctf.h>

#include <atomic>
#include <cstdint>
#include <string>

#include "ipc_protocol.h"

namespace zg::tsf {

class TextService;

inline constexpr ULONG_PTR kSyntheticCaretMoveTag = 0x5A474D56ULL;  // 'ZGMV'

std::wstring utf8ToWide(const std::string& utf8);
std::string wideToUtf8(const std::wstring& wide);
LONG utf8ByteOffsetToUtf16Index(const std::string& utf8, uint32_t byteOffset);
void sendSyntheticCaretMove(int32_t cursorBackSteps);

class ReadContextSession final : public ITfEditSession {
 public:
  struct Result {
    zg::ipc::WireRect caret{};
    std::string surroundingBeforeUTF8;
    std::string surroundingAfterUTF8;
    uint32_t inputScopeFlags = zg::ipc::kInputScopeNone;
    bool hasSelection = false;
    bool exactCaret = false;
    bool needsLayout = false;
    bool ok = false;
  };

  ReadContextSession(TextService* service, ITfContext* context, Result* outResult,
                     bool needSurrounding = true, bool readInputScope = false);
  ~ReadContextSession();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // ITfEditSession
  IFACEMETHODIMP DoEditSession(TfEditCookie ec) override;

 private:
  std::atomic<long> refCount_{1};
  TextService* service_ = nullptr;
  ITfContext* context_ = nullptr;
  Result* outResult_ = nullptr;
  bool needSurrounding_ = true;
  bool readInputScope_ = false;
};

class ApplyResponseSession final : public ITfEditSession {
 public:
  ApplyResponseSession(TextService* service, ITfContext* context,
                       std::string commitTextUTF8, int32_t cursorBackSteps,
                       std::string preeditUTF8, uint32_t preeditCaretBytes);
  ~ApplyResponseSession();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // ITfEditSession
  IFACEMETHODIMP DoEditSession(TfEditCookie ec) override;

  void setInSyncCall(bool inSync) { inSyncCall_ = inSync; }
  bool didRun() const { return didRun_; }
  int32_t deferredCaretSteps() const { return deferredCaretSteps_; }
  bool needsDeferredPreedit() const { return needsDeferredPreedit_; }

 private:
  void applyDisplayAttr(TfEditCookie ec, ITfRange* range);
  void clearDisplayAttr(TfEditCookie ec, ITfRange* range);

  std::atomic<long> refCount_{1};
  TextService* service_ = nullptr;
  ITfContext* context_ = nullptr;
  std::string commitTextUTF8_;
  int32_t cursorBackSteps_ = 0;
  std::string preeditUTF8_;
  uint32_t preeditCaretBytes_ = 0;
  bool inSyncCall_ = true;
  bool didRun_ = false;
  int32_t deferredCaretSteps_ = 0;
  bool needsDeferredPreedit_ = false;
};

class EndTransientCompositionSession final : public ITfEditSession {
 public:
  EndTransientCompositionSession(TextService* service, ITfContext* context,
                                 int32_t deferredCaretSteps,
                                 std::string deferredPreeditUTF8,
                                 uint32_t deferredPreeditCaretBytes);
  ~EndTransientCompositionSession();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // ITfEditSession
  IFACEMETHODIMP DoEditSession(TfEditCookie ec) override;

  void setInSyncCall(bool inSync) { inSyncCall_ = inSync; }
  bool didRun() const { return didRun_; }

 private:
  std::atomic<long> refCount_{1};
  TextService* service_ = nullptr;
  ITfContext* context_ = nullptr;
  int32_t deferredCaretSteps_ = 0;
  std::string deferredPreeditUTF8_;
  uint32_t deferredPreeditCaretBytes_ = 0;
  bool inSyncCall_ = true;
  bool didRun_ = false;
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_EDIT_SESSION_H_
