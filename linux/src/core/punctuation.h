// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 标点转换与成对标点补全：中英文标点对照与左右半边配对。
#ifndef ZG_CORE_PUNCTUATION_H_
#define ZG_CORE_PUNCTUATION_H_

#include <cstddef>
#include <cstdint>
#include <string>

#include "core/app_scene.h"

namespace zg {

/** 按输入语言转换标点：中文模式下把半角标点换成中文标点，英文模式原样返回。 */
std::string convertPunctuation(const std::string &text, bool chineseMode);
/** 这段文字整个是一个左标点时，返回该补的右标点（UTF-8 串）；否则返回空串。 */
std::string closingPunctOf(const std::string &text);
/** 这段文字整个是一个右半边标点。 */
bool isClosingPunct(const std::string &text);

/** 这颗标点键在英文或数字后是否应自动保持英文/半角（不含括号/双引号等配对符）。 */
bool isContextAsciiPunct(uint32_t sym);
/** UTF-8 文本最后一个字符是否为 ASCII 英文字母或数字（A-Z / a-z / 0-9）。 */
bool endsWithAsciiAlphaNum(const std::string &utf8);

/** 判断光标前是否处于小数、时间、版本号、网址、千分位或代码记号上下文（如 3.14 / 12:30 / v1.2 / https://）。 */
bool isStructuredAsciiPunctContext(uint32_t sym, const std::string &beforeUTF8);

/** 判断光标两侧是否恰好构成一对空的自动补全标点（如 （|）、“|”、(|)、[|]、{|}|、《|》），便于单次退格成对删除。 */
bool isEmptyAutoPair(const std::string &beforeUTF8,
                     const std::string &afterUTF8);

/** 盘古之白中英/数字自动空格规划结果（与 Android `AutoSpaceResult` 对齐）。 */
struct AutoSpacePlan {
  std::string text;
  bool leadingSpaceAdded = false;
  bool internalSpaceAdded = false;
  bool trailingSpaceAdded = false;

  bool anySpaceAdded() const {
    return leadingSpaceAdded || internalSpaceAdded || trailingSpaceAdded;
  }
};

/** 判断指定场景是否应禁用盘古之白自动空格（代码/终端/网址/邮箱/密码/纯数字表单）。 */
bool isAutoSpaceSceneDisabled(InputScene scene);

/** 判断 [leftUTF8] 末尾与 [rightUTF8] 开头之间是否需要自动补单个半角空格。 */
bool needsAutoSpaceBoundary(const std::string &leftUTF8,
                            const std::string &rightUTF8);

/**
 * 盘古之白中英/数字全功能自动空格规划（与 Android `AutoSpacing.plan` 对齐）：
 * - 在左侧 [beforeCursorUTF8] 与 [insertingUTF8] 交界处自动补空格；
 * - 在 [insertingUTF8] 内部的中英/数字交界处自动补空格（如 `写Python` → `写 Python`）；
 * - 在右侧 [insertingUTF8] 与 [afterCursorUTF8] 交界处自动补空格（句中插入如 `你好|世界` + `GitHub` → `你好 GitHub 世界`）；
 * - 自动跳过 `%`/`℃`/`℉`/`°`/`‰`/`￥`/`$` 等附着单位/符号、`第1个`/`周3`/`初2`/`高3`/`星期5`、
 *   中文日期时间（`2026年12月25日`/`3点15分`）以及网址/邮箱/版本号/路径（`https://`/`v1.2`/`a@b.com`），绝不产生双空格。
 */
AutoSpacePlan planAutoSpacing(const std::string &beforeCursorUTF8,
                              const std::string &insertingUTF8,
                              const std::string &afterCursorUTF8 = {},
                              bool enabled = true,
                              bool sceneDisabled = false);

/**
 * 盘古之白中英/数字自动加空格助手（便捷封装）：
 * - 在中文与英文/数字交界处补单个半角空格（含文本内部及可选右侧上下文）；
 * - 在代码/终端/网址/邮箱/密码/数字场景下自动关闭。
 */
std::string autoSpaceBetween(const std::string &beforeUTF8,
                             const std::string &incomingUTF8,
                             InputScene scene = InputScene::General,
                             bool enabled = true,
                             const std::string &afterUTF8 = {});

/**
 * 标点前文英数检测与退格恢复跟踪器（Linux fcitx5、Windows TSF、macOS 共用）。
 * - 前方是英文或数字时，`.` `,` `:` `;` `\` `|` `~` `?` `!` `'` 自动保持英文半角
 *   （如 `www.baidu.com`、`11.23`、`1,000`、`12:30`、`http://`、`don't`），
 *   连续输入上述标点时保持英文半角不切回中文。
 * - 非组字状态下按下退格（删除自动半角标点等）后，退格之后的标点恢复正常中文标点；
 *   继续输入字符、提交文字或重置会话后恢复智能检测。
 * - 同时记住最近一次提交/直通的 ASCII 字符，在不支持 surroundingText 的宿主中兜底。
 */
class SmartPunctTracker {
 public:
  /** 判定本次标点是否应保持英文半角（并消费退格抑制标记）。 */
  bool shouldKeepHalf(uint32_t sym, const std::string &justCommittedUTF8,
                      bool surroundingValid,
                      const std::string &surroundingBeforeUTF8);

  /**
   * 场景与语境感知版半角标点判定：
   * - 精准保留小数（3.14）、时间（12:30）、版本号（v1.2）、网址（https:// / www.）与代码环境下的半角标点；
   * - 中文散文中夹杂英文词后按句末逗号/句号/问号/感叹号时（如「我用Python，」），自动回到中文标点。
   */
  bool shouldKeepHalfWithScene(uint32_t sym,
                               const std::string &justCommittedUTF8,
                               bool surroundingValid,
                               const std::string &surroundingBeforeUTF8,
                               InputScene scene = InputScene::General);

  /** 标点上屏或跳过右括号后更新状态。 */
  void onPunctuationCommitted(const std::string &committedUTF8);

  /** 非标点文字落屏（选词、提交原文、全角字符等）后更新状态。 */
  void onTextCommitted(const std::string &committedUTF8);

  /** 组字期间输入新编码或大写原文：解除退格抑制。 */
  void onComposingInput();

  /** 非组字状态下直通给应用的按键（数字、英文模式字符、空格、导航键等）。 */
  void onPassThroughKey(uint32_t sym);

  /** 非组字状态下按下 Backspace / Ctrl+Backspace：抑制下一次自动英文标点。 */
  void onBackspace();

  /** 模式切换等仅解除退格抑制与连续半角态、保留前文兜底字符。 */
  void clearSuppression() {
    suppressedAfterBackspace_ = false;
    keepHalfChain_ = false;
  }

  /** 焦点切换、会话重置或修饰快捷键后清空全部状态。 */
  void reset();

  bool isSuppressed() const { return suppressedAfterBackspace_; }
  bool isKeepingHalfChain() const { return keepHalfChain_; }
  char lastFallbackChar() const { return lastAsciiChar_; }

 private:
  bool suppressedAfterBackspace_ = false;
  bool keepHalfChain_ = false;
  char lastAsciiChar_ = '\0';
};

/** 按一次标点键最终要上屏什么。 */
struct PunctuationResult {
  std::string text;           // 要上屏的文字（可能已成对补全）
  bool cursorInside = false;  // 成对补全时光标要落在两半之间
  size_t cursor = 0;          // cursorInside 为真时光标位置（字符数，与 fcitx 的 API 一致）
};

/** 标点键的最终输出：英文模式原样上屏、不补全；中文模式按开关转换与补全。 */
PunctuationResult punctuationOutput(const std::string &symbol, bool asciiMode,
                                    bool chinesePunct, bool autoPair);

}  // namespace zg

#endif  // ZG_CORE_PUNCTUATION_H_
