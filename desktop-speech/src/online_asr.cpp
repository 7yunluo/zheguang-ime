// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "online_asr.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <winhttp.h>
#else
#include <fcntl.h>
#include <signal.h>
#include <sys/wait.h>
#include <unistd.h>
#endif

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <random>

#include "core/paths.h"
#include "speech_text_clean.h"

namespace zg::speech {

extern const uint8_t kEmbeddedProbeWav[];
extern const size_t kEmbeddedProbeWavSize;

namespace {

constexpr DWORD kConnectTimeoutMs = 10000;
constexpr DWORD kReadTimeoutMs = 30000;
constexpr DWORD kTestTimeoutMs = 15000;
constexpr size_t kMaxResponseBytes = 4u * 1024u * 1024u;

std::string toLowerAscii(std::string_view s) {
  std::string out(s);
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  return out;
}

std::string_view trimWs(std::string_view s) {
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

bool containsSv(std::string_view s, std::string_view sub) {
  return s.find(sub) != std::string_view::npos;
}

bool startsWithSv(std::string_view s, std::string_view p) {
  return s.size() >= p.size() && s.substr(0, p.size()) == p;
}

bool endsWithSv(std::string_view s, std::string_view suf) {
  return s.size() >= suf.size() && s.substr(s.size() - suf.size()) == suf;
}

std::string replaceAll(std::string_view text, std::string_view from, std::string_view to) {
  if (from.empty()) return std::string(text);
  std::string out;
  out.reserve(text.size() + 32);
  size_t pos = 0;
  while (pos < text.size()) {
    const size_t hit = text.find(from, pos);
    if (hit == std::string_view::npos) {
      out.append(text.substr(pos));
      break;
    }
    out.append(text.substr(pos, hit - pos));
    out.append(to);
    pos = hit + from.size();
  }
  return out;
}

std::string firstLine(std::string_view s) {
  const size_t nl = s.find('\n');
  std::string_view line = (nl == std::string_view::npos) ? s : s.substr(0, nl);
  if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
  return std::string(trimWs(line));
}

std::string utf8TruncateCodepoints(std::string_view s, size_t maxCps) {
  size_t cps = 0;
  size_t i = 0;
  while (i < s.size() && cps < maxCps) {
    const unsigned char c = static_cast<unsigned char>(s[i]);
    size_t step = 1;
    if ((c & 0xE0u) == 0xC0u) step = 2;
    else if ((c & 0xF0u) == 0xE0u) step = 3;
    else if ((c & 0xF8u) == 0xF0u) step = 4;
    if (i + step > s.size()) break;
    i += step;
    ++cps;
  }
  return std::string(s.substr(0, i));
}

bool isMultipartAsrModel(std::string_view lowerModel) {
  if (lowerModel.empty()) return false;
  return containsSv(lowerModel, "whisper") ||
         containsSv(lowerModel, "transcribe") ||
         containsSv(lowerModel, "sensevoice") ||
         containsSv(lowerModel, "telespeech") ||
         containsSv(lowerModel, "paraformer") ||
         containsSv(lowerModel, "glm-asr") ||
         containsSv(lowerModel, "voxtral") ||
         containsSv(lowerModel, "fun-asr") ||
         containsSv(lowerModel, "funasr");
}

void appendU32LE(std::vector<uint8_t> &out, uint32_t v) {
  out.push_back(static_cast<uint8_t>(v & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 16) & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 24) & 0xFFu));
}

void appendU16LE(std::vector<uint8_t> &out, uint16_t v) {
  out.push_back(static_cast<uint8_t>(v & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
}

void appendAscii(std::vector<uint8_t> &out, std::string_view s) {
  out.insert(out.end(), s.begin(), s.end());
}

bool hasErrorField(const JsonValue &obj) {
  static const char *const kErrorKeys[] = {
      "error", "err", "errcode", "err_code", "error_code",
      "code", "message", "msg", "detail", "errors",
  };
  for (const char *key : kErrorKeys) {
    const JsonValue *v = obj.find(key);
    if (!v || v->isNull()) continue;
    if (v->isString()) {
      if (!trimWs(v->asString()).empty()) return true;
    } else if (v->isNumber()) {
      if (v->asDouble() != 0.0) return true;
    } else if (v->isBool()) {
      if (v->asBool()) return true;
    } else if (const auto *arr = v->asArray()) {
      if (!arr->empty()) return true;
    } else if (const auto *sub = v->asObject()) {
      if (!sub->empty()) return true;
    } else {
      return true;
    }
  }
  return false;
}

std::string stringField(const JsonValue *obj, std::string_view key) {
  if (!obj) return {};
  const JsonValue *v = obj->find(key);
  if (!v || v->isNull()) return {};
  if (v->isString()) return std::string(trimWs(v->asString()));
  if (v->isInt()) return std::to_string(v->asInt());
  if (v->isDouble()) return jsonStringify(*v);
  return {};
}

std::string formatExtractedValue(const JsonValue &val) {
  if (val.isNull()) return {};
  if (val.isString()) return val.asString();
  if (const auto *arr = val.asArray()) {
    if (arr->empty()) return {};
    std::string joined;
    for (const auto &item : *arr) {
      if (item.isString() && !item.asString().empty()) {
        joined += item.asString();
      } else if (item.isObject()) {
        const JsonValue *t = item.find("text");
        if (t && t->isString() && !t->asString().empty()) {
          joined += t->asString();
        }
      }
    }
    return joined.empty() ? jsonStringify(val) : joined;
  }
  if (val.isObject()) {
    const JsonValue *t = val.find("text");
    if (t && t->isString()) return t->asString();
    return jsonStringify(val);
  }
  return jsonStringify(val);
}

std::string maskSecret(std::string_view text, std::string_view secret) {
  const std::string_view trimmed = trimWs(secret);
  if (text.empty() || trimmed.size() < 6) return std::string(text);
  return replaceAll(text, trimmed, "***");
}

std::string normalizeLanguageHint(std::string_view hint) {
  const std::string lower = toLowerAscii(hint);
  if (lower == "zh" || lower == "yue") return "zh";
  if (lower == "en") return "en";
  if (lower == "ja") return "ja";
  return {};
}

std::string randomBoundary() {
  std::random_device rd;
  uint64_t a = (static_cast<uint64_t>(rd()) << 32) ^ static_cast<uint64_t>(rd());
  uint64_t b = (static_cast<uint64_t>(rd()) << 32) ^ static_cast<uint64_t>(rd());
  char buf[64];
  std::snprintf(buf, sizeof(buf), "----ZgBoundary%016llx%016llx",
                static_cast<unsigned long long>(a),
                static_cast<unsigned long long>(b));
  return buf;
}

std::vector<uint8_t> buildMultipartBody(const OnlineAsrConfig &config,
                                        const std::vector<uint8_t> &wavBytes,
                                        const std::string &lang,
                                        std::string &outContentType) {
  const std::string boundary = randomBoundary();
  outContentType = "multipart/form-data; boundary=" + boundary;
  std::vector<uint8_t> body;
  body.reserve(wavBytes.size() + 1024);

  auto writeField = [&](std::string_view name, std::string_view value) {
    appendAscii(body, "--" + boundary + "\r\n");
    appendAscii(body, "Content-Disposition: form-data; name=\"" + std::string(name) + "\"\r\n\r\n");
    appendAscii(body, value);
    appendAscii(body, "\r\n");
  };

  const std::string_view model = trimWs(config.model);
  if (!model.empty()) writeField("model", model);
  if (!lang.empty()) writeField("language", lang);
  const std::string_view prompt = trimWs(config.prompt);
  if (!prompt.empty()) writeField("prompt", prompt);

  appendAscii(body, "--" + boundary + "\r\n");
  appendAscii(body, "Content-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n");
  appendAscii(body, "Content-Type: audio/wav\r\n\r\n");
  body.insert(body.end(), wavBytes.begin(), wavBytes.end());
  appendAscii(body, "\r\n--" + boundary + "--\r\n");
  return body;
}

std::vector<uint8_t> buildJsonBody(const OnlineAsrConfig &config,
                                   const std::vector<uint8_t> &wavBytes,
                                   const std::string &lang,
                                   std::string &outContentType) {
  outContentType = "application/json; charset=utf-8";
  const std::string b64 = base64Encode(wavBytes.data(), wavBytes.size());
  const std::string rendered = renderOnlineAsrJsonBody(
      config.jsonBodyTemplate, trimWs(config.model), b64, lang, trimWs(config.prompt));
  return std::vector<uint8_t>(rendered.begin(), rendered.end());
}

bool urlHasHost(std::string_view url) {
  const std::string_view t = trimWs(url);
  size_t schemeEnd = std::string_view::npos;
  if (startsWithSv(t, "https://")) schemeEnd = 8;
  else if (startsWithSv(t, "http://")) schemeEnd = 7;
  else return false;
  const std::string_view rest = t.substr(schemeEnd);
  if (rest.empty()) return false;
  const size_t end = rest.find_first_of("/?#:");
  const std::string_view host = (end == std::string_view::npos) ? rest : rest.substr(0, end);
  return !host.empty();
}

struct HttpResponse {
  bool transportOk = false;
  int statusCode = 0;
  std::string body;
  std::string error;
};

#ifdef _WIN32
std::wstring utf8ToWide(std::string_view utf8) {
  if (utf8.empty()) return {};
  const int needed = MultiByteToWideChar(
      CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
  if (needed <= 0) return {};
  std::wstring out(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()),
                      out.data(), needed);
  return out;
}

std::string formatWin32Error(DWORD err) {
  wchar_t *msg = nullptr;
  const DWORD flags = FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM |
                      FORMAT_MESSAGE_IGNORE_INSERTS;
  const DWORD len = FormatMessageW(
      flags, nullptr, err, MAKELANGID(LANG_NEUTRAL, SUBLANG_DEFAULT),
      reinterpret_cast<LPWSTR>(&msg), 0, nullptr);
  if (len == 0 || !msg) {
    char buf[64];
    std::snprintf(buf, sizeof(buf), "网络请求错误（错误码 %lu）", static_cast<unsigned long>(err));
    return buf;
  }
  const int needed = WideCharToMultiByte(CP_UTF8, 0, msg, static_cast<int>(len),
                                         nullptr, 0, nullptr, nullptr);
  std::string out;
  if (needed > 0) {
    out.resize(static_cast<size_t>(needed));
    WideCharToMultiByte(CP_UTF8, 0, msg, static_cast<int>(len), out.data(), needed,
                        nullptr, nullptr);
  }
  LocalFree(msg);
  return firstLine(out);
}

struct ScopedHInternet {
  HINTERNET handle = nullptr;
  ScopedHInternet() = default;
  explicit ScopedHInternet(HINTERNET h) : handle(h) {}
  ~ScopedHInternet() {
    if (handle) WinHttpCloseHandle(handle);
  }
  ScopedHInternet(const ScopedHInternet &) = delete;
  ScopedHInternet &operator=(const ScopedHInternet &) = delete;
};

HttpResponse httpRequestInternal(std::string_view method,
                                 const std::string &url,
                                 const std::string &apiKey,
                                 const std::string &contentType,
                                 const std::vector<uint8_t> &body,
                                 DWORD readTimeoutMs,
                                 const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  HttpResponse resp;
  if (cancelToken && cancelToken->isCancelled()) {
    resp.error = "已取消";
    return resp;
  }

  const std::wstring wUrl = utf8ToWide(trimWs(url));
  URL_COMPONENTSW parts{};
  parts.dwStructSize = sizeof(parts);
  parts.dwSchemeLength = static_cast<DWORD>(-1);
  parts.dwHostNameLength = static_cast<DWORD>(-1);
  parts.dwUrlPathLength = static_cast<DWORD>(-1);
  parts.dwExtraInfoLength = static_cast<DWORD>(-1);
  if (!WinHttpCrackUrl(wUrl.c_str(), static_cast<DWORD>(wUrl.size()), 0, &parts)) {
    resp.error = "无效的接口地址";
    return resp;
  }

  const std::wstring host(parts.lpszHostName, parts.dwHostNameLength);
  std::wstring path(parts.lpszUrlPath, parts.dwUrlPathLength);
  if (parts.dwExtraInfoLength > 0) {
    path.append(parts.lpszExtraInfo, parts.dwExtraInfoLength);
  }
  if (path.empty()) path = L"/";
  const bool isHttps = (parts.nScheme == INTERNET_SCHEME_HTTPS);

  HINTERNET rawSession = WinHttpOpen(
      L"ZheGuangSpeech/0.1",
      WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
      WINHTTP_NO_PROXY_NAME,
      WINHTTP_NO_PROXY_BYPASS,
      0);
  if (!rawSession) {
    rawSession = WinHttpOpen(
        L"ZheGuangSpeech/0.1",
        WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
        WINHTTP_NO_PROXY_NAME,
        WINHTTP_NO_PROXY_BYPASS,
        0);
  }
  ScopedHInternet session(rawSession);
  if (!session.handle) {
    resp.error = formatWin32Error(GetLastError());
    return resp;
  }

  WinHttpSetTimeouts(session.handle,
                     static_cast<int>(kConnectTimeoutMs),
                     static_cast<int>(kConnectTimeoutMs),
                     static_cast<int>(readTimeoutMs),
                     static_cast<int>(readTimeoutMs));

  ScopedHInternet connect(WinHttpConnect(session.handle, host.c_str(), parts.nPort, 0));
  if (!connect.handle) {
    resp.error = formatWin32Error(GetLastError());
    return resp;
  }

  const std::wstring wMethod = method.empty() ? L"POST" : utf8ToWide(method);
  const DWORD reqFlags = isHttps ? WINHTTP_FLAG_SECURE : 0;
  HINTERNET rawRequest = WinHttpOpenRequest(
      connect.handle,
      wMethod.c_str(),
      path.c_str(),
      nullptr,
      WINHTTP_NO_REFERER,
      WINHTTP_DEFAULT_ACCEPT_TYPES,
      reqFlags);
  if (!rawRequest) {
    resp.error = formatWin32Error(GetLastError());
    return resp;
  }

  struct SharedReq {
    std::mutex mu;
    HINTERNET h = nullptr;
    void close() {
      HINTERNET toClose = nullptr;
      {
        std::lock_guard<std::mutex> lock(mu);
        toClose = h;
        h = nullptr;
      }
      if (toClose) WinHttpCloseHandle(toClose);
    }
  };
  auto sharedReq = std::make_shared<SharedReq>();
  sharedReq->h = rawRequest;
  struct ReqGuard {
    std::shared_ptr<SharedReq> sr;
    std::shared_ptr<OnlineCancelToken> token;
    ~ReqGuard() {
      if (token) token->clearAbortCallback();
      sr->close();
    }
  } guard{sharedReq, cancelToken};

  if (cancelToken) {
    cancelToken->setAbortCallback([sharedReq]() { sharedReq->close(); });
    if (cancelToken->isCancelled()) {
      resp.error = "已取消";
      return resp;
    }
  }

  std::wstring headers = L"Accept: application/json\r\n";
  if (!contentType.empty()) {
    headers += L"Content-Type: " + utf8ToWide(contentType) + L"\r\n";
  }
  const std::string_view keyTrimmed = trimWs(apiKey);
  if (!keyTrimmed.empty()) {
    headers += L"Authorization: Bearer " + utf8ToWide(keyTrimmed) + L"\r\n";
  }

  const DWORD bodyLen = static_cast<DWORD>(body.size());
  BOOL ok = WinHttpSendRequest(
      rawRequest,
      headers.c_str(),
      static_cast<DWORD>(headers.size()),
      bodyLen > 0 ? const_cast<uint8_t *>(body.data()) : WINHTTP_NO_REQUEST_DATA,
      bodyLen,
      bodyLen,
      0);
  if (!ok) {
    if (cancelToken && cancelToken->isCancelled()) {
      resp.error = "已取消";
    } else {
      resp.error = formatWin32Error(GetLastError());
    }
    return resp;
  }

  if (!WinHttpReceiveResponse(rawRequest, nullptr)) {
    if (cancelToken && cancelToken->isCancelled()) {
      resp.error = "已取消";
    } else {
      resp.error = formatWin32Error(GetLastError());
    }
    return resp;
  }

  DWORD statusCode = 0;
  DWORD statusSize = sizeof(statusCode);
  WinHttpQueryHeaders(
      rawRequest,
      WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
      WINHTTP_HEADER_NAME_BY_INDEX,
      &statusCode,
      &statusSize,
      WINHTTP_NO_HEADER_INDEX);
  resp.statusCode = static_cast<int>(statusCode);

  for (;;) {
    if (cancelToken && cancelToken->isCancelled()) {
      resp.error = "已取消";
      return resp;
    }
    DWORD avail = 0;
    if (!WinHttpQueryDataAvailable(rawRequest, &avail)) {
      resp.error = formatWin32Error(GetLastError());
      return resp;
    }
    if (avail == 0) break;
    if (resp.body.size() + avail > kMaxResponseBytes) {
      avail = static_cast<DWORD>(kMaxResponseBytes - resp.body.size());
      if (avail == 0) break;
    }
    const size_t offset = resp.body.size();
    resp.body.resize(offset + avail);
    DWORD read = 0;
    if (!WinHttpReadData(rawRequest, resp.body.data() + offset, avail, &read)) {
      resp.error = formatWin32Error(GetLastError());
      return resp;
    }
    resp.body.resize(offset + read);
    if (read == 0) break;
  }

  resp.transportOk = true;
  return resp;
}

HttpResponse httpPost(const std::string &url,
                      const std::string &apiKey,
                      const std::string &contentType,
                      const std::vector<uint8_t> &body,
                      DWORD readTimeoutMs,
                      const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  return httpRequestInternal("POST", url, apiKey, contentType, body, readTimeoutMs, cancelToken);
}

std::string executableDir() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) return {};
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  return zg::pathToUtf8(std::filesystem::path(buf).parent_path());
}
#else
using DWORD = uint32_t;

std::string writeTempBytes(const void *data, size_t len, const char *suffix) {
  std::string tmpl = "/tmp/zg_speech_XXXXXX";
  int fd = mkstemp(tmpl.data());
  if (fd < 0) return {};
  const auto *p = static_cast<const uint8_t *>(data);
  size_t off = 0;
  while (off < len) {
    const ssize_t w = write(fd, p + off, len - off);
    if (w <= 0) {
      close(fd);
      unlink(tmpl.c_str());
      return {};
    }
    off += static_cast<size_t>(w);
  }
  close(fd);
  (void)suffix;
  return tmpl;
}

HttpResponse httpRequestInternal(std::string_view method,
                                 const std::string &url,
                                 const std::string &apiKey,
                                 const std::string &contentType,
                                 const std::vector<uint8_t> &body,
                                 DWORD readTimeoutMs,
                                 const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  HttpResponse resp;
  if (cancelToken && cancelToken->isCancelled()) {
    resp.error = "已取消";
    return resp;
  }
  const std::string methodStr = method.empty() ? std::string("POST") : std::string(method);
  const bool hasBody = (methodStr != "GET" && methodStr != "HEAD");
  std::string bodyPath;
  if (hasBody) {
    bodyPath = writeTempBytes(body.data(), body.size(), ".body");
    if (bodyPath.empty()) {
      resp.error = "无法创建临时请求文件";
      return resp;
    }
  }
  std::string cfg = "header = \"Accept: application/json\"\n";
  if (!contentType.empty()) {
    cfg += "header = \"Content-Type: " + contentType + "\"\n";
  }
  const std::string_view keyTrimmed = trimWs(apiKey);
  if (!keyTrimmed.empty()) {
    cfg += "header = \"Authorization: Bearer " + std::string(keyTrimmed) + "\"\n";
  }
  cfg += "url = \"" + jsonEscape(trimWs(url)) + "\"\n";
  const std::string cfgPath = writeTempBytes(cfg.data(), cfg.size(), ".cfg");
  if (cfgPath.empty()) {
    if (!bodyPath.empty()) unlink(bodyPath.c_str());
    resp.error = "无法创建临时配置文件";
    return resp;
  }

  int pipefd[2];
  if (pipe(pipefd) != 0) {
    if (!bodyPath.empty()) unlink(bodyPath.c_str());
    unlink(cfgPath.c_str());
    resp.error = "无法创建管道";
    return resp;
  }

  const int maxTimeSec = std::max(1, static_cast<int>((readTimeoutMs + 999) / 1000));
  const std::string maxTimeStr = std::to_string(maxTimeSec);
  const std::string dataArg = hasBody ? ("@" + bodyPath) : std::string();

  pid_t pid = fork();
  if (pid < 0) {
    close(pipefd[0]);
    close(pipefd[1]);
    if (!bodyPath.empty()) unlink(bodyPath.c_str());
    unlink(cfgPath.c_str());
    resp.error = "无法启动 curl";
    return resp;
  }
  if (pid == 0) {
    dup2(pipefd[1], STDOUT_FILENO);
    close(pipefd[0]);
    close(pipefd[1]);
    int devNull = open("/dev/null", O_WRONLY);
    if (devNull >= 0) {
      dup2(devNull, STDERR_FILENO);
      close(devNull);
    }
    if (hasBody) {
      execlp("curl", "curl", "-s", "-X", methodStr.c_str(),
             "--connect-timeout", "10",
             "--max-time", maxTimeStr.c_str(),
             "-K", cfgPath.c_str(),
             "--data-binary", dataArg.c_str(),
             "-w", "\n%{http_code}",
             static_cast<char *>(nullptr));
    } else {
      execlp("curl", "curl", "-s", "-X", methodStr.c_str(),
             "--connect-timeout", "10",
             "--max-time", maxTimeStr.c_str(),
             "-K", cfgPath.c_str(),
             "-w", "\n%{http_code}",
             static_cast<char *>(nullptr));
    }
    _exit(127);
  }

  close(pipefd[1]);
  if (cancelToken) {
    cancelToken->setAbortCallback([pid]() { kill(pid, SIGTERM); });
  }
  char buf[4096];
  std::string output;
  for (;;) {
    const ssize_t n = read(pipefd[0], buf, sizeof(buf));
    if (n <= 0) break;
    if (output.size() + static_cast<size_t>(n) <= kMaxResponseBytes + 32) {
      output.append(buf, static_cast<size_t>(n));
    }
  }
  close(pipefd[0]);
  int status = 0;
  waitpid(pid, &status, 0);
  if (cancelToken) cancelToken->clearAbortCallback();
  if (!bodyPath.empty()) unlink(bodyPath.c_str());
  unlink(cfgPath.c_str());

  if (cancelToken && cancelToken->isCancelled()) {
    resp.error = "已取消";
    return resp;
  }
  if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
    resp.error = "网络请求失败（curl 退出码）";
    return resp;
  }
  const size_t nl = output.rfind('\n');
  if (nl == std::string::npos) {
    resp.error = "无效的 HTTP 响应";
    return resp;
  }
  resp.statusCode = std::atoi(output.c_str() + nl + 1);
  resp.body = output.substr(0, nl);
  resp.transportOk = (resp.statusCode > 0);
  if (!resp.transportOk) resp.error = "网络连接失败";
  return resp;
}

HttpResponse httpPost(const std::string &url,
                      const std::string &apiKey,
                      const std::string &contentType,
                      const std::vector<uint8_t> &body,
                      DWORD readTimeoutMs,
                      const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  return httpRequestInternal("POST", url, apiKey, contentType, body, readTimeoutMs, cancelToken);
}

std::string executableDir() { return {}; }
#endif

// ---- Compact FIPS 180-4 SHA-256 ----
inline uint32_t rotr32(uint32_t x, uint32_t n) {
  return (x >> n) | (x << (32u - n));
}

}  // namespace

std::string_view onlineAsrFormatCode(OnlineAsrRequestFormat fmt) {
  return fmt == OnlineAsrRequestFormat::kJson ? "json" : "multipart";
}

OnlineAsrRequestFormat parseOnlineAsrFormat(std::string_view code) {
  return toLowerAscii(trimWs(code)) == "json" ? OnlineAsrRequestFormat::kJson
                                              : OnlineAsrRequestFormat::kMultipart;
}

namespace online_asr_bodies {
bool isBuiltIn(std::string_view body) {
  return body == kDashScopeCompatAsr || body == kDashScopeNativeAsr ||
         body == kDashScopeNativeOmni || body == kDashScopeCompatOmni ||
         body == kOpenAiChatAudio || body == kGeminiGenerateContent ||
         body == kCustomDefault;
}
}  // namespace online_asr_bodies

const std::vector<OnlineAsrPreset> &allOnlineAsrPresets() {
  static const std::vector<OnlineAsrPreset> kPresets = {
      {"openai", "OpenAI", "https://api.openai.com/v1/audio/transcriptions",
       "gpt-4o-mini-transcribe", OnlineAsrRequestFormat::kMultipart, "", "text", true},
      {"groq", "Groq", "https://api.groq.com/openai/v1/audio/transcriptions",
       "whisper-large-v3-turbo", OnlineAsrRequestFormat::kMultipart, "", "text", true},
      {"siliconflow", "硅基流动 SiliconFlow",
       "https://api.siliconflow.cn/v1/audio/transcriptions",
       "FunAudioLLM/SenseVoiceSmall", OnlineAsrRequestFormat::kMultipart, "", "text", true},
      {"dashscope", "阿里百炼 DashScope",
       "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
       "qwen3-asr-flash", OnlineAsrRequestFormat::kJson,
       online_asr_bodies::kDashScopeCompatAsr, "choices[0].message.content", true},
      {"qwen_token_plan", "千问 Token Plan",
       "https://token-plan.maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation",
       "qwen-audio-3.0-asr-flash", OnlineAsrRequestFormat::kJson,
       online_asr_bodies::kDashScopeNativeAsr, "text", true},
      {"custom", "自定义接口", "", "", OnlineAsrRequestFormat::kMultipart,
       online_asr_bodies::kCustomDefault, "text", false},
  };
  return kPresets;
}

const OnlineAsrPreset &findOnlineAsrPreset(std::string_view id) {
  const auto &presets = allOnlineAsrPresets();
  for (const auto &p : presets) {
    if (id == p.id) return p;
  }
  return presets.front();  // default = OPENAI
}

bool isPresetDefaultUrl(std::string_view url) {
  const std::string_view t = trimWs(url);
  if (t.empty()) return false;
  for (const auto &p : allOnlineAsrPresets()) {
    if (std::string_view(p.defaultUrl) == t) return true;
  }
  return false;
}

bool isPresetDefaultModel(std::string_view model) {
  const std::string_view t = trimWs(model);
  if (t.empty()) return false;
  for (const auto &p : allOnlineAsrPresets()) {
    if (std::string_view(p.defaultModel) == t) return true;
  }
  return false;
}

bool OnlineAsrTemplateMatch::isClearlyMismatched(
    OnlineAsrRequestFormat currentFormat,
    std::string_view currentJsonBody,
    std::string_view currentResponsePath) const {
  if (format != currentFormat) return true;
  if (trimWs(responsePath) != trimWs(currentResponsePath)) return true;
  if (format == OnlineAsrRequestFormat::kJson) {
    const std::string_view trimmedBody = trimWs(currentJsonBody);
    if (trimmedBody.empty()) return true;
    if (trimmedBody != trimWs(jsonBodyTemplate) &&
        online_asr_bodies::isBuiltIn(trimmedBody)) {
      return true;
    }
  }
  return false;
}

std::optional<OnlineAsrTemplateMatch> matchOnlineAsrTemplate(
    std::string_view model,
    std::string_view url) {
  const std::string m = toLowerAscii(trimWs(model));
  const std::string u = toLowerAscii(trimWs(url));
  const bool isTokenPlanHost = containsSv(u, "token-plan.maas.");
  const bool isNativeMultimodalUrl = containsSv(u, "/multimodal-generation/generation");
  const bool isTranscriptionsUrl = endsWithSv(u, "/audio/transcriptions") ||
                                   endsWithSv(u, "/audio/translations") ||
                                   containsSv(u, "/audio/transcriptions?") ||
                                   containsSv(u, "/audio/translations?");
  const bool isChatCompletionsUrl = endsWithSv(u, "/chat/completions") ||
                                    containsSv(u, "/chat/completions?");
  const bool isGeminiNativeUrl = containsSv(u, "generativelanguage.googleapis.com") ||
                                 containsSv(u, ":generatecontent");

  const auto &dashscope = findOnlineAsrPreset("dashscope");
  const auto &tokenPlan = findOnlineAsrPreset("qwen_token_plan");

  // 1. Qwen Token Plan / native multimodal ASR.
  if (startsWithSv(m, "qwen-audio-3") ||
      (containsSv(m, "qwen-audio") && containsSv(m, "asr"))) {
    OnlineAsrTemplateMatch match;
    match.label = "千问原生多模态 ASR";
    match.format = OnlineAsrRequestFormat::kJson;
    match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeNativeAsr);
    match.responsePath = (isNativeMultimodalUrl && containsSv(u, "aliyuncs.com") && !isTokenPlanHost)
                             ? "output.choices[0].message.content"
                             : "text";
    match.suggestedUrl = tokenPlan.defaultUrl;
    match.replacePresetDefaultUrl = true;
    return match;
  }

  // 2. DashScope Qwen3-ASR / Qwen-ASR family.
  if (startsWithSv(m, "qwen3-asr") || startsWithSv(m, "qwen-asr") ||
      containsSv(m, "/qwen3-asr") || containsSv(m, "/qwen-asr")) {
    OnlineAsrTemplateMatch match;
    if (isTranscriptionsUrl) {
      match.label = "OpenAI Whisper 表单";
      match.format = OnlineAsrRequestFormat::kMultipart;
      match.responsePath = "text";
    } else if (isNativeMultimodalUrl || isTokenPlanHost) {
      match.label = isTokenPlanHost ? "千问 Token Plan 原生多模态" : "千问原生多模态 ASR";
      match.format = OnlineAsrRequestFormat::kJson;
      match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeNativeAsr);
      match.responsePath = isTokenPlanHost ? "text" : "output.choices[0].message.content";
      if (isTokenPlanHost) {
        match.suggestedModel = tokenPlan.defaultModel;
        match.replacePresetDefaultModel = true;
      }
    } else {
      match.label = "阿里百炼兼容 Chat 模式";
      match.format = OnlineAsrRequestFormat::kJson;
      match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeCompatAsr);
      match.responsePath = "choices[0].message.content";
      match.suggestedUrl = dashscope.defaultUrl;
      match.replacePresetDefaultUrl = false;
    }
    return match;
  }

  // 3. Qwen Omni / Qwen2-Audio.
  if (containsSv(m, "qwen") &&
      (containsSv(m, "omni") || containsSv(m, "qwen2-audio") || containsSv(m, "qwen-audio"))) {
    OnlineAsrTemplateMatch match;
    match.format = OnlineAsrRequestFormat::kJson;
    if (isNativeMultimodalUrl || isTokenPlanHost) {
      match.label = "千问原生多模态转写";
      match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeNativeOmni);
      match.responsePath = isTokenPlanHost ? "text" : "output.choices[0].message.content";
    } else {
      match.label = "千问多模态 Chat 转写";
      match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeCompatOmni);
      match.responsePath = "choices[0].message.content";
    }
    return match;
  }

  // 4. OpenAI Chat Audio.
  if ((containsSv(m, "gpt-4o") && containsSv(m, "audio")) ||
      startsWithSv(m, "gpt-audio") || containsSv(m, "/gpt-audio")) {
    OnlineAsrTemplateMatch match;
    match.label = "OpenAI Chat Audio";
    match.format = OnlineAsrRequestFormat::kJson;
    match.jsonBodyTemplate = std::string(online_asr_bodies::kOpenAiChatAudio);
    match.responsePath = "choices[0].message.content";
    return match;
  }

  // 5. Gemini native / OpenAI-compat multimodal audio.
  if (isGeminiNativeUrl) {
    OnlineAsrTemplateMatch match;
    match.label = "Gemini 原生接口";
    match.format = OnlineAsrRequestFormat::kJson;
    match.jsonBodyTemplate = std::string(online_asr_bodies::kGeminiGenerateContent);
    match.responsePath = "candidates[0].content.parts[0].text";
    return match;
  }
  if (startsWithSv(m, "gemini-") || containsSv(m, "/gemini-")) {
    OnlineAsrTemplateMatch match;
    match.label = "OpenAI 兼容多模态音频";
    match.format = OnlineAsrRequestFormat::kJson;
    match.jsonBodyTemplate = std::string(online_asr_bodies::kOpenAiChatAudio);
    match.responsePath = "choices[0].message.content";
    return match;
  }

  // 6. Standard OpenAI Whisper multipart models.
  if (isMultipartAsrModel(m)) {
    OnlineAsrTemplateMatch match;
    match.label = "OpenAI Whisper 表单";
    match.format = OnlineAsrRequestFormat::kMultipart;
    match.responsePath = "text";
    return match;
  }

  // 7. URL path fallback.
  if (isNativeMultimodalUrl || isTokenPlanHost) {
    OnlineAsrTemplateMatch match;
    match.label = isTokenPlanHost ? "千问 Token Plan 原生多模态" : "千问原生多模态 ASR";
    match.format = OnlineAsrRequestFormat::kJson;
    match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeNativeAsr);
    match.responsePath = isTokenPlanHost ? "text" : "output.choices[0].message.content";
    if (isTokenPlanHost) {
      match.suggestedModel = tokenPlan.defaultModel;
      match.replacePresetDefaultModel = true;
    }
    return match;
  }
  if (isTranscriptionsUrl) {
    OnlineAsrTemplateMatch match;
    match.label = "OpenAI Whisper 表单";
    match.format = OnlineAsrRequestFormat::kMultipart;
    match.responsePath = "text";
    return match;
  }
  if (isChatCompletionsUrl) {
    OnlineAsrTemplateMatch match;
    match.label = "Chat Completions 多模态音频";
    match.format = OnlineAsrRequestFormat::kJson;
    match.jsonBodyTemplate = std::string(online_asr_bodies::kDashScopeCompatAsr);
    match.responsePath = "choices[0].message.content";
    return match;
  }
  return std::nullopt;
}

std::vector<uint8_t> encodeWavPcm16Mono(const uint8_t *pcmBytes,
                                        size_t byteCount,
                                        int sampleRate) {
  const uint32_t dataLen = static_cast<uint32_t>(byteCount & ~size_t{1});
  constexpr uint16_t kChannels = 1;
  constexpr uint16_t kBitsPerSample = 16;
  const uint32_t sr = static_cast<uint32_t>(std::max(8000, sampleRate));
  const uint32_t byteRate = sr * kChannels * kBitsPerSample / 8u;
  const uint16_t blockAlign = kChannels * kBitsPerSample / 8u;

  std::vector<uint8_t> out;
  out.reserve(44 + dataLen);
  appendAscii(out, "RIFF");
  appendU32LE(out, 36u + dataLen);
  appendAscii(out, "WAVE");
  appendAscii(out, "fmt ");
  appendU32LE(out, 16u);
  appendU16LE(out, 1u);
  appendU16LE(out, kChannels);
  appendU32LE(out, sr);
  appendU32LE(out, byteRate);
  appendU16LE(out, blockAlign);
  appendU16LE(out, kBitsPerSample);
  appendAscii(out, "data");
  appendU32LE(out, dataLen);
  if (pcmBytes && dataLen > 0) {
    out.insert(out.end(), pcmBytes, pcmBytes + dataLen);
  }
  return out;
}

std::vector<uint8_t> encodeWavPcm16Mono(const int16_t *samples,
                                        size_t sampleCount,
                                        int sampleRate) {
  if (!samples || sampleCount == 0) {
    return encodeWavPcm16Mono(static_cast<const uint8_t *>(nullptr), 0, sampleRate);
  }
  // Emit explicit little-endian PCM16 bytes.
  std::vector<uint8_t> pcm;
  pcm.reserve(sampleCount * 2);
  for (size_t i = 0; i < sampleCount; ++i) {
    appendU16LE(pcm, static_cast<uint16_t>(samples[i]));
  }
  return encodeWavPcm16Mono(pcm.data(), pcm.size(), sampleRate);
}

std::vector<uint8_t> silenceWav(int durationMs, int sampleRate) {
  const int clampedMs = std::max(100, durationMs);
  const size_t samples = static_cast<size_t>(sampleRate) * static_cast<size_t>(clampedMs) / 1000u;
  std::vector<uint8_t> pcm(samples * 2, 0);
  return encodeWavPcm16Mono(pcm.data(), pcm.size(), sampleRate);
}

std::vector<uint8_t> probeSpeechWav() {
  auto isValidWav = [](const uint8_t *data, size_t size) {
    return data && size > 44 && data[0] == 'R' && data[1] == 'I' &&
           data[2] == 'F' && data[3] == 'F';
  };

  // Prefer external <exeDir>/data/asr_probe.wav when staged alongside binary.
  const std::string exeDir = executableDir();
  if (!exeDir.empty()) {
    const std::string externalPath = exeDir + "/data/asr_probe.wav";
    const std::string bytes = zg::readFile(externalPath);
    if (bytes.size() > 44 &&
        isValidWav(reinterpret_cast<const uint8_t *>(bytes.data()), bytes.size())) {
      return std::vector<uint8_t>(bytes.begin(), bytes.end());
    }
  }
  if (isValidWav(kEmbeddedProbeWav, kEmbeddedProbeWavSize)) {
    return std::vector<uint8_t>(kEmbeddedProbeWav, kEmbeddedProbeWav + kEmbeddedProbeWavSize);
  }
  return silenceWav(1000, 16000);
}

std::string base64Encode(const uint8_t *data, size_t len) {
  static constexpr char kTable[] =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  if (!data || len == 0) return {};
  std::string out;
  out.reserve(((len + 2) / 3) * 4);
  size_t i = 0;
  while (i + 3 <= len) {
    const uint32_t n = (static_cast<uint32_t>(data[i]) << 16) |
                       (static_cast<uint32_t>(data[i + 1]) << 8) |
                       static_cast<uint32_t>(data[i + 2]);
    out.push_back(kTable[(n >> 18) & 0x3Fu]);
    out.push_back(kTable[(n >> 12) & 0x3Fu]);
    out.push_back(kTable[(n >> 6) & 0x3Fu]);
    out.push_back(kTable[n & 0x3Fu]);
    i += 3;
  }
  if (i < len) {
    uint32_t n = static_cast<uint32_t>(data[i]) << 16;
    if (i + 1 < len) n |= static_cast<uint32_t>(data[i + 1]) << 8;
    out.push_back(kTable[(n >> 18) & 0x3Fu]);
    out.push_back(kTable[(n >> 12) & 0x3Fu]);
    out.push_back((i + 1 < len) ? kTable[(n >> 6) & 0x3Fu] : '=');
    out.push_back('=');
  }
  return out;
}

std::string renderOnlineAsrJsonBody(std::string_view tmpl,
                                    std::string_view model,
                                    std::string_view audioBase64,
                                    std::string_view language,
                                    std::string_view prompt) {
  std::string out = replaceAll(tmpl, "{{model}}", jsonEscape(model));
  out = replaceAll(out, "{{audio_base64}}", jsonEscape(audioBase64));
  out = replaceAll(out, "{{language}}", jsonEscape(language));
  out = replaceAll(out, "{{prompt}}", jsonEscape(prompt));
  return out;
}

bool isEmptySpeechHttp400(int statusCode, std::string_view body) {
  if (statusCode != 400) return false;
  const auto root = parseJson(trimWs(body));
  if (!root.has_value() || !root->isObject() || root->asObject()->empty()) return false;
  if (hasErrorField(*root)) return false;

  const JsonValue *topTextV = root->find("text");
  const bool topTextEmpty = (topTextV && topTextV->isString() && topTextV->asString().empty());

  const JsonValue *sentence = root->find("sentence");
  bool sentenceTextEmpty = false;
  bool sentenceWordsEmpty = false;
  if (sentence && sentence->isObject()) {
    const JsonValue *st = sentence->find("text");
    const JsonValue *sw = sentence->find("words");
    sentenceTextEmpty = (st && st->isString() && st->asString().empty());
    sentenceWordsEmpty = (sw && sw->isArray() && sw->asArray()->empty());
  }

  const JsonValue *reqIdV = root->find("request_id");
  const bool hasReqId = (reqIdV && reqIdV->isString() && !trimWs(reqIdV->asString()).empty());
  const JsonValue *topWordsV = root->find("words");
  const bool topWordsEmpty = (topWordsV && topWordsV->isArray() && topWordsV->asArray()->empty());

  if (topTextEmpty && (sentenceTextEmpty || hasReqId || topWordsEmpty)) return true;
  if (sentenceTextEmpty && sentenceWordsEmpty) return true;

  const JsonValue *output = root->find("output");
  if (output && output->isObject() && !hasErrorField(*output)) {
    const JsonValue *outText = output->find("text");
    if (outText && outText->isString() && outText->asString().empty()) return true;
    const JsonValue *choices = output->find("choices");
    const JsonValue *first = (choices && choices->isArray()) ? choices->at(0) : nullptr;
    const JsonValue *msg = (first && first->isObject()) ? first->find("message") : nullptr;
    const JsonValue *content = (msg && msg->isObject()) ? msg->find("content") : nullptr;
    if (content) {
      if (content->isString() && content->asString().empty()) return true;
      if (content->isArray() && content->asArray()->empty()) return true;
    }
  }
  return false;
}

bool extractTextByPath(std::string_view body,
                       std::string_view path,
                       bool allowEmptyResult,
                       std::string &outText,
                       std::string &outError) {
  outText.clear();
  outError.clear();
  const std::string_view trimmed = trimWs(body);
  if (trimmed.empty()) {
    if (allowEmptyResult) return true;
    outError = "服务端返回空响应";
    return false;
  }
  const auto tokens = parseJsonPath(path);
  if (tokens.empty()) {
    outText.assign(trimmed);
    return true;
  }
  const auto root = parseJson(trimmed);
  if (!root.has_value()) {
    if (allowEmptyResult) {
      outText.assign(trimmed);
      return true;
    }
    outError = "响应不是有效的 JSON 格式";
    return false;
  }
  const JsonValue *cur = &(*root);
  for (const auto &tok : tokens) {
    if (tok.isIndex) {
      cur = (tok.index >= 0) ? cur->at(static_cast<size_t>(tok.index)) : nullptr;
    } else {
      cur = cur->find(tok.key);
    }
    if (!cur || cur->isNull()) {
      outError = "响应解析失败：未找到路径 " + std::string(trimWs(path));
      return false;
    }
  }
  outText = formatExtractedValue(*cur);
  return true;
}

std::string extractErrorMessage(std::string_view body, std::string_view secret) {
  const std::string_view trimmed = trimWs(body);
  if (trimmed.empty()) return {};
  const auto root = parseJson(trimmed);
  std::string raw;
  if (!root.has_value() || !root->isObject()) {
    raw = (!trimmed.empty() && trimmed.front() == '<') ? std::string{} : firstLine(trimmed);
  } else {
    const JsonValue *errObj = root->find("error");
    const JsonValue *errMap = (errObj && errObj->isObject()) ? errObj : nullptr;
    raw = stringField(errMap, "message");
    if (raw.empty()) raw = stringField(errMap, "code");
    if (raw.empty()) raw = stringField(&(*root), "error");
    if (raw.empty()) raw = stringField(&(*root), "message");
    if (raw.empty()) raw = stringField(&(*root), "msg");
    if (raw.empty()) raw = stringField(&(*root), "detail");
    if (raw.empty()) raw = stringField(&(*root), "code");
  }
  const std::string single = firstLine(raw);
  const std::string masked = maskSecret(single, secret);
  return utf8TruncateCodepoints(masked, 120);
}

std::string formatHttpError(int statusCode, std::string_view detail) {
  const std::string d(detail);
  const std::string codeStr = std::to_string(statusCode);
  switch (statusCode) {
    case 401:
    case 403:
      return "认证失败（HTTP " + codeStr + "）" +
             (d.empty() ? "，请检查 API Key" : "：" + d);
    case 404:
      return "接口地址或模型不存在（HTTP 404）" +
             (d.empty() ? "，请检查请求 URL 与模型名称" : "：" + d);
    case 429:
      return "请求过于频繁或额度不足（HTTP 429）" +
             (d.empty() ? "" : "：" + d);
    default:
      return "请求失败（HTTP " + codeStr + "）" +
             (d.empty() ? "" : "：" + d);
  }
}

std::string sha256Hex(std::string_view input) {
  static constexpr std::array<uint32_t, 64> k = {
      0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
      0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
      0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
      0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
      0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
      0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
      0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
      0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u,
  };
  uint32_t h[8] = {
      0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
      0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u,
  };

  std::vector<uint8_t> msg(input.begin(), input.end());
  const uint64_t bitLen = static_cast<uint64_t>(msg.size()) * 8u;
  msg.push_back(0x80u);
  while ((msg.size() % 64u) != 56u) msg.push_back(0x00u);
  for (int i = 7; i >= 0; --i) {
    msg.push_back(static_cast<uint8_t>((bitLen >> (i * 8)) & 0xFFu));
  }

  for (size_t off = 0; off < msg.size(); off += 64) {
    uint32_t w[64]{};
    for (int i = 0; i < 16; ++i) {
      const size_t idx = off + static_cast<size_t>(i) * 4;
      w[i] = (static_cast<uint32_t>(msg[idx]) << 24) |
             (static_cast<uint32_t>(msg[idx + 1]) << 16) |
             (static_cast<uint32_t>(msg[idx + 2]) << 8) |
             static_cast<uint32_t>(msg[idx + 3]);
    }
    for (int i = 16; i < 64; ++i) {
      const uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
      const uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
      w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3];
    uint32_t e = h[4], f = h[5], g = h[6], hh = h[7];
    for (int i = 0; i < 64; ++i) {
      const uint32_t S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
      const uint32_t ch = (e & f) ^ ((~e) & g);
      const uint32_t temp1 = hh + S1 + ch + k[static_cast<size_t>(i)] + w[i];
      const uint32_t S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
      const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
      const uint32_t temp2 = S0 + maj;
      hh = g; g = f; f = e; e = d + temp1;
      d = c; c = b; b = a; a = temp1 + temp2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d;
    h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
  }

  static constexpr char kHex[] = "0123456789abcdef";
  std::string out(64, '0');
  for (int i = 0; i < 8; ++i) {
    for (int b = 0; b < 4; ++b) {
      const uint8_t byte = static_cast<uint8_t>((h[i] >> ((3 - b) * 8)) & 0xFFu);
      const size_t pos = static_cast<size_t>(i * 8 + b * 2);
      out[pos] = kHex[(byte >> 4) & 0x0Fu];
      out[pos + 1] = kHex[byte & 0x0Fu];
    }
  }
  return out;
}

// ---- OnlineAsrConfig ----

OnlineAsrConfig OnlineAsrConfig::fromSettings(const zg::Settings &settings) {
  OnlineAsrConfig cfg;
  cfg.providerId = settings.voiceOnlineProvider.empty() ? "openai" : settings.voiceOnlineProvider;
  cfg.url = settings.voiceOnlineUrl;
  cfg.apiKey = settings.voiceOnlineApiKey;
  cfg.model = settings.voiceOnlineModel;
  cfg.format = parseOnlineAsrFormat(settings.voiceOnlineFormat);
  cfg.jsonBodyTemplate = settings.voiceOnlineJsonBody;
  cfg.responsePath = settings.voiceOnlineResponsePath.empty() ? "text" : settings.voiceOnlineResponsePath;
  cfg.prompt = settings.voiceOnlinePrompt;
  return cfg;
}

OnlineAsrConfig OnlineAsrConfig::fromJson(const JsonValue &obj, const OnlineAsrConfig &fallback) {
  OnlineAsrConfig cfg = fallback;
  if (!obj.isObject()) return cfg;
  if (const auto *v = obj.find("provider")) cfg.providerId = v->asStringOr(cfg.providerId);
  if (const auto *v = obj.find("url")) cfg.url = v->asStringOr(cfg.url);
  if (const auto *v = obj.find("api_key")) cfg.apiKey = v->asStringOr(cfg.apiKey);
  if (const auto *v = obj.find("model")) cfg.model = v->asStringOr(cfg.model);
  if (const auto *v = obj.find("format")) cfg.format = parseOnlineAsrFormat(v->asString());
  if (const auto *v = obj.find("json_body")) cfg.jsonBodyTemplate = v->asStringOr(cfg.jsonBodyTemplate);
  if (const auto *v = obj.find("response_path")) cfg.responsePath = v->asStringOr(cfg.responsePath);
  if (const auto *v = obj.find("prompt")) cfg.prompt = v->asStringOr(cfg.prompt);
  return cfg;
}

std::string OnlineAsrConfig::signature() const {
  std::string raw;
  raw.append(trimWs(providerId)); raw.push_back('|');
  raw.append(trimWs(url)); raw.push_back('|');
  raw.append(trimWs(apiKey)); raw.push_back('|');
  raw.append(trimWs(model)); raw.push_back('|');
  raw.append(onlineAsrFormatCode(format)); raw.push_back('|');
  raw.append(trimWs(jsonBodyTemplate)); raw.push_back('|');
  raw.append(trimWs(responsePath));
  return sha256Hex(raw).substr(0, 24);
}

bool OnlineAsrConfig::isConfigured() const {
  if (!urlHasHost(url)) return false;
  const auto &preset = findOnlineAsrPreset(providerId);
  if (preset.requiresApiKey && trimWs(apiKey).empty()) return false;
  if (format == OnlineAsrRequestFormat::kJson) {
    if (trimWs(jsonBodyTemplate).empty()) return false;
    if (containsSv(jsonBodyTemplate, "{{model}}") && trimWs(model).empty()) return false;
  } else if (trimWs(model).empty()) {
    return false;
  }
  return true;
}

// ---- OnlineCancelToken ----

void OnlineCancelToken::cancel() {
  cancelled_.store(true, std::memory_order_release);
  std::function<void()> cb;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    cb = std::move(abortCb_);
    abortCb_ = nullptr;
  }
  if (cb) cb();
}

void OnlineCancelToken::setAbortCallback(std::function<void()> cb) {
  bool alreadyCancelled = false;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (cancelled_.load(std::memory_order_acquire)) {
      alreadyCancelled = true;
    } else {
      abortCb_ = std::move(cb);
    }
  }
  if (alreadyCancelled && cb) cb();
}

void OnlineCancelToken::clearAbortCallback() {
  std::lock_guard<std::mutex> lock(mutex_);
  abortCb_ = nullptr;
}

// ---- OnlineAsrClient ----

namespace {
OnlineAsrTranscribeResult executeOnlineAsr(
    const OnlineAsrConfig &config,
    const std::vector<uint8_t> &wavBytes,
    std::string_view languageHint,
    DWORD readTimeoutMs,
    bool allowEmptyResult,
    const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  OnlineAsrTranscribeResult result;
  if (cancelToken && cancelToken->isCancelled()) {
    result.error = "已取消";
    return result;
  }
  const std::string lang = normalizeLanguageHint(languageHint);
  std::string contentType;
  const std::vector<uint8_t> body =
      (config.format == OnlineAsrRequestFormat::kJson)
          ? buildJsonBody(config, wavBytes, lang, contentType)
          : buildMultipartBody(config, wavBytes, lang, contentType);

  const HttpResponse http = httpPost(
      std::string(trimWs(config.url)),
      std::string(trimWs(config.apiKey)),
      contentType,
      body,
      readTimeoutMs,
      cancelToken);

  if (!http.transportOk) {
    result.error = http.error.empty() ? "网络请求失败" : http.error;
    return result;
  }
  if (http.statusCode < 200 || http.statusCode >= 300) {
    if (isEmptySpeechHttp400(http.statusCode, http.body)) {
      result.success = true;
      result.text.clear();
      return result;
    }
    const std::string detail = extractErrorMessage(http.body, config.apiKey);
    result.error = formatHttpError(http.statusCode, detail);
    return result;
  }

  std::string extracted;
  std::string parseErr;
  if (!extractTextByPath(http.body, config.responsePath, allowEmptyResult, extracted, parseErr)) {
    result.error = parseErr;
    return result;
  }
  result.success = true;
  result.text = std::move(extracted);
  return result;
}
}  // namespace

OnlineAsrTestResult OnlineAsrClient::testConnection(const OnlineAsrConfig &config) {
  OnlineAsrTestResult res;
  if (!config.isConfigured()) {
    res.message = "请先填写完整的接口地址、模型与 API Key";
    return res;
  }
  const auto started = std::chrono::steady_clock::now();
  const auto wav = probeSpeechWav();
  const auto exec = executeOnlineAsr(config, wav, "zh", kTestTimeoutMs, true, nullptr);
  const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                           std::chrono::steady_clock::now() - started)
                           .count();
  res.latencyMs = std::max<int64_t>(1, elapsed);
  if (exec.success) {
    res.success = true;
    res.text = cleanSenseVoice(exec.text);
    const std::string preview = utf8TruncateCodepoints(res.text, 40);
    if (!preview.empty()) {
      res.message = "连接成功（" + std::to_string(res.latencyMs) + "ms）：" + preview;
    } else {
      res.message = "连接成功（" + std::to_string(res.latencyMs) + "ms）";
    }
  } else {
    res.success = false;
    res.message = exec.error.empty() ? "连接失败" : exec.error;
  }
  return res;
}

HttpJsonResponse httpJsonRequest(
    std::string_view method,
    const std::string &url,
    const std::string &apiKey,
    const std::string &jsonBody,
    uint32_t readTimeoutMs,
    const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  std::vector<uint8_t> payload;
  std::string contentType;
  if (method != "GET" && method != "HEAD") {
    contentType = "application/json; charset=UTF-8";
    payload.assign(jsonBody.begin(), jsonBody.end());
  }
  const HttpResponse raw = httpRequestInternal(
      method, url, apiKey, contentType, payload, static_cast<DWORD>(readTimeoutMs), cancelToken);
  HttpJsonResponse out;
  out.transportOk = raw.transportOk;
  out.statusCode = raw.statusCode;
  out.body = raw.body;
  out.error = raw.error;
  return out;
}

OnlineAsrTranscribeResult OnlineAsrClient::transcribe(
    const OnlineAsrConfig &config,
    const std::vector<uint8_t> &wavBytes,
    std::string_view languageHint,
    const std::shared_ptr<OnlineCancelToken> &cancelToken) {
  OnlineAsrTranscribeResult out;
  if (!config.isConfigured()) {
    out.error = "在线语音接口未配置完整";
    return out;
  }
  out = executeOnlineAsr(config, wavBytes, languageHint, kReadTimeoutMs, false, cancelToken);
  if (out.success) {
    out.text = cleanSenseVoice(out.text);
  }
  return out;
}

}  // namespace zg::speech
