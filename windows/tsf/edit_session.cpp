// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "edit_session.h"
#include "text_service.h"
#include "tsf_guids.h"

#include <inputscope.h>

#include <algorithm>
#include <new>
#include <vector>

namespace zg::tsf {

std::wstring utf8ToWide(const std::string& utf8) {
  if (utf8.empty()) return {};
  const int n = MultiByteToWideChar(CP_UTF8, 0, utf8.data(),
                                    static_cast<int>(utf8.size()), nullptr, 0);
  if (n <= 0) return {};
  std::wstring out(static_cast<size_t>(n), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()),
                      out.data(), n);
  return out;
}

std::string wideToUtf8(const std::wstring& wide) {
  if (wide.empty()) return {};
  const int n = WideCharToMultiByte(CP_UTF8, 0, wide.data(),
                                    static_cast<int>(wide.size()), nullptr, 0,
                                    nullptr, nullptr);
  if (n <= 0) return {};
  std::string out(static_cast<size_t>(n), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()),
                      out.data(), n, nullptr, nullptr);
  return out;
}

LONG utf8ByteOffsetToUtf16Index(const std::string& utf8, uint32_t byteOffset) {
  const size_t clamped = std::min<size_t>(byteOffset, utf8.size());
  if (clamped == 0) return 0;
  const int n = MultiByteToWideChar(CP_UTF8, 0, utf8.data(),
                                    static_cast<int>(clamped), nullptr, 0);
  return n > 0 ? static_cast<LONG>(n) : 0;
}

namespace {

constexpr LONG kSurroundingBeforeMaxChars = 64;
constexpr LONG kSurroundingAfterMaxChars = 16;

// Local GUID definitions matching Windows SDK <inputscope.h> to avoid depending on
// external msctf/uuid link symbols across SDK toolchains.
constexpr GUID kGuidPropInputScope = {
    0x1713dd5a, 0x68e7, 0x4a5b, {0x9a, 0xf6, 0x59, 0x2a, 0x59, 0x5c, 0x77, 0x8d}};
constexpr IID kIidTfInputScope = {
    0xfde1eaee, 0x6924, 0x4cdf, {0x91, 0xe7, 0xda, 0x38, 0xcf, 0xf5, 0x55, 0x9d}};

uint32_t mapWinInputScope(InputScope scope) {
  switch (scope) {
    case IS_PASSWORD:
      return zg::ipc::kInputScopePassword;
    case IS_URL:
      return zg::ipc::kInputScopeUrl;
    case IS_EMAIL_USERNAME:
    case IS_EMAIL_SMTPEMAILADDRESS:
    case IS_EMAILNAME_OR_ADDRESS:
      return zg::ipc::kInputScopeEmail;
    case IS_NUMBER:
    case IS_NUMBER_FULLWIDTH:
    case IS_DIGITS:
    case IS_TELEPHONE_FULLTELEPHONENUMBER:
    case IS_TELEPHONE_COUNTRYCODE:
    case IS_TELEPHONE_AREACODE:
    case IS_TELEPHONE_LOCALNUMBER:
      return zg::ipc::kInputScopeNumber;
    case IS_SEARCH:
    case IS_SEARCH_INCREMENTAL:
      return zg::ipc::kInputScopeSearch;
    default:
      // IS_NUMERIC_PASSWORD (58), IS_NUMERIC_PIN (63), IS_ALPHANUMERIC_PIN (64)
      if (static_cast<int>(scope) == 58 || static_cast<int>(scope) == 63 ||
          static_cast<int>(scope) == 64) {
        return zg::ipc::kInputScopePassword;
      }
      return zg::ipc::kInputScopeNone;
  }
}

uint32_t extractInputScopeFromProp(ITfReadOnlyProperty* prop, TfEditCookie ec,
                                   ITfRange* range) {
  if (!prop || !range) return zg::ipc::kInputScopeNone;
  uint32_t flags = zg::ipc::kInputScopeNone;
  VARIANT var{};
  VariantInit(&var);
  if (SUCCEEDED(prop->GetValue(ec, range, &var))) {
    if (var.vt == VT_UNKNOWN && var.punkVal != nullptr) {
      ITfInputScope* scope = nullptr;
      if (SUCCEEDED(var.punkVal->QueryInterface(
              kIidTfInputScope, reinterpret_cast<void**>(&scope))) &&
          scope != nullptr) {
        InputScope* scopes = nullptr;
        UINT count = 0;
        if (SUCCEEDED(scope->GetInputScopes(&scopes, &count)) && scopes != nullptr) {
          for (UINT i = 0; i < count; ++i) {
            flags |= mapWinInputScope(scopes[i]);
          }
          CoTaskMemFree(scopes);
        }
        scope->Release();
      }
    }
    VariantClear(&var);
  }
  return flags;
}

uint32_t queryContextInputScope(ITfContext* context, TfEditCookie ec, ITfRange* range) {
  if (!context || !range) return zg::ipc::kInputScopeNone;
  uint32_t flags = zg::ipc::kInputScopeNone;

  ITfReadOnlyProperty* appProp = nullptr;
  if (SUCCEEDED(context->GetAppProperty(kGuidPropInputScope, &appProp)) && appProp) {
    flags |= extractInputScopeFromProp(appProp, ec, range);
    appProp->Release();
  }
  if (flags == zg::ipc::kInputScopeNone) {
    ITfProperty* prop = nullptr;
    if (SUCCEEDED(context->GetProperty(kGuidPropInputScope, &prop)) && prop) {
      flags |= extractInputScopeFromProp(prop, ec, range);
      prop->Release();
    }
  }

  ITfContextView* view = nullptr;
  if (SUCCEEDED(context->GetActiveView(&view)) && view) {
    HWND hwnd = nullptr;
    if (SUCCEEDED(view->GetWnd(&hwnd)) && hwnd) {
      const LONG style = GetWindowLongW(hwnd, GWL_STYLE);
      if ((style & ES_PASSWORD) != 0) {
        flags |= zg::ipc::kInputScopePassword;
      }
      if ((style & ES_NUMBER) != 0) {
        flags |= zg::ipc::kInputScopeNumber;
      }
    }
    view->Release();
  }
  return flags;
}

std::wstring readRangeText(TfEditCookie ec, ITfRange* range, ULONG maxChars) {
  if (!range || maxChars == 0) return {};
  std::wstring out;
  out.reserve(maxChars);
  wchar_t buf[32]{};
  while (out.size() < maxChars) {
    const ULONG want = std::min<ULONG>(
        static_cast<ULONG>(std::size(buf)),
        static_cast<ULONG>(maxChars - out.size()));
    ULONG got = 0;
    const HRESULT hr = range->GetText(ec, TF_TF_MOVESTART, buf, want, &got);
    if (FAILED(hr) || got == 0) break;
    out.append(buf, got);
  }
  return out;
}

bool isRectZero(const RECT& rc) {
  return rc.left == 0 && rc.top == 0 && rc.right == 0 && rc.bottom == 0;
}

using GetWindowDpiAwarenessContextFn = HANDLE(WINAPI*)(HWND);
using GetAwarenessFromDpiAwarenessContextFn = int(WINAPI*)(HANDLE);
using LogicalToPhysicalPointForPerMonitorDPIFn = BOOL(WINAPI*)(HWND, LPPOINT);

constexpr int kDpiAwarenessPerMonitorAware = 2;

void normalizeRectToPhysical(HWND refHwnd, RECT& rc) {
  if (!refHwnd || isRectZero(rc)) return;
  static const auto getWinCtx = []() -> GetWindowDpiAwarenessContextFn {
    HMODULE u32 = GetModuleHandleW(L"user32.dll");
    return u32 ? reinterpret_cast<GetWindowDpiAwarenessContextFn>(
                     GetProcAddress(u32, "GetWindowDpiAwarenessContext"))
               : nullptr;
  }();
  static const auto getAwareness = []() -> GetAwarenessFromDpiAwarenessContextFn {
    HMODULE u32 = GetModuleHandleW(L"user32.dll");
    return u32 ? reinterpret_cast<GetAwarenessFromDpiAwarenessContextFn>(
                     GetProcAddress(u32, "GetAwarenessFromDpiAwarenessContext"))
               : nullptr;
  }();
  static const auto logicalToPhysical = []() -> LogicalToPhysicalPointForPerMonitorDPIFn {
    HMODULE u32 = GetModuleHandleW(L"user32.dll");
    return u32 ? reinterpret_cast<LogicalToPhysicalPointForPerMonitorDPIFn>(
                     GetProcAddress(u32, "LogicalToPhysicalPointForPerMonitorDPI"))
               : nullptr;
  }();
  if (!getWinCtx || !getAwareness || !logicalToPhysical) return;
  const HANDLE ctx = getWinCtx(refHwnd);
  if (!ctx) return;
  if (getAwareness(ctx) == kDpiAwarenessPerMonitorAware) {
    return;
  }
  POINT tl{rc.left, rc.top};
  POINT br{rc.right, rc.bottom};
  if (logicalToPhysical(refHwnd, &tl) && logicalToPhysical(refHwnd, &br)) {
    rc.left = tl.x;
    rc.top = tl.y;
    rc.right = br.x;
    rc.bottom = br.y;
  }
}

HWND getEditHwnd(ITfContext* context) {
  auto isEditClass = [](HWND h) -> bool {
    if (!h) return false;
    wchar_t cls[64]{};
    return GetClassNameW(h, cls, 64) > 0 && _wcsicmp(cls, L"Edit") == 0;
  };
  if (context) {
    ITfContextView* view = nullptr;
    HWND hwnd = nullptr;
    if (SUCCEEDED(context->GetActiveView(&view)) && view) {
      view->GetWnd(&hwnd);
      view->Release();
    }
    if (isEditClass(hwnd)) {
      return hwnd;
    }
  }
  HWND focusHwnd = GetFocus();
  if (isEditClass(focusHwnd)) {
    return focusHwnd;
  }
  return nullptr;
}

}  // namespace

void sendSyntheticCaretMove(int32_t cursorBackSteps) {
  if (cursorBackSteps == 0) return;
  const WORD vk = (cursorBackSteps > 0) ? VK_LEFT : VK_RIGHT;
  const int count = std::min<int>(std::abs(cursorBackSteps), 16);
  const bool lShiftDown = (GetAsyncKeyState(VK_LSHIFT) & 0x8000) != 0;
  const bool rShiftDown = (GetAsyncKeyState(VK_RSHIFT) & 0x8000) != 0;

  auto pushKey = [](std::vector<INPUT>& out, WORD keyVk, DWORD extraFlags) {
    INPUT inp{};
    inp.type = INPUT_KEYBOARD;
    inp.ki.wVk = keyVk;
    inp.ki.wScan = static_cast<WORD>(MapVirtualKeyW(keyVk, MAPVK_VK_TO_VSC));
    inp.ki.dwFlags = extraFlags;
    inp.ki.dwExtraInfo = kSyntheticCaretMoveTag;
    out.push_back(inp);
  };

  std::vector<INPUT> inputs;
  inputs.reserve(static_cast<size_t>(count) * 2 + 4);
  // Temporarily release held Shift (e.g. Shift+9 '(' or Shift+' '"') so VK_LEFT
  // moves the caret instead of selecting the closing punctuation.
  if (lShiftDown) pushKey(inputs, VK_LSHIFT, KEYEVENTF_KEYUP);
  if (rShiftDown) pushKey(inputs, VK_RSHIFT, KEYEVENTF_KEYUP);
  for (int i = 0; i < count; ++i) {
    pushKey(inputs, vk, KEYEVENTF_EXTENDEDKEY);
    pushKey(inputs, vk, KEYEVENTF_EXTENDEDKEY | KEYEVENTF_KEYUP);
  }
  if (lShiftDown) pushKey(inputs, VK_LSHIFT, 0);
  if (rShiftDown) pushKey(inputs, VK_RSHIFT, 0);

  SendInput(static_cast<UINT>(inputs.size()), inputs.data(), sizeof(INPUT));
}

ReadContextSession::ReadContextSession(TextService* service, ITfContext* context,
                                       Result* outResult, bool needSurrounding,
                                       bool readInputScope)
    : service_(service),
      context_(context),
      outResult_(outResult),
      needSurrounding_(needSurrounding),
      readInputScope_(readInputScope) {
  dllAddRef();
  if (service_) service_->AddRef();
  if (context_) context_->AddRef();
}

ReadContextSession::~ReadContextSession() {
  if (context_) context_->Release();
  if (service_) service_->Release();
  dllRelease();
}

IFACEMETHODIMP ReadContextSession::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfEditSession)) {
    *ppvObj = static_cast<ITfEditSession*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) ReadContextSession::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) ReadContextSession::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) delete this;
  return static_cast<ULONG>(next);
}

IFACEMETHODIMP ReadContextSession::DoEditSession(TfEditCookie ec) {
  if (!context_ || !outResult_) return E_FAIL;

  TF_SELECTION sel{};
  ULONG fetched = 0;
  if (FAILED(context_->GetSelection(ec, TF_DEFAULT_SELECTION, 1, &sel, &fetched)) ||
      fetched == 0 || !sel.range) {
    return S_OK;
  }

  BOOL isEmpty = TRUE;
  if (SUCCEEDED(sel.range->IsEmpty(ec, &isEmpty))) {
    outResult_->hasSelection = (isEmpty == FALSE);
  }

  if (readInputScope_) {
    outResult_->inputScopeFlags = queryContextInputScope(context_, ec, sel.range);
  }

  ITfRange* compRange = nullptr;
  if (service_ && service_->composition()) {
    service_->composition()->GetRange(&compRange);
  }

  const bool passwordScope =
      (outResult_->inputScopeFlags & zg::ipc::kInputScopePassword) != 0;
  if (needSurrounding_ && !passwordScope) {
    // Surrounding before caret (or before active composition start): up to 64 UTF-16 code units.
    ITfRange* beforeAnchor = nullptr;
    if (SUCCEEDED((compRange ? compRange : sel.range)->Clone(&beforeAnchor)) &&
        beforeAnchor) {
      if (SUCCEEDED(beforeAnchor->Collapse(ec, TF_ANCHOR_START))) {
        LONG shifted = 0;
        if (SUCCEEDED(beforeAnchor->ShiftStart(ec, -kSurroundingBeforeMaxChars, &shifted,
                                               nullptr)) &&
            shifted < 0) {
          outResult_->surroundingBeforeUTF8 = wideToUtf8(readRangeText(
              ec, beforeAnchor, static_cast<ULONG>(kSurroundingBeforeMaxChars)));
        }
      }
      beforeAnchor->Release();
    }

    // Surrounding after caret (or after active composition end): up to 16 UTF-16 code units.
    ITfRange* afterAnchor = nullptr;
    if (SUCCEEDED((compRange ? compRange : sel.range)->Clone(&afterAnchor)) &&
        afterAnchor) {
      if (SUCCEEDED(afterAnchor->Collapse(ec, TF_ANCHOR_END))) {
        LONG shifted = 0;
        if (SUCCEEDED(afterAnchor->ShiftEnd(ec, kSurroundingAfterMaxChars, &shifted,
                                            nullptr)) &&
            shifted > 0) {
          outResult_->surroundingAfterUTF8 = wideToUtf8(readRangeText(
              ec, afterAnchor, static_cast<ULONG>(kSurroundingAfterMaxChars)));
        }
      }
      afterAnchor->Release();
    }

    // Win32 EDIT's built-in msctf wrapper does not reliably support ShiftStart/ShiftEnd;
    // read ONLY the current line around caret via EM_GETLINE (never copy the whole document).
    if (outResult_->surroundingBeforeUTF8.empty() ||
        outResult_->surroundingAfterUTF8.empty()) {
      if (HWND editHwnd = getEditHwnd(context_)) {
        DWORD selStart = 0;
        DWORD selEnd = 0;
        SendMessageW(editHwnd, EM_GETSEL, reinterpret_cast<WPARAM>(&selStart),
                     reinterpret_cast<LPARAM>(&selEnd));
        outResult_->hasSelection = (selStart != selEnd);
        const LRESULT lineIdx = SendMessageW(editHwnd, EM_LINEFROMCHAR, selStart, 0);
        const LRESULT lineCharStart =
            (lineIdx >= 0) ? SendMessageW(editHwnd, EM_LINEINDEX, lineIdx, 0) : -1;
        const LRESULT lineLen =
            (lineCharStart >= 0)
                ? SendMessageW(editHwnd, EM_LINELENGTH, lineCharStart, 0)
                : -1;
        if (lineIdx >= 0 && lineCharStart >= 0 && lineLen > 0 && lineLen <= 16384) {
          std::wstring line(static_cast<size_t>(lineLen) + 2, L'\0');
          *reinterpret_cast<WORD*>(line.data()) =
              static_cast<WORD>(std::min<LRESULT>(lineLen + 1, 32767));
          const LRESULT copied = SendMessageW(
              editHwnd, EM_GETLINE, static_cast<WPARAM>(lineIdx),
              reinterpret_cast<LPARAM>(line.data()));
          if (copied > 0) {
            line.resize(static_cast<size_t>(copied));
            const size_t rel0 =
                (selStart >= static_cast<DWORD>(lineCharStart))
                    ? std::min<size_t>(selStart - static_cast<DWORD>(lineCharStart),
                                       line.size())
                    : 0;
            const size_t rel1 =
                (selEnd >= static_cast<DWORD>(lineCharStart))
                    ? std::min<size_t>(selEnd - static_cast<DWORD>(lineCharStart),
                                       line.size())
                    : line.size();
            if (outResult_->surroundingBeforeUTF8.empty() && rel0 > 0) {
              const size_t maxBefore = static_cast<size_t>(kSurroundingBeforeMaxChars);
              const size_t from = (rel0 > maxBefore) ? (rel0 - maxBefore) : 0;
              outResult_->surroundingBeforeUTF8 =
                  wideToUtf8(line.substr(from, rel0 - from));
            }
            if (outResult_->surroundingAfterUTF8.empty() && rel1 < line.size()) {
              const size_t cnt =
                  std::min<size_t>(static_cast<size_t>(kSurroundingAfterMaxChars),
                                   line.size() - rel1);
              outResult_->surroundingAfterUTF8 = wideToUtf8(line.substr(rel1, cnt));
            }
          }
        }
      }
    }
  }

  // Caret screen rect via ITfContextView::GetTextExt
  RECT rc{};
  BOOL clipped = FALSE;
  bool exactCaret = false;
  bool needsLayout = false;
  HWND viewHwnd = nullptr;
  ITfContextView* view = nullptr;
  if (SUCCEEDED(context_->GetActiveView(&view)) && view) {
    view->GetWnd(&viewHwnd);
    const HRESULT extHr = view->GetTextExt(ec, sel.range, &rc, &clipped);
    if (extHr == TF_E_NOLAYOUT) {
      needsLayout = true;
    }
    if (SUCCEEDED(extHr) && !isRectZero(rc)) {
      exactCaret = true;
    } else if (compRange) {
      RECT compRc{};
      const HRESULT compHr = view->GetTextExt(ec, compRange, &compRc, &clipped);
      if (compHr == TF_E_NOLAYOUT) {
        needsLayout = true;
      }
      if (SUCCEEDED(compHr) && !isRectZero(compRc)) {
        rc = compRc;
        exactCaret = true;
      }
    }
    // Some TSF hosts return zero/error for a collapsed empty selection range;
    // probe 1 adjacent character and anchor at the shared boundary edge.
    if (!exactCaret && isEmpty) {
      ITfRange* probeRange = nullptr;
      if (SUCCEEDED(sel.range->Clone(&probeRange)) && probeRange) {
        LONG shifted = 0;
        if (SUCCEEDED(probeRange->ShiftStart(ec, -1, &shifted, nullptr)) && shifted < 0) {
          RECT probeRc{};
          if (SUCCEEDED(view->GetTextExt(ec, probeRange, &probeRc, &clipped)) &&
              !isRectZero(probeRc)) {
            rc = RECT{probeRc.right, probeRc.top, probeRc.right, probeRc.bottom};
            exactCaret = true;
          }
        }
        if (!exactCaret) {
          probeRange->Collapse(ec, TF_ANCHOR_END);
          shifted = 0;
          if (SUCCEEDED(probeRange->ShiftEnd(ec, 1, &shifted, nullptr)) && shifted > 0) {
            RECT probeRc{};
            if (SUCCEEDED(view->GetTextExt(ec, probeRange, &probeRc, &clipped)) &&
                !isRectZero(probeRc)) {
              rc = RECT{probeRc.left, probeRc.top, probeRc.left, probeRc.bottom};
              exactCaret = true;
            }
          }
        }
        probeRange->Release();
      }
    }
    if (!exactCaret) {
      GUITHREADINFO gti{};
      gti.cbSize = sizeof(gti);
      if (GetGUIThreadInfo(GetCurrentThreadId(), &gti) && gti.hwndCaret &&
          !isRectZero(gti.rcCaret)) {
        RECT caretRc = gti.rcCaret;
        MapWindowPoints(gti.hwndCaret, nullptr, reinterpret_cast<LPPOINT>(&caretRc), 2);
        if (!isRectZero(caretRc)) {
          rc = caretRc;
          viewHwnd = gti.hwndCaret;
          exactCaret = true;
        }
      }
    }
    if (!exactCaret) {
      RECT screenRc{};
      if (SUCCEEDED(view->GetScreenExt(&screenRc)) && !isRectZero(screenRc)) {
        rc = RECT{screenRc.left, screenRc.top, screenRc.left + 1,
                  std::min(screenRc.bottom, screenRc.top + 24)};
      }
    }
    view->Release();
  } else {
    GUITHREADINFO gti{};
    gti.cbSize = sizeof(gti);
    if (GetGUIThreadInfo(GetCurrentThreadId(), &gti) && gti.hwndCaret &&
        !isRectZero(gti.rcCaret)) {
      RECT caretRc = gti.rcCaret;
      MapWindowPoints(gti.hwndCaret, nullptr, reinterpret_cast<LPPOINT>(&caretRc), 2);
      if (!isRectZero(caretRc)) {
        rc = caretRc;
        viewHwnd = gti.hwndCaret;
        exactCaret = true;
      }
    }
  }

  if (!viewHwnd) {
    viewHwnd = GetFocus();
  }
  if (!isRectZero(rc)) {
    normalizeRectToPhysical(viewHwnd, rc);
    if (rc.bottom <= rc.top) {
      rc.bottom = rc.top + 20;
    }
  }

  outResult_->caret.left = rc.left;
  outResult_->caret.top = rc.top;
  outResult_->caret.right = rc.right;
  outResult_->caret.bottom = rc.bottom;
  outResult_->exactCaret = exactCaret;
  outResult_->needsLayout = needsLayout || !exactCaret;
  outResult_->ok = true;

  if (compRange) compRange->Release();
  sel.range->Release();
  return S_OK;
}

ApplyResponseSession::ApplyResponseSession(TextService* service, ITfContext* context,
                                           std::string commitTextUTF8,
                                           int32_t cursorBackSteps,
                                           std::string preeditUTF8,
                                           uint32_t preeditCaretBytes)
    : service_(service),
      context_(context),
      commitTextUTF8_(std::move(commitTextUTF8)),
      cursorBackSteps_(cursorBackSteps),
      preeditUTF8_(std::move(preeditUTF8)),
      preeditCaretBytes_(preeditCaretBytes) {
  dllAddRef();
  if (service_) service_->AddRef();
  if (context_) context_->AddRef();
}

ApplyResponseSession::~ApplyResponseSession() {
  if (context_) context_->Release();
  if (service_) service_->Release();
  dllRelease();
}

IFACEMETHODIMP ApplyResponseSession::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfEditSession)) {
    *ppvObj = static_cast<ITfEditSession*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) ApplyResponseSession::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) ApplyResponseSession::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) delete this;
  return static_cast<ULONG>(next);
}

void ApplyResponseSession::applyDisplayAttr(TfEditCookie ec, ITfRange* range) {
  if (!context_ || !range || !service_ || service_->displayAttrAtom() == TF_INVALID_GUIDATOM) {
    return;
  }
  ITfProperty* prop = nullptr;
  if (SUCCEEDED(context_->GetProperty(GUID_PROP_ATTRIBUTE, &prop)) && prop) {
    VARIANT var{};
    VariantInit(&var);
    var.vt = VT_I4;
    var.lVal = static_cast<LONG>(service_->displayAttrAtom());
    prop->SetValue(ec, range, &var);
    prop->Release();
  }
}

void ApplyResponseSession::clearDisplayAttr(TfEditCookie ec, ITfRange* range) {
  if (!context_ || !range) return;
  ITfProperty* prop = nullptr;
  if (SUCCEEDED(context_->GetProperty(GUID_PROP_ATTRIBUTE, &prop)) && prop) {
    prop->Clear(ec, range);
    prop->Release();
  }
}

IFACEMETHODIMP ApplyResponseSession::DoEditSession(TfEditCookie ec) {
  if (!service_ || !context_) return E_FAIL;
  didRun_ = true;

  // Defensive cleanup: close any leftover transient composition on this context from an
  // interrupted async session.
  if (ITfComposition* staleTransient = service_->detachTransientComposition(context_)) {
    staleTransient->EndComposition(ec);
    staleTransient->Release();
  }

  HWND editHwnd = getEditHwnd(context_);
  DWORD preStart = 0;
  DWORD preEnd = 0;
  if (editHwnd) {
    SendMessageW(editHwnd, EM_GETSEL, reinterpret_cast<WPARAM>(&preStart),
                 reinterpret_cast<LPARAM>(&preEnd));
  }
  const bool hadComp = (service_->composition() != nullptr);
  size_t commitUtf16Len = 0;
  bool caretAdjusted = false;
  bool commitInserted = commitTextUTF8_.empty();
  bool startedTransientComp = false;

  // 1. Commit text (closing any existing composition first)
  if (!commitTextUTF8_.empty()) {
    const std::wstring wCommit = utf8ToWide(commitTextUTF8_);
    commitUtf16Len = wCommit.size();
    if (ITfComposition* comp = service_->composition()) {
      ITfRange* compRange = nullptr;
      if (SUCCEEDED(comp->GetRange(&compRange)) && compRange) {
        clearDisplayAttr(ec, compRange);
        if (SUCCEEDED(compRange->SetText(ec, 0, wCommit.c_str(),
                                         static_cast<LONG>(wCommit.size())))) {
          commitInserted = true;
        }
        compRange->Collapse(ec, TF_ANCHOR_END);
        TF_SELECTION sel{};
        sel.range = compRange;
        sel.style.ase = TF_AE_NONE;
        sel.style.fInterimChar = FALSE;
        context_->SetSelection(ec, 1, &sel);
        compRange->Release();
      }
      comp->EndComposition(ec);
      service_->clearCompositionPtr();
    } else {
      bool handledEllipsis = false;
      if (commitTextUTF8_ == "\xE2\x80\xA6") {
        TF_SELECTION curSel{};
        ULONG fetched = 0;
        if (SUCCEEDED(context_->GetSelection(ec, TF_DEFAULT_SELECTION, 1, &curSel,
                                             &fetched)) &&
            fetched > 0 && curSel.range) {
          ITfRange* probe = nullptr;
          if (SUCCEEDED(curSel.range->Clone(&probe)) && probe) {
            probe->Collapse(ec, TF_ANCHOR_START);
            LONG shifted = 0;
            if (SUCCEEDED(probe->ShiftStart(ec, -2, &shifted, nullptr)) &&
                shifted == -2) {
              ITfRange* readCopy = nullptr;
              if (SUCCEEDED(probe->Clone(&readCopy)) && readCopy) {
                const std::wstring prev2 = readRangeText(ec, readCopy, 2);
                readCopy->Release();
                if (prev2 == L"\u3002\u3002" || prev2 == L".\u3002" ||
                    prev2 == L"..") {
                  if (SUCCEEDED(probe->SetText(ec, 0, wCommit.c_str(),
                                               static_cast<LONG>(wCommit.size())))) {
                    commitInserted = true;
                  }
                  probe->Collapse(ec, TF_ANCHOR_END);
                  TF_SELECTION sel{};
                  sel.range = probe;
                  sel.style.ase = TF_AE_NONE;
                  sel.style.fInterimChar = FALSE;
                  context_->SetSelection(ec, 1, &sel);
                  handledEllipsis = true;
                }
              }
            }
            probe->Release();
          }
          curSel.range->Release();
        }
      }

      if (!handledEllipsis && commitTextUTF8_ == "\xE2\x80\xA6" && editHwnd) {
        if (preStart == preEnd && preStart >= 2) {
          const LRESULT lineIdx = SendMessageW(editHwnd, EM_LINEFROMCHAR, preStart, 0);
          const LRESULT lineCharStart =
              (lineIdx >= 0) ? SendMessageW(editHwnd, EM_LINEINDEX, lineIdx, 0) : -1;
          const LRESULT lineLen =
              (lineCharStart >= 0) ? SendMessageW(editHwnd, EM_LINELENGTH, lineCharStart, 0) : -1;
          if (lineIdx >= 0 && lineCharStart >= 0 && lineLen >= 2 && lineLen <= 16384 &&
              preStart >= static_cast<DWORD>(lineCharStart) + 2) {
            std::wstring line(static_cast<size_t>(lineLen) + 2, L'\0');
            *reinterpret_cast<WORD*>(line.data()) =
                static_cast<WORD>(std::min<LRESULT>(lineLen + 1, 32767));
            const LRESULT copied = SendMessageW(
                editHwnd, EM_GETLINE, static_cast<WPARAM>(lineIdx),
                reinterpret_cast<LPARAM>(line.data()));
            const size_t rel = static_cast<size_t>(preStart - static_cast<DWORD>(lineCharStart));
            if (copied >= static_cast<LRESULT>(rel) && rel >= 2) {
              const std::wstring prev2 = line.substr(rel - 2, 2);
              if (prev2 == L"\u3002\u3002" || prev2 == L".\u3002" || prev2 == L"..") {
                SendMessageW(editHwnd, EM_SETSEL, preStart - 2, preStart);
                SendMessageW(editHwnd, EM_REPLACESEL, TRUE,
                             reinterpret_cast<LPARAM>(L"\u2026"));
                handledEllipsis = true;
                commitInserted = true;
              }
            }
          }
        }
      }

      bool handledEditWithCaret = false;
      if (!handledEllipsis && editHwnd && cursorBackSteps_ != 0) {
        SendMessageW(editHwnd, EM_REPLACESEL, TRUE,
                     reinterpret_cast<LPARAM>(wCommit.c_str()));
        const LONG basePos =
            static_cast<LONG>(preStart) + static_cast<LONG>(wCommit.size());
        const LONG target = std::max<LONG>(0, basePos - cursorBackSteps_);
        SendMessageW(editHwnd, EM_SETSEL, static_cast<WPARAM>(target),
                     static_cast<LPARAM>(target));
        handledEditWithCaret = true;
        commitInserted = true;
        caretAdjusted = true;
      }

      if (!handledEllipsis && !handledEditWithCaret) {
        // Start a transient TSF composition with the committed text and close it in a
        // separate follow-up edit session. Closing a newly created composition within
        // the same DoEditSession (or calling InsertTextAtSelection without a composition)
        // causes Windows CUAS/IMM32 (Java/AWT/Compose such as Hikaria, Qt, SDL, etc.) to
        // emit zero WM_IME_COMPOSITION/WM_CHAR messages while still returning S_OK.
        TF_SELECTION curSel{};
        ULONG fetched = 0;
        if (SUCCEEDED(context_->GetSelection(ec, TF_DEFAULT_SELECTION, 1, &curSel,
                                             &fetched)) &&
            fetched > 0 && curSel.range) {
          ITfContextComposition* ctxComp = nullptr;
          if (SUCCEEDED(context_->QueryInterface(IID_PPV_ARGS(&ctxComp))) &&
              ctxComp) {
            ITfComposition* tempComp = nullptr;
            if (SUCCEEDED(ctxComp->StartComposition(
                    ec, curSel.range, service_->compositionSink(), &tempComp)) &&
                tempComp) {
              ITfRange* compRange = nullptr;
              if (SUCCEEDED(tempComp->GetRange(&compRange)) && compRange) {
                if (SUCCEEDED(compRange->SetText(ec, 0, wCommit.c_str(),
                                                 static_cast<LONG>(wCommit.size())))) {
                  commitInserted = true;
                  compRange->Collapse(ec, TF_ANCHOR_END);
                  TF_SELECTION sel{};
                  sel.range = compRange;
                  sel.style.ase = TF_AE_NONE;
                  sel.style.fInterimChar = FALSE;
                  context_->SetSelection(ec, 1, &sel);
                }
                compRange->Release();
              }
              if (commitInserted) {
                // Keep tempComp open across the edit-session boundary so CUAS transitions
                // into active IMM32 composition on OnEndEdit; EndTransientCompositionSession
                // immediately closes it so CUAS flushes GCS_RESULTSTR cleanly.
                service_->setTransientComposition(tempComp, context_);
                startedTransientComp = true;
              } else {
                tempComp->EndComposition(ec);
                tempComp->Release();
              }
            }
            ctxComp->Release();
          }
          curSel.range->Release();
        }

        if (!commitInserted) {
          ITfRange* outRange = nullptr;
          ITfInsertAtSelection* insertAtSel = nullptr;
          if (SUCCEEDED(context_->QueryInterface(IID_PPV_ARGS(&insertAtSel))) &&
              insertAtSel) {
            if (SUCCEEDED(insertAtSel->InsertTextAtSelection(
                    ec, 0, wCommit.c_str(), static_cast<LONG>(wCommit.size()),
                    &outRange))) {
              commitInserted = true;
            }
            insertAtSel->Release();
          }
          if (!commitInserted) {
            TF_SELECTION fallbackSel{};
            ULONG fallbackFetched = 0;
            if (SUCCEEDED(context_->GetSelection(ec, TF_DEFAULT_SELECTION, 1,
                                                 &fallbackSel, &fallbackFetched)) &&
                fallbackFetched > 0 && fallbackSel.range) {
              if (SUCCEEDED(fallbackSel.range->SetText(
                      ec, 0, wCommit.c_str(), static_cast<LONG>(wCommit.size())))) {
                commitInserted = true;
                outRange = fallbackSel.range;
              } else {
                fallbackSel.range->Release();
              }
            }
          }
          if (outRange) {
            outRange->Collapse(ec, TF_ANCHOR_END);
            TF_SELECTION sel{};
            sel.range = outRange;
            sel.style.ase = TF_AE_NONE;
            sel.style.fInterimChar = FALSE;
            context_->SetSelection(ec, 1, &sel);
            outRange->Release();
          }
        }
      }
    }
  }

  // 2. Signed UTF-16 caret adjustment (MUST run even if commitTextUTF8 is empty, e.g. T2-F11-04;
  //    skip if a non-empty commit failed to insert so we never move the caret without inserting).
  if (cursorBackSteps_ != 0 && !caretAdjusted && commitInserted) {
    if (editHwnd) {
      if (!hadComp && commitTextUTF8_.empty()) {
        const LONG target = std::max<LONG>(0, static_cast<LONG>(preStart) - cursorBackSteps_);
        SendMessageW(editHwnd, EM_SETSEL, static_cast<WPARAM>(target),
                     static_cast<LPARAM>(target));
      } else if (hadComp) {
        DWORD postStart = 0;
        DWORD postEnd = 0;
        SendMessageW(editHwnd, EM_GETSEL, reinterpret_cast<WPARAM>(&postStart),
                     reinterpret_cast<LPARAM>(&postEnd));
        LONG basePos = static_cast<LONG>(postEnd);
        if (postStart == preStart && commitUtf16Len > 0) {
          basePos = static_cast<LONG>(preStart) + static_cast<LONG>(commitUtf16Len);
        }
        const LONG target = std::max<LONG>(0, basePos - cursorBackSteps_);
        PostMessageW(editHwnd, EM_SETSEL, static_cast<WPARAM>(target),
                     static_cast<LPARAM>(target));
      }
      caretAdjusted = true;
    } else {
      // Defer synthetic Left/Right arrow until after the final edit lock releases and
      // CUAS/host finishes queueing the committed text (strict FIFO after WM_IME_ENDCOMPOSITION).
      deferredCaretSteps_ = cursorBackSteps_;
      caretAdjusted = true;
    }
  }

  // 3. Inline preedit update or termination
  if (startedTransientComp) {
    if (!preeditUTF8_.empty()) {
      needsDeferredPreedit_ = true;
    }
  } else if (!preeditUTF8_.empty()) {
    const std::wstring wPreedit = utf8ToWide(preeditUTF8_);
    if (!service_->composition()) {
      TF_SELECTION sel{};
      ULONG fetched = 0;
      if (SUCCEEDED(context_->GetSelection(ec, TF_DEFAULT_SELECTION, 1, &sel,
                                           &fetched)) &&
          fetched > 0 && sel.range) {
        ITfContextComposition* ctxComp = nullptr;
        if (SUCCEEDED(context_->QueryInterface(IID_PPV_ARGS(&ctxComp))) &&
            ctxComp) {
          ITfComposition* newComp = nullptr;
          if (SUCCEEDED(ctxComp->StartComposition(
                  ec, sel.range, service_->compositionSink(), &newComp)) &&
              newComp) {
            service_->setComposition(newComp);
          }
          ctxComp->Release();
        }
        sel.range->Release();
      }
    }

    if (ITfComposition* comp = service_->composition()) {
      ITfRange* compRange = nullptr;
      if (SUCCEEDED(comp->GetRange(&compRange)) && compRange) {
        compRange->SetText(ec, 0, wPreedit.c_str(),
                           static_cast<LONG>(wPreedit.size()));
        applyDisplayAttr(ec, compRange);

        ITfRange* caretRange = nullptr;
        if (SUCCEEDED(compRange->Clone(&caretRange)) && caretRange) {
          caretRange->Collapse(ec, TF_ANCHOR_START);
          const LONG caretU16 =
              utf8ByteOffsetToUtf16Index(preeditUTF8_, preeditCaretBytes_);
          if (caretU16 > 0) {
            LONG shifted = 0;
            caretRange->ShiftEnd(ec, caretU16, &shifted, nullptr);
            caretRange->Collapse(ec, TF_ANCHOR_END);
          }
          TF_SELECTION sel{};
          sel.range = caretRange;
          sel.style.ase = TF_AE_NONE;
          sel.style.fInterimChar = FALSE;
          context_->SetSelection(ec, 1, &sel);
          caretRange->Release();
        }
        compRange->Release();
      }
    }
  } else if (ITfComposition* comp = service_->composition()) {
    ITfRange* compRange = nullptr;
    if (SUCCEEDED(comp->GetRange(&compRange)) && compRange) {
      clearDisplayAttr(ec, compRange);
      compRange->SetText(ec, 0, L"", 0);
      compRange->Collapse(ec, TF_ANCHOR_START);
      TF_SELECTION sel{};
      sel.range = compRange;
      sel.style.ase = TF_AE_NONE;
      sel.style.fInterimChar = FALSE;
      context_->SetSelection(ec, 1, &sel);
      compRange->Release();
    }
    comp->EndComposition(ec);
    service_->clearCompositionPtr();
  }

  // When this edit session ran asynchronously (after TextService::applyResponse returned),
  // schedule the follow-up EndTransientCompositionSession / synthetic caret move here.
  if (!inSyncCall_) {
    if (startedTransientComp && service_->hasTransientCompositionFor(context_)) {
      auto* endSession = new (std::nothrow) EndTransientCompositionSession(
          service_, context_, deferredCaretSteps_,
          needsDeferredPreedit_ ? preeditUTF8_ : std::string(),
          needsDeferredPreedit_ ? preeditCaretBytes_ : 0);
      bool queued = false;
      if (endSession) {
        endSession->setInSyncCall(false);
        HRESULT hrEndSess = S_OK;
        const HRESULT hrEnd = context_->RequestEditSession(
            service_->clientId(), endSession, TF_ES_ASYNC | TF_ES_READWRITE, &hrEndSess);
        endSession->Release();
        queued = SUCCEEDED(hrEnd) && SUCCEEDED(hrEndSess);
      }
      if (!queued) {
        if (ITfComposition* tc = service_->detachTransientComposition(context_)) {
          tc->EndComposition(ec);
          tc->Release();
        }
        if (deferredCaretSteps_ != 0) {
          service_->scheduleSyntheticCaretMove(deferredCaretSteps_);
        }
      }
    } else if (deferredCaretSteps_ != 0) {
      service_->scheduleSyntheticCaretMove(deferredCaretSteps_);
    }
  }

  return S_OK;
}

EndTransientCompositionSession::EndTransientCompositionSession(
    TextService* service, ITfContext* context, int32_t deferredCaretSteps,
    std::string deferredPreeditUTF8, uint32_t deferredPreeditCaretBytes)
    : service_(service),
      context_(context),
      deferredCaretSteps_(deferredCaretSteps),
      deferredPreeditUTF8_(std::move(deferredPreeditUTF8)),
      deferredPreeditCaretBytes_(deferredPreeditCaretBytes) {
  dllAddRef();
  if (service_) service_->AddRef();
  if (context_) context_->AddRef();
}

EndTransientCompositionSession::~EndTransientCompositionSession() {
  if (context_) context_->Release();
  if (service_) service_->Release();
  dllRelease();
}

IFACEMETHODIMP EndTransientCompositionSession::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfEditSession)) {
    *ppvObj = static_cast<ITfEditSession*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) EndTransientCompositionSession::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) EndTransientCompositionSession::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) delete this;
  return static_cast<ULONG>(next);
}

IFACEMETHODIMP EndTransientCompositionSession::DoEditSession(TfEditCookie ec) {
  if (!service_ || !context_) return E_FAIL;
  didRun_ = true;

  if (ITfComposition* tc = service_->detachTransientComposition(context_)) {
    tc->EndComposition(ec);
    tc->Release();
  }

  if (!inSyncCall_) {
    if (deferredCaretSteps_ != 0) {
      service_->scheduleSyntheticCaretMove(deferredCaretSteps_);
    }
    if (!deferredPreeditUTF8_.empty()) {
      auto* preeditSession = new (std::nothrow) ApplyResponseSession(
          service_, context_, std::string(), 0, deferredPreeditUTF8_,
          deferredPreeditCaretBytes_);
      if (preeditSession) {
        preeditSession->setInSyncCall(false);
        HRESULT hrPreSess = S_OK;
        context_->RequestEditSession(service_->clientId(), preeditSession,
                                     TF_ES_ASYNC | TF_ES_READWRITE, &hrPreSess);
        preeditSession->Release();
      }
    }
  }

  return S_OK;
}

}  // namespace zg::tsf
