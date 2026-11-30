// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 自定义快捷键解析、规范化、跨平台匹配与 Settings 持久化测试。
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <string>

#include "core/paths.h"
#include "core/settings.h"
#include "core/shortcut.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

void setEnvVar(const char *name, const std::string &value) {
#ifdef _WIN32
  _putenv_s(name, value.c_str());
#else
  setenv(name, value.c_str(), 1);
#endif
}

void unsetEnvVar(const char *name) {
#ifdef _WIN32
  _putenv_s(name, "");
#else
  unsetenv(name);
#endif
}

struct ScopedEnv {
  const char *name;
  bool hadPrev = false;
  std::string prev;
  ScopedEnv(const char *envName, const std::string &value) : name(envName) {
    if (const char *cur = std::getenv(name)) {
      hadPrev = true;
      prev = cur;
    }
    setEnvVar(name, value);
  }
  ~ScopedEnv() {
    if (hadPrev) {
      setEnvVar(name, prev);
    } else {
      unsetEnvVar(name);
    }
  }
};

}  // namespace

int main() {
  // 1. 默认值：简繁切换快捷键默认关闭，绝不拦截 Ctrl+Shift+F
  {
    zg::Settings defaults;
    check("Settings 默认 traditionalShortcut 为 none",
          defaults.traditionalShortcut == "none");
    check("默认 none 不匹配 Ctrl+Shift+F (X11)",
          !zg::matchesShortcutX11(defaults.traditionalShortcut, true, false,
                                  true, false, 'F'));
    check("默认 none 不匹配 Ctrl+Shift+f (X11)",
          !zg::matchesShortcutX11(defaults.traditionalShortcut, true, false,
                                  true, false, 'f'));
    check("默认 none 不匹配 Ctrl+Shift+F (Win32)",
          !zg::matchesShortcutWinVk(defaults.traditionalShortcut, true, false,
                                    true, false, 'F'));
  }

  // 2. 解析与规范化
  {
    check("空串归一为 none", zg::normalizeShortcut("") == "none");
    check("none 归一为 none", zg::normalizeShortcut("NONE") == "none");
    check("off 归一为 none", zg::normalizeShortcut("off") == "none");
    check("无修饰单键被拒", zg::normalizeShortcut("F") == "none");
    check("仅 Shift 组合被拒", zg::normalizeShortcut("Shift+F") == "none");
    check("仅修饰键无主键被拒", zg::normalizeShortcut("Ctrl+Shift") == "none");
    check("重复主键被拒", zg::normalizeShortcut("Ctrl+A+B") == "none");
    check("空片段被拒", zg::normalizeShortcut("Ctrl+") == "none");

    check("大小写与修饰顺序规范化",
          zg::normalizeShortcut("shift+alt+ctrl+t") == "Ctrl+Alt+Shift+T");
    check("Win 别名规范化为 Super",
          zg::normalizeShortcut("win+f2") == "Super+F2");
    check("Control 别名规范化为 Ctrl",
          zg::normalizeShortcut("control+minus") == "Ctrl+Minus");
    check("标点字符规范化",
          zg::normalizeShortcut("ctrl+;") == "Ctrl+Semicolon");
    check("数字键规范化",
          zg::normalizeShortcut("alt+shift+3") == "Alt+Shift+3");
  }

  // 3. X11 匹配
  {
    check("Ctrl+Alt+T 匹配小写 t",
          zg::matchesShortcutX11("Ctrl+Alt+T", true, true, false, false, 't'));
    check("Ctrl+Alt+T 匹配大写 T",
          zg::matchesShortcutX11("Ctrl+Alt+T", true, true, false, false, 'T'));
    check("Ctrl+Alt+T 不匹配 Ctrl+Shift+T",
          !zg::matchesShortcutX11("Ctrl+Alt+T", true, false, true, false, 'T'));
    check("Ctrl+Alt+T 不匹配 Ctrl+Shift+F",
          !zg::matchesShortcutX11("Ctrl+Alt+T", true, false, true, false, 'F'));
    check("Ctrl+Shift+1 匹配 Shift 后的 !",
          zg::matchesShortcutX11("Ctrl+Shift+1", true, false, true, false, '!'));
    check("Ctrl+Shift+Tab 匹配 ISO_Left_Tab",
          zg::matchesShortcutX11("Ctrl+Shift+Tab", true, false, true, false, 0xFE20u));
    check("Alt+F4 匹配 XK_F4",
          zg::matchesShortcutX11("Alt+F4", false, true, false, false, 0xFFC1u));
  }

  // 4. Win32 VK 匹配
  {
    check("Ctrl+Alt+T 匹配 Win32 'T'",
          zg::matchesShortcutWinVk("Ctrl+Alt+T", true, true, false, false, 'T'));
    check("Ctrl+Alt+T 不匹配 Win32 Ctrl+Shift+F",
          !zg::matchesShortcutWinVk("Ctrl+Alt+T", true, false, true, false, 'F'));
    check("Ctrl+Shift+F2 匹配 VK_F2",
          zg::matchesShortcutWinVk("Ctrl+Shift+F2", true, false, true, false, 0x71u));
    check("Ctrl+Minus 匹配 VK_OEM_MINUS",
          zg::matchesShortcutWinVk("Ctrl+Minus", true, false, false, false, 0xBDu));
    check("用户主动配置 Ctrl+Shift+F 时可以匹配",
          zg::matchesShortcutWinVk("Ctrl+Shift+F", true, false, true, false, 'F'));
  }

  // 5. Settings 保存与读取往返
  {
    std::error_code ec;
    const auto tmpDir =
        std::filesystem::temp_directory_path(ec) / "zg_test_shortcut_home";
    std::filesystem::remove_all(tmpDir, ec);
    std::filesystem::create_directories(tmpDir, ec);
    {
      const std::string tmpUtf8 = zg::pathToUtf8(tmpDir);
      ScopedEnv guardHome("ZHEGUANG_HOME", tmpUtf8);
      ScopedEnv guardXdg("XDG_CONFIG_HOME", tmpUtf8);

      zg::Settings s;
      s.traditionalShortcut = "alt+ctrl+t";
      check("保存带自定义快捷键的配置", s.save());

      zg::Settings loaded = zg::Settings::load();
      check("读取后规范化为 Ctrl+Alt+T",
            loaded.traditionalShortcut == "Ctrl+Alt+T");

      loaded.traditionalShortcut = "Shift+T";  // 非法（缺少 Ctrl/Alt/Super）
      check("保存非法快捷键后回落 none", loaded.save());
      zg::Settings reloaded = zg::Settings::load();
      check("非法配置回落 none", reloaded.traditionalShortcut == "none");
    }

    std::filesystem::remove_all(tmpDir, ec);
  }

  // 6. 中英切换快捷键：默认 Shift、单按修饰键（含左右区分）、自定义组合键、none 与 Settings 往返
  {
    zg::Settings defaults;
    check("Settings 默认 asciiModeShortcut 为 Shift",
          defaults.asciiModeShortcut == "Shift");

    check("Shift 规范化", zg::normalizeAsciiModeShortcut("shift") == "Shift");
    check("Shift_L 别名规范化",
          zg::normalizeAsciiModeShortcut("lshift") == "Shift_L");
    check("Shift_R 规范化",
          zg::normalizeAsciiModeShortcut("Shift_R") == "Shift_R");
    check("Ctrl 别名规范化",
          zg::normalizeAsciiModeShortcut("control") == "Ctrl");
    check("Ctrl_L 别名规范化",
          zg::normalizeAsciiModeShortcut("left_ctrl") == "Ctrl_L");
    check("Ctrl_R 别名规范化",
          zg::normalizeAsciiModeShortcut("rctrl") == "Ctrl_R");
    check("自定义组合键规范化",
          zg::normalizeAsciiModeShortcut("ctrl+space") == "Ctrl+Space");
    check("非法单Shift组合归为 none",
          zg::normalizeAsciiModeShortcut("Shift+A") == "none");
    check("关闭关键字归为 none",
          zg::normalizeAsciiModeShortcut("off") == "none");
    check("空串归为 none", zg::normalizeAsciiModeShortcut("") == "none");

    check("Shift_L 是单按修饰键", zg::isSoloModifierShortcut("Shift_L"));
    check("Ctrl+Space 不是单按修饰键",
          !zg::isSoloModifierShortcut("Ctrl+Space"));

    // X11 单按修饰键匹配
    check("X11 Shift 匹配左/右 Shift",
          zg::matchesSoloModifierTapX11("Shift", 0xFFE1u) &&
              zg::matchesSoloModifierTapX11("Shift", 0xFFE2u));
    check("X11 Shift_L 只匹配左 Shift",
          zg::matchesSoloModifierTapX11("Shift_L", 0xFFE1u) &&
              !zg::matchesSoloModifierTapX11("Shift_L", 0xFFE2u));
    check("X11 Shift_R 只匹配右 Shift",
          zg::matchesSoloModifierTapX11("Shift_R", 0xFFE2u) &&
              !zg::matchesSoloModifierTapX11("Shift_R", 0xFFE1u));
    check("X11 Ctrl 匹配左/右 Ctrl 不匹配 Shift",
          zg::matchesSoloModifierTapX11("Ctrl", 0xFFE3u) &&
              zg::matchesSoloModifierTapX11("Ctrl", 0xFFE4u) &&
              !zg::matchesSoloModifierTapX11("Ctrl", 0xFFE1u));
    check("X11 Ctrl_R 只匹配右 Ctrl",
          zg::matchesSoloModifierTapX11("Ctrl_R", 0xFFE4u) &&
              !zg::matchesSoloModifierTapX11("Ctrl_R", 0xFFE3u));
    check("X11 组合键与 none 不匹配单按修饰键",
          !zg::matchesSoloModifierTapX11("Ctrl+Space", 0xFFE3u) &&
              !zg::matchesSoloModifierTapX11("none", 0xFFE1u));

    // Win32 VK 单按修饰键匹配
    check("Win32 Shift 匹配通用/左/右 Shift",
          zg::matchesSoloModifierTapWinVk("Shift", 0x10u) &&
              zg::matchesSoloModifierTapWinVk("Shift", 0xA0u) &&
              zg::matchesSoloModifierTapWinVk("Shift", 0xA1u));
    check("Win32 Shift_L 只匹配 VK_LSHIFT",
          zg::matchesSoloModifierTapWinVk("Shift_L", 0xA0u) &&
              !zg::matchesSoloModifierTapWinVk("Shift_L", 0xA1u));
    check("Win32 Ctrl 匹配通用/左/右 Ctrl 不匹配 Shift",
          zg::matchesSoloModifierTapWinVk("Ctrl", 0x11u) &&
              zg::matchesSoloModifierTapWinVk("Ctrl", 0xA2u) &&
              zg::matchesSoloModifierTapWinVk("Ctrl", 0xA3u) &&
              !zg::matchesSoloModifierTapWinVk("Ctrl", 0x10u));
    check("Win32 Ctrl_L 只匹配 VK_LCONTROL",
          zg::matchesSoloModifierTapWinVk("Ctrl_L", 0xA2u) &&
              !zg::matchesSoloModifierTapWinVk("Ctrl_L", 0xA3u));
    check("Win32 组合键与 none 不匹配单按修饰键",
          !zg::matchesSoloModifierTapWinVk("Ctrl+Space", 0x11u) &&
              !zg::matchesSoloModifierTapWinVk("none", 0x10u));

    // Settings 往返
    std::error_code ec;
    const auto tmpDir =
        std::filesystem::temp_directory_path(ec) / "zg_test_ascii_shortcut_home";
    std::filesystem::remove_all(tmpDir, ec);
    std::filesystem::create_directories(tmpDir, ec);
    {
      const std::string tmpUtf8 = zg::pathToUtf8(tmpDir);
      ScopedEnv guardHome("ZHEGUANG_HOME", tmpUtf8);
      ScopedEnv guardXdg("XDG_CONFIG_HOME", tmpUtf8);

      for (const char *raw : {"Shift_R", "lctrl", "ctrl+space", "none"}) {
        const std::string val(raw);
        zg::Settings s;
        s.asciiModeShortcut = val;
        check("保存 ascii_mode_shortcut=" + val, s.save());
        zg::Settings loaded = zg::Settings::load();
        check("读取 ascii_mode_shortcut=" + val,
              loaded.asciiModeShortcut == zg::normalizeAsciiModeShortcut(val));
      }
    }
    std::filesystem::remove_all(tmpDir, ec);
  }

  // 7. Shift+Space、删除候选词快捷键规范化、半/全角快捷键 full_shape_shortcut
  {
    zg::Settings defaults;
    check("Settings 默认 deleteCandidateShortcut 为 Ctrl+Delete",
          defaults.deleteCandidateShortcut == "Ctrl+Delete");
    check("Settings 默认 fullShapeShortcut 为 none",
          defaults.fullShapeShortcut == "none");

    check("Shift+Space 允许解析与规范化",
          zg::normalizeShortcut("shift+space") == "Shift+Space");
    check("Shift+Space 匹配 X11 Space",
          zg::matchesShortcutX11("Shift+Space", false, false, true, false,
                                 0x0020u));
    check("Shift+Space 匹配 Win32 VK_SPACE",
          zg::matchesShortcutWinVk("Shift+Space", false, false, true, false,
                                   0x20u));

    check("ctrl_delete 兼容归为 Ctrl+Delete",
          zg::normalizeDeleteCandidateShortcut("ctrl_delete") == "Ctrl+Delete");
    check("ctrl_digits 保持兼容值",
          zg::normalizeDeleteCandidateShortcut("ctrl_digits") == "ctrl_digits");
    check("both 保持兼容值",
          zg::normalizeDeleteCandidateShortcut("both") == "both");
    check("自定义删词快捷键规范化",
          zg::normalizeDeleteCandidateShortcut("ctrl+alt+d") == "Ctrl+Alt+D");
    check("删词快捷键 off 归为 none",
          zg::normalizeDeleteCandidateShortcut("off") == "none");

    std::error_code ec;
    const auto tmpDir =
        std::filesystem::temp_directory_path(ec) / "zg_test_fullshape_sc_home";
    std::filesystem::remove_all(tmpDir, ec);
    std::filesystem::create_directories(tmpDir, ec);
    {
      const std::string tmpUtf8 = zg::pathToUtf8(tmpDir);
      ScopedEnv guardHome("ZHEGUANG_HOME", tmpUtf8);
      ScopedEnv guardXdg("XDG_CONFIG_HOME", tmpUtf8);

      zg::Settings s;
      s.deleteCandidateShortcut = "ctrl+alt+d";
      s.fullShapeShortcut = "shift+space";
      check("保存 full_shape_shortcut 与自定义删词快捷键", s.save());
      zg::Settings loaded = zg::Settings::load();
      check("读取 deleteCandidateShortcut=Ctrl+Alt+D",
            loaded.deleteCandidateShortcut == "Ctrl+Alt+D");
      check("读取 fullShapeShortcut=Shift+Space",
            loaded.fullShapeShortcut == "Shift+Space");
    }
    std::filesystem::remove_all(tmpDir, ec);
  }

  // 8. macOS Carbon virtual keycode 与 cmd/opt 别名
  {
    check("cmd+opt+t 规范化为 Alt+Super+T",
          zg::normalizeShortcut("cmd+opt+t") == "Alt+Super+T");
    check("command+option+space 规范化为 Alt+Super+Space",
          zg::normalizeShortcut("command+option+space") == "Alt+Super+Space");

    check("Mac keyCode 0x11 -> T", zg::keyNameFromMacKeyCode(0x11u) == "T");
    check("Mac keyCode 0x31 -> Space", zg::keyNameFromMacKeyCode(0x31u) == "Space");
    check("Mac keyCode 0x33 -> Backspace",
          zg::keyNameFromMacKeyCode(0x33u) == "Backspace");
    check("Mac keyCode 0x75 -> Delete",
          zg::keyNameFromMacKeyCode(0x75u) == "Delete");
    check("Mac keyCode 0x78 -> F2", zg::keyNameFromMacKeyCode(0x78u) == "F2");

    check("Mac Ctrl+Alt+T 匹配",
          zg::matchesShortcutMacKeyCode("Ctrl+Alt+T", true, true, false, false,
                                        0x11u));
    check("Mac Shift+Space 匹配",
          zg::matchesShortcutMacKeyCode("Shift+Space", false, false, true,
                                        false, 0x31u));
    check("Mac Ctrl+Delete 匹配 ForwardDelete",
          zg::matchesShortcutMacKeyCode("Ctrl+Delete", true, false, false,
                                        false, 0x75u));
    check("Mac Shift 匹配左右 Shift",
          zg::matchesSoloModifierTapMacKeyCode("Shift", 0x38u) &&
              zg::matchesSoloModifierTapMacKeyCode("Shift", 0x3Cu));
    check("Mac Shift_R 只匹配右 Shift",
          zg::matchesSoloModifierTapMacKeyCode("Shift_R", 0x3Cu) &&
              !zg::matchesSoloModifierTapMacKeyCode("Shift_R", 0x38u));
    check("Mac Ctrl_L 只匹配左 Ctrl",
          zg::matchesSoloModifierTapMacKeyCode("Ctrl_L", 0x3Bu) &&
              !zg::matchesSoloModifierTapMacKeyCode("Ctrl_L", 0x3Eu));
  }

  // 9. 中/英文标点切换快捷键 & 多组候选翻页快捷键
  {
    zg::Settings defaults;
    check("Settings 默认 chinesePunctShortcut 为 Ctrl+Period",
          defaults.chinesePunctShortcut == "Ctrl+Period");
    check("Settings 默认 pagePrevShortcuts 为 Minus",
          defaults.pagePrevShortcuts == "Minus");
    check("Settings 默认 pageNextShortcuts 为 Equal",
          defaults.pageNextShortcuts == "Equal");

    check("Ctrl+. 规范化为 Ctrl+Period",
          zg::normalizeShortcut("ctrl+.") == "Ctrl+Period");
    check("Ctrl+Period 匹配 X11 '.'",
          zg::matchesShortcutX11("Ctrl+Period", true, false, false, false, '.'));
    check("Ctrl+Period 匹配 Win32 VK_OEM_PERIOD",
          zg::matchesShortcutWinVk("Ctrl+Period", true, false, false, false,
                                   0xBEu));
    check("Ctrl+Period 匹配 Mac kVK_ANSI_Period (0x2F)",
          zg::matchesShortcutMacKeyCode("Ctrl+Period", true, false, false,
                                        false, 0x2Fu));

    check("多组翻页列表去重与别名规范化",
          zg::normalizePagingShortcutList("-, comma, pgup, minus, Shift+Tab, Ctrl+p") ==
              "Minus,Comma,PageUp,Shift+Tab,Ctrl+P");
    check("翻页列表拒收无修饰字母和空格",
          zg::normalizePagingShortcutList("a, Space, Shift+A, BracketLeft") ==
              "BracketLeft");
    check("翻页列表清空返回 none",
          zg::normalizePagingShortcutList("") == "none" &&
              zg::normalizePagingShortcutList("none") == "none");

    const std::string prevList = "Minus,Comma,PageUp,Up,Shift+Tab";
    const std::string nextList = "Equal,Period,PageDown,Down,Tab";
    check("X11 匹配多种翻页键（- / , / PgUp / Up / Shift+Tab / Tab）",
          zg::matchesPagingShortcutListX11(prevList, false, false, false, false, '-') &&
              zg::matchesPagingShortcutListX11(prevList, false, false, false, false, ',') &&
              zg::matchesPagingShortcutListX11(prevList, false, false, false, false, 0xFF55u) &&
              zg::matchesPagingShortcutListX11(prevList, false, false, false, false, 0xFF52u) &&
              zg::matchesPagingShortcutListX11(prevList, false, false, true, false, 0xFE20u) &&
              !zg::matchesPagingShortcutListX11(prevList, false, false, true, false, '<') &&
              zg::matchesPagingShortcutListX11(nextList, false, false, false, false, '=') &&
              zg::matchesPagingShortcutListX11(nextList, false, false, false, false, 0xFF09u));

    check("Win32 匹配多种翻页键（VK_OEM_MINUS/PLUS/COMMA/PRIOR/DOWN）",
          zg::matchesPagingShortcutListWinVk(prevList, false, false, false, false, 0xBDu) &&
              zg::matchesPagingShortcutListWinVk(prevList, false, false, false, false, 0xBCu) &&
              zg::matchesPagingShortcutListWinVk(prevList, false, false, false, false, 0x21u) &&
              zg::matchesPagingShortcutListWinVk(nextList, false, false, false, false, 0xBBu) &&
              zg::matchesPagingShortcutListWinVk(nextList, false, false, false, false, 0x28u));

    check("Mac 匹配多种翻页键（0x1B/0x18/0x2B/0x74/0x79/Shift+Tab）",
          zg::matchesPagingShortcutListMacKeyCode(prevList, false, false, false, false, 0x1Bu) &&
              zg::matchesPagingShortcutListMacKeyCode(prevList, false, false, false, false, 0x2Bu) &&
              zg::matchesPagingShortcutListMacKeyCode(prevList, false, false, false, false, 0x74u) &&
              zg::matchesPagingShortcutListMacKeyCode(prevList, false, false, true, false, 0x30u) &&
              zg::matchesPagingShortcutListMacKeyCode(nextList, false, false, false, false, 0x18u) &&
              zg::matchesPagingShortcutListMacKeyCode(nextList, false, false, false, false, 0x79u));

    std::error_code ec;
    const auto tmpDir =
        std::filesystem::temp_directory_path(ec) / "zg_test_paging_punct_home";
    std::filesystem::remove_all(tmpDir, ec);
    std::filesystem::create_directories(tmpDir, ec);
    {
      const std::string tmpUtf8 = zg::pathToUtf8(tmpDir);
      ScopedEnv guardHome("ZHEGUANG_HOME", tmpUtf8);
      ScopedEnv guardXdg("XDG_CONFIG_HOME", tmpUtf8);

      zg::Settings s;
      s.chinesePunctShortcut = "ctrl+period";
      s.pagePrevShortcuts = "minus, pgup, [, Shift+Tab";
      s.pageNextShortcuts = "equal, pgdn, ], Tab";
      check("保存标点切换与多组翻页快捷键", s.save());
      zg::Settings loaded = zg::Settings::load();
      check("读取 chinesePunctShortcut=Ctrl+Period",
            loaded.chinesePunctShortcut == "Ctrl+Period");
      check("读取 pagePrevShortcuts 列表",
            loaded.pagePrevShortcuts == "Minus,PageUp,BracketLeft,Shift+Tab");
      check("读取 pageNextShortcuts 列表",
            loaded.pageNextShortcuts == "Equal,PageDown,BracketRight,Tab");
    }
    std::filesystem::remove_all(tmpDir, ec);
  }

  if (failures == 0) {
    std::puts("OK: shortcut parse/match/settings tests passed");
  }
  return failures == 0 ? 0 : 1;
}
