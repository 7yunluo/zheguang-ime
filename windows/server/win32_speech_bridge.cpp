// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "win32_speech_bridge.h"

#include <sddl.h>
#include <shlobj.h>

#include <algorithm>
#include <charconv>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <sstream>
#include <vector>

#include "core/paths.h"

namespace zg::server {
namespace {

std::wstring utf8ToWide(const std::string& s) {
  if (s.empty()) return {};
  const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  if (n <= 0) return {};
  std::wstring out(static_cast<size_t>(n), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), n);
  return out;
}

std::string wideToUtf8(const std::wstring& w) {
  if (w.empty()) return {};
  const int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()),
                                    nullptr, 0, nullptr, nullptr);
  if (n <= 0) return {};
  std::string out(static_cast<size_t>(n), '\0');
  WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), out.data(), n,
                      nullptr, nullptr);
  return out;
}

std::string jsonEscape(const std::string& s) {
  std::string out;
  out.reserve(s.size() + 8);
  out.push_back('"');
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
  out.push_back('"');
  return out;
}

void appendUtf8Codepoint(std::string& out, uint32_t cp) {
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

bool parseHex4(const std::string& s, size_t pos, uint32_t& out) {
  if (pos + 4 > s.size()) return false;
  uint32_t val = 0;
  for (size_t i = 0; i < 4; ++i) {
    const char c = s[pos + i];
    uint32_t d = 0;
    if (c >= '0' && c <= '9') d = static_cast<uint32_t>(c - '0');
    else if (c >= 'a' && c <= 'f') d = static_cast<uint32_t>(10 + (c - 'a'));
    else if (c >= 'A' && c <= 'F') d = static_cast<uint32_t>(10 + (c - 'A'));
    else return false;
    val = (val << 4) | d;
  }
  out = val;
  return true;
}

class FlatJsonReader {
 public:
  explicit FlatJsonReader(const std::string& src) : s_(src) {}

  bool parseObject(const std::function<void(const std::string&, const std::string&, bool)>& onField) {
    skipWs();
    if (pos_ >= s_.size() || s_[pos_] != '{') return false;
    ++pos_;
    skipWs();
    if (pos_ < s_.size() && s_[pos_] == '}') {
      ++pos_;
      return true;
    }
    while (pos_ < s_.size()) {
      skipWs();
      std::string key;
      if (!parseString(key)) return false;
      skipWs();
      if (pos_ >= s_.size() || s_[pos_] != ':') return false;
      ++pos_;
      skipWs();
      if (pos_ >= s_.size()) return false;
      if (s_[pos_] == '"') {
        std::string val;
        if (!parseString(val)) return false;
        onField(key, val, true);
      } else if (s_[pos_] == '{' || s_[pos_] == '[') {
        if (!skipComposite()) return false;
      } else {
        const size_t start = pos_;
        while (pos_ < s_.size() && s_[pos_] != ',' && s_[pos_] != '}' &&
               s_[pos_] != ' ' && s_[pos_] != '\t' && s_[pos_] != '\r' && s_[pos_] != '\n') {
          ++pos_;
        }
        onField(key, s_.substr(start, pos_ - start), false);
      }
      skipWs();
      if (pos_ < s_.size() && s_[pos_] == ',') {
        ++pos_;
        continue;
      }
      if (pos_ < s_.size() && s_[pos_] == '}') {
        ++pos_;
        return true;
      }
      return false;
    }
    return false;
  }

 private:
  void skipWs() {
    while (pos_ < s_.size() &&
           (s_[pos_] == ' ' || s_[pos_] == '\t' || s_[pos_] == '\r' || s_[pos_] == '\n')) {
      ++pos_;
    }
  }

  bool parseString(std::string& out) {
    if (pos_ >= s_.size() || s_[pos_] != '"') return false;
    ++pos_;
    out.clear();
    while (pos_ < s_.size()) {
      const char c = s_[pos_++];
      if (c == '"') return true;
      if (c != '\\') {
        out.push_back(c);
        continue;
      }
      if (pos_ >= s_.size()) return false;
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
          uint32_t u1 = 0;
          if (!parseHex4(s_, pos_, u1)) return false;
          pos_ += 4;
          if (u1 >= 0xD800u && u1 <= 0xDBFFu && pos_ + 6 <= s_.size() &&
              s_[pos_] == '\\' && s_[pos_ + 1] == 'u') {
            uint32_t u2 = 0;
            if (parseHex4(s_, pos_ + 2, u2) && u2 >= 0xDC00u && u2 <= 0xDFFFu) {
              pos_ += 6;
              const uint32_t cp = 0x10000u + (((u1 - 0xD800u) << 10) | (u2 - 0xDC00u));
              appendUtf8Codepoint(out, cp);
              break;
            }
          }
          appendUtf8Codepoint(out, u1);
          break;
        }
        default:
          out.push_back(esc);
          break;
      }
    }
    return false;
  }

  bool skipComposite() {
    int depth = 0;
    while (pos_ < s_.size()) {
      const char c = s_[pos_];
      if (c == '"') {
        std::string dummy;
        if (!parseString(dummy)) return false;
        continue;
      }
      if (c == '{' || c == '[') {
        ++depth;
      } else if (c == '}' || c == ']') {
        --depth;
        ++pos_;
        if (depth <= 0) return true;
        continue;
      }
      ++pos_;
    }
    return false;
  }

  const std::string& s_;
  size_t pos_ = 0;
};

std::wstring currentUserSidString() {
  HANDLE token = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
    return L"user";
  }
  DWORD len = 0;
  GetTokenInformation(token, TokenUser, nullptr, 0, &len);
  if (len == 0) {
    CloseHandle(token);
    return L"user";
  }
  std::vector<uint8_t> buf(len);
  std::wstring sidStr = L"user";
  if (GetTokenInformation(token, TokenUser, buf.data(), len, &len)) {
    const auto* tu = reinterpret_cast<const TOKEN_USER*>(buf.data());
    LPWSTR rawSid = nullptr;
    if (ConvertSidToStringSidW(tu->User.Sid, &rawSid) && rawSid != nullptr) {
      sidStr = rawSid;
      LocalFree(rawSid);
    }
  }
  CloseHandle(token);
  return sidStr;
}

bool fileExistsW(const std::wstring& path) {
  if (path.empty()) return false;
  const DWORD attr = GetFileAttributesW(path.c_str());
  return attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

bool spawnHiddenSpeechDaemon(const std::wstring& exePath,
                             const std::wstring& args,
                             HANDLE& outProcess) {
  outProcess = nullptr;
  if (exePath.empty()) return false;

  std::wstring cmdLine = L"\"" + exePath + L"\"";
  if (!args.empty()) {
    cmdLine.push_back(L' ');
    cmdLine += args;
  }

  SECURITY_ATTRIBUTES sa{};
  sa.nLength = sizeof(sa);
  sa.bInheritHandle = TRUE;
  HANDLE hNul = CreateFileW(L"NUL", GENERIC_READ | GENERIC_WRITE,
                            FILE_SHARE_READ | FILE_SHARE_WRITE, &sa,
                            OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);

  HANDLE inheritList[1]{};
  DWORD inheritCount = 0;
  if (hNul != nullptr && hNul != INVALID_HANDLE_VALUE) {
    inheritList[inheritCount++] = hNul;
  }

  STARTUPINFOEXW siEx{};
  siEx.StartupInfo.cb = sizeof(siEx);
  siEx.StartupInfo.dwFlags = STARTF_USESHOWWINDOW | STARTF_USESTDHANDLES;
  siEx.StartupInfo.wShowWindow = SW_HIDE;
  siEx.StartupInfo.hStdInput = hNul;
  siEx.StartupInfo.hStdOutput = hNul;
  siEx.StartupInfo.hStdError = hNul;

  std::vector<uint8_t> attrBuf;
  bool hasAttrList = false;
  if (inheritCount > 0) {
    SIZE_T attrSize = 0;
    InitializeProcThreadAttributeList(nullptr, 1, 0, &attrSize);
    if (attrSize > 0) {
      attrBuf.resize(attrSize);
      auto* attrList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(attrBuf.data());
      if (InitializeProcThreadAttributeList(attrList, 1, 0, &attrSize) &&
          UpdateProcThreadAttribute(attrList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
                                    inheritList, inheritCount * sizeof(HANDLE),
                                    nullptr, nullptr)) {
        siEx.lpAttributeList = attrList;
        hasAttrList = true;
      }
    }
  }

  PROCESS_INFORMATION pi{};
  const DWORD flags = CREATE_NO_WINDOW | (hasAttrList ? EXTENDED_STARTUPINFO_PRESENT : 0);
  const BOOL ok = CreateProcessW(nullptr, cmdLine.data(), nullptr, nullptr,
                                 inheritCount > 0 ? TRUE : FALSE, flags,
                                 nullptr, nullptr, &siEx.StartupInfo, &pi);

  if (hasAttrList) {
    DeleteProcThreadAttributeList(siEx.lpAttributeList);
  }
  if (hNul != nullptr && hNul != INVALID_HANDLE_VALUE) {
    CloseHandle(hNul);
  }
  if (!ok) {
    return false;
  }
  CloseHandle(pi.hThread);
  outProcess = pi.hProcess;
  return true;
}

}  // namespace

Win32SpeechBridge::Win32SpeechBridge() {
  wakeEvent_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
  pipeName_ = buildSpeechPipeName();
}

Win32SpeechBridge::~Win32SpeechBridge() {
  onShutdown();
  if (wakeEvent_ != nullptr) {
    CloseHandle(wakeEvent_);
    wakeEvent_ = nullptr;
  }
}

std::wstring Win32SpeechBridge::buildSpeechPipeName() {
  DWORD sessionId = 0;
  ProcessIdToSessionId(GetCurrentProcessId(), &sessionId);
  return L"\\\\.\\pipe\\ZheGuangSpeech\\" + currentUserSidString() + L"\\" +
         std::to_wstring(sessionId);
}

std::string Win32SpeechBridge::findSpeechBinaryUtf8() {
  wchar_t exeBuf[MAX_PATH] = {};
  if (GetModuleFileNameW(nullptr, exeBuf, MAX_PATH) > 0) {
    std::wstring dir(exeBuf);
    const size_t slash = dir.find_last_of(L"\\/");
    if (slash != std::wstring::npos) {
      const std::wstring sibling = dir.substr(0, slash + 1) + L"zheguang-speech.exe";
      if (fileExistsW(sibling)) {
        return wideToUtf8(sibling);
      }
    }
  }
  PWSTR pf = nullptr;
  std::wstring pfDir = L"C:\\Program Files";
  if (SUCCEEDED(SHGetKnownFolderPath(FOLDERID_ProgramFilesX64, 0, nullptr, &pf)) && pf) {
    pfDir = pf;
    CoTaskMemFree(pf);
  } else if (pf) {
    CoTaskMemFree(pf);
  }
  const std::wstring installed = pfDir + L"\\ZheGuang\\zheguang-speech.exe";
  if (fileExistsW(installed)) {
    return wideToUtf8(installed);
  }
  return {};
}

std::string Win32SpeechBridge::buildCommandJsonForTest(const SpeechStartConfig& cfg) {
  const std::string effectivePunctMode =
      cfg.punctuationMode.empty() ? (cfg.keepPunctuation ? "auto" : "space")
                                  : cfg.punctuationMode;
  const bool compatKeepPunct =
      (effectivePunctMode != "space" && effectivePunctMode != "omit_all");
  std::ostringstream oss;
  oss << "{\"cmd\":\"start\""
      << ",\"session_id\":" << cfg.sessionId
      << ",\"mode\":" << jsonEscape(cfg.mode)
      << ",\"offline_mode\":" << jsonEscape(cfg.offlineMode)
      << ",\"provider\":" << jsonEscape(cfg.provider.empty() ? "cpu" : cfg.provider)
      << ",\"device\":" << jsonEscape(cfg.device)
      << ",\"denoise\":" << (cfg.denoise ? "true" : "false")
      << ",\"punctuation_mode\":" << jsonEscape(effectivePunctMode)
      << ",\"keep_punctuation\":" << (compatKeepPunct ? "true" : "false")
      << ",\"traditional\":" << (cfg.traditional ? "true" : "false")
      << ",\"hotwords_enabled\":" << (cfg.hotwordsEnabled ? "true" : "false");
  if (!cfg.correctionRules.empty()) {
    oss << ",\"correction_rules\":" << jsonEscape(cfg.correctionRules);
  }
  oss << ",\"online\":{"
      << "\"provider\":" << jsonEscape(cfg.onlineProvider)
      << ",\"api_key\":" << jsonEscape(cfg.onlineApiKey)
      << ",\"url\":" << jsonEscape(cfg.onlineUrl)
      << ",\"model\":" << jsonEscape(cfg.onlineModel)
      << ",\"format\":" << jsonEscape(cfg.onlineFormat)
      << ",\"json_body\":" << jsonEscape(cfg.onlineJsonBody)
      << ",\"response_path\":" << jsonEscape(cfg.onlineResponsePath)
      << ",\"prompt\":" << jsonEscape(cfg.onlinePrompt)
      << "}}\n";
  return oss.str();
}

bool Win32SpeechBridge::parseEventLineForTest(const std::string& line, SpeechEvent& out) {
  out = SpeechEvent{};
  std::string evName;
  FlatJsonReader reader(line);
  const bool ok = reader.parseObject(
      [&](const std::string& key, const std::string& val, bool /*isStr*/) {
        if (key == "event") {
          evName = val;
        } else if (key == "session_id") {
          uint64_t sid = 0;
          std::from_chars(val.data(), val.data() + val.size(), sid);
          out.sessionId = sid;
        } else if (key == "text") {
          out.text = val;
        } else if (key == "full_text") {
          out.fullText = val;
        } else if (key == "state") {
          if (out.text.empty()) out.text = val;
        } else if (key == "message") {
          out.text = val;
        } else if (key == "code" || key == "resolved_mode") {
          out.code = val;
        } else if (key == "rms") {
          out.rms = std::clamp(std::strtof(val.c_str(), nullptr), 0.0f, 1.0f);
        }
      });
  if (!ok || evName.empty()) return false;
  if (evName == "ready") out.kind = SpeechEventKind::Ready;
  else if (evName == "state") out.kind = SpeechEventKind::State;
  else if (evName == "amplitude") out.kind = SpeechEventKind::Amplitude;
  else if (evName == "partial") out.kind = SpeechEventKind::Partial;
  else if (evName == "segment_final") out.kind = SpeechEventKind::SegmentFinal;
  else if (evName == "final") out.kind = SpeechEventKind::Final;
  else if (evName == "cancelled") out.kind = SpeechEventKind::Cancelled;
  else if (evName == "error") out.kind = SpeechEventKind::Error;
  else return false;
  return true;
}

void Win32SpeechBridge::setEventCallback(std::function<void(const SpeechEvent&)> cb) {
  std::lock_guard<std::mutex> lock(cbMutex_);
  eventCb_ = std::move(cb);
}

void Win32SpeechBridge::ensureWorkerStarted() {
  if (workerStarted_ || stopping_.load(std::memory_order_acquire)) return;
  workerStarted_ = true;
  worker_ = std::thread([this]() { workerMain(); });
}

void Win32SpeechBridge::enqueueCommand(OutboundCmd cmd) {
  if (stopping_.load(std::memory_order_acquire)) return;
  {
    std::lock_guard<std::mutex> lock(queueMutex_);
    ensureWorkerStarted();
    outbound_.push_back(std::move(cmd));
  }
  if (wakeEvent_ != nullptr) {
    SetEvent(wakeEvent_);
  }
}

bool Win32SpeechBridge::warmupModels(const SpeechStartConfig& cfg, int idleTimeoutSec) {
  const int sec = idleTimeoutSec > 0 ? idleTimeoutSec : 0;
  daemonIdleTimeoutSec_.store(sec, std::memory_order_release);
  const std::string effectivePunctMode =
      cfg.punctuationMode.empty() ? (cfg.keepPunctuation ? "auto" : "space")
                                  : cfg.punctuationMode;
  std::ostringstream oss;
  oss << "{\"cmd\":\"warmup\""
      << ",\"mode\":" << jsonEscape(cfg.mode)
      << ",\"offline_mode\":" << jsonEscape(cfg.offlineMode)
      << ",\"provider\":" << jsonEscape(cfg.provider.empty() ? "cpu" : cfg.provider)
      << ",\"denoise\":" << (cfg.denoise ? "true" : "false")
      << ",\"punctuation_mode\":" << jsonEscape(effectivePunctMode)
      << ",\"traditional\":" << (cfg.traditional ? "true" : "false")
      << ",\"hotwords_enabled\":" << (cfg.hotwordsEnabled ? "true" : "false")
      << ",\"idle_timeout_sec\":" << sec
      << "}\n";
  enqueueCommand(OutboundCmd{oss.str(), /*allowSpawn=*/true, /*errorSessionId=*/0});
  return true;
}

void Win32SpeechBridge::setIdleTimeoutSec(int idleTimeoutSec) {
  const int sec = idleTimeoutSec > 0 ? idleTimeoutSec : 0;
  daemonIdleTimeoutSec_.store(sec, std::memory_order_release);
  std::ostringstream oss;
  oss << "{\"cmd\":\"set_idle_timeout\",\"idle_timeout_sec\":" << sec << "}\n";
  enqueueCommand(OutboundCmd{oss.str(), /*allowSpawn=*/false, /*errorSessionId=*/0});
}

bool Win32SpeechBridge::prewarm(uint64_t sessionId, const std::string& device) {
  std::ostringstream oss;
  oss << "{\"cmd\":\"prewarm\",\"session_id\":" << sessionId
      << ",\"device\":" << jsonEscape(device) << "}\n";
  enqueueCommand(OutboundCmd{oss.str(), /*allowSpawn=*/true, /*errorSessionId=*/0});
  return true;
}

bool Win32SpeechBridge::start(const SpeechStartConfig& cfg) {
  enqueueCommand(OutboundCmd{buildCommandJsonForTest(cfg), /*allowSpawn=*/true, cfg.sessionId});
  return true;
}

void Win32SpeechBridge::stop(uint64_t sessionId) {
  std::ostringstream oss;
  oss << "{\"cmd\":\"stop\",\"session_id\":" << sessionId << "}\n";
  enqueueCommand(OutboundCmd{oss.str(), /*allowSpawn=*/false, sessionId});
}

void Win32SpeechBridge::cancel(uint64_t sessionId) {
  std::ostringstream oss;
  oss << "{\"cmd\":\"cancel\",\"session_id\":" << sessionId << "}\n";
  enqueueCommand(OutboundCmd{oss.str(), /*allowSpawn=*/false, 0});
}

void Win32SpeechBridge::unloadModels() {
  enqueueCommand(OutboundCmd{"{\"cmd\":\"unload\"}\n", /*allowSpawn=*/false, 0});
}

void Win32SpeechBridge::onShutdown() {
  if (stopping_.exchange(true, std::memory_order_acq_rel)) {
    return;
  }
  {
    std::lock_guard<std::mutex> lock(queueMutex_);
    outbound_.clear();
  }
  if (wakeEvent_ != nullptr) {
    SetEvent(wakeEvent_);
  }
  if (worker_.joinable()) {
    worker_.join();
  }
  workerStarted_ = false;
  closePipe();
  if (daemonProcess_ != nullptr) {
    if (WaitForSingleObject(daemonProcess_, 800) != WAIT_OBJECT_0) {
      TerminateProcess(daemonProcess_, 0);
      WaitForSingleObject(daemonProcess_, 300);
    }
    CloseHandle(daemonProcess_);
    daemonProcess_ = nullptr;
  }
}

void Win32SpeechBridge::emitEvent(const SpeechEvent& ev) {
  std::function<void(const SpeechEvent&)> cb;
  {
    std::lock_guard<std::mutex> lock(cbMutex_);
    cb = eventCb_;
  }
  if (cb) {
    cb(ev);
  }
}

void Win32SpeechBridge::closePipe() {
  if (pipe_ != INVALID_HANDLE_VALUE) {
    CloseHandle(pipe_);
    pipe_ = INVALID_HANDLE_VALUE;
  }
}

bool Win32SpeechBridge::spawnDaemon(std::string& outError) {
  if (daemonProcess_ != nullptr) {
    DWORD code = 0;
    if (GetExitCodeProcess(daemonProcess_, &code) && code == STILL_ACTIVE) {
      return true;
    }
    CloseHandle(daemonProcess_);
    daemonProcess_ = nullptr;
  }
  const std::string bin = findSpeechBinaryUtf8();
  if (bin.empty()) {
    outError = "未找到语音核心程序 zheguang-speech.exe";
    return false;
  }
  const int idleSec = daemonIdleTimeoutSec_.load(std::memory_order_acquire);
  std::wstring args = L"--daemon --pipe \"" + pipeName_ + L"\" --idle-timeout-sec " +
                      std::to_wstring(idleSec > 0 ? idleSec : 0);
  const std::string home = zg::homeDir();
  if (!home.empty()) {
    args += L" --home \"" + utf8ToWide(home) + L"\"";
  }
  if (!spawnHiddenSpeechDaemon(utf8ToWide(bin), args, daemonProcess_)) {
    outError = "无法启动语音核心进程 zheguang-speech.exe";
    return false;
  }
  return true;
}

bool Win32SpeechBridge::ensureConnected(bool allowSpawn, std::string& outError) {
  if (pipe_ != INVALID_HANDLE_VALUE) {
    return true;
  }
  auto tryOpen = [&]() -> HANDLE {
    return CreateFileW(pipeName_.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr,
                       OPEN_EXISTING, FILE_FLAG_OVERLAPPED, nullptr);
  };
  pipe_ = tryOpen();
  if (pipe_ != INVALID_HANDLE_VALUE) {
    return true;
  }
  if (!allowSpawn) {
    return false;
  }
  if (!spawnDaemon(outError)) {
    return false;
  }
  const ULONGLONG deadline = GetTickCount64() + 3000u;
  while (!stopping_.load(std::memory_order_acquire) && GetTickCount64() < deadline) {
    pipe_ = tryOpen();
    if (pipe_ != INVALID_HANDLE_VALUE) {
      return true;
    }
    const DWORD err = GetLastError();
    if (err == ERROR_PIPE_BUSY) {
      WaitNamedPipeW(pipeName_.c_str(), 100);
    } else {
      Sleep(40);
    }
  }
  outError = "连接语音核心管道超时";
  return false;
}

bool Win32SpeechBridge::writeLineOverlapped(const std::string& line, DWORD timeoutMs) {
  if (pipe_ == INVALID_HANDLE_VALUE) return false;
  HANDLE hEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (!hEvent) return false;
  size_t off = 0;
  bool ok = true;
  while (off < line.size()) {
    ResetEvent(hEvent);
    OVERLAPPED ov{};
    ov.hEvent = hEvent;
    DWORD written = 0;
    const BOOL imm = WriteFile(pipe_, line.data() + off,
                               static_cast<DWORD>(line.size() - off), &written, &ov);
    if (!imm) {
      const DWORD err = GetLastError();
      if (err != ERROR_IO_PENDING) {
        ok = false;
        break;
      }
      const DWORD w = WaitForSingleObject(hEvent, timeoutMs);
      if (w != WAIT_OBJECT_0) {
        CancelIoEx(pipe_, &ov);
        GetOverlappedResult(pipe_, &ov, &written, TRUE);
        ok = false;
        break;
      }
      if (!GetOverlappedResult(pipe_, &ov, &written, FALSE)) {
        ok = false;
        break;
      }
    }
    if (written == 0) {
      ok = false;
      break;
    }
    off += written;
  }
  CloseHandle(hEvent);
  return ok;
}

void Win32SpeechBridge::processIncomingLine(const std::string& line) {
  if (line.empty()) return;
  SpeechEvent ev;
  if (parseEventLineForTest(line, ev)) {
    emitEvent(ev);
  }
}

void Win32SpeechBridge::workerMain() {
  ImmDisableIME(GetCurrentThreadId());
  ImmDisableTextFrameService(GetCurrentThreadId());

  HANDLE readEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (!readEvent) return;

  std::vector<char> readBuf(4096);
  std::string lineAcc;
  OVERLAPPED readOv{};
  bool readPending = false;

  auto cancelRead = [&]() {
    if (readPending && pipe_ != INVALID_HANDLE_VALUE) {
      CancelIoEx(pipe_, &readOv);
      DWORD dummy = 0;
      GetOverlappedResult(pipe_, &readOv, &dummy, TRUE);
    }
    readPending = false;
  };

  auto pumpLines = [&](DWORD bytesRead) {
    lineAcc.append(readBuf.data(), bytesRead);
    size_t nl = 0;
    while ((nl = lineAcc.find('\n')) != std::string::npos) {
      std::string one = lineAcc.substr(0, nl);
      if (!one.empty() && one.back() == '\r') one.pop_back();
      lineAcc.erase(0, nl + 1);
      processIncomingLine(one);
    }
    if (lineAcc.size() > 1024u * 1024u) {
      lineAcc.clear();
    }
  };

  auto startReadIfNeeded = [&]() {
    while (!readPending && pipe_ != INVALID_HANDLE_VALUE &&
           !stopping_.load(std::memory_order_acquire)) {
      ResetEvent(readEvent);
      readOv = OVERLAPPED{};
      readOv.hEvent = readEvent;
      DWORD got = 0;
      const BOOL imm = ReadFile(pipe_, readBuf.data(),
                                static_cast<DWORD>(readBuf.size()), &got, &readOv);
      if (imm) {
        if (got == 0) {
          closePipe();
          lineAcc.clear();
          break;
        }
        pumpLines(got);
      } else {
        const DWORD err = GetLastError();
        if (err == ERROR_IO_PENDING) {
          readPending = true;
        } else {
          closePipe();
          lineAcc.clear();
          break;
        }
      }
    }
  };

  while (!stopping_.load(std::memory_order_acquire)) {
    // 1. Drain outbound queue
    for (;;) {
      OutboundCmd cmd;
      {
        std::lock_guard<std::mutex> lock(queueMutex_);
        if (outbound_.empty()) break;
        cmd = std::move(outbound_.front());
        outbound_.pop_front();
      }
      std::string errMsg;
      if (!ensureConnected(cmd.allowSpawn, errMsg)) {
        if (cmd.errorSessionId != 0 && !errMsg.empty()) {
          SpeechEvent ev;
          ev.kind = SpeechEventKind::Error;
          ev.sessionId = cmd.errorSessionId;
          ev.code = "daemon_error";
          ev.text = errMsg;
          emitEvent(ev);
        }
        continue;
      }
      if (!writeLineOverlapped(cmd.jsonLine, 2000)) {
        cancelRead();
        closePipe();
        lineAcc.clear();
        // Retry once if spawning is allowed (e.g., daemon exited after 5-min idle)
        if (cmd.allowSpawn && ensureConnected(true, errMsg) &&
            writeLineOverlapped(cmd.jsonLine, 2000)) {
          continue;
        }
        if (cmd.errorSessionId != 0) {
          SpeechEvent ev;
          ev.kind = SpeechEventKind::Error;
          ev.sessionId = cmd.errorSessionId;
          ev.code = "pipe_write_failed";
          ev.text = errMsg.empty() ? "语音核心连接已断开，请重试" : errMsg;
          emitEvent(ev);
        }
      }
    }

    if (stopping_.load(std::memory_order_acquire)) break;

    startReadIfNeeded();

    if (readPending) {
      HANDLE handles[2] = {wakeEvent_, readEvent};
      const DWORD w = WaitForMultipleObjects(2, handles, FALSE, 250);
      if (w == WAIT_OBJECT_0 + 1) {
        DWORD got = 0;
        if (GetOverlappedResult(pipe_, &readOv, &got, FALSE) && got > 0) {
          readPending = false;
          pumpLines(got);
        } else {
          readPending = false;
          closePipe();
          lineAcc.clear();
        }
      }
    } else {
      WaitForSingleObject(wakeEvent_, 250);
    }
  }

  cancelRead();
  if (pipe_ != INVALID_HANDLE_VALUE) {
    (void)writeLineOverlapped("{\"cmd\":\"shutdown\"}\n", 300);
    closePipe();
  }
  CloseHandle(readEvent);
}

}  // namespace zg::server
