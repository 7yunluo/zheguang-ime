// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_DISPLAY_ATTR_H_
#define ZG_WINDOWS_TSF_DISPLAY_ATTR_H_

#include <msctf.h>

#include <atomic>

namespace zg::tsf {

class DisplayAttributeInfo final : public ITfDisplayAttributeInfo {
 public:
  DisplayAttributeInfo();
  ~DisplayAttributeInfo();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // ITfDisplayAttributeInfo
  IFACEMETHODIMP GetGUID(GUID* pguid) override;
  IFACEMETHODIMP GetDescription(BSTR* pbstrDesc) override;
  IFACEMETHODIMP GetAttributeInfo(TF_DISPLAYATTRIBUTE* pda) override;
  IFACEMETHODIMP SetAttributeInfo(const TF_DISPLAYATTRIBUTE* pda) override;
  IFACEMETHODIMP Reset() override;

 private:
  std::atomic<long> refCount_{1};
  TF_DISPLAYATTRIBUTE attr_{};
};

class EnumDisplayAttributeInfo final : public IEnumTfDisplayAttributeInfo {
 public:
  EnumDisplayAttributeInfo();
  ~EnumDisplayAttributeInfo();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // IEnumTfDisplayAttributeInfo
  IFACEMETHODIMP Clone(IEnumTfDisplayAttributeInfo** ppEnum) override;
  IFACEMETHODIMP Next(ULONG ulCount, ITfDisplayAttributeInfo** rgInfo,
                      ULONG* pcFetched) override;
  IFACEMETHODIMP Reset() override;
  IFACEMETHODIMP Skip(ULONG ulCount) override;

 private:
  std::atomic<long> refCount_{1};
  ULONG index_ = 0;
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_DISPLAY_ATTR_H_
