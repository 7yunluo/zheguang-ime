// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// IMKInputController subclass integrating ZheGuang ServerEngine with macOS apps.

#ifndef ZG_MACOS_IMK_ZHEGUANG_INPUT_CONTROLLER_H_
#define ZG_MACOS_IMK_ZHEGUANG_INPUT_CONTROLLER_H_

#import <Cocoa/Cocoa.h>
#import <InputMethodKit/InputMethodKit.h>
#include <cstdint>
#include <string>

@interface ZheGuangInputController : IMKInputController

- (void)handleServerNotifyKind:(uint32_t)kind param:(uint32_t)param;
- (void)clearMarkedTextIfNeeded;
- (void)insertClipboardText:(const std::string&)utf8;

@end

#endif  // ZG_MACOS_IMK_ZHEGUANG_INPUT_CONTROLLER_H_
