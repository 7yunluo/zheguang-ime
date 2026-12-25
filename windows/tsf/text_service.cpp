// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "text_service.h"
#include "display_attr.h"
#include "edit_session.h"
#include "lang_bar.h"
#include "tsf_guids.h"

#include <shlobj.h>

#include <new>
#include <string>

namespace zg::tsf {

namespace {

constexpr wchar_t kNotifyWndClass[] = L"ZheGuangTsfNotifyWnd";

std::wstring moduleDirectory() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(g_hInst, buf.data(),
                                       static_cast<DWORD>(buf.size()));
    if (n == 0) return {};
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  const size_t slash = buf.find_last_of(L"\\/");
  return slash == std::wstring::npos ? std::wstring() : buf.substr(0, slash);
}

bool fileExists(const std::wstring& path) {
  if (path.empty()) return false;
  const DWORD attr = GetFileAttributesW(path.c_str());
  return attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::string resolveCurrentProcessAppId() {
  std::wstring buf(MAX_PATH, L'\0');
  DWORD size = static_cast<DWORD>(buf.size());
  bool ok = false;
  for (;;) {
    size = static_cast<DWORD>(buf.size());
    if (QueryFullProcessImageNameW(GetCurrentProcess(), 0, buf.data(), &size) && size > 0) {
      buf.resize(size);
      ok = true;
      break;
    }
    if (GetLastError() == ERROR_INSUFFICIENT_BUFFER && buf.size() < 32768) {
      buf.resize(buf.size() * 2);
      continue;
    }
    break;
  }
  if (!ok) {
    buf.assign(MAX_PATH, L'\0');
    for (;;) {
      const DWORD n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
      if (n == 0) return {};
      if (n < buf.size() - 1) {
        buf.resize(n);
        ok = true;
        break;
      }
      if (buf.size() >= 32768) return {};
      buf.resize(buf.size() * 2);
    }
  }
  if (!ok || buf.empty()) return {};
  const size_t slash = buf.find_last_of(L"\\/");
  std::wstring name = (slash == std::wstring::npos) ? buf : buf.substr(slash + 1);
  for (wchar_t& ch : name) {
    if (ch >= L'A' && ch <= L'Z') {
      ch = static_cast<wchar_t>(ch - L'A' + L'a');
    }
  }
  return wideToUtf8(name);
}

bool isSelfServerProcess() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) return false;
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  const size_t slash = buf.find_last_of(L"\\/");
  const std::wstring name = (slash == std::wstring::npos) ? buf : buf.substr(slash + 1);
  return _wcsicmp(name.c_str(), L"ZheGuangServer.exe") == 0;
}

std::wstring findSettingsExe() {
  const std::wstring dir = moduleDirectory();
  if (!dir.empty()) {
    const std::wstring local = dir + L"\\ZheGuangSettings.exe";
    if (fileExists(local)) return local;
  }
  PWSTR pf = nullptr;
  std::wstring pfDir = L"C:\\Program Files";
  if (SUCCEEDED(SHGetKnownFolderPath(FOLDERID_ProgramFilesX64, 0, nullptr, &pf)) && pf) {
    pfDir = pf;
    CoTaskMemFree(pf);
  } else if (pf) {
    CoTaskMemFree(pf);
  }
  const std::wstring installed = pfDir + L"\\ZheGuang\\ZheGuangSettings.exe";
  if (fileExists(installed)) return installed;
  return {};
}

// A wizard may activate TSF while it is still constructing the next page.
// Inspect the actual keyboard focus: the TSF view can still name the old page
// or the whole dialog. An in-place label editor has its own Edit HWND.
enum class DialogFocus { Outside, Navigation, Other };

DialogFocus dialogFocus() {
  const HWND focus = GetFocus();
  const HWND root = focus ? GetAncestor(focus, GA_ROOT) : GetActiveWindow();
  wchar_t cls[64]{};
  if (!root || !GetClassNameW(root, cls, static_cast<int>(std::size(cls))) ||
      wcscmp(cls, L"#32770") != 0) {
    return DialogFocus::Outside;
  }
  if (!focus || focus == root) return DialogFocus::Navigation;
  if (!GetClassNameW(focus, cls, static_cast<int>(std::size(cls)))) {
    return DialogFocus::Other;
  }
  if (_wcsicmp(cls, L"Button") == 0 || _wcsicmp(cls, L"Static") == 0 ||
      _wcsicmp(cls, L"SysTreeView32") == 0 || _wcsicmp(cls, L"SysListView32") == 0 ||
      wcscmp(cls, L"#32770") == 0) {
    return DialogFocus::Navigation;
  }
  return DialogFocus::Other;
}

bool isNonEditableShellWindow(HWND hwnd) {
  if (hwnd == nullptr) return false;
  wchar_t cls[64]{};
  if (GetClassNameW(hwnd, cls, static_cast<int>(std::size(cls))) <= 0) {
    return false;
  }
  static constexpr const wchar_t* kNonEditableShellClasses[] = {
      L"Shell_TrayWnd",
      L"Shell_SecondaryTrayWnd",
      L"MSTaskListWClass",
      L"MSTaskSwWClass",
      L"TrayNotifyWnd",
      L"NotifyIconOverflowWindow",
      L"TaskListThumbnailWnd",
  };
  for (const wchar_t* name : kNonEditableShellClasses) {
    if (_wcsicmp(cls, name) == 0) {
      return true;
    }
  }
  return false;
}

bool adviseCompartment(ITfThreadMgr* tm, ITfCompartmentEventSink* sink, REFGUID guid,
                       DWORD& outCookie) {
  outCookie = TF_INVALID_COOKIE;
  if (!tm || !sink) return false;
  ITfCompartmentMgr* compMgr = nullptr;
  if (FAILED(tm->QueryInterface(IID_PPV_ARGS(&compMgr))) || !compMgr) return false;
  ITfCompartment* comp = nullptr;
  bool ok = false;
  if (SUCCEEDED(compMgr->GetCompartment(guid, &comp)) && comp) {
    ITfSource* src = nullptr;
    if (SUCCEEDED(comp->QueryInterface(IID_PPV_ARGS(&src))) && src) {
      ok = SUCCEEDED(src->AdviseSink(IID_ITfCompartmentEventSink, sink, &outCookie));
      src->Release();
    }
    comp->Release();
  }
  compMgr->Release();
  return ok;
}

void unadviseCompartment(ITfThreadMgr* tm, REFGUID guid, DWORD& cookie) {
  if (!tm || cookie == TF_INVALID_COOKIE) return;
  ITfCompartmentMgr* compMgr = nullptr;
  if (SUCCEEDED(tm->QueryInterface(IID_PPV_ARGS(&compMgr))) && compMgr) {
    ITfCompartment* comp = nullptr;
    if (SUCCEEDED(compMgr->GetCompartment(guid, &comp)) && comp) {
      ITfSource* src = nullptr;
      if (SUCCEEDED(comp->QueryInterface(IID_PPV_ARGS(&src))) && src) {
        src->UnadviseSink(cookie);
        src->Release();
      }
      comp->Release();
    }
    compMgr->Release();
  }
  cookie = TF_INVALID_COOKIE;
}

}  // namespace

TextService::TextService() {
  dllAddRef();
  popupProxy_.setMouseCallback(
      [this](const zg::ipc::PopupMouseRequest& req) { handlePopupMouse(req); });
}

TextService::~TextService() {
  unadviseVoiceEditSink();
  unadviseLayoutSink();
  popupProxy_.destroy();
  uninitLangBar();
  clearTransientCompositionPtr();
  clearCompositionPtr();
  destroyNotifyWindow();
  dllRelease();
}

IFACEMETHODIMP TextService::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;

  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfTextInputProcessor) ||
      IsEqualIID(riid, IID_ITfTextInputProcessorEx)) {
    *ppvObj = static_cast<ITfTextInputProcessorEx*>(this);
  } else if (IsEqualIID(riid, IID_ITfThreadMgrEventSink)) {
    *ppvObj = static_cast<ITfThreadMgrEventSink*>(this);
  } else if (IsEqualIID(riid, IID_ITfKeyEventSink)) {
    *ppvObj = static_cast<ITfKeyEventSink*>(this);
  } else if (IsEqualIID(riid, IID_ITfCompositionSink)) {
    *ppvObj = static_cast<ITfCompositionSink*>(this);
  } else if (IsEqualIID(riid, IID_ITfTextLayoutSink)) {
    *ppvObj = static_cast<ITfTextLayoutSink*>(this);
  } else if (IsEqualIID(riid, IID_ITfTextEditSink)) {
    *ppvObj = static_cast<ITfTextEditSink*>(this);
  } else if (IsEqualIID(riid, IID_ITfCompartmentEventSink)) {
    *ppvObj = static_cast<ITfCompartmentEventSink*>(this);
  } else if (IsEqualIID(riid, IID_ITfDisplayAttributeProvider)) {
    *ppvObj = static_cast<ITfDisplayAttributeProvider*>(this);
  } else if (IsEqualIID(riid, IID_ITfFunctionProvider)) {
    *ppvObj = static_cast<ITfFunctionProvider*>(this);
  } else if (IsEqualIID(riid, IID_ITfFunction) || IsEqualIID(riid, IID_ITfFnConfigure)) {
    *ppvObj = static_cast<ITfFnConfigure*>(this);
  } else {
    return E_NOINTERFACE;
  }

  AddRef();
  return S_OK;
}

IFACEMETHODIMP_(ULONG) TextService::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) TextService::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) {
    delete this;
  }
  return static_cast<ULONG>(next);
}

void TextService::setComposition(ITfComposition* comp) {
  if (composition_ == comp) return;
  if (composition_) {
    composition_->Release();
  }
  composition_ = comp;
}

void TextService::clearCompositionPtr() {
  if (composition_) {
    composition_->Release();
    composition_ = nullptr;
  }
}

void TextService::setTransientComposition(ITfComposition* comp, ITfContext* context) {
  if (transientComposition_ == comp && transientCompCtx_ == context) return;
  if (transientComposition_ != comp) {
    if (transientComposition_) {
      transientComposition_->Release();
    }
    transientComposition_ = comp;
  }
  if (transientCompCtx_ != context) {
    if (transientCompCtx_) {
      transientCompCtx_->Release();
    }
    transientCompCtx_ = context;
    if (transientCompCtx_) {
      transientCompCtx_->AddRef();
    }
  }
}

ITfComposition* TextService::detachTransientComposition(ITfContext* expectedContext) {
  if (!transientComposition_) return nullptr;
  if (expectedContext != nullptr && transientCompCtx_ != expectedContext) {
    return nullptr;
  }
  ITfComposition* out = transientComposition_;
  transientComposition_ = nullptr;
  if (transientCompCtx_) {
    transientCompCtx_->Release();
    transientCompCtx_ = nullptr;
  }
  return out;
}

void TextService::clearTransientCompositionPtr() {
  if (transientComposition_) {
    transientComposition_->Release();
    transientComposition_ = nullptr;
  }
  if (transientCompCtx_) {
    transientCompCtx_->Release();
    transientCompCtx_ = nullptr;
  }
}

LRESULT CALLBACK TextService::notifyWndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  if (msg == WM_NCCREATE) {
    const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
    SetWindowLongPtrW(hwnd, GWLP_USERDATA,
                      reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
    return TRUE;
  }
  auto* self = reinterpret_cast<TextService*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  if (self && msg == WM_ZG_PENDING_COMMIT) {
    if (wp == zg::ipc::kNotifyPopupFrame) {
      self->syncClientPopup();
    } else if (wp == zg::ipc::kNotifyAsciiMode) {
      const bool nextAscii = (lp != 0);
      if (nextAscii != self->asciiMode_) {
        self->syncAsciiState(nextAscii, /*updateCompartments=*/true);
      }
    } else if (wp == zg::ipc::kNotifyVoiceConfig) {
      const uint32_t packed = static_cast<uint32_t>(lp);
      const uint16_t holdVk = static_cast<uint16_t>(packed & zg::ipc::kVoiceNotifyVkMask);
      const bool trackCaret = (packed & zg::ipc::kVoiceNotifyTrackCaretBit) != 0;
      const bool listening = (packed & zg::ipc::kVoiceNotifyListeningBit) != 0;
      self->applyVoiceConfig(holdVk, trackCaret, listening);
    } else {
      self->handlePendingCommitNotification();
      if (self->clientPopup_) {
        self->syncClientPopup();
      }
    }
    return 0;
  }
  if (self && msg == WM_ZG_CARET_MOVE) {
    if (self->focusSentActive_ && !self->contextDisabled_) {
      sendSyntheticCaretMove(static_cast<int32_t>(lp));
    }
    return 0;
  }
  if (self && msg == WM_ZG_REFRESH_CARET) {
    if (self->popupVisible_ && self->threadMgr_ && self->ipc_.isConnected()) {
      ITfDocumentMgr* focusDim = nullptr;
      if (SUCCEEDED(self->threadMgr_->GetFocus(&focusDim)) && focusDim) {
        ITfContext* topCtx = nullptr;
        if (SUCCEEDED(focusDim->GetTop(&topCtx)) && topCtx) {
          self->refreshCaretPosition(topCtx, /*requireExact=*/true);
          topCtx->Release();
        }
        focusDim->Release();
      }
    }
    return 0;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

bool TextService::createNotifyWindow() {
  if (notifyHwnd_) return true;
  WNDCLASSEXW wc{};
  wc.cbSize = sizeof(wc);
  wc.lpfnWndProc = notifyWndProc;
  wc.hInstance = g_hInst;
  wc.lpszClassName = kNotifyWndClass;
  RegisterClassExW(&wc);

  notifyHwnd_ = CreateWindowExW(0, kNotifyWndClass, L"", 0, 0, 0, 0, 0, HWND_MESSAGE,
                                nullptr, g_hInst, this);
  if (notifyHwnd_) {
    ChangeWindowMessageFilterEx(notifyHwnd_, WM_ZG_PENDING_COMMIT, MSGFLT_ALLOW,
                                nullptr);
  }
  return notifyHwnd_ != nullptr;
}

void TextService::destroyNotifyWindow() {
  if (notifyHwnd_) {
    DestroyWindow(notifyHwnd_);
    notifyHwnd_ = nullptr;
  }
}

void TextService::registerDisplayAttributeAtom() {
  if (displayAttrAtom_ != TF_INVALID_GUIDATOM) return;
  ITfCategoryMgr* catMgr = nullptr;
  if (SUCCEEDED(CoCreateInstance(CLSID_TF_CategoryMgr, nullptr, CLSCTX_INPROC_SERVER,
                                 IID_PPV_ARGS(&catMgr))) &&
      catMgr) {
    catMgr->RegisterGUID(GUID_ZheGuangDisplayAttrInput, &displayAttrAtom_);
    catMgr->Release();
  }
}

void TextService::adviseSinks() {
  if (!threadMgr_) return;

  ITfSource* src = nullptr;
  if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&src))) && src) {
    src->AdviseSink(IID_ITfThreadMgrEventSink,
                    static_cast<ITfThreadMgrEventSink*>(this),
                    &threadMgrEventSinkCookie_);
    src->Release();
  }

  ITfKeystrokeMgr* keyMgr = nullptr;
  if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&keyMgr))) && keyMgr) {
    keyMgr->AdviseKeyEventSink(clientId_, static_cast<ITfKeyEventSink*>(this), TRUE);
    keyMgr->Release();
  }

  ITfSourceSingle* srcSingle = nullptr;
  if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&srcSingle))) && srcSingle) {
    srcSingle->AdviseSingleSink(clientId_, IID_ITfFunctionProvider,
                                static_cast<ITfFunctionProvider*>(this));
    functionProviderCookie_ = 1;
    srcSingle->Release();
  }

  auto* compSink = static_cast<ITfCompartmentEventSink*>(this);
  adviseCompartment(threadMgr_, compSink, GUID_COMPARTMENT_KEYBOARD_DISABLED,
                    compDisabledCookie_);
  adviseCompartment(threadMgr_, compSink, GUID_COMPARTMENT_EMPTYCONTEXT,
                    compEmptyCookie_);
  adviseCompartment(threadMgr_, compSink, GUID_COMPARTMENT_KEYBOARD_OPENCLOSE,
                    compOpenCloseCookie_);
  adviseCompartment(threadMgr_, compSink,
                    GUID_COMPARTMENT_KEYBOARD_INPUTMODE_CONVERSION,
                    compConversionCookie_);
}

void TextService::unadviseSinks() {
  if (!threadMgr_) return;

  unadviseCompartment(threadMgr_, GUID_COMPARTMENT_KEYBOARD_DISABLED,
                      compDisabledCookie_);
  unadviseCompartment(threadMgr_, GUID_COMPARTMENT_EMPTYCONTEXT, compEmptyCookie_);
  unadviseCompartment(threadMgr_, GUID_COMPARTMENT_KEYBOARD_OPENCLOSE,
                      compOpenCloseCookie_);
  unadviseCompartment(threadMgr_, GUID_COMPARTMENT_KEYBOARD_INPUTMODE_CONVERSION,
                      compConversionCookie_);

  if (functionProviderCookie_ != TF_INVALID_COOKIE) {
    ITfSourceSingle* srcSingle = nullptr;
    if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&srcSingle))) && srcSingle) {
      srcSingle->UnadviseSingleSink(clientId_, IID_ITfFunctionProvider);
      srcSingle->Release();
    }
    functionProviderCookie_ = TF_INVALID_COOKIE;
  }

  ITfKeystrokeMgr* keyMgr = nullptr;
  if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&keyMgr))) && keyMgr) {
    keyMgr->UnadviseKeyEventSink(clientId_);
    keyMgr->Release();
  }

  if (threadMgrEventSinkCookie_ != TF_INVALID_COOKIE) {
    ITfSource* src = nullptr;
    if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&src))) && src) {
      src->UnadviseSink(threadMgrEventSinkCookie_);
      src->Release();
    }
    threadMgrEventSinkCookie_ = TF_INVALID_COOKIE;
  }
  unadviseVoiceEditSink();
  unadviseLayoutSink();
}

void TextService::adviseLayoutSink(ITfContext* context) {
  if (context == layoutSinkCtx_ && layoutSinkCookie_ != TF_INVALID_COOKIE) {
    return;
  }
  unadviseLayoutSink();
  if (!context) return;
  ITfSource* src = nullptr;
  if (SUCCEEDED(context->QueryInterface(IID_PPV_ARGS(&src))) && src) {
    DWORD cookie = TF_INVALID_COOKIE;
    if (SUCCEEDED(src->AdviseSink(IID_ITfTextLayoutSink,
                                  static_cast<ITfTextLayoutSink*>(this), &cookie))) {
      layoutSinkCtx_ = context;
      layoutSinkCtx_->AddRef();
      layoutSinkCookie_ = cookie;
    }
    src->Release();
  }
}

void TextService::unadviseLayoutSink() {
  // UnadviseSink and Release can re-enter us during destruction of a dialog page.
  ITfContext* context = layoutSinkCtx_;
  const DWORD cookie = layoutSinkCookie_;
  layoutSinkCtx_ = nullptr;
  layoutSinkCookie_ = TF_INVALID_COOKIE;
  if (!context) return;
  if (cookie != TF_INVALID_COOKIE) {
    ITfSource* src = nullptr;
    if (SUCCEEDED(context->QueryInterface(IID_PPV_ARGS(&src))) && src) {
      src->UnadviseSink(cookie);
      src->Release();
    }
  }
  context->Release();
}

void TextService::adviseVoiceEditSink(ITfContext* context) {
  if (!voiceTrackCaret_ || !context) return;
  if (context == voiceEditSinkCtx_ && voiceEditSinkCookie_ != TF_INVALID_COOKIE) {
    return;
  }
  unadviseVoiceEditSink();
  ITfSource* src = nullptr;
  if (SUCCEEDED(context->QueryInterface(IID_PPV_ARGS(&src))) && src) {
    DWORD cookie = TF_INVALID_COOKIE;
    if (SUCCEEDED(src->AdviseSink(IID_ITfTextEditSink,
                                  static_cast<ITfTextEditSink*>(this), &cookie))) {
      voiceEditSinkCtx_ = context;
      voiceEditSinkCtx_->AddRef();
      voiceEditSinkCookie_ = cookie;
    }
    src->Release();
  }
}

void TextService::unadviseVoiceEditSink() {
  ITfContext* context = voiceEditSinkCtx_;
  const DWORD cookie = voiceEditSinkCookie_;
  voiceEditSinkCtx_ = nullptr;
  voiceEditSinkCookie_ = TF_INVALID_COOKIE;
  if (!context) return;
  if (cookie != TF_INVALID_COOKIE) {
    ITfSource* src = nullptr;
    if (SUCCEEDED(context->QueryInterface(IID_PPV_ARGS(&src))) && src) {
      src->UnadviseSink(cookie);
      src->Release();
    }
  }
  context->Release();
}

void TextService::applyVoiceConfig(uint16_t holdVk, bool trackCaret, bool listening) {
  const bool wasTracking = voiceTrackCaret_;
  voiceHoldVk_ = holdVk;
  voiceTrackCaret_ = trackCaret;
  voiceListening_ = listening;
  if (!trackCaret) {
    unadviseVoiceEditSink();
    return;
  }
  if (!wasTracking && threadMgr_ && ipc_.isConnected()) {
    ITfDocumentMgr* focusDim = nullptr;
    if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
      ITfContext* topCtx = nullptr;
      if (SUCCEEDED(focusDim->GetTop(&topCtx)) && topCtx) {
        adviseLayoutSink(topCtx);
        adviseVoiceEditSink(topCtx);
        maybeRefreshVoiceCaret(topCtx, /*force=*/true);
        topCtx->Release();
      }
      focusDim->Release();
    }
  }
}

void TextService::syncVoiceConfigFromHello() {
  uint16_t holdVk = 0;
  uint8_t flags = 0;
  if (!ipc_.consumeHelloVoiceConfig(holdVk, flags)) return;
  applyVoiceConfig(holdVk,
                   (flags & zg::ipc::kVoiceFlagTrackCaret) != 0,
                   (flags & zg::ipc::kVoiceFlagListening) != 0);
}

void TextService::maybeRefreshVoiceCaret(ITfContext* context, bool force) {
  if (!voiceTrackCaret_ || !context || !ipc_.isConnected()) return;
  const ULONGLONG now = GetTickCount64();
  if (!force && lastVoiceCaretSentMs_ != 0 && (now - lastVoiceCaretSentMs_) < 80u) {
    return;
  }
  if (refreshCaretPosition(context, /*requireExact=*/false)) {
    lastVoiceCaretSentMs_ = now;
  }
}

void TextService::scheduleSyntheticCaretMove(int32_t cursorBackSteps) {
  if (cursorBackSteps == 0) return;
  if (notifyHwnd_ != nullptr && IsWindow(notifyHwnd_)) {
    if (PostMessageW(notifyHwnd_, WM_ZG_CARET_MOVE, 0,
                     static_cast<LPARAM>(cursorBackSteps))) {
      return;
    }
  }
  sendSyntheticCaretMove(cursorBackSteps);
}

void TextService::scheduleCaretRefresh() {
  if (notifyHwnd_ != nullptr && IsWindow(notifyHwnd_)) {
    PostMessageW(notifyHwnd_, WM_ZG_REFRESH_CARET, 0, 0);
  }
}

bool TextService::refreshCaretPosition(ITfContext* context, bool requireExact) {
  if (!context || !ipc_.isConnected()) return false;
  ReadContextSession::Result ctxInfo;
  auto* readSession =
      new (std::nothrow) ReadContextSession(this, context, &ctxInfo, /*needSurrounding=*/false);
  if (!readSession) return false;
  HRESULT hrSession = S_OK;
  context->RequestEditSession(clientId_, readSession, TF_ES_SYNC | TF_ES_READ, &hrSession);
  readSession->Release();

  const bool nonZero =
      ctxInfo.caret.left != 0 || ctxInfo.caret.top != 0 ||
      ctxInfo.caret.right != 0 || ctxInfo.caret.bottom != 0;
  if (!ctxInfo.ok || !nonZero) {
    return false;
  }
  if (requireExact && !ctxInfo.exactCaret) {
    return false;
  }
  lastKeyCaretExact_ = ctxInfo.exactCaret;
  const bool changed =
      ctxInfo.caret.left != lastSentCaret_.left ||
      ctxInfo.caret.top != lastSentCaret_.top ||
      ctxInfo.caret.right != lastSentCaret_.right ||
      ctxInfo.caret.bottom != lastSentCaret_.bottom;
  if (changed) {
    lastSentCaret_ = ctxInfo.caret;
    ipc_.sendFocus(true, ctxInfo.caret, clientPopup_, appId_, lastInputScopeFlags_);
    if (clientPopup_ && popupVisible_) {
      syncClientPopup();
    }
  }
  return true;
}

void TextService::initLangBar() {
  if (!threadMgr_ || langBarButton_) return;
  langBarButton_ = new (std::nothrow) LangBarButton(this);
  if (!langBarButton_) return;

  ITfLangBarItemMgr* lbMgr = nullptr;
  if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&lbMgr))) && lbMgr) {
    if (FAILED(lbMgr->AddItem(langBarButton_))) {
      langBarButton_->detachOwner();
      langBarButton_->Release();
      langBarButton_ = nullptr;
    }
    lbMgr->Release();
  } else {
    langBarButton_->detachOwner();
    langBarButton_->Release();
    langBarButton_ = nullptr;
  }
}

void TextService::uninitLangBar() {
  if (!langBarButton_) return;
  if (threadMgr_) {
    ITfLangBarItemMgr* lbMgr = nullptr;
    if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&lbMgr))) && lbMgr) {
      lbMgr->RemoveItem(langBarButton_);
      lbMgr->Release();
    }
  }
  langBarButton_->detachOwner();
  langBarButton_->Release();
  langBarButton_ = nullptr;
}

IFACEMETHODIMP TextService::Activate(ITfThreadMgr* ptim, TfClientId tid) {
  return ActivateEx(ptim, tid, 0);
}

IFACEMETHODIMP TextService::ActivateEx(ITfThreadMgr* ptim, TfClientId tid,
                                       DWORD dwFlags) {
  if (!ptim) return E_INVALIDARG;
  if (isSelfServerProcess()) {
    return S_OK;
  }
  if (threadMgr_) {
    Deactivate();
  }

  threadMgr_ = ptim;
  threadMgr_->AddRef();
  clientId_ = tid;
  DWORD activeFlags = 0;
  ITfThreadMgrEx* tmEx = nullptr;
  if (SUCCEEDED(ptim->QueryInterface(IID_PPV_ARGS(&tmEx))) && tmEx) {
    tmEx->GetActiveFlags(&activeFlags);
    tmEx->Release();
  }
  uiLess_ = ((dwFlags | activeFlags) & TF_TMF_UIELEMENTENABLEDONLY) != 0;
  asciiMode_ = false;
  contextDisabled_ = false;
  lastFocusedDim_ = nullptr;
  focusSentActive_ = false;
  hasKeyActivitySinceReset_ = false;
  cachedKey_ = {};

  if (appId_.empty()) {
    appId_ = resolveCurrentProcessAppId();
  }
  lastInputScopeFlags_ = zg::ipc::kInputScopeNone;
  createNotifyWindow();
  ipc_.configure(uiLess_, notifyHwnd_, WM_ZG_PENDING_COMMIT, appId_);

  registerDisplayAttributeAtom();
  adviseSinks();
  initLangBar();
  syncAsciiState(false, /*updateCompartments=*/true);

  // Only prewarm / connect when this thread already owns an editable focused document;
  // non-editable shell threads (e.g. explorer.exe taskbar) stay zero-IPC until real input.
  ITfDocumentMgr* focusDim = nullptr;
  if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
    handleFocusDocument(focusDim);
    focusDim->Release();
  } else {
    contextDisabled_ = true;
  }
  return S_OK;
}

IFACEMETHODIMP TextService::Deactivate() {
  cachedKey_ = {};
  if (ipc_.isConnected() && threadMgr_ &&
      (composition_ != nullptr || hasKeyActivitySinceReset_)) {
    std::string commitOnSwitch;
    if (ipc_.sendReset(&commitOnSwitch) && !commitOnSwitch.empty()) {
      ITfDocumentMgr* focusDim = nullptr;
      if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
        ITfContext* topCtx = nullptr;
        if (SUCCEEDED(focusDim->GetTop(&topCtx)) && topCtx) {
          zg::ipc::KeyEventResponse synthetic{};
          synthetic.commitTextUTF8 = std::move(commitOnSwitch);
          applyResponse(topCtx, synthetic, /*asyncFallback=*/true);
          topCtx->Release();
        }
        focusDim->Release();
      }
    }
  }
  lastFocusedDim_ = nullptr;
  focusSentActive_ = false;
  hasKeyActivitySinceReset_ = false;
  popupVisible_ = false;
  lastKeyCaretExact_ = false;
  lastSentCaret_ = {};
  popupProxy_.destroy();
  hostHwnd_ = nullptr;
  hostBand_ = kZbidDesktop;
  clientPopup_ = false;
  ipc_.setClientPopup(false);
  clearTransientCompositionPtr();
  clearCompositionPtr();
  ipc_.sendEndSession();
  uninitLangBar();
  unadviseSinks();
  destroyNotifyWindow();
  if (threadMgr_) {
    threadMgr_->Release();
    threadMgr_ = nullptr;
  }
  clientId_ = TF_CLIENTID_NULL;
  return S_OK;
}

bool TextService::queryCompartmentInt(ITfCompartmentMgr* mgr, REFGUID guid,
                                      LONG& outVal) const {
  if (!mgr) return false;
  ITfCompartment* comp = nullptr;
  if (FAILED(mgr->GetCompartment(guid, &comp)) || !comp) return false;
  VARIANT var{};
  VariantInit(&var);
  const HRESULT hr = comp->GetValue(&var);
  comp->Release();
  if (SUCCEEDED(hr) && (var.vt == VT_I4 || var.vt == VT_BOOL || var.vt == VT_UI4)) {
    outVal = (var.vt == VT_BOOL) ? (var.boolVal != VARIANT_FALSE ? 1 : 0) : var.lVal;
    VariantClear(&var);
    return true;
  }
  VariantClear(&var);
  return false;
}

void TextService::setThreadCompartmentInt(REFGUID guid, LONG val) {
  if (!threadMgr_) return;
  ITfCompartmentMgr* compMgr = nullptr;
  if (FAILED(threadMgr_->QueryInterface(IID_PPV_ARGS(&compMgr))) || !compMgr) return;
  LONG currentVal = 0;
  if (!queryCompartmentInt(compMgr, guid, currentVal) || currentVal != val) {
    ITfCompartment* comp = nullptr;
    if (SUCCEEDED(compMgr->GetCompartment(guid, &comp)) && comp) {
      VARIANT var{};
      VariantInit(&var);
      var.vt = VT_I4;
      var.lVal = val;
      comp->SetValue(clientId_, &var);
      comp->Release();
    }
  }
  compMgr->Release();
}

bool TextService::isKeyInputDisabled(ITfContext* context) const {
  return !context || dialogFocus() == DialogFocus::Navigation || isContextDisabled(context);
}

bool TextService::isContextDisabled(ITfContext* context) const {
  auto checkMgr = [this](ITfCompartmentMgr* mgr) -> bool {
    if (!mgr) return false;
    LONG v = 0;
    if (queryCompartmentInt(mgr, GUID_COMPARTMENT_KEYBOARD_DISABLED, v) && v != 0) {
      return true;
    }
    if (queryCompartmentInt(mgr, GUID_COMPARTMENT_EMPTYCONTEXT, v) && v != 0) {
      return true;
    }
    return false;
  };

  if (threadMgr_) {
    // Check thread-level compartment manager (where msctf sets EMPTYCONTEXT / KEYBOARD_DISABLED
    // for non-editable shell windows such as the Windows taskbar and desktop).
    ITfCompartmentMgr* threadCompMgr = nullptr;
    if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&threadCompMgr))) && threadCompMgr) {
      const bool dis = checkMgr(threadCompMgr);
      threadCompMgr->Release();
      if (dis) return true;
    }
    ITfDocumentMgr* focusDim = nullptr;
    if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
      ITfCompartmentMgr* dimMgr = nullptr;
      if (SUCCEEDED(focusDim->QueryInterface(IID_PPV_ARGS(&dimMgr))) && dimMgr) {
        const bool dis = checkMgr(dimMgr);
        dimMgr->Release();
        if (dis) {
          focusDim->Release();
          return true;
        }
      }
      focusDim->Release();
    }
  }

  if (context) {
    ITfCompartmentMgr* ctxMgr = nullptr;
    if (SUCCEEDED(context->QueryInterface(IID_PPV_ARGS(&ctxMgr))) && ctxMgr) {
      const bool dis = checkMgr(ctxMgr);
      ctxMgr->Release();
      if (dis) return true;
    }
    ITfContextView* view = nullptr;
    if (SUCCEEDED(context->GetActiveView(&view)) && view) {
      HWND hwnd = nullptr;
      if (SUCCEEDED(view->GetWnd(&hwnd)) && hwnd) {
        if (isNonEditableShellWindow(hwnd)) {
          view->Release();
          return true;
        }
        const LONG style = GetWindowLongW(hwnd, GWL_STYLE);
        if ((style & ES_PASSWORD) != 0) {
          view->Release();
          return true;
        }
      }
      view->Release();
    }
  }

  return false;
}

void TextService::syncAsciiState(bool asciiMode, bool updateCompartments) {
  asciiMode_ = asciiMode;
  if (langBarButton_) {
    langBarButton_->setAsciiMode(asciiMode, /*notifySink=*/true);
  }
  if (updateCompartments && !updatingCompartments_) {
    updatingCompartments_ = true;
    setThreadCompartmentInt(GUID_COMPARTMENT_KEYBOARD_OPENCLOSE, 1);
    setThreadCompartmentInt(
        GUID_COMPARTMENT_KEYBOARD_INPUTMODE_CONVERSION,
        asciiMode ? TF_CONVERSIONMODE_ALPHANUMERIC : TF_CONVERSIONMODE_NATIVE);
    updatingCompartments_ = false;
  }
}

void TextService::toggleAsciiModeFromLangBar() {
  const bool next = !asciiMode_;
  zg::ipc::ToggleOptionResponse resp{};
  if (ipc_.sendToggleOption("ascii_mode", next, resp)) {
    syncAsciiState(resp.asciiMode != 0, /*updateCompartments=*/true);
    if (clientPopup_) {
      syncClientPopup();
    }
  } else {
    syncAsciiState(next, /*updateCompartments=*/true);
  }
}

void TextService::handleFocusDocument(ITfDocumentMgr* pdim) {
  cachedKey_ = {};
  tapModVk_ = 0;
  tapModAborted_ = false;
  if (threadMgr_) {
    DWORD activeFlags = 0;
    ITfThreadMgrEx* tmEx = nullptr;
    if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&tmEx))) && tmEx) {
      tmEx->GetActiveFlags(&activeFlags);
      tmEx->Release();
    }
    const bool nowUiLess = (activeFlags & TF_TMF_UIELEMENTENABLEDONLY) != 0;
    if (nowUiLess && !uiLess_) {
      uiLess_ = true;
      if (ipc_.isConnected()) {
        ipc_.sendEndSession();
      }
      ipc_.configure(uiLess_, notifyHwnd_, WM_ZG_PENDING_COMMIT, appId_);
    }
  }
  ITfContext* topCtx = nullptr;
  const DialogFocus focus = dialogFocus();
  if (!pdim || focus == DialogFocus::Navigation || FAILED(pdim->GetTop(&topCtx)) ||
      !topCtx || isContextDisabled(topCtx)) {
    unadviseVoiceEditSink();
    unadviseLayoutSink();
    contextDisabled_ = true;
    lastFocusedDim_ = nullptr;
    hasKeyActivitySinceReset_ = false;
    popupVisible_ = false;
    lastKeyCaretExact_ = false;
    lastSentCaret_ = {};
    lastInputScopeFlags_ = zg::ipc::kInputScopeNone;
    popupProxy_.hide();
    if (focusSentActive_) {
      focusSentActive_ = false;
      if (ipc_.isConnected()) {
        ipc_.sendFocus(false, {}, false);
      }
    }
    if (topCtx) topCtx->Release();
    return;
  }

  lastFocusedDim_ = pdim;
  contextDisabled_ = false;
  updateHostBand(topCtx);
  ReadContextSession::Result ctxInfo;
  if (focus == DialogFocus::Outside) {
    adviseLayoutSink(topCtx);
    if (voiceTrackCaret_) {
      adviseVoiceEditSink(topCtx);
    }
    auto* readSession = new (std::nothrow) ReadContextSession(
        this, topCtx, &ctxInfo, /*needSurrounding=*/false, /*readInputScope=*/true);
    if (readSession) {
      HRESULT hrSession = S_OK;
      topCtx->RequestEditSession(clientId_, readSession, TF_ES_SYNC | TF_ES_READ,
                                 &hrSession);
      readSession->Release();
    }
  } else {
    if (HWND focusHwnd = GetFocus()) {
      const LONG style = GetWindowLongW(focusHwnd, GWL_STYLE);
      if ((style & ES_PASSWORD) != 0) {
        ctxInfo.inputScopeFlags |= zg::ipc::kInputScopePassword;
      }
      if ((style & ES_NUMBER) != 0) {
        ctxInfo.inputScopeFlags |= zg::ipc::kInputScopeNumber;
      }
    }
    if (layoutSinkCtx_ != topCtx) {
      // Do not call GetSelection/GetTextExt while a dialog is building its page.
      // The first key reads the caret and subscribes to layout in handleTestKey.
      unadviseLayoutSink();
    }
  }
  lastKeyCaretExact_ = ctxInfo.exactCaret;
  lastSentCaret_ = ctxInfo.caret;
  lastInputScopeFlags_ = ctxInfo.inputScopeFlags;
  focusSentActive_ =
      ipc_.sendFocus(true, ctxInfo.caret, clientPopup_, appId_, lastInputScopeFlags_);
  if (focusSentActive_) {
    syncVoiceConfigFromHello();
  }
  if (clientPopup_ && (composition_ != nullptr || popupProxy_.isVisible())) {
    syncClientPopup();
  }
  topCtx->Release();
}

void TextService::updateHostBand(ITfContext* context) {
  HWND candidate = nullptr;
  if (context != nullptr) {
    ITfContextView* view = nullptr;
    if (SUCCEEDED(context->GetActiveView(&view)) && view != nullptr) {
      view->GetWnd(&candidate);
      view->Release();
    }
  }
  if (candidate == nullptr) {
    GUITHREADINFO gti{};
    gti.cbSize = sizeof(gti);
    if (GetGUIThreadInfo(GetCurrentThreadId(), &gti)) {
      candidate = gti.hwndFocus ? gti.hwndFocus : gti.hwndActive;
    }
  }
  if (candidate == nullptr) {
    candidate = GetFocus();
  }
  if (candidate != nullptr) {
    HWND root = GetAncestor(candidate, GA_ROOT);
    if (root != nullptr) {
      candidate = root;
    }
  }
  DWORD band = queryWindowBand(candidate);
  if (band <= kZbidDesktop) {
    HWND fg = GetForegroundWindow();
    if (fg != nullptr) {
      DWORD pid = 0;
      GetWindowThreadProcessId(fg, &pid);
      if (pid == GetCurrentProcessId()) {
        const DWORD fgBand = queryWindowBand(fg);
        if (fgBand > band || candidate == nullptr) {
          candidate = fg;
          band = fgBand;
        }
      }
    }
  }
  hostHwnd_ = candidate;
  hostBand_ = band;
  clientPopup_ = !uiLess_ && (candidate != nullptr) && (band > kZbidDesktop);
  ipc_.setClientPopup(clientPopup_);
  if (!clientPopup_ && popupProxy_.isVisible()) {
    popupProxy_.hide();
  }
}

void TextService::syncClientPopup() {
  if (!clientPopup_ || !ipc_.isConnected()) {
    popupProxy_.hide();
    return;
  }
  zg::ipc::PopupFrameResponse frame{};
  if (!ipc_.getPopupFrame(popupProxy_.lastRevision(), frame)) {
    return;
  }
  popupProxy_.present(hostHwnd_, hostBand_, frame);
}

void TextService::handlePopupMouse(const zg::ipc::PopupMouseRequest& req) {
  if (!clientPopup_ || !ipc_.isConnected()) {
    return;
  }
  zg::ipc::PopupMouseResponse resp{};
  if (ipc_.sendPopupMouse(req, resp) && resp.frameDirty != 0) {
    syncClientPopup();
  }
}

void TextService::applyResponse(ITfContext* context,
                                const zg::ipc::KeyEventResponse& resp,
                                bool asyncFallback) {
  if (!context) return;
  const bool hasWork = !resp.commitTextUTF8.empty() || resp.cursorBackSteps != 0 ||
                       !resp.preeditUTF8.empty() || composition_ != nullptr ||
                       hasTransientCompositionFor(context);
  if (!hasWork) return;

  auto* session = new (std::nothrow) ApplyResponseSession(
      this, context, resp.commitTextUTF8, resp.cursorBackSteps, resp.preeditUTF8,
      resp.preeditCaretBytes);
  if (!session) return;

  HRESULT hrSession = S_OK;
  const DWORD primaryFlags =
      asyncFallback ? (TF_ES_ASYNCDONTCARE | TF_ES_READWRITE)
                    : (TF_ES_SYNC | TF_ES_READWRITE);
  HRESULT hr = context->RequestEditSession(clientId_, session, primaryFlags, &hrSession);
  if (!asyncFallback && (hr == TF_E_SYNCHRONOUS || hrSession == TF_E_SYNCHRONOUS)) {
    context->RequestEditSession(clientId_, session,
                                TF_ES_ASYNCDONTCARE | TF_ES_READWRITE, &hrSession);
  }
  session->setInSyncCall(false);
  const bool ranSync = session->didRun();
  const int32_t pendingCaretSteps = session->deferredCaretSteps();
  const bool pendingPreedit = session->needsDeferredPreedit();
  session->Release();

  if (!ranSync) {
    // Queued asynchronously; ApplyResponseSession::DoEditSession schedules the follow-up.
    return;
  }

  if (hasTransientCompositionFor(context)) {
    auto* endSession = new (std::nothrow) EndTransientCompositionSession(
        this, context, pendingCaretSteps,
        pendingPreedit ? resp.preeditUTF8 : std::string(),
        pendingPreedit ? resp.preeditCaretBytes : 0);
    if (endSession) {
      HRESULT hrEndSess = S_OK;
      const DWORD endFlags =
          asyncFallback ? (TF_ES_ASYNCDONTCARE | TF_ES_READWRITE)
                        : (TF_ES_SYNC | TF_ES_READWRITE);
      HRESULT hrEnd =
          context->RequestEditSession(clientId_, endSession, endFlags, &hrEndSess);
      if (!asyncFallback &&
          (hrEnd == TF_E_SYNCHRONOUS || hrEndSess == TF_E_SYNCHRONOUS)) {
        hrEnd = context->RequestEditSession(
            clientId_, endSession, TF_ES_ASYNCDONTCARE | TF_ES_READWRITE, &hrEndSess);
      }
      endSession->setInSyncCall(false);
      const bool endRanSync = endSession->didRun();
      endSession->Release();
      if (!endRanSync) {
        if (FAILED(hrEnd) || FAILED(hrEndSess)) {
          clearTransientCompositionPtr();
        }
        return;
      }
    } else {
      clearTransientCompositionPtr();
    }
  }

  if (pendingCaretSteps != 0) {
    scheduleSyntheticCaretMove(pendingCaretSteps);
  }

  if (pendingPreedit && !resp.preeditUTF8.empty()) {
    zg::ipc::KeyEventResponse preeditOnly{};
    preeditOnly.preeditUTF8 = resp.preeditUTF8;
    preeditOnly.preeditCaretBytes = resp.preeditCaretBytes;
    applyResponse(context, preeditOnly, asyncFallback);
  }
}

void TextService::handlePendingCommitNotification() {
  if (!threadMgr_ || !ipc_.isConnected()) return;

  std::string totalCommit;
  std::string latestPreedit;
  bool any = false;
  for (int guard = 0; guard < 16; ++guard) {
    zg::ipc::PollPendingCommitResponse resp{};
    if (!ipc_.pollPendingCommit(resp)) break;
    if (!resp.commitTextUTF8.empty() || !resp.preeditUTF8.empty()) {
      any = true;
    }
    totalCommit += resp.commitTextUTF8;
    latestPreedit = resp.preeditUTF8;
    if (resp.hasMore == 0) break;
  }
  if (!any && composition_ == nullptr) return;

  ITfDocumentMgr* focusDim = nullptr;
  if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
    ITfContext* topCtx = nullptr;
    if (SUCCEEDED(focusDim->GetTop(&topCtx)) && topCtx) {
      zg::ipc::KeyEventResponse synthetic{};
      synthetic.commitTextUTF8 = std::move(totalCommit);
      synthetic.preeditUTF8 = std::move(latestPreedit);
      synthetic.preeditCaretBytes = static_cast<uint32_t>(synthetic.preeditUTF8.size());
      applyResponse(topCtx, synthetic, /*asyncFallback=*/true);
      topCtx->Release();
    }
    focusDim->Release();
  }
}

IFACEMETHODIMP TextService::OnInitDocumentMgr(ITfDocumentMgr* /*pdim*/) { return S_OK; }

IFACEMETHODIMP TextService::OnUninitDocumentMgr(ITfDocumentMgr* pdim) {
  if (pdim != nullptr && pdim == lastFocusedDim_) {
    lastFocusedDim_ = nullptr;
    focusSentActive_ = false;
    hasKeyActivitySinceReset_ = false;
  }
  return S_OK;
}

IFACEMETHODIMP TextService::OnSetFocus(ITfDocumentMgr* pdimFocus,
                                       ITfDocumentMgr* pdimPrevFocus) {
  if (pdimPrevFocus != nullptr && pdimPrevFocus != pdimFocus) {
    popupProxy_.hide();
    const bool needReset = (composition_ != nullptr || hasKeyActivitySinceReset_);
    hasKeyActivitySinceReset_ = false;
    if (needReset && ipc_.isConnected()) {
      std::string commitOnSwitch;
      if (ipc_.sendReset(&commitOnSwitch) && !commitOnSwitch.empty()) {
        ITfContext* prevCtx = nullptr;
        if (SUCCEEDED(pdimPrevFocus->GetTop(&prevCtx)) && prevCtx) {
          zg::ipc::KeyEventResponse synthetic{};
          synthetic.commitTextUTF8 = std::move(commitOnSwitch);
          applyResponse(prevCtx, synthetic, /*asyncFallback=*/true);
          prevCtx->Release();
        }
      }
    }
  }
  handleFocusDocument(pdimFocus);
  return S_OK;
}

IFACEMETHODIMP TextService::OnPushContext(ITfContext* /*pic*/) { return S_OK; }

IFACEMETHODIMP TextService::OnPopContext(ITfContext* /*pic*/) { return S_OK; }

IFACEMETHODIMP TextService::OnCompositionTerminated(TfEditCookie /*ecWrite*/,
                                                    ITfComposition* pComposition) {
  if (pComposition && pComposition == transientComposition_) {
    clearTransientCompositionPtr();
    return S_OK;
  }
  if (pComposition && pComposition == composition_) {
    clearCompositionPtr();
    hasKeyActivitySinceReset_ = false;
    popupVisible_ = false;
    popupProxy_.hide();
    if (ipc_.isConnected()) {
      ipc_.sendReset();
    }
  }
  return S_OK;
}

IFACEMETHODIMP TextService::OnLayoutChange(ITfContext* pic, TfLayoutCode lCode,
                                           ITfContextView* /*pView*/) {
  if ((lCode == TF_LC_CHANGE || lCode == TF_LC_CREATE) && pic && ipc_.isConnected()) {
    if (popupVisible_) {
      refreshCaretPosition(pic, /*requireExact=*/true);
    } else if (voiceTrackCaret_) {
      maybeRefreshVoiceCaret(pic, /*force=*/false);
    }
  }
  return S_OK;
}

IFACEMETHODIMP TextService::OnEndEdit(ITfContext* pic, TfEditCookie /*ecReadOnly*/,
                                      ITfEditRecord* /*pEditRecord*/) {
  if (voiceTrackCaret_ && pic && ipc_.isConnected()) {
    maybeRefreshVoiceCaret(pic, /*force=*/false);
  }
  return S_OK;
}

IFACEMETHODIMP TextService::OnChange(REFGUID rguid) {
  if (!threadMgr_ || updatingCompartments_) return S_OK;

  if (IsEqualGUID(rguid, GUID_COMPARTMENT_KEYBOARD_DISABLED) ||
      IsEqualGUID(rguid, GUID_COMPARTMENT_EMPTYCONTEXT)) {
    ITfDocumentMgr* focusDim = nullptr;
    if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
      handleFocusDocument(focusDim);
      focusDim->Release();
    } else {
      handleFocusDocument(nullptr);
    }
    return S_OK;
  }

  if (IsEqualGUID(rguid, GUID_COMPARTMENT_KEYBOARD_INPUTMODE_CONVERSION)) {
    ITfCompartmentMgr* compMgr = nullptr;
    if (SUCCEEDED(threadMgr_->QueryInterface(IID_PPV_ARGS(&compMgr))) && compMgr) {
      LONG mode = TF_CONVERSIONMODE_NATIVE;
      if (queryCompartmentInt(compMgr, GUID_COMPARTMENT_KEYBOARD_INPUTMODE_CONVERSION,
                              mode)) {
        const bool nextAscii = (mode & TF_CONVERSIONMODE_NATIVE) == 0;
        if (nextAscii != asciiMode_) {
          zg::ipc::ToggleOptionResponse resp{};
          if (ipc_.isConnected() &&
              ipc_.sendToggleOption("ascii_mode", nextAscii, resp, /*allowReconnect=*/false)) {
            syncAsciiState(resp.asciiMode != 0, /*updateCompartments=*/false);
          } else {
            syncAsciiState(nextAscii, /*updateCompartments=*/false);
          }
        }
      }
      compMgr->Release();
    }
  }
  return S_OK;
}

IFACEMETHODIMP TextService::EnumDisplayAttributeInfo(
    IEnumTfDisplayAttributeInfo** ppEnum) {
  if (!ppEnum) return E_INVALIDARG;
  *ppEnum = new (std::nothrow) zg::tsf::EnumDisplayAttributeInfo();
  return *ppEnum ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP TextService::GetDisplayAttributeInfo(
    REFGUID guid, ITfDisplayAttributeInfo** ppInfo) {
  if (!ppInfo) return E_INVALIDARG;
  *ppInfo = nullptr;
  if (!IsEqualGUID(guid, GUID_ZheGuangDisplayAttrInput)) {
    return E_INVALIDARG;
  }
  *ppInfo = new (std::nothrow) DisplayAttributeInfo();
  return *ppInfo ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP TextService::GetType(GUID* pguid) {
  if (!pguid) return E_INVALIDARG;
  *pguid = GUID_ZheGuangFunctionProvider;
  return S_OK;
}

IFACEMETHODIMP TextService::GetDescription(BSTR* pbstrDesc) {
  if (!pbstrDesc) return E_INVALIDARG;
  *pbstrDesc = SysAllocString(kServiceName);
  return *pbstrDesc ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP TextService::GetFunction(REFGUID rguid, REFIID riid, IUnknown** ppunk) {
  if (!ppunk) return E_INVALIDARG;
  *ppunk = nullptr;
  if ((IsEqualGUID(rguid, GUID_NULL) ||
       IsEqualGUID(rguid, GUID_ZheGuangFunctionProvider) ||
       IsEqualGUID(rguid, IID_ITfFnConfigure)) &&
      (IsEqualIID(riid, IID_ITfFnConfigure) || IsEqualIID(riid, IID_ITfFunction) ||
       IsEqualIID(riid, IID_IUnknown))) {
    *ppunk = static_cast<ITfFnConfigure*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP TextService::GetDisplayName(BSTR* pbstrName) {
  if (!pbstrName) return E_INVALIDARG;
  *pbstrName = SysAllocString(L"\u6662\u73d6\u8f93\u5165\u6cd5\u8bbe\u7f6e");
  return *pbstrName ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP TextService::Show(HWND /*hwndParent*/, LANGID /*langid*/,
                                 REFGUID /*rguidProfile*/) {
  if (ipc_.isAppContainer()) {
    return S_OK;
  }
  const std::wstring exe = findSettingsExe();
  if (exe.empty()) {
    return S_OK;
  }
  std::wstring cmdLine = L"\"" + exe + L"\"";
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  PROCESS_INFORMATION pi{};
  if (CreateProcessW(exe.c_str(), cmdLine.data(), nullptr, nullptr, FALSE,
                     DETACHED_PROCESS, nullptr, nullptr, &si, &pi)) {
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
  }
  return S_OK;
}

}  // namespace zg::tsf
