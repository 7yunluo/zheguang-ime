// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "json_util.h"

#include <charconv>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <limits>

namespace zg::speech {
namespace {

constexpr int kMaxJsonDepth = 64;

void appendUtf8Codepoint(uint32_t cp, std::string &out) {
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

int hexDigitValue(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

class JsonParser {
 public:
  explicit JsonParser(std::string_view input) : s_(input) {}

  std::optional<JsonValue> parse() {
    auto val = parseValue(0);
    if (!val.has_value()) return std::nullopt;
    skipWhitespace();
    if (pos_ != s_.size()) return std::nullopt;
    return val;
  }

 private:
  void skipWhitespace() {
    while (pos_ < s_.size()) {
      const char c = s_[pos_];
      if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
        ++pos_;
      } else {
        break;
      }
    }
  }

  std::optional<JsonValue> parseValue(int depth) {
    if (depth > kMaxJsonDepth) return std::nullopt;
    skipWhitespace();
    if (pos_ >= s_.size()) return std::nullopt;
    const char c = s_[pos_];
    if (c == '{') return parseObject(depth + 1);
    if (c == '[') return parseArray(depth + 1);
    if (c == '"') {
      auto str = parseString();
      if (!str.has_value()) return std::nullopt;
      return JsonValue(std::move(*str));
    }
    if (c == 't') return parseLiteral("true", JsonValue(true));
    if (c == 'f') return parseLiteral("false", JsonValue(false));
    if (c == 'n') return parseLiteral("null", JsonValue(nullptr));
    if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
    return std::nullopt;
  }

  std::optional<JsonValue> parseObject(int depth) {
    ++pos_;  // '{'
    skipWhitespace();
    JsonValue::Object obj;
    if (pos_ < s_.size() && s_[pos_] == '}') {
      ++pos_;
      return JsonValue(std::move(obj));
    }
    while (pos_ < s_.size()) {
      skipWhitespace();
      if (pos_ >= s_.size() || s_[pos_] != '"') return std::nullopt;
      auto key = parseString();
      if (!key.has_value()) return std::nullopt;
      skipWhitespace();
      if (pos_ >= s_.size() || s_[pos_] != ':') return std::nullopt;
      ++pos_;
      auto val = parseValue(depth);
      if (!val.has_value()) return std::nullopt;
      bool replaced = false;
      for (auto &kv : obj) {
        if (kv.first == *key) {
          kv.second = std::move(*val);
          replaced = true;
          break;
        }
      }
      if (!replaced) {
        obj.emplace_back(std::move(*key), std::move(*val));
      }
      skipWhitespace();
      if (pos_ >= s_.size()) return std::nullopt;
      if (s_[pos_] == ',') {
        ++pos_;
      } else if (s_[pos_] == '}') {
        ++pos_;
        return JsonValue(std::move(obj));
      } else {
        return std::nullopt;
      }
    }
    return std::nullopt;
  }

  std::optional<JsonValue> parseArray(int depth) {
    ++pos_;  // '['
    skipWhitespace();
    JsonValue::Array arr;
    if (pos_ < s_.size() && s_[pos_] == ']') {
      ++pos_;
      return JsonValue(std::move(arr));
    }
    while (pos_ < s_.size()) {
      auto val = parseValue(depth);
      if (!val.has_value()) return std::nullopt;
      arr.push_back(std::move(*val));
      skipWhitespace();
      if (pos_ >= s_.size()) return std::nullopt;
      if (s_[pos_] == ',') {
        ++pos_;
      } else if (s_[pos_] == ']') {
        ++pos_;
        return JsonValue(std::move(arr));
      } else {
        return std::nullopt;
      }
    }
    return std::nullopt;
  }

  bool parseHex4(uint32_t &out) {
    if (pos_ + 4 > s_.size()) return false;
    uint32_t val = 0;
    for (int i = 0; i < 4; ++i) {
      const int d = hexDigitValue(s_[pos_ + static_cast<size_t>(i)]);
      if (d < 0) return false;
      val = (val << 4) | static_cast<uint32_t>(d);
    }
    pos_ += 4;
    out = val;
    return true;
  }

  std::optional<std::string> parseString() {
    ++pos_;  // '"'
    std::string out;
    while (pos_ < s_.size()) {
      const unsigned char ch = static_cast<unsigned char>(s_[pos_++]);
      if (ch == '"') {
        return out;
      }
      if (ch == '\\') {
        if (pos_ >= s_.size()) return std::nullopt;
        const char esc = s_[pos_++];
        switch (esc) {
          case '"': out.push_back('"'); break;
          case '\\': out.push_back('\\'); break;
          case '/': out.push_back('/'); break;
          case 'b': out.push_back('\b'); break;
          case 'f': out.push_back('\f'); break;
          case 'n': out.push_back('\n'); break;
          case 'r': out.push_back('\r'); break;
          case 't': out.push_back('\t'); break;
          case 'u': {
            uint32_t code = 0;
            if (!parseHex4(code)) return std::nullopt;
            if (code >= 0xD800u && code <= 0xDBFFu) {
              if (pos_ + 2 > s_.size() || s_[pos_] != '\\' || s_[pos_ + 1] != 'u') {
                return std::nullopt;
              }
              pos_ += 2;
              uint32_t low = 0;
              if (!parseHex4(low) || low < 0xDC00u || low > 0xDFFFu) {
                return std::nullopt;
              }
              const uint32_t cp =
                  0x10000u + (((code - 0xD800u) << 10) | (low - 0xDC00u));
              appendUtf8Codepoint(cp, out);
            } else if (code >= 0xDC00u && code <= 0xDFFFu) {
              return std::nullopt;
            } else {
              appendUtf8Codepoint(code, out);
            }
            break;
          }
          default:
            return std::nullopt;
        }
      } else {
        if (ch < 0x20u) return std::nullopt;
        out.push_back(static_cast<char>(ch));
      }
    }
    return std::nullopt;
  }

  std::optional<JsonValue> parseLiteral(std::string_view lit, JsonValue val) {
    if (s_.substr(pos_, lit.size()) != lit) return std::nullopt;
    pos_ += lit.size();
    return val;
  }

  std::optional<JsonValue> parseNumber() {
    const size_t start = pos_;
    if (pos_ < s_.size() && s_[pos_] == '-') ++pos_;
    if (pos_ >= s_.size()) return std::nullopt;
    if (s_[pos_] == '0') {
      ++pos_;
    } else if (s_[pos_] >= '1' && s_[pos_] <= '9') {
      while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
    } else {
      return std::nullopt;
    }
    bool isFloat = false;
    if (pos_ < s_.size() && s_[pos_] == '.') {
      isFloat = true;
      ++pos_;
      if (pos_ >= s_.size() || s_[pos_] < '0' || s_[pos_] > '9') return std::nullopt;
      while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
    }
    if (pos_ < s_.size() && (s_[pos_] == 'e' || s_[pos_] == 'E')) {
      isFloat = true;
      ++pos_;
      if (pos_ < s_.size() && (s_[pos_] == '+' || s_[pos_] == '-')) ++pos_;
      if (pos_ >= s_.size() || s_[pos_] < '0' || s_[pos_] > '9') return std::nullopt;
      while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
    }
    const std::string token(s_.substr(start, pos_ - start));
    if (!isFloat) {
      int64_t iv = 0;
      const auto res = std::from_chars(token.data(), token.data() + token.size(), iv);
      if (res.ec == std::errc{} && res.ptr == token.data() + token.size()) {
        return JsonValue(iv);
      }
    }
    char *endPtr = nullptr;
    const double dv = std::strtod(token.c_str(), &endPtr);
    if (endPtr == token.c_str() + token.size() && std::isfinite(dv)) {
      return JsonValue(dv);
    }
    return std::nullopt;
  }

  std::string_view s_;
  size_t pos_ = 0;
};

void stringifyInto(const JsonValue &v, std::string &out) {
  if (v.isNull()) {
    out += "null";
  } else if (v.isBool()) {
    out += v.asBool() ? "true" : "false";
  } else if (v.isInt()) {
    char buf[32];
    const auto n = std::snprintf(buf, sizeof(buf), "%lld",
                                 static_cast<long long>(v.asInt()));
    out.append(buf, n > 0 ? static_cast<size_t>(n) : 0);
  } else if (v.isDouble()) {
    const double d = v.asDouble();
    if (!std::isfinite(d)) {
      out += "null";
    } else {
      char buf[64];
      const auto n = std::snprintf(buf, sizeof(buf), "%.17g", d);
      out.append(buf, n > 0 ? static_cast<size_t>(n) : 0);
    }
  } else if (v.isString()) {
    out.push_back('"');
    out += jsonEscape(v.asString());
    out.push_back('"');
  } else if (const auto *arr = v.asArray()) {
    out.push_back('[');
    for (size_t i = 0; i < arr->size(); ++i) {
      if (i > 0) out.push_back(',');
      stringifyInto((*arr)[i], out);
    }
    out.push_back(']');
  } else if (const auto *obj = v.asObject()) {
    out.push_back('{');
    for (size_t i = 0; i < obj->size(); ++i) {
      if (i > 0) out.push_back(',');
      out.push_back('"');
      out += jsonEscape((*obj)[i].first);
      out += "\":";
      stringifyInto((*obj)[i].second, out);
    }
    out.push_back('}');
  }
}

std::string_view trimAsciiWs(std::string_view s) {
  while (!s.empty() && (s.front() == ' ' || s.front() == '\t' ||
                        s.front() == '\r' || s.front() == '\n')) {
    s.remove_prefix(1);
  }
  while (!s.empty() && (s.back() == ' ' || s.back() == '\t' ||
                        s.back() == '\r' || s.back() == '\n')) {
    s.remove_suffix(1);
  }
  return s;
}

}  // namespace

bool JsonValue::contains(std::string_view key) const {
  return find(key) != nullptr;
}

const JsonValue *JsonValue::find(std::string_view key) const {
  const auto *obj = asObject();
  if (!obj) return nullptr;
  for (const auto &kv : *obj) {
    if (kv.first == key) return &kv.second;
  }
  return nullptr;
}

const JsonValue *JsonValue::at(size_t index) const {
  const auto *arr = asArray();
  if (!arr || index >= arr->size()) return nullptr;
  return &(*arr)[index];
}

void JsonValue::set(std::string key, JsonValue val) {
  if (!isObject()) {
    value_ = Object{};
  }
  auto &obj = std::get<Object>(value_);
  for (auto &kv : obj) {
    if (kv.first == key) {
      kv.second = std::move(val);
      return;
    }
  }
  obj.emplace_back(std::move(key), std::move(val));
}

std::optional<JsonValue> parseJson(std::string_view input) {
  if (input.empty()) return std::nullopt;
  JsonParser parser(input);
  return parser.parse();
}

std::string jsonEscape(std::string_view value) {
  if (value.empty()) return {};
  std::string out;
  out.reserve(value.size() + 8);
  for (unsigned char ch : value) {
    switch (ch) {
      case '\\': out += "\\\\"; break;
      case '"': out += "\\\""; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      case '\b': out += "\\b"; break;
      case '\f': out += "\\f"; break;
      default:
        if (ch < 0x20u) {
          char buf[8];
          std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(ch));
          out += buf;
        } else {
          out.push_back(static_cast<char>(ch));
        }
        break;
    }
  }
  return out;
}

std::string jsonStringify(const JsonValue &value) {
  std::string out;
  stringifyInto(value, out);
  return out;
}

std::vector<JsonPathToken> parseJsonPath(std::string_view path) {
  const std::string_view trimmed = trimAsciiWs(path);
  if (trimmed.empty()) return {};
  std::vector<JsonPathToken> tokens;
  std::string keyBuf;

  auto flushKey = [&]() {
    if (!keyBuf.empty()) {
      tokens.push_back(JsonPathToken::makeKey(std::move(keyBuf)));
      keyBuf.clear();
    }
  };

  size_t i = 0;
  while (i < trimmed.size()) {
    const char ch = trimmed[i];
    if (ch == '.') {
      flushKey();
      ++i;
    } else if (ch == '[') {
      flushKey();
      const size_t close = trimmed.find(']', i + 1);
      if (close == std::string_view::npos) {
        keyBuf.append(trimmed.substr(i));
        break;
      }
      std::string_view idxText = trimAsciiWs(trimmed.substr(i + 1, close - i - 1));
      int64_t idx = 0;
      bool parsedIdx = false;
      if (!idxText.empty()) {
        const auto res = std::from_chars(idxText.data(), idxText.data() + idxText.size(), idx);
        parsedIdx = (res.ec == std::errc{} && res.ptr == idxText.data() + idxText.size() &&
                     idx >= 0);
      }
      if (parsedIdx) {
        tokens.push_back(JsonPathToken::makeIndex(idx));
      } else if (!idxText.empty()) {
        if (idxText.size() >= 2 &&
            ((idxText.front() == '"' && idxText.back() == '"') ||
             (idxText.front() == '\'' && idxText.back() == '\''))) {
          idxText.remove_prefix(1);
          idxText.remove_suffix(1);
        }
        tokens.push_back(JsonPathToken::makeKey(std::string(idxText)));
      }
      i = close + 1;
    } else {
      keyBuf.push_back(ch);
      ++i;
    }
  }
  flushKey();
  return tokens;
}

void JsonObjectBuilder::beginField(std::string_view key) {
  if (!first_) buf_.push_back(',');
  first_ = false;
  buf_.push_back('"');
  buf_ += jsonEscape(key);
  buf_ += "\":";
}

JsonObjectBuilder &JsonObjectBuilder::put(std::string_view key, std::string_view value) {
  beginField(key);
  buf_.push_back('"');
  buf_ += jsonEscape(value);
  buf_.push_back('"');
  return *this;
}

JsonObjectBuilder &JsonObjectBuilder::put(std::string_view key, const char *value) {
  return put(key, std::string_view(value ? value : ""));
}

JsonObjectBuilder &JsonObjectBuilder::put(std::string_view key, int64_t value) {
  beginField(key);
  char tmp[32];
  const auto n = std::snprintf(tmp, sizeof(tmp), "%lld", static_cast<long long>(value));
  buf_.append(tmp, n > 0 ? static_cast<size_t>(n) : 0);
  return *this;
}

JsonObjectBuilder &JsonObjectBuilder::put(std::string_view key, int value) {
  return put(key, static_cast<int64_t>(value));
}

JsonObjectBuilder &JsonObjectBuilder::put(std::string_view key, double value) {
  beginField(key);
  if (!std::isfinite(value)) {
    buf_ += "null";
  } else {
    char tmp[64];
    const auto n = std::snprintf(tmp, sizeof(tmp), "%.6g", value);
    buf_.append(tmp, n > 0 ? static_cast<size_t>(n) : 0);
  }
  return *this;
}

JsonObjectBuilder &JsonObjectBuilder::putBool(std::string_view key, bool value) {
  beginField(key);
  buf_ += value ? "true" : "false";
  return *this;
}

JsonObjectBuilder &JsonObjectBuilder::putRaw(std::string_view key, std::string_view rawJson) {
  beginField(key);
  buf_ += rawJson;
  return *this;
}

std::string JsonObjectBuilder::str() const {
  return buf_ + "}";
}

}  // namespace zg::speech
