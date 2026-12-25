#include "core/typing_stats.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <system_error>

#include "core/paths.h"
#include "core/text.h"

namespace zg {
namespace {

constexpr int kMaxBatches = 3;
constexpr const char *kCommittedPrefix = "committed\t";

const char *const kLevelTitles[] = {
    "拾光", "初笔", "落笔", "成句", "成段", "成篇", "行文", "挥毫", "行云",
    "流水", "龙蛇", "倚马", "得心", "触类", "心手", "炉火", "游刃", "相忘",
    "妙笔", "出神", "珠玑", "惊风", "泉涌", "一挥", "落墨", "点画", "有神",
    "生云", "生风", "云烟", "千川", "星河", "流光", "长庚", "启明", "月华",
    "皎月", "天光", "星屑", "云汉", "银河", "折光", "凝晖", "清辉", "晢珖",
    "忘形", "无我", "空明", "万象", "无垠",
};
constexpr int kLevelCount =
    static_cast<int>(sizeof(kLevelTitles) / sizeof(kLevelTitles[0]));
constexpr int kLevelChars = 800;

int charsForLevel(int number) {
  if (number <= 1) {
    return 0;
  }
  const int64_t step = static_cast<int64_t>(number - 1);
  return static_cast<int>(step * step * kLevelChars);
}

std::string replaceTabs(const std::string &text) {
  std::string out = text;
  for (char &ch : out) {
    if (ch == '\t' || ch == '\n' || ch == '\r') {
      ch = ' ';
    }
  }
  return out;
}

bool isWhitespaceRune(const std::string &ch) {
  if (ch.empty()) {
    return true;
  }
  if (ch.size() == 1) {
    const unsigned char c = static_cast<unsigned char>(ch[0]);
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\v' ||
           c == '\f';
  }
  const uint32_t cp = utf8Codepoint(ch);
  return cp == 0x3000 || cp == 0x00A0;
}

std::vector<std::pair<std::string, int>> sortStringCounts(
    const std::map<std::string, int> &counts, int limit) {
  if (limit <= 0 || counts.empty()) {
    return {};
  }
  std::vector<std::pair<std::string, int>> items(counts.begin(), counts.end());
  std::sort(items.begin(), items.end(),
            [](const auto &a, const auto &b) {
              if (a.second != b.second) {
                return a.second > b.second;
              }
              return a.first < b.first;
            });
  if (static_cast<int>(items.size()) > limit) {
    items.resize(static_cast<size_t>(limit));
  }
  return items;
}

std::vector<std::pair<KeyPair, int>> sortTypoCounts(
    const std::map<KeyPair, int> &counts, int limit) {
  if (limit <= 0 || counts.empty()) {
    return {};
  }
  std::vector<std::pair<KeyPair, int>> items(counts.begin(), counts.end());
  std::sort(items.begin(), items.end(),
            [](const auto &a, const auto &b) {
              if (a.second != b.second) {
                return a.second > b.second;
              }
              return a.first < b.first;
            });
  if (static_cast<int>(items.size()) > limit) {
    items.resize(static_cast<size_t>(limit));
  }
  return items;
}

bool parseTouchPoint(const std::string &token, TouchPoint *out) {
  const size_t comma = token.find(',');
  if (comma == std::string::npos || comma == 0 || comma + 1 >= token.size()) {
    return false;
  }
  char *endX = nullptr;
  char *endY = nullptr;
  const long x = std::strtol(token.substr(0, comma).c_str(), &endX, 10);
  const long y = std::strtol(token.substr(comma + 1).c_str(), &endY, 10);
  if ((endX && *endX != '\0') || (endY && *endY != '\0')) {
    return false;
  }
  if (x < 0 || x > TouchPoint::kScale || y < 0 || y > TouchPoint::kScale) {
    return false;
  }
  out->x = static_cast<int>(x);
  out->y = static_cast<int>(y);
  return true;
}

bool writeFileAtomically(const std::string &path, const std::string &content) {
  const std::filesystem::path fsPath = utf8Path(path);
  const std::filesystem::path parent = fsPath.parent_path();
  if (!parent.empty()) {
    std::error_code ec;
    std::filesystem::create_directories(parent, ec);
  }
  const std::filesystem::path tempPath = utf8Path(path + ".tmp");
  {
    std::ofstream output(tempPath, std::ios::binary | std::ios::trunc);
    if (!output) {
      return false;
    }
    output.write(content.data(), static_cast<std::streamsize>(content.size()));
    if (!output.good()) {
      std::error_code ec;
      std::filesystem::remove(tempPath, ec);
      return false;
    }
  }
#ifdef _WIN32
  if (!MoveFileExW(tempPath.c_str(), fsPath.c_str(),
                   MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
    std::error_code ec;
    std::filesystem::remove(tempPath, ec);
    return writeFile(path, content);
  }
#else
  std::error_code ec;
  std::filesystem::rename(tempPath, fsPath, ec);
  if (ec) {
    std::filesystem::remove(tempPath, ec);
    return writeFile(path, content);
  }
#endif
  return true;
}

struct NamedDeviceEntry {
  std::string name;
  DeviceTypingStats stats;
};

std::map<DeviceKey, DeviceTypingStats> normalizeDeviceEntries(
    const std::vector<NamedDeviceEntry> &entries, bool preferLaterName) {
  std::map<std::string, NamedDeviceEntry> byIdentity;
  for (const auto &raw : entries) {
    const std::string name = trim(replaceTabs(raw.name));
    DeviceTypingStats stats = raw.stats;
    stats.committed = std::max(0, stats.committed);
    stats.keystrokes = std::max(0, stats.keystrokes);
    stats.typingMs = std::max<int64_t>(0, stats.typingMs);
    stats.deletes = std::max(0, stats.deletes);
    stats.commits = std::max(0, stats.commits);
    stats.deviceId = trim(replaceTabs(stats.deviceId));
    if (name.empty() || stats.isEmpty()) {
      continue;
    }
    const std::string groupKey =
        !stats.deviceId.empty() ? ("id:" + stats.deviceId) : ("name:" + name);
    auto it = byIdentity.find(groupKey);
    if (it == byIdentity.end()) {
      byIdentity.emplace(groupKey, NamedDeviceEntry{name, std::move(stats)});
    } else {
      const std::string keepName =
          preferLaterName
              ? name
              : (it->second.stats.committed > stats.committed ? it->second.name
                                                              : name);
      it->second.stats = it->second.stats.plus(stats);
      it->second.name = keepName;
    }
  }

  std::map<DeviceKey, DeviceTypingStats> out;
  for (auto &kv : byIdentity) {
    const DeviceKey key{kv.second.name, kv.second.stats.deviceId};
    out[key] = out[key].plus(kv.second.stats);
  }
  return out;
}

}  // namespace

int DeviceTypingStats::charsPerMinute() const {
  if (typingMs < TypingStats::kMinSpeedMs || committed <= 0) {
    return 0;
  }
  return static_cast<int>(
      std::lround(static_cast<double>(committed) * 60000.0 /
                  static_cast<double>(typingMs)));
}

double DeviceTypingStats::charsPerCommit() const {
  if (commits <= 0) {
    return 0.0;
  }
  return std::round(static_cast<double>(committed) * 10.0 /
                    static_cast<double>(commits)) /
         10.0;
}

double DeviceTypingStats::deleteRatio() const {
  if (keystrokes <= 0) {
    return 0.0;
  }
  return static_cast<double>(deletes) / static_cast<double>(keystrokes);
}

DeviceTypingStats DeviceTypingStats::plus(
    const DeviceTypingStats &other) const {
  DeviceTypingStats out;
  out.committed = committed + other.committed;
  out.keystrokes = keystrokes + other.keystrokes;
  out.typingMs = typingMs + other.typingMs;
  out.deletes = deletes + other.deletes;
  out.commits = commits + other.commits;
  const std::string otherId = trim(replaceTabs(other.deviceId));
  out.deviceId = !otherId.empty() ? otherId : trim(replaceTabs(deviceId));
  return out;
}

int TypingStats::charsPerMinute() const {
  if (typingMs < kMinSpeedMs) {
    return 0;
  }
  return static_cast<int>(
      std::lround(static_cast<double>(committed) * 60000.0 /
                  static_cast<double>(typingMs)));
}

double TypingStats::charsPerCommit() const {
  if (commits <= 0) {
    return 0.0;
  }
  return std::round(static_cast<double>(committed) * 10.0 /
                    static_cast<double>(commits)) /
         10.0;
}

double TypingStats::deleteRatio() const {
  if (keystrokes <= 0) {
    return 0.0;
  }
  return static_cast<double>(deletes) / static_cast<double>(keystrokes);
}

std::vector<std::pair<std::string, int>> TypingStats::topKeys(int limit) const {
  return sortStringCounts(keyCounts, limit);
}

std::vector<std::pair<std::string, int>> TypingStats::topWords(int limit) const {
  return sortStringCounts(wordCounts, limit);
}

std::vector<std::pair<KeyPair, int>> TypingStats::topTypos(int limit) const {
  return sortTypoCounts(typos, limit);
}

TypingStats TypingStats::plus(const TypingStats &other) const {
  TypingStats merged;
  merged.date = !date.empty() ? date : other.date;
  merged.committed = committed + other.committed;
  merged.keystrokes = keystrokes + other.keystrokes;
  merged.typingMs = typingMs + other.typingMs;
  merged.deletes = deletes + other.deletes;
  merged.commits = commits + other.commits;
  merged.keyCounts = keyCounts;
  for (const auto &kv : other.keyCounts) {
    merged.keyCounts[kv.first] += kv.second;
  }
  merged.wordCounts = wordCounts;
  for (const auto &kv : other.wordCounts) {
    merged.wordCounts[kv.first] += kv.second;
  }
  merged.touches = touches;
  for (const auto &kv : other.touches) {
    auto &vec = merged.touches[kv.first];
    vec.insert(vec.end(), kv.second.begin(), kv.second.end());
  }
  merged.typos = typos;
  for (const auto &kv : other.typos) {
    merged.typos[kv.first] += kv.second;
  }
  std::vector<NamedDeviceEntry> allDevices;
  allDevices.reserve(devices.size() + other.devices.size());
  for (const auto &kv : devices) {
    DeviceTypingStats stats = kv.second;
    if (stats.deviceId.empty()) {
      stats.deviceId = kv.first.deviceId;
    }
    allDevices.push_back(NamedDeviceEntry{kv.first.name, std::move(stats)});
  }
  for (const auto &kv : other.devices) {
    DeviceTypingStats stats = kv.second;
    if (stats.deviceId.empty()) {
      stats.deviceId = kv.first.deviceId;
    }
    allDevices.push_back(NamedDeviceEntry{kv.first.name, std::move(stats)});
  }
  merged.devices = normalizeDeviceEntries(allDevices, /*preferLaterName=*/true);
  return merged;
}

TypingStats TypingStats::withDevice(const std::string &deviceName,
                                    const std::string &deviceId) const {
  const std::string clean = trim(replaceTabs(deviceName));
  if (clean.empty() || !devices.empty()) {
    return *this;
  }
  DeviceTypingStats own;
  own.committed = std::max(0, committed);
  own.keystrokes = std::max(0, keystrokes);
  own.typingMs = std::max<int64_t>(0, typingMs);
  own.deletes = std::max(0, deletes);
  own.commits = std::max(0, commits);
  own.deviceId = trim(replaceTabs(deviceId));
  if (own.isEmpty()) {
    return *this;
  }
  TypingStats out = *this;
  out.devices[DeviceKey{clean, own.deviceId}] = own;
  return out;
}

TypingStats TypingStats::trimmed(int maxKeys, int maxWords, int maxTouches,
                                 int maxTypos) const {
  TypingStats out = *this;
  out.keyCounts.clear();
  for (const auto &kv : topKeys(maxKeys)) {
    out.keyCounts[kv.first] = kv.second;
  }
  out.wordCounts.clear();
  for (const auto &kv : topWords(maxWords)) {
    out.wordCounts[kv.first] = kv.second;
  }
  out.touches.clear();
  for (const auto &kv : touches) {
    if (kv.second.empty() || maxTouches <= 0) {
      continue;
    }
    const auto &points = kv.second;
    if (static_cast<int>(points.size()) <= maxTouches) {
      out.touches[kv.first] = points;
    } else {
      out.touches[kv.first] = std::vector<TouchPoint>(
          points.end() - maxTouches, points.end());
    }
  }
  out.typos.clear();
  for (const auto &kv : topTypos(maxTypos)) {
    out.typos[kv.first] = kv.second;
  }
  std::vector<NamedDeviceEntry> allDevices;
  allDevices.reserve(devices.size());
  for (const auto &kv : devices) {
    DeviceTypingStats stats = kv.second;
    if (stats.deviceId.empty()) {
      stats.deviceId = kv.first.deviceId;
    }
    allDevices.push_back(NamedDeviceEntry{kv.first.name, std::move(stats)});
  }
  out.devices = normalizeDeviceEntries(allDevices, /*preferLaterName=*/false);
  return out;
}

TypingStats TypingStats::sum(const std::vector<TypingStats> &days) {
  TypingStats acc;
  for (const auto &day : days) {
    acc = acc.plus(day);
  }
  if (!days.empty()) {
    acc.date = days.back().date;
  }
  return acc;
}

// ---------------- TypingStatsSession ----------------

TypingStatsSession::TypingStatsSession(TodayProvider today)
    : today_(std::move(today)) {}

std::string TypingStatsSession::defaultToday() {
  const std::time_t now = std::time(nullptr);
  std::tm local {};
#ifdef _WIN32
  localtime_s(&local, &now);
#else
  localtime_r(&now, &local);
#endif
  char buf[32] = {};
  std::snprintf(buf, sizeof(buf), "%04d-%02d-%02d", local.tm_year + 1900,
                local.tm_mon + 1, local.tm_mday);
  return buf;
}

std::string TypingStatsSession::normalizeLabel(const std::string &label) {
  const std::string text = trim(label);
  if (text.empty()) {
    return {};
  }
  if (text.size() == 1) {
    const char ch = text[0];
    if (ch >= 'a' && ch <= 'z') {
      return std::string(1, static_cast<char>(ch - 'a' + 'A'));
    }
    if (ch >= 'A' && ch <= 'Z') {
      return text;
    }
    if (ch == ',') {
      return "，";
    }
    if (ch == '.') {
      return "。";
    }
  }
  return text;
}

void TypingStatsSession::key(const std::string &label, int64_t atMs,
                             StatsKeyKind kind, bool trackToday,
                             bool trackAnalysis) {
  const std::string name = normalizeLabel(label);
  if (name.empty() || (!trackToday && !trackAnalysis)) {
    return;
  }
  Batch &batch = batchOf(today_());
  if (trackToday) {
    batch.keystrokes++;
  }
  if (trackAnalysis) {
    batch.keys[name] += 1;
  }
  trackTypo(batch, name, atMs, kind, trackToday, trackAnalysis);
  if (!trackToday) {
    return;
  }
  if (batch.lastKeyAt > 0 && atMs > batch.lastKeyAt) {
    batch.typingMs += std::min(atMs - batch.lastKeyAt, TypingStats::kIdleGapMs);
  }
  if (atMs > batch.lastKeyAt) {
    batch.lastKeyAt = atMs;
  }
}

void TypingStatsSession::commit(const std::string &word, int64_t atMs,
                                bool trackWord, bool trackToday) {
  const std::string text = trim(word);
  if (text.empty() || (!trackWord && !trackToday)) {
    return;
  }
  const std::vector<std::string> chars = utf8Split(text);
  int nonSpaceCount = 0;
  bool hasWhitespace = false;
  for (const auto &ch : chars) {
    if (isWhitespaceRune(ch)) {
      hasWhitespace = true;
    } else {
      nonSpaceCount++;
    }
  }
  if (nonSpaceCount <= 0 ||
      static_cast<int>(chars.size()) > TypingStats::kMaxCommitLength) {
    return;
  }
  Batch &batch = batchOf(today_());
  resetTypo();
  if (trackToday) {
    batch.commits++;
    batch.committed += nonSpaceCount;
    if (atMs > batch.lastKeyAt) {
      batch.lastKeyAt = atMs;
    }
  }
  if (trackWord && !hasWhitespace &&
      static_cast<int>(chars.size()) <= TypingStats::kMaxWordLength) {
    batch.words[text] += 1;
  }
}

void TypingStatsSession::voiceStart(int64_t atMs) {
  resetTypo();
  voiceStartAt_ = atMs > 0 ? atMs : 0;
}

void TypingStatsSession::voiceCancel() { voiceStartAt_ = 0; }

void TypingStatsSession::voiceCommit(const std::string &text, int64_t atMs,
                                     bool trackToday, int64_t endAtMs) {
  const std::string trimmed = trim(text);
  if (trimmed.empty() || !trackToday) {
    return;
  }
  const std::vector<std::string> chars = utf8Split(trimmed);
  int nonSpaceCount = 0;
  for (const auto &ch : chars) {
    if (!isWhitespaceRune(ch)) {
      nonSpaceCount++;
    }
  }
  if (nonSpaceCount <= 0) {
    return;
  }
  Batch &batch = batchOf(today_());
  resetTypo();
  batch.commits++;
  batch.committed += nonSpaceCount;

  const int64_t effectiveEnd =
      (endAtMs > 0 && (atMs <= 0 || endAtMs <= atMs)) ? endAtMs : atMs;
  if (voiceStartAt_ > 0 && effectiveEnd > voiceStartAt_) {
    const int64_t maxDuration = std::max<int64_t>(
        TypingStats::kIdleGapMs,
        static_cast<int64_t>(nonSpaceCount) * TypingStats::kMaxVoiceMsPerChar);
    batch.typingMs += std::min(effectiveEnd - voiceStartAt_, maxDuration);
    voiceStartAt_ = effectiveEnd;
  } else if (voiceStartAt_ == 0 && batch.lastKeyAt > 0 &&
             effectiveEnd > batch.lastKeyAt) {
    batch.typingMs +=
        std::min(effectiveEnd - batch.lastKeyAt, TypingStats::kIdleGapMs);
  }
  if (atMs > batch.lastKeyAt) {
    batch.lastKeyAt = atMs;
  }
}

void TypingStatsSession::breakCorrection() { resetTypo(); }

std::vector<TypingStats> TypingStatsSession::drain() {
  if (batches_.empty()) {
    return {};
  }
  std::vector<TypingStats> out;
  out.reserve(batchOrder_.size());
  for (const auto &date : batchOrder_) {
    auto it = batches_.find(date);
    if (it != batches_.end()) {
      out.push_back(it->second.toStats(date));
    }
  }
  batches_.clear();
  batchOrder_.clear();
  return out;
}

TypingStats TypingStatsSession::Batch::toStats(const std::string &date) const {
  TypingStats stats;
  stats.date = date;
  stats.committed = committed;
  stats.keystrokes = keystrokes;
  stats.typingMs = typingMs;
  stats.keyCounts = keys;
  stats.wordCounts = words;
  stats.deletes = deletes;
  stats.commits = commits;
  stats.touches = touches;
  stats.typos = typos;
  return stats;
}

TypingStatsSession::Batch &TypingStatsSession::batchOf(
    const std::string &date) {
  auto it = batches_.find(date);
  if (it != batches_.end()) {
    return it->second;
  }
  while (static_cast<int>(batchOrder_.size()) >= kMaxBatches) {
    batches_.erase(batchOrder_.front());
    batchOrder_.erase(batchOrder_.begin());
  }
  batchOrder_.push_back(date);
  return batches_[date];
}

void TypingStatsSession::trackTypo(Batch &batch, const std::string &name,
                                   int64_t atMs, StatsKeyKind kind,
                                   bool trackToday, bool trackAnalysis) {
  switch (kind) {
    case StatsKeyKind::Letter: {
      if (trackAnalysis && !deletedLetter_.empty() && deleteRun_ == 1 &&
          deletedLetter_ != name && atMs - lastLetterAt_ <= kTypoWindowMs) {
        batch.typos[KeyPair{deletedLetter_, name}] += 1;
      }
      lastLetter_ = name;
      lastLetterAt_ = atMs;
      deletedLetter_.clear();
      deleteRun_ = 0;
      break;
    }
    case StatsKeyKind::Delete: {
      if (trackToday) {
        batch.deletes++;
      }
      deleteRun_++;
      deletedLetter_ = (deleteRun_ == 1) ? lastLetter_ : std::string();
      lastLetter_.clear();
      break;
    }
    case StatsKeyKind::Other: {
      resetTypo();
      break;
    }
  }
}

void TypingStatsSession::resetTypo() {
  lastLetter_.clear();
  deletedLetter_.clear();
  deleteRun_ = 0;
}

// ---------------- TypingStatsRepository ----------------

TypingStatsRepository::TypingStatsRepository(std::string rootDir)
    : rootDir_(std::move(rootDir)) {}

std::string TypingStatsRepository::fileOf(const std::string &date) const {
  return rootDir_ + "/" + date + ".txt";
}

TypingStats TypingStatsRepository::read(const std::string &date) const {
  const std::string text = readFile(fileOf(date));
  if (text.empty()) {
    TypingStats empty;
    empty.date = date;
    return empty;
  }
  return parse(date, text);
}

bool TypingStatsRepository::merge(const TypingStats &delta,
                                  const std::string &deviceName,
                                  const std::string &deviceId) const {
  if (delta.isEmpty() || delta.date.empty()) {
    return true;
  }
  const std::string cleanDevice = trim(replaceTabs(deviceName));
  const std::string cleanId = trim(replaceTabs(deviceId));
  const TypingStats taggedDelta =
      cleanDevice.empty() ? delta : delta.withDevice(cleanDevice, cleanId);
  TypingStats current = read(delta.date);
  if (!cleanDevice.empty() && current.devices.empty()) {
    current = current.withDevice(cleanDevice, cleanId);
  }
  const TypingStats merged = current.plus(taggedDelta).trimmed();
  return writeFileAtomically(fileOf(delta.date), format(merged));
}

void TypingStatsRepository::renameDevice(const std::string &oldName,
                                         const std::string &newName,
                                         const std::string &deviceId) const {
  const std::string from = trim(replaceTabs(oldName));
  const std::string to = trim(replaceTabs(newName));
  const std::string cleanId = trim(replaceTabs(deviceId));
  if (to.empty() || (from.empty() && cleanId.empty()) ||
      (from == to && cleanId.empty())) {
    return;
  }
  const auto allDates = dates();
  bool otherIdSharesOldName = false;
  if (!cleanId.empty() && !from.empty()) {
    for (const auto &date : allDates) {
      const TypingStats stats = read(date);
      for (const auto &kv : stats.devices) {
        const std::string rowId =
            !kv.second.deviceId.empty() ? kv.second.deviceId : kv.first.deviceId;
        if (kv.first.name == from && !rowId.empty() && rowId != cleanId) {
          otherIdSharesOldName = true;
          break;
        }
      }
      if (otherIdSharesOldName) {
        break;
      }
    }
  }
  for (const auto &date : allDates) {
    TypingStats stats = read(date);
    if (stats.devices.empty()) {
      continue;
    }
    bool touched = false;
    std::vector<NamedDeviceEntry> nextEntries;
    nextEntries.reserve(stats.devices.size());
    for (const auto &kv : stats.devices) {
      const std::string rowName = kv.first.name;
      const std::string rowId = trim(replaceTabs(
          !kv.second.deviceId.empty() ? kv.second.deviceId : kv.first.deviceId));
      const bool shouldRename =
          !cleanId.empty()
              ? (!rowId.empty()
                     ? (rowId == cleanId)
                     : (!from.empty() && rowName == from && !otherIdSharesOldName))
              : (rowId.empty() && !from.empty() && rowName == from);
      DeviceTypingStats nextStats = kv.second;
      std::string nextName = rowName;
      if (shouldRename) {
        const std::string nextId = !cleanId.empty() ? cleanId : rowId;
        if (rowName != to || rowId != nextId) {
          touched = true;
        }
        nextName = to;
        nextStats.deviceId = nextId;
      } else {
        nextStats.deviceId = rowId;
      }
      nextEntries.push_back(NamedDeviceEntry{std::move(nextName), std::move(nextStats)});
    }
    if (!touched) {
      continue;
    }
    stats.devices = normalizeDeviceEntries(nextEntries, /*preferLaterName=*/true);
    writeFileAtomically(fileOf(date), format(stats.trimmed()));
  }
}

bool TypingStatsRepository::deleteDevice(const std::string &deviceName,
                                         const std::string &deviceId) const {
  const std::string targetName = trim(replaceTabs(deviceName));
  const std::string targetId = trim(replaceTabs(deviceId));
  if (targetName.empty() && targetId.empty()) {
    return false;
  }
  const auto allDates = dates();
  bool otherIdSharesTargetName = false;
  if (!targetId.empty() && !targetName.empty()) {
    for (const auto &date : allDates) {
      const TypingStats stats = read(date);
      for (const auto &kv : stats.devices) {
        const std::string rowId =
            !kv.second.deviceId.empty() ? kv.second.deviceId : kv.first.deviceId;
        if (kv.first.name == targetName && !rowId.empty() && rowId != targetId) {
          otherIdSharesTargetName = true;
          break;
        }
      }
      if (otherIdSharesTargetName) {
        break;
      }
    }
  }
  bool anyModified = false;
  for (const auto &date : allDates) {
    TypingStats stats = read(date);
    if (stats.devices.empty()) {
      continue;
    }
    std::map<DeviceKey, DeviceTypingStats> nextDevices;
    bool removedHere = false;
    for (const auto &kv : stats.devices) {
      const std::string rowName = kv.first.name;
      const std::string rowId = trim(replaceTabs(
          !kv.second.deviceId.empty() ? kv.second.deviceId : kv.first.deviceId));
      const bool shouldDelete =
          !targetId.empty()
              ? (!rowId.empty()
                     ? (rowId == targetId)
                     : (!targetName.empty() && rowName == targetName &&
                        !otherIdSharesTargetName))
              : (rowId.empty() && !targetName.empty() && rowName == targetName);
      if (shouldDelete) {
        removedHere = true;
      } else {
        DeviceTypingStats kept = kv.second;
        kept.deviceId = rowId;
        const DeviceKey key{rowName, rowId};
        nextDevices[key] = nextDevices[key].plus(kept);
      }
    }
    if (!removedHere) {
      continue;
    }
    anyModified = true;
    stats.devices = std::move(nextDevices);
    writeFileAtomically(fileOf(date), format(stats.trimmed()));
  }
  return anyModified;
}

int TypingStatsRepository::totalCommitted() const {
  std::error_code ec;
  const std::filesystem::path dirPath = utf8Path(rootDir_);
  if (!std::filesystem::is_directory(dirPath, ec)) {
    return 0;
  }
  int total = 0;
  for (const auto &entry : std::filesystem::directory_iterator(dirPath, ec)) {
    if (ec) {
      break;
    }
    const std::string name = pathToUtf8(entry.path().filename());
    if (name.size() <= 4 || name.substr(name.size() - 4) != ".txt") {
      continue;
    }
    std::ifstream input(entry.path());
    if (!input) {
      continue;
    }
    std::string firstLine;
    if (!std::getline(input, firstLine)) {
      continue;
    }
    if (!startsWith(firstLine, kCommittedPrefix)) {
      continue;
    }
    const std::string numText = trim(firstLine.substr(9));
    const int value = std::atoi(numText.c_str());
    if (value > 0) {
      total += value;
    }
  }
  return total;
}

std::vector<std::string> TypingStatsRepository::dates() const {
  std::error_code ec;
  const std::filesystem::path dirPath = utf8Path(rootDir_);
  if (!std::filesystem::is_directory(dirPath, ec)) {
    return {};
  }
  std::vector<std::string> result;
  for (const auto &entry : std::filesystem::directory_iterator(dirPath, ec)) {
    if (ec) {
      break;
    }
    const std::string name = pathToUtf8(entry.path().filename());
    if (name.size() > 4 && name.substr(name.size() - 4) == ".txt") {
      result.push_back(name.substr(0, name.size() - 4));
    }
  }
  std::sort(result.begin(), result.end());
  return result;
}

void TypingStatsRepository::clear() const {
  std::error_code ec;
  const std::filesystem::path dirPath = utf8Path(rootDir_);
  if (!std::filesystem::is_directory(dirPath, ec)) {
    return;
  }
  for (const auto &entry : std::filesystem::directory_iterator(dirPath, ec)) {
    if (ec) {
      break;
    }
    std::error_code rmEc;
    std::filesystem::remove(entry.path(), rmEc);
  }
}

TypingStats TypingStatsRepository::parse(const std::string &date,
                                         const std::string &text) {
  TypingStats stats;
  stats.date = date;
  for (const auto &rawLine : splitKeepEmpty(text, '\n')) {
    const std::string line = trim(rawLine);
    if (line.empty()) {
      continue;
    }
    const std::vector<std::string> fields = splitKeepEmpty(line, '\t');
    if (fields.empty()) {
      continue;
    }
    const std::string &tag = fields[0];
    if (tag == "committed" && fields.size() >= 2) {
      stats.committed = std::atoi(fields[1].c_str());
    } else if (tag == "keystrokes" && fields.size() >= 2) {
      stats.keystrokes = std::atoi(fields[1].c_str());
    } else if (tag == "typingMs" && fields.size() >= 2) {
      stats.typingMs = std::atoll(fields[1].c_str());
    } else if (tag == "deletes" && fields.size() >= 2) {
      stats.deletes = std::atoi(fields[1].c_str());
    } else if (tag == "commits" && fields.size() >= 2) {
      stats.commits = std::atoi(fields[1].c_str());
    } else if (tag == "key" && fields.size() >= 3) {
      const int count = std::atoi(fields[2].c_str());
      if (!fields[1].empty() && count > 0) {
        stats.keyCounts[fields[1]] = count;
      }
    } else if (tag == "word" && fields.size() >= 3) {
      const int count = std::atoi(fields[2].c_str());
      if (!fields[1].empty() && count > 0) {
        stats.wordCounts[fields[1]] = count;
      }
    } else if (tag == "touch" && fields.size() >= 3) {
      if (fields[1].empty()) {
        continue;
      }
      std::vector<TouchPoint> points;
      for (const auto &token : split(fields[2], ' ')) {
        TouchPoint pt;
        if (parseTouchPoint(token, &pt)) {
          points.push_back(pt);
        }
      }
      if (!points.empty()) {
        stats.touches[fields[1]] = std::move(points);
      }
    } else if (tag == "typo" && fields.size() >= 4) {
      const int count = std::atoi(fields[3].c_str());
      if (!fields[1].empty() && !fields[2].empty() && count > 0) {
        stats.typos[KeyPair{fields[1], fields[2]}] = count;
      }
    } else if (tag == "device" && fields.size() >= 2) {
      const std::string devName = trim(replaceTabs(fields[1]));
      DeviceTypingStats dev;
      if (fields.size() >= 3) dev.committed = std::max(0, std::atoi(fields[2].c_str()));
      if (fields.size() >= 4) dev.keystrokes = std::max(0, std::atoi(fields[3].c_str()));
      if (fields.size() >= 5) dev.typingMs = std::max<int64_t>(0, std::atoll(fields[4].c_str()));
      if (fields.size() >= 6) dev.deletes = std::max(0, std::atoi(fields[5].c_str()));
      if (fields.size() >= 7) dev.commits = std::max(0, std::atoi(fields[6].c_str()));
      if (fields.size() >= 8) dev.deviceId = trim(replaceTabs(fields[7]));
      if (!devName.empty() && !dev.isEmpty()) {
        const DeviceKey key{devName, dev.deviceId};
        stats.devices[key] = stats.devices[key].plus(dev);
      }
    }
  }
  return stats;
}

std::string TypingStatsRepository::format(const TypingStats &stats) {
  std::ostringstream out;
  out << kCommittedPrefix << stats.committed << "\n";
  out << "keystrokes\t" << stats.keystrokes << "\n";
  out << "typingMs\t" << stats.typingMs << "\n";
  out << "deletes\t" << stats.deletes << "\n";
  out << "commits\t" << stats.commits << "\n";
  for (const auto &kv : stats.keyCounts) {
    out << "key\t" << replaceTabs(kv.first) << "\t" << kv.second << "\n";
  }
  for (const auto &kv : stats.wordCounts) {
    out << "word\t" << replaceTabs(kv.first) << "\t" << kv.second << "\n";
  }
  for (const auto &kv : stats.touches) {
    if (kv.second.empty()) {
      continue;
    }
    out << "touch\t" << replaceTabs(kv.first) << "\t";
    for (size_t i = 0; i < kv.second.size(); ++i) {
      if (i > 0) {
        out << " ";
      }
      out << kv.second[i].x << "," << kv.second[i].y;
    }
    out << "\n";
  }
  for (const auto &kv : stats.typos) {
    out << "typo\t" << replaceTabs(kv.first.typed) << "\t"
        << replaceTabs(kv.first.intended) << "\t" << kv.second << "\n";
  }
  for (const auto &kv : stats.devices) {
    const std::string clean = trim(replaceTabs(kv.first.name));
    if (clean.empty() || kv.second.isEmpty()) {
      continue;
    }
    const std::string cleanId = trim(replaceTabs(
        !kv.second.deviceId.empty() ? kv.second.deviceId : kv.first.deviceId));
    out << "device\t" << clean << "\t" << kv.second.committed << "\t"
        << kv.second.keystrokes << "\t" << kv.second.typingMs << "\t"
        << kv.second.deletes << "\t" << kv.second.commits;
    if (!cleanId.empty()) {
      out << "\t" << cleanId;
    }
    out << "\n";
  }
  return out.str();
}

// ---------------- TypingLevelProgress ----------------

TypingLevelProgress TypingLevelProgress::of(int totalChars) {
  const int total = std::max(0, totalChars);
  int levelIdx = 0;
  for (int i = 0; i < kLevelCount; ++i) {
    if (total >= charsForLevel(i + 1)) {
      levelIdx = i;
    } else {
      break;
    }
  }
  const int number = levelIdx + 1;
  const int startChars = charsForLevel(number);
  TypingLevelProgress out;
  out.number = number;
  out.title = kLevelTitles[levelIdx];
  out.chars = total;
  out.intoLevel = total - startChars;
  if (levelIdx + 1 >= kLevelCount) {
    out.span = 0;
    out.toNext = 0;
    out.isMax = true;
    out.progress = 1.0;
    return out;
  }
  const int nextStart = charsForLevel(number + 1);
  out.span = nextStart - startChars;
  out.toNext = nextStart - total;
  out.nextTitle = kLevelTitles[levelIdx + 1];
  out.isMax = false;
  out.progress = out.span <= 0
                     ? 1.0
                     : std::clamp(static_cast<double>(out.intoLevel) /
                                      static_cast<double>(out.span),
                                  0.0, 1.0);
  return out;
}

}  // namespace zg
