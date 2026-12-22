// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_JSON_UTIL_H_
#define ZG_SPEECH_JSON_UTIL_H_

#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <variant>
#include <vector>

namespace zg::speech {

/** Lightweight, dependency-free UTF-8 JSON value preserving object insertion order. */
class JsonValue {
 public:
  using Array = std::vector<JsonValue>;
  using Object = std::vector<std::pair<std::string, JsonValue>>;
  using Storage = std::variant<std::nullptr_t, bool, int64_t, double, std::string, Array, Object>;

  JsonValue() : value_(nullptr) {}
  JsonValue(std::nullptr_t) : value_(nullptr) {}
  JsonValue(bool v) : value_(v) {}
  JsonValue(int v) : value_(static_cast<int64_t>(v)) {}
  JsonValue(int64_t v) : value_(v) {}
  JsonValue(double v) : value_(v) {}
  JsonValue(const char *v) : value_(std::string(v ? v : "")) {}
  JsonValue(std::string v) : value_(std::move(v)) {}
  JsonValue(Array v) : value_(std::move(v)) {}
  JsonValue(Object v) : value_(std::move(v)) {}

  bool isNull() const { return std::holds_alternative<std::nullptr_t>(value_); }
  bool isBool() const { return std::holds_alternative<bool>(value_); }
  bool isInt() const { return std::holds_alternative<int64_t>(value_); }
  bool isDouble() const { return std::holds_alternative<double>(value_); }
  bool isNumber() const { return isInt() || isDouble(); }
  bool isString() const { return std::holds_alternative<std::string>(value_); }
  bool isArray() const { return std::holds_alternative<Array>(value_); }
  bool isObject() const { return std::holds_alternative<Object>(value_); }

  bool asBool(bool fallback = false) const {
    return isBool() ? std::get<bool>(value_) : fallback;
  }
  int64_t asInt(int64_t fallback = 0) const {
    if (isInt()) return std::get<int64_t>(value_);
    if (isDouble()) return static_cast<int64_t>(std::get<double>(value_));
    return fallback;
  }
  double asDouble(double fallback = 0.0) const {
    if (isDouble()) return std::get<double>(value_);
    if (isInt()) return static_cast<double>(std::get<int64_t>(value_));
    return fallback;
  }
  const std::string &asString() const {
    static const std::string kEmpty;
    return isString() ? std::get<std::string>(value_) : kEmpty;
  }
  std::string asStringOr(std::string_view fallback) const {
    return isString() ? std::get<std::string>(value_) : std::string(fallback);
  }
  const Array *asArray() const { return std::get_if<Array>(&value_); }
  Array *asArray() { return std::get_if<Array>(&value_); }
  const Object *asObject() const { return std::get_if<Object>(&value_); }
  Object *asObject() { return std::get_if<Object>(&value_); }

  bool contains(std::string_view key) const;
  const JsonValue *find(std::string_view key) const;
  const JsonValue *at(size_t index) const;
  void set(std::string key, JsonValue val);

  const Storage &storage() const { return value_; }

 private:
  Storage value_;
};

/** Parse strict RFC 8259 JSON with max nesting depth 64. */
std::optional<JsonValue> parseJson(std::string_view input);

/** Escape UTF-8 string contents for embedding inside JSON double quotes. */
std::string jsonEscape(std::string_view value);

/** Serialize a JsonValue to compact UTF-8 JSON. */
std::string jsonStringify(const JsonValue &value);

/** JSON path token supporting `a.b[0].c` and quoted bracket keys `a["b-c"]`. */
struct JsonPathToken {
  bool isIndex = false;
  std::string key;
  int64_t index = 0;

  static JsonPathToken makeKey(std::string name) {
    JsonPathToken t;
    t.isIndex = false;
    t.key = std::move(name);
    return t;
  }
  static JsonPathToken makeIndex(int64_t idx) {
    JsonPathToken t;
    t.isIndex = true;
    t.index = idx;
    return t;
  }

  bool operator==(const JsonPathToken &other) const {
    return isIndex == other.isIndex && key == other.key && index == other.index;
  }
};

/** Parse JSONPath string (1:1 port of JsonPathParser in OnlineAsrCore.kt). */
std::vector<JsonPathToken> parseJsonPath(std::string_view path);

/** Helper to construct compact single-line JSON object strings for IPC events. */
class JsonObjectBuilder {
 public:
  JsonObjectBuilder &put(std::string_view key, std::string_view value);
  JsonObjectBuilder &put(std::string_view key, const char *value);
  JsonObjectBuilder &put(std::string_view key, int64_t value);
  JsonObjectBuilder &put(std::string_view key, int value);
  JsonObjectBuilder &put(std::string_view key, double value);
  JsonObjectBuilder &putBool(std::string_view key, bool value);
  JsonObjectBuilder &putRaw(std::string_view key, std::string_view rawJson);
  std::string str() const;

 private:
  void beginField(std::string_view key);
  std::string buf_{"{"};
  bool first_ = true;
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_JSON_UTIL_H_
