// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_LANG_BAR_H_
#define ZG_WINDOWS_TSF_LANG_BAR_H_

#include <ctfutb.h>
#include <msctf.h>

#include <atomic>

namespace zg::tsf {

class TextService;

class LangBarButton final : public ITfLangBarItemButton, public ITfSource {
 public:
  explicit LangBarButton(TextService* owner);
  ~LangBarButton();

  void detachOwner();
  void setAsciiMode(bool asciiMode, bool notifySink = true);
  bool asciiMode() const { return asciiMode_; }

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // ITfLangBarItem
  IFACEMETHODIMP GetInfo(TF_LANGBARITEMINFO* pInfo) override;
  IFACEMETHODIMP GetStatus(DWORD* pdwStatus) override;
  IFACEMETHODIMP Show(BOOL fShow) override;
  IFACEMETHODIMP GetTooltipString(BSTR* pbstrToolTip) override;

  // ITfLangBarItemButton
  IFACEMETHODIMP OnClick(TfLBIClick click, POINT pt, const RECT* prcArea) override;
  IFACEMETHODIMP InitMenu(ITfMenu* pMenu) override;
  IFACEMETHODIMP OnMenuSelect(UINT wID) override;
  IFACEMETHODIMP GetIcon(HICON* phIcon) override;
  IFACEMETHODIMP GetText(BSTR* pbstrText) override;

  // ITfSource
  IFACEMETHODIMP AdviseSink(REFIID riid, IUnknown* punk, DWORD* pdwCookie) override;
  IFACEMETHODIMP UnadviseSink(DWORD dwCookie) override;

 private:
  void clearIconCache();

  std::atomic<long> refCount_{1};
  TextService* owner_ = nullptr;
  ITfLangBarItemSink* sink_ = nullptr;
  bool asciiMode_ = false;
  DWORD status_ = 0;

  HICON cachedCnIcon_ = nullptr;
  HICON cachedEnIcon_ = nullptr;
  int cachedIconSize_ = 0;
  bool cachedLightTaskbar_ = false;
  ULONGLONG lastThemeCheckMs_ = 0;
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_LANG_BAR_H_
