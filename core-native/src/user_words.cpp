// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/user_words.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <set>
#include <string>
#include <string_view>
#include <utility>

#include "core/fuzzy_rules.h"
#include "core/han_variant.h"
#include "core/schema_kind.h"
#include "core/shape.h"
#include "core/syllable.h"
#include "core/text.h"
#include "core/utf8_path.h"
#include "core/wordset.h"

namespace zg {
namespace {

/** 整句参组门槛（与 Android UserPriorityOrder.SYSTEM_WORD_PROMOTE_COUNT 对齐）。 */
constexpr int kSystemWordPromoteCount = 3;
/** 目录时间戳检查的最小间隔，避免每次按键高频 stat 磁盘。 */
constexpr int64_t kStampCheckIntervalMs = 1500;
/** 近期选词窗口（30 分钟）：窗口内刚打过的完整编码字词优先排到第 2 位（不抢第 1 位），过期后平滑回落。 */
constexpr int64_t kRecentWindowMs = 30LL * 60 * 1000;
/** 持久化余温加分上限与 7 天半衰期（90 天外清理；受限上限避免低频词跨重启反超数十倍高频旧词）。 */
constexpr double kWarmBoostMax = 1.5;
constexpr double kWarmHalfLifeSec = 7.0 * 24.0 * 3600.0;
constexpr int64_t kWarmMaxAgeSec = 90LL * 24 * 3600;
constexpr size_t kRecentFileCompactThreshold = 2000;
constexpr double kScoreEpsilon = 1e-9;

int64_t unixNowSec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

void loadRecentFile(const std::filesystem::path &file,
                    std::unordered_map<std::string, int64_t> *out,
                    int64_t nowSec) {
  out->clear();
  std::ifstream in(file, std::ios::binary);
  if (!in) {
    return;
  }
  size_t rawLines = 0;
  std::string line;
  while (std::getline(in, line)) {
    ++rawLines;
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab = line.find('\t');
    if (tab == std::string::npos || tab == 0 || tab + 1 >= line.size()) {
      continue;
    }
    const std::string word = line.substr(0, tab);
    int64_t ts = 0;
    for (size_t k = tab + 1; k < line.size(); ++k) {
      const char ch = line[k];
      if (ch >= '0' && ch <= '9') {
        ts = ts * 10 + (ch - '0');
      } else {
        break;
      }
    }
    if (ts <= 0) {
      continue;
    }
    if (nowSec > 0 && nowSec - ts > kWarmMaxAgeSec) {
      continue;
    }
    auto [it, inserted] = out->emplace(word, ts);
    if (!inserted && ts > it->second) {
      it->second = ts;
    }
  }
  in.close();
  if (rawLines >= kRecentFileCompactThreshold) {
    std::ofstream compact(file, std::ios::binary | std::ios::trunc);
    if (compact) {
      for (const auto &[word, ts] : *out) {
        compact << word << '\t' << ts << '\n';
      }
      compact.flush();
    }
  }
}

bool canCompose(const std::string &word, int count, bool manuallyAdded) {
  return manuallyAdded || count >= kSystemWordPromoteCount || utf8Length(word) == 1;
}

int64_t nowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

/** 双拼方案 id（全拼以外的那三个）。 */
bool isDoubleSchema(const std::string &schemaId) {
  return isDoublePinyinSchema(schemaId);
}

/** 拼音按分隔符切成音节；词库里存的就是「音节 音节」。 */
std::vector<std::string> splitPinyin(const std::string &pinyin) {
  std::vector<std::string> syllables;
  std::string current;
  for (char c : pinyin) {
    if (c == ' ' || c == '\t' || c == '\'') {
      if (!current.empty()) {
        syllables.push_back(current);
        current.clear();
      }
      continue;
    }
    if (c >= 'A' && c <= 'Z') {
      current.push_back(static_cast<char>(c - 'A' + 'a'));
      continue;
    }
    if (c >= 'a' && c <= 'z') {
      current.push_back(c);
    }
  }
  if (!current.empty()) {
    syllables.push_back(current);
  }
  for (std::string &s : syllables) {
    s = canonicalFullPinyin(s);
  }
  return syllables;
}

/** 双拼码：逐音节按方案编码后连写；有音节编不出来就整条算失败。 */
std::string doubleCode(const std::vector<std::string> &syllables,
                       const std::string &schemaId) {
  std::string code;
  for (const std::string &syllable : syllables) {
    const std::string part = encodeDoublePinyin(syllable, schemaId);
    if (part.empty()) {
      return {};
    }
    code += part;
  }
  return code;
}

/** 输入串转成查码用的形状：小写，去掉分隔符与空格。 */
std::string codeFromInput(const std::string &input) {
  std::string code;
  code.reserve(input.size());
  for (char c : input) {
    if (c >= 'A' && c <= 'Z') {
      code.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == ';') {
      code.push_back(c);
    }
  }
  return code;
}

/** 读一份 `词<TAB>拼音<TAB>次数` 文本；没有第三列时按一次算。 */
template <typename OnRow>
void readEntriesFileFast(const std::filesystem::path &file, OnRow &&onRow) {
  std::ifstream in(file, std::ios::binary | std::ios::ate);
  if (!in) {
    return;
  }
  const std::streamoff size = in.tellg();
  if (size <= 0) {
    return;
  }
  std::string data(static_cast<size_t>(size), '\0');
  in.seekg(0, std::ios::beg);
  if (!in.read(data.data(), size)) {
    return;
  }
  size_t pos = 0;
  const size_t n = data.size();
  while (pos < n) {
    size_t end = data.find('\n', pos);
    if (end == std::string::npos) {
      end = n;
    }
    std::string_view line(data.data() + pos, end - pos);
    pos = end + 1;
    if (!line.empty() && line.back() == '\r') {
      line.remove_suffix(1);
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t first = line.find('\t');
    if (first == std::string_view::npos) {
      continue;
    }
    const size_t second = line.find('\t', first + 1);
    const std::string_view word = line.substr(0, first);
    const std::string_view pinyin =
        (second == std::string_view::npos)
            ? line.substr(first + 1)
            : line.substr(first + 1, second - first - 1);
    if (word.empty() || pinyin.empty()) {
      continue;
    }
    int count = 1;
    if (second != std::string_view::npos && second + 1 < line.size()) {
      int parsed = 0;
      size_t k = second + 1;
      while (k < line.size() && (line[k] == ' ' || line[k] == '\t')) {
        ++k;
      }
      bool neg = false;
      if (k < line.size() && line[k] == '-') {
        neg = true;
        ++k;
      }
      while (k < line.size() && line[k] >= '0' && line[k] <= '9') {
        if (parsed < 100000000) {
          parsed = parsed * 10 + (line[k] - '0');
        }
        ++k;
      }
      if (!neg && parsed > 0) {
        count = parsed;
      }
    }
    onRow(word, pinyin, count);
  }
}

constexpr size_t kMaxFuzzySyllables = 6;
constexpr size_t kMaxFuzzyCodes = 64;

struct InitialRulePair {
  const char *ruleId;
  const char *left;
  const char *right;
};

const InitialRulePair kFullInitialPairs[] = {
    {"zh_z", "zh", "z"}, {"ch_c", "ch", "c"}, {"sh_s", "sh", "s"},
    {"n_l", "n", "l"},   {"f_h", "f", "h"},   {"r_l", "r", "l"},
};

const InitialRulePair kDoubleInitialPairs[] = {
    {"zh_z", "v", "z"}, {"ch_c", "i", "c"}, {"sh_s", "u", "s"},
    {"n_l", "n", "l"},  {"f_h", "f", "h"},  {"r_l", "r", "l"},
};

void appendUniqueCode(std::vector<std::string> *out, const std::string &code) {
  if (code.empty()) return;
  for (const std::string &existing : *out) {
    if (existing == code) return;
  }
  out->push_back(code);
}

std::vector<std::string> initialVariants(const std::string &initial,
                                         const std::set<std::string> &active,
                                         bool doublePinyin) {
  std::vector<std::string> variants;
  variants.push_back(initial);
  const auto &pairs = doublePinyin ? kDoubleInitialPairs : kFullInitialPairs;
  for (const InitialRulePair &pair : pairs) {
    if (active.count(pair.ruleId) == 0) continue;
    if (initial == pair.left) appendUniqueCode(&variants, pair.right);
    if (initial == pair.right) appendUniqueCode(&variants, pair.left);
  }
  return variants;
}

std::vector<std::string> fuzzySyllableVariants(
    const std::string &syllable, const std::set<std::string> &active) {
  std::vector<std::string> variants;
  variants.push_back(syllable);
  for (const std::string &alt : fuzzyAlternativeReadings(syllable, active)) {
    if (isValidSyllable(alt)) appendUniqueCode(&variants, alt);
  }
  return variants;
}

void combineCodeVariants(const std::vector<std::vector<std::string>> &parts,
                         std::vector<std::string> *out) {
  std::vector<std::string> acc = {""};
  for (const auto &variants : parts) {
    if (variants.empty()) continue;
    if (acc.size() * variants.size() > kMaxFuzzyCodes) {
      const std::string &keep = variants.front();
      for (std::string &prefix : acc) {
        prefix += keep;
      }
      continue;
    }
    std::vector<std::string> next;
    next.reserve(acc.size() * variants.size());
    for (const std::string &prefix : acc) {
      for (const std::string &part : variants) {
        next.push_back(prefix + part);
      }
    }
    acc = std::move(next);
  }
  for (const std::string &item : acc) {
    if (out->size() >= kMaxFuzzyCodes) break;
    appendUniqueCode(out, item);
  }
}

void expandFullFuzzyCodes(const std::string &code,
                          const std::set<std::string> &active,
                          std::vector<std::string> *out) {
  const auto segmentations = fullPinyinSegmentations(code, 4);
  if (!segmentations.empty()) {
    for (const auto &seg : segmentations) {
      if (seg.size() > kMaxFuzzySyllables) continue;
      std::vector<std::vector<std::string>> parts;
      parts.reserve(seg.size());
      for (const std::string &syllable : seg) {
        parts.push_back(fuzzySyllableVariants(syllable, active));
      }
      combineCodeVariants(parts, out);
    }
    return;
  }
  const auto split = splitFullPinyin(code);
  if (split.size() < 2 || split.size() - 1 > kMaxFuzzySyllables) return;
  const std::string &tail = split.back();
  if (tail.size() > 2 || !isPinyinInitial(tail)) return;
  for (size_t i = 0; i + 1 < split.size(); ++i) {
    if (!isValidSyllable(split[i])) return;
  }
  std::vector<std::vector<std::string>> parts;
  parts.reserve(split.size());
  for (size_t i = 0; i + 1 < split.size(); ++i) {
    parts.push_back(fuzzySyllableVariants(split[i], active));
  }
  parts.push_back(initialVariants(tail, active, false));
  combineCodeVariants(parts, out);
}

void expandDoubleFuzzyCodes(const std::string &code, const std::string &schemaId,
                            const std::set<std::string> &active,
                            std::vector<std::string> *out) {
  const size_t pairs = code.size() / 2;
  const bool hasTail = code.size() % 2 == 1;
  if (pairs == 0 || pairs > kMaxFuzzySyllables) return;
  std::vector<std::vector<std::string>> parts;
  parts.reserve(pairs + (hasTail ? 1 : 0));
  for (size_t i = 0; i < pairs; ++i) {
    const std::string pair = code.substr(i * 2, 2);
    std::vector<std::string> variants;
    variants.push_back(pair);
    for (const std::string &syllable : doublePinyinSyllablesOf(pair, schemaId)) {
      for (const std::string &alt : fuzzyAlternativeReadings(syllable, active)) {
        if (!isValidSyllable(alt)) continue;
        const std::string encoded = encodeDoublePinyin(alt, schemaId);
        if (encoded.size() == 2) appendUniqueCode(&variants, encoded);
      }
    }
    parts.push_back(std::move(variants));
  }
  if (hasTail) {
    parts.push_back(initialVariants(code.substr(code.size() - 1), active, true));
  }
  combineCodeVariants(parts, out);
}

std::vector<std::string> fuzzyPriorityCodes(const std::string &code,
                                            const std::string &schemaId,
                                            const std::set<std::string> &fuzzyIds) {
  if (code.empty()) return {};
  const std::set<std::string> active = normalizeFuzzyIds(fuzzyIds);
  if (active.empty()) return {code};
  std::vector<std::string> out;
  out.push_back(code);
  if (isDoubleSchema(schemaId)) {
    expandDoubleFuzzyCodes(code, schemaId, active, &out);
  } else {
    expandFullFuzzyCodes(code, active, &out);
  }
  return out;
}

std::string fileStamp(const std::filesystem::path &path) {
  std::error_code error;
  const auto size = std::filesystem::file_size(path, error);
  if (error) {
    return "-";
  }
  const auto mtime = std::filesystem::last_write_time(path, error);
  const auto ticks =
      error ? 0 : static_cast<long long>(mtime.time_since_epoch().count());
  return std::to_string(size) + "@" + std::to_string(ticks);
}

std::string dirStamp(const std::string &dir) {
  if (dir.empty()) {
    return {};
  }
  const std::filesystem::path root = utf8Path(dir);
  return fileStamp(root / "user_words.txt") + "|" +
         fileStamp(root / "learned.txt") + "|" +
         fileStamp(root / "dicts.tsv");
}

bool isValidCandidateWord(const Candidate &item) {
  if (item.text.empty() || isEmoji(item.text)) {
    return false;
  }
  for (const std::string &ch : utf8Split(item.text)) {
    if (isLatinAlpha(utf8Codepoint(ch))) {
      return false;
    }
  }
  return true;
}

std::string utf8Slice(const std::vector<std::string> &chars, size_t begin,
                      size_t end) {
  std::string out;
  for (size_t i = begin; i < end && i < chars.size(); ++i) {
    out += chars[i];
  }
  return out;
}

std::vector<std::filesystem::path> userDictFiles(
    const std::filesystem::path &root) {
  namespace fs = std::filesystem;
  std::vector<fs::path> files;
  files.push_back(root / "user_words.txt");
  files.push_back(root / "learned.txt");
  // 只收导入的用户词库（source = user）；下载的分类词库不该置顶
  std::set<std::string> userDictIds;
  bool hasManifest = false;
  {
    std::ifstream manifest(root / "dicts.tsv");
    if (manifest) {
      hasManifest = true;
      std::string line;
      while (std::getline(manifest, line)) {
        if (!line.empty() && line.back() == '\r') {
          line.pop_back();
        }
        const std::vector<std::string> fields = split(line, '\t');
        if (fields.size() >= 5 && fields[4] == "user") {
          userDictIds.insert(fields[0]);
        }
      }
    }
  }
  std::error_code error;
  const fs::path dicts = root / "dicts";
  if (fs::is_directory(dicts, error)) {
    for (const fs::directory_entry &entry : fs::directory_iterator(dicts, error)) {
      if (!entry.is_regular_file(error) || entry.path().extension() != ".txt") {
        continue;
      }
      const std::string id = pathToUtf8(entry.path().stem());
      // 没有清单文件时按老样子全读
      if (hasManifest && userDictIds.count(id) == 0) {
        continue;
      }
      files.push_back(entry.path());
    }
  }
  return files;
}

bool removeWordFromFile(const std::filesystem::path &file,
                        const std::string &word) {
  std::ifstream in(file, std::ios::binary);
  if (!in) {
    return false;
  }
  std::vector<std::string> kept;
  bool changed = false;
  std::string line;
  while (std::getline(in, line)) {
    std::string trimmed = line;
    if (!trimmed.empty() && trimmed.back() == '\r') {
      trimmed.pop_back();
    }
    if (!trimmed.empty() && trimmed[0] != '#') {
      const size_t tab = trimmed.find('\t');
      if (tab != std::string::npos && trimmed.substr(0, tab) == word) {
        changed = true;
        continue;
      }
    }
    kept.push_back(std::move(line));
  }
  in.close();
  if (!changed) {
    return false;
  }
  std::ofstream out(file, std::ios::binary | std::ios::trunc);
  if (!out) {
    return false;
  }
  for (const std::string &item : kept) {
    out << item << '\n';
  }
  out.flush();
  return true;
}

}  // namespace

UserWords &UserWords::instance() {
  static UserWords words;
  return words;
}

void UserWords::reset() {
  entries_.clear();
  entryByKey_.clear();
  wordRefCount_.clear();
  index_.clear();
  recentlyLearned_.clear();
  lastUsedSec_.clear();
  lastRecentAt_ = 0;
  dir_.clear();
  stamp_.clear();
  lastStampCheckMs_ = 0;
  indexedSchema_.clear();
  loaded_ = false;
  indexReady_ = false;
}

void UserWords::load(const std::string &dir) {
  if (loaded_ && dir == dir_) {
    reloadIfChanged(/*force=*/true);
    return;
  }
  if (dir_ != dir) {
    recentlyLearned_.clear();
    lastUsedSec_.clear();
    lastRecentAt_ = 0;
  }
  dir_ = dir;
  loadFromDir(dir);
}

void UserWords::prepareIndex(const std::string &schemaId) {
  if (!loaded_ || schemaId.empty() || isWubiSchema(schemaId)) {
    return;
  }
  // 空闲预热时强制检测同步/外部写入导致的词库变动，避免首次按键同步重读大词表
  reloadIfChanged(/*force=*/true);
  if (!indexReady_ || indexedSchema_ != schemaId) {
    buildIndex(schemaId);
  }
}

void UserWords::reloadIfChanged(bool force) {
  if (dir_.empty()) {
    return;
  }
  const int64_t now = nowMs();
  if (!force && lastStampCheckMs_ != 0 &&
      now >= lastStampCheckMs_ &&
      (now - lastStampCheckMs_) < kStampCheckIntervalMs) {
    return;
  }
  lastStampCheckMs_ = now;
  const std::string current = dirStamp(dir_);
  if (current == stamp_) {
    return;
  }
  loadFromDir(dir_);
}

void UserWords::loadFromDir(const std::string &dir) {
  entries_.clear();
  entryByKey_.clear();
  wordRefCount_.clear();
  index_.clear();
  indexedSchema_.clear();
  indexReady_ = false;
  loaded_ = true;
  stamp_ = dirStamp(dir);
  lastStampCheckMs_ = nowMs();
  namespace fs = std::filesystem;
  const fs::path root = utf8Path(dir);
  loadRecentFile(root / "learned_recent.tsv", &lastUsedSec_, unixNowSec());
  const std::vector<fs::path> files = userDictFiles(root);

  uintmax_t totalBytes = 0;
  std::error_code szEc;
  for (const fs::path &file : files) {
    const auto sz = fs::file_size(file, szEc);
    if (!szEc) {
      totalBytes += sz;
    }
    szEc.clear();
  }
  const size_t estRows = std::max<size_t>(64, static_cast<size_t>(totalBytes / 24));
  entries_.reserve(estRows);
  entryByKey_.reserve(estRows);
  wordRefCount_.reserve(estRows);

  std::string keyBuf;
  keyBuf.reserve(64);
  for (const fs::path &file : files) {
    // 只有用户显式添加的 user_words.txt 走强置顶；导入的外部用户词库（如 rime_frost/搜狗备份）
    // 属于历史词频，和 learned.txt 一样走软前移，避免大词库里几十个单字强占首页并压死刚学到的字
    const bool explicitlyAdded = file == root / "user_words.txt";
    const bool isManualFile = explicitlyAdded;
    const bool isLearnedFile = (file.filename() == "learned.txt");
    readEntriesFileFast(file, [&](std::string_view word, std::string_view pinyin, int count) {
      std::string wordStr(word);
      const bool composable = explicitlyAdded ||
          (isLearnedFile && canCompose(wordStr, count, false));
      keyBuf.clear();
      keyBuf.append(word.data(), word.size());
      keyBuf.push_back('\t');
      keyBuf.append(pinyin.data(), pinyin.size());
      const auto found = entryByKey_.find(keyBuf);
      if (found != entryByKey_.end()) {
        Entry &existing = entries_[found->second];
        existing.count = std::max(existing.count, count);
        existing.manual = existing.manual || isManualFile;
        existing.composable = existing.composable || composable;
        return;
      }
      const auto slot = static_cast<uint32_t>(entries_.size());
      entryByKey_.emplace(keyBuf, slot);
      if (count > 0) {
        ++wordRefCount_[wordStr];
      }
      entries_.push_back(Entry{std::move(wordStr), std::string(pinyin.data(), pinyin.size()),
                               count, static_cast<int>(slot), isManualFile, composable});
    });
  }
}

bool UserWords::contains(const std::string &word) const {
  if (word.empty()) {
    return false;
  }
  const auto it = wordRefCount_.find(word);
  return it != wordRefCount_.end() && it->second > 0;
}

bool UserWords::hasRepeatedSelection(const std::string &word, const std::string &reading) const {
  const auto it = entryByKey_.find(word + '\t' + reading);
  if (it == entryByKey_.end()) return false;
  const auto &entry = entries_[it->second];
  return entry.composable && entry.count >= kSystemWordPromoteCount;
}

bool UserWords::isOneOffSentence(const std::string &word, const std::string &reading) const {
  const std::string key = word + '\t' + reading;
  const auto it = entryByKey_.find(key);
  if (it == entryByKey_.end()) return false;
  const auto &entry = entries_[it->second];
  return !entry.manual && entry.count == 1 && !recentlyLearned_.count(key);
}

void UserWords::upsert(const std::string &word, const std::string &pinyin,
                       int count, bool persist, bool manual) {
  if (word.empty() || pinyin.empty() || count <= 0) {
    return;
  }
  loaded_ = true;
  int finalCount = count;
  const std::string key = word + '\t' + pinyin;
  const auto found = entryByKey_.find(key);
  if (found != entryByKey_.end()) {
    Entry &entry = entries_[found->second];
    const bool wasPositive = entry.count > 0;
    entry.count = std::max(entry.count, count);
    entry.manual = entry.manual || manual;
    entry.composable = entry.composable || canCompose(word, count, manual);
    finalCount = entry.count;
    if (!wasPositive && entry.count > 0) {
      ++wordRefCount_[word];
    }
    // 已有条目只更新 count/manual，槽位不变，无需重建或改动码索引
  } else {
    const auto slot = static_cast<uint32_t>(entries_.size());
    entries_.push_back(
        Entry{word, pinyin, count, static_cast<int>(slot), manual,
              canCompose(word, count, manual)});
    entryByKey_.emplace(key, slot);
    ++wordRefCount_[word];
    // 增量写入当前方案索引，避免每次上屏新词触发全表重建
    if (indexReady_ && !indexedSchema_.empty()) {
      indexEntry(slot, indexedSchema_);
    }
  }
  if (persist && !dir_.empty()) {
    const std::filesystem::path learnedPath =
        utf8Path(dir_) / "learned.txt";
    std::error_code ec;
    std::filesystem::create_directories(learnedPath.parent_path(), ec);
    std::ofstream out(learnedPath, std::ios::binary | std::ios::app);
    if (out) {
      out << word << '\t' << pinyin << '\t' << finalCount << '\n';
      out.flush();
    }
    stamp_ = dirStamp(dir_);
    lastStampCheckMs_ = nowMs();
  }
}

bool UserWords::learn(const std::string &word, const std::string &code,
                      const std::string &schemaId, bool wasFirstSlot,
                      bool persist) {
  if (isWubiSchema(schemaId)) {
    return false;
  }
  const size_t charLen = utf8Length(word);
  if (charLen == 0 || hanCount(word) != static_cast<int>(charLen)) {
    return false;
  }
  reloadIfChanged();
  const std::string clean = codeFromInput(code);
  if (clean.empty()) {
    return false;
  }
  std::string pinyin;
  if (charLen == 1) {
    if (isDoubleSchema(schemaId)) {
      if (clean.size() != 2) {
        return false;
      }
      const auto syls = doublePinyinSyllablesOf(clean, schemaId);
      if (syls.empty()) {
        return false;
      }
      for (const std::string &s : syls) {
        if (WordSet::instance().hasReading(word, s)) {
          pinyin = s;
          break;
        }
      }
      if (pinyin.empty()) {
        pinyin = syls.front();
      }
    } else {
      if (!isValidSyllable(clean)) {
        return false;
      }
      pinyin = clean;
    }
  } else {
    if (isDoubleSchema(schemaId)) {
      if (clean.size() != charLen * 2) {
        return false;
      }
      const auto chars = utf8Split(word);
      std::vector<std::string> resolved;
      resolved.reserve(charLen);
      for (size_t i = 0; i < charLen; ++i) {
        const auto syls =
            doublePinyinSyllablesOf(clean.substr(i * 2, 2), schemaId);
        if (syls.empty()) {
          return false;
        }
        std::string chosen;
        for (const std::string &s : syls) {
          if (WordSet::instance().hasReading(chars[i], s)) {
            chosen = s;
            break;
          }
        }
        resolved.push_back(chosen.empty() ? syls.front() : chosen);
      }
      for (size_t i = 0; i < resolved.size(); ++i) {
        if (i > 0) pinyin += ' ';
        pinyin += resolved[i];
      }
    } else {
      const auto syls = splitFullPinyin(clean);
      if (syls.size() != charLen) {
        return false;
      }
      for (const std::string &s : syls) {
        if (!isValidSyllable(s)) {
          return false;
        }
      }
      for (size_t i = 0; i < syls.size(); ++i) {
        if (i > 0) pinyin += ' ';
        pinyin += syls[i];
      }
    }
  }
  return recordLearning(word, pinyin, wasFirstSlot, persist);
}

bool UserWords::learnPinyin(const std::string &word, const std::string &pinyin,
                            bool wasFirstSlot, bool persist) {
  const size_t charLen = utf8Length(word);
  if (charLen == 0 || hanCount(word) != static_cast<int>(charLen)) {
    return false;
  }
  reloadIfChanged();
  const std::vector<std::string> syllables = splitPinyin(pinyin);
  if (syllables.size() != charLen) {
    return false;
  }
  std::string normalized;
  for (size_t i = 0; i < syllables.size(); ++i) {
    if (!isValidSyllable(syllables[i])) {
      return false;
    }
    if (i > 0) normalized.push_back(' ');
    normalized += syllables[i];
  }
  return recordLearning(word, normalized, wasFirstSlot, persist);
}

bool UserWords::hasCompetingEntry(const std::string &word,
                                  const std::string &pinyin) const {
  const std::vector<std::string> syllables = splitPinyin(pinyin);
  if (indexReady_ && !indexedSchema_.empty() && !syllables.empty()) {
    const bool doublePinyin = isDoubleSchema(indexedSchema_);
    const bool valid = std::all_of(
        syllables.begin(), syllables.end(),
        [](const std::string &s) { return isValidSyllable(s); });
    std::string code;
    if (doublePinyin) {
      code = doubleCode(syllables, indexedSchema_);
    } else {
      for (const std::string &s : syllables) {
        code += s;
      }
    }
    std::vector<std::string> keys;
    if (!code.empty()) {
      keys.push_back(code);
      if (syllables.size() >= 2 && valid) {
        if (doublePinyin) {
          if (code.size() == syllables.size() * 2) {
            keys.push_back(code.substr(0, code.size() - 1));
          }
        } else {
          const std::string initial = syllableInitial(syllables.back());
          if (!initial.empty()) {
            std::string prefix;
            for (size_t k = 0; k + 1 < syllables.size(); ++k) {
              prefix += syllables[k];
            }
            const char head = initial[0];
            const bool mayFormSyllable = head == 'n' || head == 'g' || head == 'r';
            const std::string first = prefix + initial.substr(0, 1);
            if (first != code && (!mayFormSyllable || !strictSplits(first))) {
              keys.push_back(first);
            }
            if (initial.size() > 1) {
              const std::string whole = prefix + initial;
              if (whole != code && whole != first) {
                keys.push_back(whole);
              }
            }
          }
        }
      }
    }
    for (const std::string &key : keys) {
      const auto found = index_.find(key);
      if (found == index_.end()) continue;
      for (const uint32_t slot : found->second) {
        const Entry &e = entries_[slot];
        if (e.count > 0 && e.word != word &&
            utf8Length(e.word) == syllables.size()) {
          return true;
        }
      }
    }
  }
  const std::string lastInit =
      syllables.size() >= 2 ? syllableInitial(syllables.back()) : std::string();
  const char lastHead =
      !lastInit.empty() ? lastInit[0]
                        : (syllables.size() >= 2 && !syllables.back().empty()
                               ? syllables.back()[0]
                               : '\0');
  for (const Entry &e : entries_) {
    if (e.count <= 0 || e.word == word) {
      continue;
    }
    if (e.pinyin == pinyin) {
      return true;
    }
    // 即使索引尚未构建，也检查共享前缀桶的竞争词（如 shi hou vs shi he 共享双拼 uih / 全拼 shih）
    if (syllables.size() >= 2 && utf8Length(e.word) == syllables.size() &&
        lastHead != '\0') {
      const std::vector<std::string> eSyls = splitPinyin(e.pinyin);
      if (eSyls.size() == syllables.size()) {
        bool prefixSame = true;
        for (size_t k = 0; k + 1 < syllables.size(); ++k) {
          if (eSyls[k] != syllables[k]) {
            prefixSame = false;
            break;
          }
        }
        if (prefixSame && !eSyls.back().empty()) {
          const std::string eInit = syllableInitial(eSyls.back());
          const char eHead = !eInit.empty() ? eInit[0] : eSyls.back()[0];
          if (eHead == lastHead) {
            return true;
          }
        }
      }
    }
  }
  return false;
}

bool UserWords::shouldApplyPersonalBoost(const Entry &entry) const {
  return entry.count > 0 && !entry.word.empty();
}

bool UserWords::recordLearning(const std::string &word,
                               const std::string &pinyin,
                               bool wasFirstSlot, bool persist) {
  const size_t charLen = utf8Length(word);
  if (charLen == 0 || pinyin.empty()) {
    return false;
  }
  if (wasFirstSlot && !contains(word) && !hasCompetingEntry(word, pinyin)) {
    return false;
  }
  int currentCount = 0;
  const auto found = entryByKey_.find(word + '\t' + pinyin);
  if (found != entryByKey_.end()) {
    currentCount = entries_[found->second].count;
  }
  const int64_t now = nowMs();
  const int64_t recentStamp = (now > lastRecentAt_) ? now : (lastRecentAt_ + 1);
  lastRecentAt_ = recentStamp;
  // 主动选非首选单字时至少记到 2 次，立即可参与整句组词（不会置顶单字首选）
  const int nextCount =
      (charLen == 1 && currentCount == 0) ? 2 : (currentCount + 1);
  upsert(word, pinyin, nextCount, persist, /*manual=*/false);
  // 按「词\t拼音」分读音记录 30 分钟热槽，防止 na -> 哪 污染 ne -> 哪
  recentlyLearned_[word + '\t' + pinyin] = recentStamp;
  const int64_t secNow = unixNowSec();
  if (secNow > 0) {
    lastUsedSec_[word] = secNow;
    if (persist && !dir_.empty()) {
      const std::filesystem::path recentPath =
          utf8Path(dir_) / "learned_recent.tsv";
      std::error_code ec;
      std::filesystem::create_directories(recentPath.parent_path(), ec);
      std::ofstream out(recentPath, std::ios::binary | std::ios::app);
      if (out) {
        out << word << '\t' << secNow << '\n';
        out.flush();
      }
    }
  }
  return true;
}

void UserWords::remove(const std::string &word, bool persist) {
  if (word.empty()) {
    return;
  }
  const std::string keyPrefix = word + '\t';
  for (auto it = recentlyLearned_.begin(); it != recentlyLearned_.end();) {
    if (it->first == word || it->first.rfind(keyPrefix, 0) == 0) {
      it = recentlyLearned_.erase(it);
    } else {
      ++it;
    }
  }
  lastUsedSec_.erase(word);
  entries_.erase(
      std::remove_if(entries_.begin(), entries_.end(),
                     [&word](const Entry &e) { return e.word == word; }),
      entries_.end());
  entryByKey_.clear();
  wordRefCount_.clear();
  entryByKey_.reserve(entries_.size());
  wordRefCount_.reserve(entries_.size());
  for (size_t i = 0; i < entries_.size(); ++i) {
    entryByKey_.emplace(entries_[i].word + '\t' + entries_[i].pinyin,
                        static_cast<uint32_t>(i));
    if (entries_[i].count > 0) {
      ++wordRefCount_[entries_[i].word];
    }
  }
  indexReady_ = false;
  if (persist && !dir_.empty()) {
    bool anyChanged = false;
    const std::filesystem::path root = utf8Path(dir_);
    for (const std::filesystem::path &file : userDictFiles(root)) {
      if (removeWordFromFile(file, word)) {
        anyChanged = true;
      }
    }
    removeWordFromFile(root / "learned_recent.tsv", word);
    if (anyChanged) {
      stamp_ = dirStamp(dir_);
      lastStampCheckMs_ = nowMs();
    }
  }
}

void UserWords::indexEntry(uint32_t slot, const std::string &schemaId) {
  const bool doublePinyin = isDoubleSchema(schemaId);
  const std::vector<std::string> syllables = splitPinyin(entries_[slot].pinyin);
  if (syllables.empty()) {
    return;
  }
  const bool valid = std::all_of(
      syllables.begin(), syllables.end(),
      [](const std::string &s) { return isValidSyllable(s); });
  std::string code;
  if (doublePinyin) {
    code = doubleCode(syllables, schemaId);
  } else {
    for (const std::string &syllable : syllables) {
      code += syllable;
    }
  }
  if (code.empty()) {
    return;
  }
  index_[code].push_back(slot);
  if (syllables.size() < 2 || !valid) {
    return;
  }
  if (doublePinyin) {
    if (code.size() == syllables.size() * 2) {
      index_[code.substr(0, code.size() - 1)].push_back(slot);
    }
    return;
  }
  const std::string initial = syllableInitial(syllables.back());
  if (initial.empty()) {
    return;
  }
  std::string prefix;
  for (size_t k = 0; k + 1 < syllables.size(); ++k) {
    prefix += syllables[k];
  }
  const char head = initial[0];
  const bool mayFormSyllable = head == 'n' || head == 'g' || head == 'r';
  const std::string first = prefix + initial.substr(0, 1);
  if (first != code && (!mayFormSyllable || !strictSplits(first))) {
    index_[first].push_back(slot);
  }
  if (initial.size() > 1) {
    const std::string whole = prefix + initial;
    if (whole != code && whole != first) {
      index_[whole].push_back(slot);
    }
  }
}

void UserWords::buildIndex(const std::string &schemaId) {
  index_.clear();
  index_.reserve(entries_.size() * 2);
  indexedSchema_ = schemaId;
  indexReady_ = true;
  for (size_t i = 0; i < entries_.size(); ++i) {
    indexEntry(static_cast<uint32_t>(i), schemaId);
  }
}

std::string UserWords::pinyinFor(const std::string &word,
                                 const std::string &input,
                                 const std::string &schemaId,
                                 const std::set<std::string> &fuzzyIds) {
  if (word.empty() || !loaded_ || schemaId.empty() || isWubiSchema(schemaId)) {
    return {};
  }
  reloadIfChanged();
  if (!indexReady_ || indexedSchema_ != schemaId) {
    buildIndex(schemaId);
  }
  const std::string rawCode = codeFromInput(input);
  const std::string code =
      isDoubleSchema(schemaId) ? rawCode : canonicalFullPinyin(rawCode);
  if (!code.empty()) {
    const std::vector<std::string> codes =
        fuzzyPriorityCodes(code, schemaId, fuzzyIds);
    for (const std::string &candidateCode : codes) {
      const auto found = index_.find(candidateCode);
      if (found == index_.end()) continue;
      for (const uint32_t slot : found->second) {
        const Entry &entry = entries_[slot];
        if (entry.count > 0 && entry.word == word && !entry.pinyin.empty()) {
          return entry.pinyin;
        }
      }
    }
  }
  for (const Entry &entry : entries_) {
    if (entry.count > 0 && entry.word == word && !entry.pinyin.empty()) {
      return entry.pinyin;
    }
  }
  return {};
}

double UserWords::personalScoreOf(int count, int64_t lastUsedSec,
                                  int64_t nowSec) {
  const double c = static_cast<double>(std::max(0, count));
  const double base = std::log1p(c);
  if (lastUsedSec <= 0 || nowSec <= 0) {
    return base;
  }
  const int64_t age = nowSec - lastUsedSec;
  if (age < 0 || age > kWarmMaxAgeSec) {
    return base;
  }
  // 按累计次数平滑置信阻尼（单次轻触略低于多次确认，避免偶发点击长期霸榜）
  const double confidence = (c + 0.3) / (c + 0.4);
  const double warm =
      kWarmBoostMax * confidence *
      std::pow(0.5, static_cast<double>(age) / kWarmHalfLifeSec);
  return base + warm;
}

std::vector<UserWords::PriorityCandidate> UserWords::priorityEntriesFor(
    const std::string &input, const std::string &schemaId,
    const std::set<std::string> &fuzzyIds) {
  if (isWubiSchema(schemaId)) {
    return {};
  }
  reloadIfChanged();
  return priorityEntriesForNoReload(input, schemaId, fuzzyIds);
}

std::vector<std::string> UserWords::priorityFor(
    const std::string &input, const std::string &schemaId,
    const std::set<std::string> &fuzzyIds) {
  if (isWubiSchema(schemaId)) {
    return {};
  }
  reloadIfChanged();
  return priorityForNoReload(input, schemaId, fuzzyIds);
}

std::vector<UserWords::PriorityCandidate> UserWords::priorityEntriesForNoReload(
    const std::string &input, const std::string &schemaId,
    const std::set<std::string> &fuzzyIds, bool forComposition) {
  if (!loaded_ || schemaId.empty() || isWubiSchema(schemaId)) {
    return {};
  }
  if (!indexReady_ || indexedSchema_ != schemaId) {
    buildIndex(schemaId);
  }
  const std::string rawCode = codeFromInput(input);
  const std::string code =
      isDoubleSchema(schemaId) ? rawCode : canonicalFullPinyin(rawCode);
  if (code.empty()) {
    return {};
  }
  const bool doublePinyin = isDoubleSchema(schemaId);
  const auto fullCodeOf = [&](const Entry &e) -> std::string {
    const std::vector<std::string> syls = splitPinyin(e.pinyin);
    if (syls.empty()) return {};
    if (doublePinyin) {
      return doubleCode(syls, schemaId);
    }
    std::string out;
    for (const std::string &s : syls) {
      out += s;
    }
    return out;
  };
  const std::vector<std::string> codes =
      fuzzyPriorityCodes(code, schemaId, fuzzyIds);
  std::vector<uint32_t> bucket;
  std::set<std::string> exactWords;
  std::set<std::string> completeCodeWords;
  for (size_t i = 0; i < codes.size(); ++i) {
    const auto found = index_.find(codes[i]);
    if (found == index_.end()) continue;
    for (const uint32_t slot : found->second) {
      const Entry &entry = entries_[slot];
      if (forComposition && !entry.composable) {
        continue;
      }
      if (!shouldApplyPersonalBoost(entry)) {
        continue;
      }
      bucket.push_back(slot);
      if (i == 0) exactWords.insert(entry.word);
      if (fullCodeOf(entry) == codes[i]) {
        completeCodeWords.insert(entry.word);
      }
    }
  }
  if (bucket.empty()) {
    return {};
  }
  const int64_t now = std::max(nowMs(), lastRecentAt_);
  const int64_t nowSec = unixNowSec();
  const auto recentAtOf = [&](const Entry &e) -> int64_t {
    if (forComposition || e.manual) return 0;
    const auto it = recentlyLearned_.find(e.word + '\t' + e.pinyin);
    if (it == recentlyLearned_.end()) return 0;
    const int64_t age = now - it->second;
    if (age < 0 || age > kRecentWindowMs) return 0;
    return it->second;
  };
  const auto scoreOf = [&](const Entry &e) -> double {
    if (e.manual) {
      return std::log1p(static_cast<double>(std::max(0, e.count)));
    }
    int64_t ts = 0;
    const auto it = lastUsedSec_.find(e.word);
    if (it != lastUsedSec_.end()) {
      // learned_recent.tsv 保持 2 列以兼容 Sync v2.1；但禁止将主读音的跨重启余温泄漏给罕见多音字读法
      const bool isRareSinglePolyphone =
          utf8Length(e.word) == 1 && WordSet::instance().loaded() &&
          WordSet::instance().isRarePolyphoneReading(e.word, e.pinyin);
      if (!isRareSinglePolyphone) {
        ts = it->second;
      }
    }
    return personalScoreOf(e.count, ts, nowSec);
  };
  // 主序严格按手动置顶 -> 长期分(对数词频+受限余温) -> 累计次数 -> 近期时间(仅作同分打破器)，
  // 不再用 30 分钟热槽无条件压死历史高频词（热槽严格降级到第 2 位）
  std::sort(bucket.begin(), bucket.end(),
            [&](uint32_t left, uint32_t right) {
              const Entry &a = entries_[left];
              const Entry &b = entries_[right];
              if (a.manual != b.manual) {
                return a.manual;
              }
              const double scoreA = scoreOf(a);
              const double scoreB = scoreOf(b);
              if (std::fabs(scoreA - scoreB) > kScoreEpsilon) {
                return scoreA > scoreB;
              }
              if (a.count != b.count) {
                return a.count > b.count;
              }
              const int64_t recA = recentAtOf(a);
              const int64_t recB = recentAtOf(b);
              if (recA != recB) {
                return recA > recB;
              }
              const bool exactA = exactWords.count(a.word) > 0;
              const bool exactB = exactWords.count(b.word) > 0;
              if (exactA != exactB) {
                return exactA;
              }
              return a.order < b.order;
            });
  std::vector<PriorityCandidate> result;
  result.reserve(bucket.size());
  std::set<std::string> shown;
  for (const uint32_t index : bucket) {
    const Entry &entry = entries_[index];
    if (shown.insert(entry.word).second) {
      const bool isComplete = completeCodeWords.count(entry.word) > 0;
      result.push_back(PriorityCandidate{
          entry.word, entry.count, entry.manual, recentAtOf(entry),
          scoreOf(entry), isComplete});
    }
  }
  // 30 分钟热槽降级到自动学习段的第 2 位（首位永远留给长期最高分守擂词），且仅在完整编码命中时生效
  if (!forComposition) {
    size_t firstAuto = 0;
    while (firstAuto < result.size() && result[firstAuto].manual) {
      ++firstAuto;
    }
    if (result.size() > firstAuto + 1) {
      size_t bestHot = result.size();
      int64_t bestRecent = 0;
      for (size_t k = firstAuto + 1; k < result.size(); ++k) {
        if (result[k].exactMatch && result[k].recentAt > bestRecent) {
          bestRecent = result[k].recentAt;
          bestHot = k;
        }
      }
      if (bestHot < result.size() && bestHot > firstAuto + 1) {
        PriorityCandidate hot = std::move(result[bestHot]);
        result.erase(result.begin() + static_cast<std::ptrdiff_t>(bestHot));
        result.insert(
            result.begin() + static_cast<std::ptrdiff_t>(firstAuto + 1),
            std::move(hot));
      }
    }
  }
  return result;
}

std::vector<std::string> UserWords::priorityForNoReload(
    const std::string &input, const std::string &schemaId,
    const std::set<std::string> &fuzzyIds, bool forComposition) {
  const auto entries =
      priorityEntriesForNoReload(input, schemaId, fuzzyIds, forComposition);
  std::vector<std::string> result;
  result.reserve(entries.size());
  for (const auto &entry : entries) {
    result.push_back(entry.word);
  }
  return result;
}

std::pair<std::string, int> UserWords::topSingleCharFor(
    const std::string &code, const std::string &schemaId,
    const std::set<std::string> &fuzzyIds) {
  const std::string lookupCode =
      isDoubleSchema(schemaId) ? code : canonicalFullPinyin(code);
  const std::vector<std::string> codes =
      fuzzyPriorityCodes(lookupCode, schemaId, fuzzyIds);
  std::string bestWord;
  int bestCount = 0;
  bool bestExact = false;
  int bestOrder = 0;
  for (size_t i = 0; i < codes.size(); ++i) {
    const auto found = index_.find(codes[i]);
    if (found == index_.end()) continue;
    const bool exact = (i == 0);
    for (const uint32_t slot : found->second) {
      const Entry &entry = entries_[slot];
      if (!entry.composable || utf8Length(entry.word) != 1 ||
          splitPinyin(entry.pinyin).size() != 1) {
        continue;
      }
      if (bestWord.empty() || entry.count > bestCount ||
          (entry.count == bestCount && exact && !bestExact) ||
          (entry.count == bestCount && exact == bestExact &&
           entry.order < bestOrder)) {
        bestWord = entry.word;
        bestCount = entry.count;
        bestExact = exact;
        bestOrder = entry.order;
      }
    }
  }
  return {bestWord, bestCount};
}

std::vector<std::string> UserWords::sentenceWordsFor(
    const std::string &input, const std::string &schemaId,
    const std::set<std::string> &fuzzyIds, const Candidates &raw,
    const std::function<Candidates(const std::string &)> &probe) {
  if (isWubiSchema(schemaId)) {
    return {};
  }
  reloadIfChanged();
  if (!loaded_ || schemaId.empty()) {
    return {};
  }
  if (!indexReady_ || indexedSchema_ != schemaId) {
    buildIndex(schemaId);
  }
  const std::string rawCode = codeFromInput(input);
  const std::string code =
      isDoubleSchema(schemaId) ? rawCode : canonicalFullPinyin(rawCode);
  if (code.empty()) {
    return {};
  }
  std::vector<std::string> segs;
  if (isDoubleSchema(schemaId)) {
    if (code.size() < 4 || code.size() % 2 != 0) {
      return {};
    }
    segs.reserve(code.size() / 2);
    for (size_t i = 0; i < code.size(); i += 2) {
      segs.push_back(code.substr(i, 2));
    }
  } else {
    segs = splitFullPinyin(code);
    if (segs.size() < 2) {
      return {};
    }
    for (const std::string &s : segs) {
      if (!isValidSyllable(s)) {
        return {};
      }
    }
  }
  const size_t n = segs.size();
  std::string firstFull;
  for (const Candidate &item : raw) {
    if (isValidCandidateWord(item) && utf8Length(item.text) == n) {
      firstFull = item.text;
      break;
    }
  }
  // 系统词典已有与整串等长的现成词（如「疫苗」「一秒」「中国」）时，不拿拼句盖掉它
  const auto &dict = WordSet::instance();
  const auto &variants = HanVariant::instance();
  const std::string simplified = variants.toSimplified(firstFull);
  if (!firstFull.empty() && dict.contains(simplified)) {
    return {};
  }
  const std::vector<std::string> firstFullChars = utf8Split(firstFull);
  const auto simplifiedChars = utf8Split(simplified);

  const auto joinSegs = [&segs](size_t begin, size_t end) {
    std::string out;
    for (size_t i = begin; i < end && i < segs.size(); ++i) {
      out += segs[i];
    }
    return out;
  };

  const auto topUserPhrase = [this, &schemaId, &fuzzyIds, n](
                                 const std::string &spanCode,
                                 size_t expectedLen) -> std::string {
    for (const std::string &word :
         priorityForNoReload(spanCode, schemaId, fuzzyIds, expectedLen < n)) {
      if (utf8Length(word) == expectedLen) {
        return word;
      }
    }
    return {};
  };

  // 用户词库里已经有整串等长的现成词时，直接走整词置顶，不再额外拆字拼句
  if (!topUserPhrase(code, n).empty()) {
    return {};
  }

  const auto resolveSpan = [&](size_t begin, size_t end) -> std::string {
    const size_t len = end - begin;
    if (len == 0 || len >= n) {
      return {};
    }
    // 已有完整组句时，沿用原句上下文。单独重查左右两段会把「我想来」改成「我向来」。
    if (firstFullChars.size() == n) {
      return utf8Slice(firstFullChars, begin, end);
    }
    const std::string spanCode = joinSegs(begin, end);
    if (len >= 2) {
      const std::string userWord = topUserPhrase(spanCode, len);
      if (!userWord.empty()) {
        return userWord;
      }
    }
    if (begin == 0) {
      for (const Candidate &item : raw) {
        if (isValidCandidateWord(item) && utf8Length(item.text) == len) {
          return item.text;
        }
      }
    }
    if (probe) {
      for (const Candidate &item : probe(spanCode)) {
        if (isValidCandidateWord(item) && utf8Length(item.text) == len) {
          return item.text;
        }
      }
    }
    return {};
  };

  // 标出词内边界，避免一个局部命中拆掉前后的整词（如「试试看」）。
  std::vector<bool> insideWord(n + 1, false);
  if (simplifiedChars.size() == n) {
    for (size_t begin = 0; begin < n; ++begin) {
      std::string word = simplifiedChars[begin];
      for (size_t end = begin + 1; end < n && end < begin + 8; ++end) {
        word += simplifiedChars[end];
        if (dict.contains(word) || contains(word)) {
          std::fill(insideWord.begin() + begin + 1, insideWord.begin() + end + 1, true);
        }
      }
    }
  }
  const bool tailBoundInDict = insideWord[n - 1];

  std::vector<std::string> results;
  if (!tailBoundInDict) {
    const auto [userTail, userCount] =
        topSingleCharFor(segs[n - 1], schemaId, fuzzyIds);
    const std::string sysTail =
        simplifiedChars.size() == n ? simplifiedChars.back() : std::string();
    const int sysWeight = dict.weightOf(sysTail);
    const bool strongEnough = dict.loaded()
                                  ? (userCount >= 1 && userCount * 5000LL > sysWeight &&
                                     (sysWeight < 10000 || dict.weightOf(userTail) >= sysWeight))
                                  : (userCount >= 2);
    if (!userTail.empty() && userTail != sysTail && strongEnough) {
      const std::string headWord = resolveSpan(0, n - 1);
      if (!headWord.empty() && utf8Length(headWord) == n - 1) {
        appendUniqueCode(&results, headWord + userTail);
      }
    }
  }

  if (n >= 3) {
    // 句尾命中词典外多音节用户词（如「我不认识李织烟」里的「李织烟」）
    for (size_t splitAt = 1; splitAt + 2 <= n; ++splitAt) {
      if (insideWord[splitAt]) continue;
      const size_t suffixLen = n - splitAt;
      const std::string userSuffix =
          topUserPhrase(joinSegs(splitAt, n), suffixLen);
      if (userSuffix.empty() || WordSet::instance().contains(userSuffix)) {
        continue;
      }
      const std::string headWord = resolveSpan(0, splitAt);
      if (!headWord.empty() && utf8Length(headWord) == splitAt) {
        appendUniqueCode(&results, headWord + userSuffix);
      }
    }
    // 句首命中多音节用户词（如「不对喵 / 不对秒」里的「不对」，或「李织烟说的」）
    for (size_t prefixLen = n - 1; prefixLen >= 2; --prefixLen) {
      if (insideWord[prefixLen]) continue;
      const std::string userPrefix =
          topUserPhrase(joinSegs(0, prefixLen), prefixLen);
      if (userPrefix.empty()) {
        continue;
      }
      const size_t rem = n - prefixLen;
      if (rem == 1) {
        if (firstFullChars.size() == n) {
          appendUniqueCode(&results, userPrefix + firstFullChars[n - 1]);
        }
      } else if (!WordSet::instance().contains(userPrefix)) {
        const std::string tailWord = resolveSpan(prefixLen, n);
        if (!tailWord.empty() && utf8Length(tailWord) == rem) {
          appendUniqueCode(&results, userPrefix + tailWord);
        }
      }
    }
    // 句中命中词典外多音节用户词
    for (size_t begin = 1; begin + 2 < n; ++begin) {
      if (insideWord[begin]) continue;
      for (size_t end = n - 1; end >= begin + 2; --end) {
        if (insideWord[end]) continue;
        const std::string userMid =
            topUserPhrase(joinSegs(begin, end), end - begin);
        if (userMid.empty() || WordSet::instance().contains(userMid)) {
          continue;
        }
        const std::string headWord = resolveSpan(0, begin);
        const std::string tailWord = resolveSpan(end, n);
        if (!headWord.empty() && utf8Length(headWord) == begin &&
            !tailWord.empty() && utf8Length(tailWord) == n - end) {
          appendUniqueCode(&results, headWord + userMid + tailWord);
        }
      }
    }
  }
  results.erase(std::remove(results.begin(), results.end(), firstFull), results.end());
  return results;
}

}  // namespace zg
