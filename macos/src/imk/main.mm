// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// IMKServer entrypoint for ZheGuang.app (InputMethodKit host on macOS).

#import <Carbon/Carbon.h>
#import <Cocoa/Cocoa.h>
#import <InputMethodKit/InputMethodKit.h>

#include <csignal>
#include <cstring>

#include "engine/mac_ime_bridge.h"

int main(int argc, const char* argv[]) {
  std::signal(SIGPIPE, SIG_IGN);
  @autoreleasepool {
    if (argc > 1 && std::strcmp(argv[1], "--register") == 0) {
      NSURL* bundleUrl = NSBundle.mainBundle.bundleURL;
      if (!bundleUrl) {
        return 1;
      }
      const OSStatus status = TISRegisterInputSource((__bridge CFURLRef)bundleUrl);
      return (status == noErr) ? 0 : 1;
    }

    NSApplication* app = NSApplication.sharedApplication;
    [app setActivationPolicy:NSApplicationActivationPolicyAccessory];

    NSString* bundleId = NSBundle.mainBundle.bundleIdentifier;
    if (!bundleId || bundleId.length == 0) {
      bundleId = @"dev.yunluo.inputmethod.ZheGuang";
    }
    NSString* connName =
        [NSBundle.mainBundle objectForInfoDictionaryKey:@"InputMethodConnectionName"];
    if (!connName || connName.length == 0) {
      connName = @"ZheGuang_Connection";
    }

    IMKServer* server = [[IMKServer alloc] initWithName:connName bundleIdentifier:bundleId];
    if (!server) {
      return 1;
    }

    zg::macos::MacImeBridge::shared().ensureStarted();
    [app run];
    zg::macos::MacImeBridge::shared().shutdown();
  }
  return 0;
}
