// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/app_scene.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <unordered_set>

#include "core/han_variant.h"
#include "core/paths.h"
#include "core/text.h"
#include "core/wordset.h"

namespace zg {
namespace {

constexpr double kSecondsPerDay = 86400.0;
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
    } else if ((c >= 'a' && c <= 'z') || c == ';') {
      out.push_back(c);
    }
  }
  return out;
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
  static AppWords inst;
  return inst;
}

int64_t AppWords::resolveNowSec(int64_t nowSec) {
  return nowSec > 0 ? nowSec : wallNowSec();
}

double AppWords::decayFactor(int64_t lastSec, int64_t nowSec) {
  if (lastSec <= 0 || nowSec <= lastSec) return 1.0;
  const double dtDays = static_cast<double>(nowSec - lastSec) / kSecondsPerDay;
  return std::pow(0.5, dtDays / kHalfLifeDays);
}

void AppWords::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  path_.clear();
  apps_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = 0;
}

void AppWords::load(const std::string &path) {
  std::lock_guard<std::mutex> lock(mutex_);
  path_ = path;
  apps_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = wallNowSec();
  if (path.empty()) return;

  const std::string text = readTextFile(path);
  if (text.empty()) return;
  const int64_t now = wallNowSec();
  std::istringstream iss(text);
  std::string line;
  while (std::getline(iss, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const auto fields = splitKeepEmpty(line, '\t');
    if (fields.size() < 5) continue;
    const std::string appKey = AppSceneClassifier::normalizeAppId(fields[0]);
    const std::string word =
        HanVariant::instance().loaded()
            ? HanVariant::instance().toSimplified(trim(fields[1]))
            : trim(fields[1]);
    const std::string code = normalizeCode(fields[2]);
    const double count = std::strtod(fields[3].c_str(), nullptr);
    const int64_t lastSec = std::strtoll(fields[4].c_str(), nullptr, 10);
    if (appKey.empty() || word.empty() || !std::isfinite(count) || count <= 0.0) {
      continue;
    }
    const double decayed = count * decayFactor(lastSec, now);
    if (decayed < 0.25) continue;
    auto &bucket = apps_[appKey];
    bucket.lastSec = std::max(bucket.lastSec, lastSec);
    bucket.words[word] = WordStat{count, code, lastSec > 0 ? lastSec : now};
  }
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
        if (decayed < 0.25) continue;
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

void AppWords::record(const std::string &appId,
                      const std::string &word,
                      const std::string &code,
                      int64_t nowSec) {
  const std::string appKey = AppSceneClassifier::normalizeAppId(appId);
  const std::string cleaned = trim(word);
  if (appKey.empty() || cleaned.empty()) return;
  const size_t chars = utf8Length(cleaned);
  if (chars < 2 || chars > 32) return;
  const std::string normWord = HanVariant::instance().loaded()
                                   ? HanVariant::instance().toSimplified(cleaned)
                                   : cleaned;
  const std::string normCode = normalizeCode(code);
  const int64_t now = resolveNowSec(nowSec);

  std::lock_guard<std::mutex> lock(mutex_);
  if (apps_.find(appKey) == apps_.end() && apps_.size() >= kMaxApps) {
    auto oldest = apps_.begin();
    for (auto it = apps_.begin(); it != apps_.end(); ++it) {
      if (it->second.lastSec < oldest->second.lastSec) oldest = it;
    }
    if (oldest != apps_.end()) apps_.erase(oldest);
  }
  auto &bucket = apps_[appKey];
  bucket.lastSec = now;
  auto &stat = bucket.words[normWord];
  if (stat.lastSec > 0) {
    stat.count = stat.count * decayFactor(stat.lastSec, now) + 1.0;
  } else {
    stat.count = 1.0;
  }
  if (!normCode.empty()) {
    stat.code = normCode;
  }
  stat.lastSec = now;
  pruneAppLocked(bucket, now);
  dirty_ = true;
  ++pendingWrites_;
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
  if (appWordCount < kMinCount) return 0.0;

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
  // 只有单个应用数据时，通过词典先验阻止超高频通用词误提权
  const auto &dict = WordSet::instance();
  if (dict.loaded() && dict.weightOf(word) >= 200000) {
    return 0.2;
  }
  return 0.9;
}

float AppWords::boostFor(const std::string &appId,
                         const std::string &word,
                         int64_t nowSec) const {
  const std::string appKey = AppSceneClassifier::normalizeAppId(appId);
  if (appKey.empty() || word.empty()) return 0.0f;
  const std::string normWord = HanVariant::instance().loaded()
                                   ? HanVariant::instance().toSimplified(trim(word))
                                   : trim(word);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  double appCount = 0.0;
  const double lift = computeLiftLocked(appKey, normWord, now, &appCount);
  if (appCount < kMinCount || lift <= kMinLift) return 0.0f;
  const double boost = std::min(2.2, 0.45 * lift + 0.35 * std::log1p(appCount));
  return static_cast<float>(boost);
}

std::vector<std::string> AppWords::candidatesFor(const std::string &appId,
                                                 const std::string &code,
                                                 size_t limit,
                                                 int64_t nowSec) const {
  if (limit == 0) return {};
  const std::string appKey = AppSceneClassifier::normalizeAppId(appId);
  const std::string normCode = normalizeCode(code);
  if (appKey.empty() || normCode.empty()) return {};
  const int64_t now = resolveNowSec(nowSec);

  std::lock_guard<std::mutex> lock(mutex_);
  const auto appIt = apps_.find(appKey);
  if (appIt == apps_.end()) return {};

  std::vector<std::pair<double, std::string>> hits;
  for (const auto &[word, stat] : appIt->second.words) {
    if (stat.code != normCode) continue;
    double appCount = 0.0;
    const double lift = computeLiftLocked(appKey, word, now, &appCount);
    if (appCount < kMinCount || lift <= kMinLift) continue;
    const double score = lift * std::log1p(appCount);
    hits.emplace_back(score, word);
  }
  std::sort(hits.begin(), hits.end(), [](const auto &a, const auto &b) {
    if (std::fabs(a.first - b.first) > 1e-6) return a.first > b.first;
    return a.second < b.second;
  });
  std::vector<std::string> out;
  const size_t n = std::min(limit, hits.size());
  out.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    out.push_back(std::move(hits[i].second));
  }
  return out;
}

}  // namespace zg
