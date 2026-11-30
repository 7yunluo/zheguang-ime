// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "skin_package.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <map>
#include <variant>

#include "core/paths.h"
#include "core/text.h"

namespace zg::server {
namespace {

// Minimal zero-dependency UTF-8 JSON value + recursive descent parser.
struct JsonVal;
using JsonObj = std::map<std::string, JsonVal>;
using JsonArr = std::vector<JsonVal>;

struct JsonVal {
  std::variant<std::monostate, bool, double, std::string, JsonArr, JsonObj> data;

  bool isObj() const { return std::holds_alternative<JsonObj>(data); }
  bool isArr() const { return std::holds_alternative<JsonArr>(data); }
  bool isStr() const { return std::holds_alternative<std::string>(data); }
  bool isNum() const { return std::holds_alternative<double>(data); }
  bool isBool() const { return std::holds_alternative<bool>(data); }

  const JsonObj* asObj() const { return std::get_if<JsonObj>(&data); }
  const JsonArr* asArr() const { return std::get_if<JsonArr>(&data); }

  const JsonVal* field(const std::string& key) const {
    const auto* obj = asObj();
    if (!obj) return nullptr;
    const auto it = obj->find(key);
    return it == obj->end() ? nullptr : &it->second;
  }

  std::string str(std::string_view def = {}) const {
    if (const auto* s = std::get_if<std::string>(&data)) return *s;
    return std::string(def);
  }

  double num(double def = 0.0) const {
    if (const auto* d = std::get_if<double>(&data)) return *d;
    return def;
  }

  int asInt(int def = 0) const {
    if (const auto* d = std::get_if<double>(&data)) {
      return static_cast<int>(std::lround(*d));
    }
    return def;
  }

  bool asBool(bool def = false) const {
    if (const auto* b = std::get_if<bool>(&data)) return *b;
    return def;
  }
};

class JsonParser {
 public:
  explicit JsonParser(std::string_view src) : src_(src) {}

  bool parse(JsonVal& out) {
    // Skip UTF-8 BOM if present
    if (src_.size() >= 3 && static_cast<unsigned char>(src_[0]) == 0xEF &&
        static_cast<unsigned char>(src_[1]) == 0xBB &&
        static_cast<unsigned char>(src_[2]) == 0xBF) {
      pos_ = 3;
    }
    skipWs();
    if (!parseValue(out, 0)) return false;
    skipWs();
    return pos_ == src_.size();
  }

 private:
  static constexpr int kMaxDepth = 32;

  void skipWs() {
    while (pos_ < src_.size()) {
      const char c = src_[pos_];
      if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
        ++pos_;
      } else {
        break;
      }
    }
  }

  bool consume(char expected) {
    if (pos_ < src_.size() && src_[pos_] == expected) {
      ++pos_;
      return true;
    }
    return false;
  }

  bool parseValue(JsonVal& out, int depth) {
    if (depth > kMaxDepth) return false;
    skipWs();
    if (pos_ >= src_.size()) return false;
    const char c = src_[pos_];
    if (c == '{') return parseObject(out, depth + 1);
    if (c == '[') return parseArray(out, depth + 1);
    if (c == '"') {
      std::string s;
      if (!parseString(s)) return false;
      out.data = std::move(s);
      return true;
    }
    if (c == 't' && src_.substr(pos_, 4) == "true") {
      pos_ += 4;
      out.data = true;
      return true;
    }
    if (c == 'f' && src_.substr(pos_, 5) == "false") {
      pos_ += 5;
      out.data = false;
      return true;
    }
    if (c == 'n' && src_.substr(pos_, 4) == "null") {
      pos_ += 4;
      out.data = std::monostate{};
      return true;
    }
    if (c == '-' || (c >= '0' && c <= '9')) {
      return parseNumber(out);
    }
    return false;
  }

  static void appendUtf8(std::string& dst, uint32_t cp) {
    if (cp <= 0x7Fu) {
      dst.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FFu) {
      dst.push_back(static_cast<char>(0xC0u | (cp >> 6)));
      dst.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0xFFFFu) {
      dst.push_back(static_cast<char>(0xE0u | (cp >> 12)));
      dst.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
      dst.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0x10FFFFu) {
      dst.push_back(static_cast<char>(0xF0u | (cp >> 18)));
      dst.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
      dst.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
      dst.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    }
  }

  bool parseHex4(uint32_t& out) {
    if (pos_ + 4 > src_.size()) return false;
    uint32_t acc = 0;
    for (int i = 0; i < 4; ++i) {
      const char ch = src_[pos_++];
      uint32_t nib = 0;
      if (ch >= '0' && ch <= '9') nib = static_cast<uint32_t>(ch - '0');
      else if (ch >= 'a' && ch <= 'f') nib = static_cast<uint32_t>(ch - 'a' + 10);
      else if (ch >= 'A' && ch <= 'F') nib = static_cast<uint32_t>(ch - 'A' + 10);
      else return false;
      acc = (acc << 4) | nib;
    }
    out = acc;
    return true;
  }

  bool parseString(std::string& out) {
    if (!consume('"')) return false;
    out.clear();
    while (pos_ < src_.size()) {
      const char c = src_[pos_++];
      if (c == '"') return true;
      if (c == '\\') {
        if (pos_ >= src_.size()) return false;
        const char esc = src_[pos_++];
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
            uint32_t cp = 0;
            if (!parseHex4(cp)) return false;
            if (cp >= 0xD800u && cp <= 0xDBFFu && pos_ + 2 <= src_.size() &&
                src_[pos_] == '\\' && src_[pos_ + 1] == 'u') {
              pos_ += 2;
              uint32_t low = 0;
              if (!parseHex4(low)) return false;
              if (low >= 0xDC00u && low <= 0xDFFFu) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
              }
            }
            appendUtf8(out, cp);
            break;
          }
          default:
            return false;
        }
      } else {
        out.push_back(c);
      }
    }
    return false;
  }

  bool parseNumber(JsonVal& out) {
    const size_t start = pos_;
    if (src_[pos_] == '-') ++pos_;
    if (pos_ >= src_.size() || !std::isdigit(static_cast<unsigned char>(src_[pos_]))) {
      return false;
    }
    while (pos_ < src_.size() && std::isdigit(static_cast<unsigned char>(src_[pos_]))) {
      ++pos_;
    }
    if (pos_ < src_.size() && src_[pos_] == '.') {
      ++pos_;
      while (pos_ < src_.size() && std::isdigit(static_cast<unsigned char>(src_[pos_]))) {
        ++pos_;
      }
    }
    if (pos_ < src_.size() && (src_[pos_] == 'e' || src_[pos_] == 'E')) {
      ++pos_;
      if (pos_ < src_.size() && (src_[pos_] == '+' || src_[pos_] == '-')) ++pos_;
      while (pos_ < src_.size() && std::isdigit(static_cast<unsigned char>(src_[pos_]))) {
        ++pos_;
      }
    }
    std::string token(src_.substr(start, pos_ - start));
    char* endPtr = nullptr;
    const double val = std::strtod(token.c_str(), &endPtr);
    if (endPtr == token.c_str()) return false;
    out.data = val;
    return true;
  }

  bool parseArray(JsonVal& out, int depth) {
    if (!consume('[')) return false;
    JsonArr arr;
    skipWs();
    if (consume(']')) {
      out.data = std::move(arr);
      return true;
    }
    for (;;) {
      JsonVal item;
      if (!parseValue(item, depth)) return false;
      arr.push_back(std::move(item));
      skipWs();
      if (consume(']')) {
        out.data = std::move(arr);
        return true;
      }
      if (!consume(',')) return false;
    }
  }

  bool parseObject(JsonVal& out, int depth) {
    if (!consume('{')) return false;
    JsonObj obj;
    skipWs();
    if (consume('}')) {
      out.data = std::move(obj);
      return true;
    }
    for (;;) {
      skipWs();
      std::string key;
      if (!parseString(key)) return false;
      skipWs();
      if (!consume(':')) return false;
      JsonVal val;
      if (!parseValue(val, depth)) return false;
      obj[std::move(key)] = std::move(val);
      skipWs();
      if (consume('}')) {
        out.data = std::move(obj);
        return true;
      }
      if (!consume(',')) return false;
    }
  }

  std::string_view src_;
  size_t pos_ = 0;
};

std::string asciiLower(std::string_view s) {
  std::string out(s);
  for (char& ch : out) {
    ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
  }
  return out;
}

std::string getStr(const JsonVal* obj, const std::string& key, std::string_view def = {}) {
  if (!obj) return std::string(def);
  const JsonVal* f = obj->field(key);
  return f ? f->str(def) : std::string(def);
}

int getInt(const JsonVal* obj, const std::string& key, int def = 0) {
  if (!obj) return def;
  const JsonVal* f = obj->field(key);
  return f ? f->asInt(def) : def;
}

float getFloat(const JsonVal* obj, const std::string& key, float def = 0.0f) {
  if (!obj) return def;
  const JsonVal* f = obj->field(key);
  return f ? static_cast<float>(f->num(def)) : def;
}

bool getBool(const JsonVal* obj, const std::string& key, bool def = false) {
  if (!obj) return def;
  const JsonVal* f = obj->field(key);
  return f ? f->asBool(def) : def;
}

uint32_t getColor(const JsonVal* obj, const std::string& key, uint32_t def = 0) {
  if (!obj) return def;
  const JsonVal* f = obj->field(key);
  if (!f || !f->isStr()) return def;
  const uint32_t parsed = parseSkinHexArgb(f->str());
  return parsed != 0 ? parsed : def;
}

SliceAxis readSliceAxis(const JsonVal* obj) {
  SliceAxis ax;
  if (!obj || !obj->isObj()) return ax;
  const std::string mode = asciiLower(getStr(obj, "mode", "stretch"));
  ax.mode = (mode == "tile") ? SliceMode::Tile : SliceMode::Stretch;
  ax.start = std::max(0, getInt(obj, "start", 0));
  ax.end = std::max(0, getInt(obj, "end", 0));
  return ax;
}

MarginBox readMarginBox(const JsonVal* obj) {
  MarginBox mb;
  if (!obj || !obj->isObj()) return mb;
  mb.top = getInt(obj, "top", 0);
  mb.bottom = getInt(obj, "bottom", 0);
  mb.left = getInt(obj, "left", 0);
  mb.right = getInt(obj, "right", 0);
  return mb;
}

SeparatorSpec readSeparator(const JsonVal* obj) {
  SeparatorSpec sep;
  if (!obj || !obj->isObj()) return sep;
  sep.enabled = getBool(obj, "enabled", false);
  sep.image = getStr(obj, "image");
  sep.color = getColor(obj, "color", 0);
  sep.thickness = std::clamp(getInt(obj, "thickness", 1), 1, 8);
  sep.left = std::max(0, getInt(obj, "left", 0));
  sep.right = std::max(0, getInt(obj, "right", 0));
  return sep;
}

PageButtonSpec readPageButton(const JsonVal* obj) {
  PageButtonSpec pb;
  if (!obj || !obj->isObj()) return pb;
  pb.image = getStr(obj, "image");
  pb.hoverImage = getStr(obj, "hoverImage");
  pb.downImage = getStr(obj, "downImage");
  pb.x = getInt(obj, "x", -1);
  pb.y = getInt(obj, "y", -1);
  return pb;
}

std::vector<OverlaySpec> readOverlays(const JsonVal* arrVal) {
  std::vector<OverlaySpec> out;
  if (!arrVal || !arrVal->isArr()) return out;
  for (const auto& item : *arrVal->asArr()) {
    if (!item.isObj()) continue;
    OverlaySpec ov;
    ov.image = getStr(&item, "image");
    if (ov.image.empty()) continue;
    ov.anchor = asciiLower(getStr(&item, "anchor", "top_left"));
    ov.offsetX = getInt(&item, "offsetX", 0);
    ov.offsetY = getInt(&item, "offsetY", 0);
    ov.aboveText = getBool(&item, "aboveText", false);
    out.push_back(std::move(ov));
  }
  return out;
}

std::vector<std::string> readStrArray(const JsonVal* arrVal) {
  std::vector<std::string> out;
  if (!arrVal || !arrVal->isArr()) return out;
  for (const auto& item : *arrVal->asArr()) {
    if (item.isStr()) {
      const std::string s = item.str();
      if (!s.empty()) out.push_back(s);
    }
  }
  return out;
}

ImageFitMode readImageFitMode(const JsonVal* obj, const std::string& key) {
  const std::string mode = asciiLower(getStr(obj, key, "nine_slice"));
  if (mode == "cover" || mode == "backdrop" || mode == "free") {
    return ImageFitMode::Cover;
  }
  return ImageFitMode::NineSlice;
}

float getClampedFloat(const JsonVal* obj, const std::string& key, float def, float lo, float hi) {
  const float v = getFloat(obj, key, def);
  if (!std::isfinite(v)) return def;
  return std::clamp(v, lo, hi);
}

CombinedScheme readCombinedScheme(const JsonVal* obj) {
  CombinedScheme sc;
  if (!obj || !obj->isObj()) return sc;
  sc.image = getStr(obj, "image");
  sc.imageMode = readImageFitMode(obj, "imageMode");
  sc.imageScale = getClampedFloat(obj, "imageScale", 1.0f, 0.2f, 5.0f);
  sc.imageOffsetX = getClampedFloat(obj, "imageOffsetX", 0.0f, -5.0f, 5.0f);
  sc.imageOffsetY = getClampedFloat(obj, "imageOffsetY", 0.0f, -5.0f, 5.0f);
  sc.imageOpacity = getClampedFloat(obj, "imageOpacity", 1.0f, 0.05f, 1.0f);
  sc.horizontalSlice = readSliceAxis(obj->field("horizontalSlice"));
  sc.verticalSlice = readSliceAxis(obj->field("verticalSlice"));
  sc.pinyinMargin = readMarginBox(obj->field("pinyinMargin"));
  sc.candidateMargin = readMarginBox(obj->field("candidateMargin"));
  sc.separator = readSeparator(obj->field("separator"));
  sc.prevPage = readPageButton(obj->field("prevPage"));
  sc.nextPage = readPageButton(obj->field("nextPage"));
  sc.highlightImage = getStr(obj, "highlightImage");
  sc.highlightSlice = readMarginBox(obj->field("highlightSlice"));
  sc.overlays = readOverlays(obj->field("overlays"));
  return sc;
}

SplitScheme readSplitScheme(const JsonVal* obj) {
  SplitScheme sc;
  if (!obj || !obj->isObj()) return sc;
  sc.pinyinImage = getStr(obj, "pinyinImage");
  sc.pinyinImageMode = readImageFitMode(obj, "pinyinImageMode");
  sc.pinyinImageScale = getClampedFloat(obj, "pinyinImageScale", 1.0f, 0.2f, 5.0f);
  sc.pinyinImageOffsetX = getClampedFloat(obj, "pinyinImageOffsetX", 0.0f, -5.0f, 5.0f);
  sc.pinyinImageOffsetY = getClampedFloat(obj, "pinyinImageOffsetY", 0.0f, -5.0f, 5.0f);
  sc.pinyinImageOpacity = getClampedFloat(obj, "pinyinImageOpacity", 1.0f, 0.05f, 1.0f);
  sc.pinyinHorizontalSlice = readSliceAxis(obj->field("pinyinHorizontalSlice"));
  sc.pinyinVerticalSlice = readSliceAxis(obj->field("pinyinVerticalSlice"));
  sc.pinyinMargin = readMarginBox(obj->field("pinyinMargin"));
  sc.candidateImage = getStr(obj, "candidateImage");
  sc.candidateImageMode = readImageFitMode(obj, "candidateImageMode");
  sc.candidateImageScale = getClampedFloat(obj, "candidateImageScale", 1.0f, 0.2f, 5.0f);
  sc.candidateImageOffsetX = getClampedFloat(obj, "candidateImageOffsetX", 0.0f, -5.0f, 5.0f);
  sc.candidateImageOffsetY = getClampedFloat(obj, "candidateImageOffsetY", 0.0f, -5.0f, 5.0f);
  sc.candidateImageOpacity = getClampedFloat(obj, "candidateImageOpacity", 1.0f, 0.05f, 1.0f);
  sc.candidateHorizontalSlice = readSliceAxis(obj->field("candidateHorizontalSlice"));
  sc.candidateVerticalSlice = readSliceAxis(obj->field("candidateVerticalSlice"));
  sc.candidateMargin = readMarginBox(obj->field("candidateMargin"));
  sc.windowGap = std::clamp(getInt(obj, "windowGap", 4), 0, 32);
  sc.prevPage = readPageButton(obj->field("prevPage"));
  sc.nextPage = readPageButton(obj->field("nextPage"));
  sc.overlays = readOverlays(obj->field("overlays"));
  return sc;
}

StatusBarSpec readStatusBar(const JsonVal* obj) {
  StatusBarSpec sb;
  if (!obj || !obj->isObj()) return sb;
  sb.image = getStr(obj, "image");
  sb.imageMode = readImageFitMode(obj, "imageMode");
  sb.imageScale = getClampedFloat(obj, "imageScale", 1.0f, 0.2f, 5.0f);
  sb.imageOffsetX = getClampedFloat(obj, "imageOffsetX", 0.0f, -5.0f, 5.0f);
  sb.imageOffsetY = getClampedFloat(obj, "imageOffsetY", 0.0f, -5.0f, 5.0f);
  sb.imageOpacity = getClampedFloat(obj, "imageOpacity", 1.0f, 0.05f, 1.0f);
  const JsonVal* btns = obj->field("buttons");
  if (btns && btns->isArr()) {
    for (const auto& item : *btns->asArr()) {
      if (!item.isObj()) continue;
      StatusBarButton b;
      b.role = asciiLower(getStr(&item, "role"));
      b.x = getInt(&item, "x", 0);
      b.y = getInt(&item, "y", 0);
      b.images = readStrArray(item.field("images"));
      b.hoverImages = readStrArray(item.field("hoverImages"));
      b.downImages = readStrArray(item.field("downImages"));
      if (!b.role.empty() && !b.images.empty()) {
        sb.buttons.push_back(std::move(b));
      }
    }
  }
  sb.overlays = readOverlays(obj->field("overlays"));
  return sb;
}

}  // namespace

bool isSafeSkinAssetRel(std::string_view rel) {
  const std::string t = zg::trim(std::string(rel));
  if (t.empty() || t.size() > 240) return false;
  if (t[0] == '/' || t[0] == '\\') return false;
  if (t.size() >= 2 && t[1] == ':') return false;
  // Reject ".." path traversal segments without falsely rejecting filenames like "bg..png".
  size_t pos = 0;
  while (pos <= t.size()) {
    size_t next = t.find_first_of("/\\", pos);
    if (next == std::string::npos) next = t.size();
    const std::string_view seg(t.data() + pos, next - pos);
    if (seg == "..") return false;
    if (next == t.size()) break;
    pos = next + 1;
  }
  return true;
}

std::filesystem::path resolveSkinAssetPath(const std::filesystem::path& skinDir,
                                           std::string_view rel) {
  if (skinDir.empty() || !isSafeSkinAssetRel(rel)) return {};
  std::string norm = zg::trim(std::string(rel));
  std::replace(norm.begin(), norm.end(), '\\', '/');
  std::error_code ec;
  const std::filesystem::path direct = skinDir / zg::utf8Path(norm);
  if (std::filesystem::is_regular_file(direct, ec)) {
    return direct;
  }
  const std::string targetLower = asciiLower(norm);
  for (const auto& entry : std::filesystem::directory_iterator(skinDir, ec)) {
    if (!entry.is_regular_file(ec)) continue;
    const std::string fname = zg::pathToUtf8(entry.path().filename());
    if (asciiLower(fname) == targetLower) {
      return entry.path();
    }
  }
  return {};
}

uint32_t parseSkinHexArgb(std::string_view raw) {
  std::string s = zg::trim(std::string(raw));
  if (s.empty()) return 0;
  if (s.size() >= 2 && s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) {
    s.erase(0, 2);
  } else if (s[0] == '#') {
    s.erase(0, 1);
  }
  if (s.size() != 6 && s.size() != 8) return 0;
  uint32_t acc = 0;
  for (char ch : s) {
    uint32_t nib = 0;
    if (ch >= '0' && ch <= '9') nib = static_cast<uint32_t>(ch - '0');
    else if (ch >= 'a' && ch <= 'f') nib = static_cast<uint32_t>(ch - 'a' + 10);
    else if (ch >= 'A' && ch <= 'F') nib = static_cast<uint32_t>(ch - 'A' + 10);
    else return 0;
    acc = (acc << 4) | nib;
  }
  if (s.size() == 6) {
    return 0xFF000000u | (acc & 0x00FFFFFFu);
  }
  return acc;
}

std::optional<SkinPackage> parseSkinPackageJson(std::string_view jsonText,
                                                const std::filesystem::path& dirPath) {
  JsonVal root;
  JsonParser parser(jsonText);
  if (!parser.parse(root) || !root.isObj()) {
    return std::nullopt;
  }

  SkinPackage pkg;
  pkg.schemaVersion = getInt(&root, "schemaVersion", 1);
  pkg.id = getStr(&root, "id");
  pkg.name = getStr(&root, "name");
  pkg.author = getStr(&root, "author");
  pkg.version = getStr(&root, "version");
  pkg.description = getStr(&root, "description");
  pkg.sourceFormat = getStr(&root, "sourceFormat", "zgskin");
  pkg.dirPath = dirPath;

  if (const JsonVal* disp = root.field("display")) {
    auto& d = pkg.display;
    d.fontSize = std::clamp(getInt(disp, "fontSize", 16), 10, 40);
    d.fontCh = getStr(disp, "fontCh", "Microsoft YaHei UI");
    if (d.fontCh.empty()) d.fontCh = "Microsoft YaHei UI";
    d.fontEn = getStr(disp, "fontEn", d.fontCh);
    if (d.fontEn.empty()) d.fontEn = d.fontCh;
    d.pinyinColor = getColor(disp, "pinyinColor", 0xFF191B23u);
    d.firstCandidateColor = getColor(disp, "firstCandidateColor", 0xFF455D97u);
    d.candidateColor = getColor(disp, "candidateColor", 0xFF191B23u);
    d.numberColor = getColor(disp, "numberColor", 0);
    d.firstNumberColor = getColor(disp, "firstNumberColor", 0);
    d.commentColor = getColor(disp, "commentColor", 0);
    d.controlColor = getColor(disp, "controlColor", 0);
    d.separatorColor = getColor(disp, "separatorColor", 0);
    d.highlightBgColor = getColor(disp, "highlightBgColor", 0);
    d.hoverPillColor = getColor(disp, "hoverPillColor", 0x26808080u);
    d.textShadowColor = getColor(disp, "textShadowColor", 0);
    d.backgroundColor = getColor(disp, "backgroundColor", 0);
    d.borderColor = getColor(disp, "borderColor", 0);
    d.borderWidth = std::clamp(getFloat(disp, "borderWidth", 0.0f), 0.0f, 8.0f);
    d.boardRadius = std::clamp(getInt(disp, "boardRadius", 12), 0, 32);
    d.pillRadius = std::clamp(getInt(disp, "pillRadius", 8), 0, 24);
    d.candidateGap = std::clamp(getInt(disp, "candidateGap", 12), 0, 48);
    d.verticalItemGap = std::clamp(getInt(disp, "verticalItemGap", 4), 0, 24);
    d.numberFormat = asciiLower(getStr(disp, "numberFormat", "dot"));
    d.firstBold = getBool(disp, "firstBold", false);
    d.showPageArrows = getBool(disp, "showPageArrows", true);
    d.showLanguageBadge = getBool(disp, "showLanguageBadge", false);
    d.highlightFirstPill = getBool(disp, "highlightFirstPill", false);
    d.opacity = std::clamp(getFloat(disp, "opacity", 1.0f), 0.3f, 1.0f);
    d.glow = getBool(disp, "glow", false);
  }

  pkg.horizontalCombined = readCombinedScheme(root.field("horizontalCombined"));
  pkg.horizontalSplit = readSplitScheme(root.field("horizontalSplit"));
  pkg.verticalCombined = readCombinedScheme(root.field("verticalCombined"));
  pkg.verticalSplit = readSplitScheme(root.field("verticalSplit"));
  pkg.statusBar = readStatusBar(root.field("statusBar"));

  return pkg;
}

std::optional<SkinPackage> loadSkinPackageFromDir(const std::filesystem::path& dirPath) {
  if (dirPath.empty()) return std::nullopt;
  const std::filesystem::path manifest = dirPath / L"skin.json";
  const std::string content = zg::readFile(zg::pathToUtf8(manifest));
  if (content.empty()) return std::nullopt;
  return parseSkinPackageJson(content, dirPath);
}

std::optional<SkinPackage> loadSkinPackageById(std::string_view skinId) {
  if (!isSafeSkinAssetRel(skinId)) return std::nullopt;
  const std::filesystem::path dir =
      zg::utf8Path(zg::homeDir()) / L"skins" / zg::utf8Path(std::string(skinId));
  return loadSkinPackageFromDir(dir);
}

}  // namespace zg::server
