// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "imk/mac_caret_rect.h"

#import <InputMethodKit/InputMethodKit.h>

#include <cmath>

namespace zg::macos {

bool isValidCocoaCaretRect(NSRect rect) {
  if (!std::isfinite(rect.origin.x) || !std::isfinite(rect.origin.y) ||
      !std::isfinite(rect.size.width) || !std::isfinite(rect.size.height)) {
    return false;
  }
  if (rect.size.width < 0.0 || rect.size.height < 0.0) {
    return false;
  }
  if (rect.origin.x == 0.0 && rect.origin.y == 0.0 &&
      (rect.size.width == 0.0 || rect.size.height == 0.0)) {
    return false;
  }
  return true;
}

NSRect normalizeCocoaCaretRect(NSRect rect) {
  if (rect.size.width < 1.0) {
    rect.size.width = 2.0;
  }
  if (rect.size.height < 14.0) {
    rect.size.height = 20.0;
  }
  return rect;
}

NSRect queryClientCocoaCaretRect(id client) {
  if (!client) {
    return NSZeroRect;
  }

  // Per IMKInputSession.h, attributesForCharacterIndex: expects an index relative to the
  // active inline session (0 when querying the insertion point / start of marked text),
  // NOT the document-relative selectedRange.location.
  if ([client respondsToSelector:@selector(attributesForCharacterIndex:lineHeightRectangle:)]) {
    NSRect lineRect = NSZeroRect;
    @try {
      [client attributesForCharacterIndex:0 lineHeightRectangle:&lineRect];
    } @catch (NSException*) {
      lineRect = NSZeroRect;
    }
    if (isValidCocoaCaretRect(lineRect)) {
      return lineRect;
    }
  }

  if ([client respondsToSelector:@selector(firstRectForCharacterRange:actualRange:)]) {
    if ([client respondsToSelector:@selector(markedRange)]) {
      NSRange mr = NSMakeRange(NSNotFound, 0);
      @try {
        mr = [client markedRange];
      } @catch (NSException*) {
        mr = NSMakeRange(NSNotFound, 0);
      }
      if (mr.location != NSNotFound) {
        NSRect rect = NSZeroRect;
        @try {
          rect = [client firstRectForCharacterRange:NSMakeRange(mr.location, 0) actualRange:NULL];
        } @catch (NSException*) {
          rect = NSZeroRect;
        }
        if (isValidCocoaCaretRect(rect)) {
          return rect;
        }
      }
    }

    if ([client respondsToSelector:@selector(selectedRange)]) {
      NSRange sel = NSMakeRange(NSNotFound, 0);
      @try {
        sel = [client selectedRange];
      } @catch (NSException*) {
        sel = NSMakeRange(NSNotFound, 0);
      }
      if (sel.location != NSNotFound) {
        NSRect rect = NSZeroRect;
        @try {
          rect = [client firstRectForCharacterRange:NSMakeRange(sel.location, 0) actualRange:NULL];
        } @catch (NSException*) {
          rect = NSZeroRect;
        }
        if (isValidCocoaCaretRect(rect)) {
          return rect;
        }
      }
    }

    NSRect fallbackRect = NSZeroRect;
    @try {
      fallbackRect = [client firstRectForCharacterRange:NSMakeRange(0, 0) actualRange:NULL];
    } @catch (NSException*) {
      fallbackRect = NSZeroRect;
    }
    if (isValidCocoaCaretRect(fallbackRect)) {
      return fallbackRect;
    }
  }

  return NSZeroRect;
}

NSRect resolveCocoaCaretRect(id client,
                             NSPoint fallbackMousePt,
                             bool& hasValidCaret,
                             NSRect& lastValidCocoaRect) {
  const NSRect cocoaRect = queryClientCocoaCaretRect(client);
  if (isValidCocoaCaretRect(cocoaRect)) {
    lastValidCocoaRect = normalizeCocoaCaretRect(cocoaRect);
    hasValidCaret = true;
    return lastValidCocoaRect;
  }
  if (hasValidCaret) {
    return lastValidCocoaRect;
  }
  lastValidCocoaRect = NSMakeRect(fallbackMousePt.x, fallbackMousePt.y, 2.0, 22.0);
  return lastValidCocoaRect;
}

}  // namespace zg::macos
