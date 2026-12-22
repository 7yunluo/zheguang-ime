// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "hotwords_loader.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <set>
#include <unordered_set>

#include "core/paths.h"
#include "core/quick_phrases.h"
#include "core/text.h"

namespace zg::speech {
namespace {

constexpr const char *kSpPrefix = "\xE2\x96\x81";  // U+2581 '▁'

bool isWsByte(unsigned char c) {
  return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\v';
}

std::string_view trimSv(std::string_view sv) {
  while (!sv.empty() && isWsByte(static_cast<unsigned char>(sv.front()))) sv.remove_prefix(1);
  while (!sv.empty() && isWsByte(static_cast<unsigned char>(sv.back()))) sv.remove_suffix(1);
  return sv;
}

bool isValidHotwordHan(std::string_view word, std::vector<std::string> *outChars = nullptr) {
  const std::string s(word);
  const auto chars = zg::utf8Split(s);
  if (chars.size() < 2 || chars.size() > 6) return false;
  for (const auto &ch : chars) {
    const uint32_t cp = zg::utf8Codepoint(ch);
    if (cp < 0x4E00u || cp > 0x9FFFu) return false;
  }
  if (outChars) *outChars = chars;
  return true;
}

int parsePositiveInt(std::string_view sv, int fallback) {
  sv = trimSv(sv);
  if (sv.empty()) return fallback;
  int val = 0;
  bool any = false;
  for (unsigned char c : sv) {
    if (c >= '0' && c <= '9') {
      any = true;
      if (val < 100000000) val = val * 10 + (c - '0');
    } else {
      break;
    }
  }
  return (any && val > 0) ? val : fallback;
}

void readUserDictTabFile(const std::filesystem::path &file,
                         int priority,
                         int minCount,
                         std::vector<CollectedUserWord> &out) {
  std::ifstream in(file, std::ios::binary);
  if (!in) return;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const std::string_view trimmed = trimSv(line);
    if (trimmed.empty() || trimmed.front() == '#') continue;
    const size_t t1 = trimmed.find('\t');
    const std::string_view word =
        trimSv(t1 == std::string_view::npos ? trimmed : trimmed.substr(0, t1));
    if (!isValidHotwordHan(word)) continue;
    std::string_view pinyin;
    int count = 1;
    if (t1 != std::string_view::npos) {
      const size_t t2 = trimmed.find('\t', t1 + 1);
      pinyin = trimSv(t2 == std::string_view::npos
                          ? trimmed.substr(t1 + 1)
                          : trimmed.substr(t1 + 1, t2 - t1 - 1));
      if (t2 != std::string_view::npos) {
        count = parsePositiveInt(trimmed.substr(t2 + 1), 1);
      }
    }
    if (count < minCount) continue;
    CollectedUserWord item;
    item.word = std::string(word);
    item.pinyin = std::string(pinyin);
    item.priority = priority;
    item.count = count;
    out.push_back(std::move(item));
  }
}

void readQuickPhraseFile(const std::filesystem::path &file,
                         std::vector<CollectedUserWord> &out) {
  const std::string raw = zg::readFile(zg::pathToUtf8(file));
  if (raw.empty()) return;
  const auto parsed = zg::parseQuickPhrases(raw);
  for (const auto &qp : parsed) {
    const std::string_view content = trimSv(qp.content);
    if (isValidHotwordHan(content)) {
      CollectedUserWord item;
      item.word = std::string(content);
      item.priority = 2;
      item.count = 1;
      out.push_back(std::move(item));
    }
  }
}

void readRimeQuickPhraseTable(const std::filesystem::path &file,
                              std::vector<CollectedUserWord> &out) {
  std::ifstream in(file, std::ios::binary);
  if (!in) return;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const std::string_view trimmed = trimSv(line);
    if (trimmed.empty() || trimmed.front() == '#') continue;
    const size_t t1 = trimmed.find('\t');
    const std::string_view word =
        trimSv(t1 == std::string_view::npos ? trimmed : trimmed.substr(0, t1));
    if (!isValidHotwordHan(word)) continue;
    CollectedUserWord item;
    item.word = std::string(word);
    item.priority = 2;
    item.count = 1;
    out.push_back(std::move(item));
  }
}

std::vector<std::filesystem::path> importedUserDictFiles(const std::filesystem::path &root) {
  namespace fs = std::filesystem;
  std::vector<fs::path> files;
  std::set<std::string> userDictIds;
  bool hasManifest = false;
  {
    std::ifstream manifest(root / "dicts.tsv");
    if (manifest) {
      hasManifest = true;
      std::string line;
      while (std::getline(manifest, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        const auto fields = zg::split(line, '\t');
        if (fields.size() >= 5 && fields[4] == "user") {
          userDictIds.insert(fields[0]);
        }
      }
    }
  }
  std::error_code ec;
  const fs::path dictsDir = root / "dicts";
  if (fs::is_directory(dictsDir, ec)) {
    for (const auto &entry : fs::directory_iterator(dictsDir, ec)) {
      if (!entry.is_regular_file(ec) || entry.path().extension() != ".txt") continue;
      const std::string id = zg::pathToUtf8(entry.path().stem());
      if (hasManifest && userDictIds.count(id) == 0) continue;
      files.push_back(entry.path());
    }
    std::sort(files.begin(), files.end());
  }
  return files;
}

std::unordered_set<std::string> loadValidTokens(const std::string &tokensPath) {
  std::unordered_set<std::string> valid;
  std::ifstream in(zg::utf8Path(tokensPath), std::ios::binary);
  if (!in) return valid;
  valid.reserve(8192);
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const size_t sp = line.find(' ');
    const std::string_view tok = trimSv(sp == std::string::npos ? std::string_view(line)
                                                                : std::string_view(line).substr(0, sp));
    if (!tok.empty()) valid.emplace(tok);
  }
  return valid;
}

bool cjkSpelledAsWordsFromSet(const std::unordered_set<std::string> &tokens) {
  bool spelled = false;
  for (const auto &token : tokens) {
    if (token.size() == 3) {
      const unsigned char lead = static_cast<unsigned char>(token[0]);
      if (lead >= 0xE4u && lead <= 0xE9u) {
        return false;
      }
    }
    if (!spelled && token.size() == 6 && token.compare(0, 3, kSpPrefix) == 0) {
      const unsigned char lead = static_cast<unsigned char>(token[3]);
      if (lead >= 0xE4u && lead <= 0xE9u) {
        spelled = true;
      }
    }
  }
  return spelled;
}

void sortTierByCountDesc(std::vector<CollectedUserWord> &vec, size_t startIdx) {
  if (startIdx >= vec.size()) return;
  std::stable_sort(vec.begin() + static_cast<ptrdiff_t>(startIdx), vec.end(),
                   [](const CollectedUserWord &a, const CollectedUserWord &b) {
                     return a.count > b.count;
                   });
}

}  // namespace

std::vector<CollectedUserWord> collectUserDictEntries(const std::string &homeDir) {
  namespace fs = std::filesystem;
  const fs::path home = zg::utf8Path(homeDir.empty() ? zg::homeDir() : homeDir);
  const fs::path userdictRoot = home / "data" / "userdict";

  std::vector<CollectedUserWord> result;
  std::error_code ec;

  // 1. Manual user words (highest priority = 3), highest frequency first.
  const size_t manualStart = result.size();
  readUserDictTabFile(userdictRoot / "user_words.txt", 3, 1, result);
  for (size_t i = manualStart; i < result.size(); ++i) result[i].explicitCustom = true;
  sortTierByCountDesc(result, manualStart);

  // 2. Quick phrases (priority = 2).
  const size_t qpStart = result.size();
  readQuickPhraseFile(home / "data" / "quick_phrases.txt", result);
  const fs::path userDir = home / "user";
  if (fs::is_directory(userDir, ec)) {
    std::vector<fs::path> qpFiles;
    for (const auto &entry : fs::directory_iterator(userDir, ec)) {
      if (!entry.is_regular_file(ec)) continue;
      const std::string name = zg::pathToUtf8(entry.path().filename());
      if (name.rfind("quick_phrase_", 0) == 0 && entry.path().extension() == ".txt") {
        qpFiles.push_back(entry.path());
      }
    }
    std::sort(qpFiles.begin(), qpFiles.end());
    for (const auto &f : qpFiles) readRimeQuickPhraseTable(f, result);
  }
  for (size_t i = qpStart; i < result.size(); ++i) result[i].explicitCustom = true;

  // 3. High-frequency learned words (count >= 3, priority = 1), sorted by frequency descending
  // so alphabetical file order never floods hotwords with "a..." words.
  const size_t learnedStart = result.size();
  readUserDictTabFile(userdictRoot / "learned.txt", 1, 3, result);
  sortTierByCountDesc(result, learnedStart);

  // 4. Imported user dicts (priority = 2 for corrector, ordered after learned for hotword cap),
  // sorted by frequency descending.
  const size_t importedStart = result.size();
  for (const auto &f : importedUserDictFiles(userdictRoot)) {
    readUserDictTabFile(f, 2, 1, result);
  }
  sortTierByCountDesc(result, importedStart);

  return result;
}

std::string buildHotwordsFromHome(
    const std::string &homeDir,
    size_t maxWords,
    const std::function<bool(std::string_view)> &isStandardWord) {
  if (maxWords == 0) return {};
  const std::string baseHome = homeDir.empty() ? zg::homeDir() : homeDir;
  const auto entries = collectUserDictEntries(baseHome);
  if (entries.empty()) return {};

  std::vector<std::string> words;
  words.reserve(std::min(entries.size(), maxWords));
  std::unordered_set<std::string> seen;
  for (const auto &e : entries) {
    if (!e.explicitCustom && isStandardWord && isStandardWord(e.word)) {
      continue;
    }
    if (!seen.insert(e.word).second) continue;
    words.push_back(e.word);
    if (words.size() >= maxWords) break;
  }
  if (words.empty()) return {};

  std::string content;
  for (const auto &w : words) {
    content += w;
    content.push_back('\n');
  }

  const std::string outPath = baseHome + "/data/speech_hotwords.txt";
  std::error_code ec;
  if (std::filesystem::is_regular_file(zg::utf8Path(outPath), ec)) {
    if (zg::readFile(outPath) == content) {
      return outPath;
    }
  }
  if (!zg::writeFile(outPath, content)) {
    return {};
  }
  return outPath;
}

bool tokensUseSentencePiece(const std::string &tokensPath) {
  std::ifstream in(zg::utf8Path(tokensPath), std::ios::binary);
  if (!in) return false;
  std::string line;
  for (int i = 0; i < 40 && std::getline(in, line); ++i) {
    if (line.size() >= 3 && line.compare(0, 3, kSpPrefix) == 0) {
      return true;
    }
  }
  return false;
}

bool cjkSpelledAsWords(const std::string &tokensPath) {
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return false;
  return cjkSpelledAsWordsFromSet(validTokens);
}

std::string prepareBpeVocab(const std::string &tokensPath, const std::string &modelDir) {
  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path tokPath = zg::utf8Path(tokensPath);
  if (!fs::is_regular_file(tokPath, ec)) return {};

  const fs::path vocabPath = zg::utf8Path(modelDir) / "bpe.vocab";
  if (fs::is_regular_file(vocabPath, ec) && fs::file_size(vocabPath, ec) > 0 &&
      fs::last_write_time(vocabPath, ec) >= fs::last_write_time(tokPath, ec)) {
    // Regenerate legacy buggy bpe.vocab files that put `<unk>\t0.0` ahead of negative token scores.
    std::ifstream check(vocabPath, std::ios::binary);
    std::string firstLine;
    if (check && std::getline(check, firstLine) && firstLine.rfind("<unk>\t", 0) != 0) {
      return zg::pathToUtf8(vocabPath);
    }
  }

  std::ifstream in(tokPath, std::ios::binary);
  if (!in) return {};

  // Match MSIME's x-asr-zh-en-bpe.vocab: every piece from tokens.txt at uniform score 0.0,
  // with no artificial <unk> entry outscoring valid pieces during SentencePiece Viterbi encoding.
  std::string out;
  out.reserve(65536);
  std::unordered_set<std::string> seen;
  seen.reserve(8192);

  size_t lineCount = 0;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const size_t sp = line.find(' ');
    const std::string_view piece = trimSv(sp == std::string::npos ? std::string_view(line)
                                                                  : std::string_view(line).substr(0, sp));
    if (!piece.empty()) {
      std::string pieceStr(piece);
      if (seen.insert(pieceStr).second) {
        out += pieceStr;
        out += "\t0.0\n";
        ++lineCount;
      }
    }
  }
  if (lineCount == 0) return {};
  const std::string outPath = zg::pathToUtf8(vocabPath);
  return zg::writeFile(outPath, out) ? outPath : std::string{};
}

std::string prepareTransducerHotwords(const std::string &tokensPath,
                                      const std::string &rawHotwordsPath,
                                      std::string &outModelingUnit,
                                      size_t maxWords) {
  outModelingUnit = "cjkchar";
  if (tokensPath.empty() || rawHotwordsPath.empty() || maxWords == 0) return {};
  std::error_code ec;
  const std::filesystem::path rawPath = zg::utf8Path(rawHotwordsPath);
  if (!std::filesystem::is_regular_file(rawPath, ec) ||
      !std::filesystem::is_regular_file(zg::utf8Path(tokensPath), ec)) {
    return {};
  }
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return {};

  const bool spacedCjk = cjkSpelledAsWordsFromSet(validTokens);
  outModelingUnit = spacedCjk ? "bpe" : "cjkchar";

  std::ifstream in(rawPath, std::ios::binary);
  if (!in) return {};
  std::string joined;
  std::string line;
  std::vector<std::string> chars;
  size_t kept = 0;
  while (kept < maxWords && std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (!isValidHotwordHan(word, &chars)) continue;
    bool usable = true;
    for (const auto &ch : chars) {
      if (spacedCjk) {
        if (validTokens.find(std::string(kSpPrefix) + ch) == validTokens.end()) {
          usable = false;
          break;
        }
      } else {
        if (validTokens.find(ch) == validTokens.end()) {
          usable = false;
          break;
        }
      }
    }
    if (!usable) continue;
    if (spacedCjk) {
      for (size_t i = 0; i < chars.size(); ++i) {
        if (i > 0) joined.push_back(' ');
        joined += chars[i];
      }
    } else {
      joined.append(word);
    }
    joined.push_back('\n');
    ++kept;
  }
  return joined;
}

std::string prepareBpeHotwords(const std::string &tokensPath, const std::string &rawHotwordsPath) {
  if (tokensPath.empty() || rawHotwordsPath.empty()) return {};
  std::error_code ec;
  const std::filesystem::path rawPath = zg::utf8Path(rawHotwordsPath);
  if (!std::filesystem::is_regular_file(rawPath, ec) ||
      !std::filesystem::is_regular_file(zg::utf8Path(tokensPath), ec)) {
    return {};
  }
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return {};
  const bool spacedCjk = cjkSpelledAsWordsFromSet(validTokens);

  std::ifstream in(rawPath, std::ios::binary);
  if (!in) return {};
  std::string content;
  std::string line;
  std::vector<std::string> chars;
  size_t kept = 0;
  while (kept < 200 && std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (!isValidHotwordHan(word, &chars)) continue;
    bool allInVocab = true;
    for (const auto &ch : chars) {
      if (spacedCjk) {
        if (validTokens.find(std::string(kSpPrefix) + ch) == validTokens.end()) {
          allInVocab = false;
          break;
        }
      } else if (validTokens.find(std::string(kSpPrefix) + ch) == validTokens.end() &&
                 validTokens.find(ch) == validTokens.end()) {
        allInVocab = false;
        break;
      }
    }
    if (allInVocab) {
      if (spacedCjk) {
        for (size_t i = 0; i < chars.size(); ++i) {
          if (i > 0) content.push_back(' ');
          content += chars[i];
        }
      } else {
        content.append(word);
      }
      content += " :1.8\n";
      ++kept;
    }
  }
  if (content.empty()) return {};
  const std::string outPath = zg::pathToUtf8(rawPath.parent_path() / "hotwords.bpe.txt");
  return zg::writeFile(outPath, content) ? outPath : std::string{};
}

std::string prepareTokenizedHotwords(const std::string &tokensPath,
                                     const std::string &rawHotwordsPath) {
  if (tokensPath.empty() || rawHotwordsPath.empty()) return {};
  std::error_code ec;
  const std::filesystem::path rawPath = zg::utf8Path(rawHotwordsPath);
  if (!std::filesystem::is_regular_file(rawPath, ec) ||
      !std::filesystem::is_regular_file(zg::utf8Path(tokensPath), ec)) {
    return {};
  }
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return {};

  std::ifstream in(rawPath, std::ios::binary);
  if (!in) return {};
  std::string content;
  std::string line;
  std::vector<std::string> chars;
  std::vector<std::string> mapped;
  while (std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (!isValidHotwordHan(word, &chars)) continue;
    mapped.clear();
    bool allMatched = true;
    for (const auto &ch : chars) {
      const std::string sp = std::string(kSpPrefix) + ch;
      if (validTokens.find(sp) != validTokens.end()) {
        mapped.push_back(sp);
      } else if (validTokens.find(ch) != validTokens.end()) {
        mapped.push_back(ch);
      } else {
        allMatched = false;
        break;
      }
    }
    if (allMatched && !mapped.empty()) {
      for (size_t i = 0; i < mapped.size(); ++i) {
        if (i > 0) content.push_back(' ');
        content += mapped[i];
      }
      content += " :1.8\n";
    }
  }
  if (content.empty()) return {};
  const std::string outPath = zg::pathToUtf8(rawPath.parent_path() / "hotwords.tokenized.txt");
  return zg::writeFile(outPath, content) ? outPath : std::string{};
}

std::string prepareQwen3Hotwords(const std::string &rawHotwordsPath,
                                 size_t maxWords,
                                 size_t maxBytes) {
  if (rawHotwordsPath.empty() || maxWords == 0 || maxBytes == 0) return {};
  std::ifstream in(zg::utf8Path(rawHotwordsPath), std::ios::binary);
  if (!in) return {};

  std::string out;
  size_t count = 0;
  std::string line;
  while (count < maxWords && std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (word.empty()) continue;
    const size_t needed = (out.empty() ? 0 : 1) + word.size();
    if (out.size() + needed > maxBytes) break;
    if (!out.empty()) out.push_back(',');
    out.append(word);
    ++count;
  }
  return out;
}

}  // namespace zg::speech
