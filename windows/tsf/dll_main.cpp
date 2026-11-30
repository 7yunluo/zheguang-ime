// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "class_factory.h"
#include "tsf_guids.h"

#include <atomic>

namespace zg::tsf {

HINSTANCE g_hInst = nullptr;
namespace {
std::atomic<long> g_dllRefCount{0};
}

void dllAddRef() { g_dllRefCount.fetch_add(1, std::memory_order_relaxed); }

void dllRelease() { g_dllRefCount.fetch_sub(1, std::memory_order_acq_rel); }

long dllRefCount() { return g_dllRefCount.load(std::memory_order_acquire); }

}  // namespace zg::tsf

BOOL WINAPI DllMain(HINSTANCE hinstDLL, DWORD fdwReason, LPVOID /*lpvReserved*/) {
  if (fdwReason == DLL_PROCESS_ATTACH) {
    zg::tsf::g_hInst = hinstDLL;
    DisableThreadLibraryCalls(hinstDLL);
  }
  return TRUE;
}

STDAPI DllCanUnloadNow(void) {
  return zg::tsf::dllRefCount() == 0 ? S_OK : S_FALSE;
}

STDAPI DllGetClassObject(REFCLSID rclsid, REFIID riid, LPVOID* ppv) {
  if (!ppv) return E_INVALIDARG;
  *ppv = nullptr;
  if (!IsEqualCLSID(rclsid, zg::tsf::CLSID_ZheGuangTextService)) {
    return CLASS_E_CLASSNOTAVAILABLE;
  }
  auto* factory = new (std::nothrow) zg::tsf::ClassFactory();
  if (!factory) {
    return E_OUTOFMEMORY;
  }
  const HRESULT hr = factory->QueryInterface(riid, ppv);
  factory->Release();
  return hr;
}
