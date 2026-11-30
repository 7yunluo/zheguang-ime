// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Caret rectangle query and mouse-fallback stabilization for macOS IMK clients.

#ifndef ZG_MACOS_IMK_MAC_CARET_RECT_H_
#define ZG_MACOS_IMK_MAC_CARET_RECT_H_

#import <Cocoa/Cocoa.h>

namespace zg::macos {

bool isValidCocoaCaretRect(NSRect rect);
NSRect normalizeCocoaCaretRect(NSRect rect);
NSRect queryClientCocoaCaretRect(id client);
NSRect resolveCocoaCaretRect(id client,
                             NSPoint fallbackMousePt,
                             bool& hasValidCaret,
                             NSRect& lastValidCocoaRect);

}  // namespace zg::macos

#endif  // ZG_MACOS_IMK_MAC_CARET_RECT_H_
