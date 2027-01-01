// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 退格后临时把上次选过的首位候选词往后挪 1 位，并配对 1-shot 退格重选纠偏事件。
#ifndef ZG_CORE_BACKSPACE_DEMOTE_H_
#define ZG_CORE_BACKSPACE_DEMOTE_H_

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

#include "core/types.h"

namespace zg {

/** 连续退格重选同一组词时最多顺延几条，避免无上限累积。 */
constexpr size_t kMaxDemoteChain = 5;

/** 刚上屏后允许自动回滚误学习记录的时间窗口（5 秒）。 */
constexpr int64_t kRollbackWindowMs = 5000;

/** 退格删除误词后等待用户重选新词以写入持久悔恨表的时间窗口（15 秒）。 */
constexpr int64_t kReplaceWindowMs = 15000;

/**
 * 当首位候选命中 demoted 时，把它（连同紧跟其后的附属项，如表情）往后挪 1 位，
 * 让第一条不在 demoted 里的候选顶到首位；其余候选顺序不变。
 *
 * - `applied` 非空时写入本轮是否真的触发了调位；
 * - `pinnedSecond` 非空且恰好位于第 2 位时（如快速打符号 `←`），调整后仍固定在第 2 位；
 * - `attachedFlags` 非空且长度与 `items` 一致时，按显式附属标志（或表情判定）绑定前一项。
 */
Candidates demoteCandidates(Candidates items,
                            const std::vector<std::string> &demoted,
                            bool *applied = nullptr,
                            const std::string &pinnedSecond = {},
                            const std::vector<bool> &attachedFlags = {});

/**
 * 单次输入会话里「上屏首位词 → 退格删除 → 重打临时后移 + 1-shot 纠偏配对」的状态机。
 *
 * 只驻留内存，不写盘、不改词频；下一次正常上屏、切换输入模式或离开输入框即清空。
 */
class BackspaceDemoteTracker {
 public:
  BackspaceDemoteTracker() = default;

  struct ReplacedCommitInfo {
    std::string word;
    std::string code;
    std::string context;
    int64_t deletedAtMs = 0;
  };

  /** 退格删除刚上屏误词并改选同码新词后产出的持久化纠错学习事件。 */
  struct ReplaceEvent {
    std::string context;
    std::string code;
    std::string wrongWord;
    std::string rightWord;
  };

  /** 退格处理结果：分别指示是否触发临时后移及是否触发 5 秒内 1-slot 误学习回滚。 */
  struct BackspaceResult {
    bool matchedDemote = false;
    bool triggeredRollback = false;
  };

  /** 上一次以首位上屏了一个候选词；trailing 是同一动作里紧跟在后面的标点或空格。 */
  void onTopCommit(const std::string &word,
                   const std::string &trailing = std::string());

  /** 带编码与上文元数据的首位上屏记录，便于退格重选时写入 ContextualRegret。 */
  void onTopCommitWithMeta(const std::string &word,
                           const std::string &code,
                           const std::string &context,
                           const std::string &trailing = std::string(),
                           int64_t nowMs = 0);

  /**
   * 记录可原子回滚的 1 槽位上屏学习：若用户在 kRollbackWindowMs（5 秒）内立即退格删掉刚上屏的词，
   * onBackspace*Ex 会返回 `triggeredRollback = true`，并登记待配对的 ReplaceEvent。
   */
  void onCommitWithRollback(const std::string &word,
                            const std::string &code,
                            const std::string &context,
                            bool wasTopCandidate,
                            const std::string &trailing = std::string(),
                            int64_t nowMs = 0);

  /**
   * 消费挂起的「退格删错词 → 同码重选正确词」配对事件（含 15 秒窗口与严格编码/字数兼容校验），
   * 防止无关改写（如删掉 安装(anvl) 后改打 上传(uhir)、那(na)->我(wo)、灯(df)->等我(dfwo)）误写悔恨表。
   */
  std::optional<ReplaceEvent> consumeReplaceEvent(
      const std::string &chosenWord,
      const std::string &newCode,
      const std::string &context = std::string(),
      int64_t nowMs = 0);

  /** 取走并清空最近一次被整词退格掉的首位提交（旧接口，保留兼容）。 */
  std::optional<ReplacedCommitInfo> takeLastReplaced();

  /** 查看最近一次被整词退格掉的首位提交。 */
  const std::optional<ReplacedCommitInfo> &lastReplaced() const {
    return lastReplaced_;
  }

  /** 同一动作里紧跟在首位词后面自动补上的尾巴（如标点顺带落屏）。 */
  void appendTrailing(const std::string &text);

  /** 非首位候选上屏、原文上屏或直接插字：本轮重打已结束，清空全部临时状态。 */
  void onNonTopCommit();

  /** 开始或继续新的组字输入：不再等退格刚上屏的词，但保留已经触发的临时后移与待配对纠错记录。 */
  void onComposingInput();

  /** 只放下对刚上屏词的退格监听，不动已经触发的临时后移。 */
  void clearPending();

  /** 编辑器里刚删掉了一段确切文字（返回临时后移与误学习回滚双结果）。 */
  BackspaceResult onBackspaceDeletedEx(const std::string &deletedText,
                                       int64_t nowMs = 0);

  /** 编辑器里刚删掉了一段确切文字；是否命中了刚上屏首位词本身。 */
  bool onBackspaceDeleted(const std::string &deletedText, int64_t nowMs = 0);

  /** 无周围文本时按字符（UTF-8 码点）数从末尾往回扣（双结果）。 */
  BackspaceResult onBackspaceCharsEx(size_t count = 1, int64_t nowMs = 0);

  /** 无周围文本时按字符（UTF-8 码点）数从末尾往回扣。 */
  bool onBackspaceChars(size_t count = 1, int64_t nowMs = 0);

  /** 整词删除（如 Ctrl+Backspace，双结果）。 */
  BackspaceResult onBackspaceWholeWordEx(int64_t nowMs = 0);

  /** 整词删除（如 Ctrl+Backspace）：直接把刚上屏的首位词整条视作已退掉。 */
  bool onBackspaceWholeWord(int64_t nowMs = 0);

  /** 记录最近一轮候选装配是否真的触发了后移，用于连续选错新首位时顺延。 */
  void setApplied(bool applied);

  /** 当前生效中的临时后移词表。 */
  const std::vector<std::string> &activeDemoted() const { return demoted_; }

  /** 清空全部状态（切模式、换输入框、失焦、手动挪光标时调）。 */
  void reset();

  /** 校验退格删掉的旧词/旧码与新选词/新码是否属于同一编码下的真实替换。 */
  static bool isCompatibleReplace(const std::string &wrongWord,
                                  const std::string &oldCode,
                                  const std::string &chosenWord,
                                  const std::string &newCode);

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

  struct PendingLearning {
    std::string word;
    std::string code;
    std::string context;
    bool wasTopCandidate = false;
    int64_t committedAtMs = 0;
    std::string remaining;
    std::string trailing;
    bool rolledBack = false;
  };

  static int64_t resolveNowMs(int64_t nowMs);
  void activateFrom(Pending &current, int64_t nowMs);
  bool advancePendingLearningDelete(const std::string &deletedText,
                                    int64_t nowMs);
  bool advancePendingLearningChars(size_t count, int64_t nowMs);
  bool triggerRollbackAndMistake(PendingLearning &pl, int64_t nowMs);

  std::optional<Pending> pending_;
  std::optional<PendingLearning> pendingLearning_;
  std::optional<ReplacedCommitInfo> lastReplaced_;
  std::vector<std::string> demoted_;
  bool appliedInComposition_ = false;
};

}  // namespace zg

#endif  // ZG_CORE_BACKSPACE_DEMOTE_H_
