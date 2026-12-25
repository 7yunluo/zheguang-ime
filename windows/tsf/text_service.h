// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_TEXT_SERVICE_H_
#define ZG_WINDOWS_TSF_TEXT_SERVICE_H_

#include <ctffunc.h>
#include <ctfutb.h>
#include <msctf.h>

#include <atomic>
#include <cstdint>

#include "ipc_client.h"
#include "popup_proxy.h"

namespace zg::tsf {

class LangBarButton;

class TextService final : public ITfTextInputProcessorEx,
                          public ITfThreadMgrEventSink,
                          public ITfKeyEventSink,
                          public ITfCompositionSink,
                          public ITfTextLayoutSink,
                          public ITfTextEditSink,
                          public ITfCompartmentEventSink,
                          public ITfDisplayAttributeProvider,
                          public ITfFunctionProvider,
                          public ITfFnConfigure {
 public:
  static constexpr UINT WM_ZG_PENDING_COMMIT = WM_APP + 77;
  static constexpr UINT WM_ZG_CARET_MOVE = WM_APP + 78;
  static constexpr UINT WM_ZG_REFRESH_CARET = WM_APP + 79;

  TextService();
  ~TextService();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // ITfTextInputProcessor
  IFACEMETHODIMP Activate(ITfThreadMgr* ptim, TfClientId tid) override;
  IFACEMETHODIMP Deactivate() override;

  // ITfTextInputProcessorEx
  IFACEMETHODIMP ActivateEx(ITfThreadMgr* ptim, TfClientId tid, DWORD dwFlags) override;

  // ITfThreadMgrEventSink
  IFACEMETHODIMP OnInitDocumentMgr(ITfDocumentMgr* pdim) override;
  IFACEMETHODIMP OnUninitDocumentMgr(ITfDocumentMgr* pdim) override;
  IFACEMETHODIMP OnSetFocus(ITfDocumentMgr* pdimFocus,
                            ITfDocumentMgr* pdimPrevFocus) override;
  IFACEMETHODIMP OnPushContext(ITfContext* pic) override;
  IFACEMETHODIMP OnPopContext(ITfContext* pic) override;

  // ITfKeyEventSink
  IFACEMETHODIMP OnSetFocus(BOOL fForeground) override;
  IFACEMETHODIMP OnTestKeyDown(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                               BOOL* pfEaten) override;
  IFACEMETHODIMP OnTestKeyUp(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                             BOOL* pfEaten) override;
  IFACEMETHODIMP OnKeyDown(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                           BOOL* pfEaten) override;
  IFACEMETHODIMP OnKeyUp(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                         BOOL* pfEaten) override;
  IFACEMETHODIMP OnPreservedKey(ITfContext* pic, REFGUID rguid, BOOL* pfEaten) override;

  // ITfCompositionSink
  IFACEMETHODIMP OnCompositionTerminated(TfEditCookie ecWrite,
                                         ITfComposition* pComposition) override;

  // ITfTextLayoutSink
  IFACEMETHODIMP OnLayoutChange(ITfContext* pic, TfLayoutCode lCode,
                                ITfContextView* pView) override;

  // ITfTextEditSink (advised on demand only when voice mode / listening is active)
  IFACEMETHODIMP OnEndEdit(ITfContext* pic, TfEditCookie ecReadOnly,
                           ITfEditRecord* pEditRecord) override;

  // ITfCompartmentEventSink
  IFACEMETHODIMP OnChange(REFGUID rguid) override;

  // ITfDisplayAttributeProvider
  IFACEMETHODIMP EnumDisplayAttributeInfo(IEnumTfDisplayAttributeInfo** ppEnum) override;
  IFACEMETHODIMP GetDisplayAttributeInfo(REFGUID guid,
                                         ITfDisplayAttributeInfo** ppInfo) override;

  // ITfFunctionProvider
  IFACEMETHODIMP GetType(GUID* pguid) override;
  IFACEMETHODIMP GetDescription(BSTR* pbstrDesc) override;
  IFACEMETHODIMP GetFunction(REFGUID rguid, REFIID riid, IUnknown** ppunk) override;

  // ITfFunction / ITfFnConfigure
  IFACEMETHODIMP GetDisplayName(BSTR* pbstrName) override;
  IFACEMETHODIMP Show(HWND hwndParent, LANGID langid, REFGUID rguidProfile) override;

  // Internal helpers shared across TSF components
  ITfComposition* composition() const { return composition_; }
  bool hasTransientCompositionFor(ITfContext* context) const {
    return transientComposition_ != nullptr &&
           (context == nullptr || transientCompCtx_ == context);
  }
  ITfCompositionSink* compositionSink() { return static_cast<ITfCompositionSink*>(this); }
  TfClientId clientId() const { return clientId_; }
  void setComposition(ITfComposition* comp);
  void clearCompositionPtr();
  void setTransientComposition(ITfComposition* comp, ITfContext* context);
  ITfComposition* detachTransientComposition(ITfContext* expectedContext);
  void clearTransientCompositionPtr();
  TfGuidAtom displayAttrAtom() const { return displayAttrAtom_; }
  void toggleAsciiModeFromLangBar();
  void scheduleSyntheticCaretMove(int32_t cursorBackSteps);

 private:
  struct CachedKeyResult {
    bool valid = false;
    bool isKeyUp = false;
    WPARAM wParam = 0;
    LPARAM lParam = 0;
    zg::ipc::KeyEventResponse resp{};
  };

  static LRESULT CALLBACK notifyWndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);
  bool createNotifyWindow();
  void destroyNotifyWindow();

  void adviseSinks();
  void unadviseSinks();
  void adviseLayoutSink(ITfContext* context);
  void unadviseLayoutSink();
  void adviseVoiceEditSink(ITfContext* context);
  void unadviseVoiceEditSink();
  void applyVoiceConfig(uint16_t holdVk, bool trackCaret, bool listening);
  void syncVoiceConfigFromHello();
  void maybeRefreshVoiceCaret(ITfContext* context, bool force = false);
  void initLangBar();
  void uninitLangBar();
  void registerDisplayAttributeAtom();

  bool isKeyInputDisabled(ITfContext* context) const;
  bool isContextDisabled(ITfContext* context) const;
  bool queryCompartmentInt(ITfCompartmentMgr* mgr, REFGUID guid, LONG& outVal) const;
  void setThreadCompartmentInt(REFGUID guid, LONG val);
  void syncAsciiState(bool asciiMode, bool updateCompartments = true);
  void handleFocusDocument(ITfDocumentMgr* pdim);
  void handlePendingCommitNotification();
  void updateHostBand(ITfContext* context);
  void syncClientPopup();
  void handlePopupMouse(const zg::ipc::PopupMouseRequest& req);
  bool refreshCaretPosition(ITfContext* context, bool requireExact);
  void scheduleCaretRefresh();
  void applyResponse(ITfContext* context, const zg::ipc::KeyEventResponse& resp,
                     bool asyncFallback);

  HRESULT handleTestKey(ITfContext* pic, WPARAM wParam, LPARAM lParam, bool isKeyUp,
                        BOOL* pfEaten);
  HRESULT handleKey(ITfContext* pic, WPARAM wParam, LPARAM lParam, bool isKeyUp,
                    BOOL* pfEaten);

  std::atomic<long> refCount_{1};
  ITfThreadMgr* threadMgr_ = nullptr;
  TfClientId clientId_ = TF_CLIENTID_NULL;
  bool uiLess_ = false;
  ITfComposition* composition_ = nullptr;
  ITfComposition* transientComposition_ = nullptr;
  ITfContext* transientCompCtx_ = nullptr;
  TfGuidAtom displayAttrAtom_ = TF_INVALID_GUIDATOM;

  LangBarButton* langBarButton_ = nullptr;
  bool asciiMode_ = false;
  bool updatingCompartments_ = false;
  bool contextDisabled_ = false;
  ITfDocumentMgr* lastFocusedDim_ = nullptr;
  bool focusSentActive_ = false;
  bool hasKeyActivitySinceReset_ = false;
  WPARAM tapModVk_ = 0;
  bool tapModAborted_ = false;
  ULONGLONG tapModPressedAtMs_ = 0;

  DWORD threadMgrEventSinkCookie_ = TF_INVALID_COOKIE;
  DWORD functionProviderCookie_ = TF_INVALID_COOKIE;
  DWORD compDisabledCookie_ = TF_INVALID_COOKIE;
  DWORD compEmptyCookie_ = TF_INVALID_COOKIE;
  DWORD compOpenCloseCookie_ = TF_INVALID_COOKIE;
  DWORD compConversionCookie_ = TF_INVALID_COOKIE;
  ITfContext* layoutSinkCtx_ = nullptr;
  DWORD layoutSinkCookie_ = TF_INVALID_COOKIE;
  ITfContext* voiceEditSinkCtx_ = nullptr;
  DWORD voiceEditSinkCookie_ = TF_INVALID_COOKIE;

  uint16_t voiceHoldVk_ = 0;
  bool voiceTrackCaret_ = false;
  bool voiceListening_ = false;
  ULONGLONG lastVoiceCaretSentMs_ = 0;

  HWND notifyHwnd_ = nullptr;
  HWND hostHwnd_ = nullptr;
  DWORD hostBand_ = kZbidDesktop;
  bool clientPopup_ = false;
  bool popupVisible_ = false;
  bool lastKeyCaretExact_ = false;
  zg::ipc::WireRect lastSentCaret_{};
  std::string appId_;
  uint32_t lastInputScopeFlags_ = zg::ipc::kInputScopeNone;
  PopupProxyWindow popupProxy_;
  IpcClient ipc_;
  CachedKeyResult cachedKey_{};
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_TEXT_SERVICE_H_
