// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/app_scene.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <unordered_set>

#include "core/han_variant.h"
#include "core/text.h"
#include "core/utf8_path.h"
#include "core/wordset.h"

namespace zg {
namespace {

constexpr double kSecondsPerDay = 86400.0;
constexpr double kMaxWeight = 5000.0;
constexpr double kMinKeepWeight = 0.05;
constexpr size_t kFlushBatch = 8;
constexpr int64_t kFlushIntervalSec = 15;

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

std::string normalizeCode(const std::string &code) {
  std::string out;
  out.reserve(code.size());
  for (char c : code) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == ';') {
      out.push_back(c);
    }
  }
  return out;
}

bool isPureHanToken(const std::string &word) {
  if (word.empty()) return false;
  for (const auto &ch : utf8Split(word)) {
    const uint32_t cp = utf8Codepoint(ch);
    if (cp < 0x4E00 || cp > 0x9FFF) return false;
  }
  return true;
}

bool isLearnableNonHanToken(const std::string &word) {
  if (word.size() < 2 || word.size() > 32) return false;
  bool hasLetter = false;
  for (unsigned char c : word) {
    if (c <= 0x20 || c >= 0x7F) return false;
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
      hasLetter = true;
    } else if ((c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' ||
               c == '+' || c == '#') {
      continue;
    } else {
      return false;
    }
  }
  return hasLetter;
}

std::string normalizeAppWord(const std::string &raw) {
  const std::string cleaned = trim(raw);
  if (cleaned.empty()) return {};
  if (isPureHanToken(cleaned)) {
    const std::string simp = HanVariant::instance().loaded()
                                 ? HanVariant::instance().toSimplified(cleaned)
                                 : cleaned;
    const size_t chars = utf8Length(simp);
    if (chars < 2 || chars > 32) return {};
    return simp;
  }
  if (isLearnableNonHanToken(cleaned)) {
    return cleaned;
  }
  // 兼容桌面端含少量符号/中英混合的词（长度 2..32，非纯空白）
  const size_t chars = utf8Length(cleaned);
  if (chars >= 2 && chars <= 32 && hanCount(cleaned) > 0) {
    return HanVariant::instance().loaded()
               ? HanVariant::instance().toSimplified(cleaned)
               : cleaned;
  }
  return {};
}

bool isGenericStopWord(const std::string &word) {
  static const std::unordered_set<std::string> kStops = {
      "我们", "你们", "他们", "这个", "那个", "什么", "怎么", "没有", "可以",
      "不是", "就是", "还是", "已经", "但是", "因为", "所以", "如果", "好的",
      "谢谢", "知道", "觉得", "时候", "现在", "今天", "明天", "一下", "一个",
  };
  return kStops.count(word) > 0;
}

bool parsePositiveNumberExact(const std::string &field, double *out) {
  const std::string t = trim(field);
  if (t.empty()) return false;
  char *end = nullptr;
  const double v = std::strtod(t.c_str(), &end);
  if (end == t.c_str() || *end != '\0' || !std::isfinite(v) || v <= 0.0) {
    return false;
  }
  if (out) *out = v;
  return true;
}

bool parseInt64Exact(const std::string &field, int64_t *out) {
  const std::string t = trim(field);
  if (t.empty()) return false;
  char *end = nullptr;
  const long long v = std::strtoll(t.c_str(), &end, 10);
  if (end == t.c_str() || *end != '\0') return false;
  if (out) *out = static_cast<int64_t>(v);
  return true;
}

const std::unordered_set<std::string> &codeTerminalApps() {
  static const std::unordered_set<std::string> kApps = {
      "windowsterminal", "wt", "cmd", "powershell", "pwsh", "conhost",
      "mintty", "bash", "zsh", "fish", "tmux", "alacritty", "kitty",
      "wezterm", "wezterm-gui", "ghostty", "foot", "konsole",
      "gnome-terminal", "gnome-terminal-server", "xfce4-terminal", "xterm",
      "terminator", "tilix", "urxvt", "st", "iterm2", "terminal", "warp",
      "hyper", "tabby", "electerm", "finalshell", "putty", "xshell",
      "mobaxterm", "securecrt", "code", "code-insiders", "vscodium",
      "vscode", "cursor", "windsurf", "zed", "fleet", "idea64", "idea",
      "clion64", "clion", "pycharm64", "pycharm", "goland64", "goland",
      "webstorm64", "webstorm", "rider64", "rider", "phpstorm64",
      "datagrip64", "studio64", "androidstudio", "devenv", "xcode",
      "neovim", "nvim", "vim", "gvim", "emacs", "sublime_text", "subl",
      "kate", "qtcreator", "eclipse", "netbeans", "postman", "insomnia",
      "dbeaver", "navicat", "git-bash", "msys2",
  };
  return kApps;
}

const std::unordered_set<std::string> &chatApps() {
  static const std::unordered_set<std::string> kApps = {
      "wechat", "weixin", "qq", "tim", "feishu", "lark", "dingtalk",
      "wecom", "wxwork", "telegram", "telegram-desktop", "discord", "slack",
      "teams", "ms-teams", "line", "whatsapp", "signal", "messages",
      "element", "zulip", "mattermost",
  };
  return kApps;
}

const std::unordered_set<std::string> &browserApps() {
  static const std::unordered_set<std::string> kApps = {
      "chrome", "chromium", "google-chrome", "msedge", "edge", "firefox",
      "firefox-esr", "safari", "arc", "brave", "brave-browser", "vivaldi",
      "opera", "zen", "waterfox", "librewolf", "floorp", "thorium",
  };
  return kApps;
}

const std::unordered_set<std::string> &emailApps() {
  static const std::unordered_set<std::string> kApps = {
      "outlook", "olk", "thunderbird", "mail", "foxmail", "spark",
      "airmail", "mailspring", "evolution", "kmail", "geary",
  };
  return kApps;
}

const std::unordered_set<std::string> &docsNotesApps() {
  static const std::unordered_set<std::string> kApps = {
      "winword", "wps", "obsidian", "notion", "typora", "logseq", "onenote",
      "evernote", "yuque", "craft", "pages", "soffice", "libreoffice",
      "notepad", "notepad++", "textedit", "bear", "ulysses", "scrivener",
      "joplin", "siYuan", "siyuan",
  };
  return kApps;
}

const std::unordered_set<std::string> &socialApps() {
  static const std::unordered_set<std::string> kApps = {
      "weibo", "xiaohongshu", "zhihu", "bilibili", "douyin", "twitter", "x",
      "reddit", "mastodon",
  };
  return kApps;
}

bool atomicWriteFile(const std::string &path, const std::string &payload) {
  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path dst = utf8Path(path);
  if (!dst.parent_path().empty()) {
    fs::create_directories(dst.parent_path(), ec);
  }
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

const char *inputSceneName(InputScene scene) {
  switch (scene) {
    case InputScene::General:
      return "GENERAL";
    case InputScene::Chat:
      return "CHAT";
    case InputScene::CodeTerminal:
      return "CODE_TERMINAL";
    case InputScene::UrlBrowser:
      return "URL_BROWSER";
    case InputScene::Email:
      return "EMAIL";
    case InputScene::DocsNotes:
      return "DOCS_NOTES";
    case InputScene::Social:
      return "SOCIAL";
    case InputScene::NumericForm:
      return "NUMERIC_FORM";
    case InputScene::Password:
      return "PASSWORD";
  }
  return "GENERAL";
}

std::string AppSceneClassifier::normalizeAppId(const std::string &rawAppId) {
  std::string s = trim(rawAppId);
  if (s.empty()) return {};
  // 取路径 basename
  const size_t slash = s.find_last_of("/\\");
  if (slash != std::string::npos) {
    s = s.substr(slash + 1);
  }
  s = lowerAscii(s);
  if (s.size() > 4 && s.compare(s.size() - 4, 4, ".exe") == 0) {
    s.resize(s.size() - 4);
  }
  if (s.size() > 4 && s.compare(s.size() - 4, 4, ".app") == 0) {
    s.resize(s.size() - 4);
  }
  // 常见 macOS bundleId / Linux reverse-DNS 归一
  if (s == "com.microsoft.vscode" || s == "com.microsoft.vscodeinsiders") {
    return "code";
  }
  if (s == "com.apple.terminal") return "terminal";
  if (s == "com.googlecode.iterm2") return "iterm2";
  if (s == "com.github.wez.wezterm") return "wezterm";
  if (s == "com.mitchellh.ghostty") return "ghostty";
  if (s == "net.kovidgoyal.kitty") return "kitty";
  if (s == "org.alacritty") return "alacritty";
  if (s == "com.tencent.xinwechat") return "wechat";
  if (s == "com.tencent.qq") return "qq";
  if (s == "com.electron.lark" || s == "com.bytedance.feishu") return "feishu";
  if (s == "com.google.chrome") return "chrome";
  if (s == "com.microsoft.edgemac") return "edge";
  if (s == "org.mozilla.firefox") return "firefox";
  if (s == "com.apple.safari") return "safari";
  if (s == "com.apple.mail") return "mail";
  if (s == "com.apple.dt.xcode") return "xcode";
  if (s == "com.jetbrains.intellij" || s == "com.jetbrains.intellij.ce") {
    return "idea";
  }
  if (s == "md.obsidian") return "obsidian";
  if (s == "notion.id") return "notion";
  if (s == "com.tinyspeck.slackmacgap") return "slack";
  if (s == "com.hnc.discord") return "discord";
  if (s == "ru.keepcoder.telegram") return "telegram";
  // 通用反向域名取末段（如 dev.warp.Warp-Stable -> warp-stable -> warp）
  const size_t dot = s.rfind('.');
  if (dot != std::string::npos && dot + 1 < s.size() &&
      (s.rfind("com.", 0) == 0 || s.rfind("org.", 0) == 0 ||
       s.rfind("net.", 0) == 0 || s.rfind("io.", 0) == 0 ||
       s.rfind("dev.", 0) == 0)) {
    std::string tail = s.substr(dot + 1);
    if (tail.rfind("warp", 0) == 0) return "warp";
    if (tail.rfind("jetbrains", 0) == 0) return "idea";
    return tail;
  }
  return s;
}

bool AppSceneClassifier::isForcedAsciiScope(uint32_t inputScopeFlags) {
  return (inputScopeFlags &
          (kScopePassword | kScopeUrl | kScopeEmail | kScopeNumber)) != 0;
}

bool AppSceneClassifier::isPrivateScope(uint32_t inputScopeFlags) {
  return (inputScopeFlags & (kScopePassword | kScopePrivate)) != 0;
}

InputScene AppSceneClassifier::classify(const std::string &appId,
                                        uint32_t inputScopeFlags) {
  if ((inputScopeFlags & kScopePassword) != 0) return InputScene::Password;
  if ((inputScopeFlags & kScopeUrl) != 0) return InputScene::UrlBrowser;
  if ((inputScopeFlags & kScopeEmail) != 0) return InputScene::Email;
  if ((inputScopeFlags & kScopeNumber) != 0) return InputScene::NumericForm;
  if ((inputScopeFlags & kScopeCode) != 0) return InputScene::CodeTerminal;
  if ((inputScopeFlags & kScopeChat) != 0) return InputScene::Chat;

  const std::string key = normalizeAppId(appId);
  if (key.empty()) return InputScene::General;
  if (codeTerminalApps().count(key) > 0) return InputScene::CodeTerminal;
  if (chatApps().count(key) > 0) return InputScene::Chat;
  if (browserApps().count(key) > 0) return InputScene::UrlBrowser;
  if (emailApps().count(key) > 0) return InputScene::Email;
  if (docsNotesApps().count(key) > 0) return InputScene::DocsNotes;
  if (socialApps().count(key) > 0) return InputScene::Social;

  // 模糊子串兜底（如 jetbrains-*、*-terminal）
  if (key.find("terminal") != std::string::npos ||
      key.find("console") != std::string::npos ||
      key.find("powershell") != std::string::npos ||
      key.find("jetbrains") != std::string::npos ||
      key.find("vscode") != std::string::npos) {
    return InputScene::CodeTerminal;
  }
  return InputScene::General;
}

bool AppSceneClassifier::defaultAsciiForScene(InputScene scene) {
  switch (scene) {
    case InputScene::CodeTerminal:
    case InputScene::Password:
    case InputScene::NumericForm:
      return true;
    case InputScene::General:
    case InputScene::Chat:
    case InputScene::UrlBrowser:
    case InputScene::Email:
    case InputScene::DocsNotes:
    case InputScene::Social:
      return false;
  }
  return false;
}

// ---------- AppModeMemory ----------

AppModeMemory &AppModeMemory::instance() {
  static AppModeMemory inst;
  return inst;
}

void AppModeMemory::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  path_.clear();
  modes_.clear();
  dirty_ = false;
}

void AppModeMemory::load(const std::string &path) {
  std::lock_guard<std::mutex> lock(mutex_);
  path_ = path;
  modes_.clear();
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
    if (fields.size() < 2) continue;
    const std::string key = AppSceneClassifier::normalizeAppId(fields[0]);
    if (key.empty()) continue;
    const std::string val = lowerAscii(trim(fields[1]));
    if (val == "en" || val == "ascii" || val == "1" || val == "true") {
      modes_[key] = true;
    } else if (val == "zh" || val == "cn" || val == "0" || val == "false") {
      modes_[key] = false;
    }
  }
}

bool AppModeMemory::flush(bool force) {
  std::string target;
  std::string payload;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if ((!dirty_ && !force) || path_.empty()) return false;
    if (!dirty_) return false;
    target = path_;
    std::vector<std::pair<std::string, bool>> rows(modes_.begin(), modes_.end());
    std::sort(rows.begin(), rows.end(),
              [](const auto &a, const auto &b) { return a.first < b.first; });
    std::ostringstream oss;
    oss << "# app_id\tmode\n";
    for (const auto &[app, ascii] : rows) {
      oss << app << '\t' << (ascii ? "en" : "zh") << '\n';
    }
    payload = oss.str();
    dirty_ = false;
  }
  return atomicWriteFile(target, payload);
}

bool AppModeMemory::isTemporaryAsciiForced(uint32_t inputScopeFlags) const {
  return AppSceneClassifier::isForcedAsciiScope(inputScopeFlags);
}

bool AppModeMemory::resolveAsciiMode(const std::string &appId,
                                     uint32_t inputScopeFlags,
                                     bool fallbackAscii) const {
  if (AppSceneClassifier::isForcedAsciiScope(inputScopeFlags)) {
    return true;
  }
  const std::string key = AppSceneClassifier::normalizeAppId(appId);
  if (!key.empty()) {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto it = modes_.find(key);
    if (it != modes_.end()) {
      return it->second;
    }
  }
  const InputScene scene = AppSceneClassifier::classify(appId, inputScopeFlags);
  if (scene == InputScene::CodeTerminal) return true;
  if (scene == InputScene::Chat || scene == InputScene::DocsNotes ||
      scene == InputScene::Social) {
    return false;
  }
  return fallbackAscii;
}

void AppModeMemory::rememberMode(const std::string &appId, bool asciiMode) {
  const std::string key = AppSceneClassifier::normalizeAppId(appId);
  if (key.empty()) return;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto it = modes_.find(key);
    if (it != modes_.end() && it->second == asciiMode) return;
    modes_[key] = asciiMode;
    dirty_ = true;
  }
  flush(true);
}

std::optional<bool> AppModeMemory::savedMode(const std::string &appId) const {
  const std::string key = AppSceneClassifier::normalizeAppId(appId);
  if (key.empty()) return std::nullopt;
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = modes_.find(key);
  if (it == modes_.end()) return std::nullopt;
  return it->second;
}

// ---------- AppWords ----------

AppWords &AppWords::instance() {
  static AppWords inst(AppIdPolicy::NormalizeDesktop);
  return inst;
}

int64_t AppWords::resolveNowSec(int64_t nowSec) {
  return nowSec > 0 ? nowSec : wallNowSec();
}

double AppWords::decayFactor(int64_t lastSec, int64_t nowSec) {
  if (lastSec <= 0 || nowSec <= 0 || nowSec <= lastSec) return 1.0;
  const int64_t age = nowSec - lastSec;
  if (age > kMaxAgeSec) return 0.0;
  const double dtDays = static_cast<double>(age) / kSecondsPerDay;
  return std::pow(0.5, dtDays / kHalfLifeDays);
}

std::string AppWords::resolveAppKey(const std::string &appId) const {
  if (policy_ == AppIdPolicy::PreserveRaw) {
    return trim(appId);
  }
  return AppSceneClassifier::normalizeAppId(appId);
}

void AppWords::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  path_.clear();
  apps_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = 0;
}

void AppWords::parseFromText(const std::string &text, int64_t nowSec) {
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  apps_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = now;
  if (text.empty()) return;

  std::istringstream iss(text);
  std::string line;
  while (std::getline(iss, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const auto fields = splitKeepEmpty(line, '\t');
    if (fields.size() < 3) continue;

    const std::string appKey = resolveAppKey(fields[0]);
    const std::string word = normalizeAppWord(fields[1]);
    if (appKey.empty() || word.empty()) continue;

    double count = 0.0;
    int64_t lastSec = now;
    std::string code;
    std::string initialsCode;

    if (fields.size() == 3) {
      // Android 3 列旧格式：pkg\tword\tweight
      if (!parsePositiveNumberExact(fields[2], &count)) continue;
    } else if (fields.size() == 4) {
      // Android 4 列格式：pkg\tword\tweight\tlastSec
      if (!parsePositiveNumberExact(fields[2], &count)) continue;
      int64_t parsedSec = 0;
      if (parseInt64Exact(fields[3], &parsedSec) && parsedSec > 0) {
        lastSec = parsedSec;
      }
    } else {
      // 5+ 列：区分 Android 格式 (pkg\tword\tweight\tlastSec\tcode[\tinitials])
      // 与桌面格式 (app_id\tword\tcode\tcount\tlast_sec)
      double maybeWeight = 0.0;
      int64_t maybeSec = 0;
      int64_t col4Sec = 0;
      const bool col4LooksUnixSec =
          parseInt64Exact(fields[4], &col4Sec) && col4Sec >= 1000000000LL;
      const bool looksAndroidLayout =
          parsePositiveNumberExact(fields[2], &maybeWeight) &&
          parseInt64Exact(fields[3], &maybeSec) && maybeSec > 0 &&
          (fields.size() >= 6 || maybeSec >= 1000000000LL ||
           (policy_ == AppIdPolicy::PreserveRaw && !col4LooksUnixSec));
      if (looksAndroidLayout) {
        count = maybeWeight;
        lastSec = maybeSec;
        code = normalizeCode(fields[4]);
        if (fields.size() >= 6) {
          initialsCode = normalizeCode(fields[5]);
        }
      } else {
        code = normalizeCode(fields[2]);
        if (!parsePositiveNumberExact(fields[3], &count)) continue;
        int64_t parsedSec = 0;
        if (parseInt64Exact(fields[4], &parsedSec) && parsedSec > 0) {
          lastSec = parsedSec;
        }
      }
    }

    if (code.empty() && !isPureHanToken(word)) {
      code = normalizeCode(word);
    }
    count = std::min(count, kMaxWeight);
    const double decayed = count * decayFactor(lastSec, now);
    if (decayed < kMinKeepWeight) continue;

    auto &bucket = apps_[appKey];
    bucket.lastSec = std::max(bucket.lastSec, lastSec);
    auto it = bucket.words.find(word);
    if (it == bucket.words.end()) {
      bucket.words.emplace(word, WordStat{count, code, initialsCode, lastSec});
    } else {
      it->second.count = std::min(kMaxWeight, std::max(it->second.count, count));
      it->second.lastSec = std::max(it->second.lastSec, lastSec);
      if (it->second.code.empty() && !code.empty()) it->second.code = code;
      if (it->second.initialsCode.empty() && !initialsCode.empty()) {
        it->second.initialsCode = initialsCode;
      }
    }
  }

  while (apps_.size() > kMaxApps) {
    evictOldestAppLocked(now);
  }
  for (auto &[_, bucket] : apps_) {
    pruneAppLocked(bucket, now);
  }
}

void AppWords::load(const std::string &path) {
  {
    std::lock_guard<std::mutex> lock(mutex_);
    path_ = path;
  }
  if (path.empty()) {
    parseFromText({}, 0);
    return;
  }
  const std::string text = readTextFile(path);
  parseFromText(text, 0);
}

std::string AppWords::toText(int64_t nowSec) const {
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  std::ostringstream oss;
  for (const auto &[appKey, bucket] : apps_) {
    for (const auto &[word, stat] : bucket.words) {
      const double eff = stat.count * decayFactor(stat.lastSec, now);
      if (eff < kMinKeepWeight) continue;
      if (policy_ == AppIdPolicy::PreserveRaw) {
        const double rounded = std::ceil(eff - 1e-9);
        oss << appKey << '\t' << word << '\t';
        if (std::fabs(eff - rounded) < 1e-9 && rounded >= 1.0) {
          oss << static_cast<int64_t>(rounded);
        } else {
          char buf[32];
          std::snprintf(buf, sizeof(buf), "%.4f", eff);
          oss << buf;
        }
        oss << '\t' << (now > 0 ? now : stat.lastSec);
        if (!stat.code.empty() || !stat.initialsCode.empty()) {
          oss << '\t' << stat.code;
          if (!stat.initialsCode.empty()) {
            oss << '\t' << stat.initialsCode;
          }
        }
        oss << '\n';
      } else {
        oss << appKey << '\t' << word << '\t' << stat.code << '\t' << eff
            << '\t' << now << '\n';
      }
    }
  }
  return oss.str();
}

bool AppWords::flush(bool force) {
  std::string target;
  std::string payload;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!dirty_ || path_.empty()) return false;
    const int64_t now = wallNowSec();
    if (!force && pendingWrites_ < kFlushBatch &&
        (now - lastFlushSec_) < kFlushIntervalSec) {
      return false;
    }
    target = path_;
    std::ostringstream oss;
    oss << "# app_id\tword\tcode\tcount\tlast_sec\n";
    for (auto &[appKey, bucket] : apps_) {
      pruneAppLocked(bucket, now);
      for (const auto &[word, stat] : bucket.words) {
        const double decayed = stat.count * decayFactor(stat.lastSec, now);
        if (decayed < kMinKeepWeight) continue;
        oss << appKey << '\t' << word << '\t' << stat.code << '\t' << decayed
            << '\t' << now << '\n';
      }
    }
    payload = oss.str();
    dirty_ = false;
    pendingWrites_ = 0;
    lastFlushSec_ = now;
  }
  return atomicWriteFile(target, payload);
}

void AppWords::pruneAppLocked(AppBucket &bucket, int64_t nowSec) {
  if (bucket.words.size() <= kMaxWordsPerApp) return;
  std::vector<std::pair<double, std::string>> ranked;
  ranked.reserve(bucket.words.size());
  for (const auto &kv : bucket.words) {
    ranked.emplace_back(
        kv.second.count * decayFactor(kv.second.lastSec, nowSec), kv.first);
  }
  std::sort(ranked.begin(), ranked.end(),
            [](const auto &a, const auto &b) { return a.first > b.first; });
  for (size_t i = kMaxWordsPerApp; i < ranked.size(); ++i) {
    bucket.words.erase(ranked[i].second);
  }
}

void AppWords::evictOldestAppLocked(int64_t nowSec) {
  if (apps_.empty()) return;
  auto victim = apps_.begin();
  double victimSum = 1e30;
  for (auto it = apps_.begin(); it != apps_.end(); ++it) {
    double sum = 0.0;
    for (const auto &kv : it->second.words) {
      sum += kv.second.count * decayFactor(kv.second.lastSec, nowSec);
    }
    if (sum < victimSum ||
        (std::fabs(sum - victimSum) < 1e-9 &&
         it->second.lastSec < victim->second.lastSec)) {
      victimSum = sum;
      victim = it;
    }
  }
  apps_.erase(victim);
}

void AppWords::record(const std::string &appId,
                      const std::string &word,
                      const std::string &code,
                      int64_t nowSec,
                      const std::string &initialsCode) {
  const std::string appKey = resolveAppKey(appId);
  const std::string normWord = normalizeAppWord(word);
  if (appKey.empty() || normWord.empty()) return;
  std::string normCode = normalizeCode(code);
  if (normCode.empty() && !isPureHanToken(normWord)) {
    normCode = normalizeCode(normWord);
  }
  const std::string normInit = normalizeCode(initialsCode);
  const int64_t now = resolveNowSec(nowSec);

  std::lock_guard<std::mutex> lock(mutex_);
  if (apps_.find(appKey) == apps_.end() && apps_.size() >= kMaxApps) {
    evictOldestAppLocked(now);
  }
  auto &bucket = apps_[appKey];
  bucket.lastSec = std::max(bucket.lastSec, now);
  if (bucket.words.find(normWord) == bucket.words.end() &&
      bucket.words.size() >= kMaxWordsPerApp) {
    // 词满时淘汰最低衰减频次词条，为新词腾位
    auto victim = bucket.words.begin();
    double minEff = 1e30;
    for (auto it = bucket.words.begin(); it != bucket.words.end(); ++it) {
      const double eff = it->second.count * decayFactor(it->second.lastSec, now);
      if (eff < minEff) {
        minEff = eff;
        victim = it;
      }
    }
    if (victim != bucket.words.end()) {
      bucket.words.erase(victim);
    }
  }
  auto &stat = bucket.words[normWord];
  if (stat.lastSec > 0) {
    stat.count = std::min(kMaxWeight,
                          stat.count * decayFactor(stat.lastSec, now) + 1.0);
  } else {
    stat.count = 1.0;
  }
  if (!normCode.empty()) {
    stat.code = normCode;
  }
  if (!normInit.empty()) {
    stat.initialsCode = normInit;
  }
  stat.lastSec = now;
  dirty_ = true;
  ++pendingWrites_;
}

bool AppWords::decrement(const std::string &appId,
                         const std::string &word,
                         double amount,
                         int64_t nowSec) {
  if (amount <= 0.0) return false;
  const std::string appKey = resolveAppKey(appId);
  const std::string normWord = normalizeAppWord(word);
  if (appKey.empty() || normWord.empty()) return false;
  const int64_t now = resolveNowSec(nowSec);

  std::lock_guard<std::mutex> lock(mutex_);
  auto appIt = apps_.find(appKey);
  if (appIt == apps_.end()) return false;
  auto wIt = appIt->second.words.find(normWord);
  if (wIt == appIt->second.words.end()) return false;
  const double eff =
      wIt->second.count * decayFactor(wIt->second.lastSec, now) - amount;
  if (eff < kMinKeepWeight) {
    appIt->second.words.erase(wIt);
    if (appIt->second.words.empty()) {
      apps_.erase(appIt);
    }
  } else {
    wIt->second.count = eff;
    wIt->second.lastSec = now;
  }
  dirty_ = true;
  ++pendingWrites_;
  return true;
}

bool AppWords::removeWord(const std::string &word) {
  const std::string trimmed = trim(word);
  if (trimmed.empty()) return false;
  const std::string norm = normalizeAppWord(trimmed);
  std::lock_guard<std::mutex> lock(mutex_);
  bool removed = false;
  for (auto appIt = apps_.begin(); appIt != apps_.end();) {
    auto &words = appIt->second.words;
    if (words.erase(trimmed) > 0) removed = true;
    if (!norm.empty() && norm != trimmed && words.erase(norm) > 0) {
      removed = true;
    }
    if (words.empty()) {
      appIt = apps_.erase(appIt);
    } else {
      ++appIt;
    }
  }
  if (removed) {
    dirty_ = true;
    ++pendingWrites_;
  }
  return removed;
}

std::vector<std::string> AppWords::top(const std::string &appId,
                                       size_t limit,
                                       int minCount,
                                       int64_t nowSec) const {
  if (limit == 0) return {};
  const std::string appKey = resolveAppKey(appId);
  if (appKey.empty()) return {};
  const double floorCount = static_cast<double>(std::max(1, minCount));
  const int64_t now = resolveNowSec(nowSec);

  std::lock_guard<std::mutex> lock(mutex_);
  const auto appIt = apps_.find(appKey);
  if (appIt == apps_.end()) return {};

  std::vector<std::pair<double, std::string>> ranked;
  ranked.reserve(appIt->second.words.size());
  for (const auto &[word, stat] : appIt->second.words) {
    const double eff = stat.count * decayFactor(stat.lastSec, now);
    if (eff + 1e-6 >= floorCount) {
      ranked.emplace_back(eff, word);
    }
  }
  std::sort(ranked.begin(), ranked.end(), [](const auto &a, const auto &b) {
    if (std::fabs(a.first - b.first) > 1e-9) return a.first > b.first;
    return a.second < b.second;
  });
  std::vector<std::string> out;
  const size_t n = std::min(limit, ranked.size());
  out.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    out.push_back(std::move(ranked[i].second));
  }
  return out;
}

double AppWords::computeLiftLocked(const std::string &appKey,
                                   const std::string &word,
                                   int64_t nowSec,
                                   double *decayedAppCountOut) const {
  if (decayedAppCountOut) *decayedAppCountOut = 0.0;
  const auto appIt = apps_.find(appKey);
  if (appIt == apps_.end()) return 0.0;
  const auto wIt = appIt->second.words.find(word);
  if (wIt == appIt->second.words.end()) return 0.0;
  const double appWordCount =
      wIt->second.count * decayFactor(wIt->second.lastSec, nowSec);
  if (decayedAppCountOut) *decayedAppCountOut = appWordCount;
  if (appWordCount + 1e-6 < kMinKeepWeight) return 0.0;

  double appTotal = 0.0;
  for (const auto &kv : appIt->second.words) {
    appTotal += kv.second.count * decayFactor(kv.second.lastSec, nowSec);
  }
  double globalWordCount = 0.0;
  double globalTotal = 0.0;
  size_t activeApps = 0;
  for (const auto &[otherApp, bucket] : apps_) {
    double bSum = 0.0;
    for (const auto &kv : bucket.words) {
      const double c = kv.second.count * decayFactor(kv.second.lastSec, nowSec);
      bSum += c;
      if (kv.first == word) globalWordCount += c;
    }
    if (bSum > 0.0) {
      ++activeApps;
      globalTotal += bSum;
    }
  }
  if (appTotal <= 0.0 || globalTotal <= 0.0) return 0.0;

  if (activeApps >= 2) {
    // 标准平滑 PMI（以 2 为底，单位 bit）：log2(P(w | app) / P(w))，
    // 2 个应用下某词独占某应用可达 ~0.87 bits > 0.7，而跨应用均摊通用词接近 0 bits。
    const double pApp = (appWordCount + 0.5) / (appTotal + 2.0);
    const double pGlobal = (globalWordCount + 0.5) / (globalTotal + 2.0);
    return std::log2(pApp / pGlobal);
  }
  // 单应用冷启动时拦截泛化停用词与超高频通用词
  if (isGenericStopWord(word)) {
    return 0.2;
  }
  const auto &dict = WordSet::instance();
  if (dict.loaded() && dict.weightOf(word) >= 200000) {
    return 0.2;
  }
  return 0.9;
}

std::vector<AppWords::ScoredAppWord> AppWords::lookupByCode(
    const std::string &appId,
    const std::string &code,
    size_t limit,
    double minCount,
    double minLift,
    int64_t nowSec) const {
  if (limit == 0) return {};
  const std::string appKey = resolveAppKey(appId);
  const std::string queryCode = normalizeCode(code);
  if (appKey.empty() || queryCode.empty()) return {};
  const int64_t now = resolveNowSec(nowSec);

  std::lock_guard<std::mutex> lock(mutex_);
  const auto appIt = apps_.find(appKey);
  if (appIt == apps_.end()) return {};

  std::vector<ScoredAppWord> hits;
  for (const auto &[word, stat] : appIt->second.words) {
    bool matched = (!stat.code.empty() && stat.code == queryCode) ||
                   (!stat.initialsCode.empty() && stat.initialsCode == queryCode);
    if (!matched && queryCode.size() >= 2 && !isPureHanToken(word)) {
      const std::string lowerWord = lowerAscii(word);
      if (lowerWord.rfind(queryCode, 0) == 0) {
        matched = true;
      }
    }
    if (!matched) continue;
    double appCount = 0.0;
    const double lift = computeLiftLocked(appKey, word, now, &appCount);
    if (appCount + 1e-6 < minCount || lift <= minLift) continue;
    const double boost =
        std::clamp(0.45 * lift + 0.35 * std::log1p(appCount), 0.15, 2.2);
    hits.push_back(
        ScoredAppWord{word, appCount, lift, static_cast<float>(boost)});
  }
  std::sort(hits.begin(), hits.end(),
            [](const ScoredAppWord &a, const ScoredAppWord &b) {
              if (std::fabs(a.boost - b.boost) > 1e-6f) {
                return a.boost > b.boost;
              }
              if (std::fabs(a.effectiveCount - b.effectiveCount) > 1e-6) {
                return a.effectiveCount > b.effectiveCount;
              }
              return a.word < b.word;
            });
  if (hits.size() > limit) {
    hits.resize(limit);
  }
  return hits;
}

float AppWords::boostFor(const std::string &appId,
                         const std::string &word,
                         int64_t nowSec,
                         double minCount,
                         double minLift) const {
  const std::string appKey = resolveAppKey(appId);
  const std::string normWord = normalizeAppWord(word);
  if (appKey.empty() || normWord.empty()) return 0.0f;
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  double appCount = 0.0;
  const double lift = computeLiftLocked(appKey, normWord, now, &appCount);
  if (appCount + 1e-6 < minCount || lift <= minLift) return 0.0f;
  const double boost = std::min(2.2, 0.45 * lift + 0.35 * std::log1p(appCount));
  return static_cast<float>(boost);
}

std::vector<std::string> AppWords::candidatesFor(const std::string &appId,
                                                 const std::string &code,
                                                 size_t limit,
                                                 int64_t nowSec) const {
  const auto scored =
      lookupByCode(appId, code, limit, kMinCount, kMinLift, nowSec);
  std::vector<std::string> out;
  out.reserve(scored.size());
  for (const auto &item : scored) {
    out.push_back(item.word);
  }
  return out;
}

}  // namespace zg
