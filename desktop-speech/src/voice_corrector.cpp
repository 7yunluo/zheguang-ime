// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "voice_corrector.h"

#include <algorithm>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <limits>
#include <optional>
#include <sstream>

#include "core/fuzzy.h"
#include "core/han_variant.h"
#include "core/paths.h"
#include "core/quick_phrases.h"
#include "core/text.h"
#include "hotwords_loader.h"

namespace zg::speech {
namespace {

constexpr size_t kMinWordLen = 2;
constexpr size_t kMaxWordLen = 6;
constexpr size_t kMaxStandardWordLen = 6;
constexpr float kWordStep = 4.0f;
constexpr float kProtectedBonus = 2.0f;
constexpr float kAssocBonus = 1.5f;
constexpr float kManualVsStandardBonus = 0.5f;

uint32_t nextCp(std::string_view s, size_t &i) {
  const unsigned char b0 = static_cast<unsigned char>(s[i]);
  if (b0 < 0x80u) {
    ++i;
    return b0;
  }
  if ((b0 & 0xE0u) == 0xC0u && i + 1 < s.size()) {
    const unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
    if ((b1 & 0xC0u) == 0x80u) {
      i += 2;
      return ((static_cast<uint32_t>(b0 & 0x1Fu)) << 6) | (b1 & 0x3Fu);
    }
  } else if ((b0 & 0xF0u) == 0xE0u && i + 2 < s.size()) {
    const unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
    const unsigned char b2 = static_cast<unsigned char>(s[i + 2]);
    if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
      i += 3;
      return ((static_cast<uint32_t>(b0 & 0x0Fu)) << 12) |
             ((static_cast<uint32_t>(b1 & 0x3Fu)) << 6) | (b2 & 0x3Fu);
    }
  } else if ((b0 & 0xF8u) == 0xF0u && i + 3 < s.size()) {
    const unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
    const unsigned char b2 = static_cast<unsigned char>(s[i + 2]);
    const unsigned char b3 = static_cast<unsigned char>(s[i + 3]);
    if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
      i += 4;
      return ((static_cast<uint32_t>(b0 & 0x07u)) << 18) |
             ((static_cast<uint32_t>(b1 & 0x3Fu)) << 12) |
             ((static_cast<uint32_t>(b2 & 0x3Fu)) << 6) | (b3 & 0x3Fu);
    }
  }
  ++i;
  return b0;
}

std::vector<uint32_t> toCodepoints(std::string_view s) {
  std::vector<uint32_t> cps;
  cps.reserve(s.size());
  size_t i = 0;
  while (i < s.size()) cps.push_back(nextCp(s, i));
  return cps;
}

void appendCp(uint32_t cp, std::string &out) {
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

std::string sliceUtf8(const std::vector<uint32_t> &cps, size_t start, size_t len) {
  std::string out;
  out.reserve(len * 3);
  const size_t end = std::min(cps.size(), start + len);
  for (size_t i = start; i < end; ++i) appendCp(cps[i], out);
  return out;
}

bool isHanBasic(uint32_t cp) {
  return cp >= 0x4E00u && cp <= 0x9FFFu;
}

bool allHanBasic(const std::vector<uint32_t> &cps) {
  if (cps.empty()) return false;
  for (uint32_t cp : cps) {
    if (!isHanBasic(cp)) return false;
  }
  return true;
}

bool isAsciiAlphaNum(uint32_t cp) {
  return (cp >= '0' && cp <= '9') || (cp >= 'A' && cp <= 'Z') ||
         (cp >= 'a' && cp <= 'z');
}

uint32_t toLowerCp(uint32_t cp) {
  if (cp >= 'A' && cp <= 'Z') return cp - 'A' + 'a';
  return cp;
}

bool isWsByte(unsigned char c) {
  return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\v';
}

std::string_view trimSv(std::string_view sv) {
  while (!sv.empty() && isWsByte(static_cast<unsigned char>(sv.front()))) sv.remove_prefix(1);
  while (!sv.empty() && isWsByte(static_cast<unsigned char>(sv.back()))) sv.remove_suffix(1);
  return sv;
}

std::string normalizePinyinText(std::string_view raw) {
  // Lowercase ASCII and replace UTF-8 U+00FC ('ü', 0xC3 0xBC) with 'v'.
  std::string lowered;
  lowered.reserve(raw.size());
  for (size_t i = 0; i < raw.size();) {
    const unsigned char b0 = static_cast<unsigned char>(raw[i]);
    if (b0 == 0xC3u && i + 1 < raw.size()) {
      const unsigned char b1 = static_cast<unsigned char>(raw[i + 1]);
      if (b1 == 0xBCu || b1 == 0x9Cu) {  // ü / Ü
        lowered.push_back('v');
        i += 2;
        continue;
      }
    }
    if (b0 >= 'A' && b0 <= 'Z') {
      lowered.push_back(static_cast<char>(b0 - 'A' + 'a'));
    } else {
      lowered.push_back(static_cast<char>(b0));
    }
    ++i;
  }
  return lowered;
}

std::vector<std::string> splitPinyinSyllables(std::string_view raw) {
  const std::string norm = normalizePinyinText(raw);
  std::vector<std::string> out;
  std::string cur;
  for (unsigned char c : norm) {
    if (isWsByte(c) || c == '\'') {
      if (!cur.empty()) {
        out.push_back(std::move(cur));
        cur.clear();
      }
    } else {
      cur.push_back(static_cast<char>(c));
    }
  }
  if (!cur.empty()) out.push_back(std::move(cur));
  return out;
}

std::string joinSpace(const std::vector<std::string> &parts) {
  std::string out;
  for (size_t i = 0; i < parts.size(); ++i) {
    if (i > 0) out.push_back(' ');
    out += parts[i];
  }
  return out;
}

VoiceDictCorrector::Target betterTarget(const VoiceDictCorrector::Target *existing,
                                        const VoiceDictCorrector::Target &candidate) {
  if (!existing) return candidate;
  if (candidate.priority != existing->priority) {
    return (candidate.priority > existing->priority) ? candidate : *existing;
  }
  return (candidate.count > existing->count) ? candidate : *existing;
}

uint32_t parseUint32Prefix(std::string_view sv) {
  uint32_t val = 0;
  for (unsigned char c : sv) {
    if (c >= '0' && c <= '9') {
      if (val < 100000000u) val = val * 10u + static_cast<uint32_t>(c - '0');
    } else {
      break;
    }
  }
  return val;
}

bool startsWithSv(std::string_view s, std::string_view prefix) {
  return s.size() >= prefix.size() && s.substr(0, prefix.size()) == prefix;
}

bool endsWithSv(std::string_view s, std::string_view suffix) {
  return s.size() >= suffix.size() && s.substr(s.size() - suffix.size()) == suffix;
}

std::vector<uint32_t> stripBracketRemarks(const std::vector<uint32_t> &cps) {
  std::vector<uint32_t> out;
  out.reserve(cps.size());
  size_t i = 0;
  while (i < cps.size()) {
    const uint32_t c = cps[i];
    uint32_t close = 0;
    if (c == '(') close = ')';
    else if (c == 0xFF08u) close = 0xFF09u;  // （）
    else if (c == '[') close = ']';
    else if (c == 0x3010u) close = 0x3011u;  // 【】
    if (close != 0) {
      size_t j = i + 1;
      bool found = false;
      while (j < cps.size()) {
        if (cps[j] == close) {
          found = true;
          break;
        }
        ++j;
      }
      if (found) {
        out.push_back(' ');
        i = j + 1;
        continue;
      }
    }
    out.push_back(c);
    ++i;
  }
  return out;
}

void ensureHanVariantLoaded(const std::string &homeDir) {
  if (zg::HanVariant::instance().loaded()) return;
  const std::string dataDir = zg::dataDir();
  std::vector<std::string> candidateDirs = {dataDir, zg::systemDataDir()};
  if (!homeDir.empty()) {
    candidateDirs.push_back(homeDir + "/data");
  }
  for (const auto &dir : candidateDirs) {
    if (dir.empty()) continue;
    const std::string t2s = zg::dataFile(dir, "han_t2s.tsv.gz");
    const std::string s2t = zg::dataFile(dir, "han_s2t.tsv.gz");
    if (std::filesystem::is_regular_file(zg::utf8Path(t2s)) &&
        std::filesystem::is_regular_file(zg::utf8Path(s2t))) {
      zg::HanVariant::instance().load(t2s, s2t);
      if (zg::HanVariant::instance().loaded()) return;
    }
  }
}

std::string findFirstExistingFile(const std::vector<std::string> &candidates) {
  std::error_code ec;
  for (const auto &path : candidates) {
    if (!path.empty() && std::filesystem::is_regular_file(zg::utf8Path(path), ec)) {
      return path;
    }
  }
  return {};
}

}  // namespace

// ---- VoiceCorrectionRules ----

uint64_t VoiceCorrectionRules::prefixKey(uint32_t a, uint32_t b) {
  return (static_cast<uint64_t>(toLowerCp(a)) << 32) |
         static_cast<uint64_t>(toLowerCp(b));
}

std::optional<std::pair<std::string, std::string>> VoiceCorrectionRules::parseLine(
    std::string_view line) {
  const std::string_view trimmed = trimSv(line);
  if (trimmed.empty() || trimmed.front() == '#') return std::nullopt;

  static const std::string_view kSeps[] = {"->", "\xE2\x86\x92", "=", "\t"};
  size_t bestPos = std::string_view::npos;
  size_t bestLen = 0;
  for (std::string_view sep : kSeps) {
    const size_t pos = trimmed.find(sep);
    if (pos != std::string_view::npos && pos > 0 && pos < bestPos) {
      bestPos = pos;
      bestLen = sep.size();
    }
  }
  if (bestPos == std::string_view::npos) {
    for (size_t i = 1; i < trimmed.size(); ++i) {
      if (isWsByte(static_cast<unsigned char>(trimmed[i]))) {
        bestPos = i;
        bestLen = 1;
        break;
      }
    }
  }
  if (bestPos == std::string_view::npos) return std::nullopt;
  const std::string_view wrong = trimSv(trimmed.substr(0, bestPos));
  const std::string_view right = trimSv(trimmed.substr(bestPos + bestLen));
  if (wrong.empty() || right.empty() || wrong == right) return std::nullopt;
  return std::make_pair(std::string(wrong), std::string(right));
}

VoiceCorrectionRules VoiceCorrectionRules::parse(std::string_view rulesText) {
  VoiceCorrectionRules out;
  if (trimSv(rulesText).empty()) return out;

  // Preserve order; later line for same wrong key overwrites earlier entry.
  std::vector<std::pair<std::string, std::string>> ordered;
  std::unordered_map<std::string, size_t> indexByWrong;
  size_t pos = 0;
  while (pos < rulesText.size()) {
    size_t end = rulesText.find('\n', pos);
    if (end == std::string_view::npos) end = rulesText.size();
    const auto parsed = parseLine(rulesText.substr(pos, end - pos));
    pos = end + 1;
    if (!parsed.has_value()) continue;
    auto it = indexByWrong.find(parsed->first);
    if (it != indexByWrong.end()) {
      ordered[it->second].second = parsed->second;
    } else {
      indexByWrong[parsed->first] = ordered.size();
      ordered.push_back(*parsed);
    }
  }
  if (ordered.empty()) return out;

  for (const auto &[wrong, right] : ordered) {
    Entry entry;
    entry.wrongCps = toCodepoints(wrong);
    if (entry.wrongCps.empty()) continue;
    entry.right = right;
    for (uint32_t cp : entry.wrongCps) {
      if (isAsciiAlphaNum(cp)) {
        entry.hasAsciiAlphaNum = true;
        break;
      }
    }
    if (entry.wrongCps.size() > 1) {
      const uint64_t key = prefixKey(entry.wrongCps[0], entry.wrongCps[1]);
      out.byPrefix_[key].push_back(std::move(entry));
    } else {
      const uint32_t key = toLowerCp(entry.wrongCps[0]);
      out.single_[key] = std::move(entry);
    }
  }
  for (auto &[key, list] : out.byPrefix_) {
    std::sort(list.begin(), list.end(), [](const Entry &a, const Entry &b) {
      return a.wrongCps.size() > b.wrongCps.size();
    });
    out.size_ += list.size();
  }
  out.size_ += out.single_.size();
  return out;
}

VoiceCorrectionRules VoiceCorrectionRules::loadFromFile(const std::string &path) {
  if (path.empty()) return {};
  const std::string content = zg::readFile(path);
  return parse(content);
}

bool VoiceCorrectionRules::matchesAt(const std::vector<uint32_t> &textCps,
                                     size_t at,
                                     const Entry &entry) const {
  const size_t len = entry.wrongCps.size();
  if (at + len > textCps.size()) return false;
  for (size_t k = 0; k < len; ++k) {
    const uint32_t tc = entry.hasAsciiAlphaNum ? toLowerCp(textCps[at + k]) : textCps[at + k];
    const uint32_t wc = entry.hasAsciiAlphaNum ? toLowerCp(entry.wrongCps[k]) : entry.wrongCps[k];
    if (tc != wc) return false;
  }
  const size_t end = at + len;
  if (isAsciiAlphaNum(entry.wrongCps.front()) && at > 0 && isAsciiAlphaNum(textCps[at - 1])) {
    return false;
  }
  if (isAsciiAlphaNum(entry.wrongCps.back()) && end < textCps.size() &&
      isAsciiAlphaNum(textCps[end])) {
    return false;
  }
  return true;
}

std::string VoiceCorrectionRules::apply(std::string_view text) const {
  if (empty() || text.empty()) return std::string(text);
  const auto cps = toCodepoints(text);
  std::string out;
  bool modified = false;
  size_t copied = 0;
  size_t i = 0;
  while (i < cps.size()) {
    const uint32_t first = toLowerCp(cps[i]);
    const Entry *hit = nullptr;
    if (i + 1 < cps.size()) {
      const auto it = byPrefix_.find(prefixKey(first, cps[i + 1]));
      if (it != byPrefix_.end()) {
        for (const Entry &cand : it->second) {
          if (matchesAt(cps, i, cand)) {
            hit = &cand;
            break;
          }
        }
      }
    }
    if (!hit) {
      const auto it = single_.find(first);
      if (it != single_.end() && matchesAt(cps, i, it->second)) {
        hit = &it->second;
      }
    }
    if (!hit) {
      ++i;
      continue;
    }
    if (!modified) {
      out.reserve(text.size() + 16);
      modified = true;
    }
    for (size_t k = copied; k < i; ++k) appendCp(cps[k], out);
    out += hit->right;
    i += hit->wrongCps.size();
    copied = i;
  }
  if (!modified) return std::string(text);
  for (size_t k = copied; k < cps.size(); ++k) appendCp(cps[k], out);
  return out;
}

// ---- VoiceDictLexicon ----

void VoiceDictLexicon::addPinyin(std::string_view word, std::string_view pinyin, uint32_t weight) {
  const std::string_view w = trimSv(word);
  if (w.empty()) return;
  const auto syls = splitPinyinSyllables(pinyin);
  const auto cps = toCodepoints(w);
  if (syls.empty() || syls.size() != cps.size()) return;
  if (cps.size() == 1 && isHanBasic(cps[0])) {
    auto it = charPinyin_.find(cps[0]);
    if (it == charPinyin_.end() || weight > it->second.second) {
      charPinyin_[cps[0]] = {syls[0], weight};
    }
  } else if (cps.size() >= kMinWordLen && cps.size() <= kMaxStandardWordLen && allHanBasic(cps)) {
    const std::string key(w);
    standardWords_.insert(key);
    const std::string joined = joinSpace(syls);
    auto it = wordPinyin_.find(key);
    if (it == wordPinyin_.end() || weight > it->second.second) {
      wordPinyin_[key] = {joined, weight};
    }
  }
}

void VoiceDictLexicon::addStandardWord(std::string_view word) {
  const std::string_view w = trimSv(word);
  if (!w.empty()) standardWords_.emplace(w);
}

void VoiceDictLexicon::addAssociation(std::string_view prev, std::string_view next) {
  const std::string_view p = trimSv(prev);
  const std::string_view n = trimSv(next);
  if (p.empty()) return;
  std::string ps(p);
  assocWords_.insert(ps);
  if (!n.empty()) {
    assocPairs_[ps].emplace(n);
  }
}

std::string VoiceDictLexicon::pinyinOf(std::string_view word) const {
  const std::string_view w = trimSv(word);
  if (w.empty()) return {};
  const auto cps = toCodepoints(w);
  if (cps.size() == 1) {
    const auto it = charPinyin_.find(cps[0]);
    return it == charPinyin_.end() ? std::string{} : it->second.first;
  }
  const auto wit = wordPinyin_.find(std::string(w));
  if (wit != wordPinyin_.end()) return wit->second.first;
  // Fallback: single-char lookup
  std::string out;
  for (size_t i = 0; i < cps.size(); ++i) {
    const auto cit = charPinyin_.find(cps[i]);
    if (cit == charPinyin_.end()) return {};
    if (i > 0) out.push_back(' ');
    out += cit->second.first;
  }
  return out;
}

bool VoiceDictLexicon::isStandardWord(std::string_view word) const {
  const std::string key(word);
  return assocWords_.find(key) != assocWords_.end() ||
         standardWords_.find(key) != standardWords_.end();
}

bool VoiceDictLexicon::hasAssociation(std::string_view prev, std::string_view next) const {
  const auto it = assocPairs_.find(std::string(prev));
  if (it == assocPairs_.end()) return false;
  return it->second.find(std::string(next)) != it->second.end();
}

std::shared_ptr<VoiceDictLexicon> VoiceDictLexicon::loadFromFiles(
    const std::string &dictYamlPath,
    const std::string &pinyinLexiconPath,
    const std::string &assocZhPath) {
  auto lex = std::make_shared<VoiceDictLexicon>();
  std::error_code ec;

  if (!dictYamlPath.empty() && std::filesystem::is_regular_file(zg::utf8Path(dictYamlPath), ec)) {
    const std::string data = zg::readFile(dictYamlPath);
    size_t pos = 0;
    bool inBody = false;
    while (pos < data.size()) {
      size_t end = data.find('\n', pos);
      if (end == std::string::npos) end = data.size();
      std::string_view line(data.data() + pos, end - pos);
      pos = end + 1;
      if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
      if (!inBody) {
        if (line == "...") inBody = true;
        continue;
      }
      if (line.empty() || line.front() == '#') continue;
      const size_t t1 = line.find('\t');
      if (t1 == std::string_view::npos) continue;
      const size_t t2 = line.find('\t', t1 + 1);
      const std::string_view word = line.substr(0, t1);
      const std::string_view pinyin =
          (t2 == std::string_view::npos) ? line.substr(t1 + 1) : line.substr(t1 + 1, t2 - t1 - 1);
      const uint32_t weight =
          (t2 == std::string_view::npos) ? 0u : parseUint32Prefix(trimSv(line.substr(t2 + 1)));
      lex->addPinyin(word, pinyin, weight);
    }
  }

  if (!pinyinLexiconPath.empty() &&
      std::filesystem::is_regular_file(zg::utf8Path(pinyinLexiconPath), ec)) {
    const std::string data = zg::readTextFile(pinyinLexiconPath);
    size_t pos = 0;
    while (pos < data.size()) {
      size_t end = data.find('\n', pos);
      if (end == std::string::npos) end = data.size();
      std::string_view line(data.data() + pos, end - pos);
      pos = end + 1;
      if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
      if (line.empty() || line.front() == '#') continue;
      const size_t t1 = line.find('\t');
      if (t1 == std::string_view::npos) continue;
      const std::string_view word = trimSv(line.substr(0, t1));
      const std::string_view py = trimSv(line.substr(t1 + 1));
      if (word.empty() || py.empty()) continue;
      const auto cps = toCodepoints(word);
      if (cps.size() == 1 && isHanBasic(cps[0])) {
        if (lex->charPinyin_.find(cps[0]) == lex->charPinyin_.end()) {
          lex->addPinyin(word, py, 0u);
        }
      } else if (cps.size() >= kMinWordLen && cps.size() <= kMaxStandardWordLen &&
                 allHanBasic(cps)) {
        lex->standardWords_.emplace(word);
        if (lex->wordPinyin_.find(std::string(word)) == lex->wordPinyin_.end()) {
          lex->addPinyin(word, py, 0u);
        }
      }
    }
  }

  if (!assocZhPath.empty() && std::filesystem::is_regular_file(zg::utf8Path(assocZhPath), ec)) {
    const std::string data = zg::readTextFile(assocZhPath);
    size_t pos = 0;
    while (pos < data.size()) {
      size_t end = data.find('\n', pos);
      if (end == std::string::npos) end = data.size();
      std::string_view line(data.data() + pos, end - pos);
      pos = end + 1;
      if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
      if (line.empty() || line.front() == '#') continue;
      size_t colStart = 0;
      size_t tab = line.find('\t');
      const std::string_view prev =
          trimSv(tab == std::string_view::npos ? line : line.substr(0, tab));
      if (prev.empty()) continue;
      std::string prevStr(prev);
      lex->assocWords_.insert(prevStr);
      while (tab != std::string_view::npos) {
        colStart = tab + 1;
        tab = line.find('\t', colStart);
        const std::string_view next = trimSv(
            tab == std::string_view::npos ? line.substr(colStart)
                                          : line.substr(colStart, tab - colStart));
        if (!next.empty()) {
          lex->assocPairs_[prevStr].emplace(next);
        }
      }
    }
  }

  return lex;
}

// ---- ContactNameExtractor ----

namespace contact_name_extractor {

std::string extractSingle(std::string_view rawName) {
  const auto stripped = stripBracketRemarks(toCodepoints(rawName));
  if (stripped.empty()) return {};
  size_t i = 0;
  while (i < stripped.size()) {
    if (!isHanBasic(stripped[i])) {
      ++i;
      continue;
    }
    size_t end = i + 1;
    while (end < stripped.size() && isHanBasic(stripped[end])) ++end;
    const size_t len = end - i;
    if (len >= 2 && len <= 4) {
      return sliceUtf8(stripped, i, len);
    }
    return {};
  }
  return {};
}

std::vector<std::string> extractChineseNames(const std::vector<std::string> &rawNames,
                                             size_t limit) {
  if (limit == 0) return {};
  std::vector<std::string> out;
  std::unordered_set<std::string> seen;
  for (const std::string &raw : rawNames) {
    std::string clean = extractSingle(raw);
    if (clean.empty()) continue;
    if (seen.insert(clean).second) {
      out.push_back(std::move(clean));
      if (out.size() >= limit) break;
    }
  }
  return out;
}

}  // namespace contact_name_extractor

// ---- VoiceDictCorrector ----

const std::set<std::string> &defaultVoiceFuzzyIds() {
  static const std::set<std::string> kDefaults = {
      "zh_z", "ch_c", "sh_s", "n_l", "ang_an", "eng_en", "ing_in"};
  return kDefaults;
}

std::string VoiceDictCorrector::normalizeFuzzySyllable(
    std::string_view syllable,
    const std::set<std::string> &fuzzyIds) {
  std::string s = std::string(trimSv(normalizePinyinText(syllable)));
  if (s.empty()) return s;
  if (fuzzyIds.count("zh_z") && startsWithSv(s, "zh")) s = "z" + s.substr(2);
  if (fuzzyIds.count("ch_c") && startsWithSv(s, "ch")) s = "c" + s.substr(2);
  if (fuzzyIds.count("sh_s") && startsWithSv(s, "sh")) s = "s" + s.substr(2);
  if (fuzzyIds.count("n_l") && startsWithSv(s, "l")) s = "n" + s.substr(1);
  if (fuzzyIds.count("f_h") && startsWithSv(s, "h")) s = "f" + s.substr(1);
  if (fuzzyIds.count("r_l") && startsWithSv(s, "r")) s = "l" + s.substr(1);
  if (fuzzyIds.count("iang_ian") && endsWithSv(s, "iang")) {
    s.resize(s.size() - 4);
    s += "ian";
  }
  if (fuzzyIds.count("uang_uan") && endsWithSv(s, "uang")) {
    s.resize(s.size() - 4);
    s += "uan";
  }
  if (fuzzyIds.count("ang_an") && endsWithSv(s, "ang")) {
    s.resize(s.size() - 3);
    s += "an";
  }
  if (fuzzyIds.count("eng_en") && endsWithSv(s, "eng")) {
    s.resize(s.size() - 3);
    s += "en";
  }
  if (fuzzyIds.count("ing_in") && endsWithSv(s, "ing")) {
    s.resize(s.size() - 3);
    s += "in";
  }
  return s;
}

VoiceDictCorrector VoiceDictCorrector::build(
    const std::vector<Target> &targets,
    const std::set<std::string> &fuzzyIds,
    const std::unordered_set<std::string> &protectedWords,
    std::shared_ptr<const VoiceDictLexicon> lexicon) {
  VoiceDictCorrector out;
  if (targets.empty()) return out;

  out.fuzzyIds_ = zg::normalizeFuzzyIds(fuzzyIds);
  out.protectedWords_ = protectedWords;
  out.lexicon_ = std::move(lexicon);
  out.maxWordLength_ = kMinWordLen;

  for (const Target &raw : targets) {
    const std::string_view wordView = trimSv(raw.word);
    const auto cps = toCodepoints(wordView);
    if (cps.size() < kMinWordLen || cps.size() > kMaxWordLen || !allHanBasic(cps)) {
      continue;
    }
    std::string rawPy = std::string(trimSv(raw.pinyin));
    if (rawPy.empty() && out.lexicon_) {
      rawPy = out.lexicon_->pinyinOf(wordView);
    }
    const auto syls = splitPinyinSyllables(rawPy);
    if (syls.size() != cps.size()) continue;

    out.maxWordLength_ = std::max(out.maxWordLength_, cps.size());
    const std::string word(wordView);
    auto pit = out.wordPriority_.find(word);
    if (pit == out.wordPriority_.end() || raw.priority > pit->second) {
      out.wordPriority_[word] = raw.priority;
    }

    Target clean;
    clean.word = word;
    clean.pinyin = joinSpace(syls);
    clean.priority = raw.priority;
    clean.count = raw.count;

    auto eit = out.exactIndex_.find(clean.pinyin);
    out.exactIndex_[clean.pinyin] = betterTarget(eit == out.exactIndex_.end() ? nullptr : &eit->second, clean);

    if (!out.fuzzyIds_.empty()) {
      std::vector<std::string> fSyls;
      fSyls.reserve(syls.size());
      for (const std::string &syl : syls) {
        fSyls.push_back(normalizeFuzzySyllable(syl, out.fuzzyIds_));
      }
      const std::string fKey = joinSpace(fSyls);
      auto fit = out.fuzzyIndex_.find(fKey);
      out.fuzzyIndex_[fKey] = betterTarget(fit == out.fuzzyIndex_.end() ? nullptr : &fit->second, clean);
    }
  }

  return out;
}

bool VoiceDictCorrector::isStandardWord(const std::string &word) const {
  return lexicon_ && lexicon_->isStandardWord(word);
}

bool VoiceDictCorrector::hasAssociation(const std::string &prev, const std::string &next) const {
  return lexicon_ && lexicon_->hasAssociation(prev, next);
}

std::vector<std::string> VoiceDictCorrector::runSyllables(
    const std::vector<uint32_t> &runCps,
    const std::string &runUtf8) const {
  if (!lexicon_) return std::vector<std::string>(runCps.size());
  const std::string whole = lexicon_->pinyinOf(runUtf8);
  if (!whole.empty()) {
    auto parts = splitPinyinSyllables(whole);
    if (parts.size() == runCps.size()) return parts;
  }
  std::vector<std::string> out(runCps.size());
  for (size_t i = 0; i < runCps.size(); ++i) {
    out[i] = lexicon_->pinyinOf(sliceUtf8(runCps, i, 1));
  }
  return out;
}

std::optional<float> VoiceDictCorrector::replacementScore(
    const std::string &slice,
    size_t sliceLen,
    const Target &target,
    bool fuzzy) const {
  if (slice == target.word) return std::nullopt;
  const auto pit = wordPriority_.find(slice);
  if (pit != wordPriority_.end() && pit->second >= target.priority) return std::nullopt;
  if (protectedWords_.find(slice) != protectedWords_.end()) return std::nullopt;

  const float base = kWordStep * static_cast<float>(sliceLen - 1);
  if (isStandardWord(slice)) {
    if (fuzzy || target.priority != kPriorityManual) return std::nullopt;
    return base + kManualVsStandardBonus;
  }

  if (fuzzy) {
    if (target.priority < kPriorityImported) return std::nullopt;
    const float penalty = (target.priority >= kPriorityManual) ? 2.0f : 2.5f;
    return base - penalty;
  }

  float penalty = 2.0f;
  if (target.priority >= kPriorityManual) {
    penalty = 1.0f;
  } else if (target.priority >= kPriorityImported) {
    penalty = 1.5f;
  }
  return base - penalty;
}

std::string VoiceDictCorrector::correctHanRun(const std::vector<uint32_t> &runCps) const {
  const size_t n = runCps.size();
  const std::string runUtf8 = sliceUtf8(runCps, 0, n);
  const auto syllables = runSyllables(runCps, runUtf8);

  const float kNegInf = -std::numeric_limits<float>::infinity();
  std::vector<float> dpScore(n + 1, kNegInf);
  std::vector<int> dpPrev(n + 1, -1);
  std::vector<std::string> dpText(n + 1);
  std::vector<bool> dpChanged(n + 1, false);
  dpScore[0] = 0.0f;

  auto relax = [&](size_t from, size_t to, const std::string &token, float edgeScore, bool changed) {
    const float total = dpScore[from] + edgeScore;
    if (total > dpScore[to]) {
      dpScore[to] = total;
      dpPrev[to] = static_cast<int>(from);
      dpText[to] = token;
      dpChanged[to] = changed;
    }
  };

  const size_t maxScan = std::max(maxWordLength_, kMaxStandardWordLen);
  for (size_t i = 0; i < n; ++i) {
    if (dpScore[i] == kNegInf) continue;
    const std::string &prevToken = dpText[i];

    // 1. Keep single character.
    const std::string chStr = sliceUtf8(runCps, i, 1);
    const float charAssoc = (i > 0 && hasAssociation(prevToken, chStr)) ? kAssocBonus : 0.0f;
    relax(i, i + 1, chStr, charAssoc, false);

    // 2. Keep intact standard word or protected word.
    const size_t maxKeepLen = std::min(maxScan, n - i);
    for (size_t len = 2; len <= maxKeepLen; ++len) {
      const std::string slice = sliceUtf8(runCps, i, len);
      const bool inStd = isStandardWord(slice);
      const bool inProt = protectedWords_.find(slice) != protectedWords_.end();
      if (!inStd && !inProt) continue;
      const float base = kWordStep * static_cast<float>(len - 1);
      const float protBonus = inProt ? kProtectedBonus : 0.0f;
      const float assoc = (i > 0 && hasAssociation(prevToken, slice)) ? kAssocBonus : 0.0f;
      relax(i, i + len, slice, base + protBonus + assoc, false);
    }

    // 3. Exact or fuzzy homophone replacement from user dictionary.
    const size_t maxTargetLen = std::min(maxWordLength_, n - i);
    for (size_t len = maxTargetLen; len >= 2; --len) {
      bool allKnown = true;
      for (size_t k = i; k < i + len; ++k) {
        if (syllables[k].empty()) {
          allKnown = false;
          break;
        }
      }
      if (!allKnown) continue;
      std::string exactKey;
      std::string fuzzyKey;
      for (size_t k = i; k < i + len; ++k) {
        if (k > i) {
          exactKey.push_back(' ');
          if (!fuzzyIds_.empty()) fuzzyKey.push_back(' ');
        }
        exactKey += syllables[k];
        if (!fuzzyIds_.empty()) {
          fuzzyKey += normalizeFuzzySyllable(syllables[k], fuzzyIds_);
        }
      }
      const std::string slice = sliceUtf8(runCps, i, len);

      const auto eit = exactIndex_.find(exactKey);
      if (eit != exactIndex_.end()) {
        const auto bonus = replacementScore(slice, len, eit->second, false);
        if (bonus.has_value()) {
          const float assoc = (i > 0 && hasAssociation(prevToken, eit->second.word))
                                  ? kAssocBonus
                                  : 0.0f;
          relax(i, i + len, eit->second.word, *bonus + assoc, true);
        }
      }

      if (!fuzzyIds_.empty()) {
        const auto fit = fuzzyIndex_.find(fuzzyKey);
        if (fit != fuzzyIndex_.end()) {
          const auto bonus = replacementScore(slice, len, fit->second, true);
          if (bonus.has_value()) {
            const float assoc = (i > 0 && hasAssociation(prevToken, fit->second.word))
                                    ? kAssocBonus
                                    : 0.0f;
            relax(i, i + len, fit->second.word, *bonus + assoc, true);
          }
        }
      }
    }
  }

  int cursor = static_cast<int>(n);
  bool anyChanged = false;
  std::vector<std::string> parts;
  while (cursor > 0) {
    const int prev = dpPrev[static_cast<size_t>(cursor)];
    if (prev < 0) return {};
    if (dpChanged[static_cast<size_t>(cursor)]) anyChanged = true;
    parts.push_back(dpText[static_cast<size_t>(cursor)]);
    cursor = prev;
  }
  if (!anyChanged) return {};

  std::string out;
  out.reserve(runUtf8.size() + 8);
  for (size_t idx = parts.size(); idx-- > 0;) out += parts[idx];
  return out;
}

std::string VoiceDictCorrector::correct(std::string_view text) const {
  if (empty() || text.size() < 2) return std::string(text);
  const auto cps = toCodepoints(text);
  if (cps.size() < 2) return std::string(text);

  std::string out;
  bool modified = false;
  size_t copied = 0;
  size_t i = 0;
  while (i < cps.size()) {
    if (!isHanBasic(cps[i])) {
      ++i;
      continue;
    }
    size_t runEnd = i + 1;
    while (runEnd < cps.size() && isHanBasic(cps[runEnd])) ++runEnd;
    if (runEnd - i >= 2) {
      const std::vector<uint32_t> run(cps.begin() + static_cast<ptrdiff_t>(i),
                                      cps.begin() + static_cast<ptrdiff_t>(runEnd));
      const std::string corrected = correctHanRun(run);
      if (!corrected.empty()) {
        if (!modified) {
          out.reserve(text.size() + 16);
          modified = true;
        }
        for (size_t k = copied; k < i; ++k) appendCp(cps[k], out);
        out += corrected;
        copied = runEnd;
      }
    }
    i = runEnd;
  }
  if (!modified) return std::string(text);
  for (size_t k = copied; k < cps.size(); ++k) appendCp(cps[k], out);
  return out;
}

// ---- VoiceCorrector ----

VoiceCorrector::VoiceCorrector(VoiceDictCorrector dictCorrector,
                               VoiceCorrectionRules rules,
                               bool traditional)
    : dictCorrector_(std::move(dictCorrector)),
      rules_(std::move(rules)),
      traditional_(traditional) {}

VoiceCorrector VoiceCorrector::loadFromHome(const std::string &homeDir,
                                            const zg::Settings &settings,
                                            bool traditionalOverride,
                                            bool useOverride) {
  const std::string baseHome = homeDir.empty() ? zg::homeDir() : homeDir;
  const bool traditional = useOverride ? traditionalOverride : settings.traditional;
  if (traditional) {
    ensureHanVariantLoaded(baseHome);
  }

  const std::string dictYaml = findFirstExistingFile({
      baseHome + "/shared/zheguang_pinyin_26.dict.yaml",
      zg::sharedDir() + "/zheguang_pinyin_26.dict.yaml",
      zg::systemSharedDir() + "/zheguang_pinyin_26.dict.yaml",
  });
  const std::string pyLex = findFirstExistingFile({
      baseHome + "/data/pinyin_lexicon.tsv.gz",
      zg::dataFile(zg::dataDir(), "pinyin_lexicon.tsv.gz"),
      zg::systemDataDir() + "/pinyin_lexicon.tsv.gz",
  });
  const std::string assocZh = findFirstExistingFile({
      baseHome + "/data/assoc_zh.tsv.gz",
      zg::dataFile(zg::dataDir(), "assoc_zh.tsv.gz"),
      zg::systemDataDir() + "/assoc_zh.tsv.gz",
  });

  auto lexicon = VoiceDictLexicon::loadFromFiles(dictYaml, pyLex, assocZh);

  std::vector<VoiceDictCorrector::Target> targets;
  const auto entries = collectUserDictEntries(baseHome);
  for (const auto &entry : entries) {
    VoiceDictCorrector::Target t;
    t.word = entry.word;
    t.pinyin = entry.pinyin;
    t.priority = entry.priority;
    t.count = entry.count;
    targets.push_back(std::move(t));
  }

  const std::set<std::string> fuzzyIds =
      settings.fuzzyEnabled ? zg::normalizeFuzzyIds(settings.fuzzyRules)
                            : defaultVoiceFuzzyIds();

  auto dictCorrector = VoiceDictCorrector::build(targets, fuzzyIds, {}, lexicon);
  auto rules = VoiceCorrectionRules::loadFromFile(baseHome + "/data/voice_correction_rules.txt");
  return VoiceCorrector(std::move(dictCorrector), std::move(rules), traditional);
}

std::string VoiceCorrector::apply(std::string_view text) const {
  if (text.empty()) return {};
  std::string out = dictCorrector_.correct(text);
  out = rules_.apply(out);
  if (traditional_ && zg::HanVariant::instance().loaded()) {
    out = zg::HanVariant::instance().toTraditional(out);
  }
  return out;
}

}  // namespace zg::speech
