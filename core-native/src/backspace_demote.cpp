// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/backspace_demote.h"

#include <algorithm>
#include <chrono>
#include <set>
#include <utility>

#include "core/shape.h"
#include "core/text.h"

namespace zg {
namespace {

bool endsWith(const std::string &text, const std::string &suffix) {
  return text.size() >= suffix.size() &&
         text.compare(text.size() - suffix.size(), suffix.size(), suffix) == 0;
}

std::vector<std::string> appendUnique(const std::vector<std::string> &base,
                                      const std::string &word) {
  std::vector<std::string> result;
  result.reserve(base.size() + 1);
  for (const auto &item : base) {
    if (item != word) {
      result.push_back(item);
    }
  }
  result.push_back(word);
  if (result.size() > kMaxDemoteChain) {
    result.erase(result.begin(),
                 result.begin() +
                     static_cast<std::ptrdiff_t>(result.size() - kMaxDemoteChain));
  }
  return result;
}

std::string joinRange(const std::vector<std::string> &chars, size_t from,
                      size_t to) {
  std::string out;
  for (size_t i = from; i < to; ++i) {
    out += chars[i];
  }
  return out;
}

// 纯汉字词返回其码点字数，含非汉字或为空返回 0。
size_t pureHanLength(const std::string &text) {
  if (text.empty()) {
    return 0;
  }
  const auto chars = utf8Split(text);
  for (const auto &ch : chars) {
    if (!isHan(utf8Codepoint(ch))) {
      return 0;
    }
  }
  return chars.size();
}

std::string normalizeReplaceCode(const std::string &code) {
  std::string out;
  out.reserve(code.size());
  for (char c : code) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == ';') {
      out.push_back(c);
    }
  }
  return out;
}

int64_t wallNowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

}  // namespace

Candidates demoteCandidates(Candidates items,
                            const std::vector<std::string> &demoted,
                            bool *applied,
                            const std::string &pinnedSecond,
                            const std::vector<bool> &attachedFlags) {
  if (applied != nullptr) {
    *applied = false;
  }
  if (items.size() < 2 || demoted.empty()) {
    return items;
  }

  const bool useFlags = attachedFlags.size() == items.size();
  const bool hasPinnedSecond =
      !pinnedSecond.empty() && items[1].text == pinnedSecond;
  if (hasPinnedSecond && items.size() < 3) {
    return items;
  }

  std::optional<Candidate> pinnedItem;
  struct TaggedItem {
    Candidate candidate;
    bool attached = false;
  };
  std::vector<TaggedItem> working;
  working.reserve(items.size());
  for (size_t i = 0; i < items.size(); ++i) {
    if (hasPinnedSecond && i == 1) {
      pinnedItem = items[i];
      continue;
    }
    const bool att = (useFlags && attachedFlags[i]) || isEmoji(items[i].text);
    working.push_back(TaggedItem{items[i], att});
  }

  std::set<std::string> demotedSet(demoted.begin(), demoted.end());
  // 把「主候选 + 紧跟在后面的附属项（表情等）」划成一个整体，避免脱离原词或被顶到首位
  std::vector<std::vector<TaggedItem>> units;
  units.reserve(working.size());
  for (auto &entry : working) {
    if (entry.attached && !units.empty()) {
      units.back().push_back(std::move(entry));
    } else {
      std::vector<TaggedItem> unit;
      unit.push_back(std::move(entry));
      units.push_back(std::move(unit));
    }
  }
  if (units.size() < 2 || demotedSet.count(units[0][0].candidate.text) == 0) {
    return items;
  }

  const size_t headHanLen = pureHanLength(units[0][0].candidate.text);
  size_t nextIndex = units.size();
  bool crossedShorterHan = false;
  for (size_t i = 1; i < units.size(); ++i) {
    const auto &lead = units[i][0];
    const std::string &candidateText = lead.candidate.text;
    const size_t candHanLen = pureHanLength(candidateText);
    if (headHanLen > 0) {
      if (candHanLen > 0) {
        if (candHanLen != headHanLen) {
          if (candHanLen < headHanLen) {
            crossedShorterHan = true;
          }
          continue;
        }
      } else if (crossedShorterHan || lead.attached) {
        // 已经进入短字前缀区后，不跨区把末尾英文或符号拉到首位
        continue;
      }
    }
    if (demotedSet.count(candidateText) == 0) {
      nextIndex = i;
      break;
    }
  }
  if (nextIndex >= units.size()) {
    return items;
  }

  Candidates reordered;
  reordered.reserve(items.size());
  for (auto &entry : units[nextIndex]) {
    reordered.push_back(std::move(entry.candidate));
  }
  for (size_t i = 0; i < nextIndex; ++i) {
    for (auto &entry : units[i]) {
      reordered.push_back(std::move(entry.candidate));
    }
  }
  for (size_t i = nextIndex + 1; i < units.size(); ++i) {
    for (auto &entry : units[i]) {
      reordered.push_back(std::move(entry.candidate));
    }
  }
  if (pinnedItem.has_value()) {
    const size_t pos = std::min<size_t>(1, reordered.size());
    reordered.insert(reordered.begin() + static_cast<std::ptrdiff_t>(pos),
                     std::move(*pinnedItem));
  }
  if (applied != nullptr) {
    *applied = true;
  }
  return reordered;
}

int64_t BackspaceDemoteTracker::resolveNowMs(int64_t nowMs) {
  return nowMs > 0 ? nowMs : wallNowMs();
}

bool BackspaceDemoteTracker::isCompatibleReplace(const std::string &wrongWord,
                                                 const std::string &oldCode,
                                                 const std::string &chosenWord,
                                                 const std::string &newCode) {
  if (wrongWord.empty() || chosenWord.empty() || wrongWord == chosenWord) {
    return false;
  }
  const std::string ca = normalizeReplaceCode(oldCode);
  const std::string cb = normalizeReplaceCode(newCode);
  // 必须两端都具备有效编码且归一化后完全一致，杜绝跨词改写（如 anvl->uhir、na->wo、df->dfwo）误写悔恨表
  if (ca.empty() || cb.empty() || ca != cb) {
    return false;
  }
  const size_t wrongHan = pureHanLength(wrongWord);
  const size_t chosenHan = pureHanLength(chosenWord);
  if (wrongHan > 0 && chosenHan > 0 && wrongHan != chosenHan) {
    return false;
  }
  return true;
}

void BackspaceDemoteTracker::onTopCommit(const std::string &word,
                                         const std::string &trailing) {
  onTopCommitWithMeta(word, std::string(), std::string(), trailing, 0);
}

void BackspaceDemoteTracker::onTopCommitWithMeta(const std::string &word,
                                                 const std::string &code,
                                                 const std::string &context,
                                                 const std::string &trailing,
                                                 int64_t nowMs) {
  std::vector<std::string> chain;
  if (appliedInComposition_) {
    chain = demoted_;
  }
  demoted_.clear();
  appliedInComposition_ = false;
  lastReplaced_.reset();
  if (word.empty()) {
    pending_.reset();
    pendingLearning_.reset();
    return;
  }
  Pending next;
  next.word = word;
  next.code = code;
  next.context = context;
  next.remaining = word;
  next.trailing = trailing;
  next.priorDemoted = std::move(chain);
  pending_ = std::move(next);

  PendingLearning pl;
  pl.word = word;
  pl.code = code;
  pl.context = context;
  pl.wasTopCandidate = true;
  pl.committedAtMs = resolveNowMs(nowMs);
  pl.remaining = word;
  pl.trailing = trailing;
  pendingLearning_ = std::move(pl);
}

void BackspaceDemoteTracker::onCommitWithRollback(const std::string &word,
                                                  const std::string &code,
                                                  const std::string &context,
                                                  bool wasTopCandidate,
                                                  const std::string &trailing,
                                                  int64_t nowMs) {
  if (wasTopCandidate) {
    onTopCommitWithMeta(word, code, context, trailing, nowMs);
    return;
  }
  onNonTopCommit();
  if (word.empty()) {
    pendingLearning_.reset();
    return;
  }
  PendingLearning pl;
  pl.word = word;
  pl.code = code;
  pl.context = context;
  pl.wasTopCandidate = false;
  pl.committedAtMs = resolveNowMs(nowMs);
  pl.remaining = word;
  pl.trailing = trailing;
  pendingLearning_ = std::move(pl);
}

std::optional<BackspaceDemoteTracker::ReplaceEvent>
BackspaceDemoteTracker::consumeReplaceEvent(const std::string &chosenWord,
                                            const std::string &newCode,
                                            const std::string &context,
                                            int64_t nowMs) {
  if (!lastReplaced_.has_value()) {
    return std::nullopt;
  }
  const ReplacedCommitInfo mistake = std::move(*lastReplaced_);
  lastReplaced_.reset();

  const int64_t now = resolveNowMs(nowMs);
  if (mistake.deletedAtMs > 0 && now >= mistake.deletedAtMs &&
      (now - mistake.deletedAtMs) > kReplaceWindowMs) {
    return std::nullopt;
  }
  if (!isCompatibleReplace(mistake.word, mistake.code, chosenWord, newCode)) {
    return std::nullopt;
  }
  const std::string effectiveCode = normalizeReplaceCode(newCode);
  const std::string effectiveCtx =
      mistake.context.empty() ? context : mistake.context;
  return ReplaceEvent{effectiveCtx, effectiveCode, mistake.word, chosenWord};
}

std::optional<BackspaceDemoteTracker::ReplacedCommitInfo>
BackspaceDemoteTracker::takeLastReplaced() {
  auto out = std::move(lastReplaced_);
  lastReplaced_.reset();
  return out;
}

void BackspaceDemoteTracker::appendTrailing(const std::string &text) {
  if (text.empty()) {
    return;
  }
  if (pending_.has_value()) {
    pending_->trailing += text;
  }
  if (pendingLearning_.has_value()) {
    pendingLearning_->trailing += text;
  }
}

void BackspaceDemoteTracker::onNonTopCommit() {
  pending_.reset();
  pendingLearning_.reset();
  lastReplaced_.reset();
  demoted_.clear();
  appliedInComposition_ = false;
}

void BackspaceDemoteTracker::onComposingInput() {
  pending_.reset();
  pendingLearning_.reset();
  appliedInComposition_ = false;
}

void BackspaceDemoteTracker::clearPending() {
  pending_.reset();
  pendingLearning_.reset();
}

bool BackspaceDemoteTracker::triggerRollbackAndMistake(PendingLearning &pl,
                                                       int64_t nowMs) {
  bool rolledBackNow = false;
  if (!pl.rolledBack &&
      (nowMs < pl.committedAtMs ||
       (nowMs - pl.committedAtMs) <= kRollbackWindowMs)) {
    pl.rolledBack = true;
    rolledBackNow = true;
  }
  if (pl.wasTopCandidate) {
    lastReplaced_ =
        ReplacedCommitInfo{pl.word, pl.code, pl.context, nowMs};
  }
  return rolledBackNow;
}

bool BackspaceDemoteTracker::advancePendingLearningDelete(
    const std::string &deletedText, int64_t nowMs) {
  if (!pendingLearning_.has_value()) {
    return false;
  }
  PendingLearning &pl = *pendingLearning_;
  std::string tail = deletedText;
  while (!pl.trailing.empty() && !tail.empty()) {
    if (endsWith(pl.trailing, tail)) {
      pl.trailing.resize(pl.trailing.size() - tail.size());
      tail.clear();
    } else if (endsWith(tail, pl.trailing)) {
      tail.resize(tail.size() - pl.trailing.size());
      pl.trailing.clear();
    } else {
      pendingLearning_.reset();
      return false;
    }
  }
  if (tail.empty()) {
    return false;
  }
  if (endsWith(pl.remaining, tail)) {
    pl.remaining.resize(pl.remaining.size() - tail.size());
  } else if (endsWith(tail, pl.remaining)) {
    pl.remaining.clear();
  } else {
    pendingLearning_.reset();
    return false;
  }
  if (pl.remaining.empty()) {
    const bool rolledBack = triggerRollbackAndMistake(pl, nowMs);
    pendingLearning_.reset();
    return rolledBack;
  }
  return false;
}

bool BackspaceDemoteTracker::advancePendingLearningChars(size_t count,
                                                         int64_t nowMs) {
  if (!pendingLearning_.has_value() || count == 0) {
    return false;
  }
  PendingLearning &pl = *pendingLearning_;
  size_t left = count;
  if (!pl.trailing.empty()) {
    const auto chars = utf8Split(pl.trailing);
    const size_t drop = std::min(left, chars.size());
    pl.trailing = joinRange(chars, 0, chars.size() - drop);
    left -= drop;
  }
  if (left == 0) {
    return false;
  }
  const auto chars = utf8Split(pl.remaining);
  const size_t drop = std::min(left, chars.size());
  if (drop == 0) {
    return false;
  }
  pl.remaining = joinRange(chars, 0, chars.size() - drop);
  if (pl.remaining.empty()) {
    const bool rolledBack = triggerRollbackAndMistake(pl, nowMs);
    pendingLearning_.reset();
    return rolledBack;
  }
  return false;
}

BackspaceDemoteTracker::BackspaceResult
BackspaceDemoteTracker::onBackspaceDeletedEx(const std::string &deletedText,
                                             int64_t nowMs) {
  BackspaceResult res;
  if (deletedText.empty()) {
    return res;
  }
  const int64_t now = resolveNowMs(nowMs);
  res.triggeredRollback = advancePendingLearningDelete(deletedText, now);
  if (!pending_.has_value()) {
    return res;
  }
  Pending &current = *pending_;
  std::string tail = deletedText;
  while (!current.trailing.empty() && !tail.empty()) {
    if (endsWith(current.trailing, tail)) {
      current.trailing.resize(current.trailing.size() - tail.size());
      tail.clear();
    } else if (endsWith(tail, current.trailing)) {
      tail.resize(tail.size() - current.trailing.size());
      current.trailing.clear();
    } else {
      pending_.reset();
      return res;
    }
  }
  if (tail.empty()) {
    return res;
  }
  if (endsWith(current.remaining, tail)) {
    current.remaining.resize(current.remaining.size() - tail.size());
    current.deleted = tail + current.deleted;
  } else if (endsWith(tail, current.remaining)) {
    current.deleted = current.remaining + current.deleted;
    current.remaining.clear();
  } else {
    pending_.reset();
    return res;
  }
  activateFrom(current, now);
  res.matchedDemote = true;
  return res;
}

bool BackspaceDemoteTracker::onBackspaceDeleted(const std::string &deletedText,
                                                int64_t nowMs) {
  return onBackspaceDeletedEx(deletedText, nowMs).matchedDemote;
}

BackspaceDemoteTracker::BackspaceResult
BackspaceDemoteTracker::onBackspaceCharsEx(size_t count, int64_t nowMs) {
  BackspaceResult res;
  if (count == 0) {
    return res;
  }
  const int64_t now = resolveNowMs(nowMs);
  res.triggeredRollback = advancePendingLearningChars(count, now);
  if (!pending_.has_value()) {
    return res;
  }
  Pending &current = *pending_;
  size_t left = count;
  if (!current.trailing.empty()) {
    const auto chars = utf8Split(current.trailing);
    const size_t drop = std::min(left, chars.size());
    current.trailing = joinRange(chars, 0, chars.size() - drop);
    left -= drop;
  }
  if (left == 0) {
    return res;
  }
  const auto chars = utf8Split(current.remaining);
  const size_t drop = std::min(left, chars.size());
  if (drop == 0) {
    return res;
  }
  const size_t keep = chars.size() - drop;
  const std::string removed = joinRange(chars, keep, chars.size());
  current.remaining = joinRange(chars, 0, keep);
  current.deleted = removed + current.deleted;
  activateFrom(current, now);
  res.matchedDemote = true;
  return res;
}

bool BackspaceDemoteTracker::onBackspaceChars(size_t count, int64_t nowMs) {
  return onBackspaceCharsEx(count, nowMs).matchedDemote;
}

BackspaceDemoteTracker::BackspaceResult
BackspaceDemoteTracker::onBackspaceWholeWordEx(int64_t nowMs) {
  BackspaceResult res;
  const int64_t now = resolveNowMs(nowMs);
  if (pendingLearning_.has_value()) {
    res.triggeredRollback = triggerRollbackAndMistake(*pendingLearning_, now);
    pendingLearning_.reset();
  }
  if (!pending_.has_value()) {
    return res;
  }
  Pending &current = *pending_;
  current.trailing.clear();
  current.deleted = current.remaining + current.deleted;
  current.remaining.clear();
  activateFrom(current, now);
  res.matchedDemote = true;
  return res;
}

bool BackspaceDemoteTracker::onBackspaceWholeWord(int64_t nowMs) {
  return onBackspaceWholeWordEx(nowMs).matchedDemote;
}

void BackspaceDemoteTracker::setApplied(bool applied) {
  appliedInComposition_ = applied;
}

void BackspaceDemoteTracker::reset() {
  pending_.reset();
  pendingLearning_.reset();
  lastReplaced_.reset();
  demoted_.clear();
  appliedInComposition_ = false;
}

void BackspaceDemoteTracker::activateFrom(Pending &current, int64_t nowMs) {
  appliedInComposition_ = false;
  if (current.remaining.empty()) {
    demoted_ = appendUnique(current.priorDemoted, current.word);
    lastReplaced_ =
        ReplacedCommitInfo{current.word, current.code, current.context, nowMs};
    pending_.reset();
  } else if (!current.deleted.empty()) {
    demoted_ = {current.deleted};
  }
}

}  // namespace zg
