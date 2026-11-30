// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "class_factory.h"
#include "text_service.h"
#include "tsf_guids.h"

#include <new>

namespace zg::tsf {

ClassFactory::ClassFactory() { dllAddRef(); }

ClassFactory::~ClassFactory() { dllRelease(); }

IFACEMETHODIMP ClassFactory::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_IClassFactory)) {
    *ppvObj = static_cast<IClassFactory*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) ClassFactory::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) ClassFactory::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) {
    delete this;
  }
  return static_cast<ULONG>(next);
}

IFACEMETHODIMP ClassFactory::CreateInstance(IUnknown* pUnkOuter, REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (pUnkOuter != nullptr) {
    return CLASS_E_NOAGGREGATION;
  }
  auto* svc = new (std::nothrow) TextService();
  if (!svc) {
    return E_OUTOFMEMORY;
  }
  const HRESULT hr = svc->QueryInterface(riid, ppvObj);
  svc->Release();
  return hr;
}

IFACEMETHODIMP ClassFactory::LockServer(BOOL fLock) {
  if (fLock) {
    dllAddRef();
  } else {
    dllRelease();
  }
  return S_OK;
}

}  // namespace zg::tsf
