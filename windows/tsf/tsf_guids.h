// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_TSF_GUIDS_H_
#define ZG_WINDOWS_TSF_TSF_GUIDS_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

namespace zg::tsf {

// Canonical COM CLSID & TSF Profile GUIDs (must match win_e2e/config.py & installer)
// {77C8A9E0-5E1B-4D4A-9B01-770000000001}
inline constexpr CLSID CLSID_ZheGuangTextService = {
    0x77C8A9E0, 0x5E1B, 0x4D4A, {0x9B, 0x01, 0x77, 0x00, 0x00, 0x00, 0x00, 0x01}};

// {77C8A9E0-5E1B-4D4A-9B01-770000000002}
inline constexpr GUID GUID_ZheGuangProfile = {
    0x77C8A9E0, 0x5E1B, 0x4D4A, {0x9B, 0x01, 0x77, 0x00, 0x00, 0x00, 0x00, 0x02}};

// {77C8A9E0-5E1B-4D4A-9B01-770000000003}
inline constexpr GUID GUID_ZheGuangDisplayAttrInput = {
    0x77C8A9E0, 0x5E1B, 0x4D4A, {0x9B, 0x01, 0x77, 0x00, 0x00, 0x00, 0x00, 0x03}};

// {77C8A9E0-5E1B-4D4A-9B01-770000000004}
inline constexpr GUID GUID_ZheGuangFunctionProvider = {
    0x77C8A9E0, 0x5E1B, 0x4D4A, {0x9B, 0x01, 0x77, 0x00, 0x00, 0x00, 0x00, 0x04}};

inline constexpr LANGID kZheGuangLangId = 0x0804;  // zh-CN
inline constexpr wchar_t kClsidString[] = L"{77C8A9E0-5E1B-4D4A-9B01-770000000001}";
inline constexpr wchar_t kProfileString[] = L"{77C8A9E0-5E1B-4D4A-9B01-770000000002}";
inline constexpr wchar_t kLayoutOrTipString[] =
    L"0804:{77C8A9E0-5E1B-4D4A-9B01-770000000001}{77C8A9E0-5E1B-4D4A-9B01-770000000002}";
inline constexpr wchar_t kServiceName[] = L"\u6662\u73d6\u8f93\u5165\u6cd5";  // 晢珖输入法

extern HINSTANCE g_hInst;
void dllAddRef();
void dllRelease();
long dllRefCount();

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_TSF_GUIDS_H_
