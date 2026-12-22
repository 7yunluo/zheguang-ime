// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面端自定义快捷键解析与匹配（Linux / Windows 共用，纯 C++ 无平台依赖）。
#ifndef ZG_CORE_SHORTCUT_H_
#define ZG_CORE_SHORTCUT_H_

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace zg {

struct KeyShortcut {
  bool ctrl = false;
  bool alt = false;
  bool shift = false;
  bool super = false;
  std::string key;

  bool empty() const { return key.empty(); }
  bool operator==(const KeyShortcut &other) const = default;
};

/**
 * 解析快捷键配置串（如 "Ctrl+Shift+T"、"Ctrl+Alt+F"）。
 * 空串、"none" 或非法组合（缺少 Ctrl/Alt/Super 修饰键，或缺少主键）返回 std::nullopt。
 */
std::optional<KeyShortcut> parseShortcut(const std::string &raw);

/** 格式化为规范串（Ctrl+Alt+Shift+Super+Key）；空快捷键返回 "none"。 */
std::string formatShortcut(const KeyShortcut &shortcut);

/** 规范化快捷键配置串；关闭或非法值统一归为 "none"。 */
std::string normalizeShortcut(const std::string &raw);

/** 规范化删除候选词快捷键（兼容 ctrl_delete/ctrl_digits/both，也支持自定义组合键）。 */
std::string normalizeDeleteCandidateShortcut(const std::string &raw);

/** 规范化中英切换快捷键（支持 Shift/Shift_L/Shift_R/Ctrl/Ctrl_L/Ctrl_R、自定义组合键、none）。 */
std::string normalizeAsciiModeShortcut(const std::string &raw);

/** 规范化长按语音按键（支持 Alt_R/Alt_L/Ctrl_R/Ctrl_L/Shift_R/Shift_L、F1-F12、CapsLock/Insert/Pause、Space/Grave 等单键或 none）。 */
std::string normalizeVoiceHoldKey(const std::string &raw);

/** 是否为修饰键类长按语音按键（Alt/Ctrl/Shift 左/右）。 */
bool isVoiceHoldModifierKey(const std::string &spec);

/** 将规范化的长按语音按键映射到 Win32 Virtual-Key 码；关闭或不支持返回 0。 */
uint16_t voiceHoldKeyToWinVk(const std::string &spec);

/** 是否为单按修饰键预设（Shift / Shift_L / Shift_R / Ctrl / Ctrl_L / Ctrl_R）。 */
bool isSoloModifierShortcut(const std::string &spec);

/** 单按修饰键抬起是否匹配中英切换快捷键（X11 / fcitx5 keysym）。 */
bool matchesSoloModifierTapX11(const std::string &spec, uint32_t x11Sym);

/** 单按修饰键抬起是否匹配中英切换快捷键（Win32 Virtual-Key 码）。 */
bool matchesSoloModifierTapWinVk(const std::string &spec, uint16_t vkCode);

/** 单按修饰键抬起是否匹配中英切换快捷键（macOS Carbon virtual keyCode）。 */
bool matchesSoloModifierTapMacKeyCode(const std::string &spec, uint16_t keyCode);

/** X11 / fcitx5 keysym 映射到规范主键名；不支持的键返回空串。 */
std::string keyNameFromX11Sym(uint32_t sym);

/** Win32 Virtual-Key 码映射到规范主键名；不支持的键返回空串。 */
std::string keyNameFromWinVk(uint16_t vk);

/** macOS Carbon virtual keyCode 映射到规范主键名；不支持的键返回空串。 */
std::string keyNameFromMacKeyCode(uint16_t keyCode);

/** 按 X11 / fcitx5 按键状态匹配快捷键配置串。 */
bool matchesShortcutX11(const std::string &spec, bool ctrl, bool alt,
                        bool shift, bool super, uint32_t x11Sym);

/** 按 Win32 修饰状态与 Virtual-Key 码匹配快捷键配置串。 */
bool matchesShortcutWinVk(const std::string &spec, bool ctrl, bool alt,
                          bool shift, bool super, uint16_t vkCode);

/** 按 macOS 修饰状态与 Carbon virtual keyCode 匹配快捷键配置串。 */
bool matchesShortcutMacKeyCode(const std::string &spec, bool ctrl, bool alt,
                               bool shift, bool super, uint16_t keyCode);

/** 解析单条翻页快捷键（支持单独非输入键、Shift+导航键/Tab 或带 Ctrl/Alt/Super 的组合）。 */
std::optional<KeyShortcut> parsePagingShortcut(const std::string &raw);

/** 格式化单条翻页快捷键；不合法则返回 "none"。 */
std::string formatPagingShortcut(const KeyShortcut &shortcut);

/** 解析逗号分隔的翻页快捷键列表（去重保序）；空或 "none" 返回空列表。 */
std::vector<std::string> parsePagingShortcutList(const std::string &raw);

/** 规范化逗号分隔的翻页快捷键列表；为空时返回 "none"。 */
std::string normalizePagingShortcutList(const std::string &raw);

/** 按 X11 / fcitx5 按键状态匹配翻页快捷键列表。 */
bool matchesPagingShortcutListX11(const std::string &specList, bool ctrl,
                                  bool alt, bool shift, bool super,
                                  uint32_t x11Sym);

/** 按 Win32 修饰状态与 Virtual-Key 码匹配翻页快捷键列表。 */
bool matchesPagingShortcutListWinVk(const std::string &specList, bool ctrl,
                                    bool alt, bool shift, bool super,
                                    uint16_t vkCode);

/** 按 macOS 修饰状态与 Carbon virtual keyCode 匹配翻页快捷键列表。 */
bool matchesPagingShortcutListMacKeyCode(const std::string &specList, bool ctrl,
                                         bool alt, bool shift, bool super,
                                         uint16_t keyCode);

}  // namespace zg

#endif  // ZG_CORE_SHORTCUT_H_
