// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_LANG_BAR_ICON_H_
#define ZG_WINDOWS_TSF_LANG_BAR_ICON_H_

#include <windows.h>

namespace zg::tsf {

// The caller owns the returned icon.
HICON createGlyphIcon(const wchar_t* glyph, int size, bool lightTaskbar);

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_LANG_BAR_ICON_H_
