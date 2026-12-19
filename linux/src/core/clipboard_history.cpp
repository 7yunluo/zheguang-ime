// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/clipboard_history.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <numeric>
#include <set>
#include <utility>
#ifndef _WIN32
#include <sys/stat.h>
#endif

#include "core/paths.h"
#include "core/settings.h"

namespace zg {
namespace {

int clampLimit(int limit) {
  if (limit < ClipboardHistoryStore::kMinLimit) {
    return ClipboardHistoryStore::kMinLimit;
  }
  if (limit > ClipboardHistoryStore::kMaxLimit) {
    return ClipboardHistoryStore::kMaxLimit;
  }
  return limit;
}

std::string jsonEscape(const std::string &input) {
  std::string out;
  out.reserve(input.size() + 8);
  out.push_back('"');
  for (unsigned char ch : input) {
    switch (ch) {
      case '"':
        out += "\\\"";
        break;
      case '\\':
        out += "\\\\";
        break;
      case '\b':
        out += "\\b";
        break;
      case '\f':
        out += "\\f";
        break;
      case '\n':
        out += "\\n";
        break;
      case '\r':
        out += "\\r";
        break;
      case '\t':
        out += "\\t";
        break;
      default:
        if (ch < 0x20u) {
          char buf[8]{};
          std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned>(ch));
          out += buf;
        } else {
          out.push_back(static_cast<char>(ch));
        }
        break;
    }
  }
  out.push_back('"');
  return out;
}

void appendUtf8Codepoint(std::string &out, uint32_t cp) {
  if (cp <= 0x7Fu) {
    out.push_back(static_cast<char>(cp));
  } else if (cp <= 0x7FFu) {
    out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  } else if (cp <= 0xFFFFu) {
    out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  } else if (cp <= 0x10FFFFu) {
    out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  }
}

class JsonReader {
 public:
  explicit JsonReader(const std::string &src) : src_(src) {}

  void skipWs() {
    while (pos_ < src_.size() &&
           (src_[pos_] == ' ' || src_[pos_] == '\t' || src_[pos_] == '\r' ||
            src_[pos_] == '\n')) {
      ++pos_;
    }
  }

  bool consume(char expected) {
    skipWs();
    if (pos_ < src_.size() && src_[pos_] == expected) {
      ++pos_;
      return true;
    }
    return false;
  }

  char peek() {
    skipWs();
    return pos_ < src_.size() ? src_[pos_] : '\0';
  }

  bool parseString(std::string &out) {
    out.clear();
    if (!consume('"')) {
      return false;
    }
    while (pos_ < src_.size()) {
      // 一次复制一段普通 UTF-8，仅对转义序列逐个解码。
      const size_t start = pos_;
      while (pos_ < src_.size() && src_[pos_] != '"' && src_[pos_] != '\\') {
        ++pos_;
      }
      out.append(src_, start, pos_ - start);
      if (pos_ == src_.size()) return false;
      if (src_[pos_++] == '"') return true;
      if (pos_ >= src_.size()) {
        return false;
      }
      const char esc = src_[pos_++];
      switch (esc) {
        case '"':
          out.push_back('"');
          break;
        case '\\':
          out.push_back('\\');
          break;
        case '/':
          out.push_back('/');
          break;
        case 'b':
          out.push_back('\b');
          break;
        case 'f':
          out.push_back('\f');
          break;
        case 'n':
          out.push_back('\n');
          break;
        case 'r':
          out.push_back('\r');
          break;
        case 't':
          out.push_back('\t');
          break;
        case 'u': {
          uint32_t code = 0;
          if (!parseHex4(code)) {
            return false;
          }
          if (code >= 0xD800u && code <= 0xDBFFu && pos_ + 6 <= src_.size() &&
              src_[pos_] == '\\' && src_[pos_ + 1] == 'u') {
            const size_t saved = pos_;
            pos_ += 2;
            uint32_t low = 0;
            if (parseHex4(low) && low >= 0xDC00u && low <= 0xDFFFu) {
              const uint32_t cp =
                  0x10000u + (((code - 0xD800u) << 10) | (low - 0xDC00u));
              appendUtf8Codepoint(out, cp);
              break;
            }
            pos_ = saved;
          }
          appendUtf8Codepoint(out, code);
          break;
        }
        default:
          out.push_back(esc);
          break;
      }
    }
    return false;
  }

  bool consumeNull() {
    skipWs();
    if (src_.compare(pos_, 4, "null") == 0) {
      pos_ += 4;
      return true;
    }
    return false;
  }

  bool parseNullableString(std::string &out) {
    if (consumeNull()) {
      out.clear();
      return true;
    }
    return parseString(out);
  }

  bool parseInt64(int64_t &out) {
    if (consumeNull()) {
      out = 0;
      return true;
    }
    skipWs();
    if (pos_ >= src_.size()) {
      return false;
    }
    const char *start = src_.c_str() + pos_;
    char *end = nullptr;
    const long long val = std::strtoll(start, &end, 10);
    if (end == start) {
      return false;
    }
    pos_ = static_cast<size_t>(end - src_.c_str());
    out = static_cast<int64_t>(val);
    return true;
  }

  bool parseBool(bool &out) {
    if (consumeNull()) {
      out = false;
      return true;
    }
    skipWs();
    if (src_.compare(pos_, 4, "true") == 0) {
      pos_ += 4;
      out = true;
      return true;
    }
    if (src_.compare(pos_, 5, "false") == 0) {
      pos_ += 5;
      out = false;
      return true;
    }
    return false;
  }

  bool skipValue() {
    skipWs();
    if (pos_ >= src_.size()) {
      return false;
    }
    const char ch = src_[pos_];
    if (ch == '"') {
      std::string dummy;
      return parseString(dummy);
    }
    if (ch == '{') {
      ++pos_;
      if (consume('}')) {
        return true;
      }
      for (;;) {
        std::string key;
        if (!parseString(key) || !consume(':') || !skipValue()) {
          return false;
        }
        if (consume('}')) {
          return true;
        }
        if (!consume(',')) {
          return false;
        }
      }
    }
    if (ch == '[') {
      ++pos_;
      if (consume(']')) {
        return true;
      }
      for (;;) {
        if (!skipValue()) {
          return false;
        }
        if (consume(']')) {
          return true;
        }
        if (!consume(',')) {
          return false;
        }
      }
    }
    while (pos_ < src_.size()) {
      const char c = src_[pos_];
      if (c == ',' || c == '}' || c == ']' || c == ' ' || c == '\t' ||
          c == '\r' || c == '\n') {
        break;
      }
      ++pos_;
    }
    return true;
  }

 private:
  bool parseHex4(uint32_t &out) {
    if (pos_ + 4 > src_.size()) {
      return false;
    }
    uint32_t v = 0;
    for (int i = 0; i < 4; ++i) {
      const char c = src_[pos_++];
      v <<= 4;
      if (c >= '0' && c <= '9') {
        v |= static_cast<uint32_t>(c - '0');
      } else if (c >= 'a' && c <= 'f') {
        v |= static_cast<uint32_t>(10 + c - 'a');
      } else if (c >= 'A' && c <= 'F') {
        v |= static_cast<uint32_t>(10 + c - 'A');
      } else {
        return false;
      }
    }
    out = v;
    return true;
  }

  const std::string &src_;
  size_t pos_ = 0;
};

std::string toLowerAscii(const std::string &s) {
  std::string out = s;
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') {
      c = static_cast<char>(c - 'A' + 'a');
    }
  }
  return out;
}

std::string trimWhitespace(const std::string &s) {
  size_t start = 0;
  while (start < s.size() &&
         std::isspace(static_cast<unsigned char>(s[start])) != 0) {
    ++start;
  }
  size_t end = s.size();
  while (end > start &&
         std::isspace(static_cast<unsigned char>(s[end - 1])) != 0) {
    --end;
  }
  return s.substr(start, end - start);
}

std::vector<std::string> tokenizeQuery(const std::string &trimmed) {
  std::vector<std::string> tokens;
  std::set<std::string> seen;
  size_t i = 0;
  while (i < trimmed.size()) {
    while (i < trimmed.size() &&
           std::isspace(static_cast<unsigned char>(trimmed[i])) != 0) {
      ++i;
    }
    const size_t start = i;
    while (i < trimmed.size() &&
           std::isspace(static_cast<unsigned char>(trimmed[i])) == 0) {
      ++i;
    }
    if (i > start) {
      std::string tok = toLowerAscii(trimmed.substr(start, i - start));
      if (seen.insert(tok).second) {
        tokens.push_back(std::move(tok));
      }
    }
  }
  return tokens;
}

}  // namespace

ClipboardHistoryStore::ClipboardHistoryStore(std::string filePath)
    : filePath_(filePath.empty() ? clipboardHistoryFilePath() : std::move(filePath)) {}

size_t ClipboardHistoryStore::utf16Length(const std::string &utf8) {
  size_t count = 0;
  size_t i = 0;
  while (i < utf8.size()) {
    const unsigned char lead = static_cast<unsigned char>(utf8[i]);
    if ((lead & 0x80u) == 0) {
      i += 1;
      count += 1;
    } else if ((lead & 0xE0u) == 0xC0u) {
      i += (i + 2 <= utf8.size()) ? 2 : 1;
      count += 1;
    } else if ((lead & 0xF0u) == 0xE0u) {
      i += (i + 3 <= utf8.size()) ? 3 : 1;
      count += 1;
    } else if ((lead & 0xF8u) == 0xF0u) {
      if (i + 4 <= utf8.size()) {
        i += 4;
        count += 2;
      } else {
        i += 1;
        count += 1;
      }
    } else {
      i += 1;
      count += 1;
    }
  }
  return count;
}

std::string ClipboardHistoryStore::serializeJson(
    const std::vector<ClipboardHistoryEntry> &entries) {
  std::string out = "[";
  for (size_t i = 0; i < entries.size(); ++i) {
    const auto &e = entries[i];
    if (e.text.empty()) {
      continue;
    }
    if (out.size() > 1) {
      out.push_back(',');
    }
    out += "\n  {\"text\":";
    out += jsonEscape(e.text);
    out += ",\"mime\":";
    out += jsonEscape(e.mime.empty() ? std::string("text/plain") : e.mime);
    out += ",\"time\":";
    out += std::to_string(e.timeMs);
    out += ",\"fromCloud\":";
    out += e.fromCloud ? "true" : "false";
    out += ",\"device\":";
    out += jsonEscape(e.device);
    out += ",\"deviceId\":";
    out += jsonEscape(e.deviceId);
    out += "}";
  }
  if (out.size() > 1) {
    out.push_back('\n');
  }
  out += "]\n";
  return out;
}

std::vector<ClipboardHistoryEntry> ClipboardHistoryStore::parseJson(
    const std::string &json) {
  std::vector<ClipboardHistoryEntry> entries;
  if (json.empty()) {
    return entries;
  }
  JsonReader reader(json);
  if (!reader.consume('[')) {
    return entries;
  }
  if (reader.consume(']')) {
    return entries;
  }
  for (;;) {
    if (!reader.consume('{')) {
      break;
    }
    ClipboardHistoryEntry entry;
    if (!reader.consume('}')) {
      for (;;) {
        std::string key;
        if (!reader.parseString(key) || !reader.consume(':')) {
          return entries;
        }
        if (key == "text") {
          if (!reader.parseNullableString(entry.text)) return entries;
        } else if (key == "mime") {
          if (!reader.parseNullableString(entry.mime)) return entries;
        } else if (key == "time") {
          if (!reader.parseInt64(entry.timeMs)) return entries;
        } else if (key == "fromCloud") {
          if (!reader.parseBool(entry.fromCloud)) return entries;
        } else if (key == "device") {
          if (!reader.parseNullableString(entry.device)) return entries;
        } else if (key == "deviceId") {
          if (!reader.parseNullableString(entry.deviceId)) return entries;
        } else {
          if (!reader.skipValue()) return entries;
        }
        if (reader.consume('}')) {
          break;
        }
        if (!reader.consume(',')) {
          return entries;
        }
      }
    }
    if (!entry.text.empty() && (entry.text.size() <= kMaxPersistUtf16Chars ||
                                 utf16Length(entry.text) <= kMaxPersistUtf16Chars)) {
      if (entry.mime.empty()) {
        entry.mime = "text/plain";
      }
      entries.push_back(std::move(entry));
    }
    if (reader.consume(']')) {
      break;
    }
    if (!reader.consume(',')) {
      break;
    }
  }
  return entries;
}

std::vector<ClipboardHistoryEntry> ClipboardHistoryStore::load() const {
  return parseJson(readFile(filePath_));
}

bool ClipboardHistoryStore::save(
    const std::vector<ClipboardHistoryEntry> &entries) const {
  const bool ok = writeFile(filePath_, serializeJson(entries));
#ifndef _WIN32
  if (ok) {
    ::chmod(filePath_.c_str(), 0600);
  }
#endif
  return ok;
}

bool ClipboardHistoryStore::record(const std::string &text,
                                   bool fromCloud,
                                   const std::string &device,
                                   const std::string &deviceId,
                                   int64_t timeMs,
                                   int limit) const {
  if (text.empty() || utf16Length(text) > kMaxPersistUtf16Chars) {
    return false;
  }
  const int cap = clampLimit(limit);
  std::vector<ClipboardHistoryEntry> entries = load();
  // 如果栈顶已是完全相同的条目且来自云端标记更高或时间戳更新，仍合并为一条并保持来源信息不退化
  bool mergedFromCloud = fromCloud;
  std::string mergedDevice = device;
  std::string mergedDeviceId = deviceId;
  int64_t mergedTime = timeMs > 0 ? timeMs : clipboardNowEpochMs();

  auto it = std::find_if(entries.begin(), entries.end(),
                         [&text](const ClipboardHistoryEntry &e) {
                           return e.text == text;
                         });
  if (it != entries.end()) {
    // 刚从云端拉取并写入系统剪贴板时，宿主紧跟着触发的本机监听不要把栈顶的云端条目覆盖成“本机”
    //（不依赖 5 秒时间差，避免远端复制时间较早或跨设备时钟偏差导致误覆盖）。
    if (!fromCloud && it->fromCloud && it == entries.begin()) {
      return true;
    }
    entries.erase(it);
  }

  ClipboardHistoryEntry item;
  item.text = text;
  item.mime = "text/plain";
  item.timeMs = mergedTime;
  item.fromCloud = mergedFromCloud;
  item.device = std::move(mergedDevice);
  item.deviceId = std::move(mergedDeviceId);
  entries.insert(entries.begin(), std::move(item));

  if (static_cast<int>(entries.size()) > cap) {
    entries.resize(static_cast<size_t>(cap));
  }
  return save(entries);
}

bool ClipboardHistoryStore::removeByText(const std::string &text) const {
  std::vector<ClipboardHistoryEntry> entries = load();
  const size_t before = entries.size();
  entries.erase(std::remove_if(entries.begin(), entries.end(),
                               [&text](const ClipboardHistoryEntry &e) {
                                 return e.text == text;
                               }),
                entries.end());
  if (entries.size() == before) {
    return false;
  }
  return save(entries);
}

bool ClipboardHistoryStore::clear() const { return save({}); }

ClipboardSearchIndex::ClipboardSearchIndex(const std::vector<ClipboardHistoryEntry> &entries) {
  rows_.reserve(entries.size());
  for (const auto &entry : entries) {
    rows_.push_back({toLowerAscii(entry.text), toLowerAscii(entry.device)});
  }
}

std::vector<size_t> ClipboardSearchIndex::search(const std::string &query) const {
  const std::string phrase = toLowerAscii(trimWhitespace(query));
  const auto tokens = tokenizeQuery(phrase);
  if (tokens.empty()) {
    std::vector<size_t> all(rows_.size());
    std::iota(all.begin(), all.end(), size_t{0});
    return all;
  }

  std::vector<size_t> exact, words, devices;
  exact.reserve(rows_.size());
  for (size_t i = 0; i < rows_.size(); ++i) {
    const auto &row = rows_[i];
    if (row.text.find(phrase) != std::string::npos) {
      exact.push_back(i);
      continue;
    }
    bool allInText = true;
    bool matched = true;
    for (const auto &token : tokens) {
      if (token != phrase && row.text.find(token) != std::string::npos) continue;
      allInText = false;
      if (row.device.find(token) == std::string::npos) {
        matched = false;
        break;
      }
    }
    if (matched) (allInText ? words : devices).push_back(i);
  }
  exact.insert(exact.end(), words.begin(), words.end());
  exact.insert(exact.end(), devices.begin(), devices.end());
  return exact;
}

std::vector<ClipboardHistoryEntry> ClipboardHistoryStore::search(
    const std::vector<ClipboardHistoryEntry> &entries,
    const std::string &query) {
  if (trimWhitespace(query).empty()) return entries;
  const auto indices = ClipboardSearchIndex(entries).search(query);
  std::vector<ClipboardHistoryEntry> out;
  out.reserve(indices.size());
  for (size_t index : indices) out.push_back(entries[index]);
  return out;
}

int64_t clipboardNowEpochMs() {
  using namespace std::chrono;
  return duration_cast<milliseconds>(system_clock::now().time_since_epoch())
      .count();
}

bool recordLocalClipboardText(const std::string &text, int64_t timeMs) {
  if (text.empty()) {
    return false;
  }
  const Settings settings = Settings::load();
  if (!settings.clipboardHistoryEnabled) {
    return false;
  }
  ClipboardHistoryStore store;
  return store.record(text, /*fromCloud=*/false, effectiveDeviceName(settings),
                      persistentDeviceId(),
                      timeMs > 0 ? timeMs : clipboardNowEpochMs(),
                      settings.clipboardHistoryLimit);
}

bool consumeClipboardReapplyMarker(const std::string &text, int64_t nowMs) {
  if (text.empty()) {
    return false;
  }
  const std::string markerPath =
      homeDir() +
#ifdef _WIN32
      "\\data\\clipboard\\reapply_marker.txt";
#else
      "/data/clipboard/reapply_marker.txt";
#endif
  const std::string raw = readFile(markerPath);
  if (raw.empty()) {
    return false;
  }
  const size_t nl = raw.find('\n');
  if (nl == std::string::npos) {
    std::remove(markerPath.c_str());
    return false;
  }
  const int64_t markerTs = std::strtoll(raw.substr(0, nl).c_str(), nullptr, 10);
  const int64_t currentMs = nowMs > 0 ? nowMs : clipboardNowEpochMs();
  const int64_t delta = currentMs >= markerTs ? (currentMs - markerTs) : (markerTs - currentMs);
  if (delta > 6000) {
    std::remove(markerPath.c_str());
    return false;
  }
  if (raw.compare(nl + 1, std::string::npos, text) == 0) {
    std::remove(markerPath.c_str());
    return true;
  }
  return false;
}

}  // namespace zg
