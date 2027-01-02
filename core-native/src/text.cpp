// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/text.h"

#if defined(ZG_CORE_HAVE_ZLIB)
#include <zlib.h>
#endif

#include <fstream>
#include <sstream>

#include "core/utf8_path.h"

namespace zg {
namespace {

std::string readRaw(const std::string &path) {
  std::ifstream input(utf8Path(path), std::ios::binary | std::ios::ate);
  if (!input) {
    return {};
  }
  const std::streamoff size = input.tellg();
  if (size > 0) {
    std::string data(static_cast<size_t>(size), '\0');
    input.seekg(0, std::ios::beg);
    if (input.read(data.data(), size)) {
      return data;
    }
    return {};
  }
  input.seekg(0, std::ios::beg);
  std::ostringstream buffer;
  buffer << input.rdbuf();
  return buffer.str();
}

#if defined(ZG_CORE_HAVE_ZLIB)
std::string gunzip(const std::string &data) {
  z_stream stream{};
  if (inflateInit2(&stream, 16 + MAX_WBITS) != Z_OK) {
    return {};
  }
  stream.next_in =
      reinterpret_cast<Bytef *>(const_cast<char *>(data.data()));
  stream.avail_in = static_cast<uInt>(data.size());
  std::string output;
  std::vector<char> chunk(1 << 16);
  int status = Z_OK;
  do {
    stream.next_out = reinterpret_cast<Bytef *>(chunk.data());
    stream.avail_out = static_cast<uInt>(chunk.size());
    status = inflate(&stream, Z_NO_FLUSH);
    if (status != Z_OK && status != Z_STREAM_END) {
      inflateEnd(&stream);
      return {};
    }
    output.append(chunk.data(), chunk.size() - stream.avail_out);
  } while (status != Z_STREAM_END);
  inflateEnd(&stream);
  return output;
}

bool hasSuffix(const std::string &text, const std::string &suffix) {
  return text.size() >= suffix.size() &&
         text.compare(text.size() - suffix.size(), suffix.size(), suffix) == 0;
}
#endif

}  // namespace

std::vector<std::string> utf8Split(const std::string &text) {
  std::vector<std::string> result;
  size_t i = 0;
  while (i < text.size()) {
    const auto lead = static_cast<unsigned char>(text[i]);
    size_t width = 1;
    if ((lead & 0x80) == 0) {
      width = 1;
    } else if ((lead & 0xE0) == 0xC0) {
      width = 2;
    } else if ((lead & 0xF0) == 0xE0) {
      width = 3;
    } else if ((lead & 0xF8) == 0xF0) {
      width = 4;
    }
    if (i + width > text.size()) {
      width = 1;
    }
    result.push_back(text.substr(i, width));
    i += width;
  }
  return result;
}

size_t utf8Length(const std::string &text) {
  size_t count = 0;
  for (size_t i = 0; i < text.size();) {
    const auto lead = static_cast<unsigned char>(text[i]);
    size_t width = 1;
    if ((lead & 0x80) == 0) {
      width = 1;
    } else if ((lead & 0xE0) == 0xC0) {
      width = 2;
    } else if ((lead & 0xF0) == 0xE0) {
      width = 3;
    } else if ((lead & 0xF8) == 0xF0) {
      width = 4;
    }
    if (i + width > text.size()) {
      width = 1;
    }
    i += width;
    ++count;
  }
  return count;
}

uint32_t utf8Codepoint(const std::string &ch) {
  if (ch.empty()) {
    return 0;
  }
  const auto lead = static_cast<unsigned char>(ch[0]);
  if ((lead & 0x80) == 0) {
    return lead;
  }
  if ((lead & 0xE0) == 0xC0 && ch.size() >= 2) {
    return ((lead & 0x1Fu) << 6) | (static_cast<unsigned char>(ch[1]) & 0x3Fu);
  }
  if ((lead & 0xF0) == 0xE0 && ch.size() >= 3) {
    return ((lead & 0x0Fu) << 12) |
           ((static_cast<unsigned char>(ch[1]) & 0x3Fu) << 6) |
           (static_cast<unsigned char>(ch[2]) & 0x3Fu);
  }
  if ((lead & 0xF8) == 0xF0 && ch.size() >= 4) {
    return ((lead & 0x07u) << 18) |
           ((static_cast<unsigned char>(ch[1]) & 0x3Fu) << 12) |
           ((static_cast<unsigned char>(ch[2]) & 0x3Fu) << 6) |
           (static_cast<unsigned char>(ch[3]) & 0x3Fu);
  }
  return 0;
}

bool isHan(uint32_t codepoint) {
  return (codepoint >= 0x4E00 && codepoint <= 0x9FFF) ||
         (codepoint >= 0x3400 && codepoint <= 0x4DBF) ||
         (codepoint >= 0xF900 && codepoint <= 0xFAFF) ||
         (codepoint >= 0x20000 && codepoint <= 0x2FA1F) ||
         (codepoint >= 0x30000 && codepoint <= 0x3FFFF);
}

bool isLatinAlpha(uint32_t codepoint) {
  return (codepoint >= 'a' && codepoint <= 'z') ||
         (codepoint >= 'A' && codepoint <= 'Z');
}

int hanCount(const std::string &text) {
  int count = 0;
  for (const auto &ch : utf8Split(text)) {
    if (isHan(utf8Codepoint(ch))) {
      ++count;
    }
  }
  return count;
}

std::string asciiLetters(const std::string &text) {
  std::string result;
  for (char ch : text) {
    if (ch >= 'a' && ch <= 'z') {
      result.push_back(ch);
    } else if (ch >= 'A' && ch <= 'Z') {
      result.push_back(static_cast<char>(ch - 'A' + 'a'));
    }
  }
  return result;
}

size_t selectedPreeditEnd(const std::string &preedit) {
  size_t end = 0;
  size_t i = 0;
  while (i < preedit.size()) {
    const auto lead = static_cast<unsigned char>(preedit[i]);
    size_t width = 1;
    if ((lead & 0x80) == 0) {
      width = 1;
    } else if ((lead & 0xE0) == 0xC0) {
      width = 2;
    } else if ((lead & 0xF0) == 0xE0) {
      width = 3;
    } else if ((lead & 0xF8) == 0xF0) {
      width = 4;
    }
    if (i + width > preedit.size()) {
      width = 1;
    }
    if (lead >= 0x80) {
      end = i + width;
    }
    i += width;
  }
  return end;
}

bool hasSelectedPreedit(const std::string &preedit) {
  return selectedPreeditEnd(preedit) > 0;
}

std::string selectedPreeditPrefix(const std::string &preedit) {
  return preedit.substr(0, selectedPreeditEnd(preedit));
}

std::string appendedCode(const std::string &preedit, const std::string &input) {
  const size_t end = selectedPreeditEnd(preedit);
  if (end == 0) {
    return input;
  }
  return preedit.substr(end);
}

std::string toHalfWidth(const std::string &text) {
  std::string result;
  for (const auto &ch : utf8Split(text)) {
    const uint32_t cp = utf8Codepoint(ch);
    if (cp == 0x3000) {
      result.push_back(' ');
    } else if (cp >= 0xFF01 && cp <= 0xFF5E) {
      result.push_back(static_cast<char>(cp - 0xFEE0));
    } else {
      result += ch;
    }
  }
  return result;
}

std::string toFullWidth(const std::string &text) {
  std::string result;
  for (unsigned char ch : text) {
    if (ch == ' ') {
      result += "\xE3\x80\x80";
    } else if (ch >= '!' && ch <= '~') {
      const uint32_t cp = ch + 0xFEE0;
      result.push_back(static_cast<char>(0xE0 | (cp >> 12)));
      result.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
      result.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else {
      result.push_back(static_cast<char>(ch));
    }
  }
  return result;
}

std::string trim(const std::string &text) {
  size_t begin = 0;
  size_t end = text.size();
  while (begin < end &&
         (text[begin] == ' ' || text[begin] == '\t' || text[begin] == '\n' ||
          text[begin] == '\r')) {
    ++begin;
  }
  while (end > begin &&
         (text[end - 1] == ' ' || text[end - 1] == '\t' || text[end - 1] == '\n' ||
          text[end - 1] == '\r')) {
    --end;
  }
  return text.substr(begin, end - begin);
}

std::vector<std::string> splitKeepEmpty(const std::string &text, char sep) {
  std::vector<std::string> result;
  std::string current;
  for (char ch : text) {
    if (ch == sep) {
      result.push_back(current);
      current.clear();
    } else {
      current.push_back(ch);
    }
  }
  result.push_back(current);
  return result;
}

std::vector<std::string> split(const std::string &text, char sep) {
  std::vector<std::string> result;
  for (auto &part : splitKeepEmpty(text, sep)) {
    if (!part.empty()) {
      result.push_back(part);
    }
  }
  return result;
}

bool startsWith(const std::string &text, const std::string &prefix) {
  return text.size() >= prefix.size() &&
         text.compare(0, prefix.size(), prefix) == 0;
}

std::string readTextFile(const std::string &path) {
  std::string data = readRaw(path);
#if defined(ZG_CORE_HAVE_ZLIB)
  if (data.size() > 2 && hasSuffix(path, ".gz")) {
    return gunzip(data);
  }
#endif
  return data;
}

std::vector<std::vector<std::string>> loadTsv(const std::string &path) {
  std::vector<std::vector<std::string>> rows;
  const std::string data = readTextFile(path);
  if (data.empty()) {
    return rows;
  }
  for (const auto &line : splitKeepEmpty(data, '\n')) {
    if (line.empty()) {
      continue;
    }
    rows.push_back(splitKeepEmpty(line, '\t'));
  }
  return rows;
}

}  // namespace zg
