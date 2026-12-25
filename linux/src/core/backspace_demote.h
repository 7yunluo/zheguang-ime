// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 退格后临时把上次选过的首位候选词往后挪 1 位。
#ifndef ZG_CORE_BACKSPACE_DEMOTE_H_
#define ZG_CORE_BACKSPACE_DEMOTE_H_

#include <cstddef>
#include <optional>
#include <string>
#include <vector>

#include "core/types.h"

namespace zg {

/** 连续退格重选同一组词时最多顺延几条，避免无上限累积。 */
constexpr size_t kMaxDemoteChain = 5;

/**
 * 当首位候选命中 demoted 时，把它（连同紧跟其后的表情候选）往后挪 1 位，
 * 让第一条不在 demoted 里的候选顶到首位；其余候选顺序不变。
 *
 * applied 非空时写入本轮是否真的触发了调位。
 */
Candidates demoteCandidates(Candidates items,
                            const std::vector<std::string> &demoted,
                            bool *applied = nullptr);

/**
 * 单次输入会话里「上屏首位词 → 退格删除 → 重打临时后移」的状态机。
 *
 * 只驻留内存，不写盘、不改词频；下一次正常上屏、切换输入模式或离开输入框即清空。
 */
class BackspaceDemoteTracker {
 public:
  struct ReplacedCommitInfo {
    std::string word;
    std::string code;
    std::string context;
  };

  /** 上一次以首位上屏了一个候选词；trailing 是同一动作里紧跟在后面的标点或空格。 */
  void onTopCommit(const std::string &word,
                   const std::string &trailing = std::string());

  /** 带编码与上文元数据的首位上屏记录，便于退格重选时写入 ContextualRegret。 */
  void onTopCommitWithMeta(const std::string &word,
                           const std::string &code,
                           const std::string &context,
                           const std::string &trailing = std::string());

  /** 取走并清空最近一次被整词退格掉的首位提交（用于 1-shot 纠偏配对）。 */
  std::optional<ReplacedCommitInfo> takeLastReplaced();

  /** 查看最近一次被整词退格掉的首位提交。 */
  const std::optional<ReplacedCommitInfo> &lastReplaced() const {
    return lastReplaced_;
  }

  /** 同一动作里紧跟在首位词后面自动补上的尾巴（如标点顺带落屏）。 */
  void appendTrailing(const std::string &text);

  /** 非首位候选上屏、原文上屏或直接插字：本轮重打已结束，清空全部临时状态。 */
  void onNonTopCommit();

  /** 开始或继续新的组字输入：不再等退格刚上屏的词，但保留已经触发的临时后移给本轮重打用。 */
  void onComposingInput();

  /** 只放下对刚上屏词的退格监听，不动已经触发的临时后移。 */
  void clearPending();

  /**
   * 编辑器里刚删掉了一段确切文字。
   *
   * @return 是否命中了刚上屏首位词本身（只删掉尾巴或删到别处返回 false）
   */
  bool onBackspaceDeleted(const std::string &deletedText);

  /**
   * 无周围文本时按字符（UTF-8 码点）数从末尾往回扣。
   *
   * @return 是否扣到了刚上屏首位词本身
   */
  bool onBackspaceChars(size_t count = 1);

  /** 整词删除（如 Ctrl+Backspace）：直接把刚上屏的首位词整条视作已退掉。 */
  bool onBackspaceWholeWord();

  /** 记录最近一轮候选装配是否真的触发了后移，用于连续选错新首位时顺延。 */
  void setApplied(bool applied);

  /** 当前生效中的临时后移词表。 */
  const std::vector<std::string> &activeDemoted() const { return demoted_; }

  /** 清空全部状态（切模式、换输入框、失焦、手动挪光标时调）。 */
  void reset();

 private:
  struct Pending {
    std::string word;
    std::string code;
    std::string context;
    std::string remaining;
    std::string trailing;
    std::string deleted;
    std::vector<std::string> priorDemoted;
  };

  void activateFrom(Pending &current);

  std::optional<Pending> pending_;
  std::optional<ReplacedCommitInfo> lastReplaced_;
  std::vector<std::string> demoted_;
  bool appliedInComposition_ = false;
};

}  // namespace zg

#endif  // ZG_CORE_BACKSPACE_DEMOTE_H_
