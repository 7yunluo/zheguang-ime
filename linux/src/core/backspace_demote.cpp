// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/backspace_demote.h"

#include <algorithm>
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

}  // namespace

Candidates demoteCandidates(Candidates items,
                            const std::vector<std::string> &demoted,
                            bool *applied) {
  if (applied != nullptr) {
    *applied = false;
  }
  if (items.size() < 2 || demoted.empty()) {
    return items;
  }
  std::set<std::string> demotedSet(demoted.begin(), demoted.end());
  // 把「主候选 + 紧跟在后面的表情」划成一个整体，避免表情脱离原词或被顶到首位
  std::vector<Candidates> units;
  units.reserve(items.size());
  for (auto &item : items) {
    if (isEmoji(item.text) && !units.empty()) {
      units.back().push_back(std::move(item));
    } else {
      Candidates unit;
      unit.push_back(std::move(item));
      units.push_back(std::move(unit));
    }
  }
  if (units.size() < 2 || demotedSet.count(units[0][0].text) == 0) {
    Candidates restored;
    restored.reserve(items.size());
    for (auto &unit : units) {
      for (auto &candidate : unit) {
        restored.push_back(std::move(candidate));
      }
    }
    return restored;
  }
  const size_t headHanLen = pureHanLength(units[0][0].text);
  size_t nextIndex = units.size();
  bool crossedShorterHan = false;
  for (size_t i = 1; i < units.size(); ++i) {
    const std::string &candidateText = units[i][0].text;
    const size_t candHanLen = pureHanLength(candidateText);
    if (headHanLen > 0) {
      if (candHanLen > 0) {
        if (candHanLen != headHanLen) {
          if (candHanLen < headHanLen) {
            crossedShorterHan = true;
          }
          continue;
        }
      } else if (crossedShorterHan || isEmoji(candidateText)) {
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
    Candidates restored;
    restored.reserve(items.size());
    for (auto &unit : units) {
      for (auto &candidate : unit) {
        restored.push_back(std::move(candidate));
      }
    }
    return restored;
  }
  Candidates reordered;
  reordered.reserve(items.size());
  for (auto &candidate : units[nextIndex]) {
    reordered.push_back(std::move(candidate));
  }
  for (size_t i = 0; i < nextIndex; ++i) {
    for (auto &candidate : units[i]) {
      reordered.push_back(std::move(candidate));
    }
  }
  for (size_t i = nextIndex + 1; i < units.size(); ++i) {
    for (auto &candidate : units[i]) {
      reordered.push_back(std::move(candidate));
    }
  }
  if (applied != nullptr) {
    *applied = true;
  }
  return reordered;
}

void BackspaceDemoteTracker::onTopCommit(const std::string &word,
                                         const std::string &trailing) {
  onTopCommitWithMeta(word, std::string(), std::string(), trailing);
}

void BackspaceDemoteTracker::onTopCommitWithMeta(const std::string &word,
                                                 const std::string &code,
                                                 const std::string &context,
                                                 const std::string &trailing) {
  std::vector<std::string> chain;
  if (appliedInComposition_) {
    chain = demoted_;
  }
  demoted_.clear();
  appliedInComposition_ = false;
  lastReplaced_.reset();
  if (word.empty()) {
    pending_.reset();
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
}

std::optional<BackspaceDemoteTracker::ReplacedCommitInfo>
BackspaceDemoteTracker::takeLastReplaced() {
  auto out = std::move(lastReplaced_);
  lastReplaced_.reset();
  return out;
}

void BackspaceDemoteTracker::appendTrailing(const std::string &text) {
  if (text.empty() || !pending_.has_value()) {
    return;
  }
  pending_->trailing += text;
}

void BackspaceDemoteTracker::onNonTopCommit() {
  pending_.reset();
  lastReplaced_.reset();
  demoted_.clear();
  appliedInComposition_ = false;
}

void BackspaceDemoteTracker::onComposingInput() {
  pending_.reset();
  appliedInComposition_ = false;
}

void BackspaceDemoteTracker::clearPending() { pending_.reset(); }

bool BackspaceDemoteTracker::onBackspaceDeleted(
    const std::string &deletedText) {
  if (deletedText.empty() || !pending_.has_value()) {
    return false;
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
      return false;
    }
  }
  if (tail.empty()) {
    return false;
  }
  if (endsWith(current.remaining, tail)) {
    current.remaining.resize(current.remaining.size() - tail.size());
    current.deleted = tail + current.deleted;
  } else if (endsWith(tail, current.remaining)) {
    current.deleted = current.remaining + current.deleted;
    current.remaining.clear();
  } else {
    pending_.reset();
    return false;
  }
  activateFrom(current);
  return true;
}

bool BackspaceDemoteTracker::onBackspaceChars(size_t count) {
  if (count == 0 || !pending_.has_value()) {
    return false;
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
    return false;
  }
  const auto chars = utf8Split(current.remaining);
  const size_t drop = std::min(left, chars.size());
  if (drop == 0) {
    return false;
  }
  const size_t keep = chars.size() - drop;
  const std::string removed = joinRange(chars, keep, chars.size());
  current.remaining = joinRange(chars, 0, keep);
  current.deleted = removed + current.deleted;
  activateFrom(current);
  return true;
}

bool BackspaceDemoteTracker::onBackspaceWholeWord() {
  if (!pending_.has_value()) {
    return false;
  }
  Pending &current = *pending_;
  current.trailing.clear();
  current.deleted = current.remaining + current.deleted;
  current.remaining.clear();
  activateFrom(current);
  return true;
}

void BackspaceDemoteTracker::setApplied(bool applied) {
  appliedInComposition_ = applied;
}

void BackspaceDemoteTracker::reset() {
  pending_.reset();
  lastReplaced_.reset();
  demoted_.clear();
  appliedInComposition_ = false;
}

void BackspaceDemoteTracker::activateFrom(Pending &current) {
  appliedInComposition_ = false;
  if (current.remaining.empty()) {
    demoted_ = appendUnique(current.priorDemoted, current.word);
    lastReplaced_ =
        ReplacedCommitInfo{current.word, current.code, current.context};
    pending_.reset();
  } else if (!current.deleted.empty()) {
    demoted_ = {current.deleted};
  }
}

}  // namespace zg
