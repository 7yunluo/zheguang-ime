// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_CLASS_FACTORY_H_
#define ZG_WINDOWS_TSF_CLASS_FACTORY_H_

#include <unknwn.h>

#include <atomic>

namespace zg::tsf {

class ClassFactory final : public IClassFactory {
 public:
  ClassFactory();
  ~ClassFactory();

  // IUnknown
  IFACEMETHODIMP QueryInterface(REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP_(ULONG) AddRef() override;
  IFACEMETHODIMP_(ULONG) Release() override;

  // IClassFactory
  IFACEMETHODIMP CreateInstance(IUnknown* pUnkOuter, REFIID riid, void** ppvObj) override;
  IFACEMETHODIMP LockServer(BOOL fLock) override;

 private:
  std::atomic<long> refCount_{1};
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_CLASS_FACTORY_H_
