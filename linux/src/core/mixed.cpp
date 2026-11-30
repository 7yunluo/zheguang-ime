// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/mixed.h"

#include <algorithm>
#include <cctype>
#include <cstddef>
#include <string>
#include <vector>

#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

/** 混词在中文候选里的目标下标。 */
constexpr int kMixedSlot = 1;

/** 补全候选一次最多放几条。 */
constexpr int kCompletionLimit = 3;

/** 输入至少这么多个键才放补全候选。 */
constexpr int kCompletionMinKeys = 3;

/** 纯英文候选的词面长度上限：不超过它的让到排序窗口之后。 */
constexpr size_t kShortEnglishLetters = 4;

/** 混输候选只在这一档内按位置摆放，之后的候选保持原序。 */
constexpr int kSortWindow = 32;

bool isPureEnglish(const std::string &word) {
  return isLatinText(word) && hanCount(word) == 0;
}

/** 输入的编码部分：去掉分隔符与空白，转小写。 */
std::string inputCode(const std::string &input) {
  std::string out;
  out.reserve(input.size());
  for (char c : input) {
    const unsigned char byte = static_cast<unsigned char>(c);
    if (std::isalnum(byte) != 0) {
      out.push_back(static_cast<char>(std::tolower(byte)));
    }
  }
  return out;
}

/** 纯英文候选是不是整码匹配：编码与整串输入一致，大小写、撇号与分隔符不影响。 */
bool isExactEnglish(const std::string &word, const std::string &input) {
  return isPureEnglish(word) && englishCode(word) == inputCode(input);
}

/** 补全候选：纯英文候选的编码与当前输入不一致。 */
bool isCompletion(const std::string &word, const std::string &input) {
  return isPureEnglish(word) && !isExactEnglish(word, input);
}

bool isShortEnglish(const std::string &word) {
  return englishCode(word).size() <= kShortEnglishLetters;
}

/** 输入里真正算键的字符数：分隔符与空白不算。 */
int keyCount(const std::string &input) {
  int count = 0;
  for (char c : input) {
    if (c == '\'' || std::isspace(static_cast<unsigned char>(c)) != 0) {
      continue;
    }
    ++count;
  }
  return count;
}

/** 输入像不像拼音：整串能切满，或前面能切成音节、只剩一个字母没切；单个声母也算。 */
bool looksLikePinyin(const std::string &input) {
  const std::string code = inputCode(input);
  if (code.empty()) {
    return false;
  }
  if (code.size() <= 2 && isPinyinInitial(code)) {
    return true;
  }
  const std::vector<std::string> parts = splitFullPinyin(code);
  if (parts.empty()) {
    return false;
  }
  for (size_t i = 0; i < parts.size(); ++i) {
    if (isValidSyllable(parts[i])) {
      continue;
    }
    const bool last = i + 1 == parts.size();
    if (last && parts[i].size() <= 1 && isSyllablePrefix(parts[i])) {
      continue;
    }
    return false;
  }
  return true;
}

/** 词里有没有 ASCII 大写字母。 */
bool hasAsciiUpper(const std::string &word) {
  for (char c : word) {
    if (c >= 'A' && c <= 'Z') {
      return true;
    }
  }
  return false;
}

/** 整串是合法拼音时，只放行用户自学习的整码长词（>4 字母）或含大写的整码词（如 API / iOS / ZheGuang）。 */
bool isLearnedAllowedOnPinyin(const std::string &word, const std::string &input,
                              const std::set<std::string> &learnedWords) {
  if (learnedWords.empty() || learnedWords.count(word) == 0) {
    return false;
  }
  if (!isExactEnglish(word, input)) {
    return false;
  }
  return !isShortEnglish(word) || hasAsciiUpper(word);
}

/** 像拼音时，英文候选的字母数要和输入一致；长词只放高匹配的前缀补全（自学习词输入满 4 键即放行前缀补全）。 */
bool shouldShowEnglish(const std::string &word, const std::string &input,
                       bool learned = false) {
  const std::string code = englishCode(word);
  const std::string prefix = inputCode(input);
  const size_t length = prefix.size();
  if (length == 0) {
    return true;
  }
  const std::ptrdiff_t diff =
      static_cast<std::ptrdiff_t>(code.size()) - static_cast<std::ptrdiff_t>(length);
  if (diff == 0) {
    return true;
  }
  if (learned && length >= 4 && startsWith(code, prefix)) {
    return true;
  }
  return length >= 4 && startsWith(code, prefix) && diff >= 1 && diff <= 2;
}

/** 两组候选接起来。 */
Candidates concat(const Candidates &head, const Candidates &tail) {
  if (tail.empty()) {
    return head;
  }
  Candidates out = head;
  out.insert(out.end(), tail.begin(), tail.end());
  return out;
}

/** 接在候选表末尾。 */
void append(Candidates *items, const Candidates &extra) {
  if (!extra.empty()) {
    items->insert(items->end(), extra.begin(), extra.end());
  }
}

/** 在下标处插入一组候选；下标越过表尾时接在中文后面。 */
void insertAt(Candidates *items, int index, const Candidates &extra) {
  if (extra.empty()) {
    return;
  }
  const int size = static_cast<int>(items->size());
  const int at = std::max(0, std::min(index, size));
  items->insert(items->begin() + at, extra.begin(), extra.end());
}

/** 按「短 / 长」把一组候选分成两堆，顺序不变。 */
void splitByLength(const Candidates &items, Candidates *late, Candidates *front) {
  for (const auto &item : items) {
    if (isShortEnglish(item.text)) {
      late->push_back(item);
    } else {
      front->push_back(item);
    }
  }
}

}  // namespace

bool isLatinText(const std::string &text) {
  for (char c : text) {
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
      return true;
    }
  }
  return false;
}

std::string englishCode(const std::string &word) {
  std::string out;
  out.reserve(word.size());
  for (char c : word) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if (c >= 'a' && c <= 'z') {
      out.push_back(c);
    }
  }
  return out;
}

void splitLatinCandidates(const Candidates &items, Candidates *chinese,
                          Candidates *latin) {
  for (const auto &item : items) {
    if (isLatinText(item.text)) {
      latin->push_back(item);
    } else {
      chinese->push_back(item);
    }
  }
}

Candidates placeMixed(const Candidates &chinese, const Candidates &latin,
                      const std::string &input, const MixedOptions &options) {
  if (!options.enabled || latin.empty()) {
    return chinese;
  }
  const bool pinyinLike = options.pinyinValid || looksLikePinyin(input);
  // 整串是合法拼音时不查静态纯英文（但放行用户自学习的整码长词/含大写词）；像拼音时按长度筛补全，完全不像时全放
  Candidates visible;
  for (const auto &item : latin) {
    const bool han = hanCount(item.text) > 0;
    const bool learned = options.learnedWords.count(item.text) > 0;
    if (options.pinyinValid) {
      if (han || isLearnedAllowedOnPinyin(item.text, input, options.learnedWords)) {
        visible.push_back(item);
      }
    } else if (!pinyinLike || han || shouldShowEnglish(item.text, input, learned)) {
      visible.push_back(item);
    }
  }
  if (visible.empty()) {
    return chinese;
  }
  Candidates mixed;
  Candidates english;
  Candidates completions;
  for (const auto &item : visible) {
    if (hanCount(item.text) > 0) {
      mixed.push_back(item);
    } else if (isCompletion(item.text, input)) {
      completions.push_back(item);
    } else {
      english.push_back(item);
    }
  }
  const int keys = keyCount(input);
  const int visibleCompletions = static_cast<int>(completions.size());
  const int allowedCount = keys >= kCompletionMinKeys
                               ? std::min(kCompletionLimit, visibleCompletions)
                               : 0;
  const Candidates allowed(completions.begin(),
                           completions.begin() + allowedCount);
  // 放不进前排的补全接在最后，不能把引擎给的候选丢掉
  const Candidates leftover(completions.begin() + allowedCount, completions.end());

  // 输入超过四个键且完全不像拼音时，长英文可以置顶
  if (!pinyinLike && keys > static_cast<int>(kShortEnglishLetters)) {
    Candidates lead;
    Candidates shortItems;
    splitByLength(english, &shortItems, &lead);
    splitByLength(allowed, &shortItems, &lead);
    if (!lead.empty()) {
      Candidates result = chinese;
      insertAt(&result, 0, concat(lead, mixed));
      append(&result, shortItems);
      append(&result, leftover);
      return result;
    }
  }
  // 读不成完整拼音且中文候选一个都没有时英文才允许置顶
  if (chinese.empty() && mixed.empty()) {
    Candidates result = chinese;
    insertAt(&result, 0, concat(english, allowed));
    append(&result, leftover);
    return result;
  }
  // 短英文与短补全让到排序窗口之后，长英文与长补全接在混词后面；
  // 合法拼音下放行的含大写自学习词（如 API / iOS）也跟在前排
  Candidates front;
  Candidates late;
  for (const auto &item : concat(english, allowed)) {
    const bool promoteShortLearned =
        options.learnedWords.count(item.text) > 0 &&
        isExactEnglish(item.text, input) && hasAsciiUpper(item.text);
    if (isShortEnglish(item.text) && !promoteShortLearned) {
      late.push_back(item);
    } else {
      front.push_back(item);
    }
  }
  Candidates result = chinese;
  insertAt(&result, kMixedSlot, mixed);
  insertAt(&result, kMixedSlot + static_cast<int>(mixed.size()), front);
  insertAt(&result, std::min(static_cast<int>(result.size()), kSortWindow), late);
  append(&result, leftover);
  return result;
}

}  // namespace zg
