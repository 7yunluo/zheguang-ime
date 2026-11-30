// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#import <Cocoa/Cocoa.h>

#include <cmath>
#include <cstdio>
#include <stdexcept>
#include <vector>

#include "imk/mac_caret_rect.h"

#define ZG_CHECK(expr)                                                     \
  do {                                                                     \
    if (!(expr)) {                                                         \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      throw std::runtime_error(#expr);                                     \
    }                                                                      \
  } while (0)

@interface MockCaretClient : NSObject
@property(nonatomic) NSRange selectedRange;
@property(nonatomic) NSRange markedRange;
@property(nonatomic) NSRect attrRect;
@property(nonatomic) NSRect firstRect;
@property(nonatomic) BOOL failAttrWhenMarked;
@property(nonatomic) BOOL supportsAttr;
@property(nonatomic) BOOL supportsFirstRect;
@property(nonatomic, readonly) std::vector<NSUInteger>& queriedAttrIndices;
@property(nonatomic, readonly) std::vector<NSRange>& queriedFirstRanges;
@end

@implementation MockCaretClient {
  std::vector<NSUInteger> _queriedAttrIndices;
  std::vector<NSRange> _queriedFirstRanges;
}

- (instancetype)init {
  self = [super init];
  if (self) {
    _selectedRange = NSMakeRange(0, 0);
    _markedRange = NSMakeRange(NSNotFound, 0);
    _attrRect = NSZeroRect;
    _firstRect = NSZeroRect;
    _supportsAttr = YES;
    _supportsFirstRect = YES;
  }
  return self;
}

- (std::vector<NSUInteger>&)queriedAttrIndices {
  return _queriedAttrIndices;
}

- (std::vector<NSRange>&)queriedFirstRanges {
  return _queriedFirstRanges;
}

- (BOOL)respondsToSelector:(SEL)aSelector {
  if (aSelector == @selector(attributesForCharacterIndex:lineHeightRectangle:)) {
    return _supportsAttr;
  }
  if (aSelector == @selector(firstRectForCharacterRange:actualRange:)) {
    return _supportsFirstRect;
  }
  return [super respondsToSelector:aSelector];
}

- (NSDictionary*)attributesForCharacterIndex:(NSUInteger)index
                         lineHeightRectangle:(NSRect*)lineRect {
  _queriedAttrIndices.push_back(index);
  if (lineRect) {
    if ((_failAttrWhenMarked && _markedRange.location != NSNotFound && _markedRange.length > 0) ||
        index > 0) {
      *lineRect = NSZeroRect;
    } else {
      *lineRect = _attrRect;
    }
  }
  return @{};
}

- (NSRect)firstRectForCharacterRange:(NSRange)aRange actualRange:(NSRangePointer)actualRange {
  _queriedFirstRanges.push_back(aRange);
  if (actualRange) {
    *actualRange = aRange;
  }
  return _firstRect;
}

@end

namespace {

bool rectNear(NSRect a, NSRect b) {
  return std::fabs(a.origin.x - b.origin.x) < 1e-4 &&
         std::fabs(a.origin.y - b.origin.y) < 1e-4 &&
         std::fabs(a.size.width - b.size.width) < 1e-4 &&
         std::fabs(a.size.height - b.size.height) < 1e-4;
}

void testAlwaysQueriesIndexZeroInInlineSession() {
  MockCaretClient* client = [[MockCaretClient alloc] init];
  client.selectedRange = NSMakeRange(42, 0);
  client.markedRange = NSMakeRange(42, 1);
  client.attrRect = NSMakeRect(320.0, 540.0, 1.0, 20.0);

  bool hasValid = false;
  NSRect lastValid = NSZeroRect;
  const NSRect out = zg::macos::resolveCocoaCaretRect(
      client, NSMakePoint(900.0, 100.0), hasValid, lastValid);

  ZG_CHECK(hasValid);
  ZG_CHECK(!client.queriedAttrIndices.empty());
  ZG_CHECK(client.queriedAttrIndices.back() == 0u);
  ZG_CHECK(rectNear(out, NSMakeRect(320.0, 540.0, 1.0, 20.0)));
}

void testKey1ThenKey2ZeroRectKeepsCaretInsteadOfJumpingToMouse() {
  MockCaretClient* client = [[MockCaretClient alloc] init];
  client.selectedRange = NSMakeRange(15, 0);
  client.markedRange = NSMakeRange(NSNotFound, 0);
  client.attrRect = NSMakeRect(240.0, 620.0, 0.0, 18.0);
  client.firstRect = NSZeroRect;
  client.failAttrWhenMarked = YES;

  bool hasValid = false;
  NSRect lastValid = NSZeroRect;

  // Key 1: no marked text yet -> client returns valid caret rect.
  const NSRect key1 = zg::macos::resolveCocoaCaretRect(
      client, NSMakePoint(1200.0, 300.0), hasValid, lastValid);
  ZG_CHECK(hasValid);
  ZG_CHECK(rectNear(key1, NSMakeRect(240.0, 620.0, 2.0, 18.0)));

  // Key 2: client now has marked text and returns NSZeroRect everywhere -> must NOT jump to mouse.
  client.markedRange = NSMakeRange(15, 1);
  client.selectedRange = NSMakeRange(15, 0);
  const NSRect key2 = zg::macos::resolveCocoaCaretRect(
      client, NSMakePoint(50.0, 80.0), hasValid, lastValid);
  ZG_CHECK(hasValid);
  ZG_CHECK(rectNear(key2, NSMakeRect(240.0, 620.0, 2.0, 18.0)));
}

void testFallsBackToFirstRectForCharacterRange() {
  MockCaretClient* client = [[MockCaretClient alloc] init];
  client.selectedRange = NSMakeRange(10, 0);
  client.markedRange = NSMakeRange(8, 2);
  client.attrRect = NSMakeRect(0.0, 0.0, 0.0, 18.0);  // invalid zero-origin/zero-width rect
  client.firstRect = NSMakeRect(410.0, 480.0, 2.0, 22.0);

  bool hasValid = false;
  NSRect lastValid = NSZeroRect;
  const NSRect out = zg::macos::resolveCocoaCaretRect(
      client, NSMakePoint(1000.0, 200.0), hasValid, lastValid);

  ZG_CHECK(hasValid);
  ZG_CHECK(!client.queriedFirstRanges.empty());
  ZG_CHECK(client.queriedFirstRanges.front().location == 8u);
  ZG_CHECK(rectNear(out, NSMakeRect(410.0, 480.0, 2.0, 22.0)));
}

void testNeverValidUsesMouseFallbackUntilValidArrives() {
  MockCaretClient* client = [[MockCaretClient alloc] init];
  client.supportsAttr = NO;
  client.supportsFirstRect = NO;

  bool hasValid = false;
  NSRect lastValid = NSZeroRect;
  const NSRect fallback = zg::macos::resolveCocoaCaretRect(
      client, NSMakePoint(700.0, 350.0), hasValid, lastValid);

  ZG_CHECK(!hasValid);
  ZG_CHECK(rectNear(fallback, NSMakeRect(700.0, 350.0, 2.0, 22.0)));

  client.supportsAttr = YES;
  client.attrRect = NSMakeRect(-180.0, 500.0, 2.0, 19.0);  // multi-monitor negative X is valid
  const NSRect recovered = zg::macos::resolveCocoaCaretRect(
      client, NSMakePoint(999.0, 999.0), hasValid, lastValid);
  ZG_CHECK(hasValid);
  ZG_CHECK(rectNear(recovered, NSMakeRect(-180.0, 500.0, 2.0, 19.0)));
}

}  // namespace

int main() {
  @autoreleasepool {
    testAlwaysQueriesIndexZeroInInlineSession();
    testKey1ThenKey2ZeroRectKeepsCaretInsteadOfJumpingToMouse();
    testFallsBackToFirstRectForCharacterRange();
    testNeverValidUsesMouseFallbackUntilValidArrives();
  }
  std::printf("test_mac_caret_rect: PASS\n");
  return 0;
}
