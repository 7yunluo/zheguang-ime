// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "display_attr.h"
#include "tsf_guids.h"

#include <new>

namespace zg::tsf {

namespace {
TF_DISPLAYATTRIBUTE defaultInputAttr() {
  TF_DISPLAYATTRIBUTE da{};
  da.crText.type = TF_CT_NONE;
  da.crBk.type = TF_CT_NONE;
  da.lsStyle = TF_LS_DOT;
  da.fBoldLine = FALSE;
  da.crLine.type = TF_CT_NONE;
  da.bAttr = TF_ATTR_INPUT;
  return da;
}
}  // namespace

DisplayAttributeInfo::DisplayAttributeInfo() : attr_(defaultInputAttr()) {
  dllAddRef();
}

DisplayAttributeInfo::~DisplayAttributeInfo() { dllRelease(); }

IFACEMETHODIMP DisplayAttributeInfo::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfDisplayAttributeInfo)) {
    *ppvObj = static_cast<ITfDisplayAttributeInfo*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) DisplayAttributeInfo::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) DisplayAttributeInfo::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) {
    delete this;
  }
  return static_cast<ULONG>(next);
}

IFACEMETHODIMP DisplayAttributeInfo::GetGUID(GUID* pguid) {
  if (!pguid) return E_INVALIDARG;
  *pguid = GUID_ZheGuangDisplayAttrInput;
  return S_OK;
}

IFACEMETHODIMP DisplayAttributeInfo::GetDescription(BSTR* pbstrDesc) {
  if (!pbstrDesc) return E_INVALIDARG;
  *pbstrDesc = SysAllocString(L"\u6662\u73d6\u7ec4\u5b57\u4e0b\u5212\u7ebf");
  return *pbstrDesc ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP DisplayAttributeInfo::GetAttributeInfo(TF_DISPLAYATTRIBUTE* pda) {
  if (!pda) return E_INVALIDARG;
  *pda = attr_;
  return S_OK;
}

IFACEMETHODIMP DisplayAttributeInfo::SetAttributeInfo(const TF_DISPLAYATTRIBUTE* pda) {
  if (!pda) return E_INVALIDARG;
  attr_ = *pda;
  return S_OK;
}

IFACEMETHODIMP DisplayAttributeInfo::Reset() {
  attr_ = defaultInputAttr();
  return S_OK;
}

EnumDisplayAttributeInfo::EnumDisplayAttributeInfo() { dllAddRef(); }

EnumDisplayAttributeInfo::~EnumDisplayAttributeInfo() { dllRelease(); }

IFACEMETHODIMP EnumDisplayAttributeInfo::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) ||
      IsEqualIID(riid, IID_IEnumTfDisplayAttributeInfo)) {
    *ppvObj = static_cast<IEnumTfDisplayAttributeInfo*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) EnumDisplayAttributeInfo::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) EnumDisplayAttributeInfo::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) {
    delete this;
  }
  return static_cast<ULONG>(next);
}

IFACEMETHODIMP EnumDisplayAttributeInfo::Clone(IEnumTfDisplayAttributeInfo** ppEnum) {
  if (!ppEnum) return E_INVALIDARG;
  *ppEnum = nullptr;
  auto* clone = new (std::nothrow) EnumDisplayAttributeInfo();
  if (!clone) return E_OUTOFMEMORY;
  clone->index_ = index_;
  *ppEnum = clone;
  return S_OK;
}

IFACEMETHODIMP EnumDisplayAttributeInfo::Next(ULONG ulCount,
                                            ITfDisplayAttributeInfo** rgInfo,
                                            ULONG* pcFetched) {
  if (!rgInfo && ulCount > 0) return E_INVALIDARG;
  ULONG fetched = 0;
  if (ulCount > 0 && index_ == 0) {
    auto* info = new (std::nothrow) DisplayAttributeInfo();
    if (!info) return E_OUTOFMEMORY;
    rgInfo[0] = info;
    index_ = 1;
    fetched = 1;
  }
  if (pcFetched) {
    *pcFetched = fetched;
  }
  return fetched == ulCount ? S_OK : S_FALSE;
}

IFACEMETHODIMP EnumDisplayAttributeInfo::Reset() {
  index_ = 0;
  return S_OK;
}

IFACEMETHODIMP EnumDisplayAttributeInfo::Skip(ULONG ulCount) {
  if (ulCount > 0 && index_ == 0) {
    index_ = 1;
    return ulCount == 1 ? S_OK : S_FALSE;
  }
  return ulCount == 0 ? S_OK : S_FALSE;
}

}  // namespace zg::tsf
