// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <commctrl.h>
#include <ctffunc.h>
#include <msctf.h>
#include <objbase.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#define ZG_CHECK(expr)                                                     \
  do {                                                                     \
    if (!(expr)) {                                                         \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      std::exit(1);                                                        \
    }                                                                      \
  } while (0)

namespace {

// {77C8A9E0-5E1B-4D4A-9B01-770000000001}
constexpr CLSID kClsidZheGuang = {
    0x77C8A9E0, 0x5E1B, 0x4D4A, {0x9B, 0x01, 0x77, 0x00, 0x00, 0x00, 0x00, 0x01}};

// {77C8A9E0-5E1B-4D4A-9B01-770000000003}
constexpr GUID kGuidDisplayAttrInput = {
    0x77C8A9E0, 0x5E1B, 0x4D4A, {0x9B, 0x01, 0x77, 0x00, 0x00, 0x00, 0x00, 0x03}};

bool checkNoDynamicCrt(const std::wstring& dllPath, std::string& foundCrt) {
  HANDLE hFile = CreateFileW(dllPath.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                             OPEN_EXISTING, 0, nullptr);
  if (hFile == INVALID_HANDLE_VALUE) {
    foundCrt = "OPEN_FAILED";
    return false;
  }
  HANDLE hMap = CreateFileMappingW(hFile, nullptr, PAGE_READONLY, 0, 0, nullptr);
  if (!hMap) {
    CloseHandle(hFile);
    foundCrt = "MAP_FAILED";
    return false;
  }
  const auto* base =
      static_cast<const uint8_t*>(MapViewOfFile(hMap, FILE_MAP_READ, 0, 0, 0));
  if (!base) {
    CloseHandle(hMap);
    CloseHandle(hFile);
    foundCrt = "VIEW_FAILED";
    return false;
  }

  auto rvaToPtr = [&](DWORD rva, const IMAGE_NT_HEADERS* nt) -> const uint8_t* {
    const auto* sec = IMAGE_FIRST_SECTION(nt);
    for (WORD i = 0; i < nt->FileHeader.NumberOfSections; ++i) {
      const DWORD va = sec[i].VirtualAddress;
      const DWORD sz =
          sec[i].Misc.VirtualSize ? sec[i].Misc.VirtualSize : sec[i].SizeOfRawData;
      if (rva >= va && rva < va + sz) {
        return base + sec[i].PointerToRawData + (rva - va);
      }
    }
    return nullptr;
  };

  bool clean = true;
  const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(base);
  ZG_CHECK(dos->e_magic == IMAGE_DOS_SIGNATURE);
  const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS*>(base + dos->e_lfanew);
  DWORD impRva = 0;
  if (nt->OptionalHeader.Magic == IMAGE_NT_OPTIONAL_HDR64_MAGIC) {
    const auto* nt64 = reinterpret_cast<const IMAGE_NT_HEADERS64*>(nt);
    impRva = nt64->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT]
                 .VirtualAddress;
  } else if (nt->OptionalHeader.Magic == IMAGE_NT_OPTIONAL_HDR32_MAGIC) {
    const auto* nt32 = reinterpret_cast<const IMAGE_NT_HEADERS32*>(nt);
    impRva = nt32->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT]
                 .VirtualAddress;
  }
  if (impRva != 0) {
    const auto* imp =
        reinterpret_cast<const IMAGE_IMPORT_DESCRIPTOR*>(rvaToPtr(impRva, nt));
    while (imp && imp->Name != 0) {
      const char* dllName = reinterpret_cast<const char*>(rvaToPtr(imp->Name, nt));
      if (dllName) {
        std::string lower = dllName;
        for (char& c : lower) {
          if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
        }
        if (lower.rfind("vcruntime", 0) == 0 || lower.rfind("msvcp", 0) == 0 ||
            lower.rfind("ucrtbase", 0) == 0 || lower.rfind("api-ms-win-crt", 0) == 0 ||
            lower.rfind("librime", 0) == 0) {
          foundCrt = dllName;
          clean = false;
          break;
        }
      }
      ++imp;
    }
  }
  UnmapViewOfFile(base);
  CloseHandle(hMap);
  CloseHandle(hFile);
  return clean;
}

// A wizard page may not have a text store yet when TSF reports focus.
class WizardDocument final : public ITfDocumentMgr {
 public:
  int queries = 0;
  IFACEMETHODIMP QueryInterface(REFIID, void**) override { return E_NOINTERFACE; }
  IFACEMETHODIMP_(ULONG) AddRef() override { return 2; }
  IFACEMETHODIMP_(ULONG) Release() override { return 1; }
  IFACEMETHODIMP CreateContext(TfClientId, DWORD, IUnknown*, ITfContext**,
                              TfEditCookie*) override { return E_NOTIMPL; }
  IFACEMETHODIMP Push(ITfContext*) override { return E_NOTIMPL; }
  IFACEMETHODIMP Pop(DWORD) override { return E_NOTIMPL; }
  IFACEMETHODIMP GetTop(ITfContext** context) override {
    ++queries;
    *context = nullptr;
    return S_OK;
  }
  IFACEMETHODIMP GetBase(ITfContext**) override { return E_NOTIMPL; }
  IFACEMETHODIMP EnumContexts(IEnumTfContexts**) override { return E_NOTIMPL; }
};

void checkWizardFocus(ITfThreadMgrEventSink* sink) {
  INITCOMMONCONTROLSEX controls{sizeof(controls), ICC_TREEVIEW_CLASSES};
  ZG_CHECK(InitCommonControlsEx(&controls));
  HINSTANCE instance = GetModuleHandleW(nullptr);
  HWND dialog = CreateWindowExW(0, L"#32770", L"", WS_POPUP, 0, 0, 240, 160,
                                nullptr, nullptr, instance, nullptr);
  ZG_CHECK(dialog);
  WizardDocument doc;
  auto focusControl = [&](const wchar_t* name, int expectedQueries) {
    HWND child = CreateWindowExW(0, name, L"", WS_CHILD | WS_VISIBLE, 0, 0, 100, 24,
                                 dialog, nullptr, instance, nullptr);
    ZG_CHECK(child);
    SetFocus(child);
    ZG_CHECK(GetFocus() == child);
    ZG_CHECK(sink->OnSetFocus(&doc, nullptr) == S_OK);
    ZG_CHECK(doc.queries == expectedQueries);
    ZG_CHECK(DestroyWindow(child));
  };
  focusControl(L"Button", 0);
  focusControl(WC_TREEVIEWW, 0);
  focusControl(L"Edit", 1);
  focusControl(L"Button", 1);
  ZG_CHECK(DestroyWindow(dialog));
}

std::wstring locateTsfDll(int argc, char** argv) {
  if (argc >= 2 && argv[1] && argv[1][0] != '\0') {
    const int n = MultiByteToWideChar(CP_UTF8, 0, argv[1], -1, nullptr, 0);
    std::wstring w(static_cast<size_t>(n), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, argv[1], -1, w.data(), n);
    if (!w.empty() && w.back() == L'\0') w.pop_back();
    return w;
  }
  wchar_t exePath[MAX_PATH]{};
  GetModuleFileNameW(nullptr, exePath, MAX_PATH);
  std::wstring dir(exePath);
  const size_t slash = dir.find_last_of(L"\\/");
  if (slash != std::wstring::npos) {
    dir.resize(slash);
  }
  return dir + L"\\ZheGuangTSF64.dll";
}

}  // namespace

int main(int argc, char** argv) {
  CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);

  const std::wstring dllPath = locateTsfDll(argc, argv);
  std::string badImport;
  ZG_CHECK(checkNoDynamicCrt(dllPath, badImport));

  HMODULE mod = LoadLibraryW(dllPath.c_str());
  ZG_CHECK(mod != nullptr);

  using FnDllGetClassObject = HRESULT(STDAPICALLTYPE*)(REFCLSID, REFIID, LPVOID*);
  using FnDllCanUnloadNow = HRESULT(STDAPICALLTYPE*)(void);
  auto fnGetClassObj = reinterpret_cast<FnDllGetClassObject>(
      GetProcAddress(mod, "DllGetClassObject"));
  auto fnCanUnload =
      reinterpret_cast<FnDllCanUnloadNow>(GetProcAddress(mod, "DllCanUnloadNow"));
  ZG_CHECK(fnGetClassObj != nullptr);
  ZG_CHECK(fnCanUnload != nullptr);
  ZG_CHECK(GetProcAddress(mod, "DllRegisterServer") != nullptr);
  ZG_CHECK(GetProcAddress(mod, "DllUnregisterServer") != nullptr);

  // Verify ZheGuang app icon resource (IDI_ZHEGUANG_APP = 101) is embedded for Win+Space / Tray.
  HICON hEmbeddedIcon = static_cast<HICON>(
      LoadImageW(mod, MAKEINTRESOURCEW(101), IMAGE_ICON, 16, 16, 0));
  ZG_CHECK(hEmbeddedIcon != nullptr);
  DestroyIcon(hEmbeddedIcon);

  ZG_CHECK(fnCanUnload() == S_OK);

  IClassFactory* factory = nullptr;
  ZG_CHECK(fnGetClassObj(kClsidZheGuang, IID_IClassFactory,
                         reinterpret_cast<void**>(&factory)) == S_OK);
  ZG_CHECK(factory != nullptr);
  ZG_CHECK(fnCanUnload() == S_FALSE);

  // Aggregation must be rejected
  IUnknown* dummyOuter = reinterpret_cast<IUnknown*>(factory);
  IUnknown* aggOut = nullptr;
  ZG_CHECK(factory->CreateInstance(dummyOuter, IID_IUnknown,
                                   reinterpret_cast<void**>(&aggOut)) ==
           CLASS_E_NOAGGREGATION);

  ITfTextInputProcessorEx* tipEx = nullptr;
  ZG_CHECK(factory->CreateInstance(nullptr, IID_ITfTextInputProcessorEx,
                                   reinterpret_cast<void**>(&tipEx)) == S_OK);
  ZG_CHECK(tipEx != nullptr);

  // Verify ITfTextInputProcessor
  ITfTextInputProcessor* tip = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&tip)) == S_OK);
  tip->Release();

  // Verify ITfKeyEventSink, ITfThreadMgrEventSink, ITfCompositionSink, ITfCompartmentEventSink
  ITfKeyEventSink* keySink = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&keySink)) == S_OK);
  keySink->Release();

  ITfThreadMgrEventSink* tmSink = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&tmSink)) == S_OK);
  checkWizardFocus(tmSink);
  tmSink->Release();

  ITfCompositionSink* compSink = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&compSink)) == S_OK);
  compSink->Release();

  ITfTextLayoutSink* layoutSink = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&layoutSink)) == S_OK);
  layoutSink->Release();

  ITfCompartmentEventSink* cptSink = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&cptSink)) == S_OK);
  cptSink->Release();

  // Verify ITfDisplayAttributeProvider
  ITfDisplayAttributeProvider* daProv = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&daProv)) == S_OK);
  IEnumTfDisplayAttributeInfo* daEnum = nullptr;
  ZG_CHECK(daProv->EnumDisplayAttributeInfo(&daEnum) == S_OK);
  ITfDisplayAttributeInfo* daItem = nullptr;
  ULONG fetched = 0;
  ZG_CHECK(daEnum->Next(1, &daItem, &fetched) == S_OK && fetched == 1 && daItem);
  GUID daGuid{};
  ZG_CHECK(daItem->GetGUID(&daGuid) == S_OK);
  ZG_CHECK(IsEqualGUID(daGuid, kGuidDisplayAttrInput));
  TF_DISPLAYATTRIBUTE attr{};
  ZG_CHECK(daItem->GetAttributeInfo(&attr) == S_OK);
  ZG_CHECK(attr.bAttr == TF_ATTR_INPUT);
  daItem->Release();
  daEnum->Release();
  daProv->Release();

  // Verify ITfFunctionProvider -> ITfFnConfigure
  ITfFunctionProvider* fnProv = nullptr;
  ZG_CHECK(tipEx->QueryInterface(IID_PPV_ARGS(&fnProv)) == S_OK);
  IUnknown* fnUnk = nullptr;
  ZG_CHECK(fnProv->GetFunction(GUID_NULL, IID_ITfFnConfigure, &fnUnk) == S_OK &&
           fnUnk != nullptr);
  ITfFnConfigure* fnCfg = nullptr;
  ZG_CHECK(fnUnk->QueryInterface(IID_PPV_ARGS(&fnCfg)) == S_OK && fnCfg != nullptr);
  BSTR dispName = nullptr;
  ZG_CHECK(fnCfg->GetDisplayName(&dispName) == S_OK && dispName != nullptr);
  SysFreeString(dispName);
  fnCfg->Release();
  fnUnk->Release();
  fnProv->Release();

  tipEx->Release();
  factory->Release();
  ZG_CHECK(fnCanUnload() == S_OK);

  FreeLibrary(mod);
  CoUninitialize();
  std::printf("PASS test_tsf_com\n");
  return 0;
}
