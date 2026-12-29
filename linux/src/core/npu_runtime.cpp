// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/npu_runtime.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <locale>
#include <map>
#include <mutex>
#include <sstream>
#include <system_error>
#include <unordered_map>
#include <unordered_set>

#include "core/guess_model.h"
#include "core/paths.h"
#include "core/settings.h"
#include "core/text.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <objbase.h>
#include <winioctl.h>
#else
#include <dlfcn.h>
#endif

#if defined(__has_include)
#if __has_include(<onnxruntime_c_api.h>)
#include <onnxruntime_c_api.h>
#define ZG_NPU_HAS_ORT_C_API 1
#elif __has_include(<onnxruntime/core/session/onnxruntime_c_api.h>)
#include <onnxruntime/core/session/onnxruntime_c_api.h>
#define ZG_NPU_HAS_ORT_C_API 1
#else
#define ZG_NPU_HAS_ORT_C_API 0
#endif
#else
#define ZG_NPU_HAS_ORT_C_API 0
#endif

namespace zg::npu {
namespace {

namespace fs = std::filesystem;

std::string toLowerAscii(std::string s) {
  for (char &c : s) {
    if (c >= 'A' && c <= 'Z') {
      c = static_cast<char>(c - 'A' + 'a');
    }
  }
  return s;
}

#if defined(_WIN32) || ZG_NPU_HAS_ORT_C_API
bool icaseContains(const std::string &haystack, const std::string &needle) {
  if (needle.empty()) return true;
  const std::string h = toLowerAscii(haystack);
  const std::string n = toLowerAscii(needle);
  return h.find(n) != std::string::npos;
}
#endif

double sanitizeFiniteDouble(double v) {
  return std::isfinite(v) ? v : 0.0;
}

// Parse dotted version like "2.1000.81.0" into sortable 4-tuple.
std::array<uint64_t, 4> parseVersionTuple(const std::string &v) {
  std::array<uint64_t, 4> out = {0, 0, 0, 0};
  size_t idx = 0;
  size_t start = 0;
  while (idx < 4 && start < v.size()) {
    const size_t dot = v.find('.', start);
    const std::string part =
        dot == std::string::npos ? v.substr(start) : v.substr(start, dot - start);
    out[idx++] = std::strtoull(part.c_str(), nullptr, 10);
    if (dot == std::string::npos) break;
    start = dot + 1;
  }
  return out;
}

int epSourcePriorityRank(const std::string &source) {
  const std::string s = toLowerAscii(source);
  if (s == "winml_catalog") return 0;
  if (s == "appx_workload") return 1;
  if (s == "user_dir") return 2;
  if (s == "builtin") return 3;
  return 4;
}

std::string jsonEscape(const std::string &s) {
  std::string out;
  out.reserve(s.size() + 8);
  for (unsigned char c : s) {
    switch (c) {
      case '"': out += "\\\""; break;
      case '\\': out += "\\\\"; break;
      case '\b': out += "\\b"; break;
      case '\f': out += "\\f"; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default:
        if (c < 0x20u) {
          char buf[8];
          std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned>(c));
          out += buf;
        } else {
          out.push_back(static_cast<char>(c));
        }
        break;
    }
  }
  return out;
}

void appendUtf8Codepoint(std::string &out, uint32_t cp) {
  if (cp <= 0x7Fu) {
    out.push_back(static_cast<char>(cp));
  } else if (cp <= 0x7FFu) {
    out.push_back(static_cast<char>(0xC0u | ((cp >> 6) & 0x1Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  } else if (cp <= 0xFFFFu) {
    out.push_back(static_cast<char>(0xE0u | ((cp >> 12) & 0x0Fu)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  } else if (cp <= 0x10FFFFu) {
    out.push_back(static_cast<char>(0xF0u | ((cp >> 18) & 0x07u)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
  }
}

void skipJsonWs(const std::string &s, size_t &pos) {
  while (pos < s.size() && (s[pos] == ' ' || s[pos] == '\t' ||
                            s[pos] == '\r' || s[pos] == '\n')) {
    ++pos;
  }
}

bool parseHex4(const std::string &s, size_t pos, uint32_t &out) {
  if (pos + 4 > s.size()) return false;
  uint32_t v = 0;
  for (size_t i = 0; i < 4; ++i) {
    const char c = s[pos + i];
    uint32_t d = 0;
    if (c >= '0' && c <= '9') d = static_cast<uint32_t>(c - '0');
    else if (c >= 'a' && c <= 'f') d = static_cast<uint32_t>(10 + (c - 'a'));
    else if (c >= 'A' && c <= 'F') d = static_cast<uint32_t>(10 + (c - 'A'));
    else return false;
    v = (v << 4) | d;
  }
  out = v;
  return true;
}

bool parseJsonStringToken(const std::string &s, size_t &pos, std::string &out) {
  if (pos >= s.size() || s[pos] != '"') return false;
  ++pos;
  std::string result;
  while (pos < s.size()) {
    const char c = s[pos++];
    if (c == '"') {
      out = std::move(result);
      return true;
    }
    if (c == '\\') {
      if (pos >= s.size()) return false;
      const char esc = s[pos++];
      switch (esc) {
        case '"': result.push_back('"'); break;
        case '\\': result.push_back('\\'); break;
        case '/': result.push_back('/'); break;
        case 'b': result.push_back('\b'); break;
        case 'f': result.push_back('\f'); break;
        case 'n': result.push_back('\n'); break;
        case 'r': result.push_back('\r'); break;
        case 't': result.push_back('\t'); break;
        case 'u': {
          uint32_t cp = 0;
          if (!parseHex4(s, pos, cp)) return false;
          pos += 4;
          if (cp >= 0xD800u && cp <= 0xDBFFu && pos + 6 <= s.size() &&
              s[pos] == '\\' && s[pos + 1] == 'u') {
            uint32_t lo = 0;
            if (parseHex4(s, pos + 2, lo) && lo >= 0xDC00u && lo <= 0xDFFFu) {
              pos += 6;
              cp = 0x10000u + (((cp - 0xD800u) << 10) | (lo - 0xDC00u));
            }
          }
          appendUtf8Codepoint(result, cp);
          break;
        }
        default:
          return false;
      }
    } else if (static_cast<unsigned char>(c) < 0x20u) {
      return false;
    } else {
      result.push_back(c);
    }
  }
  return false;
}

bool parseJsonNumberToken(const std::string &s, size_t &pos, double &out) {
  const size_t start = pos;
  if (pos < s.size() && s[pos] == '-') ++pos;
  if (pos >= s.size()) return false;
  if (s[pos] == '0') {
    ++pos;
  } else if (s[pos] >= '1' && s[pos] <= '9') {
    while (pos < s.size() && s[pos] >= '0' && s[pos] <= '9') ++pos;
  } else {
    return false;
  }
  if (pos < s.size() && s[pos] == '.') {
    ++pos;
    if (pos >= s.size() || s[pos] < '0' || s[pos] > '9') return false;
    while (pos < s.size() && s[pos] >= '0' && s[pos] <= '9') ++pos;
  }
  if (pos < s.size() && (s[pos] == 'e' || s[pos] == 'E')) {
    ++pos;
    if (pos < s.size() && (s[pos] == '+' || s[pos] == '-')) ++pos;
    if (pos >= s.size() || s[pos] < '0' || s[pos] > '9') return false;
    while (pos < s.size() && s[pos] >= '0' && s[pos] <= '9') ++pos;
  }
  std::istringstream iss(s.substr(start, pos - start));
  iss.imbue(std::locale::classic());
  double v = 0.0;
  if (!(iss >> v) || !std::isfinite(v)) return false;
  out = v;
  return true;
}

bool skipJsonValue(const std::string &s, size_t &pos, int depth = 0) {
  if (depth > 32) return false;
  skipJsonWs(s, pos);
  if (pos >= s.size()) return false;
  const char c = s[pos];
  if (c == '"') {
    std::string ignored;
    return parseJsonStringToken(s, pos, ignored);
  }
  if (c == '-' || (c >= '0' && c <= '9')) {
    double ignored = 0.0;
    return parseJsonNumberToken(s, pos, ignored);
  }
  if (c == 't' && s.compare(pos, 4, "true") == 0) {
    pos += 4;
    return true;
  }
  if (c == 'f' && s.compare(pos, 5, "false") == 0) {
    pos += 5;
    return true;
  }
  if (c == 'n' && s.compare(pos, 4, "null") == 0) {
    pos += 4;
    return true;
  }
  if (c == '{') {
    ++pos;
    skipJsonWs(s, pos);
    if (pos < s.size() && s[pos] == '}') {
      ++pos;
      return true;
    }
    while (pos < s.size()) {
      skipJsonWs(s, pos);
      std::string k;
      if (!parseJsonStringToken(s, pos, k)) return false;
      skipJsonWs(s, pos);
      if (pos >= s.size() || s[pos] != ':') return false;
      ++pos;
      if (!skipJsonValue(s, pos, depth + 1)) return false;
      skipJsonWs(s, pos);
      if (pos >= s.size()) return false;
      if (s[pos] == ',') {
        ++pos;
        continue;
      }
      if (s[pos] == '}') {
        ++pos;
        return true;
      }
      return false;
    }
    return false;
  }
  if (c == '[') {
    ++pos;
    skipJsonWs(s, pos);
    if (pos < s.size() && s[pos] == ']') {
      ++pos;
      return true;
    }
    while (pos < s.size()) {
      if (!skipJsonValue(s, pos, depth + 1)) return false;
      skipJsonWs(s, pos);
      if (pos >= s.size()) return false;
      if (s[pos] == ',') {
        ++pos;
        continue;
      }
      if (s[pos] == ']') {
        ++pos;
        return true;
      }
      return false;
    }
    return false;
  }
  return false;
}

struct FlatJsonObject {
  std::unordered_map<std::string, std::string> strings;
  std::unordered_map<std::string, double> numbers;

  bool getString(const std::string &key, std::string &out) const {
    const auto it = strings.find(key);
    if (it == strings.end()) return false;
    out = it->second;
    return true;
  }

  bool getDouble(const std::string &key, double &out) const {
    const auto it = numbers.find(key);
    if (it == numbers.end()) return false;
    out = it->second;
    return true;
  }
};

bool parseFlatJsonObject(const std::string &json, FlatJsonObject &out) {
  out.strings.clear();
  out.numbers.clear();
  size_t pos = 0;
  if (json.size() >= 3 && static_cast<unsigned char>(json[0]) == 0xEFu &&
      static_cast<unsigned char>(json[1]) == 0xBBu &&
      static_cast<unsigned char>(json[2]) == 0xBFu) {
    pos = 3;
  }
  skipJsonWs(json, pos);
  if (pos >= json.size() || json[pos] != '{') return false;
  ++pos;
  skipJsonWs(json, pos);
  if (pos < json.size() && json[pos] == '}') return true;

  while (pos < json.size()) {
    skipJsonWs(json, pos);
    std::string key;
    if (!parseJsonStringToken(json, pos, key)) return false;
    skipJsonWs(json, pos);
    if (pos >= json.size() || json[pos] != ':') return false;
    ++pos;
    skipJsonWs(json, pos);
    if (pos >= json.size()) return false;
    if (json[pos] == '"') {
      std::string val;
      if (!parseJsonStringToken(json, pos, val)) return false;
      out.strings[key] = std::move(val);
    } else if (json[pos] == '-' || (json[pos] >= '0' && json[pos] <= '9')) {
      double num = 0.0;
      if (!parseJsonNumberToken(json, pos, num)) return false;
      out.numbers[key] = num;
    } else {
      if (!skipJsonValue(json, pos)) return false;
    }
    skipJsonWs(json, pos);
    if (pos >= json.size()) return false;
    if (json[pos] == ',') {
      ++pos;
      continue;
    }
    if (json[pos] == '}') {
      return true;
    }
    return false;
  }
  return false;
}

uint64_t fnv1aUpdate(uint64_t hash, const void *data, size_t len) {
  const auto *bytes = static_cast<const uint8_t *>(data);
  for (size_t i = 0; i < len; ++i) {
    hash ^= static_cast<uint64_t>(bytes[i]);
    hash *= 1099511628211ULL;
  }
  return hash;
}

std::string sanitizeSlug(const std::string &raw, size_t maxLen = 28) {
  std::string out;
  out.reserve(std::min(raw.size(), maxLen));
  for (char c : raw) {
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
        (c >= '0' && c <= '9') || c == '_' || c == '-') {
      out.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(c))));
    } else if (c == '.' || c == ' ') {
      if (!out.empty() && out.back() != '_') out.push_back('_');
    }
    if (out.size() >= maxLen) break;
  }
  while (!out.empty() && out.back() == '_') out.pop_back();
  return out.empty() ? std::string("model") : out;
}

#ifdef _WIN32

void populateEpMetadataByName(EpPluginInfo &ep) {
  const std::string n = toLowerAscii(ep.epName);
  if (n.find("vitisai") != std::string::npos) {
    ep.id = "vitisai";
    ep.deviceType = "npu";
    ep.vendor = "AMD";
  } else if (n.find("openvino") != std::string::npos) {
    ep.id = "openvino";
    ep.deviceType = "npu";
    ep.vendor = "Intel";
  } else if (n.find("qnn") != std::string::npos) {
    ep.id = "qnn";
    ep.deviceType = "npu";
    ep.vendor = "Qualcomm";
  } else if (n.find("dml") != std::string::npos || n.find("directml") != std::string::npos) {
    ep.id = "directml";
    ep.deviceType = "gpu";
    ep.vendor = "Microsoft";
  } else if (n.find("amdgpu") != std::string::npos) {
    ep.id = "amdgpu";
    ep.deviceType = "gpu";
    ep.vendor = "AMD";
  } else if (n.find("migraphx") != std::string::npos) {
    ep.id = "migraphx";
    ep.deviceType = "gpu";
    ep.vendor = "AMD";
  } else if (n.find("tensorrt") != std::string::npos) {
    ep.id = "tensorrt_rtx";
    ep.deviceType = "gpu";
    ep.vendor = "NVIDIA";
  } else if (n.find("webgpu") != std::string::npos) {
    ep.id = "webgpu";
    ep.deviceType = "gpu";
    ep.vendor = "Microsoft";
  } else if (ep.id.empty()) {
    ep.id = sanitizeSlug(ep.epName, 20);
    if (ep.deviceType.empty()) ep.deviceType = "npu";
  }
}

std::string wideToUtf8Local(const std::wstring &w) {
  if (w.empty()) return {};
  const int needed = WideCharToMultiByte(
      CP_UTF8, 0, w.data(), static_cast<int>(w.size()), nullptr, 0, nullptr, nullptr);
  if (needed <= 0) return {};
  std::string out(static_cast<size_t>(needed), '\0');
  WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()),
                      out.data(), needed, nullptr, nullptr);
  return out;
}

std::wstring utf8ToWideLocal(const std::string &s) {
  if (s.empty()) return {};
  const int needed = MultiByteToWideChar(
      CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  if (needed <= 0) return {};
  std::wstring out(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()),
                      out.data(), needed);
  return out;
}

std::string winEnvLocal(const wchar_t *name) {
  const DWORD len = GetEnvironmentVariableW(name, nullptr, 0);
  if (len == 0) return {};
  std::wstring buf(len, L'\0');
  const DWORD written = GetEnvironmentVariableW(name, buf.data(), len);
  if (written == 0 || written >= len) return {};
  buf.resize(written);
  return wideToUtf8Local(buf);
}

std::string localAppDataRoot() {
  if (const std::string npuRoot = winEnvLocal(L"ZHEGUANG_NPU_ROOT");
      !npuRoot.empty()) {
    return npuRoot;
  }
  if (const std::string zgHome = winEnvLocal(L"ZHEGUANG_HOME");
      !zgHome.empty()) {
    return zgHome;
  }
  if (const std::string local = winEnvLocal(L"LOCALAPPDATA"); !local.empty()) {
    return pathToUtf8(utf8Path(local) / L"ZheGuang");
  }
  return homeDir();
}

std::string readRegSz(HKEY key, const wchar_t *valueName) {
  DWORD type = 0;
  DWORD bytes = 0;
  if (RegQueryValueExW(key, valueName, nullptr, &type, nullptr, &bytes) !=
          ERROR_SUCCESS ||
      (type != REG_SZ && type != REG_EXPAND_SZ) || bytes < sizeof(wchar_t)) {
    return {};
  }
  std::wstring buf(bytes / sizeof(wchar_t), L'\0');
  if (RegQueryValueExW(key, valueName, nullptr, &type,
                       reinterpret_cast<LPBYTE>(buf.data()), &bytes) !=
      ERROR_SUCCESS) {
    return {};
  }
  while (!buf.empty() && buf.back() == L'\0') buf.pop_back();
  return wideToUtf8Local(buf);
}

struct AppxPackageEntry {
  std::string fullName;
  std::string name;
  std::string version;
  std::string rootDir;
};

std::vector<AppxPackageEntry> enumerateInstalledAppxPackages(
    const std::vector<std::string> &namePrefixes) {
  std::vector<AppxPackageEntry> result;
  std::unordered_set<std::string> seenFullNames;

#if defined(_M_ARM64) || defined(__aarch64__)
  const std::string archTag = "_arm64_";
#else
  const std::string archTag = "_x64_";
#endif

  auto matchesPrefix = [&](const std::string &pkgFull) -> bool {
    const std::string lower = toLowerAscii(pkgFull);
    if (lower.find(archTag) == std::string::npos) return false;
    for (const auto &pref : namePrefixes) {
      if (lower.rfind(toLowerAscii(pref), 0) == 0) return true;
    }
    return false;
  };

  auto parseAndAdd = [&](const std::string &fullName, const std::string &rootDir) {
    if (fullName.empty() || rootDir.empty()) return;
    if (!seenFullNames.insert(fullName).second) return;
    AppxPackageEntry entry;
    entry.fullName = fullName;
    entry.rootDir = rootDir;
    const size_t u1 = fullName.find('_');
    if (u1 != std::string::npos) {
      entry.name = fullName.substr(0, u1);
      const size_t u2 = fullName.find('_', u1 + 1);
      if (u2 != std::string::npos) {
        entry.version = fullName.substr(u1 + 1, u2 - u1 - 1);
      }
    } else {
      entry.name = fullName;
    }
    result.push_back(std::move(entry));
  };

  // Source A: HKCU AppModel Repository Packages (fast, contains PackageRootFolder).
  {
    HKEY hRoot = nullptr;
    const wchar_t *subKey =
        L"Software\\Classes\\Local Settings\\Software\\Microsoft\\Windows\\"
        L"CurrentVersion\\AppModel\\Repository\\Packages";
    if (RegOpenKeyExW(HKEY_CURRENT_USER, subKey, 0, KEY_READ, &hRoot) ==
        ERROR_SUCCESS) {
      wchar_t nameBuf[512];
      for (DWORD i = 0;; ++i) {
        DWORD nameLen = 512;
        const LONG rc =
            RegEnumKeyExW(hRoot, i, nameBuf, &nameLen, nullptr, nullptr, nullptr, nullptr);
        if (rc == ERROR_NO_MORE_ITEMS) break;
        if (rc != ERROR_SUCCESS) continue;
        const std::string fullName = wideToUtf8Local(std::wstring(nameBuf, nameLen));
        if (!matchesPrefix(fullName)) continue;
        HKEY hPkg = nullptr;
        if (RegOpenKeyExW(hRoot, nameBuf, 0, KEY_READ, &hPkg) == ERROR_SUCCESS) {
          const std::string rootDir = readRegSz(hPkg, L"PackageRootFolder");
          RegCloseKey(hPkg);
          parseAndAdd(fullName, rootDir);
        }
      }
      RegCloseKey(hRoot);
    }
  }

  // Source B: HKLM AppxAllUserStore\Applications (fallback for machine-provisioned workloads).
  {
    HKEY hRoot = nullptr;
    const wchar_t *subKey =
        L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Appx\\"
        L"AppxAllUserStore\\Applications";
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, subKey, 0, KEY_READ, &hRoot) ==
        ERROR_SUCCESS) {
      wchar_t nameBuf[512];
      for (DWORD i = 0;; ++i) {
        DWORD nameLen = 512;
        const LONG rc =
            RegEnumKeyExW(hRoot, i, nameBuf, &nameLen, nullptr, nullptr, nullptr, nullptr);
        if (rc == ERROR_NO_MORE_ITEMS) break;
        if (rc != ERROR_SUCCESS) continue;
        const std::string fullName = wideToUtf8Local(std::wstring(nameBuf, nameLen));
        if (!matchesPrefix(fullName)) continue;
        HKEY hPkg = nullptr;
        if (RegOpenKeyExW(hRoot, nameBuf, 0, KEY_READ, &hPkg) == ERROR_SUCCESS) {
          const std::string manifestPath = readRegSz(hPkg, L"Path");
          RegCloseKey(hPkg);
          if (!manifestPath.empty()) {
            const std::string rootDir =
                pathToUtf8(utf8Path(manifestPath).parent_path());
            parseAndAdd(fullName, rootDir);
          }
        }
      }
      RegCloseKey(hRoot);
    }
  }

  std::sort(result.begin(), result.end(),
            [](const AppxPackageEntry &a, const AppxPackageEntry &b) {
              return parseVersionTuple(a.version) > parseVersionTuple(b.version);
            });
  return result;
}

std::string extractXmlTagValue(const std::string &xml, const std::string &tag) {
  const std::string open = "<" + tag + ">";
  const std::string close = "</" + tag + ">";
  const size_t s = xml.find(open);
  if (s == std::string::npos) return {};
  const size_t e = xml.find(close, s + open.size());
  if (e == std::string::npos) return {};
  return trim(xml.substr(s + open.size(), e - (s + open.size())));
}

std::string extractXmlAttrValue(const std::string &xml, const std::string &attr) {
  const std::string needle = attr + "=\"";
  const size_t s = xml.find(needle);
  if (s == std::string::npos) return {};
  const size_t e = xml.find('"', s + needle.size());
  if (e == std::string::npos) return {};
  return xml.substr(s + needle.size(), e - (s + needle.size()));
}

std::string extractAppxExtensionBlock(const std::string &manifest, size_t extPos) {
  const size_t openStart = manifest.rfind('<', extPos);
  if (openStart == std::string::npos || openStart + 1 >= manifest.size()) {
    return manifest.substr(extPos);
  }
  size_t nameEnd = openStart + 1;
  while (nameEnd < manifest.size()) {
    const char c = manifest[nameEnd];
    if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '>' || c == '/') {
      break;
    }
    ++nameEnd;
  }
  const std::string tagName = manifest.substr(openStart + 1, nameEnd - (openStart + 1));
  if (tagName.empty() || tagName[0] == '/' || tagName[0] == '!' || tagName[0] == '?') {
    return manifest.substr(extPos);
  }

  auto findTagCloseGt = [&](size_t from) -> size_t {
    char quote = '\0';
    for (size_t i = from; i < manifest.size(); ++i) {
      const char c = manifest[i];
      if (quote != '\0') {
        if (c == quote) quote = '\0';
      } else if (c == '"' || c == '\'') {
        quote = c;
      } else if (c == '>') {
        return i;
      }
    }
    return std::string::npos;
  };

  const size_t openGt = findTagCloseGt(nameEnd);
  if (openGt == std::string::npos) return manifest.substr(openStart);
  if (openGt > openStart && manifest[openGt - 1] == '/') {
    return manifest.substr(openStart, openGt - openStart + 1);
  }

  int depth = 1;
  size_t pos = openGt + 1;
  while (pos < manifest.size()) {
    const size_t lt = manifest.find('<', pos);
    if (lt == std::string::npos || lt + 1 >= manifest.size()) break;
    if (manifest.compare(lt, 4, "<!--") == 0) {
      const size_t endComment = manifest.find("-->", lt + 4);
      if (endComment == std::string::npos) break;
      pos = endComment + 3;
      continue;
    }
    if (manifest.compare(lt, 9, "<![CDATA[") == 0) {
      const size_t endCdata = manifest.find("]]>", lt + 9);
      if (endCdata == std::string::npos) break;
      pos = endCdata + 3;
      continue;
    }
    if (manifest[lt + 1] == '/') {
      const size_t afterName = lt + 2 + tagName.size();
      if (afterName <= manifest.size() &&
          manifest.compare(lt + 2, tagName.size(), tagName) == 0 &&
          (afterName == manifest.size() || manifest[afterName] == '>' ||
           manifest[afterName] == ' ' || manifest[afterName] == '\t' ||
           manifest[afterName] == '\r' || manifest[afterName] == '\n')) {
        const size_t closeGt = manifest.find('>', afterName);
        if (closeGt == std::string::npos) break;
        --depth;
        if (depth == 0) {
          return manifest.substr(openStart, closeGt - openStart + 1);
        }
        pos = closeGt + 1;
        continue;
      }
    } else if (manifest[lt + 1] != '!' && manifest[lt + 1] != '?') {
      const size_t afterName = lt + 1 + tagName.size();
      if (afterName <= manifest.size() &&
          manifest.compare(lt + 1, tagName.size(), tagName) == 0 &&
          (afterName == manifest.size() || manifest[afterName] == '>' ||
           manifest[afterName] == '/' || manifest[afterName] == ' ' ||
           manifest[afterName] == '\t' || manifest[afterName] == '\r' ||
           manifest[afterName] == '\n')) {
        const size_t nestedGt = findTagCloseGt(afterName);
        if (nestedGt == std::string::npos) break;
        if (manifest[nestedGt - 1] != '/') ++depth;
        pos = nestedGt + 1;
        continue;
      }
    }
    pos = lt + 1;
  }
  return manifest.substr(openStart);
}

// Native Win32 NTFS directory junction creation (no admin required, no console flash).
struct ReparseMountPointBuffer {
  DWORD ReparseTag;
  WORD ReparseDataLength;
  WORD Reserved;
  WORD SubstituteNameOffset;
  WORD SubstituteNameLength;
  WORD PrintNameOffset;
  WORD PrintNameLength;
  WCHAR PathBuffer[1];
};

std::wstring normalizeJunctionTargetPath(const std::wstring &raw) {
  std::wstring s = raw;
  if (s.rfind(L"\\\\?\\UNC\\", 0) == 0) {
    s = L"\\\\" + s.substr(8);
  } else if (s.rfind(L"\\??\\UNC\\", 0) == 0) {
    s = L"\\\\" + s.substr(8);
  } else if (s.rfind(L"\\\\?\\", 0) == 0) {
    s = s.substr(4);
  } else if (s.rfind(L"\\??\\", 0) == 0) {
    s = s.substr(4);
  }
  while (s.size() > 3 && (s.back() == L'\\' || s.back() == L'/')) {
    s.pop_back();
  }
  return s;
}

bool readJunctionTarget(const std::wstring &junctionDir, std::wstring &outTarget) {
  HANDLE h = CreateFileW(
      junctionDir.c_str(), 0,
      FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr,
      OPEN_EXISTING,
      FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  std::vector<uint8_t> buf(MAXIMUM_REPARSE_DATA_BUFFER_SIZE, 0);
  DWORD bytesReturned = 0;
  const BOOL ok = DeviceIoControl(h, FSCTL_GET_REPARSE_POINT, nullptr, 0,
                                  buf.data(), static_cast<DWORD>(buf.size()),
                                  &bytesReturned, nullptr);
  CloseHandle(h);
  const size_t headerSize = offsetof(ReparseMountPointBuffer, PathBuffer);
  if (!ok || bytesReturned < headerSize) return false;
  const auto *rp = reinterpret_cast<const ReparseMountPointBuffer *>(buf.data());
  if (rp->ReparseTag != IO_REPARSE_TAG_MOUNT_POINT) return false;

  const size_t totalBytes = static_cast<size_t>(bytesReturned);
  auto extractWideSlice = [&](WORD byteOffset, WORD byteLen,
                              std::wstring &dst) -> bool {
    if (byteLen == 0) return false;
    if ((byteOffset % sizeof(wchar_t)) != 0 ||
        (byteLen % sizeof(wchar_t)) != 0) {
      return false;
    }
    const size_t start = headerSize + static_cast<size_t>(byteOffset);
    const size_t len = static_cast<size_t>(byteLen);
    if (start > totalBytes || len > totalBytes - start) {
      return false;
    }
    const auto *ptr = reinterpret_cast<const wchar_t *>(buf.data() + start);
    dst.assign(ptr, len / sizeof(wchar_t));
    return !dst.empty();
  };

  std::wstring extracted;
  if (extractWideSlice(rp->PrintNameOffset, rp->PrintNameLength, extracted)) {
    outTarget = normalizeJunctionTargetPath(extracted);
    return !outTarget.empty();
  }
  if (extractWideSlice(rp->SubstituteNameOffset, rp->SubstituteNameLength,
                       extracted)) {
    outTarget = normalizeJunctionTargetPath(extracted);
    return !outTarget.empty();
  }
  return false;
}

bool createNtfsJunction(const std::wstring &junctionDir,
                        const std::wstring &targetDir) {
  const std::wstring cleanTarget = normalizeJunctionTargetPath(targetDir);
  if (cleanTarget.empty()) return false;

  const std::wstring subName =
      (cleanTarget.rfind(L"\\\\", 0) == 0)
          ? (L"\\??\\UNC\\" + cleanTarget.substr(2))
          : (L"\\??\\" + cleanTarget);
  const std::wstring printName = cleanTarget;

  const size_t subBytesSz = subName.size() * sizeof(wchar_t);
  const size_t printBytesSz = printName.size() * sizeof(wchar_t);
  const size_t headerSize = offsetof(ReparseMountPointBuffer, PathBuffer);
  const size_t pathBufBytes =
      subBytesSz + sizeof(wchar_t) + printBytesSz + sizeof(wchar_t);
  const size_t totalBytes = headerSize + pathBufBytes;
  const size_t reparseDataLen =
      (headerSize - offsetof(ReparseMountPointBuffer, SubstituteNameOffset)) +
      pathBufBytes;
  if (subBytesSz > 0xFFFFu || printBytesSz > 0xFFFFu ||
      subBytesSz + sizeof(wchar_t) > 0xFFFFu || reparseDataLen > 0xFFFFu ||
      totalBytes > MAXIMUM_REPARSE_DATA_BUFFER_SIZE) {
    return false;
  }

  const DWORD attrs = GetFileAttributesW(junctionDir.c_str());
  if (attrs != INVALID_FILE_ATTRIBUTES) {
    if ((attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0) {
      std::wstring existingTarget;
      if (readJunctionTarget(junctionDir, existingTarget)) {
        if (_wcsicmp(existingTarget.c_str(), cleanTarget.c_str()) == 0) {
          return true;  // Already points to exact target!
        }
      }
      RemoveDirectoryW(junctionDir.c_str());
    } else {
      return false;  // Real non-junction directory exists; do not clobber.
    }
  }

  ensureDir(pathToUtf8(fs::path(junctionDir).parent_path()));
  bool createdDir = false;
  if (CreateDirectoryW(junctionDir.c_str(), nullptr)) {
    createdDir = true;
  } else {
    const DWORD err = GetLastError();
    if (err != ERROR_ALREADY_EXISTS) return false;
    std::wstring existingTarget;
    if (readJunctionTarget(junctionDir, existingTarget) &&
        _wcsicmp(existingTarget.c_str(), cleanTarget.c_str()) == 0) {
      return true;
    }
  }

  HANDLE h = CreateFileW(
      junctionDir.c_str(), GENERIC_WRITE,
      FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr,
      OPEN_EXISTING,
      FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
  if (h == INVALID_HANDLE_VALUE) {
    if (createdDir) RemoveDirectoryW(junctionDir.c_str());
    return false;
  }

  const WORD subBytes = static_cast<WORD>(subBytesSz);
  const WORD printBytes = static_cast<WORD>(printBytesSz);
  std::vector<uint8_t> raw(totalBytes, 0);
  auto *rp = reinterpret_cast<ReparseMountPointBuffer *>(raw.data());
  rp->ReparseTag = IO_REPARSE_TAG_MOUNT_POINT;
  rp->ReparseDataLength = static_cast<WORD>(reparseDataLen);
  rp->Reserved = 0;
  rp->SubstituteNameOffset = 0;
  rp->SubstituteNameLength = subBytes;
  rp->PrintNameOffset = static_cast<WORD>(subBytes + sizeof(wchar_t));
  rp->PrintNameLength = printBytes;
  std::memcpy(rp->PathBuffer, subName.data(), subBytes);
  std::memcpy(reinterpret_cast<uint8_t *>(rp->PathBuffer) + rp->PrintNameOffset,
              printName.data(), printBytes);

  DWORD returned = 0;
  const BOOL ok = DeviceIoControl(h, FSCTL_SET_REPARSE_POINT, raw.data(),
                                  static_cast<DWORD>(raw.size()), nullptr, 0,
                                  &returned, nullptr);
  CloseHandle(h);
  if (!ok) {
    if (createdDir) {
      RemoveDirectoryW(junctionDir.c_str());
    } else {
      std::wstring existingTarget;
      if (readJunctionTarget(junctionDir, existingTarget) &&
          _wcsicmp(existingTarget.c_str(), cleanTarget.c_str()) == 0) {
        return true;
      }
    }
    return false;
  }
  return true;
}

// WinML Flat-C Catalog ABI (matches Microsoft.Windows.AI.MachineLearning.dll / WinMLEpCatalog.h)
struct WinMLEpInfoC {
  const char *name;
  const char *version;
  const char *packageFamilyName;
  const char *libraryPath;
  const char *packageRootPath;
  int readyState;     // 0=Ready, 1=NotReady, 2=NotPresent
  int certification;  // 0=Unknown, 1=Certified, 2=Uncertified
};

using WinMLEpEnumCallbackFn = BOOL(CALLBACK *)(void *ep,
                                               const WinMLEpInfoC *info,
                                               void *context);
using WinMLEpCatalogCreateFn = HRESULT(STDAPICALLTYPE *)(void **catalog);
using WinMLEpCatalogReleaseFn = void(STDAPICALLTYPE *)(void *catalog);
using WinMLEpCatalogEnumProvidersFn =
    HRESULT(STDAPICALLTYPE *)(void *catalog, WinMLEpEnumCallbackFn cb, void *ctx);

struct WinMlEnumCtx {
  std::vector<EpPluginInfo> *out = nullptr;
};

BOOL CALLBACK onWinMlProvider(void * /*ep*/, const WinMLEpInfoC *info, void *ctx) {
  if (!info || !info->name || !ctx) return TRUE;
  auto *c = static_cast<WinMlEnumCtx *>(ctx);
  EpPluginInfo ep;
  ep.epName = info->name;
  ep.version = info->version ? info->version : "";
  ep.libraryPath = info->libraryPath ? info->libraryPath : "";
  ep.source = "winml_catalog";
  ep.certified = (info->certification == 1);
  ep.available = false;
  if (info->readyState == 0 && !ep.libraryPath.empty()) {
    std::error_code ec;
    ep.available = fs::is_regular_file(utf8Path(ep.libraryPath), ec) && !ec;
  }
  populateEpMetadataByName(ep);
  c->out->push_back(std::move(ep));
  return TRUE;
}

void discoverFromWinMlCatalog(std::vector<EpPluginInfo> &out) {
  // Locate already-installed OS-signed WinML / WinAppRuntime packages only
  // (never load unverified user-dir Microsoft.Windows.AI.MachineLearning.dll during probe).
  std::vector<std::string> candidateDlls;
  const auto winmlPkgs = enumerateInstalledAppxPackages(
      {"WindowsWorkload.WinMLShared.", "Microsoft.WindowsAppRuntime.2",
       "Microsoft.WindowsAppRuntime.1.8"});
  for (const auto &pkg : winmlPkgs) {
    const fs::path dll =
        utf8Path(pkg.rootDir) / L"Microsoft.Windows.AI.MachineLearning.dll";
    std::error_code ec;
    if (fs::is_regular_file(dll, ec) && !ec) {
      candidateDlls.push_back(pathToUtf8(dll));
    }
  }

  for (const auto &dllPath : candidateDlls) {
    HMODULE mod = LoadLibraryExW(
        utf8ToWideLocal(dllPath).c_str(), nullptr,
        LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    if (!mod) continue;
    auto createFn = reinterpret_cast<WinMLEpCatalogCreateFn>(
        GetProcAddress(mod, "WinMLEpCatalogCreate"));
    auto releaseFn = reinterpret_cast<WinMLEpCatalogReleaseFn>(
        GetProcAddress(mod, "WinMLEpCatalogRelease"));
    auto enumFn = reinterpret_cast<WinMLEpCatalogEnumProvidersFn>(
        GetProcAddress(mod, "WinMLEpCatalogEnumProviders"));
    if (!createFn || !releaseFn || !enumFn) {
      FreeLibrary(mod);
      continue;
    }

    const HRESULT coHr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const bool didCoInit = (coHr == S_OK || coHr == S_FALSE);

    void *catalog = nullptr;
    bool enumerated = false;
    if (SUCCEEDED(createFn(&catalog)) && catalog != nullptr) {
      WinMlEnumCtx ctx{&out};
      if (SUCCEEDED(enumFn(catalog, &onWinMlProvider, &ctx))) {
        enumerated = true;
      }
      releaseFn(catalog);
    }
    if (didCoInit) CoUninitialize();
    FreeLibrary(mod);
    if (enumerated) break;
  }
}

void discoverFromAppxWorkloads(std::vector<EpPluginInfo> &out) {
  const auto epPkgs = enumerateInstalledAppxPackages(
      {"WindowsWorkload.EP.", "Microsoft.Windows.AI.ExecutionProvider.",
       "MicrosoftCorporationII.WinML."});
  for (const auto &pkg : epPkgs) {
    const std::string manifest =
        readFile(pathToUtf8(utf8Path(pkg.rootDir) / L"AppxManifest.xml"));
    if (manifest.empty()) continue;

    // Prefer standalone Plugin EP v2 ("com.microsoft.windowsmlruntime.osexecutionprovider.2")
    // over legacy v1 shim ("com.microsoft.windowsmlruntime.osexecutionprovider").
    size_t extPos =
        manifest.find("com.microsoft.windowsmlruntime.osexecutionprovider.2");
    if (extPos == std::string::npos) {
      extPos =
          manifest.find("com.microsoft.windowsmlruntime.osexecutionprovider");
    }
    if (extPos == std::string::npos) continue;

    const std::string block = extractAppxExtensionBlock(manifest, extPos);

    const std::string publicFolder = extractXmlAttrValue(block, "PublicFolder");
    const std::string providerName = extractXmlTagValue(block, "ProviderName");
    const std::string providerPath = extractXmlTagValue(block, "ProviderPath");
    if (providerName.empty() || providerPath.empty()) continue;

    // Reject absolute or drive-qualified manifest paths before joining.
    auto isUnsafeRelPart = [](const std::string &p) -> bool {
      if (p.empty()) return false;
      if (p[0] == '/' || p[0] == '\\' || p.find(':') != std::string::npos) {
        return true;
      }
      return utf8Path(p).is_absolute();
    };
    if (isUnsafeRelPart(publicFolder) || isUnsafeRelPart(providerPath)) {
      continue;
    }

    fs::path fullDll = utf8Path(pkg.rootDir);
    if (!publicFolder.empty()) fullDll /= utf8Path(publicFolder);
    fullDll /= utf8Path(providerPath);

    const std::string fullDllUtf8 = pathToUtf8(fullDll);
    if (!isPathStrictlyContainedIn(fullDllUtf8, pkg.rootDir)) continue;

    std::error_code ec;
    if (!fs::is_regular_file(fullDll, ec) || ec) continue;

    EpPluginInfo ep;
    ep.epName = providerName;
    ep.version = pkg.version;
    ep.libraryPath = fullDllUtf8;
    ep.source = "appx_workload";
    ep.certified = true;
    ep.available = true;
    populateEpMetadataByName(ep);
    out.push_back(std::move(ep));
  }
}

void discoverFromUserEpDir(std::vector<EpPluginInfo> &out) {
  const fs::path root = utf8Path(userEpDir());
  std::error_code ec;
  if (!fs::is_directory(root, ec) || ec) return;

  struct KnownFile {
    const char *filename;
    const char *epName;
  };
  static constexpr KnownFile kKnownFiles[] = {
      {"onnxruntime_vitisai_ep.dll", "VitisAIExecutionProvider"},
      {"onnxruntime_providers_openvino.dll", "OpenVINOExecutionProvider"},
      {"openvino_ep.dll", "OpenVINOExecutionProvider"},
      {"onnxruntime_providers_qnn.dll", "QNNExecutionProvider"},
      {"qnn_ep.dll", "QNNExecutionProvider"},
      {"onnxruntime_providers_tensorrt_rtx.dll", "NvTensorRtRtxExecutionProvider"},
      {"nv_tensorrt_rtx_ep.dll", "NvTensorRtRtxExecutionProvider"},
  };

  fs::recursive_directory_iterator it(
      root, fs::directory_options::skip_permission_denied, ec);
  fs::recursive_directory_iterator end;
  for (; !ec && it != end; it.increment(ec)) {
    if (it.depth() > 3) {
      it.disable_recursion_pending();
      continue;
    }
    if (!it->is_regular_file(ec) || ec) continue;
    const std::string fname = toLowerAscii(pathToUtf8(it->path().filename()));
    for (const auto &kf : kKnownFiles) {
      if (fname == kf.filename) {
        EpPluginInfo ep;
        ep.epName = kf.epName;
        ep.libraryPath = pathToUtf8(it->path());
        ep.resolvedLibraryPath = ep.libraryPath;
        ep.source = "user_dir";
        ep.certified = false;
        ep.available = true;
        populateEpMetadataByName(ep);
        out.push_back(std::move(ep));
        break;
      }
    }
  }
}

#endif  // _WIN32

// Stream-based protobuf varint & wire helpers (zero full-file weight reads).
bool readStreamVarint(std::istream &in, uint64_t &outVal, uint64_t &bytesRead) {
  uint64_t res = 0;
  int shift = 0;
  bytesRead = 0;
  while (shift < 64) {
    char ch = 0;
    if (!in.get(ch)) return false;
    ++bytesRead;
    const uint8_t b = static_cast<uint8_t>(ch);
    res |= static_cast<uint64_t>(b & 0x7Fu) << shift;
    if ((b & 0x80u) == 0) {
      outVal = res;
      return true;
    }
    shift += 7;
  }
  return false;
}

bool skipStreamField(std::istream &in, uint32_t wire, uint64_t limitEnd) {
  const auto curRaw = in.tellg();
  if (curRaw < 0) return false;
  const auto curPos = static_cast<uint64_t>(curRaw);
  if (curPos >= limitEnd) return false;
  if (wire == 0) {
    uint64_t v = 0, n = 0;
    if (!readStreamVarint(in, v, n)) return false;
    const auto afterRaw = in.tellg();
    return afterRaw >= 0 && static_cast<uint64_t>(afterRaw) <= limitEnd;
  }
  if (wire == 1) {
    if (limitEnd - curPos < 8) return false;
    in.seekg(8, std::ios::cur);
    return static_cast<bool>(in);
  }
  if (wire == 5) {
    if (limitEnd - curPos < 4) return false;
    in.seekg(4, std::ios::cur);
    return static_cast<bool>(in);
  }
  if (wire == 2) {
    uint64_t len = 0, n = 0;
    if (!readStreamVarint(in, len, n)) return false;
    const auto afterRaw = in.tellg();
    if (afterRaw < 0) return false;
    const auto afterLen = static_cast<uint64_t>(afterRaw);
    if (afterLen > limitEnd || len > limitEnd - afterLen) return false;
    in.seekg(static_cast<std::streamoff>(len), std::ios::cur);
    return static_cast<bool>(in);
  }
  return false;
}

bool readBufVarint(const uint8_t *buf, size_t end, size_t &pos, uint64_t &out) {
  uint64_t res = 0;
  int shift = 0;
  while (pos < end && shift < 64) {
    const uint8_t b = buf[pos++];
    res |= static_cast<uint64_t>(b & 0x7Fu) << shift;
    if ((b & 0x80u) == 0) {
      out = res;
      return true;
    }
    shift += 7;
  }
  return false;
}

bool skipBufField(const uint8_t *buf, size_t end, size_t &pos, uint32_t wire) {
  if (wire == 0) {
    uint64_t v = 0;
    return readBufVarint(buf, end, pos, v);
  }
  if (wire == 1) {
    if (pos + 8 > end) return false;
    pos += 8;
    return true;
  }
  if (wire == 5) {
    if (pos + 4 > end) return false;
    pos += 4;
    return true;
  }
  if (wire == 2) {
    uint64_t len = 0;
    if (!readBufVarint(buf, end, pos, len)) return false;
    if (len > end - pos) return false;
    pos += static_cast<size_t>(len);
    return true;
  }
  return false;
}

bool parseValueInfoProto(const uint8_t *buf, size_t len, ModelInputInfo &out) {
  size_t pos = 0;
  bool hasTensorType = false;
  while (pos < len) {
    uint64_t tag = 0;
    if (!readBufVarint(buf, len, pos, tag)) return false;
    const uint64_t fn = tag >> 3;
    const uint32_t wire = static_cast<uint32_t>(tag & 0x07u);
    if (fn == 1 && wire == 2) {
      uint64_t slen = 0;
      if (!readBufVarint(buf, len, pos, slen) || slen > len - pos) return false;
      out.name.assign(reinterpret_cast<const char *>(buf + pos),
                      static_cast<size_t>(slen));
      pos += static_cast<size_t>(slen);
    } else if (fn == 2 && wire == 2) {
      // TypeProto
      uint64_t tlen = 0;
      if (!readBufVarint(buf, len, pos, tlen) || tlen > len - pos) return false;
      size_t tp = pos;
      const size_t tend = pos + static_cast<size_t>(tlen);
      while (tp < tend) {
        uint64_t ttag = 0;
        if (!readBufVarint(buf, tend, tp, ttag)) break;
        const uint64_t tfn = ttag >> 3;
        const uint32_t tw = static_cast<uint32_t>(ttag & 0x07u);
        if (tfn == 1 && tw == 2) {
          // TypeProto.Tensor
          hasTensorType = true;
          uint64_t mlen = 0;
          if (!readBufVarint(buf, tend, tp, mlen) || mlen > tend - tp) break;
          size_t mp = tp;
          const size_t mend = tp + static_cast<size_t>(mlen);
          while (mp < mend) {
            uint64_t mtag = 0;
            if (!readBufVarint(buf, mend, mp, mtag)) break;
            const uint64_t mfn = mtag >> 3;
            const uint32_t mw = static_cast<uint32_t>(mtag & 0x07u);
            if (mfn == 1 && mw == 0) {
              uint64_t et = 0;
              if (readBufVarint(buf, mend, mp, et)) {
                out.elemType = static_cast<int32_t>(et);
              }
            } else if (mfn == 2 && mw == 2) {
              // TensorShapeProto
              uint64_t shlen = 0;
              if (!readBufVarint(buf, mend, mp, shlen) || shlen > mend - mp) break;
              size_t sp = mp;
              const size_t send = mp + static_cast<size_t>(shlen);
              while (sp < send) {
                uint64_t stag = 0;
                if (!readBufVarint(buf, send, sp, stag)) break;
                const uint64_t sfn = stag >> 3;
                const uint32_t sw = static_cast<uint32_t>(stag & 0x07u);
                if (sfn == 1 && sw == 2) {
                  // Dimension
                  uint64_t dlen = 0;
                  if (!readBufVarint(buf, send, sp, dlen) || dlen > send - sp) break;
                  size_t dp = sp;
                  const size_t dend = sp + static_cast<size_t>(dlen);
                  int64_t dimVal = -1;
                  while (dp < dend) {
                    uint64_t dtag = 0;
                    if (!readBufVarint(buf, dend, dp, dtag)) break;
                    const uint64_t dfn = dtag >> 3;
                    const uint32_t dw = static_cast<uint32_t>(dtag & 0x07u);
                    if (dfn == 1 && dw == 0) {
                      uint64_t dv = 0;
                      if (readBufVarint(buf, dend, dp, dv)) {
                        dimVal = static_cast<int64_t>(dv);
                      }
                    } else if (dfn == 2 && dw == 2) {
                      dimVal = -1;  // dim_param (symbolic)
                      if (!skipBufField(buf, dend, dp, dw)) break;
                    } else {
                      if (!skipBufField(buf, dend, dp, dw)) break;
                    }
                  }
                  out.dims.push_back(dimVal);
                  sp = dend;
                } else {
                  if (!skipBufField(buf, send, sp, sw)) break;
                }
              }
              mp = send;
            } else {
              if (!skipBufField(buf, mend, mp, mw)) break;
            }
          }
          tp = mend;
        } else {
          if (!skipBufField(buf, tend, tp, tw)) break;
        }
      }
      pos = tend;
    } else {
      if (!skipBufField(buf, len, pos, wire)) return false;
    }
  }
  return !out.name.empty() && hasTensorType;
}

#if ZG_NPU_HAS_ORT_C_API
struct DynamicOrtHandle {
#ifdef _WIN32
  HMODULE dll = nullptr;
#else
  void *dll = nullptr;
#endif
  const OrtApi *api = nullptr;
  std::string version;
  uint32_t maxApiVersion = 0;

  ~DynamicOrtHandle() { close(); }

  void close() {
    api = nullptr;
#ifdef _WIN32
    if (dll) {
      FreeLibrary(dll);
      dll = nullptr;
    }
#else
    if (dll) {
      dlclose(dll);
      dll = nullptr;
    }
#endif
  }

  bool load() {
    if (api != nullptr) return true;
    using GetApiBaseFn = const OrtApiBase *(ORT_API_CALL *)();
#ifdef _WIN32
    std::vector<fs::path> candidates;
    wchar_t exeBuf[MAX_PATH] = {};
    if (GetModuleFileNameW(nullptr, exeBuf, MAX_PATH) > 0) {
      candidates.push_back(fs::path(exeBuf).parent_path() / L"onnxruntime.dll");
    }
    candidates.push_back(utf8Path(guessModelsDir()) / L"onnxruntime.dll");
    candidates.push_back(fs::path(L"onnxruntime.dll"));
    for (const auto &cand : candidates) {
      HMODULE mod = LoadLibraryW(cand.c_str());
      if (!mod) continue;
      auto fn = reinterpret_cast<GetApiBaseFn>(GetProcAddress(mod, "OrtGetApiBase"));
      if (!fn) {
        FreeLibrary(mod);
        continue;
      }
      const OrtApiBase *base = fn();
      if (!base) {
        FreeLibrary(mod);
        continue;
      }
      const OrtApi *resolved = base->GetApi(ORT_API_VERSION);
      if (!resolved) {
        FreeLibrary(mod);
        continue;
      }
      dll = mod;
      api = resolved;
      if (const char *vs = base->GetVersionString()) {
        version = vs;
      }
      // Derive max API version cleanly from version string ("1.<minor>...") to avoid noisy ORT stderr logs.
      maxApiVersion = ORT_API_VERSION;
      const size_t dot1 = version.find('.');
      if (dot1 != std::string::npos) {
        const size_t dot2 = version.find('.', dot1 + 1);
        const std::string minorStr =
            dot2 == std::string::npos ? version.substr(dot1 + 1)
                                      : version.substr(dot1 + 1, dot2 - dot1 - 1);
        const unsigned long minor = std::strtoul(minorStr.c_str(), nullptr, 10);
        if (minor >= ORT_API_VERSION && minor <= 64 &&
            base->GetApi(static_cast<uint32_t>(minor)) != nullptr) {
          maxApiVersion = static_cast<uint32_t>(minor);
        }
      }
      return true;
    }
    return false;
#else
    std::vector<std::string> candidates;
#ifdef __APPLE__
    candidates.push_back("@executable_path/../Frameworks/libonnxruntime.dylib");
    candidates.push_back(pathToUtf8(utf8Path(guessModelsDir()) / "libonnxruntime.dylib"));
    candidates.push_back("libonnxruntime.dylib");
    candidates.push_back("/opt/homebrew/lib/libonnxruntime.dylib");
    candidates.push_back("/usr/local/lib/libonnxruntime.dylib");
#else
    candidates.push_back(systemSharedDir() + "/rerank/libonnxruntime.so");
    candidates.push_back(pathToUtf8(utf8Path(sharedDir()) / "rerank" / "libonnxruntime.so"));
    candidates.push_back(pathToUtf8(utf8Path(guessModelsDir()) / "libonnxruntime.so"));
    candidates.push_back("libonnxruntime.so.1");
    candidates.push_back("libonnxruntime.so");
#endif
    for (const auto &cand : candidates) {
      void *mod = dlopen(cand.c_str(), RTLD_NOW | RTLD_LOCAL);
      if (!mod) continue;
      auto fn = reinterpret_cast<GetApiBaseFn>(dlsym(mod, "OrtGetApiBase"));
      if (!fn) {
        dlclose(mod);
        continue;
      }
      const OrtApiBase *base = fn();
      const OrtApi *resolved = base ? base->GetApi(ORT_API_VERSION) : nullptr;
      if (!resolved) {
        dlclose(mod);
        continue;
      }
      dll = mod;
      api = resolved;
      if (const char *vs = base->GetVersionString()) version = vs;
      maxApiVersion = ORT_API_VERSION;
      const size_t dot1 = version.find('.');
      if (dot1 != std::string::npos) {
        const size_t dot2 = version.find('.', dot1 + 1);
        const std::string minorStr =
            dot2 == std::string::npos ? version.substr(dot1 + 1)
                                      : version.substr(dot1 + 1, dot2 - dot1 - 1);
        const unsigned long minor = std::strtoul(minorStr.c_str(), nullptr, 10);
        if (minor >= ORT_API_VERSION && minor <= 64 &&
            base->GetApi(static_cast<uint32_t>(minor)) != nullptr) {
          maxApiVersion = static_cast<uint32_t>(minor);
        }
      }
      return true;
    }
    return false;
#endif
  }
};

struct ScopedCwdGuard {
  fs::path prev;
  bool changed = false;
  explicit ScopedCwdGuard(const std::string &targetDir) {
    if (targetDir.empty()) return;
    ensureDir(targetDir);
    std::error_code ec;
    prev = fs::current_path(ec);
    if (ec) return;
    fs::current_path(utf8Path(targetDir), ec);
    changed = !ec;
  }
  ~ScopedCwdGuard() {
    if (changed) {
      std::error_code ec;
      fs::current_path(prev, ec);
    }
  }
};

struct SyntheticInputBuffers {
  std::vector<std::string> inputNames;
  std::vector<std::string> outputNames;
  std::vector<std::vector<uint8_t>> rawData;
  std::vector<std::vector<int64_t>> shapes;
  std::vector<ONNXTensorElementDataType> elemTypes;
};

bool buildSyntheticInputs(const OrtApi *api, OrtSession *sess,
                          SyntheticInputBuffers &out, std::string &errOut) {
  OrtAllocator *alloc = nullptr;
  if (OrtStatus *st = api->GetAllocatorWithDefaultOptions(&alloc);
      st != nullptr || !alloc) {
    if (st) {
      errOut = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    return false;
  }
  size_t nIn = 0, nOut = 0;
  if (OrtStatus *st = api->SessionGetInputCount(sess, &nIn); st != nullptr) {
    errOut = api->GetErrorMessage(st);
    api->ReleaseStatus(st);
    return false;
  }
  if (OrtStatus *st = api->SessionGetOutputCount(sess, &nOut); st != nullptr) {
    errOut = api->GetErrorMessage(st);
    api->ReleaseStatus(st);
    return false;
  }

  for (size_t i = 0; i < nIn; ++i) {
    char *name = nullptr;
    if (OrtStatus *st = api->SessionGetInputName(sess, i, alloc, &name);
        st != nullptr || !name) {
      if (st) {
        errOut = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
      }
      return false;
    }
    std::string inName(name);
    if (OrtStatus *fst = api->AllocatorFree(alloc, name)) api->ReleaseStatus(fst);

    OrtTypeInfo *ti = nullptr;
    if (OrtStatus *st = api->SessionGetInputTypeInfo(sess, i, &ti);
        st != nullptr || !ti) {
      if (st) {
        errOut = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
      }
      return false;
    }
    const OrtTensorTypeAndShapeInfo *tti = nullptr;
    if (OrtStatus *st = api->CastTypeInfoToTensorInfo(ti, &tti);
        st != nullptr || !tti) {
      if (st) {
        errOut = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
      }
      api->ReleaseTypeInfo(ti);
      return false;
    }
    ONNXTensorElementDataType et = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
    if (OrtStatus *st = api->GetTensorElementType(tti, &et); st != nullptr) {
      api->ReleaseStatus(st);
    }
    size_t nd = 0;
    if (OrtStatus *st = api->GetDimensionsCount(tti, &nd); st != nullptr) {
      api->ReleaseStatus(st);
    }
    std::vector<int64_t> dims(nd, 1);
    if (nd > 0) {
      if (OrtStatus *st = api->GetDimensions(tti, dims.data(), nd);
          st != nullptr) {
        api->ReleaseStatus(st);
      }
    }
    api->ReleaseTypeInfo(ti);

    size_t elemCount = 1;
    for (size_t d = 0; d < dims.size(); ++d) {
      if (dims[d] <= 0) dims[d] = (d == 0 ? 1 : 16);
      elemCount *= static_cast<size_t>(dims[d]);
    }

    std::vector<uint8_t> buf;
    if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
      buf.resize(elemCount * sizeof(float));
      auto *p = reinterpret_cast<float *>(buf.data());
      for (size_t k = 0; k < elemCount; ++k) {
        // Deterministic pseudo-random values in [-0.25, 0.25]
        const uint32_t h = static_cast<uint32_t>((k * 2654435761u + i * 97u) & 0xFFFFu);
        p[k] = (static_cast<float>(h) / 65535.0f - 0.5f) * 0.5f;
      }
    } else if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64) {
      buf.resize(elemCount * sizeof(int64_t));
      auto *p = reinterpret_cast<int64_t *>(buf.data());
      const bool isMask = icaseContains(inName, "mask");
      const bool isType = icaseContains(inName, "type");
      for (size_t k = 0; k < elemCount; ++k) {
        p[k] = isType ? 0 : (isMask ? 1 : static_cast<int64_t>((k % 50) + 101));
      }
    } else if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32) {
      buf.resize(elemCount * sizeof(int32_t));
      auto *p = reinterpret_cast<int32_t *>(buf.data());
      for (size_t k = 0; k < elemCount; ++k) p[k] = 1;
    } else if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL) {
      buf.resize(elemCount, 1);
    } else if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT16) {
      buf.resize(elemCount * 2, 0);
    } else {
      buf.resize(elemCount * 4, 0);
    }

    out.inputNames.push_back(std::move(inName));
    out.rawData.push_back(std::move(buf));
    out.shapes.push_back(std::move(dims));
    out.elemTypes.push_back(et);
  }

  for (size_t i = 0; i < nOut; ++i) {
    char *name = nullptr;
    if (OrtStatus *st = api->SessionGetOutputName(sess, i, alloc, &name);
        st != nullptr || !name) {
      if (st) {
        errOut = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
      }
      return false;
    }
    out.outputNames.emplace_back(name);
    if (OrtStatus *fst = api->AllocatorFree(alloc, name)) api->ReleaseStatus(fst);
  }
  return !out.inputNames.empty() && !out.outputNames.empty();
}

bool runOnceAndCaptureFirstFloatOutput(const OrtApi *api, OrtSession *sess,
                                       OrtMemoryInfo *memInfo,
                                       SyntheticInputBuffers &bufs,
                                       std::vector<float> *firstOutFloats,
                                       std::string &errOut,
                                       bool *allOutputsFiniteOut = nullptr,
                                       size_t *firstOutTotalCountOut = nullptr) {
  if (allOutputsFiniteOut != nullptr) *allOutputsFiniteOut = true;
  if (firstOutTotalCountOut != nullptr) *firstOutTotalCountOut = 0;

  std::vector<const char *> inNames;
  std::vector<OrtValue *> inVals;
  inNames.reserve(bufs.inputNames.size());
  inVals.reserve(bufs.inputNames.size());

  for (size_t i = 0; i < bufs.inputNames.size(); ++i) {
    OrtValue *v = nullptr;
    OrtStatus *st = api->CreateTensorWithDataAsOrtValue(
        memInfo, bufs.rawData[i].data(), bufs.rawData[i].size(),
        bufs.shapes[i].data(), bufs.shapes[i].size(), bufs.elemTypes[i], &v);
    if (st != nullptr || !v) {
      if (st) {
        errOut = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
      }
      for (OrtValue *x : inVals) api->ReleaseValue(x);
      return false;
    }
    inNames.push_back(bufs.inputNames[i].c_str());
    inVals.push_back(v);
  }

  std::vector<const char *> outNames;
  outNames.reserve(bufs.outputNames.size());
  for (const auto &n : bufs.outputNames) outNames.push_back(n.c_str());
  std::vector<OrtValue *> outVals(outNames.size(), nullptr);

  OrtStatus *rst = api->Run(sess, nullptr, inNames.data(), inVals.data(),
                            inVals.size(), outNames.data(), outNames.size(),
                            outVals.data());
  bool ok = (rst == nullptr);
  if (!ok) {
    errOut = api->GetErrorMessage(rst);
    api->ReleaseStatus(rst);
  } else if (firstOutFloats != nullptr || allOutputsFiniteOut != nullptr ||
             firstOutTotalCountOut != nullptr) {
    for (size_t idx = 0; idx < outVals.size(); ++idx) {
      if (outVals[idx] == nullptr) continue;
      OrtTensorTypeAndShapeInfo *info = nullptr;
      if (OrtStatus *ist = api->GetTensorTypeAndShape(outVals[idx], &info);
          ist == nullptr && info != nullptr) {
        ONNXTensorElementDataType et = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
        size_t count = 0;
        if (OrtStatus *s1 = api->GetTensorElementType(info, &et)) api->ReleaseStatus(s1);
        if (OrtStatus *s2 = api->GetTensorShapeElementCount(info, &count)) api->ReleaseStatus(s2);
        if (idx == 0 && firstOutTotalCountOut != nullptr) {
          *firstOutTotalCountOut = count;
        }
        if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT && count > 0) {
          float *ptr = nullptr;
          if (OrtStatus *mst = api->GetTensorMutableData(
                  outVals[idx], reinterpret_cast<void **>(&ptr));
              mst == nullptr && ptr != nullptr) {
            if (allOutputsFiniteOut != nullptr && *allOutputsFiniteOut) {
              for (size_t k = 0; k < count; ++k) {
                if (!std::isfinite(ptr[k])) {
                  *allOutputsFiniteOut = false;
                  break;
                }
              }
            }
            if (idx == 0 && firstOutFloats != nullptr) {
              const size_t cap = std::min<size_t>(count, 2000000);
              firstOutFloats->assign(ptr, ptr + cap);
            }
          } else if (mst != nullptr) {
            api->ReleaseStatus(mst);
          }
        } else if (et == ONNX_TENSOR_ELEMENT_DATA_TYPE_DOUBLE && count > 0 &&
                   allOutputsFiniteOut != nullptr && *allOutputsFiniteOut) {
          double *ptr = nullptr;
          if (OrtStatus *mst = api->GetTensorMutableData(
                  outVals[idx], reinterpret_cast<void **>(&ptr));
              mst == nullptr && ptr != nullptr) {
            for (size_t k = 0; k < count; ++k) {
              if (!std::isfinite(ptr[k])) {
                *allOutputsFiniteOut = false;
                break;
              }
            }
          } else if (mst != nullptr) {
            api->ReleaseStatus(mst);
          }
        }
        api->ReleaseTensorTypeAndShapeInfo(info);
      } else if (ist != nullptr) {
        api->ReleaseStatus(ist);
      }
    }
  }

  for (OrtValue *v : outVals) {
    if (v) api->ReleaseValue(v);
  }
  for (OrtValue *v : inVals) {
    if (v) api->ReleaseValue(v);
  }
  return ok;
}
#endif  // ZG_NPU_HAS_ORT_C_API

struct ActiveSpeechModelSelection {
  std::string modelPath;
  std::string flavor;
  bool fixedChunkNpu = false;
};

ActiveSpeechModelSelection findActiveSpeechPrimaryModel(const Settings &settings) {
  const fs::path root = utf8Path(speechModelsDir());
  std::vector<ActiveSpeechModelSelection> candidates;
  std::unordered_set<std::string> pushedModes;

  auto pushMode = [&](const std::string &m) {
    if (m.empty() || !pushedModes.insert(m).second) return;
    if (m == "xasr_streaming") {
      candidates.push_back(
          {pathToUtf8(root / "xasr-streaming-zh-en-punct-int8" / "encoder.npu.qdq.onnx"),
           "xasr_streaming", true});
      candidates.push_back(
          {pathToUtf8(root / "xasr-streaming-zh-en-punct-int8" / "encoder.int8.onnx"),
           "xasr_streaming", true});
    } else if (m == "qwen3_asr") {
      candidates.push_back(
          {pathToUtf8(root / "qwen3-asr-0.6B-int8" / "encoder.npu.qdq.onnx"),
           "qwen3_asr", false});
      candidates.push_back(
          {pathToUtf8(root / "qwen3-asr-0.6B-int8" / "conv_frontend.npu.qdq.onnx"),
           "qwen3_asr", false});
      candidates.push_back(
          {pathToUtf8(root / "qwen3-asr-0.6B-int8" / "encoder.int8.onnx"),
           "qwen3_asr", false});
      candidates.push_back(
          {pathToUtf8(root / "qwen3-asr-0.6B-int8" / "conv_frontend.onnx"),
           "qwen3_asr", false});
    } else if (m == "xasr") {
      candidates.push_back(
          {pathToUtf8(root / "xasr-zh-en-punct-int8" / "encoder-epoch-99-avg-1.npu.qdq.onnx"),
           "xasr", false});
      candidates.push_back(
          {pathToUtf8(root / "xasr-zh-en-punct-int8" / "encoder.npu.qdq.onnx"),
           "xasr", false});
      candidates.push_back(
          {pathToUtf8(root / "xasr-zh-en-punct-int8" / "encoder-epoch-99-avg-1.int8.onnx"),
           "xasr", false});
    } else if (m == "sensevoice") {
      candidates.push_back(
          {pathToUtf8(root / "sensevoice-multilingual-int8" / "model.npu.qdq.onnx"),
           "sensevoice", false});
      candidates.push_back(
          {pathToUtf8(root / "sensevoice-multilingual-int8" / "model.int8.onnx"),
           "sensevoice", false});
    }
  };

  const std::string mode = settings.voiceEngineMode;
  if (mode == "two_pass" || mode == "auto") {
    pushMode("xasr_streaming");
    if (!settings.voiceOfflineEngineMode.empty() &&
        settings.voiceOfflineEngineMode != "auto") {
      pushMode(settings.voiceOfflineEngineMode);
    }
  } else {
    pushMode(mode);
  }
  pushMode("xasr_streaming");
  pushMode("qwen3_asr");
  pushMode("xasr");
  pushMode("sensevoice");

  std::error_code ec;
  for (const auto &c : candidates) {
    if (fs::is_regular_file(utf8Path(c.modelPath), ec) && !ec) {
      return c;
    }
  }
  return {};
}

bool probeSherpaPluginEpV2() {
  using HasPluginFn = int32_t (*)();
#ifdef _WIN32
  if (HMODULE existing = GetModuleHandleW(L"sherpa-onnx-c-api.dll")) {
    auto fn = reinterpret_cast<HasPluginFn>(
        GetProcAddress(existing, "SherpaOnnxHasPluginEpV2"));
    return fn != nullptr && fn() != 0;
  }
  std::vector<fs::path> candidates;
  wchar_t exeBuf[MAX_PATH] = {};
  if (GetModuleFileNameW(nullptr, exeBuf, MAX_PATH) > 0) {
    const fs::path exeDir = fs::path(exeBuf).parent_path();
    candidates.push_back(exeDir / L"sherpa-onnx-c-api.dll");
    candidates.push_back(exeDir.parent_path() / L"sherpa-onnx-c-api.dll");
  }
  std::error_code ec;
  for (const auto &cand : candidates) {
    if (!fs::is_regular_file(cand, ec) || ec) continue;
    HMODULE mod = LoadLibraryExW(
        cand.c_str(), nullptr,
        LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    if (!mod) continue;
    auto fn = reinterpret_cast<HasPluginFn>(
        GetProcAddress(mod, "SherpaOnnxHasPluginEpV2"));
    const bool hasV2 = (fn != nullptr && fn() != 0);
    FreeLibrary(mod);
    return hasV2;
  }
  return false;
#else
  auto fn = reinterpret_cast<HasPluginFn>(
      dlsym(RTLD_DEFAULT, "SherpaOnnxHasPluginEpV2"));
  return fn != nullptr && fn() != 0;
#endif
}

#ifndef _WIN32
std::string nonWinNpuRoot() {
  if (const char *v = std::getenv("ZHEGUANG_NPU_ROOT");
      v != nullptr && *v != '\0') {
    return v;
  }
  return homeDir();
}
#endif

#ifdef _WIN32
struct AsyncCompileEntry {
  HANDLE process = nullptr;
  int unexpectedCrashCount = 0;
};

struct AsyncCompileRegistry {
  static constexpr int kMaxUnexpectedCrashRetries = 2;
  std::mutex mu;
  std::unordered_map<std::string, AsyncCompileEntry> jobs;

  ~AsyncCompileRegistry() {
    std::lock_guard<std::mutex> lock(mu);
    for (auto &kv : jobs) {
      if (kv.second.process != nullptr) {
        CloseHandle(kv.second.process);
        kv.second.process = nullptr;
      }
    }
  }
};

AsyncCompileRegistry &asyncCompileRegistry() {
  static AsyncCompileRegistry reg;
  return reg;
}
#endif

#if ZG_NPU_HAS_ORT_C_API && defined(ORT_API_VERSION) && (ORT_API_VERSION >= 22)
std::mutex &epRegMutex() {
  static std::mutex mu;
  return mu;
}

std::map<std::pair<OrtEnv *, std::string>, size_t> &epRegRefCounts() {
  static std::map<std::pair<OrtEnv *, std::string>, size_t> refs;
  return refs;
}

const OrtEpDevice *findMatchingEpDevice(const OrtApi *api, OrtEnv *env,
                                        const std::string &regName,
                                        const std::string &deviceType,
                                        bool *anyWithNameOut = nullptr) {
  if (anyWithNameOut != nullptr) *anyWithNameOut = false;
  const OrtEpDevice *const *devices = nullptr;
  size_t numDevices = 0;
  if (OrtStatus *st = api->GetEpDevices(env, &devices, &numDevices);
      st != nullptr) {
    api->ReleaseStatus(st);
    return nullptr;
  }
  const OrtEpDevice *matched = nullptr;
  const bool wantNpu = (deviceType == "npu");
  const bool wantGpu = (deviceType == "gpu");
  for (size_t i = 0; i < numDevices; ++i) {
    const OrtEpDevice *d = devices[i];
    if (!d) continue;
    const char *dName = api->EpDevice_EpName(d);
    if (!dName || std::strcmp(dName, regName.c_str()) != 0) continue;
    if (anyWithNameOut != nullptr) *anyWithNameOut = true;
    const OrtHardwareDevice *hw = api->EpDevice_Device(d);
    const OrtHardwareDeviceType hwType =
        hw ? api->HardwareDevice_Type(hw) : OrtHardwareDeviceType_CPU;
    if (wantNpu && hwType == OrtHardwareDeviceType_NPU) {
      return d;
    }
    if (wantGpu && hwType == OrtHardwareDeviceType_GPU) {
      return d;
    }
    if (!matched) matched = d;
  }
  return matched;
}
#endif

}  // namespace

std::string userEpDir() {
#ifdef _WIN32
  return pathToUtf8(utf8Path(localAppDataRoot()) / L"runtime" / L"ep");
#else
  return pathToUtf8(utf8Path(nonWinNpuRoot()) / "runtime" / "ep");
#endif
}

std::string epLinksDir() {
#ifdef _WIN32
  return pathToUtf8(utf8Path(localAppDataRoot()) / L"runtime" / L"ep_links");
#else
  return pathToUtf8(utf8Path(nonWinNpuRoot()) / "runtime" / "ep_links");
#endif
}

std::string npuCacheDir() {
#ifdef _WIN32
  return pathToUtf8(utf8Path(localAppDataRoot()) / L"cache" / L"npu");
#else
  return pathToUtf8(utf8Path(nonWinNpuRoot()) / "cache" / "npu");
#endif
}

HardwareNpuInfo detectHardwareNpu() {
  HardwareNpuInfo info;
#ifdef _WIN32
  // Standard Windows ComputeAccelerator device setup class GUID.
  const wchar_t *kClassKey =
      L"SYSTEM\\CurrentControlSet\\Control\\Class\\"
      L"{f01a9d53-3ff6-48d2-9f97-c8a7004be10c}";
  HKEY hClass = nullptr;
  if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, kClassKey, 0, KEY_READ, &hClass) ==
      ERROR_SUCCESS) {
    wchar_t subName[64];
    for (DWORD i = 0;; ++i) {
      DWORD len = 64;
      const LONG rc = RegEnumKeyExW(hClass, i, subName, &len, nullptr, nullptr,
                                    nullptr, nullptr);
      if (rc == ERROR_NO_MORE_ITEMS) break;
      if (rc != ERROR_SUCCESS) continue;
      HKEY hDev = nullptr;
      if (RegOpenKeyExW(hClass, subName, 0, KEY_READ, &hDev) == ERROR_SUCCESS) {
        const std::string desc = readRegSz(hDev, L"DriverDesc");
        const std::string ver = readRegSz(hDev, L"DriverVersion");
        const std::string prov = readRegSz(hDev, L"ProviderName");
        RegCloseKey(hDev);
        if (!desc.empty()) {
          info.detected = true;
          info.name = desc;
          info.driverVersion = ver;
          info.vendor = prov;
          break;
        }
      }
    }
    RegCloseKey(hClass);
  }
#endif
  return info;
}

std::string ensureSafeEpLibraryPath(const EpPluginInfo &ep) {
  if (ep.libraryPath.empty()) return {};
#ifdef _WIN32
  if (!icaseContains(ep.libraryPath, "WindowsApps")) {
    return ep.libraryPath;
  }
  const fs::path srcFile = utf8Path(ep.libraryPath);
  const fs::path srcDir = srcFile.parent_path();
  const fs::path fileName = srcFile.filename();
  const std::string slug = sanitizeSlug(ep.id.empty() ? ep.epName : ep.id, 24);
  const fs::path linkDir = utf8Path(epLinksDir()) / utf8Path(slug);
  if (createNtfsJunction(linkDir.wstring(), srcDir.wstring())) {
    const fs::path safeFile = linkDir / fileName;
    std::error_code ec;
    if (fs::is_regular_file(safeFile, ec) && !ec) {
      return pathToUtf8(safeFile);
    }
  }
#endif
  return ep.libraryPath;
}

bool isPathStrictlyContainedIn(const std::string &candidatePath,
                               const std::string &rootDir) {
  if (candidatePath.empty() || rootDir.empty()) return false;
  std::error_code ec1, ec2;
  const fs::path rootCanon = fs::canonical(utf8Path(rootDir), ec1);
  const fs::path candCanon = fs::canonical(utf8Path(candidatePath), ec2);
  if (ec1 || ec2) return false;

  std::vector<fs::path> rootParts;
  for (const auto &part : rootCanon) {
    if (!part.empty() && part != ".") rootParts.push_back(part);
  }
  std::vector<fs::path> candParts;
  for (const auto &part : candCanon) {
    if (!part.empty() && part != ".") candParts.push_back(part);
  }
  if (rootParts.empty() || candParts.size() <= rootParts.size()) return false;

  for (size_t i = 0; i < rootParts.size(); ++i) {
#ifdef _WIN32
    if (_wcsicmp(rootParts[i].c_str(), candParts[i].c_str()) != 0) return false;
#else
    if (rootParts[i] != candParts[i]) return false;
#endif
  }
  return true;
}

std::vector<EpPluginInfo> mergeDiscoveredEpPlugins(std::vector<EpPluginInfo> raw) {
  std::vector<EpPluginInfo> merged;
  std::unordered_map<std::string, size_t> byId;
  for (auto &ep : raw) {
    const std::string key = toLowerAscii(ep.id);
    if (key.empty()) continue;
    auto it = byId.find(key);
    if (it == byId.end()) {
      byId[key] = merged.size();
      merged.push_back(std::move(ep));
      continue;
    }
    EpPluginInfo &dst = merged[it->second];
    bool replace = false;
    if (!dst.available && ep.available) {
      replace = true;
    } else if (dst.available == ep.available) {
      const int dstRank = epSourcePriorityRank(dst.source);
      const int candRank = epSourcePriorityRank(ep.source);
      if (candRank < dstRank) {
        replace = true;
      } else if (candRank == dstRank &&
                 parseVersionTuple(ep.version) > parseVersionTuple(dst.version)) {
        replace = true;
      }
    }
    // Keep certified strictly from the winning entry (never OR certified across sources).
    if (replace) {
      dst = std::move(ep);
    }
  }
  return merged;
}

std::vector<EpPluginInfo> discoverEpPlugins() {
  std::vector<EpPluginInfo> raw;
#ifdef _WIN32
  // Priority 1: Dynamically probed OS-signed WinML Catalog (without linking/bundling DLL)
  discoverFromWinMlCatalog(raw);
  // Priority 2: Direct Win32 Appx Workload discovery (WindowsWorkload.EP.*)
  discoverFromAppxWorkloads(raw);
  // Priority 3: User EP plugin directory (%LOCALAPPDATA%\ZheGuang\runtime\ep\)
  //             (for EPs not provided by OS, e.g. OpenVINO/QNN, without overriding certified OS EPs)
  discoverFromUserEpDir(raw);
#endif

  // Deduplicate FIRST, then materialize NTFS junctions ONCE per winning entry so
  // discarded older versions can never overwrite the winning junction on disk.
  std::vector<EpPluginInfo> merged = mergeDiscoveredEpPlugins(std::move(raw));
  for (auto &ep : merged) {
    if (ep.available && ep.resolvedLibraryPath.empty()) {
      ep.resolvedLibraryPath = ensureSafeEpLibraryPath(ep);
    }
  }
  return merged;
}

std::optional<EpPluginInfo> selectEpPlugin(
    const std::string &requestedProvider,
    const std::vector<EpPluginInfo> &plugins) {
  const std::string req = normalizeAcceleratorProvider(requestedProvider);
  if (req == "cpu") return std::nullopt;

  const std::vector<EpPluginInfo> discovered =
      plugins.empty() ? discoverEpPlugins() : plugins;

  auto findById = [&](const std::string &id) -> std::optional<EpPluginInfo> {
    for (const auto &ep : discovered) {
      if (ep.available && toLowerAscii(ep.id) == id) return ep;
    }
    return std::nullopt;
  };

  if (req == "vitisai" || req == "openvino" || req == "qnn" ||
      req == "directml" || req == "cuda") {
    return findById(req);
  }

  if (req == "auto" || req == "npu") {
    // Prefer certified/available NPU EPs first.
    for (const char *id : {"vitisai", "openvino", "qnn"}) {
      if (auto found = findById(id)) return found;
    }
    for (const auto &ep : discovered) {
      if (ep.available && ep.deviceType == "npu") return ep;
    }
  }
  return std::nullopt;
}

std::string modelFormatToString(ModelFormat format) {
  switch (format) {
    case ModelFormat::OrtCpuFused: return "ort_cpu_fused";
    case ModelFormat::OnnxStaticQdq: return "static_qdq";
    case ModelFormat::OnnxDynamicInt8: return "dynamic_int8";
    case ModelFormat::OnnxFloat: return "float";
    case ModelFormat::OnnxPreCompiledContext: return "ep_context";
    case ModelFormat::Unknown:
    default: return "unknown";
  }
}

ModelInspection inspectOnnxModelForNpu(const std::string &modelPath) {
  ModelInspection out;
  if (modelPath.empty()) {
    out.reason = "missing_file";
    return out;
  }
  const fs::path fsPath = utf8Path(modelPath);
  std::error_code ec;
  if (!fs::is_regular_file(fsPath, ec) || ec) {
    out.reason = "missing_file";
    return out;
  }
  out.fileSize = fs::file_size(fsPath, ec);
  if (ec || out.fileSize < 16) {
    out.reason = "invalid_file";
    return out;
  }

  std::ifstream in(fsPath, std::ios::binary);
  if (!in) {
    out.reason = "invalid_file";
    return out;
  }

  uint8_t header[kOnnxHeaderBytes] = {};
  const size_t headWant =
      static_cast<size_t>(std::min<uint64_t>(kOnnxHeaderBytes, out.fileSize));
  in.read(reinterpret_cast<char *>(header), static_cast<std::streamsize>(headWant));
  if (in.gcount() < 16) {
    out.reason = "invalid_file";
    return out;
  }

  if (isValidOrtHeader(header, static_cast<size_t>(in.gcount()), out.fileSize, 16)) {
    out.valid = true;
    out.format = ModelFormat::OrtCpuFused;
    out.npuCompatible = false;
    out.reason = "ort_cpu_fused";
    return out;
  }
  if (!isValidOnnxHeader(header, static_cast<size_t>(in.gcount()), out.fileSize, 16)) {
    out.reason = "invalid_file";
    return out;
  }

  // Stream-scan ModelProto without reading multi-hundred-MB initializer tensors!
  in.clear();
  in.seekg(0, std::ios::beg);

  std::unordered_set<std::string> initializerNames;
  std::vector<ModelInputInfo> allInputs;

  while (static_cast<uint64_t>(in.tellg()) < out.fileSize) {
    uint64_t tag = 0, n = 0;
    if (!readStreamVarint(in, tag, n) || tag == 0) break;
    const uint64_t fn = tag >> 3;
    const uint32_t wire = static_cast<uint32_t>(tag & 0x07u);
    if (fn == 1 && wire == 0) {
      uint64_t v = 0;
      if (!readStreamVarint(in, v, n)) break;
      out.irVersion = static_cast<int64_t>(v);
    } else if (fn == 8 && wire == 2) {
      // OperatorSetIdProto
      uint64_t len = 0;
      if (!readStreamVarint(in, len, n)) break;
      if (len > 4096) {
        if (!in.seekg(static_cast<std::streamoff>(len), std::ios::cur)) break;
        continue;
      }
      std::vector<uint8_t> buf(static_cast<size_t>(len));
      in.read(reinterpret_cast<char *>(buf.data()), static_cast<std::streamsize>(len));
      size_t p = 0;
      std::string dom;
      int64_t ver = 0;
      while (p < buf.size()) {
        uint64_t otag = 0;
        if (!readBufVarint(buf.data(), buf.size(), p, otag)) break;
        const uint64_t ofn = otag >> 3;
        const uint32_t ow = static_cast<uint32_t>(otag & 0x07u);
        if (ofn == 1 && ow == 2) {
          uint64_t sl = 0;
          if (!readBufVarint(buf.data(), buf.size(), p, sl) || sl > buf.size() - p) break;
          dom.assign(reinterpret_cast<const char *>(buf.data() + p), static_cast<size_t>(sl));
          p += static_cast<size_t>(sl);
        } else if (ofn == 2 && ow == 0) {
          uint64_t vv = 0;
          if (readBufVarint(buf.data(), buf.size(), p, vv)) ver = static_cast<int64_t>(vv);
        } else {
          if (!skipBufField(buf.data(), buf.size(), p, ow)) break;
        }
      }
      if ((dom.empty() || dom == "ai.onnx") && ver > out.opsetVersion) {
        out.opsetVersion = ver;
      }
    } else if (fn == 7 && wire == 2) {
      // GraphProto
      uint64_t glen = 0;
      if (!readStreamVarint(in, glen, n)) break;
      const uint64_t gStart = static_cast<uint64_t>(in.tellg());
      const uint64_t gEnd = std::min(out.fileSize, gStart + glen);
      while (static_cast<uint64_t>(in.tellg()) < gEnd) {
        uint64_t gtag = 0;
        if (!readStreamVarint(in, gtag, n) || gtag == 0) break;
        const uint64_t gfn = gtag >> 3;
        const uint32_t gw = static_cast<uint32_t>(gtag & 0x07u);
        if (gfn == 1 && gw == 2) {
          // NodeProto: scan only up to 256 KB or stream sub-fields (large Constant nodes can carry tensor attrs!)
          uint64_t nlen = 0;
          if (!readStreamVarint(in, nlen, n)) break;
          const uint64_t nStart = static_cast<uint64_t>(in.tellg());
          const uint64_t nEnd = std::min(gEnd, nStart + nlen);
          std::string opType;
          while (static_cast<uint64_t>(in.tellg()) < nEnd) {
            uint64_t ntag = 0;
            if (!readStreamVarint(in, ntag, n) || ntag == 0) break;
            const uint64_t nfn = ntag >> 3;
            const uint32_t nw = static_cast<uint32_t>(ntag & 0x07u);
            if (nfn == 4 && nw == 2) {
              uint64_t sl = 0;
              if (!readStreamVarint(in, sl, n)) break;
              if (sl <= 256) {
                opType.resize(static_cast<size_t>(sl));
                in.read(opType.data(), static_cast<std::streamsize>(sl));
              }
              break;  // Got op_type; jump straight to nEnd!
            } else {
              if (!skipStreamField(in, nw, nEnd)) break;
            }
          }
          in.clear();
          in.seekg(static_cast<std::streamoff>(nEnd), std::ios::beg);
          ++out.totalNodes;
          if (opType == "DynamicQuantizeLinear" || opType == "MatMulInteger" ||
              opType == "DynamicQuantizeMatMul" || opType == "ConvInteger") {
            ++out.dynamicQuantNodes;
          } else if (opType == "QuantizeLinear" || opType == "DequantizeLinear") {
            ++out.qdqNodes;
          } else if (opType == "EPContext") {
            ++out.epContextNodes;
          }
        } else if (gfn == 5 && gw == 2) {
          // TensorProto initializer: extract field 8 (name) while skipping raw_data/float_data!
          uint64_t ilen = 0;
          if (!readStreamVarint(in, ilen, n)) break;
          const uint64_t iStart = static_cast<uint64_t>(in.tellg());
          const uint64_t iEnd = std::min(gEnd, iStart + ilen);
          while (static_cast<uint64_t>(in.tellg()) < iEnd) {
            uint64_t itag = 0;
            if (!readStreamVarint(in, itag, n) || itag == 0) break;
            const uint64_t ifn = itag >> 3;
            const uint32_t iw = static_cast<uint32_t>(itag & 0x07u);
            if (ifn == 8 && iw == 2) {
              uint64_t sl = 0;
              if (!readStreamVarint(in, sl, n)) break;
              if (sl <= 512) {
                std::string nm(static_cast<size_t>(sl), '\0');
                in.read(nm.data(), static_cast<std::streamsize>(sl));
                initializerNames.insert(std::move(nm));
              }
              break;
            } else {
              if (!skipStreamField(in, iw, iEnd)) break;
            }
          }
          in.clear();
          in.seekg(static_cast<std::streamoff>(iEnd), std::ios::beg);
        } else if (gfn == 11 && gw == 2) {
          // ValueInfoProto (graph input)
          uint64_t vlen = 0;
          if (!readStreamVarint(in, vlen, n)) break;
          const uint64_t vStart = static_cast<uint64_t>(in.tellg());
          const uint64_t vEnd = std::min(gEnd, vStart + vlen);
          if (vlen <= 65536) {
            std::vector<uint8_t> buf(static_cast<size_t>(vlen));
            in.read(reinterpret_cast<char *>(buf.data()),
                    static_cast<std::streamsize>(vlen));
            ModelInputInfo mi;
            if (parseValueInfoProto(buf.data(), buf.size(), mi)) {
              allInputs.push_back(std::move(mi));
            }
          } else {
            in.seekg(static_cast<std::streamoff>(vEnd), std::ios::beg);
          }
        } else {
          if (!skipStreamField(in, gw, gEnd)) break;
        }
      }
      in.clear();
      in.seekg(static_cast<std::streamoff>(gEnd), std::ios::beg);
    } else {
      if (!skipStreamField(in, wire, out.fileSize)) break;
    }
  }

  for (auto &inp : allInputs) {
    if (initializerNames.count(inp.name) > 0) continue;
    for (int64_t d : inp.dims) {
      if (d <= 0) out.hasDynamicInputShapes = true;
    }
    out.inputs.push_back(std::move(inp));
  }

  out.valid = (out.totalNodes > 0 || out.irVersion > 0);
  if (!out.valid) {
    out.reason = "invalid_file";
    return out;
  }

  if (out.epContextNodes > 0) {
    out.format = ModelFormat::OnnxPreCompiledContext;
    out.npuCompatible = true;
    out.reason = "ok";
  } else if (out.dynamicQuantNodes > 0) {
    out.format = ModelFormat::OnnxDynamicInt8;
    out.npuCompatible = false;
    out.reason = "model_dynamic_int8";
  } else if (out.qdqNodes > 0) {
    out.format = ModelFormat::OnnxStaticQdq;
    out.npuCompatible = !out.hasDynamicInputShapes;
    out.reason = out.hasDynamicInputShapes ? "dynamic_shapes" : "ok";
  } else {
    out.format = ModelFormat::OnnxFloat;
    out.npuCompatible = !out.hasDynamicInputShapes;
    out.reason = out.hasDynamicInputShapes ? "dynamic_shapes" : "ok";
  }
  return out;
}

std::string cacheStatusToString(CacheStatus status) {
  switch (status) {
    case CacheStatus::Ready: return "ready";
    case CacheStatus::Failed: return "failed";
    case CacheStatus::SlowerThanCpu: return "slower_than_cpu";
    case CacheStatus::Missing:
    default: return "missing";
  }
}

std::string computeModelCacheKey(const std::string &modelPath,
                                 const EpPluginInfo &ep,
                                 const std::string &driverVersion) {
  uint64_t h = 14695981039346656037ULL;
  const fs::path p = utf8Path(modelPath);
  const std::string fname = pathToUtf8(p.filename());
  h = fnv1aUpdate(h, fname.data(), fname.size());
  h = fnv1aUpdate(h, "|", 1);

  std::error_code ec;
  const uint64_t sz = fs::file_size(p, ec);
  if (!ec) {
    h = fnv1aUpdate(h, &sz, sizeof(sz));
    const auto mt = fs::last_write_time(p, ec).time_since_epoch().count();
    h = fnv1aUpdate(h, &mt, sizeof(mt));
    std::ifstream in(p, std::ios::binary);
    if (in) {
      std::vector<uint8_t> chunk(static_cast<size_t>(std::min<uint64_t>(65536, sz)));
      in.read(reinterpret_cast<char *>(chunk.data()),
              static_cast<std::streamsize>(chunk.size()));
      if (in.gcount() > 0) {
        h = fnv1aUpdate(h, chunk.data(), static_cast<size_t>(in.gcount()));
      }
      if (sz > 65536) {
        in.seekg(static_cast<std::streamoff>(sz - chunk.size()), std::ios::beg);
        in.read(reinterpret_cast<char *>(chunk.data()),
                static_cast<std::streamsize>(chunk.size()));
        if (in.gcount() > 0) {
          h = fnv1aUpdate(h, chunk.data(), static_cast<size_t>(in.gcount()));
        }
      }
    }
  }

  for (const std::string &s : {ep.epName, ep.version, driverVersion}) {
    h = fnv1aUpdate(h, "|", 1);
    h = fnv1aUpdate(h, s.data(), s.size());
  }

  char hex[20];
  std::snprintf(hex, sizeof(hex), "%016llx", static_cast<unsigned long long>(h));
  return sanitizeSlug(pathToUtf8(p.stem()), 20) + "_" +
         sanitizeSlug(ep.id.empty() ? ep.epName : ep.id, 12) + "_" + hex;
}

std::string cacheManifestPath(const std::string &cacheDir,
                              const std::string &cacheKey) {
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  return pathToUtf8(utf8Path(dir) / (cacheKey + ".manifest.json"));
}

std::string cacheContextModelPath(const std::string &cacheDir,
                                  const std::string &cacheKey) {
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  return pathToUtf8(utf8Path(dir) / (cacheKey + ".ctx.onnx"));
}

CacheManifest readCacheManifest(const std::string &cacheDir,
                                const std::string &cacheKey) {
  CacheManifest m;
  m.cacheKey = cacheKey;
  const std::string content = readFile(cacheManifestPath(cacheDir, cacheKey));
  if (content.empty()) return m;

  FlatJsonObject obj;
  if (!parseFlatJsonObject(content, obj)) return m;

  std::string statusStr;
  if (obj.getString("status", statusStr)) {
    if (statusStr == "ready") m.status = CacheStatus::Ready;
    else if (statusStr == "failed") m.status = CacheStatus::Failed;
    else if (statusStr == "slower_than_cpu") m.status = CacheStatus::SlowerThanCpu;
    else m.status = CacheStatus::Missing;
  }
  obj.getString("cache_key", m.cacheKey);
  obj.getString("ep_name", m.epName);
  obj.getString("ep_version", m.epVersion);
  obj.getString("driver_version", m.driverVersion);
  obj.getString("source_model", m.sourceModel);
  obj.getString("context_model", m.contextModel);
  obj.getString("reason", m.reason);
  obj.getDouble("cpu_ms", m.cpuMs);
  obj.getDouble("npu_ms", m.npuMs);
  obj.getDouble("compile_ms", m.compileMs);
  obj.getDouble("max_abs_diff", m.maxAbsDiff);
  obj.getDouble("cosine_similarity", m.cosineSimilarity);

  if (m.status == CacheStatus::Ready) {
    std::error_code ec;
    if (m.contextModel.empty() ||
        !fs::is_regular_file(utf8Path(m.contextModel), ec) || ec) {
      m.status = CacheStatus::Missing;
      m.reason = "context_file_missing";
    }
  }
  return m;
}

bool writeCacheManifest(const std::string &cacheDir,
                        const CacheManifest &manifest) {
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  if (!ensureDir(dir)) return false;

  std::ostringstream os;
  os.imbue(std::locale::classic());
  os << std::fixed << std::setprecision(3);
  os << "{\n"
     << "  \"status\": \"" << jsonEscape(cacheStatusToString(manifest.status)) << "\",\n"
     << "  \"cache_key\": \"" << jsonEscape(manifest.cacheKey) << "\",\n"
     << "  \"ep_name\": \"" << jsonEscape(manifest.epName) << "\",\n"
     << "  \"ep_version\": \"" << jsonEscape(manifest.epVersion) << "\",\n"
     << "  \"driver_version\": \"" << jsonEscape(manifest.driverVersion) << "\",\n"
     << "  \"source_model\": \"" << jsonEscape(manifest.sourceModel) << "\",\n"
     << "  \"context_model\": \"" << jsonEscape(manifest.contextModel) << "\",\n"
     << "  \"cpu_ms\": " << sanitizeFiniteDouble(manifest.cpuMs) << ",\n"
     << "  \"npu_ms\": " << sanitizeFiniteDouble(manifest.npuMs) << ",\n"
     << "  \"compile_ms\": " << sanitizeFiniteDouble(manifest.compileMs) << ",\n"
     << "  \"max_abs_diff\": " << std::setprecision(6)
     << sanitizeFiniteDouble(manifest.maxAbsDiff) << ",\n"
     << "  \"cosine_similarity\": " << std::setprecision(6)
     << sanitizeFiniteDouble(manifest.cosineSimilarity) << ",\n"
     << "  \"reason\": \"" << jsonEscape(manifest.reason) << "\"\n"
     << "}\n";

  const std::string target = cacheManifestPath(dir, manifest.cacheKey);
  return writeFile(target, os.str());
}

bool clearNpuCache(const std::string &cacheDir) {
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
#ifdef _WIN32
  {
    auto &reg = asyncCompileRegistry();
    std::lock_guard<std::mutex> lock(reg.mu);
    const std::string prefix = dir + "|";
    for (auto it = reg.jobs.begin(); it != reg.jobs.end();) {
      if (it->first.rfind(prefix, 0) == 0) {
        if (it->second.process != nullptr &&
            WaitForSingleObject(it->second.process, 0) == WAIT_TIMEOUT) {
          it->second.unexpectedCrashCount = 0;
          ++it;
        } else {
          if (it->second.process != nullptr) {
            CloseHandle(it->second.process);
          }
          it = reg.jobs.erase(it);
        }
      } else {
        ++it;
      }
    }
  }
#endif
  const fs::path p = utf8Path(dir);
  std::error_code ec;
  if (!fs::exists(p, ec) || ec) return true;
  fs::remove_all(p, ec);
  return !ec;
}

OutputAccuracyMetrics evaluateOutputAccuracy(const std::vector<float> &cpuOut,
                                             const std::vector<float> &npuOut) {
  OutputAccuracyMetrics m;
  for (float v : npuOut) {
    if (!std::isfinite(v)) {
      m.allFinite = false;
      m.passed = false;
      m.reason = "npu_output_non_finite";
      return m;
    }
  }
  for (float v : cpuOut) {
    if (!std::isfinite(v)) {
      m.allFinite = false;
      m.passed = false;
      m.reason = "npu_output_non_finite";
      return m;
    }
  }
  if (cpuOut.size() != npuOut.size()) {
    m.sizeMatched = false;
    m.passed = false;
    m.reason = "npu_output_non_finite";
    return m;
  }
  if (cpuOut.empty()) {
    m.passed = true;
    m.cosineSimilarity = 1.0;
    m.reason = "ok";
    return m;
  }

  double dot = 0.0;
  double cpuSq = 0.0;
  double npuSq = 0.0;
  double maxDiff = 0.0;
  for (size_t k = 0; k < cpuOut.size(); ++k) {
    const double c = static_cast<double>(cpuOut[k]);
    const double n = static_cast<double>(npuOut[k]);
    const double d = std::fabs(c - n);
    if (d > maxDiff) maxDiff = d;
    dot += c * n;
    cpuSq += c * c;
    npuSq += n * n;
  }
  const double cpuNorm = std::sqrt(cpuSq);
  const double npuNorm = std::sqrt(npuSq);
  if (!std::isfinite(dot) || !std::isfinite(cpuNorm) ||
      !std::isfinite(npuNorm) || !std::isfinite(maxDiff)) {
    m.allFinite = false;
    m.passed = false;
    m.reason = "npu_output_non_finite";
    return m;
  }

  m.maxAbsDiff = maxDiff;
  if (cpuNorm <= 1e-12 && npuNorm <= 1e-12) {
    m.cosineSimilarity = 1.0;
  } else if (cpuNorm > 0.0 && npuNorm > 0.0) {
    m.cosineSimilarity = std::clamp(dot / (cpuNorm * npuNorm), -1.0, 1.0);
  } else {
    m.cosineSimilarity = 0.0;
  }

  if (cpuNorm > 1e-4 && (npuNorm <= 1e-6 || m.cosineSimilarity < 0.90)) {
    m.passed = false;
    m.reason = "npu_accuracy_mismatch";
    return m;
  }
  if (cpuNorm <= 1e-4 && maxDiff > 1.0) {
    m.passed = false;
    m.reason = "npu_accuracy_mismatch";
    return m;
  }

  m.passed = true;
  m.reason = "ok";
  return m;
}

std::string quoteWin32CommandLineArg(const std::string &arg) {
  if (!arg.empty() && arg.find_first_of(" \t\n\v\"") == std::string::npos) {
    return arg;
  }
  std::string out;
  out.reserve(arg.size() + 4);
  out.push_back('"');
  for (size_t i = 0; i < arg.size();) {
    size_t numBackslashes = 0;
    while (i < arg.size() && arg[i] == '\\') {
      ++i;
      ++numBackslashes;
    }
    if (i == arg.size()) {
      out.append(numBackslashes * 2, '\\');
      break;
    }
    if (arg[i] == '"') {
      out.append(numBackslashes * 2 + 1, '\\');
      out.push_back('"');
    } else {
      out.append(numBackslashes, '\\');
      out.push_back(arg[i]);
    }
    ++i;
  }
  out.push_back('"');
  return out;
}

std::string findZheGuangCliPath() {
#ifdef _WIN32
  std::vector<fs::path> candidates;
  wchar_t exeBuf[MAX_PATH] = {};
  if (GetModuleFileNameW(nullptr, exeBuf, MAX_PATH) > 0) {
    const fs::path exeDir = fs::path(exeBuf).parent_path();
    candidates.push_back(exeDir / L"zheguang-cli.exe");
    candidates.push_back(exeDir.parent_path() / L"zheguang-cli.exe");
  }
  candidates.push_back(fs::path(L"C:/Program Files/ZheGuang/zheguang-cli.exe"));
  std::error_code ec;
  for (const auto &c : candidates) {
    if (fs::is_regular_file(c, ec) && !ec) return pathToUtf8(c);
  }
#endif
  return {};
}

bool isAsyncCompileRunning(const std::string &cacheDir,
                           const std::string &cacheKey) {
#ifndef _WIN32
  (void)cacheDir;
  (void)cacheKey;
  return false;
#else
  if (cacheKey.empty()) return false;
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  const std::string dedupKey = dir + "|" + cacheKey;
  auto &reg = asyncCompileRegistry();
  std::lock_guard<std::mutex> lock(reg.mu);
  auto it = reg.jobs.find(dedupKey);
  if (it == reg.jobs.end() || it->second.process == nullptr) return false;
  const DWORD waitRc = WaitForSingleObject(it->second.process, 0);
  if (waitRc == WAIT_TIMEOUT) return true;
  DWORD exitCode = 0;
  GetExitCodeProcess(it->second.process, &exitCode);
  CloseHandle(it->second.process);
  it->second.process = nullptr;
  std::error_code ec;
  const bool hasManifest =
      fs::is_regular_file(utf8Path(cacheManifestPath(dir, cacheKey)), ec) && !ec;
  if (exitCode == 0 || hasManifest) {
    it->second.unexpectedCrashCount = 0;
  } else {
    ++it->second.unexpectedCrashCount;
  }
  return false;
#endif
}

bool launchAsyncCompileWorker(const std::string &modelPath,
                              const std::string &epId,
                              const std::string &cacheDir,
                              const std::string &cacheKey) {
#ifndef _WIN32
  (void)modelPath;
  (void)epId;
  (void)cacheDir;
  (void)cacheKey;
  return false;
#else
  const std::string cli = findZheGuangCliPath();
  if (cli.empty() || modelPath.empty()) return false;

  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  ensureDir(dir);

  const std::string reqEp = epId.empty() ? std::string("auto") : epId;
  std::string effectiveKey = cacheKey;
  if (effectiveKey.empty()) {
    if (const auto epOpt = selectEpPlugin(reqEp); epOpt.has_value()) {
      const HardwareNpuInfo hw = detectHardwareNpu();
      effectiveKey = computeModelCacheKey(modelPath, *epOpt, hw.driverVersion);
    } else {
      EpPluginInfo dummyEp;
      dummyEp.id = reqEp;
      dummyEp.epName = reqEp;
      effectiveKey = computeModelCacheKey(modelPath, dummyEp, {});
    }
  }

  const std::string dedupKey = dir + "|" + effectiveKey;
  auto &reg = asyncCompileRegistry();
  {
    std::lock_guard<std::mutex> lock(reg.mu);
    auto &entry = reg.jobs[dedupKey];
    if (entry.process != nullptr) {
      const DWORD waitRc = WaitForSingleObject(entry.process, 0);
      if (waitRc == WAIT_TIMEOUT) {
        return true;  // Already running for this exact cacheKey.
      }
      DWORD exitCode = 0;
      GetExitCodeProcess(entry.process, &exitCode);
      CloseHandle(entry.process);
      entry.process = nullptr;
      std::error_code ec;
      const bool hasManifest =
          fs::is_regular_file(utf8Path(cacheManifestPath(dir, effectiveKey)), ec) &&
          !ec;
      if (exitCode == 0 || hasManifest) {
        entry.unexpectedCrashCount = 0;
      } else {
        ++entry.unexpectedCrashCount;
      }
    }
    if (entry.unexpectedCrashCount >= AsyncCompileRegistry::kMaxUnexpectedCrashRetries) {
      return false;
    }
  }

  const std::string cmdLineUtf8 =
      quoteWin32CommandLineArg(cli) + " npu-compile --model " +
      quoteWin32CommandLineArg(modelPath) + " --ep " +
      quoteWin32CommandLineArg(reqEp) + " --cache-dir " +
      quoteWin32CommandLineArg(dir);
  const std::wstring cliW = utf8ToWideLocal(cli);
  const std::wstring cmdLineW = utf8ToWideLocal(cmdLineUtf8);
  std::vector<wchar_t> cmdBuf(cmdLineW.begin(), cmdLineW.end());
  cmdBuf.push_back(L'\0');

  STARTUPINFOW si{};
  si.cb = sizeof(si);
  PROCESS_INFORMATION pi{};
  const std::wstring cwdW = utf8ToWideLocal(dir);
  const BOOL ok = CreateProcessW(
      cliW.c_str(), cmdBuf.data(), nullptr, nullptr, FALSE,
      CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS, nullptr,
      cwdW.c_str(), &si, &pi);
  if (!ok) {
    return false;
  }
  CloseHandle(pi.hThread);
  {
    std::lock_guard<std::mutex> lock(reg.mu);
    auto &entry = reg.jobs[dedupKey];
    if (entry.process != nullptr) {
      CloseHandle(entry.process);
    }
    entry.process = pi.hProcess;
  }
  return true;
#endif
}

EpSessionAttachment attachPluginEpToSessionOptions(
    const OrtApi *api, uint32_t ortApiVersion, OrtEnv *env,
    OrtSessionOptions *opts, const EpPluginInfo &ep,
    const std::vector<std::pair<std::string, std::string>> &epOptions) {
  EpSessionAttachment res;
#if !ZG_NPU_HAS_ORT_C_API || !defined(ORT_API_VERSION) || (ORT_API_VERSION < 22)
  (void)api;
  (void)ortApiVersion;
  (void)env;
  (void)opts;
  (void)ep;
  (void)epOptions;
  res.error = "ort_plugin_ep_unsupported";
  return res;
#else
  if (!api || !env || !opts) {
    res.error = "invalid_ort_args";
    return res;
  }
  if (ortApiVersion < 22) {
    res.error = "ort_api_version_too_old";
    return res;
  }
  const std::string libPath =
      ep.resolvedLibraryPath.empty() ? ensureSafeEpLibraryPath(ep)
                                     : ep.resolvedLibraryPath;
  if (libPath.empty()) {
    res.error = "empty_ep_library_path";
    return res;
  }

  const std::string regName =
      ep.epName.empty() ? std::string("ZheGuangPluginEP") : ep.epName;
  const fs::path fsLib = utf8Path(libPath);

  std::lock_guard<std::mutex> regLock(epRegMutex());
  auto &refs = epRegRefCounts();
  const auto regKey = std::make_pair(env, regName);
  const size_t prevRefs = refs.count(regKey) > 0 ? refs[regKey] : 0;

  bool alreadyInEnv = false;
  const OrtEpDevice *matched =
      findMatchingEpDevice(api, env, regName, ep.deviceType, &alreadyInEnv);
  bool registeredByThisCall = false;

  if (!alreadyInEnv) {
    if (OrtStatus *st = api->RegisterExecutionProviderLibrary(
            env, regName.c_str(), fsLib.c_str());
        st != nullptr) {
      const std::string msg = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
      const bool isAlreadyRegistered =
          icaseContains(msg, "already registered") ||
          icaseContains(msg, "already been registered");
      if (!isAlreadyRegistered) {
        res.error = "register_ep_failed: " + msg;
        return res;
      }
    } else {
      registeredByThisCall = true;
    }
    matched = findMatchingEpDevice(api, env, regName, ep.deviceType, &alreadyInEnv);
  }

  auto rollbackIfRegistered = [&]() {
    if (registeredByThisCall) {
      if (OrtStatus *ust = api->UnregisterExecutionProviderLibrary(
              env, regName.c_str());
          ust != nullptr) {
        api->ReleaseStatus(ust);
      }
    }
  };

  if (!matched) {
    rollbackIfRegistered();
    res.error = "no_matching_ep_device";
    return res;
  }

  std::vector<const char *> keys;
  std::vector<const char *> vals;
  keys.reserve(epOptions.size());
  vals.reserve(epOptions.size());
  for (const auto &kv : epOptions) {
    keys.push_back(kv.first.c_str());
    vals.push_back(kv.second.c_str());
  }

  if (OrtStatus *st = api->SessionOptionsAppendExecutionProvider_V2(
          opts, env, &matched, 1, keys.empty() ? nullptr : keys.data(),
          vals.empty() ? nullptr : vals.data(), keys.size());
      st != nullptr) {
    res.error = std::string("append_ep_v2_failed: ") + api->GetErrorMessage(st);
    api->ReleaseStatus(st);
    rollbackIfRegistered();
    return res;
  }

  res.attached = true;
  res.epName = regName;
  if (registeredByThisCall || prevRefs > 0) {
    refs[regKey] = prevRefs + 1;
    res.registrationName = regName;
  }
  return res;
#endif
}

void unregisterPluginEpIfNeeded(const OrtApi *api, uint32_t ortApiVersion,
                                OrtEnv *env,
                                const std::string &registrationName) {
#if ZG_NPU_HAS_ORT_C_API && defined(ORT_API_VERSION) && (ORT_API_VERSION >= 22)
  if (!api || !env || ortApiVersion < 22 || registrationName.empty()) return;
  std::lock_guard<std::mutex> regLock(epRegMutex());
  auto &refs = epRegRefCounts();
  const auto it = refs.find(std::make_pair(env, registrationName));
  if (it == refs.end() || it->second == 0) return;
  --(it->second);
  if (it->second > 0) return;
  refs.erase(it);
  if (OrtStatus *st = api->UnregisterExecutionProviderLibrary(
          env, registrationName.c_str());
      st != nullptr) {
    api->ReleaseStatus(st);
  }
#else
  (void)api;
  (void)ortApiVersion;
  (void)env;
  (void)registrationName;
#endif
}

std::string writeSherpaPluginEpConfig(
    const EpPluginInfo &ep, const std::string &cacheDir,
    const std::string &contextModelPath, bool enableContext,
    const std::vector<std::pair<std::string, std::string>> &extraOptions) {
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  if (!ensureDir(dir)) return {};

  const std::string safeLib =
      ep.resolvedLibraryPath.empty() ? ensureSafeEpLibraryPath(ep)
                                     : ep.resolvedLibraryPath;
  if (safeLib.empty() || ep.epName.empty()) return {};

  std::ostringstream os;
  os << "ep_name=" << ep.epName << "\n";
  os << "ep_library_path=" << safeLib << "\n";
  os << "device_type=" << (ep.deviceType.empty() ? "npu" : ep.deviceType) << "\n";
  os << "ep_context_enable=" << (enableContext ? "1" : "0") << "\n";
  if (!contextModelPath.empty()) {
    os << "ep_context_file_path=" << contextModelPath << "\n";
  }
  os << "cache_dir=" << dir << "\n";
  for (const auto &kv : extraOptions) {
    if (!kv.first.empty()) {
      os << "opt." << kv.first << "=" << kv.second << "\n";
    }
  }

  const std::string content = os.str();
  const uint64_t h = fnv1aUpdate(14695981039346656037ULL, content.data(), content.size());
  char hex[20];
  std::snprintf(hex, sizeof(hex), "%016llx", static_cast<unsigned long long>(h));
  const std::string outPath = pathToUtf8(
      utf8Path(dir) / ("sherpa_ep_" + sanitizeSlug(ep.id, 12) + "_" + hex + ".cfg"));
  if (!writeFile(outPath, content)) return {};
  return outPath;
}

CompileResult compileModelToEpContext(const std::string &modelPath,
                                      const std::string &requestedEp,
                                      const std::string &cacheDir,
                                      bool skipBench) {
  CompileResult res;
#if !ZG_NPU_HAS_ORT_C_API
  (void)modelPath;
  (void)requestedEp;
  (void)cacheDir;
  (void)skipBench;
  res.error = "ort_not_compiled";
  return res;
#else
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  ensureDir(dir);
  ScopedCwdGuard cwdGuard(dir);

  const ModelInspection insp = inspectOnnxModelForNpu(modelPath);
  const HardwareNpuInfo hw = detectHardwareNpu();
  const auto epOpt = selectEpPlugin(requestedEp);
  if (!epOpt.has_value()) {
    res.error = "no_available_ep_for_" + requestedEp;
    return res;
  }
  const EpPluginInfo &ep = *epOpt;
  const std::string key = computeModelCacheKey(modelPath, ep, hw.driverVersion);

  CacheManifest manifest;
  manifest.cacheKey = key;
  manifest.epName = ep.epName;
  manifest.epVersion = ep.version;
  manifest.driverVersion = hw.driverVersion;
  manifest.sourceModel = modelPath;
  manifest.contextModel = cacheContextModelPath(dir, key);

  if (!insp.valid || !insp.npuCompatible) {
    manifest.status = CacheStatus::Failed;
    manifest.reason = insp.reason.empty() ? "incompatible_model" : insp.reason;
    writeCacheManifest(dir, manifest);
    res.manifest = manifest;
    res.error = manifest.reason;
    return res;
  }

  DynamicOrtHandle ort;
  if (!ort.load()) {
    res.error = "failed_to_load_onnxruntime";
    return res;
  }
  const OrtApi *api = ort.api;

  OrtEnv *env = nullptr;
  if (OrtStatus *st = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "zg_npu_compile", &env);
      st != nullptr || !env) {
    if (st) {
      res.error = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    return res;
  }

  OrtMemoryInfo *memInfo = nullptr;
  if (OrtStatus *st = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault,
                                               &memInfo);
      st != nullptr || !memInfo) {
    if (st) {
      res.error = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    api->ReleaseEnv(env);
    return res;
  }

  removeFile(manifest.contextModel);
  OrtSessionOptions *opts = nullptr;
  if (OrtStatus *st = api->CreateSessionOptions(&opts); st != nullptr || !opts) {
    if (st) {
      res.error = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseEnv(env);
    return res;
  }
  auto freeSt = [&](OrtStatus *s) {
    if (s) api->ReleaseStatus(s);
  };
  freeSt(api->SetIntraOpNumThreads(opts, 4));
  freeSt(api->SetInterOpNumThreads(opts, 1));
  freeSt(api->AddSessionConfigEntry(opts, "ep.context_enable", "1"));
  freeSt(api->AddSessionConfigEntry(opts, "ep.context_embed_mode", "1"));
  freeSt(api->AddSessionConfigEntry(opts, "ep.context_file_path",
                                    manifest.contextModel.c_str()));

  std::vector<std::pair<std::string, std::string>> epOpts;
  if (ep.id == "vitisai") {
    epOpts.emplace_back("cache_dir", dir);
    epOpts.emplace_back("cache_key", key);
    epOpts.emplace_back("enable_cache_file_io_in_mem", "0");
  }

  const EpSessionAttachment att =
      attachPluginEpToSessionOptions(api, ort.maxApiVersion, env, opts, ep, epOpts);
  if (!att.attached) {
    api->ReleaseSessionOptions(opts);
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseEnv(env);
    manifest.status = CacheStatus::Failed;
    manifest.reason = att.error;
    writeCacheManifest(dir, manifest);
    res.manifest = manifest;
    res.error = att.error;
    return res;
  }

  const auto t0 = std::chrono::steady_clock::now();
  OrtSession *npuSess = nullptr;
  OrtStatus *cst = api->CreateSession(env, utf8Path(modelPath).c_str(), opts, &npuSess);
  const auto t1 = std::chrono::steady_clock::now();
  api->ReleaseSessionOptions(opts);
  manifest.compileMs =
      std::chrono::duration<double, std::milli>(t1 - t0).count();

  if (cst != nullptr || !npuSess) {
    const std::string msg = cst ? api->GetErrorMessage(cst) : "create_session_null";
    if (cst) api->ReleaseStatus(cst);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, att.registrationName);
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseEnv(env);
    manifest.status = CacheStatus::Failed;
    manifest.reason = "compile_failed: " + msg;
    writeCacheManifest(dir, manifest);
    res.manifest = manifest;
    res.error = manifest.reason;
    return res;
  }

  // Verify context file exists; for VitisAI, never fall back to raw source model as Ready
  // because that would trigger unisolated in-process compilation & CWD signature pollution.
  {
    std::error_code ec;
    if (!fs::is_regular_file(utf8Path(manifest.contextModel), ec) || ec) {
      if (insp.format == ModelFormat::OnnxPreCompiledContext) {
        manifest.contextModel = modelPath;
      } else if (ep.id == "vitisai") {
        api->ReleaseSession(npuSess);
        unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, att.registrationName);
        api->ReleaseMemoryInfo(memInfo);
        api->ReleaseEnv(env);
        manifest.status = CacheStatus::Failed;
        manifest.reason = "context_not_generated";
        writeCacheManifest(dir, manifest);
        res.manifest = manifest;
        res.error = manifest.reason;
        return res;
      } else {
        manifest.contextModel = modelPath;
      }
    }
  }

  SyntheticInputBuffers bufs;
  std::string errMsg;
  std::vector<float> npuOut;
  bool npuAllFinite = true;
  size_t npuFirstOutTotalCount = 0;
  if (!buildSyntheticInputs(api, npuSess, bufs, errMsg) ||
      !runOnceAndCaptureFirstFloatOutput(api, npuSess, memInfo, bufs, &npuOut,
                                         errMsg, &npuAllFinite,
                                         &npuFirstOutTotalCount)) {
    api->ReleaseSession(npuSess);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, att.registrationName);
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseEnv(env);
    manifest.status = CacheStatus::Failed;
    manifest.reason = "npu_run_failed: " + errMsg;
    writeCacheManifest(dir, manifest);
    res.manifest = manifest;
    res.error = manifest.reason;
    return res;
  }

  if (!npuAllFinite) {
    api->ReleaseSession(npuSess);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, att.registrationName);
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseEnv(env);
    if (manifest.contextModel != modelPath) removeFile(manifest.contextModel);
    manifest.status = CacheStatus::Failed;
    manifest.reason = "npu_output_non_finite";
    writeCacheManifest(dir, manifest);
    res.manifest = manifest;
    res.error = manifest.reason;
    return res;
  }

  if (!skipBench) {
    std::vector<double> npuTimes;
    for (int i = 0; i < 7; ++i) {
      const auto a = std::chrono::steady_clock::now();
      if (!runOnceAndCaptureFirstFloatOutput(api, npuSess, memInfo, bufs, nullptr, errMsg)) {
        break;
      }
      const auto b = std::chrono::steady_clock::now();
      npuTimes.push_back(std::chrono::duration<double, std::milli>(b - a).count());
    }
    if (!npuTimes.empty()) {
      std::sort(npuTimes.begin(), npuTimes.end());
      manifest.npuMs = npuTimes[npuTimes.size() / 2];
    }
  }

  api->ReleaseSession(npuSess);
  unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, att.registrationName);

  // Compare against CPU baseline for accuracy (NaN/Inf, size, cosine similarity) & speedup check.
  bool accuracyFailed = false;
  std::string accuracyFailureReason;
  if (!skipBench) {
    OrtSessionOptions *cpuOpts = nullptr;
    if (OrtStatus *st = api->CreateSessionOptions(&cpuOpts); st == nullptr && cpuOpts) {
      freeSt(api->SetIntraOpNumThreads(cpuOpts, 4));
      freeSt(api->SetInterOpNumThreads(cpuOpts, 1));
      OrtSession *cpuSess = nullptr;
      if (OrtStatus *cs = api->CreateSession(env, utf8Path(modelPath).c_str(), cpuOpts, &cpuSess);
          cs == nullptr && cpuSess != nullptr) {
        size_t cpuOutputCount = 0;
        if (OrtStatus *ost = api->SessionGetOutputCount(cpuSess, &cpuOutputCount);
            ost != nullptr) {
          api->ReleaseStatus(ost);
        }
        std::vector<float> cpuOut;
        bool cpuAllFinite = true;
        size_t cpuFirstOutTotalCount = 0;
        if (runOnceAndCaptureFirstFloatOutput(api, cpuSess, memInfo, bufs, &cpuOut,
                                              errMsg, &cpuAllFinite,
                                              &cpuFirstOutTotalCount)) {
          std::vector<double> cpuTimes;
          for (int i = 0; i < 7; ++i) {
            const auto a = std::chrono::steady_clock::now();
            if (!runOnceAndCaptureFirstFloatOutput(api, cpuSess, memInfo, bufs, nullptr, errMsg)) {
              break;
            }
            const auto b = std::chrono::steady_clock::now();
            cpuTimes.push_back(std::chrono::duration<double, std::milli>(b - a).count());
          }
          if (!cpuTimes.empty()) {
            std::sort(cpuTimes.begin(), cpuTimes.end());
            manifest.cpuMs = cpuTimes[cpuTimes.size() / 2];
          }
          if (!cpuAllFinite || cpuOutputCount != bufs.outputNames.size() ||
              cpuFirstOutTotalCount != npuFirstOutTotalCount) {
            accuracyFailed = true;
            accuracyFailureReason = "npu_output_non_finite";
          } else {
            const OutputAccuracyMetrics acc = evaluateOutputAccuracy(cpuOut, npuOut);
            manifest.maxAbsDiff = acc.maxAbsDiff;
            manifest.cosineSimilarity = acc.cosineSimilarity;
            if (!acc.passed) {
              accuracyFailed = true;
              accuracyFailureReason = acc.reason;
            }
          }
        }
        api->ReleaseSession(cpuSess);
      } else if (cs != nullptr) {
        api->ReleaseStatus(cs);
      }
      api->ReleaseSessionOptions(cpuOpts);
    } else if (st != nullptr) {
      api->ReleaseStatus(st);
    }
  }

  api->ReleaseMemoryInfo(memInfo);
  api->ReleaseEnv(env);

  if (accuracyFailed) {
    if (manifest.contextModel != modelPath) removeFile(manifest.contextModel);
    manifest.status = CacheStatus::Failed;
    manifest.reason = accuracyFailureReason.empty() ? "npu_accuracy_mismatch"
                                                    : accuracyFailureReason;
  } else if (!skipBench && manifest.cpuMs > 0.0 && manifest.npuMs > 2.0 &&
             manifest.npuMs > manifest.cpuMs * 1.25) {
    manifest.status = CacheStatus::SlowerThanCpu;
    manifest.reason = "slower_than_cpu";
  } else {
    manifest.status = CacheStatus::Ready;
    manifest.reason = "ok";
  }
  writeCacheManifest(dir, manifest);
  res.ok = (manifest.status == CacheStatus::Ready);
  res.manifest = manifest;
  if (!res.ok) res.error = manifest.reason;
  return res;
#endif
}

BenchResult benchmarkModel(const std::string &modelPath,
                           const std::string &requestedEp, int iters,
                           int warmup, const std::string &cacheDir) {
  BenchResult res;
#if !ZG_NPU_HAS_ORT_C_API
  (void)modelPath;
  (void)requestedEp;
  (void)iters;
  (void)warmup;
  (void)cacheDir;
  res.error = "ort_not_compiled";
  return res;
#else
  iters = std::max(1, iters);
  warmup = std::max(0, warmup);
  const std::string dir = cacheDir.empty() ? npuCacheDir() : cacheDir;
  ensureDir(dir);
  ScopedCwdGuard cwdGuard(dir);

  DynamicOrtHandle ort;
  if (!ort.load()) {
    res.error = "failed_to_load_onnxruntime";
    return res;
  }
  const OrtApi *api = ort.api;

  OrtEnv *env = nullptr;
  if (OrtStatus *st = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "zg_npu_bench", &env);
      st != nullptr || !env) {
    if (st) {
      res.error = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    return res;
  }

  OrtSessionOptions *opts = nullptr;
  if (OrtStatus *st = api->CreateSessionOptions(&opts); st != nullptr || !opts) {
    if (st) {
      res.error = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    api->ReleaseEnv(env);
    return res;
  }
  auto freeSt = [&](OrtStatus *s) {
    if (s) api->ReleaseStatus(s);
  };
  freeSt(api->SetIntraOpNumThreads(opts, 4));
  freeSt(api->SetInterOpNumThreads(opts, 1));
  freeSt(api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL));

  std::string loadModelPath = modelPath;
  std::string regName;
  res.epUsed = "CPUExecutionProvider";

  const std::string req = normalizeAcceleratorProvider(requestedEp);
  if (req != "cpu") {
    const auto epOpt = selectEpPlugin(req);
    if (!epOpt.has_value()) {
      api->ReleaseSessionOptions(opts);
      api->ReleaseEnv(env);
      res.error = "no_available_ep_for_" + req;
      return res;
    }
    const EpPluginInfo &ep = *epOpt;
    const HardwareNpuInfo hw = detectHardwareNpu();
    const std::string key = computeModelCacheKey(modelPath, ep, hw.driverVersion);
    const CacheManifest manifest = readCacheManifest(dir, key);
    if (manifest.status == CacheStatus::Ready && !manifest.contextModel.empty()) {
      loadModelPath = manifest.contextModel;
    }
    std::vector<std::pair<std::string, std::string>> epOpts;
    if (ep.id == "vitisai" && loadModelPath == modelPath) {
      epOpts.emplace_back("cache_dir", dir);
      epOpts.emplace_back("cache_key", key);
      epOpts.emplace_back("enable_cache_file_io_in_mem", "0");
    }
    const EpSessionAttachment att =
        attachPluginEpToSessionOptions(api, ort.maxApiVersion, env, opts, ep, epOpts);
    if (!att.attached) {
      api->ReleaseSessionOptions(opts);
      api->ReleaseEnv(env);
      res.error = att.error;
      return res;
    }
    regName = att.registrationName;
    res.epUsed = att.epName;
  }

  const auto tCreate0 = std::chrono::steady_clock::now();
  OrtSession *sess = nullptr;
  OrtStatus *cst = api->CreateSession(env, utf8Path(loadModelPath).c_str(), opts, &sess);
  const auto tCreate1 = std::chrono::steady_clock::now();
  api->ReleaseSessionOptions(opts);
  res.createMs = std::chrono::duration<double, std::milli>(tCreate1 - tCreate0).count();

  if (cst != nullptr || !sess) {
    res.error = cst ? api->GetErrorMessage(cst) : "create_session_null";
    if (cst) api->ReleaseStatus(cst);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, regName);
    api->ReleaseEnv(env);
    return res;
  }

  OrtMemoryInfo *memInfo = nullptr;
  if (OrtStatus *st = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault,
                                               &memInfo);
      st != nullptr || !memInfo) {
    if (st) {
      res.error = api->GetErrorMessage(st);
      api->ReleaseStatus(st);
    }
    api->ReleaseSession(sess);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, regName);
    api->ReleaseEnv(env);
    return res;
  }

  SyntheticInputBuffers bufs;
  std::string errMsg;
  if (!buildSyntheticInputs(api, sess, bufs, errMsg)) {
    res.error = errMsg;
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseSession(sess);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, regName);
    api->ReleaseEnv(env);
    return res;
  }

  const auto tf0 = std::chrono::steady_clock::now();
  if (!runOnceAndCaptureFirstFloatOutput(api, sess, memInfo, bufs, nullptr, errMsg)) {
    res.error = errMsg;
    api->ReleaseMemoryInfo(memInfo);
    api->ReleaseSession(sess);
    unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, regName);
    api->ReleaseEnv(env);
    return res;
  }
  const auto tf1 = std::chrono::steady_clock::now();
  res.firstRunMs = std::chrono::duration<double, std::milli>(tf1 - tf0).count();

  for (int i = 1; i < warmup; ++i) {
    if (!runOnceAndCaptureFirstFloatOutput(api, sess, memInfo, bufs, nullptr, errMsg)) {
      res.error = errMsg;
      break;
    }
  }

  std::vector<double> times;
  times.reserve(static_cast<size_t>(iters));
  if (res.error.empty()) {
    for (int i = 0; i < iters; ++i) {
      const auto a = std::chrono::steady_clock::now();
      if (!runOnceAndCaptureFirstFloatOutput(api, sess, memInfo, bufs, nullptr, errMsg)) {
        res.error = errMsg;
        break;
      }
      const auto b = std::chrono::steady_clock::now();
      times.push_back(std::chrono::duration<double, std::milli>(b - a).count());
    }
  }

  api->ReleaseMemoryInfo(memInfo);
  api->ReleaseSession(sess);
  unregisterPluginEpIfNeeded(api, ort.maxApiVersion, env, regName);
  api->ReleaseEnv(env);

  if (!times.empty()) {
    std::sort(times.begin(), times.end());
    res.minMs = times.front();
    res.medianMs = times[times.size() / 2];
    const size_t p95Idx =
        std::min(times.size() - 1, static_cast<size_t>(std::ceil(times.size() * 0.95)) - 1);
    res.p95Ms = times[p95Idx];
  }
  res.ok = (res.error.empty() && static_cast<int>(times.size()) == iters);
  return res;
#endif
}

DesktopAcceleratorProbe probeDesktopAccelerators() {
  DesktopAcceleratorProbe out;
  out.schemaVersion = 1;
#ifdef _WIN32
  out.platform = "windows";
#elif defined(__APPLE__)
  out.platform = "macos";
#else
  out.platform = "linux";
#endif
  out.epUserDir = userEpDir();
  out.cacheDir = npuCacheDir();

#if ZG_NPU_HAS_ORT_C_API
  DynamicOrtHandle ort;
  if (ort.load()) {
    out.ortVersion = ort.version;
    out.ortApiVersion = ort.maxApiVersion;
  }
#endif

  const HardwareNpuInfo hw = detectHardwareNpu();
  out.npuDetected = hw.detected;
  out.npuName = hw.name;
  out.driverVersion = hw.driverVersion;
  out.providers = discoverEpPlugins();

  const Settings settings = Settings::load();

  // 1. Reranker (`lm_step.ort`) — permanently pinned to CPU.
  {
    const auto rp = resolveGuessRerankerPaths();
    out.reranker.modelName =
        rp.valid() ? pathToUtf8(utf8Path(rp.ortPath).filename()) : kGuessRerankerModelFileName;
    out.reranker.modelPath = rp.ortPath;
    out.reranker.installed = rp.valid();
    out.reranker.format = rp.valid() ? "ort_cpu_fused" : "missing";
    out.reranker.npuCompatible = false;
    out.reranker.configuredProvider = "cpu";
    out.reranker.activeProvider = "cpu";
    out.reranker.cacheStatus = "not_applicable";
    out.reranker.reason = rp.valid() ? "ort_cpu_fused_pinned_cpu" : "missing_file";
  }

  auto populateOnnxSlot = [&](ModelProbeEntry &slot, const std::string &modelPath,
                              const std::string &configuredProvider,
                              bool isSpeechSlot,
                              bool fixedChunkNpuSupported) {
    slot.configuredProvider = configuredProvider;
    if (isSpeechSlot) {
      slot.hasSherpaPluginEpV2 = true;
      slot.sherpaPluginEpV2 = probeSherpaPluginEpV2();
    }
    if (modelPath.empty()) {
      slot.installed = false;
      slot.format = "missing";
      slot.npuCompatible = false;
      slot.activeProvider = "cpu";
      slot.cacheStatus = "not_applicable";
      slot.reason = "missing_file";
      return;
    }
    slot.installed = true;
    slot.modelPath = modelPath;
    slot.modelName = pathToUtf8(utf8Path(modelPath).filename());
    const ModelInspection insp = inspectOnnxModelForNpu(modelPath);
    slot.format = modelFormatToString(insp.format);
    slot.npuCompatible = insp.npuCompatible;
    slot.activeProvider = "cpu";
    slot.cacheStatus = "missing";

    if (!insp.npuCompatible) {
      slot.cacheStatus = "not_applicable";
      slot.reason = insp.reason;
      return;
    }

    // P0 #1 consistency: sherpa-onnx offline variable-frame models (Qwen3-ASR, SenseVoice,
    // offline X-ASR) stay on CPU until chunking/padding adapters exist.
    if (isSpeechSlot && !fixedChunkNpuSupported) {
      slot.npuCompatible = false;
      slot.cacheStatus = "not_applicable";
      if (configuredProvider == "cpu") {
        slot.reason = "configured_cpu";
      } else if (configuredProvider == "cuda") {
        slot.activeProvider = "cuda";
        slot.reason = "ok";
      } else if (configuredProvider == "coreml") {
#ifdef __APPLE__
        slot.activeProvider = "coreml";
        slot.reason = "ok";
#else
        slot.reason = "ep_not_installed";
#endif
      } else {
        slot.reason = "dynamic_frames_unsupported_on_npu";
      }
      return;
    }

    const auto epOpt = selectEpPlugin(
        configuredProvider == "cpu" ? "auto" : configuredProvider, out.providers);
    if (!epOpt.has_value()) {
      slot.reason = out.npuDetected ? "ep_not_installed" : "npu_not_detected";
      return;
    }

    const std::string key = computeModelCacheKey(modelPath, *epOpt, out.driverVersion);
    const CacheManifest m = readCacheManifest(out.cacheDir, key);
    slot.cacheStatus = cacheStatusToString(m.status);
    if (m.status == CacheStatus::Ready || m.status == CacheStatus::SlowerThanCpu) {
      if (std::isfinite(m.cpuMs) && m.cpuMs > 0.0) slot.cpuMs = m.cpuMs;
      if (std::isfinite(m.npuMs) && m.npuMs > 0.0) slot.npuMs = m.npuMs;
    }

    if (configuredProvider == "cpu") {
      slot.reason = "configured_cpu";
    } else if (isSpeechSlot && !slot.sherpaPluginEpV2) {
      slot.activeProvider = "cpu";
      slot.reason =
          (configuredProvider == "qnn") ? "qnn_native_unavailable" : "sherpa_no_plugin_ep";
    } else if (m.status == CacheStatus::Ready) {
      slot.activeProvider = epOpt->id;
      slot.reason = "npu_ready";
    } else if (m.status == CacheStatus::Missing) {
      slot.reason = "pending_precompile";
    } else {
      slot.reason = m.reason.empty() ? cacheStatusToString(m.status) : m.reason;
    }
  };

  // 2. Sentence Guess CSC model (always prefer NPU QDQ variant when probing capability,
  // matching findActiveSpeechPrimaryModel so Settings sees installed NPU models even under guess_provider=cpu).
  {
    const auto csc = resolveActiveGuessCscPaths({}, /*preferNpuModel=*/true);
    populateOnnxSlot(out.guess, csc.first, settings.guessProvider,
                     /*isSpeechSlot=*/false, /*fixedChunkNpuSupported=*/true);
  }

  // 3. Desktop Speech primary ASR model.
  {
    const ActiveSpeechModelSelection speechSel = findActiveSpeechPrimaryModel(settings);
    populateOnnxSlot(out.speech, speechSel.modelPath, settings.voiceProvider,
                     /*isSpeechSlot=*/true, speechSel.fixedChunkNpu);
  }

  return out;
}

std::string desktopAcceleratorProbeToJson(const DesktopAcceleratorProbe &probe) {
  auto writeModel = [](std::ostringstream &os, const ModelProbeEntry &m) {
    os << "{\n"
       << "      \"model_name\": \"" << jsonEscape(m.modelName) << "\",\n"
       << "      \"model_path\": \"" << jsonEscape(m.modelPath) << "\",\n"
       << "      \"format\": \"" << jsonEscape(m.format) << "\",\n"
       << "      \"installed\": " << (m.installed ? "true" : "false") << ",\n"
       << "      \"npu_compatible\": " << (m.npuCompatible ? "true" : "false") << ",\n"
       << "      \"configured_provider\": \"" << jsonEscape(m.configuredProvider) << "\",\n"
       << "      \"active_provider\": \"" << jsonEscape(m.activeProvider) << "\",\n"
       << "      \"cache_status\": \"" << jsonEscape(m.cacheStatus) << "\",\n"
       << "      \"reason\": \"" << jsonEscape(m.reason) << "\"";
    if (m.hasSherpaPluginEpV2) {
      os << ",\n      \"sherpa_plugin_ep_v2\": "
         << (m.sherpaPluginEpV2 ? "true" : "false");
    }
    if (std::isfinite(m.cpuMs) && m.cpuMs > 0.0) {
      os << ",\n      \"cpu_ms\": " << std::fixed << std::setprecision(3) << m.cpuMs;
    }
    if (std::isfinite(m.npuMs) && m.npuMs > 0.0) {
      os << ",\n      \"npu_ms\": " << std::fixed << std::setprecision(3) << m.npuMs;
    }
    os << "\n    }";
  };

  std::ostringstream os;
  os.imbue(std::locale::classic());
  os << "{\n"
     << "  \"schema_version\": " << probe.schemaVersion << ",\n"
     << "  \"platform\": \"" << jsonEscape(probe.platform) << "\",\n"
     << "  \"ort_version\": \"" << jsonEscape(probe.ortVersion) << "\",\n"
     << "  \"ort_api_version\": " << probe.ortApiVersion << ",\n"
     << "  \"npu_detected\": " << (probe.npuDetected ? "true" : "false") << ",\n"
     << "  \"npu_name\": \"" << jsonEscape(probe.npuName) << "\",\n"
     << "  \"driver_version\": \"" << jsonEscape(probe.driverVersion) << "\",\n"
     << "  \"ep_user_dir\": \"" << jsonEscape(probe.epUserDir) << "\",\n"
     << "  \"cache_dir\": \"" << jsonEscape(probe.cacheDir) << "\",\n"
     << "  \"providers\": [\n";
  for (size_t i = 0; i < probe.providers.size(); ++i) {
    const auto &p = probe.providers[i];
    os << "    {\n"
       << "      \"id\": \"" << jsonEscape(p.id) << "\",\n"
       << "      \"ep_name\": \"" << jsonEscape(p.epName) << "\",\n"
       << "      \"device_type\": \"" << jsonEscape(p.deviceType) << "\",\n"
       << "      \"vendor\": \"" << jsonEscape(p.vendor) << "\",\n"
       << "      \"source\": \"" << jsonEscape(p.source) << "\",\n"
       << "      \"version\": \"" << jsonEscape(p.version) << "\",\n"
       << "      \"certified\": " << (p.certified ? "true" : "false") << ",\n"
       << "      \"available\": " << (p.available ? "true" : "false") << ",\n"
       << "      \"library_path\": \"" << jsonEscape(p.resolvedLibraryPath.empty() ? p.libraryPath : p.resolvedLibraryPath) << "\"\n"
       << "    }" << (i + 1 < probe.providers.size() ? "," : "") << "\n";
  }
  os << "  ],\n"
     << "  \"models\": {\n"
     << "    \"reranker\": ";
  writeModel(os, probe.reranker);
  os << ",\n"
     << "    \"guess\": ";
  writeModel(os, probe.guess);
  os << ",\n"
     << "    \"speech\": ";
  writeModel(os, probe.speech);
  os << "\n  }\n}\n";
  return os.str();
}

}  // namespace zg::npu
