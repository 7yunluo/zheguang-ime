// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/smart_helpers.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <limits>
#include <sstream>
#include <unordered_set>

#include "core/paths.h"
#include "core/text.h"

namespace zg {
namespace {

constexpr size_t kFormulaMaxScan = 64;
constexpr size_t kEmailMaxScan = 64;
constexpr int kMaxParserDepth = 64;
constexpr double kSecondsPerDay = 86400.0;
constexpr double kEmailHalfLifeDays = 30.0;

int64_t wallNowSec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

std::string lowerAscii(const std::string &s) {
  std::string out = s;
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  return out;
}

bool isWhitespaceChar(const std::string &ch) {
  return ch == " " || ch == "\t" || ch == "\n" || ch == "\r" || ch == "\xe3\x80\x80";
}

bool isFormulaUtf8Char(const std::string &ch) {
  if (ch.size() == 1) {
    const char c = ch[0];
    return (c >= '0' && c <= '9') || c == '.' || c == '+' || c == '-' ||
           c == '*' || c == '/' || c == '^' || c == '%' || c == '(' ||
           c == ')' || c == ' ' || c == '\t';
  }
  return ch == "×" || ch == "÷" || ch == "＋" || ch == "－" || ch == "−" ||
         ch == "＊" || ch == "／" || ch == "＾" || ch == "％" || ch == "（" ||
         ch == "）" || ch == "．" || ch == "\xe3\x80\x80";
}

bool isOperatorUtf8(const std::string &ch) {
  if (ch.size() == 1) {
    const char c = ch[0];
    return c == '+' || c == '-' || c == '*' || c == '/' || c == '^' || c == '%';
  }
  return ch == "×" || ch == "÷" || ch == "＋" || ch == "－" || ch == "−" ||
         ch == "＊" || ch == "／" || ch == "＾" || ch == "％";
}

bool continuesTokenUtf8(const std::string &prev) {
  if (prev.empty() || isWhitespaceChar(prev)) return false;
  if (prev.size() > 1) return false;  // 汉字与中文标点都视为边界
  const unsigned char c = static_cast<unsigned char>(prev[0]);
  if (c >= 0x80u) return false;
  if (std::isalnum(c) != 0) return true;
  switch (prev[0]) {
    case '_':
    case ':':
    case ',':
    case ';':
    case '/':
    case '\\':
    case '-':
    case '+':
    case '%':
    case '&':
    case '|':
    case '<':
    case '>':
    case '~':
    case '#':
    case '\'':
    case '"':
      return true;
    default:
      return false;
  }
}

bool hasBinaryOperator(const std::vector<std::string> &chars) {
  for (size_t i = 1; i < chars.size(); ++i) {
    if (!isOperatorUtf8(chars[i])) continue;
    size_t b = i;
    while (b > 0 && isWhitespaceChar(chars[b - 1])) --b;
    if (b == 0) continue;
    const std::string &prev = chars[b - 1];
    if (prev == "(" || prev == "（" || isOperatorUtf8(prev)) continue;
    return true;
  }
  return false;
}

bool isPercentAt(const std::vector<std::string> &chars, size_t idx) {
  for (size_t p = idx + 1; p < chars.size(); ++p) {
    if (isWhitespaceChar(chars[p])) continue;
    if (chars[p].size() == 1) {
      const char c = chars[p][0];
      return !((c >= '0' && c <= '9') || c == '.' || c == '(');
    }
    return chars[p] != "（" && chars[p] != "．";
  }
  return true;
}

std::string normalizeFormula(const std::vector<std::string> &chars) {
  std::string out;
  out.reserve(chars.size() * 2);
  for (size_t i = 0; i < chars.size(); ++i) {
    const std::string &ch = chars[i];
    if (ch == "×" || ch == "＊") {
      out.push_back('*');
    } else if (ch == "÷" || ch == "／") {
      out.push_back('/');
    } else if (ch == "＋") {
      out.push_back('+');
    } else if (ch == "－" || ch == "−") {
      out.push_back('-');
    } else if (ch == "＾") {
      out.push_back('^');
    } else if (ch == "．") {
      out.push_back('.');
    } else if (ch == "（") {
      out.push_back('(');
    } else if (ch == "）") {
      out.push_back(')');
    } else if (ch == "%" || ch == "％") {
      if (isPercentAt(chars, i)) {
        out += "*0.01";
      } else {
        out.push_back('%');
      }
    } else if (ch == "\xe3\x80\x80") {
      out.push_back(' ');
    } else {
      out += ch;
    }
  }
  return trim(out);
}

// 安全递归下降算式解析器（零外部依赖）
class ExprParser {
 public:
  explicit ExprParser(const std::string &src) : src_(src) {}

  std::optional<double> parse() {
    auto val = parseAddSub(0);
    if (!val.has_value()) return std::nullopt;
    skipWs();
    if (pos_ != src_.size() || !std::isfinite(*val)) return std::nullopt;
    return val;
  }

 private:
  void skipWs() {
    while (pos_ < src_.size() &&
           (src_[pos_] == ' ' || src_[pos_] == '\t')) {
      ++pos_;
    }
  }

  std::optional<double> parseAddSub(int depth) {
    if (depth > kMaxParserDepth) return std::nullopt;
    auto lhs = parseMulDiv(depth + 1);
    if (!lhs) return std::nullopt;
    for (;;) {
      skipWs();
      if (pos_ >= src_.size()) break;
      const char op = src_[pos_];
      if (op != '+' && op != '-') break;
      ++pos_;
      auto rhs = parseMulDiv(depth + 1);
      if (!rhs) return std::nullopt;
      *lhs = (op == '+') ? (*lhs + *rhs) : (*lhs - *rhs);
      if (!std::isfinite(*lhs)) return std::nullopt;
    }
    return lhs;
  }

  std::optional<double> parseMulDiv(int depth) {
    if (depth > kMaxParserDepth) return std::nullopt;
    auto lhs = parsePower(depth + 1);
    if (!lhs) return std::nullopt;
    for (;;) {
      skipWs();
      if (pos_ >= src_.size()) break;
      const char op = src_[pos_];
      if (op != '*' && op != '/' && op != '%') break;
      ++pos_;
      auto rhs = parsePower(depth + 1);
      if (!rhs) return std::nullopt;
      if (op == '*') {
        *lhs *= *rhs;
      } else if (op == '/') {
        if (*rhs == 0.0) return std::nullopt;
        *lhs /= *rhs;
      } else {
        if (*rhs == 0.0) return std::nullopt;
        *lhs = std::fmod(*lhs, *rhs);
      }
      if (!std::isfinite(*lhs)) return std::nullopt;
    }
    return lhs;
  }

  std::optional<double> parsePower(int depth) {
    if (depth > kMaxParserDepth) return std::nullopt;
    auto base = parseUnary(depth + 1);
    if (!base) return std::nullopt;
    skipWs();
    if (pos_ < src_.size() && src_[pos_] == '^') {
      ++pos_;
      auto exp = parsePower(depth + 1);  // 右结合
      if (!exp) return std::nullopt;
      if (std::fabs(*exp) > 1000.0) return std::nullopt;
      const double res = std::pow(*base, *exp);
      if (!std::isfinite(res)) return std::nullopt;
      return res;
    }
    return base;
  }

  std::optional<double> parseUnary(int depth) {
    if (depth > kMaxParserDepth) return std::nullopt;
    skipWs();
    if (pos_ < src_.size() && (src_[pos_] == '+' || src_[pos_] == '-')) {
      const char op = src_[pos_++];
      auto val = parseUnary(depth + 1);
      if (!val) return std::nullopt;
      return (op == '-') ? -(*val) : *val;
    }
    return parsePrimary(depth + 1);
  }

  std::optional<double> parsePrimary(int depth) {
    if (depth > kMaxParserDepth) return std::nullopt;
    skipWs();
    if (pos_ >= src_.size()) return std::nullopt;
    if (src_[pos_] == '(') {
      ++pos_;
      auto val = parseAddSub(depth + 1);
      if (!val) return std::nullopt;
      skipWs();
      if (pos_ >= src_.size() || src_[pos_] != ')') return std::nullopt;
      ++pos_;
      return val;
    }
    const size_t start = pos_;
    bool sawDigit = false;
    bool sawDot = false;
    while (pos_ < src_.size()) {
      const char c = src_[pos_];
      if (c >= '0' && c <= '9') {
        sawDigit = true;
        ++pos_;
      } else if (c == '.' && !sawDot) {
        sawDot = true;
        ++pos_;
      } else {
        break;
      }
    }
    if (!sawDigit) return std::nullopt;
    const std::string token = src_.substr(start, pos_ - start);
    char *endPtr = nullptr;
    const double val = std::strtod(token.c_str(), &endPtr);
    if (endPtr != token.c_str() + token.size() || !std::isfinite(val)) {
      return std::nullopt;
    }
    return val;
  }

  const std::string &src_;
  size_t pos_ = 0;
};

std::tm toLocalTm(int64_t epochSec) {
  const std::time_t tt = static_cast<std::time_t>(epochSec);
  std::tm out{};
#ifdef _WIN32
  localtime_s(&out, &tt);
#else
  localtime_r(&tt, &out);
#endif
  return out;
}

std::string formatFixed2(double val) {
  std::ostringstream oss;
  oss << std::fixed << std::setprecision(2) << val;
  std::string s = oss.str();
  while (!s.empty() && s.back() == '0') s.pop_back();
  if (!s.empty() && s.back() == '.') s.pop_back();
  return s;
}

bool isDomainChar(char c) {
  return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
         (c >= '0' && c <= '9') || c == '.' || c == '-';
}

bool startsWithICase(const std::string &text, const std::string &prefix) {
  if (prefix.size() > text.size()) return false;
  for (size_t i = 0; i < prefix.size(); ++i) {
    if (std::tolower(static_cast<unsigned char>(text[i])) !=
        std::tolower(static_cast<unsigned char>(prefix[i]))) {
      return false;
    }
  }
  return true;
}

bool equalsICase(const std::string &a, const std::string &b) {
  return a.size() == b.size() && startsWithICase(a, b);
}

bool atomicWriteFile(const std::string &path, const std::string &payload) {
  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path dst = utf8Path(path);
  fs::create_directories(dst.parent_path(), ec);
  const fs::path tmp = utf8Path(path + ".tmp");
  {
    std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out.write(payload.data(), static_cast<std::streamsize>(payload.size()));
    out.flush();
    if (!out) return false;
  }
  fs::rename(tmp, dst, ec);
  if (ec) {
    ec.clear();
    fs::copy_file(tmp, dst, fs::copy_options::overwrite_existing, ec);
    std::error_code rmEc;
    fs::remove(tmp, rmEc);
    return !ec;
  }
  return true;
}

}  // namespace

std::string formatFormulaNumber(double value) {
  if (!std::isfinite(value)) return {};
  if (std::fabs(value) < 1e-12) return "0";
  // 极小/极大值避免科学计数法乱码，12 位有效数字
  char buf[64] = {};
  if (std::fabs(value) >= 1e15 || std::fabs(value) < 1e-9) {
    std::snprintf(buf, sizeof(buf), "%.12g", value);
    return std::string(buf);
  }
  // 四舍五入到 12 位有效数字
  const double absVal = std::fabs(value);
  const int digits = static_cast<int>(std::floor(std::log10(absVal))) + 1;
  const int fracDigits = std::clamp(12 - digits, 0, 10);
  const double scale = std::pow(10.0, fracDigits);
  const double rounded = std::round(value * scale) / scale;
  std::snprintf(buf, sizeof(buf), "%.*f", fracDigits, rounded);
  std::string out(buf);
  if (out.find('.') != std::string::npos) {
    while (!out.empty() && out.back() == '0') out.pop_back();
    if (!out.empty() && out.back() == '.') out.pop_back();
  }
  if (out == "-0") out = "0";
  return out;
}

std::optional<double> evaluateFormulaValue(const std::string &expression) {
  const auto chars = utf8Split(expression);
  if (chars.empty()) return std::nullopt;
  const std::string norm = normalizeFormula(chars);
  if (norm.empty()) return std::nullopt;
  ExprParser parser(norm);
  return parser.parse();
}

std::optional<FormulaResult> trailingFormula(const std::string &beforeText,
                                             bool truncated) {
  if (beforeText.empty()) return std::nullopt;
  auto chars = utf8Split(beforeText);
  if (chars.size() > kFormulaMaxScan) {
    chars.erase(chars.begin(),
                chars.end() - static_cast<ptrdiff_t>(kFormulaMaxScan));
    truncated = true;
  }
  size_t end = chars.size();
  while (end > 0 && isWhitespaceChar(chars[end - 1])) --end;
  if (end == 0) return std::nullopt;

  bool afterEquals = false;
  if (chars[end - 1] == "=" || chars[end - 1] == "＝") {
    afterEquals = true;
    --end;
    while (end > 0 && isWhitespaceChar(chars[end - 1])) --end;
    if (end == 0) return std::nullopt;
  }
  size_t start = end;
  while (start > 0 && isFormulaUtf8Char(chars[start - 1])) --start;
  while (start < end && isWhitespaceChar(chars[start])) ++start;
  while (end > start && isWhitespaceChar(chars[end - 1])) --end;
  if (start >= end) return std::nullopt;
  if (truncated && start == 0) return std::nullopt;
  if (start > 0 && continuesTokenUtf8(chars[start - 1])) return std::nullopt;

  std::vector<std::string> exprChars(chars.begin() + static_cast<ptrdiff_t>(start),
                                     chars.begin() + static_cast<ptrdiff_t>(end));
  if (!hasBinaryOperator(exprChars)) return std::nullopt;

  std::string expr;
  for (const auto &c : exprChars) expr += c;
  auto val = evaluateFormulaValue(expr);
  if (!val.has_value()) return std::nullopt;
  const std::string formatted = formatFormulaNumber(*val);
  if (formatted.empty()) return std::nullopt;

  FormulaResult res;
  res.expression = std::move(expr);
  res.value = *val;
  res.afterEquals = afterEquals;
  res.display = afterEquals ? formatted : ("=" + formatted);
  return res;
}

std::optional<std::string> previewFormula(const std::string &beforeText,
                                          bool truncated) {
  const auto f = trailingFormula(beforeText, truncated);
  if (!f.has_value() || f->display.empty()) return std::nullopt;
  return f->display;
}

std::string formatRmbUppercase(double amount) {
  if (!std::isfinite(amount) || amount < 0.0 || amount >= 1e12) return {};
  static const char *const kDigits[] = {"零", "壹", "贰", "叁", "肆",
                                        "伍", "陆", "柒", "捌", "玖"};
  static const char *const kSmallUnits[] = {"", "拾", "佰", "仟"};
  static const char *const kBigUnits[] = {"", "万", "亿"};

  const int64_t totalFen = static_cast<int64_t>(std::llround(amount * 100.0));
  if (totalFen == 0) return "零元整";
  const int64_t yuan = totalFen / 100;
  const int jiao = static_cast<int>((totalFen / 10) % 10);
  const int fen = static_cast<int>(totalFen % 10);

  std::string out;
  if (yuan > 0) {
    int groups[3] = {
        static_cast<int>(yuan % 10000),
        static_cast<int>((yuan / 10000) % 10000),
        static_cast<int>((yuan / 100000000) % 10000),
    };
    bool emittedAny = false;
    bool needZero = false;
    for (int g = 2; g >= 0; --g) {
      const int val = groups[g];
      if (val == 0) {
        if (emittedAny) needZero = true;
        continue;
      }
      if (emittedAny && (needZero || val < 1000)) {
        out += "零";
      }
      needZero = false;
      int d[4] = {(val / 1000) % 10, (val / 100) % 10, (val / 10) % 10, val % 10};
      bool groupZero = false;
      for (int i = 0; i < 4; ++i) {
        if (d[i] == 0) {
          if (emittedAny || i > 0) {
            if (!out.empty()) groupZero = true;
          }
        } else {
          if (groupZero) {
            out += "零";
            groupZero = false;
          }
          out += kDigits[d[i]];
          out += kSmallUnits[3 - i];
          emittedAny = true;
        }
      }
      out += kBigUnits[g];
      if (val % 10 == 0) needZero = true;
    }
    out += "元";
  }

  if (jiao == 0 && fen == 0) {
    out += "整";
  } else {
    if (jiao > 0) {
      out += kDigits[jiao];
      out += "角";
    } else if (yuan > 0) {
      out += "零";
    }
    if (fen > 0) {
      out += kDigits[fen];
      out += "分";
    }
  }
  return out;
}

std::vector<SmartHelperCandidate> smartConversionCandidates(
    const std::string &input,
    const std::vector<std::string> &topCandidateTexts,
    int64_t nowEpochSec) {
  std::vector<SmartHelperCandidate> out;
  const std::string raw = trim(input);
  if (raw.empty() && topCandidateTexts.empty()) return out;
  const std::string low = lowerAscii(raw);
  const int64_t now = nowEpochSec > 0 ? nowEpochSec : wallNowSec();

  auto pushUnique = [&](const std::string &text, const std::string &label,
                        const std::string &kind) {
    if (text.empty()) return;
    for (const auto &existing : out) {
      if (existing.text == text) return;
    }
    out.push_back({text, label, kind});
  };

  auto hasTop = [&](const std::string &target) {
    for (const auto &t : topCandidateTexts) {
      if (t == target) return true;
    }
    return false;
  };

  auto formatDateZh = [](const std::tm &t) {
    char b[32];
    std::snprintf(b, sizeof(b), "%d年%d月%d日", t.tm_year + 1900, t.tm_mon + 1,
                  t.tm_mday);
    return std::string(b);
  };
  auto formatDateIso = [](const std::tm &t) {
    char b[32];
    std::snprintf(b, sizeof(b), "%04d-%02d-%02d", t.tm_year + 1900, t.tm_mon + 1,
                  t.tm_mday);
    return std::string(b);
  };

  // 1) 日期 / 时间 / 星期
  if (low == "rq" || low == "riqi" || hasTop("日期")) {
    const std::tm t = toLocalTm(now);
    pushUnique(formatDateZh(t), "日期", "datetime");
    pushUnique(formatDateIso(t), "日期", "datetime");
  } else if (low == "sj" || low == "shijian" || hasTop("时间")) {
    const std::tm t = toLocalTm(now);
    char hm[16], hms[16];
    std::snprintf(hm, sizeof(hm), "%02d:%02d", t.tm_hour, t.tm_min);
    std::snprintf(hms, sizeof(hms), "%02d:%02d:%02d", t.tm_hour, t.tm_min,
                  t.tm_sec);
    pushUnique(hm, "时间", "datetime");
    pushUnique(hms, "时间", "datetime");
  } else if (low == "jintian" || hasTop("今天")) {
    const std::tm t = toLocalTm(now);
    pushUnique(formatDateZh(t), "今天", "datetime");
    pushUnique(formatDateIso(t), "今天", "datetime");
  } else if (low == "mingtian" || hasTop("明天")) {
    const std::tm t = toLocalTm(now + 86400);
    pushUnique(formatDateZh(t), "明天", "datetime");
  } else if (low == "houtian" || hasTop("后天")) {
    const std::tm t = toLocalTm(now + 2 * 86400);
    pushUnique(formatDateZh(t), "后天", "datetime");
  } else if (low == "zuotian" || hasTop("昨天")) {
    const std::tm t = toLocalTm(now - 86400);
    pushUnique(formatDateZh(t), "昨天", "datetime");
  } else if (low == "xq" || low == "xingqi" || hasTop("星期")) {
    static const char *const kWeekLong[] = {"星期日", "星期一", "星期二", "星期三",
                                            "星期四", "星期五", "星期六"};
    static const char *const kWeekShort[] = {"周日", "周一", "周二", "周三",
                                             "周四", "周五", "周六"};
    const std::tm t = toLocalTm(now);
    const int wd = std::clamp(t.tm_wday, 0, 6);
    pushUnique(kWeekLong[wd], "星期", "datetime");
    pushUnique(kWeekShort[wd], "星期", "datetime");
  }

  // 2) 十六进制 / 二进制解析（0xff -> 255, 0b1010 -> 10）
  if (low.size() >= 3 && low.compare(0, 2, "0x") == 0) {
    bool ok = true;
    for (size_t i = 2; i < low.size(); ++i) {
      if (!std::isxdigit(static_cast<unsigned char>(low[i]))) {
        ok = false;
        break;
      }
    }
    if (ok && low.size() <= 18) {
      char *endPtr = nullptr;
      const unsigned long long val = std::strtoull(low.c_str() + 2, &endPtr, 16);
      if (endPtr == low.c_str() + low.size()) {
        pushUnique(std::to_string(val), "十进制", "radix");
      }
    }
  } else if (low.size() >= 3 && low.compare(0, 2, "0b") == 0) {
    bool ok = true;
    unsigned long long val = 0;
    for (size_t i = 2; i < low.size(); ++i) {
      if (low[i] != '0' && low[i] != '1') {
        ok = false;
        break;
      }
      if (i - 2 >= 63) {
        ok = false;
        break;
      }
      val = (val << 1) | static_cast<unsigned long long>(low[i] - '0');
    }
    if (ok) {
      pushUnique(std::to_string(val), "十进制", "radix");
    }
  }

  // 3) 数值 + 单位 / 金额大写 / 进制（如 500rmb / 100km / 180cm / 37.5c / 255hex）
  if (low.size() >= 2 &&
      ((low[0] >= '0' && low[0] <= '9') ||
       (low[0] == '-' && low.size() >= 3 && low[1] >= '0' && low[1] <= '9'))) {
    size_t numEnd = (low[0] == '-') ? 1 : 0;
    bool sawDot = false;
    while (numEnd < low.size()) {
      const char c = low[numEnd];
      if (c >= '0' && c <= '9') {
        ++numEnd;
      } else if (c == '.' && !sawDot) {
        sawDot = true;
        ++numEnd;
      } else {
        break;
      }
    }
    if (numEnd > 0 && numEnd < low.size()) {
      const std::string numStr = low.substr(0, numEnd);
      const std::string unit = low.substr(numEnd);
      char *endPtr = nullptr;
      const double v = std::strtod(numStr.c_str(), &endPtr);
      if (endPtr == numStr.c_str() + numStr.size() && std::isfinite(v)) {
        if ((unit == "rmb" || unit == "yuan") && v >= 0.0) {
          pushUnique(formatRmbUppercase(v), "大写", "rmb");
        } else if (unit == "km") {
          pushUnique(formatFixed2(v * 0.621371) + " mi", "换算", "unit");
        } else if (unit == "mi") {
          pushUnique(formatFixed2(v * 1.609344) + " km", "换算", "unit");
        } else if (unit == "mph") {
          pushUnique(formatFixed2(v * 1.609344) + " km/h", "换算", "unit");
        } else if (unit == "kmh" || unit == "km/h") {
          pushUnique(formatFixed2(v * 0.621371) + " mph", "换算", "unit");
        } else if (unit == "cm") {
          pushUnique(formatFixed2(v / 100.0) + " m", "换算", "unit");
          pushUnique(formatFixed2(v / 2.54) + " in", "换算", "unit");
        } else if (unit == "m" && v >= 100.0) {
          pushUnique(formatFixed2(v / 1000.0) + " km", "换算", "unit");
        } else if (unit == "kg") {
          pushUnique(formatFixed2(v * 2.20462) + " lb", "换算", "unit");
        } else if (unit == "lb") {
          pushUnique(formatFixed2(v * 0.453592) + " kg", "换算", "unit");
        } else if (unit == "c" && v >= -273.15 && v <= 10000.0) {
          pushUnique(formatFixed2(v * 9.0 / 5.0 + 32.0) + " ℉", "换算", "unit");
        } else if (unit == "f" && v >= -459.67 && v <= 10000.0) {
          pushUnique(formatFixed2((v - 32.0) * 5.0 / 9.0) + " ℃", "换算", "unit");
        } else if (unit == "hex" && !sawDot && v >= 0.0 && v <= 4294967295.0) {
          char hexBuf[32];
          std::snprintf(hexBuf, sizeof(hexBuf), "0x%llX",
                        static_cast<unsigned long long>(v));
          pushUnique(hexBuf, "十六进制", "radix");
        } else if (unit == "bin" && !sawDot && v >= 0.0 && v <= 65535.0) {
          unsigned long long iv = static_cast<unsigned long long>(v);
          std::string bits;
          if (iv == 0) {
            bits = "0";
          } else {
            while (iv > 0) {
              bits.push_back((iv & 1ULL) ? '1' : '0');
              iv >>= 1;
            }
            std::reverse(bits.begin(), bits.end());
          }
          pushUnique("0b" + bits, "二进制", "radix");
        }
      }
    }
  }
  return out;
}

// ---------- EmailDomainMemory & EmailSuffixes ----------

EmailDomainMemory &EmailDomainMemory::instance() {
  static EmailDomainMemory inst;
  return inst;
}

const std::vector<std::string> &EmailDomainMemory::defaultSuffixes() {
  static const std::vector<std::string> kDefaults = {
      "qq.com",      "163.com",    "gmail.com",  "outlook.com", "126.com",
      "icloud.com",  "foxmail.com", "hotmail.com", "sina.com",   "yeah.net",
      "139.com",     "189.cn",     "yahoo.com",  "live.com",    "proton.me",
  };
  return kDefaults;
}

void EmailDomainMemory::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  path_.clear();
  stats_.clear();
  dirty_ = false;
}

void EmailDomainMemory::load(const std::string &path) {
  std::lock_guard<std::mutex> lock(mutex_);
  path_ = path;
  stats_.clear();
  dirty_ = false;
  if (path.empty()) return;
  const std::string text = readTextFile(path);
  if (text.empty()) return;
  std::istringstream iss(text);
  std::string line;
  while (std::getline(iss, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const auto fields = splitKeepEmpty(line, '\t');
    if (fields.size() < 3) continue;
    const std::string dom = lowerAscii(trim(fields[0]));
    const double cnt = std::strtod(fields[1].c_str(), nullptr);
    const int64_t ts = std::strtoll(fields[2].c_str(), nullptr, 10);
    if (!dom.empty() && dom.find('.') != std::string::npos &&
        std::isfinite(cnt) && cnt > 0.0) {
      stats_[dom] = DomainStat{cnt, ts};
    }
  }
}

bool EmailDomainMemory::flush(bool force) {
  std::string target;
  std::string payload;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if ((!dirty_ && !force) || path_.empty() || !dirty_) return false;
    target = path_;
    std::ostringstream oss;
    oss << "# domain\tcount\tlast_sec\n";
    for (const auto &[dom, stat] : stats_) {
      oss << dom << '\t' << stat.count << '\t' << stat.lastSec << '\n';
    }
    payload = oss.str();
    dirty_ = false;
  }
  return atomicWriteFile(target, payload);
}

void EmailDomainMemory::record(const std::string &domain, int64_t nowSec) {
  const std::string dom = lowerAscii(trim(domain));
  if (dom.size() < 3 || dom.find('.') == std::string::npos) return;
  const int64_t now = nowSec > 0 ? nowSec : wallNowSec();
  std::lock_guard<std::mutex> lock(mutex_);
  auto &st = stats_[dom];
  if (st.lastSec > 0 && now > st.lastSec) {
    const double dtDays = static_cast<double>(now - st.lastSec) / kSecondsPerDay;
    st.count *= std::pow(0.5, dtDays / kEmailHalfLifeDays);
  }
  st.count += 1.0;
  st.lastSec = now;
  dirty_ = true;
}

std::vector<std::string> EmailDomainMemory::rankedDomains(
    const std::string &prefix, size_t limit, int64_t nowSec) const {
  if (limit == 0) return {};
  const int64_t now = nowSec > 0 ? nowSec : wallNowSec();
  std::unordered_map<std::string, double> scores;
  const auto &defaults = defaultSuffixes();
  for (size_t i = 0; i < defaults.size(); ++i) {
    scores[defaults[i]] =
        static_cast<double>(defaults.size() - i) * 0.05;
  }
  {
    std::lock_guard<std::mutex> lock(mutex_);
    for (const auto &[dom, st] : stats_) {
      double c = st.count;
      if (st.lastSec > 0 && now > st.lastSec) {
        const double dtDays = static_cast<double>(now - st.lastSec) / kSecondsPerDay;
        c *= std::pow(0.5, dtDays / kEmailHalfLifeDays);
      }
      scores[dom] += c * 2.0;
    }
  }
  std::vector<std::pair<double, std::string>> ranked;
  for (const auto &[dom, sc] : scores) {
    if (!prefix.empty()) {
      if (!startsWithICase(dom, prefix) || equalsICase(dom, prefix)) continue;
    }
    ranked.emplace_back(sc, dom);
  }
  std::sort(ranked.begin(), ranked.end(), [](const auto &a, const auto &b) {
    if (std::fabs(a.first - b.first) > 1e-6) return a.first > b.first;
    return a.second < b.second;
  });
  std::vector<std::string> out;
  const size_t n = std::min(limit, ranked.size());
  out.reserve(n);
  for (size_t i = 0; i < n; ++i) out.push_back(std::move(ranked[i].second));
  return out;
}

std::optional<EmailMatch> matchEmailSuffixes(
    const std::string &beforeCursor,
    const std::vector<std::string> &candidates) {
  if (beforeCursor.empty()) return std::nullopt;
  const std::string slice =
      beforeCursor.size() > kEmailMaxScan
          ? beforeCursor.substr(beforeCursor.size() - kEmailMaxScan)
          : beforeCursor;
  size_t at = slice.size();
  while (at > 0 && isDomainChar(slice[at - 1])) --at;
  if (at == 0 || slice[at - 1] != '@') return std::nullopt;
  if (at >= 2 && slice[at - 2] == '@') return std::nullopt;
  const std::string prefix = slice.substr(at);

  std::vector<std::string> matched;
  if (!candidates.empty()) {
    for (const auto &dom : candidates) {
      if (prefix.empty() ||
          (startsWithICase(dom, prefix) && !equalsICase(dom, prefix))) {
        matched.push_back(dom);
      }
    }
  } else {
    matched = EmailDomainMemory::instance().rankedDomains(prefix, 6);
  }
  if (matched.empty()) return std::nullopt;
  return EmailMatch{prefix, std::move(matched)};
}

EmailCompletion emailCompletion(const std::string &prefix,
                                const std::string &suffix) {
  if (prefix.empty()) return EmailCompletion{0, suffix};
  if (startsWith(suffix, prefix)) {
    return EmailCompletion{0, suffix.substr(prefix.size())};
  }
  return EmailCompletion{prefix.size(), suffix};
}

std::vector<SmartHelperCandidate> collectSmartHelperCandidates(
    const std::string &input,
    const std::string &editorBeforeText,
    const std::vector<std::string> &topCandidateTexts,
    int64_t nowEpochSec) {
  std::vector<SmartHelperCandidate> out;
  auto pushUnique = [&](SmartHelperCandidate c) {
    if (c.text.empty()) return;
    for (const auto &e : out) {
      if (e.text == c.text) return;
    }
    out.push_back(std::move(c));
  };

  // 1) 智能换算（日期/时间/星期/金额大写/单位/进制）
  for (auto &c : smartConversionCandidates(input, topCandidateTexts, nowEpochSec)) {
    pushUnique(std::move(c));
  }

  // 2) 算式求值（优先检查正在输入的串，其次检查编辑器前文）
  if (const auto fInput = previewFormula(input, false)) {
    pushUnique({*fInput, "计算", "formula"});
  } else if (!editorBeforeText.empty()) {
    // 若编辑器末尾刚打完算式且当前输入为空或短串
    const std::string combined = editorBeforeText + input;
    if (const auto fEd = previewFormula(combined, false)) {
      pushUnique({*fEd, "计算", "formula"});
    }
  }

  // 3) 邮箱后缀补全（@ 或 @q -> @qq.com；若编辑器已有 @前缀 则只吐出剩余补全避免 alice@ggmail.com 重复）
  const std::string emailCtx = !editorBeforeText.empty()
                                   ? (editorBeforeText + input)
                                   : input;
  if (const auto em = matchEmailSuffixes(emailCtx)) {
    const bool atInInput = input.find('@') != std::string::npos;
    std::string editorDomainPrefix;
    if (!atInInput && !editorBeforeText.empty()) {
      if (const auto edMatch = matchEmailSuffixes(editorBeforeText)) {
        editorDomainPrefix = edMatch->prefix;
      }
    }
    size_t added = 0;
    for (const auto &dom : em->suffixes) {
      if (added >= 3) break;
      std::string text;
      if (atInInput) {
        text = "@" + dom;
      } else if (!editorDomainPrefix.empty() &&
                 startsWithICase(dom, editorDomainPrefix)) {
        text = dom.substr(editorDomainPrefix.size());
      } else {
        text = dom;
      }
      if (text.empty()) continue;
      pushUnique({text, "邮箱", "email"});
      ++added;
    }
  }

  return out;
}

}  // namespace zg
