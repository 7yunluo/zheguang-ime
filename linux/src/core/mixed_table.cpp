// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/mixed_table.h"

#include <algorithm>
#include <cstdlib>
#include <filesystem>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "core/mixed.h"
#include "core/paths.h"
#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

/** 表写法的版本，改了写法就抬它，旧表会按新格式重写。 */
constexpr int kFormat = 2;

/** 混词没有词频来源，统一用这个权重。 */
constexpr int kMixedWeight = 100;

/** 补全候选一次最多写几条。 */
constexpr size_t kCompletionLimit = 3;

/** 输入至少这么多个键才有补全行。 */
constexpr size_t kCompletionMinKeys = 3;

/** 英文候选的词条文件。 */
constexpr const char *kEnglishAsset = "/mixed/en.txt";
/** 中英混词的文件。 */
constexpr const char *kMixedAsset = "/mixed/cn_en.txt";
/** 表写好了之后留的签名文件。 */
constexpr const char *kStampFile = "/mixed.hash";

/** 词条里的一块：pinyin 为真时是拼音音节，否则是一段拉丁字母。 */
struct Block {
  std::string text;
  bool pinyin = false;
};

/** 一条词条：上屏文本、权重与块序列。 */
struct Entry {
  std::string text;
  int weight = kMixedWeight;
  std::vector<Block> blocks;
};

/** 表里的一行。 */
struct Row {
  std::string text;
  std::string code;
  int weight = kMixedWeight;
  bool english = false;
};

/** 要写的一份表：文件名、收哪类词条、按哪个方案编码（空 schemaId 是全拼）。 */
struct TableSpec {
  const char *file;
  bool english;
  const char *schemaId;
};

const TableSpec kTables[] = {
    {"mixed_en.txt", true, ""},
    {"mixed_pinyin.txt", false, ""},
    {"mixed_flypy.txt", false, "zheguang_flypy"},
    {"mixed_ziranma.txt", false, "zheguang_ziranma"},
    {"mixed_microsoft.txt", false, "zheguang_microsoft"},
};

std::string lowerAscii(const std::string &text) {
  std::string out = text;
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') {
      c = static_cast<char>(c - 'A' + 'a');
    }
  }
  return out;
}

bool startsWithHash(const std::string &line) {
  const size_t begin = line.find_first_not_of(" \t\r");
  return begin != std::string::npos && line[begin] == '#';
}

/** 解析 `词<TAB>权重`；支持纯英文词与安全技术词（如 k8s / mp4 / utf8）。 */
std::vector<Entry> parseEnglish(const std::string &content) {
  std::vector<Entry> entries;
  for (const std::string &raw : splitKeepEmpty(content, '\n')) {
    if (raw.empty() || startsWithHash(raw)) {
      continue;
    }
    const std::vector<std::string> fields = split(raw, '\t');
    if (fields.size() < 2) {
      continue;
    }
    const std::string word = trim(fields[0]);
    const std::string weight = trim(fields[1]);
    if (word.empty() || weight.empty()) {
      continue;
    }
    char *end = nullptr;
    const long value = std::strtol(weight.c_str(), &end, 10);
    if (end == nullptr || *end != '\0') {
      continue;
    }
    std::string code = englishCode(word);
    // 兼容 C++ / C# 与含数字/点号的安全技术词面（k8s / MP4 / 5G / UTF8 / GPT4 / Node.js / H5 / B2B / A4 / PS5 / M4）
    if (word == "C++" || word == "c++") {
      code = "cpp";
    } else if (word == "C#" || word == "c#") {
      code = "csharp";
    } else {
      bool hasDigit = false;
      std::string alnum;
      for (char c : word) {
        if (c >= '0' && c <= '9') {
          hasDigit = true;
          alnum.push_back(c);
        } else if (c >= 'A' && c <= 'Z') {
          alnum.push_back(static_cast<char>(c - 'A' + 'a'));
        } else if (c >= 'a' && c <= 'z') {
          alnum.push_back(c);
        }
      }
      if (hasDigit && !code.empty() && alnum.size() >= 2) {
        code = alnum;
      }
    }
    if (code.size() < 2) {
      continue;
    }
    Entry entry;
    entry.text = word;
    entry.weight = static_cast<int>(value);
    entry.blocks.push_back(Block{code, false});
    entries.push_back(std::move(entry));
  }
  return entries;
}

/** 解析 `词<TAB>块 块 …<TAB>块类型`；类型串与块数对不上的行跳过。 */
std::vector<Entry> parseMixed(const std::string &content) {
  std::vector<Entry> entries;
  for (const std::string &raw : splitKeepEmpty(content, '\n')) {
    if (raw.empty() || startsWithHash(raw)) {
      continue;
    }
    const std::vector<std::string> fields = split(raw, '\t');
    if (fields.size() < 3) {
      continue;
    }
    const std::string word = trim(fields[0]);
    const std::string kinds = trim(fields[2]);
    std::vector<std::string> pieces;
    for (const std::string &block : split(trim(fields[1]), ' ')) {
      if (!block.empty()) {
        pieces.push_back(block);
      }
    }
    if (word.empty() || pieces.empty() || kinds.size() != pieces.size()) {
      continue;
    }
    Entry entry;
    entry.text = word;
    if (fields.size() >= 4) {
      const std::string weightStr = trim(fields[3]);
      if (!weightStr.empty()) {
        char *wEnd = nullptr;
        const long parsedW = std::strtol(weightStr.c_str(), &wEnd, 10);
        if (wEnd != nullptr && *wEnd == '\0' && parsedW > 0) {
          entry.weight = static_cast<int>(parsedW);
        }
      }
    }
    for (size_t i = 0; i < pieces.size(); ++i) {
      entry.blocks.push_back(Block{pieces[i], kinds[i] == 'p'});
    }
    entries.push_back(std::move(entry));
  }
  return entries;
}

/** 一条词条在方案下的编码；这个方案收不了它时返回空串。 */
std::string codeOf(const Entry &entry, const std::string &schemaId) {
  std::string code;
  for (const Block &block : entry.blocks) {
    const std::string text = lowerAscii(block.text);
    if (!block.pinyin) {
      code += text;
      continue;
    }
    if (schemaId.empty()) {
      code += text;
      continue;
    }
    const std::string encoded = encodeDoublePinyin(text, schemaId);
    if (encoded.empty()) {
      return {};
    }
    code += encoded;
  }
  return code;
}

bool isEnglishEntry(const Entry &entry) {
  return entry.blocks.size() == 1 && !entry.blocks.front().pinyin;
}

/** 一个方案要写进表的行。 */
std::vector<Row> rowsOf(const std::vector<Entry> &entries,
                        const std::string &schemaId) {
  std::vector<Row> rows;
  rows.reserve(entries.size());
  for (const Entry &entry : entries) {
    const std::string code = codeOf(entry, schemaId);
    if (code.empty()) {
      continue;
    }
    rows.push_back(Row{entry.text, code, entry.weight, isEnglishEntry(entry)});
  }
  return rows;
}

/** 补全行：给每个比整码短的前缀各写一条整码行，只取该前缀下权重最高的几条。 */
std::vector<Row> completionRows(const std::vector<Row> &rows) {
  std::unordered_map<std::string, std::vector<Row>> buckets;
  for (const Row &row : rows) {
    if (!row.english) {
      continue;
    }
    for (size_t length = kCompletionMinKeys; length < row.code.size(); ++length) {
      Row copy = row;
      copy.code = row.code.substr(0, length);
      buckets[copy.code].push_back(std::move(copy));
    }
  }
  std::vector<Row> result;
  for (auto &bucket : buckets) {
    auto &items = bucket.second;
    if (items.size() > kCompletionLimit) {
      std::sort(items.begin(), items.end(), [](const Row &left, const Row &right) {
        if (left.weight != right.weight) {
          return left.weight > right.weight;
        }
        return left.code < right.code;
      });
      items.resize(kCompletionLimit);
    }
    for (const Row &row : items) {
      result.push_back(row);
    }
  }
  return result;
}

/** 表头里写的库名：文件名去掉 .txt。 */
std::string dbNameOf(const char *file) {
  std::string name = file;
  const std::string suffix = ".txt";
  if (name.size() > suffix.size() &&
      name.compare(name.size() - suffix.size(), suffix.size(), suffix) == 0) {
    name.resize(name.size() - suffix.size());
  }
  return name;
}

/** 一份表的全文：表头加按编码排好的行。 */
std::string tableText(const char *name, std::vector<Row> rows) {
  std::sort(rows.begin(), rows.end(), [](const Row &left, const Row &right) {
    if (left.code != right.code) {
      return left.code < right.code;
    }
    if (left.weight != right.weight) {
      return left.weight > right.weight;
    }
    return left.text < right.text;
  });
  std::string out = "# Rime table\n#@db_name\t";
  out += dbNameOf(name);
  out += "\n#@db_type\ttabledb\n";
  for (const Row &row : rows) {
    out += row.text;
    out += '\t';
    out += row.code;
    out += '\t';
    out += std::to_string(row.weight);
    out += '\n';
  }
  return out;
}

/** 只有表头的空表，词条缺失时用它占位。 */
std::string emptyTableText(const char *name) {
  std::string out = "# Rime table\n#@db_name\t";
  out += dbNameOf(name);
  out += "\n#@db_type\ttabledb\n";
  return out;
}

/** 随包词条的大小与修改时间，拼进签名里。 */
std::string stampOf(const std::string &path) {
  std::error_code error;
  const std::filesystem::path fsPath = utf8Path(path);
  const auto size = std::filesystem::file_size(fsPath, error);
  if (error) {
    return "-";
  }
  const auto stamp = std::filesystem::last_write_time(fsPath, error);
  const long long ticks =
      error ? 0 : static_cast<long long>(stamp.time_since_epoch().count());
  return std::to_string(size) + "@" + std::to_string(ticks);
}

/** 表内容与盘上一致时不重写，省掉每次启动的写盘。 */
void writeIfChanged(const std::string &path, const std::string &content) {
  if (readFile(path) == content) {
    return;
  }
  writeFile(path, content);
}

bool allTablesExist(const std::string &userDir) {
  const std::filesystem::path dir = utf8Path(userDir);
  for (const TableSpec &table : kTables) {
    std::error_code ec;
    const std::filesystem::path path = dir / table.file;
    if (!std::filesystem::is_regular_file(path, ec) || ec) {
      return false;
    }
    if (std::filesystem::file_size(path, ec) == 0 || ec) {
      return false;
    }
  }
  return true;
}

}  // namespace

bool ensureMixedTables(const std::string &userDir, const std::string &sharedDir) {
  if (userDir.empty() || !ensureDir(userDir)) {
    return false;
  }
  const std::string signature = std::to_string(kFormat) + ":" +
                                stampOf(sharedDir + kEnglishAsset) + ":" +
                                stampOf(sharedDir + kMixedAsset);
  const std::string stampPath = pathToUtf8(utf8Path(userDir) / "mixed.hash");
  if (allTablesExist(userDir) && readFile(stampPath) == signature) {
    return true;
  }
  const std::vector<Entry> english =
      parseEnglish(readTextFile(sharedDir + kEnglishAsset));
  const std::vector<Entry> mixed =
      parseMixed(readTextFile(sharedDir + kMixedAsset));
  for (const TableSpec &table : kTables) {
    const std::vector<Entry> &entries = table.english ? english : mixed;
    std::string content;
    if (entries.empty()) {
      content = emptyTableText(table.file);
    } else {
      const std::string schemaId =
          table.schemaId == nullptr ? "" : table.schemaId;
      std::vector<Row> rows = rowsOf(entries, schemaId);
      // 补全行只从英文词生成，双拼方案与全拼用同一份英文表
      if (table.english) {
        const std::vector<Row> completions = completionRows(rows);
        rows.insert(rows.end(), completions.begin(), completions.end());
      }
      content = tableText(table.file, std::move(rows));
    }
    writeIfChanged(pathToUtf8(utf8Path(userDir) / table.file), content);
  }
  writeFile(stampPath, signature);
  return true;
}

}  // namespace zg
