// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "tsf_guids.h"

#include <msctf.h>
#include <objbase.h>

#include <array>
#include <cwchar>
#include <string>

namespace {

constexpr std::array<const GUID*, 9> kTsfCategories = {
    &GUID_TFCAT_TIP_KEYBOARD,
    &GUID_TFCAT_DISPLAYATTRIBUTEPROVIDER,
    &GUID_TFCAT_TIPCAP_SECUREMODE,
    &GUID_TFCAT_TIPCAP_UIELEMENTENABLED,
    &GUID_TFCAT_TIPCAP_INPUTMODECOMPARTMENT,
    &GUID_TFCAT_TIPCAP_COMLESS,
    &GUID_TFCAT_TIPCAP_WOW16,
    &GUID_TFCAT_TIPCAP_IMMERSIVESUPPORT,
    &GUID_TFCAT_TIPCAP_SYSTRAYSUPPORT,
};

std::wstring getModulePath() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(zg::tsf::g_hInst, buf.data(),
                                       static_cast<DWORD>(buf.size()));
    if (n == 0) return {};
    if (n < buf.size() - 1) {
      buf.resize(n);
      return buf;
    }
    buf.resize(buf.size() * 2);
  }
}

LONG setRegString(HKEY root, const wchar_t* subkey, const wchar_t* name,
                  const std::wstring& value) {
  HKEY hKey = nullptr;
  const LONG rc = RegCreateKeyExW(root, subkey, 0, nullptr, REG_OPTION_NON_VOLATILE,
                                  KEY_WRITE, nullptr, &hKey, nullptr);
  if (rc != ERROR_SUCCESS) return rc;
  const DWORD bytes = static_cast<DWORD>((value.size() + 1) * sizeof(wchar_t));
  const LONG setRc = RegSetValueExW(
      hKey, name, 0, REG_SZ, reinterpret_cast<const BYTE*>(value.c_str()), bytes);
  RegCloseKey(hKey);
  return setRc;
}

HRESULT registerComServer(const std::wstring& modulePath) {
  const std::wstring clsidSubkey = std::wstring(L"CLSID\\") + zg::tsf::kClsidString;
  const std::wstring inprocSubkey = clsidSubkey + L"\\InprocServer32";

  LONG rc = setRegString(HKEY_CLASSES_ROOT, clsidSubkey.c_str(), nullptr,
                         zg::tsf::kServiceName);
  if (rc != ERROR_SUCCESS) return HRESULT_FROM_WIN32(rc);

  rc = setRegString(HKEY_CLASSES_ROOT, inprocSubkey.c_str(), nullptr, modulePath);
  if (rc != ERROR_SUCCESS) return HRESULT_FROM_WIN32(rc);

  rc = setRegString(HKEY_CLASSES_ROOT, inprocSubkey.c_str(), L"ThreadingModel",
                    L"Apartment");
  if (rc != ERROR_SUCCESS) return HRESULT_FROM_WIN32(rc);

  return S_OK;
}

HRESULT registerProfilesAndCategories(const std::wstring& modulePath) {
  ITfInputProcessorProfiles* profiles = nullptr;
  HRESULT hr = CoCreateInstance(CLSID_TF_InputProcessorProfiles, nullptr,
                                CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&profiles));
  if (FAILED(hr) || !profiles) return FAILED(hr) ? hr : E_FAIL;

  hr = profiles->Register(zg::tsf::CLSID_ZheGuangTextService);
  if (SUCCEEDED(hr)) {
    ITfInputProcessorProfileMgr* mgr = nullptr;
    if (SUCCEEDED(profiles->QueryInterface(IID_PPV_ARGS(&mgr))) && mgr) {
      hr = mgr->RegisterProfile(
          zg::tsf::CLSID_ZheGuangTextService, zg::tsf::kZheGuangLangId,
          zg::tsf::GUID_ZheGuangProfile, zg::tsf::kServiceName,
          static_cast<ULONG>(std::wcslen(zg::tsf::kServiceName)),
          modulePath.c_str(), static_cast<ULONG>(modulePath.size()), 0,
          nullptr, 0, TRUE, 0);
      mgr->Release();
    } else {
      hr = profiles->AddLanguageProfile(
          zg::tsf::CLSID_ZheGuangTextService, zg::tsf::kZheGuangLangId,
          zg::tsf::GUID_ZheGuangProfile, zg::tsf::kServiceName,
          static_cast<ULONG>(std::wcslen(zg::tsf::kServiceName)),
          modulePath.c_str(), static_cast<ULONG>(modulePath.size()), 0);
    }
  }
  profiles->Release();
  if (FAILED(hr)) return hr;

  ITfCategoryMgr* catMgr = nullptr;
  hr = CoCreateInstance(CLSID_TF_CategoryMgr, nullptr, CLSCTX_INPROC_SERVER,
                        IID_PPV_ARGS(&catMgr));
  if (FAILED(hr) || !catMgr) return FAILED(hr) ? hr : E_FAIL;

  for (const GUID* cat : kTsfCategories) {
    const HRESULT catHr = catMgr->RegisterCategory(
        zg::tsf::CLSID_ZheGuangTextService, *cat,
        zg::tsf::CLSID_ZheGuangTextService);
    if (FAILED(catHr)) {
      hr = catHr;
    }
  }
  catMgr->Release();
  return hr;
}

void unregisterProfilesAndCategories() {
  ITfCategoryMgr* catMgr = nullptr;
  if (SUCCEEDED(CoCreateInstance(CLSID_TF_CategoryMgr, nullptr, CLSCTX_INPROC_SERVER,
                                 IID_PPV_ARGS(&catMgr))) &&
      catMgr) {
    for (const GUID* cat : kTsfCategories) {
      catMgr->UnregisterCategory(zg::tsf::CLSID_ZheGuangTextService, *cat,
                                 zg::tsf::CLSID_ZheGuangTextService);
    }
    catMgr->Release();
  }

  ITfInputProcessorProfiles* profiles = nullptr;
  if (SUCCEEDED(CoCreateInstance(CLSID_TF_InputProcessorProfiles, nullptr,
                                 CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&profiles))) &&
      profiles) {
    ITfInputProcessorProfileMgr* mgr = nullptr;
    if (SUCCEEDED(profiles->QueryInterface(IID_PPV_ARGS(&mgr))) && mgr) {
      mgr->UnregisterProfile(zg::tsf::CLSID_ZheGuangTextService,
                             zg::tsf::kZheGuangLangId,
                             zg::tsf::GUID_ZheGuangProfile, 0);
      mgr->Release();
    }
    profiles->Unregister(zg::tsf::CLSID_ZheGuangTextService);
    profiles->Release();
  }
}

void deleteTreeIfPresent(HKEY root, const wchar_t* subkey) {
  const LONG rc = RegDeleteTreeW(root, subkey);
  (void)rc;
}

// Calls input.dll!InstallLayoutOrTip so Windows 10/11 Settings -> Language -> Keyboards
// and Win+Space immediately include (or remove) ZheGuang IME for the user profile.
void applyLayoutOrTip(bool uninstall) {
  using InstallLayoutOrTipFn = BOOL(WINAPI*)(LPCWSTR psz, DWORD dwFlags);
  constexpr DWORD kIlotUninstall = 0x00000001u;
  HMODULE hInput = LoadLibraryW(L"input.dll");
  if (!hInput) return;
  auto fn = reinterpret_cast<InstallLayoutOrTipFn>(
      GetProcAddress(hInput, "InstallLayoutOrTip"));
  if (fn) {
    fn(zg::tsf::kLayoutOrTipString, uninstall ? kIlotUninstall : 0u);
  }
  FreeLibrary(hInput);
}

}  // namespace

STDAPI DllUnregisterServer(void);

STDAPI DllRegisterServer(void) {
  const std::wstring modulePath = getModulePath();
  if (modulePath.empty()) {
    return E_FAIL;
  }

  HRESULT hr = registerComServer(modulePath);
  if (FAILED(hr)) {
    return hr;
  }

  const HRESULT coHr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
  const bool needUninit = SUCCEEDED(coHr);

  hr = registerProfilesAndCategories(modulePath);
  if (SUCCEEDED(hr)) {
    applyLayoutOrTip(/*uninstall=*/false);
  }

  if (needUninit) {
    CoUninitialize();
  }
  if (FAILED(hr)) {
    DllUnregisterServer();
  }
  return hr;
}

STDAPI DllUnregisterServer(void) {
  const HRESULT coHr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
  const bool needUninit = SUCCEEDED(coHr);

  applyLayoutOrTip(/*uninstall=*/true);
  unregisterProfilesAndCategories();

  if (needUninit) {
    CoUninitialize();
  }

  const std::wstring tipKey =
      std::wstring(L"SOFTWARE\\Microsoft\\CTF\\TIP\\") + zg::tsf::kClsidString;
  const std::wstring clsidKey = std::wstring(L"CLSID\\") + zg::tsf::kClsidString;
  deleteTreeIfPresent(HKEY_LOCAL_MACHINE, tipKey.c_str());
  deleteTreeIfPresent(HKEY_CLASSES_ROOT, clsidKey.c_str());
  return S_OK;
}
