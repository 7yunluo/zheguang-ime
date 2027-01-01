// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "server_engine.h"

#include "win32_compat.h"
#ifndef _WIN32
#include <sys/stat.h>
#endif

#include <algorithm>
#include <chrono>
#include <filesystem>
#include <set>
#include <system_error>

#include "core/app_scene.h"
#include "core/auto_sync.h"
#include "core/candidate_gate.h"
#include "core/contextual_regret.h"
#include "core/correction.h"
#include "core/english_learned.h"
#include "core/fuzzy.h"
#include "core/grammar_model.h"
#include "core/han_variant.h"
#include "core/mixed.h"
#include "core/paths.h"
#include "core/pipeline.h"
#include "core/punctuation.h"
#include "core/quick_phrases.h"
#include "core/schema_kind.h"
#include "core/session_topic_cache.h"
#include "core/shortcut.h"
#include "core/smart_helpers.h"
#include "core/syllable.h"
#include "core/text.h"
#include "core/user_words.h"
#include "core/word_pairs.h"
#include "engine/rime_engine.h"
#include "skin_settings.h"

namespace zg::server {
namespace {

constexpr int64_t kDeployIdleMs = 700;
constexpr int64_t kStatsFlushIdleMs = 1000;
constexpr int64_t kKeySettingsPollMs = 500;
constexpr int64_t kTableCheckIntervalMs = 2000;
constexpr int kGrammarTrimEveryCommits = 12;
constexpr int kGrammarSoftCapMb = 64;
constexpr int64_t kGrammarIdleTrimMs = 15000;
constexpr size_t kProbeCacheMaxEntries = 256;
constexpr size_t kEditorContextBeforeMaxChars = 64;
constexpr size_t kEditorContextAfterMaxChars = 16;
constexpr uint32_t kSymBackSpace = 0xFF08u;
constexpr uint32_t kSymReturn = 0xFF0Du;

std::string trimUtf8TailChars(const std::string& text, size_t maxChars) {
  if (text.empty() || maxChars == 0) return {};
  const auto cps = zg::utf8Split(text);
  if (cps.size() <= maxChars) return text;
  std::string out;
  for (size_t i = cps.size() - maxChars; i < cps.size(); ++i) {
    out += cps[i];
  }
  return out;
}

std::string trimUtf8HeadChars(const std::string& text, size_t maxChars) {
  if (text.empty() || maxChars == 0) return {};
  const auto cps = zg::utf8Split(text);
  if (cps.size() <= maxChars) return text;
  std::string out;
  for (size_t i = 0; i < maxChars; ++i) {
    out += cps[i];
  }
  return out;
}

bool isNavigationOrEditResetVk(uint16_t vk) {
  switch (vk) {
    case VK_LEFT:
    case VK_RIGHT:
    case VK_UP:
    case VK_DOWN:
    case VK_HOME:
    case VK_END:
    case VK_PRIOR:
    case VK_NEXT:
    case VK_DELETE:
      return true;
    default:
      return false;
  }
}

void recordEmailDomainIfPresent(const std::string& text) {
  const size_t at = text.rfind('@');
  if (at == std::string::npos || at + 3 >= text.size()) {
    return;
  }
  std::string dom = text.substr(at + 1);
  while (!dom.empty()) {
    const unsigned char c = static_cast<unsigned char>(dom.back());
    const bool validEnd = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                          (c >= '0' && c <= '9');
    if (validEnd) {
      break;
    }
    dom.pop_back();
  }
  if (dom.size() >= 3 && dom.find('.') != std::string::npos &&
      dom.find(' ') == std::string::npos) {
    zg::EmailDomainMemory::instance().record(dom);
  }
}

bool isWireRectZero(const zg::ipc::WireRect& r) {
  return r.left == 0 && r.top == 0 && r.right == 0 && r.bottom == 0;
}

bool isHanWord(const std::string& word) {
  return !word.empty() &&
         zg::hanCount(word) == static_cast<int>(zg::utf8Length(word));
}

std::string pinyinOfComment(const std::string& comment) {
  if (comment.empty() || comment.rfind("纠:", 0) == 0) {
    return {};
  }
  std::string result;
  bool pendingSpace = false;
  for (unsigned char byte : comment) {
    char ch = static_cast<char>(byte);
    if (ch >= 'A' && ch <= 'Z') {
      ch = static_cast<char>(ch - 'A' + 'a');
    }
    if (ch >= 'a' && ch <= 'z') {
      if (pendingSpace && !result.empty()) {
        result.push_back(' ');
      }
      pendingSpace = false;
      result.push_back(ch);
    } else if (ch == ' ' || ch == '\t' || ch == '\'') {
      pendingSpace = true;
    } else {
      return {};
    }
  }
  return result;
}

void appendPicked(SessionState& s, const std::string& word, const std::string& pinyin) {
  if (!isHanWord(word) || pinyin.empty()) {
    return;
  }
  s.pickedText += word;
  if (!s.pickedPinyin.empty()) {
    s.pickedPinyin.push_back(' ');
  }
  s.pickedPinyin += pinyin;
}

void clearPicked(SessionState& s) {
  s.pickedText.clear();
  s.pickedPinyin.clear();
}

bool isQuickPhraseSelection(const zg::Candidate& candidate,
                            const std::string& activeCode,
                            const std::string& schema) {
  if (candidate.source == zg::CandidateSource::QuickPhrase) {
    return true;
  }
  if (candidate.index >= 0 && candidate.comment.empty() &&
      zg::QuickPhraseLookup::instance().matches(
          schema, activeCode, candidate.effectiveCommitText())) {
    return true;
  }
  return false;
}

std::string tailLiteralsOf(const std::string& input,
                           const std::vector<zg::Literal>& literals,
                           bool* splitWord) {
  *splitWord = false;
  if (literals.empty()) {
    return {};
  }
  const int totalKeys = zg::keyCount(input);
  for (const auto& lit : literals) {
    if (lit.keys < totalKeys) {
      *splitWord = true;
      return {};
    }
  }
  return zg::literalsText(literals);
}

bool isModifierVk(uint16_t vk) {
  switch (vk) {
    case VK_SHIFT:
    case VK_LSHIFT:
    case VK_RSHIFT:
    case VK_CONTROL:
    case VK_LCONTROL:
    case VK_RCONTROL:
    case VK_MENU:
    case VK_LMENU:
    case VK_RMENU:
    case VK_LWIN:
    case VK_RWIN:
    case VK_CAPITAL:
    case VK_NUMLOCK:
    case VK_SCROLL:
      return true;
    default:
      return false;
  }
}

bool isDeletableWord(const std::string& simplified) {
  return zg::utf8Length(simplified) >= 2 && zg::hanCount(simplified) > 0;
}

struct CandidateDeleteKind {
  bool actionable = false;
  bool isUserWord = false;
  bool isEnglishLearned = false;
  bool blockable = false;
  std::string target;
};

CandidateDeleteKind classifyCandidateForDelete(const std::string& word) {
  CandidateDeleteKind kind;
  if (word.empty()) {
    return kind;
  }
  kind.target = zg::HanVariant::instance().toSimplified(word);
  kind.isUserWord =
      zg::UserWords::instance().contains(kind.target) ||
      (kind.target != word && zg::UserWords::instance().contains(word));
  kind.isEnglishLearned = zg::EnglishLearned::instance().contains(word);
  kind.blockable = isDeletableWord(kind.target);
  kind.actionable = kind.isUserWord || kind.isEnglishLearned || kind.blockable;
  return kind;
}

std::string joinBlockedWordsCsv(const std::vector<std::string>& words) {
  std::string out;
  for (size_t i = 0; i < words.size(); ++i) {
    if (i > 0) out.push_back(',');
    out += words[i];
  }
  return out;
}

std::string injectedText(int64_t rimeSession, const std::string& word,
                         const std::vector<zg::Literal>& literals) {
  const zg::RimeSnapshot snapshot = zg::RimeEngine::instance().snapshot(rimeSession, 0);
  return zg::selectedPreeditPrefix(snapshot.preedit) + word + zg::literalsText(literals);
}

int32_t utf16UnitsAfterCodepoints(const std::string& utf8, size_t codepointCursor) {
  const auto cps = zg::utf8Split(utf8);
  int32_t units = 0;
  for (size_t i = codepointCursor; i < cps.size(); ++i) {
    const uint32_t cp = zg::utf8Codepoint(cps[i]);
    units += (cp > 0xFFFFu) ? 2 : 1;
  }
  return units;
}

bool snapshotHasSelected(const std::string& preedit) {
  return zg::hasSelectedPreedit(preedit);
}

bool fileWriteTime64(const std::filesystem::path& path, uint64_t& outWriteTime) {
#ifdef _WIN32
  WIN32_FILE_ATTRIBUTE_DATA data{};
  if (!GetFileAttributesExW(path.c_str(), GetFileExInfoStandard, &data)) {
    return false;
  }
  if ((data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
    return false;
  }
  outWriteTime = (static_cast<uint64_t>(data.ftLastWriteTime.dwHighDateTime) << 32) |
                 static_cast<uint64_t>(data.ftLastWriteTime.dwLowDateTime);
  return true;
#else
  struct stat st {};
  if (::stat(path.c_str(), &st) != 0 || S_ISDIR(st.st_mode)) {
    return false;
  }
#ifdef __APPLE__
  outWriteTime = static_cast<uint64_t>(st.st_mtimespec.tv_sec) * 1000000000ULL +
                 static_cast<uint64_t>(st.st_mtimespec.tv_nsec);
#else
  outWriteTime = static_cast<uint64_t>(st.st_mtim.tv_sec) * 1000000000ULL +
                 static_cast<uint64_t>(st.st_mtim.tv_nsec);
#endif
  return true;
#endif
}

bool needsStartupDeploy(const std::string& sharedDir,
                        const std::string& userDir,
                        const std::string& targetSchema) {
  const std::filesystem::path uRoot = zg::utf8Path(userDir);
  const std::filesystem::path sRoot = zg::utf8Path(sharedDir);
  const std::filesystem::path buildDir = uRoot / "build";

  const std::string schema = targetSchema.empty() ? std::string("zheguang_pinyin") : targetSchema;
  std::vector<std::filesystem::path> requiredBuildFiles = {
      buildDir / "default.yaml",
      buildDir / "zheguang_pinyin_26.table.bin",
      buildDir / zg::utf8Path(schema + ".schema.yaml"),
  };
  uint64_t wubiDictTime = 0;
  const bool hasWubiDict = fileWriteTime64(sRoot / "zheguang_wubi86.dict.yaml", wubiDictTime);
  if (zg::isWubiSchema(schema)) {
    requiredBuildFiles.push_back(buildDir / "zheguang_pinyin.prism.bin");
    requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.table.bin");
    requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.reverse.bin");
    requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.prism.bin");
  } else {
    requiredBuildFiles.push_back(buildDir / zg::utf8Path(schema + ".prism.bin"));
    if (hasWubiDict) {
      requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.table.bin");
      requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.reverse.bin");
      requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.prism.bin");
      uint64_t dummy = 0;
      if (fileWriteTime64(sRoot / "zheguang_wubi86.schema.yaml", dummy)) {
        requiredBuildFiles.push_back(buildDir / "zheguang_wubi86.schema.yaml");
      }
      if (fileWriteTime64(sRoot / "zheguang_wubi86_pinyin.schema.yaml", dummy)) {
        requiredBuildFiles.push_back(buildDir / "zheguang_wubi86_pinyin.schema.yaml");
      }
    }
  }
  uint64_t oldestBuild = ~0ull;
  for (const auto& p : requiredBuildFiles) {
    uint64_t t = 0;
    if (!fileWriteTime64(p, t)) {
      return true;
    }
    if (t < oldestBuild) {
      oldestBuild = t;
    }
  }

  uint64_t deployRefTime = oldestBuild;
  uint64_t stampTime = 0;
  if (fileWriteTime64(buildDir / ".zg_deploy_stamp", stampTime)) {
    deployRefTime = stampTime;
  }

  static const char* const kSharedInputs[] = {
      "default.yaml",
      "default.custom.yaml",
      "essay.txt",
      "zh-moqi.gram",
      "zheguang_pinyin_26.dict.yaml",
      "zheguang_pinyin.schema.yaml",
      "zheguang_flypy.schema.yaml",
      "zheguang_ziranma.schema.yaml",
      "zheguang_microsoft.schema.yaml",
      "zheguang_wubi86.dict.yaml",
      "zheguang_wubi86.schema.yaml",
      "zheguang_wubi86_pinyin.schema.yaml",
  };
  for (const char* name : kSharedInputs) {
    uint64_t t = 0;
    if (fileWriteTime64(sRoot / name, t) && t > deployRefTime) {
      return true;
    }
  }

  static const char* const kUserInputs[] = {
      "default.custom.yaml",
      "custom_phrase_pinyin.txt",
      "custom_phrase_flypy.txt",
      "custom_phrase_ziranma.txt",
      "custom_phrase_microsoft.txt",
      "custom_phrase_wubi86.txt",
      "zheguang_synced_pinyin.txt",
      "zheguang_synced_flypy.txt",
      "zheguang_synced_ziranma.txt",
      "zheguang_synced_microsoft.txt",
      "zheguang_synced_wubi86.txt",
      "quick_phrase_pinyin.txt",
      "quick_phrase_flypy.txt",
      "quick_phrase_ziranma.txt",
      "quick_phrase_microsoft.txt",
      "quick_phrase_wubi86.txt",
      "mixed_en.txt",
      "mixed_pinyin.txt",
      "mixed_flypy.txt",
      "mixed_ziranma.txt",
      "mixed_microsoft.txt",
      "zheguang_pinyin.custom.yaml",
      "zheguang_flypy.custom.yaml",
      "zheguang_ziranma.custom.yaml",
      "zheguang_microsoft.custom.yaml",
      "zheguang_wubi86.custom.yaml",
      "zheguang_wubi86_pinyin.custom.yaml",
  };
  for (const char* name : kUserInputs) {
    uint64_t t = 0;
    if (fileWriteTime64(uRoot / name, t) && t > deployRefTime) {
      return true;
    }
  }
  return false;
}

}  // namespace

ServerEngine::ServerEngine()
    : popup_(std::make_unique<NullPopupPresenter>()),
      syncBridge_(std::make_unique<NullSyncBridge>()),
      speechBridge_(std::make_unique<NullSpeechBridge>()),
      voiceBall_(std::make_unique<NullVoiceBallPresenter>()) {
#ifdef _WIN32
  asyncKeyDownCheck_ = [](uint16_t vk) -> bool {
    return (GetAsyncKeyState(static_cast<int>(vk)) & 0x8000) != 0;
  };
#endif
}

ServerEngine::~ServerEngine() { shutdown(); }

void ServerEngine::setPopupPresenter(std::unique_ptr<IPopupPresenter> presenter) {
  popup_ = presenter ? std::move(presenter) : std::make_unique<NullPopupPresenter>();
  popup_->setExternalFrameReadyCallback(
      [this](uint64_t sessionId) { notifyClientPopupFrame(sessionId); });
}

void ServerEngine::setClientNotifyCallback(
    std::function<void(uint64_t sessionId, uint32_t kind, uint32_t param)> cb) {
  clientNotifyCb_ = std::move(cb);
}

void ServerEngine::setGuessWakeCallback(std::function<void()> cb) {
  guessWakeCb_ = std::move(cb);
  if (guessWakeCb_) {
    guessWorker_.setReadyCallback([this](uint64_t /*sessionId*/, uint64_t /*generation*/) {
      if (guessWakeCb_) {
        guessWakeCb_();
      }
    });
  } else {
    guessWorker_.setReadyCallback({});
  }
}

void ServerEngine::cancelSessionGuess(SessionState& s) {
  ++s.guessGeneration;
  s.guessInput.clear();
  s.guessCandidate.clear();
  guessWorker_.cancel(s.sessionId);
}

void ServerEngine::scheduleSessionGuess(SessionState& s, const std::string& input,
                                        const std::string& schema, bool traditional) {
  if (!settings_.sentenceGuess || wubiSchema_ || zg::isWubiSchema(schema) ||
      input.empty() || !s.englishWord.empty() || s.assembled.empty()) {
    cancelSessionGuess(s);
    return;
  }
  const zg::Candidate& top = s.assembled.front();
  if (top.source == zg::CandidateSource::QuickPhrase ||
      !zg::shouldTriggerSentenceGuess(input, top.text, doublePinyinSchema_)) {
    cancelSessionGuess(s);
    return;
  }
  if (s.guessInput == input && !s.guessCandidate.empty()) {
    return;
  }
  ++s.guessGeneration;
  s.guessInput = input;
  s.guessCandidate.clear();

  zg::SentenceGuessRequest req;
  req.candidate = top.text;
  req.rawInput = input;
  req.reading = pinyinOfComment(top.comment);
  req.precedingContext = buildPrecedingContext(&s);
  const bool privateField =
      zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags));
  if (!privateField && !s.editorContextAfter.empty()) {
    req.rightContext = s.editorContextAfter;
  }
  req.schema = schema;
  req.doublePinyin = doublePinyinSchema_;
  req.traditional = traditional;
  guessWorker_.schedule(s.sessionId, s.guessGeneration, std::move(req));
}

void ServerEngine::onGuessReady() {
  if (!initialized_ || !settings_.sentenceGuess || wubiSchema_) {
    return;
  }
  SessionState* s = sessions_.find(activeSessionId_);
  if (!s || !s->focused || s->assembled.empty() || !s->englishWord.empty()) {
    return;
  }
  const auto ready = guessWorker_.takeReady(s->sessionId, s->guessGeneration);
  if (!ready.has_value() || ready->empty()) {
    return;
  }
  if (s->spelledInput != s->guessInput || s->assembled.front().text == *ready) {
    return;
  }
  s->guessCandidate = *ready;
  s->assembled = zg::insertGuessCandidate(std::move(s->assembled), *ready);
  bool showPopup = false;
  std::string preedit;
  updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
  if (s->clientPopup) {
    notifyClientPopupFrame(s->sessionId);
  }
}

void ServerEngine::onConfigFileChanged() {
  maybeReloadSettings(/*forceContentCheck=*/true);
}

void ServerEngine::notifyClient(const SessionState& s, uint32_t kind, uint32_t param) {
#ifdef _WIN32
  if (s.clientNotifyHwnd != 0 && s.clientNotifyMsg != 0) {
    HWND target = reinterpret_cast<HWND>(static_cast<uintptr_t>(s.clientNotifyHwnd));
    if (IsWindow(target)) {
      PostMessageW(target, s.clientNotifyMsg, kind, param);
    }
  }
#endif
  if (clientNotifyCb_) {
    clientNotifyCb_(s.sessionId, kind, param);
  }
}

void ServerEngine::notifyClientPopupFrame(uint64_t sessionId) {
  SessionState* s = sessions_.find(sessionId);
  if (s == nullptr || !s->clientPopup) {
    return;
  }
  notifyClient(*s, zg::ipc::kNotifyPopupFrame, 0);
}

void ServerEngine::setSyncBridge(std::unique_ptr<ISyncBridge> syncBridge) {
  syncBridge_ = syncBridge ? std::move(syncBridge) : std::make_unique<NullSyncBridge>();
}

void ServerEngine::setSpeechBridge(std::unique_ptr<ISpeechBridge> speechBridge) {
  speechBridge_ = speechBridge ? std::move(speechBridge) : std::make_unique<NullSpeechBridge>();
}

void ServerEngine::setVoiceBallPresenter(std::unique_ptr<IVoiceBallPresenter> presenter) {
  voiceBall_ = presenter ? std::move(presenter) : std::make_unique<NullVoiceBallPresenter>();
}

void ServerEngine::setOpenVoiceSettingsCallback(std::function<void()> cb) {
  openVoiceSettingsCb_ = std::move(cb);
}

void ServerEngine::setVoiceTickWakeCallback(std::function<void(bool active)> cb) {
  voiceTickWakeCb_ = std::move(cb);
}

void ServerEngine::setAsyncKeyDownCheckForTest(std::function<bool(uint16_t)> fn) {
  asyncKeyDownCheck_ = std::move(fn);
}

void ServerEngine::setStatusBarCallbacks(std::function<void(const TrayMenuState&)> onState,
                                         std::function<void()> onSkin) {
  statusBarStateCb_ = std::move(onState);
  statusBarSkinCb_ = std::move(onSkin);
  if (statusBarStateCb_) {
    statusBarStateCb_(trayMenuStateThreadSafe());
  }
}

void ServerEngine::setTrayVisibilityCallback(std::function<void(bool)> onTrayVisible) {
  trayVisibilityCb_ = std::move(onTrayVisible);
}

void ServerEngine::saveSkinKeysFromUi(
    const std::vector<std::pair<std::string, std::string>>& updates) {
  if (updates.empty()) {
    return;
  }
  configWatcher_.saveKeysPreservingExtras(updates, settings_);
  bool statusBarPosOnly = true;
  for (const auto& [k, _] : updates) {
    if (k != "skin_statusbar_x" && k != "skin_statusbar_y") {
      statusBarPosOnly = false;
      break;
    }
  }
  if (!statusBarPosOnly) {
    onSkinSettingChange();
  }
}

int64_t ServerEngine::steadyNowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

void ServerEngine::updateSchemaFlags() {
  doublePinyinSchema_ = zg::isDoublePinyinSchema(settings_.schema);
  wubiSchema_ = zg::isWubiSchema(settings_.schema);
}

zg::SchemaPatchResult ServerEngine::applySchemaPatchesOnDisk() const {
  const std::string uDir = zg::userDir();
  const std::set<std::string> effectiveIds =
      settings_.fuzzyEnabled ? zg::normalizeFuzzyIds(settings_.fuzzyRules)
                             : std::set<std::string>{};
  const auto activeGrammar = zg::resolveActiveGrammarPatch(settings_, uDir);
  zg::RimeEngine::instance().setExternalGrammarActive(activeGrammar.has_value());
  zg::SchemaAbbrevOptions abbrev;
  abbrev.fullPinyinAbbrev = settings_.fullPinyinAbbrev;
  abbrev.doublePinyinAbbrev = settings_.doublePinyinAbbrev;
  zg::SchemaPatchResult res =
      zg::writeSchemaPatches(zg::sharedDir(), uDir, effectiveIds, activeGrammar, abbrev);
  const zg::SchemaPatchResult wubiRes =
      zg::writeWubiSchemaPatches(zg::sharedDir(), uDir, settings_);
  res.written += wubiRes.written;
  res.anyDeleted = res.anyDeleted || wubiRes.anyDeleted;
  res.anyChanged = res.anyChanged || wubiRes.anyChanged;
  return res;
}

bool ServerEngine::initialize(bool deferStartupWork) {
  if (initialized_) {
    return true;
  }
  if (!zg::ensureDir(zg::userDir()) || !zg::ensureDir(zg::configDir()) ||
      !zg::ensureDir(zg::typingStatsDir())) {
    return false;
  }
  configWatcher_.loadInitial(settings_);
  guessWorker_.setProvider(settings_.guessProvider);
  const std::string intelDir = zg::userDataDir() + "/userdict";
  zg::ensureDir(intelDir);
  zg::AppModeMemory::instance().load(intelDir + "/app_modes.tsv");
  traditionalAtomic_.store(settings_.traditional, std::memory_order_relaxed);
  updateSchemaFlags();
  publishTrayMenuState();

  const zg::SchemaPatchResult patchRes = applySchemaPatchesOnDisk();

  const std::string dDir = zg::dataDir();
  const std::string sDir = zg::sharedDir();
  const std::string uDir = zg::userDir();
  const std::string targetSchema = settings_.schema;
  const bool targetTrad = settings_.traditional;
  const bool targetEmoji = settings_.emoji;
  const bool startupNeedsDeploy =
      patchRes.anyDeleted || patchRes.anyChanged ||
      needsStartupDeploy(sDir, uDir, targetSchema);

  if (deferStartupWork) {
    lastTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
    lastActivityMs_ = 0;
    serverStartedMs_ = zg::monotonicMs();
    voiceStartupWarmupDone_ = false;
    speechBridge_->setIdleTimeoutSec(settings_.voiceKeepModelResident ? 0 : 300);
    initialized_ = true;
    deployRunning_.store(true);
    deployThread_ = std::thread([this, dDir, sDir, uDir, intelDir, targetSchema, targetTrad,
                                 targetEmoji, startupNeedsDeploy]() {
      std::thread pipelineThread([dDir, sDir, intelDir, targetSchema]() {
        zg::preparePipeline(dDir, sDir);
        zg::ContextualRegret::instance().load(intelDir + "/contextual_regret.tsv");
        zg::AppModeMemory::instance().load(intelDir + "/app_modes.tsv");
        zg::AppWords::instance().load(intelDir + "/app_words.tsv");
        zg::EmailDomainMemory::instance().load(intelDir + "/email_domains.tsv");
        zg::UserWords::instance().prepareIndex(targetSchema);
      });

      auto& rime = zg::RimeEngine::instance();
      int64_t warmed = 0;
      if (rime.initialize(sDir, uDir)) {
        if (startupNeedsDeploy) {
          rime.deploy(true);
        }
        warmed = rime.createSession();
        if (warmed != 0) {
          const std::string cur = rime.currentSchema(warmed);
          if (cur != targetSchema) {
            if (!rime.selectSchema(warmed, targetSchema) && cur != "zheguang_pinyin") {
              rime.selectSchema(warmed, "zheguang_pinyin");
            }
          }
          rime.setOption(warmed, "ascii_mode", false);
          rime.setOption(warmed, "traditional", targetTrad);
          rime.setOption(warmed, "emoji", targetEmoji);
          warmRimeSession(warmed);
        }
      }
      pipelineThread.join();
      warmedProbeTrad_.store(targetTrad);
      const int64_t prev = warmedProbeSession_.exchange(warmed);
      if (prev != 0) {
        rime.destroySession(prev);
      }
      deployGeneration_.fetch_add(1);
      deployRunning_.store(false);
    });
    return true;
  }

  // Load pure C++ lookup tables (HanVariant, RareChars, SymbolNames, WordSet, CodeWeights,
  // UserWords + current-schema index) in parallel with librime initialization & session warmup.
  std::thread pipelineThread([dDir, sDir, intelDir, targetSchema]() {
    zg::preparePipeline(dDir, sDir);
    zg::ContextualRegret::instance().load(intelDir + "/contextual_regret.tsv");
    zg::AppModeMemory::instance().load(intelDir + "/app_modes.tsv");
    zg::AppWords::instance().load(intelDir + "/app_words.tsv");
    zg::EmailDomainMemory::instance().load(intelDir + "/email_domains.tsv");
    zg::UserWords::instance().prepareIndex(targetSchema);
  });

  auto& rime = zg::RimeEngine::instance();
  if (!rime.initialize(sDir, uDir)) {
    pipelineThread.join();
    return false;
  }
  if (startupNeedsDeploy) {
    // 随包词库/方案升级或补丁变动时走 fullCheck=true，确保 build/ 下的 schema 与 table.bin 完整重建
    rime.deploy(true);
  }
  probeDeployGen_ = deployGeneration_.load();
  ensureProbeSession(settings_.traditional);
  // Warm up librime's first-query hot path (table/prism/octagram/opencc page-in)
  // before accepting IPC so the user's very first keypress is instantaneous.
  warmRimeSession(probeSession_);
  pipelineThread.join();

  lastTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
  lastActivityMs_ = 0;
  serverStartedMs_ = zg::monotonicMs();
  voiceStartupWarmupDone_ = false;
  speechBridge_->setIdleTimeoutSec(settings_.voiceKeepModelResident ? 0 : 300);
  initialized_ = true;
  return true;
}

void ServerEngine::shutdown() {
  guessWorker_.shutdown();
  joinDeployThread();
  const int64_t strayWarmed = warmedProbeSession_.exchange(0);
  if (strayWarmed != 0) {
    zg::RimeEngine::instance().destroySession(strayWarmed);
  }
  if (initialized_) {
    sessions_.forEach([this](SessionState& s) {
      if (s.rimeSession != 0) {
        zg::RimeEngine::instance().destroySession(s.rimeSession);
        s.rimeSession = 0;
      }
    });
    destroyProbeSession();
    flushStats();
    cancelVoiceListening(/*clearError=*/true);
    voiceBall_->hide();
    speechBridge_->onShutdown();
    popup_->hide();
    syncBridge_->onShutdown();
    initialized_ = false;
  }
}

void ServerEngine::maybeReloadSettings(bool forceContentCheck) {
  lastSettingsPollMs_ = zg::monotonicMs();
  const std::string prevConfiguredDevice = settings_.deviceName;
  const bool prevFullPinyinAbbrev = settings_.fullPinyinAbbrev;
  const bool prevDoublePinyinAbbrev = settings_.doublePinyinAbbrev;
  const ConfigDiff diff = configWatcher_.reloadIfChanged(settings_, forceContentCheck);
  if (!diff.changed) {
    return;
  }
  const bool abbrevChanged =
      (settings_.fullPinyinAbbrev != prevFullPinyinAbbrev) ||
      (settings_.doublePinyinAbbrev != prevDoublePinyinAbbrev);
  if (prevConfiguredDevice != settings_.deviceName) {
    zg::Settings prevSnap = settings_;
    prevSnap.deviceName = prevConfiguredDevice;
    const std::string prevDevice = zg::effectiveDeviceName(prevSnap);
    const std::string nextDevice = zg::effectiveDeviceName(settings_);
    if (prevDevice != nextDevice) {
      const zg::TypingStatsRepository repo(zg::typingStatsDir());
      repo.renameDevice(prevDevice, nextDevice, zg::persistentDeviceId());
    }
  }
  updateSchemaFlags();

  if (diff.fuzzyChanged || diff.grammarChanged || abbrevChanged || diff.wubiPatchChanged) {
    probeCache_.clear();
    const zg::SchemaPatchResult patchRes = applySchemaPatchesOnDisk();
    const bool fullCheck =
        patchRes.anyDeleted || patchRes.anyChanged || diff.grammarChanged;
    const bool resetRuntime = diff.grammarChanged;
    if (resetRuntime) {
      commitsSinceGrammarTrim_ = 0;
      idleGrammarTrimmed_ = false;
    }
    const bool alreadyIdle =
        !composingAnywhere() &&
        (resetRuntime || lastActivityMs_ == 0 ||
         (zg::monotonicMs() - lastActivityMs_ >= kDeployIdleMs));
    if (alreadyIdle && !deployRunning_.load()) {
      deployWanted_ = false;
      deployFullCheck_ = false;
      deployResetRuntime_ = false;
      launchBackgroundDeploy(fullCheck, resetRuntime);
    } else {
      requestDeploy(fullCheck, resetRuntime);
    }
  }
  if (diff.schemaChanged) {
    ++configGeneration_;
    destroyProbeSession();
    if (!deployRunning_.load()) {
      adoptWarmedProbeSession();
      ensureProbeSession(settings_.traditional);
      warmRimeSession(probeSession_);
      zg::UserWords::instance().prepareIndex(settings_.schema);
    }
    sessions_.forEach([this](SessionState& s) {
      if (s.rimeSession != 0 &&
          zg::RimeEngine::instance().input(s.rimeSession).empty() &&
          s.literals.empty()) {
        applySchema(s, /*resetAscii=*/false);
        s.page = 0;
        s.highlighted = 0;
      }
    });
  }
  if (diff.correctionChanged) {
    ++configGeneration_;
    probeCache_.clear();
    sessions_.forEach([this](SessionState& s) {
      if (s.rimeSession != 0 &&
          zg::RimeEngine::instance().input(s.rimeSession).empty() &&
          s.literals.empty()) {
        zg::RimeEngine::instance().applyCorrectionProperties(
            s.rimeSession, settings_, doublePinyinSchema_, /*probe=*/wubiSchema_);
        s.appliedConfigGen = configGeneration_;
      }
    });
  }
  if (diff.sentenceGuessChanged) {
    guessWorker_.setProvider(settings_.guessProvider);
    guessWorker_.requestUnload();
    sessions_.forEach([this](SessionState& s) { cancelSessionGuess(s); });
  }
  if (diff.traditionalChanged) {
    traditionalAtomic_.store(settings_.traditional, std::memory_order_relaxed);
    ++configGeneration_;
    syncProbeSession(settings_.traditional);
    sessions_.forEach([this](SessionState& s) {
      if (s.rimeSession != 0 &&
          zg::RimeEngine::instance().input(s.rimeSession).empty() &&
          s.literals.empty()) {
        zg::RimeEngine::instance().setOption(s.rimeSession, "traditional",
                                             settings_.traditional);
        s.savedTraditional = settings_.traditional;
        s.appliedConfigGen = configGeneration_;
      } else if (s.rimeSession == 0 && s.literals.empty()) {
        s.savedTraditional = settings_.traditional;
        s.appliedConfigGen = configGeneration_;
      }
    });
  }
  if (diff.emojiChanged) {
    ++configGeneration_;
    probeCache_.clear();
    if (probeSession_ != 0) {
      zg::RimeEngine::instance().setOption(probeSession_, "emoji", settings_.emoji);
    }
    sessions_.forEach([this](SessionState& s) {
      if (s.rimeSession != 0 &&
          zg::RimeEngine::instance().input(s.rimeSession).empty() &&
          s.literals.empty()) {
        zg::RimeEngine::instance().setOption(s.rimeSession, "emoji", settings_.emoji);
        s.appliedConfigGen = configGeneration_;
      }
    });
  }
  if (diff.fullShapeChanged) {
    ++configGeneration_;
    sessions_.forEach([this](SessionState& s) {
      if (s.rimeSession != 0 &&
          zg::RimeEngine::instance().input(s.rimeSession).empty() &&
          s.literals.empty()) {
        zg::RimeEngine::instance().setOption(s.rimeSession, "full_shape", settings_.fullShape);
        s.appliedConfigGen = configGeneration_;
      }
    });
  }
  if (diff.embedPreeditChanged) {
    if (SessionState* active = sessions_.find(activeSessionId_)) {
      if (active->focused && hasPopupContent(*active)) {
        bool showPopup = false;
        std::string preedit;
        updateSessionAndPopup(*active, showPopup, preedit, /*reuseAssembled=*/true);
      }
    }
  }
  if (diff.skinChanged) {
    popup_->onSkinSettingsChanged();
    voiceBall_->onSkinSettingsChanged();
    if (statusBarSkinCb_) {
      statusBarSkinCb_();
    }
  }
  if (diff.voiceConfigChanged) {
    if (!settings_.voiceEnabled) {
      voiceModeActive_ = false;
      if (voiceState_ != VoiceState::Idle) {
        cancelVoiceListening(/*clearError=*/true);
      }
    }
    if (diff.voiceModelRevisionChanged) {
      speechBridge_->unloadModels();
    }
    if (diff.voiceModelSettingsChanged) {
      syncVoiceModelResidency(/*triggerWarmup=*/true);
    }
    broadcastVoiceConfigToClients();
    updateVoiceBallPresentation();
  }
  if (diff.trayIconChanged && trayVisibilityCb_) {
    trayVisibilityCb_(configWatcher_.showTrayIcon());
  }
  publishTrayMenuState();
}

void ServerEngine::applySchema(SessionState& s, bool resetAscii) {
  auto& rime = zg::RimeEngine::instance();
  if (s.rimeSession == 0) {
    return;
  }
  const bool targetAscii = resetAscii ? false : s.savedAsciiMode;
  const bool targetTrad = s.savedTraditional;
  const std::string currentSchema = rime.currentSchema(s.rimeSession);
  if (currentSchema != settings_.schema) {
    if (!rime.selectSchema(s.rimeSession, settings_.schema) &&
        currentSchema != "zheguang_pinyin") {
      rime.selectSchema(s.rimeSession, "zheguang_pinyin");
    }
  }
  rime.setOption(s.rimeSession, "ascii_mode", targetAscii);
  rime.setOption(s.rimeSession, "traditional", targetTrad);
  rime.setOption(s.rimeSession, "emoji", settings_.emoji);
  rime.setOption(s.rimeSession, "full_shape", settings_.fullShape);
  rime.applyCorrectionProperties(s.rimeSession, settings_, doublePinyinSchema_,
                                 /*probe=*/wubiSchema_);
  s.savedAsciiMode = targetAscii;
  s.savedTraditional = targetTrad;
  s.literals.clear();
  s.assembled.clear();
  s.fetchLimit = 0;
  s.spelledInput.clear();
  clearPicked(s);
  s.pickedQuickPhrases.clear();
  s.appliedSchema = settings_.schema;
  s.appliedConfigGen = configGeneration_;
  s.appliedDeployGen = deployGeneration_.load();
}

bool ServerEngine::ensureClientSession(SessionState& s) {
  if (s.rimeSession != 0) {
    return true;
  }
  joinDeployThread();
  adoptWarmedProbeSession();
  s.rimeSession = zg::RimeEngine::instance().createSession();
  if (s.rimeSession == 0) {
    return false;
  }
  applySchema(s, /*resetAscii=*/false);
  return true;
}

void ServerEngine::destroyClientSessionsForDeploy() {
  auto& rime = zg::RimeEngine::instance();
  sessions_.forEach([&](SessionState& s) {
    if (s.rimeSession != 0) {
      s.savedAsciiMode = rime.getOption(s.rimeSession, "ascii_mode");
      s.savedTraditional = rime.getOption(s.rimeSession, "traditional");
      if (!rime.input(s.rimeSession).empty() || !s.literals.empty()) {
        clearCompositionState(s);
      }
      rime.destroySession(s.rimeSession);
      s.rimeSession = 0;
    }
  });
}

void ServerEngine::ensureProbeSession(bool traditional) {
  if (probeSession_ != 0) {
    syncProbeSession(traditional);
    return;
  }
  auto& rime = zg::RimeEngine::instance();
  probeSession_ = rime.createSession();
  if (probeSession_ != 0) {
    const std::string currentSchema = rime.currentSchema(probeSession_);
    if (currentSchema != settings_.schema) {
      if (!rime.selectSchema(probeSession_, settings_.schema) &&
          currentSchema != "zheguang_pinyin") {
        rime.selectSchema(probeSession_, "zheguang_pinyin");
      }
    }
    rime.setOption(probeSession_, "ascii_mode", false);
    rime.setOption(probeSession_, "traditional", traditional);
    rime.setOption(probeSession_, "emoji", settings_.emoji);
    rime.applyCorrectionProperties(probeSession_, settings_, doublePinyinSchema_,
                                 /*probe=*/true);
    probeTraditional_ = traditional;
  }
}

void ServerEngine::syncProbeSession(bool traditional) {
  if (probeSession_ != 0 && probeTraditional_ != traditional) {
    zg::RimeEngine::instance().setOption(probeSession_, "traditional", traditional);
    probeTraditional_ = traditional;
    probeCache_.clear();
  }
}

void ServerEngine::destroyProbeSession() {
  if (probeSession_ != 0) {
    zg::RimeEngine::instance().destroySession(probeSession_);
    probeSession_ = 0;
  }
  probeCache_.clear();
}

zg::Candidates ServerEngine::probeCandidates(const std::string& code, bool traditional) {
  const uint64_t gen = deployGeneration_.load();
  if (probeDeployGen_ != gen) {
    destroyProbeSession();
    probeDeployGen_ = gen;
  }
  ensureProbeSession(traditional);
  if (const auto it = probeCache_.find(code); it != probeCache_.end()) {
    return it->second;
  }
  auto& rime = zg::RimeEngine::instance();
  zg::Candidates result;
  if (probeSession_ != 0) {
    rime.clearComposition(probeSession_);
    for (char ch : code) {
      rime.processKey(probeSession_, static_cast<unsigned char>(ch), 0);
    }
    const auto snapshot = rime.snapshot(probeSession_, 12);
    result.reserve(snapshot.candidates.size());
    for (const auto& item : snapshot.candidates) {
      zg::Candidate candidate;
      candidate.text = item.text;
      candidate.comment = item.comment;
      candidate.index = -1;
      result.push_back(std::move(candidate));
    }
    rime.clearComposition(probeSession_);
  }
  if (probeCache_.size() >= kProbeCacheMaxEntries) {
    probeCache_.clear();
  }
  probeCache_.emplace(code, result);
  return result;
}

uint32_t ServerEngine::toCoreScopeFlags(uint32_t ipcScopeFlags) {
  uint32_t out = zg::kScopeNone;
  if ((ipcScopeFlags & zg::ipc::kInputScopePassword) != 0u) out |= zg::kScopePassword;
  if ((ipcScopeFlags & zg::ipc::kInputScopeUrl) != 0u) out |= zg::kScopeUrl;
  if ((ipcScopeFlags & zg::ipc::kInputScopeEmail) != 0u) out |= zg::kScopeEmail;
  if ((ipcScopeFlags & zg::ipc::kInputScopeNumber) != 0u) out |= zg::kScopeNumber;
  if ((ipcScopeFlags & zg::ipc::kInputScopeSearch) != 0u) out |= zg::kScopeSearch;
  if ((ipcScopeFlags & zg::ipc::kInputScopeCode) != 0u) out |= zg::kScopeCode;
  return out;
}

bool ServerEngine::scopeForcesAscii(uint32_t ipcScopeFlags) {
  return zg::AppSceneClassifier::isForcedAsciiScope(toCoreScopeFlags(ipcScopeFlags));
}

bool ServerEngine::preferredAsciiForApp(const std::string& appId) const {
  return zg::AppModeMemory::instance().resolveAsciiMode(appId, zg::kScopeNone, menuAsciiMode_);
}

void ServerEngine::rememberAppAsciiPref(const std::string& appId, bool asciiMode) {
  if (appId.empty()) return;
  zg::AppModeMemory::instance().rememberMode(appId, asciiMode);
}

void ServerEngine::applyAppAndScopePolicy(SessionState& s,
                                          const std::string& incomingAppId,
                                          uint32_t incomingScopeFlags,
                                          bool wasFocused,
                                          bool notifyClientOnChange) {
  const std::string normApp = SessionManager::normalizeAppId(incomingAppId);
  const bool appChanged = (!normApp.empty() && normApp != s.appId);
  if (!normApp.empty()) {
    s.appId = normApp;
  }
  s.inputScopeFlags = incomingScopeFlags;
  const uint32_t coreScope = toCoreScopeFlags(s.inputScopeFlags);
  if (zg::AppSceneClassifier::isPrivateScope(coreScope)) {
    s.editorContextBefore.clear();
    s.editorContextAfter.clear();
  }

  auto& rime = zg::RimeEngine::instance();
  const bool currentAscii =
      (s.rimeSession != 0) ? rime.getOption(s.rimeSession, "ascii_mode") : s.savedAsciiMode;
  bool targetAscii = currentAscii;
  auto& modeMem = zg::AppModeMemory::instance();

  if (modeMem.isTemporaryAsciiForced(coreScope)) {
    if (!s.forcedAsciiByScope) {
      s.preScopeAsciiMode = currentAscii;
      s.forcedAsciiByScope = true;
    }
    targetAscii = true;
  } else if (s.forcedAsciiByScope) {
    s.forcedAsciiByScope = false;
    targetAscii = s.preScopeAsciiMode;
    if (!s.appId.empty()) {
      if (const auto saved = modeMem.savedMode(s.appId); saved.has_value()) {
        targetAscii = *saved;
      }
    }
  } else if (!s.appId.empty() && (!wasFocused || appChanged)) {
    targetAscii = modeMem.resolveAsciiMode(s.appId, coreScope, currentAscii);
  }

  if (targetAscii != currentAscii || targetAscii != s.savedAsciiMode) {
    s.savedAsciiMode = targetAscii;
    if (s.rimeSession != 0) {
      rime.setOption(s.rimeSession, "ascii_mode", targetAscii);
    }
    if (notifyClientOnChange) {
      notifyClient(s, zg::ipc::kNotifyAsciiMode, targetAscii ? 1u : 0u);
    }
  }
}

void ServerEngine::updateEditorContextAfterCommit(SessionState& s,
                                                  const std::string& text) {
  if (text.empty()) return;
  if (zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags))) {
    s.editorContextBefore.clear();
    s.editorContextAfter.clear();
    return;
  }
  s.editorContextBefore =
      trimUtf8TailChars(s.editorContextBefore + text, kEditorContextBeforeMaxChars);
}

void ServerEngine::setEditorContextAfterFinalCommit(
    SessionState& s, const std::string& beforeCommit,
    const std::string& finalCommitted) {
  if (finalCommitted.empty()) return;
  if (zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags))) {
    s.editorContextBefore.clear();
    s.editorContextAfter.clear();
    return;
  }
  s.editorContextBefore =
      trimUtf8TailChars(beforeCommit + finalCommitted, kEditorContextBeforeMaxChars);
}

void ServerEngine::popEditorContextChar(SessionState& s) {
  if (s.editorContextBefore.empty()) return;
  auto cps = zg::utf8Split(s.editorContextBefore);
  if (cps.empty()) {
    s.editorContextBefore.clear();
    return;
  }
  cps.pop_back();
  std::string out;
  for (const auto& c : cps) out += c;
  s.editorContextBefore = std::move(out);
}

std::string ServerEngine::buildPrecedingContext(const SessionState* s) const {
  if (s != nullptr && (s->inputScopeFlags & zg::ipc::kInputScopePassword) != 0u) {
    return {};
  }
  const std::string recent = zg::WordPairs::instance().activeRecentContext();
  const std::string editorBefore = (s != nullptr) ? s->editorContextBefore : std::string();
  const std::string picked = (s != nullptr) ? s->pickedText : std::string();
  return zg::extractContextForReranker(editorBefore, recent, picked,
                                       /*privateInput=*/false,
                                       /*noPersonalized=*/false);
}

zg::AutoSpacePlan ServerEngine::planPanguAutoSpace(
    const SessionState& s,
    const std::string& beforeUTF8,
    const std::string& incoming,
    const std::string& afterUTF8) const {
  zg::AutoSpacePlan noop;
  noop.text = incoming;
  if (!settings_.panguAutoSpace || incoming.empty()) {
    return noop;
  }
  const uint32_t coreScope = toCoreScopeFlags(s.inputScopeFlags);
  if (zg::AppSceneClassifier::isPrivateScope(coreScope) ||
      zg::AppSceneClassifier::isForcedAsciiScope(coreScope)) {
    return noop;
  }
  const zg::InputScene scene =
      zg::AppSceneClassifier::classify(s.appId, coreScope);
  return zg::planAutoSpacing(beforeUTF8, incoming, afterUTF8,
                             settings_.panguAutoSpace,
                             zg::isAutoSpaceSceneDisabled(scene));
}

std::string ServerEngine::applyPanguAutoSpace(const SessionState& s,
                                              const std::string& beforeUTF8,
                                              const std::string& incoming,
                                              const std::string& afterUTF8) const {
  return planPanguAutoSpace(s, beforeUTF8, incoming, afterUTF8).text;
}

bool ServerEngine::readsAsPinyin(const std::string& input) const {
  if (doublePinyinSchema_) {
    return zg::readsDoublePinyin(input, settings_.schema);
  }
  return zg::strictPinyinSplits(zg::asciiLetters(input));
}

zg::AssembleOptions ServerEngine::assembleOptions(const std::string& input,
                                                  const SessionState* s) const {
  zg::AssembleOptions options;
  options.doublePinyin = doublePinyinSchema_;
  options.enableAbbreviation = settings_.abbrevEnabledFor(doublePinyinSchema_);
  options.correction = settings_.correction;
  options.neighbor = settings_.neighbor;
  options.transposition = settings_.transposition;
  options.extra = settings_.extra;
  options.omission = settings_.omission;
  options.correctionStrength = settings_.correctionStrength;
  options.rareChars = settings_.rareChars;
  options.mixed = zg::isPureWubiSchema(settings_.schema) ? false : settings_.mixedInput;
  options.mixedPinyinValid = wubiSchema_ ? false : readsAsPinyin(input);
  const uint32_t coreScope =
      (s != nullptr) ? toCoreScopeFlags(s->inputScopeFlags) : zg::kScopeNone;
  const bool privateField = zg::AppSceneClassifier::isPrivateScope(coreScope);
  options.precedingContext =
      privateField ? std::string() : zg::WordPairs::instance().activeRecentContext();
  options.editorContext =
      (!privateField && s != nullptr) ? s->editorContextBefore : std::string();
  options.pickedText =
      (!privateField && s != nullptr) ? s->pickedText : std::string();
  options.rightContext =
      (!privateField && s != nullptr) ? s->editorContextAfter : std::string();
  options.appId = (s != nullptr) ? s->appId : std::string();
  options.inputScopeFlags = coreScope;
  options.privateInput = privateField;
  options.allowZeroContextNBest = true;
  options.enableSmartHelpers = true;
  options.quickPhraseTyping = settings_.quickPhraseTyping;
  options.stripRimeQuickPhrases =
      !settings_.quickPhraseTyping ||
      zg::QuickPhraseLookup::instance().hasAuthoritativePhrasesFile();
  options.traditional = settings_.traditional;
  options.blocked.insert(settings_.blockedWords.begin(), settings_.blockedWords.end());
  return options;
}

bool ServerEngine::hasPopupContent(const SessionState& s) const {
  if (!s.englishWord.empty()) {
    return true;
  }
  if (s.rimeSession == 0) {
    return false;
  }
  const auto& rime = zg::RimeEngine::instance();
  if (!rime.input(s.rimeSession).empty()) {
    return true;
  }
  return !useInlinePreedit(s) && !s.literals.empty();
}

std::string ServerEngine::composingDisplay(const SessionState& s,
                                           const std::string& snapshotPreedit,
                                           const std::string& input,
                                           bool* selectedOut) const {
  if (input.empty()) {
    if (selectedOut != nullptr) {
      *selectedOut = false;
    }
    return zg::literalsText(s.literals);
  }
  const bool selected = snapshotHasSelected(snapshotPreedit);
  if (selectedOut != nullptr) {
    *selectedOut = selected;
  }
  if (wubiSchema_) {
    const std::string formatted = zg::formatWubiPreedit(snapshotPreedit, input);
    return zg::insertLiterals(formatted, s.literals);
  }
  const bool latinPreedit =
      !selected && settings_.mixedInput && !readsAsPinyin(input) &&
      !s.assembled.empty() &&
      zg::isLatinText(s.assembled.front().text);
  const std::string formatted = zg::formatPreedit(
      snapshotPreedit, input, doublePinyinSchema_, latinPreedit);
  if (selected) {
    return formatted + zg::literalsText(s.literals);
  }
  return zg::insertLiterals(formatted, s.literals);
}

std::string ServerEngine::currentPreedit(const SessionState& s) const {
  if (!s.voicePreeditUTF8.empty() && settings_.embedPreedit && !s.uiLess) {
    return s.voicePreeditUTF8;
  }
  if (!useInlinePreedit(s)) {
    return {};
  }
  if (!s.englishWord.empty()) {
    return s.englishWord;
  }
  if (s.rimeSession == 0) {
    return {};
  }
  auto& rime = zg::RimeEngine::instance();
  const std::string input = rime.input(s.rimeSession);
  if (input.empty()) {
    return s.literals.empty() ? std::string() : zg::literalsText(s.literals);
  }
  const auto snapshot = rime.snapshot(s.rimeSession, 0);
  return composingDisplay(s, snapshot.preedit, input);
}

bool ServerEngine::isVerticalCandidateList() const {
  const bool configuredVertical =
      normalizeSkinOrientation(settings_.extraValue("skin_orientation")) == "vertical";
  return popup_ ? popup_->effectiveVerticalLayout(configuredVertical) : configuredVertical;
}

void ServerEngine::updateSessionAndPopup(SessionState& s, bool& outShowPopup,
                                         std::string& outPreedit,
                                         bool reuseAssembled,
                                         bool expandLookahead) {
  auto& rime = zg::RimeEngine::instance();
  const std::string input = rime.input(s.rimeSession);
  const bool asciiMode = rime.getOption(s.rimeSession, "ascii_mode");
  const bool traditional = rime.getOption(s.rimeSession, "traditional");

  if (!s.englishWord.empty()) {
    const int pageSize = std::max(1, settings_.pageSize);
    if (!reuseAssembled || s.spelledInput != s.englishWord || s.assembled.empty()) {
      zg::Candidates enList = zg::englishWordCandidates(
          s.englishWord, std::max(settings_.candidateLimit, 40));
      if (settings_.quickPhraseTyping) {
        const std::string currentSchema = rime.currentSchema(s.rimeSession);
        const auto matchedQp = zg::QuickPhraseLookup::instance().matchForInput(
            currentSchema, s.englishWord);
        if (!matchedQp.empty()) {
          zg::Candidates merged;
          merged.reserve(matchedQp.size() + enList.size());
          std::set<std::string> seen;
          for (const auto& qp : matchedQp) {
            zg::Candidate cand;
            cand.text = qp.display.empty() ? zg::quickPhraseDisplay(qp.text) : qp.display;
            cand.commitText = qp.text;
            cand.index = -1;
            cand.source = zg::CandidateSource::QuickPhrase;
            seen.insert(cand.text);
            seen.insert(qp.text);
            merged.push_back(std::move(cand));
          }
          for (auto& item : enList) {
            if (seen.count(item.text) == 0) {
              merged.push_back(std::move(item));
            }
          }
          enList = std::move(merged);
        }
      }
      s.assembled = std::move(enList);
      s.spelledInput = s.englishWord;
    }
    const zg::CandidateCursor clamped = zg::clampCandidateCursor(
        {s.page, s.highlighted}, static_cast<int>(s.assembled.size()), pageSize);
    s.page = clamped.page;
    s.highlighted = clamped.highlighted;
    const bool inlineMode = useInlinePreedit(s);
    outPreedit = inlineMode ? s.englishWord : std::string();
    outShowPopup = true;
    if (!s.uiLess && s.focused) {
      PopupState ps;
      ps.visible = true;
      ps.externalPresent = s.clientPopup;
      ps.sessionId = s.sessionId;
      ps.caretRect = s.caretRect;
      ps.preedit = inlineMode ? std::string() : s.englishWord;
      ps.preeditCaretBytes = static_cast<uint32_t>(ps.preedit.size());
      ps.highlightedIndex = s.highlighted;
      ps.page = s.page;
      const int total = static_cast<int>(s.assembled.size());
      ps.totalPages = (total + pageSize - 1) / pageSize;
      ps.hasPrevPage = s.page > 0;
      ps.hasNextPage = (s.page + 1) * pageSize < total;
      ps.asciiMode = asciiMode;
      ps.traditional = traditional;
      ps.showPinyin = false;
      const int begin = s.page * pageSize;
      const int end = std::min(total, begin + pageSize);
      for (int i = begin; i < end; ++i) {
        PopupCandidateView pv;
        pv.text = s.assembled[static_cast<size_t>(i)].text;
        ps.candidates.push_back(std::move(pv));
      }
      popup_->update(ps);
    } else {
      popup_->hide();
    }
    return;
  }

  if (!input.empty()) {
    const int pageSize = std::max(1, settings_.pageSize);
    const std::string currentSchema = rime.currentSchema(s.rimeSession);
    const bool isWubi = zg::isWubiSchema(currentSchema);
    const int candidateFloor = std::max(1, settings_.candidateLimit);
    const int baseLimit =
        isWubi
            ? std::max(candidateFloor, 60)
            : ((zg::expectedSyllables(input, doublePinyinSchema_) == 1)
                   ? std::max(candidateFloor, 200)
                   : candidateFloor);
    if (s.spelledInput != input || s.fetchLimit < baseLimit) {
      s.fetchLimit = baseLimit;
    }
    const int needed = (s.page + 2) * pageSize;
    zg::RimeSnapshot snapshot;

    // Fast path for cursor moves / page flips / focus restoration when assembled candidates
    // already cover the requested page + lookahead (avoids redundant Rime snapshot + probes).
    const bool canReuse = reuseAssembled && s.spelledInput == input &&
                          !s.assembled.empty() &&
                          (!expandLookahead || static_cast<int>(s.assembled.size()) >= needed);
    if (canReuse) {
      snapshot = rime.snapshot(s.rimeSession, 0);
    } else {
      size_t prevCount = 0;
      bool firstLoop = true;
      const std::set<std::string> fuzzyIds =
          settings_.fuzzyEnabled ? settings_.fuzzyRules : std::set<std::string>{};
      zg::AssembleOptions options = assembleOptions(input, &s);
      options.schema = currentSchema;
      options.fuzzyRules = fuzzyIds;
      options.demoted = s.demote.activeDemoted();
      if (!isWubi && settings_.sentenceGuess && s.guessInput == input &&
          !s.guessCandidate.empty()) {
        options.guessCandidate = s.guessCandidate;
      }
      bool demotedApplied = false;

      for (;;) {
        snapshot = rime.snapshot(s.rimeSession, s.fetchLimit);
        zg::Candidates raw;
        raw.reserve(snapshot.candidates.size());
        for (const auto& item : snapshot.candidates) {
          zg::Candidate candidate;
          candidate.text = item.text;
          candidate.comment = item.comment;
          candidate.index = item.index;
          candidate.corrected = item.correctedConsumed > 0;
          candidate.correctedConsumed = item.correctedConsumed;
          raw.push_back(std::move(candidate));
        }
        const std::string activeCode = zg::appendedCode(snapshot.preedit, input);
        options.hasNativeCorrection = snapshot.hasNativeCorrection;
        options.uncommittedInput = activeCode;
        options.quickPhraseTyping = settings_.quickPhraseTyping;
        options.stripRimeQuickPhrases =
            !settings_.quickPhraseTyping ||
            zg::QuickPhraseLookup::instance().hasAuthoritativePhrasesFile();
        const bool canInjectQuickPhrase =
            settings_.quickPhraseTyping && !snapshotHasSelected(snapshot.preedit) &&
            s.pickedText.empty() && s.literals.empty();
        options.quickPhrases =
            canInjectQuickPhrase
                ? zg::QuickPhraseLookup::instance().matchForInput(currentSchema, input)
                : std::vector<zg::QuickPhraseEntry>{};
        options.priorityWords.clear();
        options.learnedCandidates.clear();
        if (!isWubi) {
          const auto priorityEntries =
              zg::UserWords::instance().priorityEntriesFor(activeCode, currentSchema, fuzzyIds);
          for (const auto& entry : priorityEntries) {
            std::string word = traditional ? zg::HanVariant::instance().toTraditional(entry.word)
                                           : zg::HanVariant::instance().toSimplified(entry.word);
            if (entry.manual) {
              options.priorityWords.push_back(std::move(word));
            } else {
              options.learnedCandidates.push_back(
                  {std::move(word), entry.count, entry.recentAt,
                   entry.personalScore, entry.exactMatch});
            }
          }
        }
        if (settings_.mixedInput && !zg::isPureWubiSchema(currentSchema)) {
          options.learnedEnglish = zg::EnglishLearned::instance().candidates(
              zg::asciiLetters(activeCode));
        } else {
          options.learnedEnglish.clear();
        }
        demotedApplied = false;
        options.demotedApplied = &demotedApplied;
        zg::Candidates nextAssembled = zg::assemble(
            raw, input, options,
            [this, traditional](const std::string& code) {
              return probeCandidates(code, traditional);
            });
        const bool hitLimit = static_cast<int>(snapshot.candidates.size()) >= s.fetchLimit;
        const bool grew = firstLoop || nextAssembled.size() > prevCount;
        prevCount = nextAssembled.size();
        firstLoop = false;
        s.assembled = std::move(nextAssembled);
        if (!hitLimit || static_cast<int>(s.assembled.size()) >= needed) {
          break;
        }
        if (!grew && (isWubi || s.fetchLimit >= 4096)) {
          break;
        }
        if (!grew) {
          const int activeExpected = zg::expectedSyllables(activeCode, doublePinyinSchema_);
          const bool hasSingle = std::any_of(
              s.assembled.begin(), s.assembled.end(),
              [](const zg::Candidate& item) {
                return zg::utf8Length(item.text) == 1 && zg::hanCount(item.text) == 1;
              });
          if (activeExpected <= 1 || hasSingle) {
            break;
          }
        }
        s.fetchLimit *= 2;
      }

      s.demote.setApplied(demotedApplied);
      s.spelledInput = input;
      if (isWubi) {
        cancelSessionGuess(s);
      } else {
        scheduleSessionGuess(s, input, currentSchema, traditional);
      }
    }
    const zg::CandidateCursor clamped = zg::clampCandidateCursor(
        {s.page, s.highlighted}, static_cast<int>(s.assembled.size()), pageSize);
    s.page = clamped.page;
    s.highlighted = clamped.highlighted;

    bool selected = false;
    const std::string display = composingDisplay(s, snapshot.preedit, input, &selected);
    if (!selected) {
      clearPicked(s);
      s.pickedQuickPhrases.clear();
    }
    const bool inlineMode = useInlinePreedit(s);
    outPreedit = inlineMode ? display : std::string();
    outShowPopup = true;

    if (!s.uiLess && s.focused) {
      PopupState ps;
      ps.visible = true;
      ps.externalPresent = s.clientPopup;
      ps.sessionId = s.sessionId;
      ps.caretRect = s.caretRect;
      ps.preedit = inlineMode ? std::string() : display;
      ps.preeditCaretBytes = static_cast<uint32_t>(ps.preedit.size());
      ps.highlightedIndex = s.highlighted;
      ps.page = s.page;
      const int total = static_cast<int>(s.assembled.size());
      ps.totalPages = (total + pageSize - 1) / pageSize;
      ps.hasPrevPage = s.page > 0;
      ps.hasNextPage = (s.page + 1) * pageSize < total;
      ps.asciiMode = asciiMode;
      ps.traditional = traditional;
      const bool showWubiComment =
          isWubi && (zg::startsWith(input, "z") ||
                     zg::isWubiPinyinSchema(currentSchema) ||
                     settings_.wubiCodeHint);
      const bool showComments = isWubi ? showWubiComment : settings_.showPinyin;
      ps.showPinyin = showComments;

      const int begin = s.page * pageSize;
      const int end = std::min(total, begin + pageSize);
      for (int i = begin; i < end; ++i) {
        const auto& c = s.assembled[static_cast<size_t>(i)];
        PopupCandidateView pv;
        pv.text = c.text;
        pv.guessed = c.guessed;
        if (showComments && !c.guessed) {
          pv.comment = c.comment;
        }
        pv.rare = c.rare;
        ps.candidates.push_back(std::move(pv));
      }
      popup_->update(ps);
    } else {
      popup_->hide();
    }
    return;
  }

  if (!s.literals.empty()) {
    const std::string litDisplay = zg::insertLiterals(input, s.literals);
    const bool inlineMode = useInlinePreedit(s);
    s.assembled.clear();
    s.page = 0;
    s.highlighted = 0;
    s.fetchLimit = 0;
    s.spelledInput.clear();
    if (inlineMode) {
      outPreedit = litDisplay;
      outShowPopup = false;
      popup_->hide();
    } else {
      outPreedit.clear();
      outShowPopup = true;
      if (!s.uiLess && s.focused) {
        PopupState ps;
        ps.visible = true;
        ps.externalPresent = s.clientPopup;
        ps.sessionId = s.sessionId;
        ps.caretRect = s.caretRect;
        ps.preedit = litDisplay;
        ps.preeditCaretBytes = static_cast<uint32_t>(litDisplay.size());
        ps.asciiMode = asciiMode;
        ps.traditional = traditional;
        ps.showPinyin = settings_.showPinyin;
        popup_->update(ps);
      } else {
        popup_->hide();
      }
    }
    return;
  }

  s.assembled.clear();
  s.page = 0;
  s.highlighted = 0;
  s.fetchLimit = 0;
  s.spelledInput.clear();
  s.literals.clear();
  clearPicked(s);
  s.pickedQuickPhrases.clear();
  outPreedit.clear();
  outShowPopup = false;
  popup_->hide();
}

std::string ServerEngine::flushCommit(SessionState& s, bool countInStats) {
  auto& rime = zg::RimeEngine::instance();
  const std::string code = s.spelledInput;
  const std::string committed = rime.commit(s.rimeSession);
  if (committed.empty()) {
    return {};
  }
  const std::string out =
      zg::splitByLiterals(committed, code, s.literals, doublePinyinSchema_, wubiSchema_);
  if (!countInStats) {
    recordCommitForSession(&s, committed, /*asWord=*/false, /*countInStats=*/false);
  } else if (!s.pickedQuickPhrases.empty()) {
    const std::string statsText =
        zg::stripQuickPhraseParts(committed, s.pickedQuickPhrases);
    recordCommitForSession(&s, committed, /*asWord=*/false, /*countInStats=*/false);
    if (!statsText.empty()) {
      recordStatsCommitForSession(&s, statsText, /*asWord=*/true);
    }
  } else {
    recordCommitForSession(&s, committed, /*asWord=*/true, /*countInStats=*/true);
  }
  s.pickedQuickPhrases.clear();
  const std::string litText = zg::literalsText(s.literals);
  if (!litText.empty()) {
    recordCommitForSession(&s, litText, /*asWord=*/false, /*countInStats=*/true);
  }
  s.literals.clear();
  return out;
}

void ServerEngine::blockWord(const std::string& word) {
  if (word.empty()) {
    return;
  }
  if (zg::AppWords::instance().removeWord(word)) {
    zg::AppWords::instance().flush(/*force=*/true);
  }
  if (zg::ContextualRegret::instance().removeWord(word)) {
    zg::ContextualRegret::instance().flush(/*force=*/true);
  }
  if (std::find(settings_.blockedWords.begin(), settings_.blockedWords.end(), word) ==
      settings_.blockedWords.end()) {
    settings_.blockedWords.push_back(word);
    configWatcher_.saveKeysPreservingExtras(
        {{"blocked_words", joinBlockedWordsCsv(settings_.blockedWords)}}, settings_);
  }
}

void ServerEngine::reviveBlocked(const std::string& text) {
  if (settings_.blockedWords.empty() || text.empty()) {
    return;
  }
  const std::string target = zg::HanVariant::instance().toSimplified(text);
  if (!isDeletableWord(target)) {
    return;
  }
  auto it = std::find(settings_.blockedWords.begin(), settings_.blockedWords.end(), target);
  if (it != settings_.blockedWords.end()) {
    settings_.blockedWords.erase(it);
    configWatcher_.saveKeysPreservingExtras(
        {{"blocked_words", joinBlockedWordsCsv(settings_.blockedWords)}}, settings_);
  }
}

bool ServerEngine::deleteCandidateSlot(SessionState& s, int localIndex) {
  if (s.rimeSession == 0) {
    return false;
  }
  auto& rime = zg::RimeEngine::instance();
  if ((s.englishWord.empty() && rime.input(s.rimeSession).empty()) ||
      s.assembled.empty()) {
    return false;
  }
  const int pageSize = std::max(1, settings_.pageSize);
  if (localIndex < 0 || localIndex >= pageSize) {
    return false;
  }
  const int slot = s.page * pageSize + localIndex;
  if (slot < 0 || slot >= static_cast<int>(s.assembled.size())) {
    return false;
  }
  const zg::Candidate cand = s.assembled[static_cast<size_t>(slot)];
  const CandidateDeleteKind kind = classifyCandidateForDelete(cand.text);
  if (!kind.actionable) {
    return false;
  }
  if (kind.isEnglishLearned) {
    zg::EnglishLearned::instance().remove(cand.text, /*persist=*/true);
  }
  if (kind.isUserWord) {
    if (kind.blockable) {
      blockWord(kind.target);
    }
    if (cand.index >= 0) {
      rime.deleteCandidate(s.rimeSession, cand.index);
    }
    zg::UserWords::instance().remove(kind.target, /*persist=*/true);
    if (cand.text != kind.target) {
      zg::UserWords::instance().remove(cand.text, /*persist=*/true);
    }
  } else if (kind.blockable) {
    blockWord(kind.target);
  }
  {
    bool appRemoved = zg::AppWords::instance().removeWord(kind.target);
    if (cand.text != kind.target) {
      appRemoved = zg::AppWords::instance().removeWord(cand.text) || appRemoved;
    }
    if (appRemoved) {
      zg::AppWords::instance().flush(/*force=*/true);
    }
    bool regretRemoved = zg::ContextualRegret::instance().removeWord(kind.target);
    if (cand.text != kind.target) {
      regretRemoved =
          zg::ContextualRegret::instance().removeWord(cand.text) || regretRemoved;
    }
    if (regretRemoved) {
      zg::ContextualRegret::instance().flush(/*force=*/true);
    }
  }
  s.fetchLimit = 0;
  return true;
}

std::string ServerEngine::commitFirstCandidate(SessionState& s) {
  const int pageSize = std::max(1, settings_.pageSize);
  const std::string editorBeforeCommit = s.editorContextBefore;
  const std::string editorAfterCommit = s.editorContextAfter;
  const bool privateField =
      zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags));
  if (!s.englishWord.empty()) {
    const int slot = s.assembled.empty()
                         ? 0
                         : std::clamp(s.page * pageSize + s.highlighted, 0,
                                      static_cast<int>(s.assembled.size()) - 1);
    const bool isQp = !s.assembled.empty() &&
                      s.assembled[static_cast<size_t>(slot)].source ==
                          zg::CandidateSource::QuickPhrase;
    const std::string out =
        !s.assembled.empty()
            ? s.assembled[static_cast<size_t>(slot)].effectiveCommitText()
            : s.englishWord;
    recordCommitForSession(&s, out, /*asWord=*/!isQp, /*countInStats=*/!isQp);
    if (!privateField && !isQp && zg::EnglishLearned::isPureEnglish(out)) {
      zg::EnglishLearned::instance().learn(out);
    }
    const std::string finalOut =
        applyPanguAutoSpace(s, editorBeforeCommit, out, editorAfterCommit);
    setEditorContextAfterFinalCommit(s, editorBeforeCommit, finalOut);
    s.demote.onNonTopCommit();
    s.directEnglish.reset();
    s.smartPunct.onTextCommitted(finalOut);
    s.englishWord.clear();
    s.assembled.clear();
    s.page = 0;
    s.highlighted = 0;
    s.fetchLimit = 0;
    s.spelledInput.clear();
    s.literals.clear();
    clearPicked(s);
    s.pickedQuickPhrases.clear();
    popup_->hide();
    return finalOut;
  }
  auto& rime = zg::RimeEngine::instance();
  if (s.assembled.empty()) {
    return {};
  }
  const int slot = std::clamp(s.page * pageSize + s.highlighted, 0,
                              static_cast<int>(s.assembled.size()) - 1);
  const std::string topBeforeCommit = s.assembled.front().text;
  const bool topCoveredWhole = s.assembled.front().coversWholeInput;
  const std::string commitCtx = buildPrecedingContext(&s);
  const zg::Candidate first = s.assembled[static_cast<size_t>(slot)];
  s.spelledInput = rime.input(s.rimeSession);
  const std::string currentSchema = rime.currentSchema(s.rimeSession);
  const bool isWubi = zg::isWubiSchema(currentSchema);
  const std::set<std::string> fuzzyIds =
      settings_.fuzzyEnabled ? settings_.fuzzyRules : std::set<std::string>{};
  const auto& hv = zg::HanVariant::instance();
  const std::string learnFirst = hv.toSimplified(first.text);
  const std::string activeCode =
      zg::appendedCode(rime.snapshot(s.rimeSession, 0).preedit, s.spelledInput);
  const bool isQuickPhrase =
      isQuickPhraseSelection(first, activeCode, currentSchema);
  std::string selectedPinyin;
  if (!isWubi) {
    selectedPinyin = pinyinOfComment(first.comment);
    if (selectedPinyin.empty() && isHanWord(learnFirst)) {
      selectedPinyin = zg::UserWords::instance().pinyinFor(
          learnFirst, activeCode, currentSchema, fuzzyIds);
    }
  }
  bool splitWord = false;
  const std::string trailing =
      tailLiteralsOf(s.spelledInput, s.literals, &splitWord);
  std::string out;
  bool consumedAll = false;
  if (first.index >= 0) {
    rime.selectCandidate(s.rimeSession, first.index);
    out = flushCommit(s, /*countInStats=*/!isQuickPhrase);
    consumedAll = (s.rimeSession != 0 && rime.input(s.rimeSession).empty());
    if (s.rimeSession != 0 && !consumedAll) {
      if (isQuickPhrase) {
        s.pickedQuickPhrases.push_back(first.text);
      }
      rime.commitComposition(s.rimeSession);
      out += flushCommit(s, /*countInStats=*/true);
      if (!rime.input(s.rimeSession).empty()) {
        rime.clearComposition(s.rimeSession);
      }
    }
  } else {
    consumedAll = true;
    const std::string& commitStr = first.effectiveCommitText();
    out = injectedText(s.rimeSession, commitStr, s.literals);
    recordCommitForSession(&s, commitStr, /*asWord=*/!isQuickPhrase,
                           /*countInStats=*/!isQuickPhrase);
    const std::string litText = zg::literalsText(s.literals);
    if (!litText.empty()) {
      recordCommitForSession(&s, litText, /*asWord=*/false, /*countInStats=*/true);
    }
    s.pickedQuickPhrases.clear();
    s.literals.clear();
    rime.clearComposition(s.rimeSession);
  }
  const bool hadPicked = !s.pickedText.empty();
  if (!privateField && !isQuickPhrase) {
    reviveBlocked(s.pickedText + first.text);
  }
  if (!privateField && !isWubi && !isQuickPhrase && consumedAll && !first.guessed && !splitWord) {
    if (hadPicked) {
      if (!selectedPinyin.empty()) {
        std::string composed = hv.toSimplified(s.pickedText + first.text);
        std::string composedPinyin = s.pickedPinyin;
        if (!composedPinyin.empty()) {
          composedPinyin.push_back(' ');
        }
        composedPinyin += selectedPinyin;
        zg::UserWords::instance().learnPinyin(composed, composedPinyin, false, true);
      }
      if (isHanWord(learnFirst) && !selectedPinyin.empty()) {
        zg::UserWords::instance().learnPinyin(learnFirst, selectedPinyin, slot == 0, true);
      }
    } else if (isHanWord(learnFirst) && !selectedPinyin.empty()) {
      if (!zg::UserWords::instance().learnPinyin(learnFirst, selectedPinyin, slot == 0, true)) {
        zg::UserWords::instance().learn(learnFirst, s.spelledInput, currentSchema, slot == 0);
      }
    } else {
      zg::UserWords::instance().learn(learnFirst, s.spelledInput, currentSchema, slot == 0);
    }
  }
  if (!privateField && !isQuickPhrase && !zg::isPureWubiSchema(currentSchema) && !splitWord && !hadPicked &&
      zg::EnglishLearned::isPureEnglish(first.text)) {
    zg::EnglishLearned::instance().learn(first.text);
  }
  if (!privateField && !isWubi && !isQuickPhrase && consumedAll && !splitWord && !first.text.empty()) {
    if (const auto replaceEvent =
            s.demote.consumeReplaceEvent(first.text, s.spelledInput, commitCtx);
        replaceEvent.has_value()) {
      zg::ContextualRegret::instance().recordBackspaceReplace(
          replaceEvent->context, replaceEvent->code, replaceEvent->wrongWord,
          replaceEvent->rightWord);
      zg::ContextualRegret::instance().flush(/*force=*/false);
    } else if (slot > 0 && !hadPicked && first.coversWholeInput &&
               topCoveredWhole &&
               zg::isCompleteCode(s.spelledInput, doublePinyinSchema_) &&
               !topBeforeCommit.empty() && topBeforeCommit != first.text) {
      zg::ContextualRegret::instance().recordSkipTop1(
          commitCtx, s.spelledInput, topBeforeCommit, first.text);
      zg::ContextualRegret::instance().flush(/*force=*/false);
    } else {
      zg::ContextualRegret::instance().recordIntentionalPick(
          commitCtx, s.spelledInput, first.text);
    }
    if (!s.appId.empty()) {
      zg::AppWords::instance().record(
          s.appId, first.text,
          (first.coversWholeInput &&
           zg::isCompleteCode(s.spelledInput, doublePinyinSchema_))
              ? s.spelledInput
              : std::string());
      zg::AppWords::instance().flush(/*force=*/false);
    }
  }
  s.directEnglish.reset();
  if (!isQuickPhrase && slot == 0 && !splitWord && !first.text.empty()) {
    s.demote.onTopCommitWithMeta(first.text, s.spelledInput, commitCtx, trailing);
  } else {
    s.demote.onNonTopCommit();
  }
  const std::string finalOut =
      applyPanguAutoSpace(s, editorBeforeCommit, out, editorAfterCommit);
  setEditorContextAfterFinalCommit(s, editorBeforeCommit, finalOut);
  s.smartPunct.onTextCommitted(finalOut);
  s.assembled.clear();
  s.page = 0;
  s.highlighted = 0;
  s.fetchLimit = 0;
  s.spelledInput.clear();
  s.literals.clear();
  clearPicked(s);
  s.pickedQuickPhrases.clear();
  popup_->hide();
  return finalOut;
}

bool ServerEngine::selectSlot(SessionState& s, int slot, std::string& outCommitted) {
  outCommitted.clear();
  if (slot < 0 || slot >= static_cast<int>(s.assembled.size())) {
    return false;
  }
  const std::string editorBeforeCommit = s.editorContextBefore;
  const std::string editorAfterCommit = s.editorContextAfter;
  const bool privateField =
      zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags));
  if (!s.englishWord.empty()) {
    const auto& chosen = s.assembled[static_cast<size_t>(slot)];
    const bool isQp = chosen.source == zg::CandidateSource::QuickPhrase;
    const std::string rawWord = chosen.effectiveCommitText();
    recordCommitForSession(&s, rawWord, /*asWord=*/!isQp, /*countInStats=*/!isQp);
    if (!privateField && !isQp && zg::EnglishLearned::isPureEnglish(rawWord)) {
      zg::EnglishLearned::instance().learn(rawWord);
    }
    outCommitted =
        applyPanguAutoSpace(s, editorBeforeCommit, rawWord, editorAfterCommit);
    setEditorContextAfterFinalCommit(s, editorBeforeCommit, outCommitted);
    s.demote.onNonTopCommit();
    s.directEnglish.reset();
    s.smartPunct.onTextCommitted(outCommitted);
    s.englishWord.clear();
    s.assembled.clear();
    s.page = 0;
    s.highlighted = 0;
    s.fetchLimit = 0;
    s.spelledInput.clear();
    s.literals.clear();
    clearPicked(s);
    s.pickedQuickPhrases.clear();
    popup_->hide();
    return true;
  }
  auto& rime = zg::RimeEngine::instance();
  const std::string topBeforeSlot = s.assembled.front().text;
  const bool topCoveredWhole = s.assembled.front().coversWholeInput;
  const std::string slotCtx = buildPrecedingContext(&s);
  const zg::Candidate candidate = s.assembled[static_cast<size_t>(slot)];
  cancelSessionGuess(s);
  const auto& hv = zg::HanVariant::instance();
  const std::string learnCandidate = hv.toSimplified(candidate.text);
  s.spelledInput = rime.input(s.rimeSession);
  bool splitWord = false;
  const std::string trailing =
      tailLiteralsOf(s.spelledInput, s.literals, &splitWord);
  const std::string currentSchema = rime.currentSchema(s.rimeSession);
  const bool isWubi = zg::isWubiSchema(currentSchema);
  const std::string activeCode =
      zg::appendedCode(rime.snapshot(s.rimeSession, 0).preedit, s.spelledInput);
  const bool isQuickPhrase =
      isQuickPhraseSelection(candidate, activeCode, currentSchema);
  std::string selectedPinyin;
  if (!isWubi) {
    selectedPinyin = pinyinOfComment(candidate.comment);
    if (selectedPinyin.empty() && isHanWord(learnCandidate)) {
      const std::set<std::string> fuzzyIds =
          settings_.fuzzyEnabled ? settings_.fuzzyRules : std::set<std::string>{};
      selectedPinyin = zg::UserWords::instance().pinyinFor(
          learnCandidate, activeCode, currentSchema, fuzzyIds);
    }
  }

  if (candidate.index >= 0) {
    rime.selectCandidate(s.rimeSession, candidate.index);
    outCommitted = flushCommit(s, /*countInStats=*/!isQuickPhrase);
    if (isQuickPhrase && !rime.input(s.rimeSession).empty()) {
      s.pickedQuickPhrases.push_back(candidate.text);
    }
  } else {
    const std::string& commitStr = candidate.effectiveCommitText();
    outCommitted = injectedText(s.rimeSession, commitStr, s.literals);
    recordCommitForSession(&s, commitStr, /*asWord=*/!isQuickPhrase,
                           /*countInStats=*/!isQuickPhrase);
    const std::string litText = zg::literalsText(s.literals);
    if (!litText.empty()) {
      recordCommitForSession(&s, litText, /*asWord=*/false, /*countInStats=*/true);
    }
    s.pickedQuickPhrases.clear();
    s.literals.clear();
    rime.clearComposition(s.rimeSession);
  }

  if (rime.input(s.rimeSession).empty()) {
    const bool hadPicked = !s.pickedText.empty();
    if (!privateField && !isQuickPhrase) {
      reviveBlocked(s.pickedText + candidate.text);
    }
    if (!privateField && !isWubi && !isQuickPhrase && !candidate.guessed) {
      if (hadPicked) {
        if (!selectedPinyin.empty()) {
          std::string composed = hv.toSimplified(s.pickedText + candidate.text);
          std::string composedPinyin = s.pickedPinyin;
          if (!composedPinyin.empty()) {
            composedPinyin.push_back(' ');
          }
          composedPinyin += selectedPinyin;
          zg::UserWords::instance().learnPinyin(composed, composedPinyin, false, true);
        }
        if (isHanWord(learnCandidate) && !selectedPinyin.empty()) {
          zg::UserWords::instance().learnPinyin(learnCandidate, selectedPinyin, slot == 0, true);
        }
        clearPicked(s);
      } else if (isHanWord(learnCandidate) && !selectedPinyin.empty()) {
        if (!zg::UserWords::instance().learnPinyin(learnCandidate, selectedPinyin, slot == 0, true)) {
          zg::UserWords::instance().learn(learnCandidate, s.spelledInput, currentSchema, slot == 0);
        }
      } else {
        zg::UserWords::instance().learn(learnCandidate, s.spelledInput, currentSchema, slot == 0);
      }
    } else if (hadPicked) {
      clearPicked(s);
    }
    if (!privateField && !isQuickPhrase && !zg::isPureWubiSchema(currentSchema) && !splitWord && !hadPicked &&
        zg::EnglishLearned::isPureEnglish(candidate.text)) {
      zg::EnglishLearned::instance().learn(candidate.text);
    }
    if (!privateField && !isWubi && !isQuickPhrase && !splitWord && !candidate.text.empty()) {
      if (const auto replaceEvent =
              s.demote.consumeReplaceEvent(candidate.text, s.spelledInput, slotCtx);
          replaceEvent.has_value()) {
        zg::ContextualRegret::instance().recordBackspaceReplace(
            replaceEvent->context, replaceEvent->code, replaceEvent->wrongWord,
            replaceEvent->rightWord);
        zg::ContextualRegret::instance().flush(/*force=*/false);
      } else if (slot > 0 && !hadPicked && candidate.coversWholeInput &&
                 topCoveredWhole &&
                 zg::isCompleteCode(s.spelledInput, doublePinyinSchema_) &&
                 !topBeforeSlot.empty() && topBeforeSlot != candidate.text) {
        zg::ContextualRegret::instance().recordSkipTop1(
            slotCtx, s.spelledInput, topBeforeSlot, candidate.text);
        zg::ContextualRegret::instance().flush(/*force=*/false);
      } else {
        zg::ContextualRegret::instance().recordIntentionalPick(
            slotCtx, s.spelledInput, candidate.text);
      }
      if (!s.appId.empty()) {
        zg::AppWords::instance().record(
            s.appId, candidate.text,
            (candidate.coversWholeInput &&
             zg::isCompleteCode(s.spelledInput, doublePinyinSchema_))
                ? s.spelledInput
                : std::string());
        zg::AppWords::instance().flush(/*force=*/false);
      }
    }
    s.directEnglish.reset();
    if (!isQuickPhrase && slot == 0 && !splitWord && !candidate.text.empty()) {
      s.demote.onTopCommitWithMeta(candidate.text, s.spelledInput, slotCtx, trailing);
    } else {
      s.demote.onNonTopCommit();
    }
    s.assembled.clear();
    s.page = 0;
    s.highlighted = 0;
    s.fetchLimit = 0;
    s.spelledInput.clear();
    s.literals.clear();
    s.pickedQuickPhrases.clear();
    popup_->hide();
  } else {
    if (!isWubi && isHanWord(learnCandidate) && !selectedPinyin.empty()) {
      appendPicked(s, candidate.text, selectedPinyin);
      if (!privateField && zg::utf8Length(learnCandidate) == 1) {
        zg::UserWords::instance().learnPinyin(learnCandidate, selectedPinyin, slot == 0, true);
      }
    } else {
      clearPicked(s);
    }
    s.page = 0;
    s.highlighted = 0;
    s.fetchLimit = 0;
    bool showPopup = false;
    std::string preedit;
    updateSessionAndPopup(s, showPopup, preedit);
  }
  if (!outCommitted.empty()) {
    outCommitted = applyPanguAutoSpace(s, editorBeforeCommit, outCommitted,
                                       editorAfterCommit);
    setEditorContextAfterFinalCommit(s, editorBeforeCommit, outCommitted);
    s.smartPunct.onTextCommitted(outCommitted);
  }
  return true;
}

std::string ServerEngine::commitRaw(SessionState& s) {
  const std::string editorBeforeCommit = s.editorContextBefore;
  const std::string editorAfterCommit = s.editorContextAfter;
  const bool privateField =
      zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags));
  if (!s.englishWord.empty()) {
    const std::string out = s.englishWord;
    if (!privateField && zg::EnglishLearned::isPureEnglish(out)) {
      zg::EnglishLearned::instance().learn(out);
    }
    recordCommitForSession(&s, out, true);
    const std::string finalOut =
        applyPanguAutoSpace(s, editorBeforeCommit, out, editorAfterCommit);
    setEditorContextAfterFinalCommit(s, editorBeforeCommit, finalOut);
    s.demote.onNonTopCommit();
    s.directEnglish.reset();
    s.smartPunct.onTextCommitted(finalOut);
    s.englishWord.clear();
    s.literals.clear();
    s.assembled.clear();
    s.page = 0;
    s.highlighted = 0;
    s.fetchLimit = 0;
    s.spelledInput.clear();
    clearPicked(s);
    s.pickedQuickPhrases.clear();
    popup_->hide();
    return finalOut;
  }
  auto& rime = zg::RimeEngine::instance();
  const auto snapshot = rime.snapshot(s.rimeSession, 1);
  const bool hasSelected = snapshotHasSelected(snapshot.preedit);
  const std::string basis =
      (hasSelected && !snapshot.preedit.empty()) ? snapshot.preedit : rime.input(s.rimeSession);
  std::string cleaned;
  for (char ch : basis) {
    if (ch != '\'' && ch != ' ') {
      cleaned.push_back(ch);
    }
  }
  std::string out = flushCommit(s);
  rime.clearComposition(s.rimeSession);
  const std::string rawOut = zg::insertLiterals(cleaned, s.literals);
  if (!privateField && !hasSelected && s.pickedText.empty()) {
    const std::string learned = s.directEnglish.consumeWithRaw(rawOut);
    if (!learned.empty()) {
      zg::EnglishLearned::instance().learn(learned);
    }
  } else {
    s.directEnglish.reset();
  }
  out += rawOut;
  recordCommitForSession(&s, rawOut, false);
  const std::string finalOut =
      applyPanguAutoSpace(s, editorBeforeCommit, out, editorAfterCommit);
  setEditorContextAfterFinalCommit(s, editorBeforeCommit, finalOut);
  s.demote.onNonTopCommit();
  s.smartPunct.onTextCommitted(finalOut);
  s.literals.clear();
  s.assembled.clear();
  s.page = 0;
  s.highlighted = 0;
  s.fetchLimit = 0;
  s.spelledInput.clear();
  clearPicked(s);
  s.pickedQuickPhrases.clear();
  popup_->hide();
  return finalOut;
}

std::string ServerEngine::commitComposing(SessionState& s) {
  if (!s.englishWord.empty()) {
    return commitRaw(s);
  }
  const std::string editorBeforeCommit = s.editorContextBefore;
  const std::string editorAfterCommit = s.editorContextAfter;
  auto& rime = zg::RimeEngine::instance();
  const std::string input = (s.rimeSession != 0) ? rime.input(s.rimeSession) : std::string();
  const auto snapshot = (s.rimeSession != 0) ? rime.snapshot(s.rimeSession, 1) : zg::RimeSnapshot{};
  const std::string display = composingDisplay(s, snapshot.preedit, input);
  std::string out = (s.rimeSession != 0) ? flushCommit(s) : std::string();
  if (s.rimeSession != 0) {
    rime.clearComposition(s.rimeSession);
  }
  out += display;
  recordCommitForSession(&s, display, false);
  const std::string finalOut =
      applyPanguAutoSpace(s, editorBeforeCommit, out, editorAfterCommit);
  setEditorContextAfterFinalCommit(s, editorBeforeCommit, finalOut);
  s.demote.onNonTopCommit();
  s.smartPunct.onTextCommitted(finalOut);
  s.literals.clear();
  s.assembled.clear();
  s.page = 0;
  s.highlighted = 0;
  s.fetchLimit = 0;
  s.spelledInput.clear();
  clearPicked(s);
  s.pickedQuickPhrases.clear();
  popup_->hide();
  return finalOut;
}

std::string ServerEngine::commitPreview(SessionState& s) {
  if (!s.assembled.empty()) {
    return commitFirstCandidate(s);
  }
  if (s.rimeSession != 0) {
    auto& rime = zg::RimeEngine::instance();
    const std::string input = rime.input(s.rimeSession);
    if (!input.empty()) {
      const auto snapshot = rime.snapshot(s.rimeSession, 1);
      if (!snapshot.commitPreview.empty()) {
        const std::string editorBeforeCommit = s.editorContextBefore;
        const std::string editorAfterCommit = s.editorContextAfter;
        s.spelledInput = input;
        if (rime.commitComposition(s.rimeSession)) {
          std::string out = flushCommit(s);
          if (rime.input(s.rimeSession).empty()) {
            const std::string finalOut =
                applyPanguAutoSpace(s, editorBeforeCommit, out, editorAfterCommit);
            setEditorContextAfterFinalCommit(s, editorBeforeCommit, finalOut);
            s.smartPunct.onTextCommitted(finalOut);
            s.assembled.clear();
            s.page = 0;
            s.highlighted = 0;
            s.fetchLimit = 0;
            s.spelledInput.clear();
            s.literals.clear();
            clearPicked(s);
            s.pickedQuickPhrases.clear();
            popup_->hide();
            return finalOut;
          }
        }
      }
    }
  }
  return commitRaw(s);
}

void ServerEngine::clearCompositionState(SessionState& s) {
  cancelSessionGuess(s);
  if (s.rimeSession != 0) {
    auto& rime = zg::RimeEngine::instance();
    rime.commit(s.rimeSession);
    rime.clearComposition(s.rimeSession);
  }
  s.demote.clearPending();
  s.directEnglish.reset();
  s.englishWord.clear();
  s.literals.clear();
  s.spelledInput.clear();
  s.assembled.clear();
  s.page = 0;
  s.highlighted = 0;
  s.fetchLimit = 0;
  s.tapModVk = 0;
  clearPicked(s);
  s.pickedQuickPhrases.clear();
}

void ServerEngine::handlePunctuation(SessionState& s, const TranslatedKey& tk,
                                     const zg::ipc::WireKeyEvent& ev,
                                     std::string& outCommit, int32_t& outCursorBackSteps) {
  auto& rime = zg::RimeEngine::instance();
  const bool asciiMode = rime.getOption(s.rimeSession, "ascii_mode");
  const bool composing =
      !s.englishWord.empty() || !rime.input(s.rimeSession).empty();
  bool committedFirst = false;
  std::string justCommitted;
  if (composing || !s.literals.empty()) {
    if (!s.assembled.empty()) {
      justCommitted = commitFirstCandidate(s);
      committedFirst = true;
    } else {
      justCommitted = commitRaw(s);
    }
    outCommit += justCommitted;
  } else {
    if (zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s.inputScopeFlags))) {
      s.directEnglish.reset();
    } else {
      const std::string flushed = s.directEnglish.onKeySym(tk.sym);
      if (!flushed.empty()) {
        zg::EnglishLearned::instance().learn(flushed);
      }
    }
  }
  const std::string symbol(1, static_cast<char>(tk.sym));
  if (!asciiMode && settings_.chinesePunct && ev.hasSelection == 0) {
    const std::string jumpTarget =
        (tk.sym == '"')
            ? "\xE2\x80\x9D"
            : (tk.sym == '\'' ? "\xE2\x80\x99" : zg::convertPunctuation(symbol, true));
    if (zg::isClosingPunct(jumpTarget) && zg::startsWith(ev.surroundingAfterUTF8, jumpTarget)) {
      s.smartPunct.onPunctuationCommitted(jumpTarget);
      if (committedFirst) {
        s.demote.appendTrailing(jumpTarget);
      } else {
        s.demote.onNonTopCommit();
      }
      outCursorBackSteps = -1;  // Advance caret forward past matching closing punct
      return;
    }
  }
  // If either surroundingBefore or surroundingAfter is non-empty, the host provided
  // authoritative surrounding text; otherwise fall back to tracked last committed/passed char.
  const bool surroundingValid =
      !ev.surroundingBeforeUTF8.empty() || !ev.surroundingAfterUTF8.empty();
  const bool suppressQuoteHalf =
      (tk.sym == '\'' && !settings_.autoPair && s.closeSingleQuote);
  const auto punctScene =
      zg::AppSceneClassifier::classify(s.appId, toCoreScopeFlags(s.inputScopeFlags));
  const bool keepHalf =
      !asciiMode && settings_.chinesePunct && !suppressQuoteHalf &&
      s.smartPunct.shouldKeepHalfWithScene(tk.sym, justCommitted, surroundingValid,
                                           ev.surroundingBeforeUTF8, punctScene);
  if (!asciiMode && !keepHalf && settings_.chinesePunct && ev.hasSelection == 0) {
    if (tk.sym == '.' && outCommit.empty() &&
        (ev.surroundingBeforeUTF8.ends_with("\xE3\x80\x82\xE3\x80\x82") ||
         ev.surroundingBeforeUTF8.ends_with(".\xE3\x80\x82") ||
         ev.surroundingBeforeUTF8.ends_with(".."))) {
      const std::string ellipsis = zg::convertPunctuation("...", true);
      outCommit += ellipsis;
      s.smartPunct.onPunctuationCommitted(ellipsis);
      recordCommit("\xE2\x80\xA6", false);
      s.demote.onNonTopCommit();
      return;
    }
  }
  zg::PunctuationResult output = zg::punctuationOutput(
      symbol, asciiMode || keepHalf, settings_.chinesePunct, settings_.autoPair);
  if (!asciiMode && !keepHalf && settings_.chinesePunct && !settings_.autoPair) {
    if (tk.sym == '"') {
      output.text = s.closeDoubleQuote ? "\xE2\x80\x9D" : "\xE2\x80\x9C";
      s.closeDoubleQuote = !s.closeDoubleQuote;
    } else if (tk.sym == '\'') {
      output.text = s.closeSingleQuote ? "\xE2\x80\x99" : "\xE2\x80\x98";
      s.closeSingleQuote = !s.closeSingleQuote;
    }
  }
  if (settings_.fullShape && !keepHalf) {
    output.text = zg::toFullWidth(output.text);
  }
  outCommit += output.text;
  s.smartPunct.onPunctuationCommitted(output.text);
  recordCommit(output.text, false);
  if (committedFirst) {
    s.demote.appendTrailing(output.text);
  } else {
    s.demote.onNonTopCommit();
  }
  if (output.cursorInside) {
    outCursorBackSteps = utf16UnitsAfterCodepoints(output.text, output.cursor);
  }
}

void ServerEngine::recordKey(const std::string& label, zg::StatsKeyKind kind) {
  if (!settings_.typingTodayEnabled && !settings_.typingAnalysisEnabled) {
    return;
  }
  statsSession_.key(label, steadyNowMs(), kind, settings_.typingTodayEnabled,
                    settings_.typingAnalysisEnabled);
}

void ServerEngine::recordKeySym(uint32_t sym) {
  if (const SessionState* active = sessions_.find(activeSessionId_);
      active != nullptr &&
      zg::AppSceneClassifier::isPrivateScope(
          toCoreScopeFlags(active->inputScopeFlags))) {
    return;
  }
  if (sym == kSymBackSpace) {
    recordKey("⌫", zg::StatsKeyKind::Delete);
  } else if (sym == ' ') {
    recordKey("空格", zg::StatsKeyKind::Other);
  } else if (sym == kSymReturn) {
    recordKey("回车", zg::StatsKeyKind::Other);
  } else if ((sym >= 'a' && sym <= 'z') || (sym >= 'A' && sym <= 'Z')) {
    const char ch = (sym >= 'a' && sym <= 'z')
                        ? static_cast<char>(sym - 'a' + 'A')
                        : static_cast<char>(sym);
    recordKey(std::string(1, ch), zg::StatsKeyKind::Letter);
  } else if (sym >= '0' && sym <= '9') {
    recordKey(std::string(1, static_cast<char>(sym)), zg::StatsKeyKind::Other);
  } else if (sym == ',' || sym == '.') {
    recordKey(std::string(1, static_cast<char>(sym)), zg::StatsKeyKind::Other);
  }
}

void ServerEngine::recordCommit(const std::string& text, bool asWord,
                                bool countInStats) {
  recordCommitForSession(sessions_.find(activeSessionId_), text, asWord,
                         countInStats);
}

void ServerEngine::recordCommitForSession(SessionState* session,
                                          const std::string& text,
                                          bool asWord,
                                          bool countInStats) {
  if (text.empty()) {
    return;
  }
  if (session != nullptr) {
    if (zg::AppSceneClassifier::isPrivateScope(
            toCoreScopeFlags(session->inputScopeFlags))) {
      return;
    }
    updateEditorContextAfterCommit(*session, text);
  }
  // 静默推测：后台静默记录纯汉字/中英词对与跨句主题缓存，不弹额外预测窗
  zg::WordPairs::instance().onCommittedText(text);
  zg::WordPairs::instance().flush(/*force=*/false);
  zg::SessionTopicCache::instance().recordCommitted(text);
  recordEmailDomainIfPresent(text);
  if (asWord && zg::hanCount(text) > 0 &&
      zg::OnnxSentenceGuessRunner::isBundledRerankerLoaded()) {
    const std::string warmCtx = buildPrecedingContext(session);
    if (zg::hanCount(warmCtx) >= 2) {
      zg::OnnxSentenceGuessRunner::warmRerankerContext(warmCtx);
    }
  }
  auto& rime = zg::RimeEngine::instance();
  if (rime.externalGrammarActive()) {
    ++commitsSinceGrammarTrim_;
    if (commitsSinceGrammarTrim_ >= kGrammarTrimEveryCommits) {
      commitsSinceGrammarTrim_ = 0;
      rime.trimGrammarMemory(/*evictCache=*/false, kGrammarSoftCapMb);
    }
  }
  if (!countInStats) {
    return;
  }
  recordStatsCommitForSession(session, text, asWord);
}

void ServerEngine::recordStatsCommitForSession(SessionState* session,
                                               const std::string& text,
                                               bool asWord) {
  if (text.empty()) {
    return;
  }
  if (session != nullptr &&
      zg::AppSceneClassifier::isPrivateScope(
          toCoreScopeFlags(session->inputScopeFlags))) {
    return;
  }
  const bool trackWord = asWord && settings_.typingWordsEnabled;
  if (!trackWord && !settings_.typingTodayEnabled) {
    return;
  }
  statsSession_.commit(text, steadyNowMs(), trackWord, settings_.typingTodayEnabled);
  // Persisted lazily in onIdleTick() (after 1s idle) and immediately on focus-loss /
  // reset / end-session / disconnect / shutdown, keeping the typing hot path disk-free.
}

void ServerEngine::flushStats() {
  zg::WordPairs::instance().flush(/*force=*/true);
  zg::ContextualRegret::instance().flush(/*force=*/true);
  zg::AppModeMemory::instance().flush(/*force=*/true);
  zg::AppWords::instance().flush(/*force=*/true);
  zg::EmailDomainMemory::instance().flush(/*force=*/true);
  if (!statsSession_.hasPending()) {
    return;
  }
  // Pick up any recent device_name change from settings.conf before writing stats so
  // keystrokes typed into the rename box never flush back under the old device name.
  maybeReloadSettings(false);
  const zg::TypingStatsRepository repo(zg::typingStatsDir());
  const std::string deviceName = zg::effectiveDeviceName(settings_);
  const std::string deviceId = zg::persistentDeviceId();
  for (const auto& batch : statsSession_.drain()) {
    repo.merge(batch, deviceName, deviceId);
  }
}

bool ServerEngine::composingAnywhere() const {
  if (deployRunning_.load()) {
    return false;
  }
  bool composing = false;
  const auto& rime = zg::RimeEngine::instance();
  sessions_.forEachConst([&](const SessionState& s) {
    if (s.rimeSession != 0 && (!rime.input(s.rimeSession).empty() || !s.literals.empty())) {
      composing = true;
    }
  });
  return composing;
}

bool ServerEngine::isSessionComposing(uint64_t sessionId) const {
  const SessionState* s = sessions_.find(sessionId);
  if (s == nullptr) {
    return false;
  }
  if (!s->englishWord.empty() || !s->literals.empty()) {
    return true;
  }
  return s->rimeSession != 0 && !zg::RimeEngine::instance().input(s->rimeSession).empty();
}

void ServerEngine::triggerManualDeploy() {
  maybeReloadSettings(true);
  if (!deployRunning_.load() && !deployWanted_) {
    requestDeploy(false);
  }
}

void ServerEngine::requestDeploy(bool fullCheck, bool resetRuntime) {
  deployWanted_ = true;
  if (fullCheck) {
    deployFullCheck_ = true;
  }
  if (resetRuntime) {
    deployResetRuntime_ = true;
  }
}

void ServerEngine::warmRimeSession(int64_t session) {
  if (session == 0) {
    return;
  }
  auto& rime = zg::RimeEngine::instance();
  rime.clearComposition(session);
  rime.processKey(session, 'a', 0);
  (void)rime.snapshot(session, 10);
  rime.clearComposition(session);
  rime.processKey(session, 'n', 0);
  rime.processKey(session, 'i', 0);
  (void)rime.snapshot(session, 10);
  (void)rime.commit(session);
  rime.clearComposition(session);
}

void ServerEngine::adoptWarmedProbeSession() {
  if (deployRunning_.load()) {
    return;
  }
  joinDeployThread();
  const int64_t warmed = warmedProbeSession_.exchange(0);
  if (warmed == 0) {
    return;
  }
  auto& rime = zg::RimeEngine::instance();
  if (probeSession_ == 0 && rime.currentSchema(warmed) == settings_.schema) {
    probeSession_ = warmed;
    probeDeployGen_ = deployGeneration_.load();
    probeTraditional_ = warmedProbeTrad_.load();
    probeCache_.clear();
    syncProbeSession(settings_.traditional);
    rime.setOption(probeSession_, "emoji", settings_.emoji);
  } else {
    rime.destroySession(warmed);
  }
}

bool ServerEngine::deploySyncNow(bool fullCheck, bool resetRuntime) {
  joinDeployThread();
  const int64_t stray = warmedProbeSession_.exchange(0);
  if (stray != 0) {
    zg::RimeEngine::instance().destroySession(stray);
  }
  destroyClientSessionsForDeploy();
  destroyProbeSession();
  auto& rime = zg::RimeEngine::instance();
  bool ok = true;
  if (resetRuntime) {
    rime.finalize();
    ok = rime.initialize(zg::sharedDir(), zg::userDir());
  }
  if (ok) {
    ok = rime.deploy(fullCheck);
  }
  deployGeneration_.fetch_add(1);
  probeDeployGen_ = deployGeneration_.load();
  ensureProbeSession(settings_.traditional);
  warmRimeSession(probeSession_);
  zg::QuickPhraseLookup::instance().reset();
  lastTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
  return ok;
}

void ServerEngine::joinDeployThread() {
  if (deployThread_.joinable()) {
    deployThread_.join();
  }
}

void ServerEngine::launchBackgroundDeploy(bool fullCheck, bool resetRuntime) {
  joinDeployThread();
  const int64_t stray = warmedProbeSession_.exchange(0);
  if (stray != 0) {
    zg::RimeEngine::instance().destroySession(stray);
  }
  destroyClientSessionsForDeploy();
  destroyProbeSession();
  const std::string sDir = zg::sharedDir();
  const std::string uDir = zg::userDir();
  const std::string targetSchema = settings_.schema;
  const bool targetTrad = settings_.traditional;
  const bool targetEmoji = settings_.emoji;
  deployRunning_.store(true);
  deployThread_ = std::thread(
      [this, fullCheck, resetRuntime, sDir, uDir, targetSchema, targetTrad, targetEmoji]() {
        auto& rime = zg::RimeEngine::instance();
        bool ok = true;
        if (resetRuntime) {
          // 释放旧 .gram 的 FileMapping 与文件句柄，避免 Windows 删除模型时报错 32 (sharing violation)
          rime.finalize();
          ok = rime.initialize(sDir, uDir);
        }
        if (ok) {
          rime.deploy(fullCheck);
        }
        // Rebuild and warm a live Rime session right inside the background thread so
        // librime keeps its Engine/stabledb/opencc hot in memory (zero 400ms stall on next key).
        int64_t warmed = ok ? rime.createSession() : 0;
        if (warmed != 0) {
          const std::string cur = rime.currentSchema(warmed);
          if (cur != targetSchema) {
            if (!rime.selectSchema(warmed, targetSchema) && cur != "zheguang_pinyin") {
              rime.selectSchema(warmed, "zheguang_pinyin");
            }
          }
          rime.setOption(warmed, "ascii_mode", false);
          rime.setOption(warmed, "traditional", targetTrad);
          rime.setOption(warmed, "emoji", targetEmoji);
          warmRimeSession(warmed);
        }
        warmedProbeTrad_.store(targetTrad);
        const int64_t prev = warmedProbeSession_.exchange(warmed);
        if (prev != 0) {
          rime.destroySession(prev);
        }
        deployGeneration_.fetch_add(1);
        deployRunning_.store(false);
      });
}

void ServerEngine::onIdleTick() {
  if (!initialized_) {
    return;
  }
  onVoiceTick();
  onGuessReady();
  if (!deployRunning_.load() &&
      (deployThread_.joinable() || warmedProbeSession_.load() != 0)) {
    adoptWarmedProbeSession();
    zg::UserWords::instance().prepareIndex(settings_.schema);
    zg::QuickPhraseLookup::instance().reset();
    lastTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
  }
  const int64_t now = zg::monotonicMs();
  const bool composing = composingAnywhere();
  maybeReloadSettings(false);

  if (!composing &&
      (statsSession_.hasPending() || zg::WordPairs::instance().hasPendingFlush()) &&
      (lastActivityMs_ == 0 || now - lastActivityMs_ >= kStatsFlushIdleMs)) {
    flushStats();
  }

  if (!deployRunning_.load() && !composing &&
      (lastTableCheckMs_ == 0 || now - lastTableCheckMs_ >= kTableCheckIntervalMs)) {
    lastTableCheckMs_ = now;
    const int64_t tables = zg::newestChangeMs(zg::rimeTablePaths());
    if (tables != lastTablesMs_) {
      lastTablesMs_ = tables;
      requestDeploy(false);
    }
  }

  bool syncWantsDeploy = false;
  syncBridge_->onTick(composing, syncWantsDeploy);
  if (syncWantsDeploy) {
    requestDeploy(false);
  }

  if (deployWanted_ && !deployRunning_.load() && !composing &&
      (deployResetRuntime_ || lastActivityMs_ == 0 || now - lastActivityMs_ >= kDeployIdleMs)) {
    const bool fullCheck = deployFullCheck_;
    const bool resetRuntime = deployResetRuntime_;
    deployWanted_ = false;
    deployFullCheck_ = false;
    deployResetRuntime_ = false;
    launchBackgroundDeploy(fullCheck, resetRuntime);
  }

  // 语音模型常驻模式：服务启动完成 1.5 s 后在后台静默预热本地 ASR 模型（不开麦克风），
  // 让首次按住语音键也能零等待即刻进入识别。
  if (!voiceStartupWarmupDone_ && !deployRunning_.load() && !composing &&
      voiceState_ == VoiceState::Idle &&
      (serverStartedMs_ == 0 || now - serverStartedMs_ >= 1500)) {
    voiceStartupWarmupDone_ = true;
    syncVoiceModelResidency(/*triggerWarmup=*/true);
  }

  // 大型外置语言模型：空闲满 15s 后主动裁剪工作集，把干净映射页移入 Standby List
  auto& rime = zg::RimeEngine::instance();
  if (rime.externalGrammarActive() && !idleGrammarTrimmed_ && !deployRunning_.load() &&
      !composing && lastActivityMs_ > 0 && now - lastActivityMs_ >= kGrammarIdleTrimMs) {
    rime.trimGrammarMemory(/*evictCache=*/false, /*minRssMb=*/0);
    idleGrammarTrimmed_ = true;
  }
}

void ServerEngine::onSkinSettingChange() {
  popup_->onSkinSettingsChanged();
  voiceBall_->onSkinSettingsChanged();
  if (statusBarSkinCb_) {
    statusBarSkinCb_();
  }
}

void ServerEngine::onConnectionDisconnected(uint64_t connectionId) {
  const auto ids = sessions_.sessionsForConnection(connectionId);
  if (ids.empty()) {
    return;
  }
  bool activeCleared = false;
  for (uint64_t sid : ids) {
    if (SessionState* s = sessions_.find(sid)) {
      clearCompositionState(*s);
      if (s->rimeSession != 0) {
        zg::RimeEngine::instance().destroySession(s->rimeSession);
        s->rimeSession = 0;
      }
    }
    sessions_.remove(sid);
    if (activeSessionId_ == sid) {
      activeSessionId_ = 0;
      activeCleared = true;
      zg::WordPairs::instance().clearActiveContext();
      popup_->hide();
    }
    if (voiceTargetClientSessionId_ == sid && voiceState_ != VoiceState::Idle) {
      cancelVoiceListening(/*clearError=*/true);
    }
  }
  if (activeCleared) {
    updateVoiceBallPresentation();
  }
  if (activeCleared || lastPublishedImeActive_ != hasFocusedSession()) {
    publishTrayMenuState();
  }
  flushStats();
}

void ServerEngine::selectCandidateFromPopup(uint64_t sessionId, int pageSlot) {
  SessionState* s = sessions_.find(sessionId);
  if (s == nullptr || s->rimeSession == 0) {
    return;
  }
  const int absSlot = s->page * std::max(1, settings_.pageSize) + pageSlot;
  std::string committed;
  if (!selectSlot(*s, absSlot, committed)) {
    return;
  }
  if (!committed.empty()) {
    s->pendingCommits.push_back(std::move(committed));
    notifyClient(*s, zg::ipc::kNotifyPendingCommit, 0);
  }
}

void ServerEngine::prevPageFromPopup(uint64_t sessionId) {
  SessionState* s = sessions_.find(sessionId);
  if (s == nullptr || s->rimeSession == 0 || s->page <= 0) {
    return;
  }
  --s->page;
  s->highlighted = 0;
  bool showPopup = false;
  std::string preedit;
  updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
}

void ServerEngine::nextPageFromPopup(uint64_t sessionId) {
  SessionState* s = sessions_.find(sessionId);
  if (s == nullptr || s->rimeSession == 0) {
    return;
  }
  const int pageSize = std::max(1, settings_.pageSize);
  const int total = static_cast<int>(s->assembled.size());
  if ((s->page + 1) * pageSize >= total) {
    return;
  }
  ++s->page;
  s->highlighted = 0;
  bool showPopup = false;
  std::string preedit;
  updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
}

bool ServerEngine::hasFocusedSession() const {
  bool focused = false;
  sessions_.forEachConst([&](const SessionState& sess) {
    if (sess.focused) {
      focused = true;
    }
  });
  return focused;
}

TrayMenuState ServerEngine::trayMenuStateThreadSafe() const {
  std::lock_guard<std::mutex> lock(trayStateMutex_);
  return trayState_;
}

void ServerEngine::publishTrayMenuState() {
  bool activeAscii = menuAsciiMode_;
  if (const SessionState* active = sessions_.find(activeSessionId_)) {
    activeAscii = active->savedAsciiMode;
  }
  TrayMenuState st;
  st.imeActive = hasFocusedSession();
  lastPublishedImeActive_ = st.imeActive;
  st.asciiMode = activeAscii;
  st.schema = settings_.schema;
  st.chinesePunct = settings_.chinesePunct;
  st.traditional = settings_.traditional;
  st.emoji = settings_.emoji;
  st.fullShape = settings_.fullShape;
  st.voiceEnabled = settings_.voiceEnabled;
  st.voiceShowStatusBarMic = settings_.voiceShowStatusBarMic;
  st.voiceModeActive = voiceModeActive_;
  {
    std::lock_guard<std::mutex> lock(trayStateMutex_);
    trayState_ = st;
  }
  if (statusBarStateCb_) {
    statusBarStateCb_(st);
  }
}

std::string ServerEngine::rememberedDoubleSchema() const {
  if (settings_.lastDoubleSchema == "zheguang_flypy" ||
      settings_.lastDoubleSchema == "zheguang_ziranma" ||
      settings_.lastDoubleSchema == "zheguang_microsoft") {
    return settings_.lastDoubleSchema;
  }
  return "zheguang_flypy";
}

void ServerEngine::switchInputModeFromMenu(bool asciiMode, const std::string& schema) {
  maybeReloadSettings(false);
  bool schemaChanged = false;
  std::vector<std::pair<std::string, std::string>> updates;
  if (!schema.empty() && schema != settings_.schema) {
    settings_.schema = schema;
    schemaChanged = true;
    updates.emplace_back("schema", schema);
    if (zg::isDoublePinyinSchema(schema)) {
      settings_.lastDoubleSchema = schema;
      updates.emplace_back("last_double_schema", schema);
    } else if (zg::isWubiSchema(schema)) {
      settings_.lastWubiSchema = schema;
      updates.emplace_back("last_wubi_schema", schema);
    }
    updateSchemaFlags();
    ++configGeneration_;
    destroyProbeSession();
    if (!deployRunning_.load()) {
      adoptWarmedProbeSession();
      ensureProbeSession(settings_.traditional);
      warmRimeSession(probeSession_);
      zg::UserWords::instance().prepareIndex(settings_.schema);
    }
  }
  if (!updates.empty()) {
    configWatcher_.saveKeysPreservingExtras(updates, settings_);
  }
  menuAsciiMode_ = asciiMode;
  if (SessionState* active = sessions_.find(activeSessionId_)) {
    if (!active->appId.empty() && !active->forcedAsciiByScope) {
      rememberAppAsciiPref(active->appId, asciiMode);
    }
  }
  auto& rime = zg::RimeEngine::instance();
  sessions_.forEach([&](SessionState& s) {
    const bool composing =
        !s.englishWord.empty() ||
        (s.rimeSession != 0 && !rime.input(s.rimeSession).empty()) ||
        !s.literals.empty();
    if (asciiMode && composing) {
      std::string committed = commitRaw(s);
      if (!committed.empty()) {
        s.pendingCommits.push_back(std::move(committed));
        notifyClient(s, zg::ipc::kNotifyPendingCommit, 0);
      }
    }
    s.forcedAsciiByScope = false;
    s.savedAsciiMode = asciiMode;
    if (s.rimeSession != 0) {
      if (schemaChanged) {
        applySchema(s, /*resetAscii=*/false);
        s.page = 0;
        s.highlighted = 0;
      } else {
        rime.setOption(s.rimeSession, "ascii_mode", asciiMode);
      }
      if (asciiMode && s.sessionId == activeSessionId_) {
        clearCompositionState(s);
        popup_->hide();
        if (s.clientPopup) {
          notifyClientPopupFrame(s.sessionId);
        }
      }
    }
    notifyClient(s, zg::ipc::kNotifyAsciiMode, asciiMode ? 1u : 0u);
  });
  publishTrayMenuState();
}

void ServerEngine::toggleDoublePinyinFromMenu() {
  maybeReloadSettings(false);
  if (doublePinyinSchema_) {
    switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_pinyin");
  } else {
    switchInputModeFromMenu(/*asciiMode=*/false, rememberedDoubleSchema());
  }
}

void ServerEngine::toggleChinesePunctFromMenu() {
  maybeReloadSettings(false);
  settings_.chinesePunct = !settings_.chinesePunct;
  configWatcher_.saveKeysPreservingExtras(
      {{"chinese_punct", settings_.chinesePunct ? "true" : "false"}}, settings_);
  publishTrayMenuState();
}

void ServerEngine::toggleTraditionalFromMenu() {
  maybeReloadSettings(false);
  const bool nextTrad = !settings_.traditional;
  settings_.traditional = nextTrad;
  traditionalAtomic_.store(nextTrad, std::memory_order_relaxed);
  probeCache_.clear();
  syncProbeSession(nextTrad);
  configWatcher_.saveTraditionalPreservingExtras(nextTrad, settings_);
  ++configGeneration_;

  auto& rime = zg::RimeEngine::instance();
  sessions_.forEach([&](SessionState& s) {
    s.savedTraditional = nextTrad;
    if (s.rimeSession != 0) {
      rime.setOption(s.rimeSession, "traditional", nextTrad);
      s.appliedConfigGen = configGeneration_;
      if (s.sessionId == activeSessionId_ &&
          (!rime.input(s.rimeSession).empty() || !s.literals.empty())) {
        bool showPopup = false;
        std::string preedit;
        updateSessionAndPopup(s, showPopup, preedit);
      }
    }
  });
  publishTrayMenuState();
}

void ServerEngine::toggleEmojiFromMenu() {
  maybeReloadSettings(false);
  const bool nextEmoji = !settings_.emoji;
  settings_.emoji = nextEmoji;
  probeCache_.clear();
  if (probeSession_ != 0) {
    zg::RimeEngine::instance().setOption(probeSession_, "emoji", nextEmoji);
  }
  configWatcher_.saveKeysPreservingExtras(
      {{"emoji", nextEmoji ? "true" : "false"}}, settings_);
  ++configGeneration_;

  auto& rime = zg::RimeEngine::instance();
  sessions_.forEach([&](SessionState& s) {
    if (s.rimeSession != 0) {
      rime.setOption(s.rimeSession, "emoji", nextEmoji);
      s.appliedConfigGen = configGeneration_;
      if (s.sessionId == activeSessionId_ &&
          (!rime.input(s.rimeSession).empty() || !s.literals.empty())) {
        bool showPopup = false;
        std::string preedit;
        updateSessionAndPopup(s, showPopup, preedit);
      }
    }
  });
  publishTrayMenuState();
}

void ServerEngine::toggleFullShapeFromMenu() {
  maybeReloadSettings(false);
  const bool nextFull = !settings_.fullShape;
  settings_.fullShape = nextFull;
  configWatcher_.saveKeysPreservingExtras(
      {{"full_shape", nextFull ? "true" : "false"}}, settings_);
  ++configGeneration_;

  auto& rime = zg::RimeEngine::instance();
  sessions_.forEach([&](SessionState& s) {
    if (s.rimeSession != 0) {
      rime.setOption(s.rimeSession, "full_shape", nextFull);
      s.appliedConfigGen = configGeneration_;
    }
  });
  publishTrayMenuState();
}

void ServerEngine::toggleAsciiModeFromPopup(uint64_t sessionId) {
  SessionState* s = sessions_.find(sessionId);
  if (s == nullptr || !ensureClientSession(*s)) {
    return;
  }
  auto& rime = zg::RimeEngine::instance();
  const bool next = !rime.getOption(s->rimeSession, "ascii_mode");
  if (next && (!s->englishWord.empty() || !rime.input(s->rimeSession).empty() ||
               !s->literals.empty())) {
    std::string committed = commitRaw(*s);
    if (!committed.empty()) {
      s->pendingCommits.push_back(std::move(committed));
      notifyClient(*s, zg::ipc::kNotifyPendingCommit, 0);
    }
  }
  rime.setOption(s->rimeSession, "ascii_mode", next);
  s->savedAsciiMode = next;
  if (s->forcedAsciiByScope) {
    s->forcedAsciiByScope = false;
  } else if (!s->appId.empty()) {
    rememberAppAsciiPref(s->appId, next);
  }
  notifyClient(*s, zg::ipc::kNotifyAsciiMode, next ? 1u : 0u);
  publishTrayMenuState();
  bool showPopup = false;
  std::string preedit;
  updateSessionAndPopup(*s, showPopup, preedit);
}

std::vector<uint8_t> ServerEngine::handleRequest(uint64_t connectionId,
                                                 const zg::ipc::MsgHeader& hdr,
                                                 const uint8_t* payload,
                                                 size_t payloadLen) {
  using namespace zg::ipc;
  auto& rime = zg::RimeEngine::instance();

  switch (hdr.op) {
    case OP_HELLO: {
      HelloRequest req;
      if (!decodeHelloRequest(payload, payloadLen, req)) {
        return {};  // Malformed payload -> close pipe
      }
      maybeReloadSettings(false);
      SessionState& s = sessions_.createSession(connectionId, req);
      s.savedAsciiMode = preferredAsciiForApp(s.appId);
      s.savedTraditional = settings_.traditional;
      s.appliedSchema = settings_.schema;
      s.appliedDeployGen = deployGeneration_.load();
      s.appliedConfigGen = configGeneration_;
      if (!deployRunning_.load()) {
        adoptWarmedProbeSession();
        const uint64_t gen = deployGeneration_.load();
        if (probeDeployGen_ != gen) {
          destroyProbeSession();
          probeDeployGen_ = gen;
        }
        ensureProbeSession(settings_.traditional);
        s.rimeSession = rime.createSession();
        applySchema(s, /*resetAscii=*/false);
      }
      activeSessionId_ = s.sessionId;
      if (s.savedAsciiMode) {
        notifyClient(s, zg::ipc::kNotifyAsciiMode, 1u);
      }
      publishTrayMenuState();
      if (!s.uiLess) {
        popup_->warmupForCaret(ipc::WireRect{0, 0, 1, 1});
      }
      HelloResponse resp;
      resp.sessionId = s.sessionId;
      resp.voiceHoldVk = effectiveVoiceHoldVk();
      resp.voiceFlags = currentVoiceHelloFlags();
      return encodeFrame(OP_HELLO, kFlagNone, s.sessionId, encodeHelloResponse(resp));
    }

    case OP_END_SESSION: {
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr) {
        return encodeFrame(OP_END_SESSION, kFlagError, hdr.sessionId, {});
      }
      clearCompositionState(*s);
      s->smartPunct.reset();
      flushStats();
      if (s->rimeSession != 0) {
        rime.destroySession(s->rimeSession);
        s->rimeSession = 0;
      }
      if (activeSessionId_ == hdr.sessionId) {
        activeSessionId_ = 0;
        zg::WordPairs::instance().clearActiveContext();
        popup_->hide();
      }
      if (voiceTargetClientSessionId_ == hdr.sessionId && voiceState_ != VoiceState::Idle) {
        cancelVoiceListening(/*clearError=*/true);
      }
      sessions_.remove(hdr.sessionId);
      updateVoiceBallPresentation();
      if (activeSessionId_ == 0 || lastPublishedImeActive_ != hasFocusedSession()) {
        publishTrayMenuState();
      }
      return encodeFrame(OP_END_SESSION, kFlagNone, hdr.sessionId, {});
    }

    case OP_RESET: {
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr) {
        return encodeFrame(OP_RESET, kFlagError, hdr.sessionId, {});
      }
      std::string committed;
      const bool hasInput =
          s->rimeSession != 0 && !rime.input(s->rimeSession).empty();
      const bool composing =
          !s->englishWord.empty() || hasInput || !s->literals.empty();
      if (composing) {
        if (settings_.switchBehavior == "commit_raw") {
          committed = commitRaw(*s);
        } else if (settings_.switchBehavior == "commit_composing") {
          committed = commitComposing(*s);
        } else if (settings_.switchBehavior == "commit_preview") {
          committed = commitPreview(*s);
        }
      }
      clearCompositionState(*s);
      s->editorContextBefore.clear();
      s->editorContextAfter.clear();
      if (s->rimeSession != 0) {
        rime.clearCommitHistory(s->rimeSession);
      }
      s->smartPunct.reset();
      if (activeSessionId_ == s->sessionId) {
        popup_->hide();
      }
      return encodeFrame(OP_RESET, kFlagNone, s->sessionId, encodeResetResponse({committed}));
    }

    case OP_FOCUS: {
      FocusRequest req;
      if (!decodeFocusRequest(payload, payloadLen, req)) {
        return {};
      }
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr) {
        return encodeFrame(OP_FOCUS, kFlagError, hdr.sessionId, {});
      }
      const bool wasFocused = s->focused;
      s->focused = (req.focused & kFocusFlagFocused) != 0;
      if (s->focused) {
        s->clientPopup = (req.focused & kFocusFlagClientPopup) != 0;
      }
      if (!s->focused) {
        s->caretRect = {};
        s->tapModVk = 0;
        s->smartPunct.reset();
        s->editorContextBefore.clear();
        s->editorContextAfter.clear();
        if (activeSessionId_ == s->sessionId) {
          popup_->hide();
        }
        updateVoiceBallPresentation();
        if (lastPublishedImeActive_ != hasFocusedSession()) {
          publishTrayMenuState();
        }
      } else {
        if (activeSessionId_ != 0 && activeSessionId_ != s->sessionId) {
          zg::WordPairs::instance().clearActiveContext();
          s->editorContextBefore.clear();
          s->editorContextAfter.clear();
          if (s->rimeSession != 0 && !rime.composing(s->rimeSession)) {
            rime.clearCommitHistory(s->rimeSession);
          }
        }
        if (!wasFocused || !isWireRectZero(req.caret)) {
          s->caretRect = req.caret;
        }
        maybeReloadSettings(false);
        if (!wasFocused) {
          s->smartPunct.reset();
          s->editorContextBefore.clear();
          s->editorContextAfter.clear();
          voiceBallHiddenWhileTyping_ = false;
        }
        activeSessionId_ = s->sessionId;
        // Prewarm immediately when the user switches to / focuses an input box so
        // the upcoming first keystroke hits a hot session, index, and DPI-matched popup.
        if (!deployRunning_.load()) {
          adoptWarmedProbeSession();
          const uint64_t gen = deployGeneration_.load();
          if (probeDeployGen_ != gen) {
            destroyProbeSession();
            probeDeployGen_ = gen;
          }
          const bool createdProbe = (probeSession_ == 0);
          ensureProbeSession(settings_.traditional);
          if (createdProbe) {
            warmRimeSession(probeSession_);
          }
          if (s->rimeSession == 0) {
            ensureClientSession(*s);
          }
          zg::UserWords::instance().prepareIndex(settings_.schema);
        }
        applyAppAndScopePolicy(*s, req.appId, req.inputScopeFlags, wasFocused,
                               /*notifyClientOnChange=*/true);
        if (!zg::AppSceneClassifier::isPrivateScope(
                toCoreScopeFlags(s->inputScopeFlags)) &&
            (!s->editorContextBefore.empty() || !s->editorContextAfter.empty())) {
          zg::SessionTopicCache::instance().seedFromEditor(
              s->editorContextBefore, s->editorContextAfter, false);
        }
        publishTrayMenuState();
        if (hasPopupContent(*s)) {
          bool showPopup = false;
          std::string preedit;
          updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
        } else if (!s->uiLess) {
          popup_->warmupForCaret(req.caret);
        }
        updateVoiceBallPresentation();
      }
      return encodeFrame(OP_FOCUS, kFlagNone, s->sessionId, encodeFocusResponse({1}));
    }

    case OP_TOGGLE_OPTION: {
      ToggleOptionRequest req;
      if (!decodeToggleOptionRequest(payload, payloadLen, req)) {
        return {};
      }
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr || !ensureClientSession(*s)) {
        return encodeFrame(OP_TOGGLE_OPTION, kFlagError, hdr.sessionId, {});
      }
      const bool val = (req.value != 0);
      rime.setOption(s->rimeSession, req.optionName, val);
      if (req.optionName == "ascii_mode") {
        s->savedAsciiMode = val;
        if (s->forcedAsciiByScope) {
          s->forcedAsciiByScope = false;
        } else if (!s->appId.empty()) {
          rememberAppAsciiPref(s->appId, val);
        }
        publishTrayMenuState();
      } else if (req.optionName == "traditional") {
        s->savedTraditional = val;
        probeCache_.clear();
        syncProbeSession(val);
      }
      if ((req.optionName == "traditional" || req.optionName == "ascii_mode") &&
          !rime.input(s->rimeSession).empty()) {
        bool showPopup = false;
        std::string preedit;
        updateSessionAndPopup(*s, showPopup, preedit);
      }
      ToggleOptionResponse resp;
      resp.asciiMode = rime.getOption(s->rimeSession, "ascii_mode") ? 1 : 0;
      resp.traditional = rime.getOption(s->rimeSession, "traditional") ? 1 : 0;
      return encodeFrame(OP_TOGGLE_OPTION, kFlagNone, s->sessionId,
                         encodeToggleOptionResponse(resp));
    }

    case OP_POLL_PENDING_COMMIT: {
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr) {
        return encodeFrame(OP_POLL_PENDING_COMMIT, kFlagError, hdr.sessionId, {});
      }
      PollPendingCommitResponse resp;
      if (!s->pendingCommits.empty()) {
        resp.commitTextUTF8 = std::move(s->pendingCommits.front());
        s->pendingCommits.pop_front();
      }
      resp.preeditUTF8 = currentPreedit(*s);
      resp.hasMore = s->pendingCommits.empty() ? 0 : 1;
      return encodeFrame(OP_POLL_PENDING_COMMIT, kFlagNone, s->sessionId,
                         encodePollPendingCommitResponse(resp));
    }

    case OP_GET_POPUP_FRAME: {
      GetPopupFrameRequest req{};
      if (!decodeGetPopupFrameRequest(payload, payloadLen, req)) {
        return {};
      }
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr) {
        return encodeFrame(OP_GET_POPUP_FRAME, kFlagError, hdr.sessionId, {});
      }
      PopupFrameResponse resp{};
      popup_->snapshotFrame(s->sessionId, req.lastRevision, resp);
      return encodeFrame(OP_GET_POPUP_FRAME, kFlagNone, s->sessionId,
                         encodePopupFrameResponse(resp));
    }

    case OP_POPUP_MOUSE: {
      PopupMouseRequest req{};
      if (!decodePopupMouseRequest(payload, payloadLen, req)) {
        return {};
      }
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr) {
        return encodeFrame(OP_POPUP_MOUSE, kFlagError, hdr.sessionId, {});
      }
      PopupMouseResponse resp{};
      resp.frameDirty = popup_->handleExternalMouse(s->sessionId, req) ? 1 : 0;
      return encodeFrame(OP_POPUP_MOUSE, kFlagNone, s->sessionId,
                         encodePopupMouseResponse(resp));
    }

    case OP_KEY_EVENT: {
      WireKeyEvent ev;
      if (!decodeKeyEvent(payload, payloadLen, ev)) {
        return {};
      }
      SessionState* s = sessions_.find(hdr.sessionId);
      if (s == nullptr || !ensureClientSession(*s)) {
        // Unknown sessionId: return error header without closing pipe (T2-F07-03).
        return encodeFrame(OP_KEY_EVENT, kFlagError, hdr.sessionId, {});
      }

      lastActivityMs_ = zg::monotonicMs();
      idleGrammarTrimmed_ = false;
      syncBridge_->onKeyActivity();
      if (!isWireRectZero(ev.caret)) {
        s->caretRect = ev.caret;
      }
      if ((s->inputScopeFlags & kInputScopePassword) != 0u) {
        s->editorContextBefore.clear();
        s->editorContextAfter.clear();
      } else if (!ev.surroundingBeforeUTF8.empty() || !ev.surroundingAfterUTF8.empty()) {
        const std::string nextBefore =
            trimUtf8TailChars(ev.surroundingBeforeUTF8, kEditorContextBeforeMaxChars);
        const std::string nextAfter =
            trimUtf8HeadChars(ev.surroundingAfterUTF8, kEditorContextAfterMaxChars);
        const bool ctxChanged =
            (nextBefore != s->editorContextBefore || nextAfter != s->editorContextAfter);
        s->editorContextBefore = nextBefore;
        s->editorContextAfter = nextAfter;
        if (ctxChanged) {
          zg::SessionTopicCache::instance().seedFromEditor(
              s->editorContextBefore, s->editorContextAfter, false);
        }
      }
      s->focused = true;
      activeSessionId_ = s->sessionId;
      if (!lastPublishedImeActive_) {
        publishTrayMenuState();
      }

      const uint64_t currentGen = deployGeneration_.load();
      if ((s->appliedDeployGen != currentGen || s->appliedConfigGen != configGeneration_) &&
          s->englishWord.empty() &&
          rime.input(s->rimeSession).empty() &&
          s->literals.empty()) {
        if (s->appliedDeployGen != currentGen || s->appliedSchema != settings_.schema) {
          applySchema(*s, /*resetAscii=*/false);
          s->page = 0;
          s->highlighted = 0;
        } else {
          rime.setOption(s->rimeSession, "traditional", settings_.traditional);
          rime.setOption(s->rimeSession, "emoji", settings_.emoji);
          rime.setOption(s->rimeSession, "full_shape", settings_.fullShape);
          s->savedTraditional = settings_.traditional;
          s->appliedConfigGen = configGeneration_;
        }
        s->appliedDeployGen = currentGen;
      }

      if (lastSettingsPollMs_ == 0 ||
          (lastActivityMs_ - lastSettingsPollMs_) >= kKeySettingsPollMs) {
        maybeReloadSettings(false);
      }

      const TranslatedKey tk = translateKey(ev);
      KeyEventResponse resp;

      auto fillFlags = [&](bool showPopup, const std::string& preedit) {
        resp.preeditUTF8 = preedit;
        resp.preeditCaretBytes = static_cast<uint32_t>(preedit.size());
        resp.asciiMode = rime.getOption(s->rimeSession, "ascii_mode") ? 1 : 0;
        resp.traditional = rime.getOption(s->rimeSession, "traditional") ? 1 : 0;
        resp.showPopup = showPopup ? 1 : 0;
      };

      auto performAsciiToggle = [&](bool& outShowPopup, std::string& outPreedit) {
        if (!s->englishWord.empty() || !rime.input(s->rimeSession).empty() ||
            !s->literals.empty()) {
          resp.commitTextUTF8 = commitRaw(*s);
        }
        const bool nextAscii = !rime.getOption(s->rimeSession, "ascii_mode");
        rime.setOption(s->rimeSession, "ascii_mode", nextAscii);
        s->savedAsciiMode = nextAscii;
        if (s->forcedAsciiByScope) {
          s->forcedAsciiByScope = false;
        } else if (!s->appId.empty()) {
          rememberAppAsciiPref(s->appId, nextAscii);
        }
        s->demote.reset();
        s->smartPunct.clearSuppression();
        publishTrayMenuState();
        s->page = 0;
        s->highlighted = 0;
        updateSessionAndPopup(*s, outShowPopup, outPreedit);
        resp.eaten = 1;
      };

      auto performFullShapeToggle = [&](bool& outShowPopup, std::string& outPreedit) {
        const bool nextFull = !settings_.fullShape;
        settings_.fullShape = nextFull;
        configWatcher_.saveKeysPreservingExtras(
            {{"full_shape", nextFull ? "true" : "false"}}, settings_);
        ++configGeneration_;
        sessions_.forEach([&](SessionState& sess) {
          if (sess.rimeSession != 0) {
            rime.setOption(sess.rimeSession, "full_shape", nextFull);
            sess.appliedConfigGen = configGeneration_;
          }
        });
        s->demote.reset();
        publishTrayMenuState();
        updateSessionAndPopup(*s, outShowPopup, outPreedit);
        resp.eaten = 1;
      };

      auto performChinesePunctToggle = [&]() {
        const bool nextPunct = !settings_.chinesePunct;
        settings_.chinesePunct = nextPunct;
        configWatcher_.saveKeysPreservingExtras(
            {{"chinese_punct", nextPunct ? "true" : "false"}}, settings_);
        s->demote.reset();
        publishTrayMenuState();
        resp.eaten = 1;
      };

      // 0. Voice input hold-key & active listening state machine
      const uint16_t holdVk = effectiveVoiceHoldVk();
      const bool matchesHoldVk = (holdVk != 0 && tk.vkCode == holdVk);
      if (voiceState_ == VoiceState::ArmingKey) {
        if (tk.isKeyUp && tk.vkCode == voiceArmingVk_) {
          const int64_t heldMs = zg::monotonicMs() - voiceArmingStartMs_;
          const bool wasEatenDown = voiceArmingEatenDown_;
          const char shortCommit = voiceArmingShortCommitChar_;
          const uint16_t releasedVk = voiceArmingVk_;
          speechBridge_->cancel(voiceSpeechSessionId_);
          voiceState_ = VoiceState::Idle;
          voiceSpeechSessionId_ = 0;
          voiceArmingVk_ = 0;
          voiceArmingEatenDown_ = false;
          voiceArmingShortCommitChar_ = 0;
          syncVoiceTickTimer();
          broadcastVoiceConfigToClients();
          updateVoiceBallPresentation();

          if (zg::matchesSoloModifierTapWinVk(settings_.asciiModeShortcut, releasedVk) &&
              (tk.isShiftTap || tk.isCtrlTap || heldMs <= 500)) {
            bool showPopup = false;
            std::string preedit;
            performAsciiToggle(showPopup, preedit);
            fillFlags(showPopup, preedit);
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
          if (wasEatenDown) {
            resp.eaten = 1;
            if (shortCommit != 0) {
              resp.commitTextUTF8.assign(1, shortCommit);
            }
          }
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (!tk.isKeyUp && tk.vkCode == voiceArmingVk_) {
          if (zg::monotonicMs() - voiceArmingStartMs_ >= settings_.voiceHoldThresholdMs) {
            startVoiceRecognition(VoiceState::ListeningPtt, /*fromKeyboardHold=*/true, s->sessionId);
          }
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (!tk.isKeyUp) {
          // Another key was pressed during arming -> abort voice arming and let combo proceed.
          speechBridge_->cancel(voiceSpeechSessionId_);
          voiceState_ = VoiceState::Idle;
          voiceSpeechSessionId_ = 0;
          voiceArmingVk_ = 0;
          voiceArmingEatenDown_ = false;
          voiceArmingShortCommitChar_ = 0;
          syncVoiceTickTimer();
          broadcastVoiceConfigToClients();
          updateVoiceBallPresentation();
        }
      } else if (voiceState_ == VoiceState::ListeningPtt) {
        if (voiceTriggeredByKeyboard_ && tk.vkCode == voiceActiveHoldVk_) {
          resp.eaten = 1;
          if (tk.isKeyUp) {
            finishVoiceListening();
          }
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (!tk.isKeyUp && tk.kind == zg::KeyKind::Escape) {
          cancelVoiceListening(/*clearError=*/true);
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      } else if (voiceState_ == VoiceState::ListeningToggle) {
        if (!tk.isKeyUp && tk.kind == zg::KeyKind::Enter) {
          finishVoiceListening();
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (!tk.isKeyUp && tk.kind == zg::KeyKind::Escape) {
          cancelVoiceListening(/*clearError=*/true);
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      } else if (voiceState_ == VoiceState::Finishing) {
        if (!tk.isKeyUp && tk.kind == zg::KeyKind::Escape) {
          cancelVoiceListening(/*clearError=*/true);
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      } else if (voiceState_ == VoiceState::Idle && matchesHoldVk && !tk.isKeyUp && !tk.isKeyRepeat) {
        const bool isAltHold = (holdVk == VK_RMENU || holdVk == VK_LMENU);
        const bool isCtrlHold = (holdVk == VK_RCONTROL || holdVk == VK_LCONTROL);
        const bool isShiftHold = (holdVk == VK_RSHIFT || holdVk == VK_LSHIFT);
        const bool noOtherMods =
            isAltHold ? (!tk.ctrl && !tk.shift && !tk.super)
                      : (isCtrlHold ? (!tk.alt && !tk.shift && !tk.super)
                                    : (isShiftHold ? (!tk.ctrl && !tk.alt && !tk.super)
                                                   : (!tk.ctrl && !tk.alt && !tk.shift && !tk.super)));
        const bool isRegularPrintable = (ev.charCode >= 0x20u && ev.charCode <= 0x7Eu);
        const bool currentlyComposing =
            !s->englishWord.empty() || !rime.input(s->rimeSession).empty() || !s->literals.empty();
        if (noOtherMods && (!isRegularPrintable || !currentlyComposing)) {
          voiceSpeechSessionId_ = ++nextVoiceSpeechSessionId_;
          voiceTargetClientSessionId_ = s->sessionId;
          voiceArmingVk_ = holdVk;
          voiceArmingStartMs_ = zg::monotonicMs();
          voiceStateSinceMs_ = voiceArmingStartMs_;
          voiceState_ = VoiceState::ArmingKey;
          voiceArmingEatenDown_ = !(isCtrlHold || isShiftHold);
          voiceArmingShortCommitChar_ =
              (voiceArmingEatenDown_ && isRegularPrintable)
                  ? static_cast<char>(ev.charCode)
                  : '\0';
          speechBridge_->prewarm(voiceSpeechSessionId_, settings_.voiceMicDevice);
          syncVoiceTickTimer();
          if (voiceArmingEatenDown_) {
            resp.eaten = 1;
          }
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      }

      // Voice mode shortcut (in-app TSF shortcut check)
      if (settings_.voiceEnabled && !tk.isKeyUp && !tk.isKeyRepeat &&
          zg::matchesShortcutWinVk(settings_.voiceModeShortcut, tk.ctrl, tk.alt,
                                   tk.shift, tk.super, tk.vkCode)) {
        toggleVoiceMode();
        resp.eaten = 1;
        fillFlags(hasPopupContent(*s), currentPreedit(*s));
        return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
      }

      // B-plan: hide idle voice ball while normal keyboard typing is underway
      if (voiceModeActive_ && voiceState_ == VoiceState::Idle && !voiceBallHiddenWhileTyping_ &&
          !tk.isKeyUp && !tk.isKeyRepeat && !tk.isVoiceKey && !tk.ctrl && !tk.alt && !tk.super &&
          (tk.kind == zg::KeyKind::Letter || tk.kind == zg::KeyKind::Digit ||
           tk.kind == zg::KeyKind::Space || tk.kind == zg::KeyKind::Punctuation ||
           tk.kind == zg::KeyKind::Backspace)) {
        voiceBallHiddenWhileTyping_ = true;
        updateVoiceBallPresentation();
      }

      // 1. Solo modifier tap (synthetic ShiftTap/CtrlTap flag OR Shift/Ctrl key-up <= 500ms)
      if (tk.isShiftTap || tk.isCtrlTap ||
          (tk.isKeyUp && (tk.isShiftKey || tk.isCtrlKey))) {
        bool isTap = tk.isShiftTap || tk.isCtrlTap;
        uint16_t tapVk = 0;
        if (isTap) {
          if (tk.vkCode != 0) {
            tapVk = tk.vkCode;
          } else {
            tapVk = tk.isShiftTap ? static_cast<uint16_t>(VK_SHIFT)
                                  : static_cast<uint16_t>(VK_CONTROL);
          }
        } else if (s->tapModVk != 0) {
          const bool sameFamily =
              (tk.isShiftKey && (s->tapModVk == VK_SHIFT || s->tapModVk == VK_LSHIFT ||
                                 s->tapModVk == VK_RSHIFT)) ||
              (tk.isCtrlKey && (s->tapModVk == VK_CONTROL || s->tapModVk == VK_LCONTROL ||
                                s->tapModVk == VK_RCONTROL));
          const bool sideMatches =
              sameFamily &&
              (s->tapModVk == tk.vkCode ||
               s->tapModVk == (tk.isShiftKey ? VK_SHIFT : VK_CONTROL) ||
               tk.vkCode == (tk.isShiftKey ? VK_SHIFT : VK_CONTROL));
          if (sideMatches) {
            const auto held = std::chrono::duration_cast<std::chrono::milliseconds>(
                                  std::chrono::steady_clock::now() - s->tapModPressedAt)
                                  .count();
            isTap = (held <= 500);
            tapVk = (tk.vkCode != VK_SHIFT && tk.vkCode != VK_CONTROL)
                        ? tk.vkCode
                        : s->tapModVk;
          }
        }
        s->tapModVk = 0;
        if (isTap && zg::matchesSoloModifierTapWinVk(settings_.asciiModeShortcut, tapVk)) {
          bool showPopup = false;
          std::string preedit;
          performAsciiToggle(showPopup, preedit);
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        fillFlags(hasPopupContent(*s), currentPreedit(*s));
        return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
      }

      if (tk.isKeyUp) {
        fillFlags(hasPopupContent(*s), currentPreedit(*s));
        return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
      }

      // 2. Standalone Ctrl key-down (tracks tap timing when raw events are sent directly)
      //    & custom ascii/traditional/full_shape/delete shortcuts (incl. Shift+Space),
      //    Ctrl+Backspace whole-word demote & other modifier combos
      const bool isShiftSpace =
          !tk.ctrl && !tk.alt && !tk.super && tk.shift && tk.vkCode == VK_SPACE;
      if (tk.ctrl || tk.alt || tk.super || tk.isCtrlKey || isShiftSpace) {
        if (tk.isCtrlKey && !tk.shift && !tk.alt && !tk.super) {
          if (s->tapModVk == 0) {
            s->tapModVk = tk.vkCode != 0 ? tk.vkCode : static_cast<uint16_t>(VK_CONTROL);
            s->tapModPressedAt = std::chrono::steady_clock::now();
          } else if (s->tapModVk != tk.vkCode) {
            s->tapModVk = 0;
          }
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        s->tapModVk = 0;
        bool showPopup = hasPopupContent(*s);
        std::string preedit = currentPreedit(*s);
        if (zg::matchesShortcutWinVk(settings_.asciiModeShortcut, tk.ctrl, tk.alt,
                                     tk.shift, tk.super, tk.vkCode)) {
          performAsciiToggle(showPopup, preedit);
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (zg::matchesShortcutWinVk(settings_.traditionalShortcut, tk.ctrl, tk.alt,
                                     tk.shift, tk.super, tk.vkCode)) {
          const bool nextTrad = !rime.getOption(s->rimeSession, "traditional");
          rime.setOption(s->rimeSession, "traditional", nextTrad);
          s->savedTraditional = nextTrad;
          settings_.traditional = nextTrad;
          traditionalAtomic_.store(nextTrad, std::memory_order_relaxed);
          probeCache_.clear();
          syncProbeSession(nextTrad);
          configWatcher_.saveTraditionalPreservingExtras(nextTrad, settings_);
          s->demote.reset();
          publishTrayMenuState();
          updateSessionAndPopup(*s, showPopup, preedit);
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (zg::matchesShortcutWinVk(settings_.fullShapeShortcut, tk.ctrl, tk.alt,
                                     tk.shift, tk.super, tk.vkCode)) {
          performFullShapeToggle(showPopup, preedit);
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (zg::matchesShortcutWinVk(settings_.chinesePunctShortcut, tk.ctrl, tk.alt,
                                     tk.shift, tk.super, tk.vkCode)) {
          performChinesePunctToggle();
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        const bool composingForPaging =
            !s->englishWord.empty() || !rime.input(s->rimeSession).empty() ||
            !s->literals.empty();
        if (composingForPaging) {
          const int pageSize = std::max(1, settings_.pageSize);
          const int total = static_cast<int>(s->assembled.size());
          if (zg::matchesPagingShortcutListWinVk(settings_.pagePrevShortcuts, tk.ctrl,
                                                tk.alt, tk.shift, tk.super,
                                                tk.vkCode)) {
            if (s->page > 0) {
              --s->page;
              s->highlighted = 0;
              updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
            }
            resp.eaten = 1;
            fillFlags(showPopup, preedit);
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
          if (zg::matchesPagingShortcutListWinVk(settings_.pageNextShortcuts, tk.ctrl,
                                                tk.alt, tk.shift, tk.super,
                                                tk.vkCode)) {
            if ((s->page + 1) * pageSize < total) {
              ++s->page;
              s->highlighted = 0;
              updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
            }
            resp.eaten = 1;
            fillFlags(showPopup, preedit);
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
        }
        if ((!s->englishWord.empty() || !rime.input(s->rimeSession).empty()) &&
            !s->assembled.empty()) {
          const std::string& delSpec = settings_.deleteCandidateShortcut;
          bool matchedDelete = false;
          int localIdx = s->highlighted;
          if (delSpec == "both" || delSpec == "ctrl_digits") {
            if (tk.ctrl && !tk.alt && !tk.super && !tk.shift) {
              if (tk.vkCode >= '1' && tk.vkCode <= '9') {
                matchedDelete = true;
                localIdx = static_cast<int>(tk.vkCode - '1');
              } else if (delSpec == "both" && tk.vkCode == VK_DELETE) {
                matchedDelete = true;
              }
            }
          } else if (zg::matchesShortcutWinVk(delSpec, tk.ctrl, tk.alt, tk.shift,
                                              tk.super, tk.vkCode)) {
            matchedDelete = true;
          }
          if (matchedDelete) {
            if (deleteCandidateSlot(*s, localIdx)) {
              updateSessionAndPopup(*s, showPopup, preedit);
            }
            resp.eaten = 1;
            fillFlags(showPopup, preedit);
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
        }
        if (tk.ctrl || tk.alt || tk.super) {
          if (tk.ctrl && !tk.alt && !tk.super && tk.vkCode == VK_BACK &&
              rime.input(s->rimeSession).empty() && s->literals.empty()) {
            // Ctrl+Backspace deletes the whole word just committed -> activate backspace demotion
            s->demote.onBackspaceWholeWord();
            s->smartPunct.onBackspace();
            s->editorContextBefore.clear();
          } else if (!isModifierVk(tk.vkCode)) {
            s->demote.reset();
            s->smartPunct.reset();
            s->editorContextBefore.clear();
            s->editorContextAfter.clear();
          }
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      }

      // 3. Shift key-down (never eaten; tracks tap timing)
      if (tk.isShiftKey) {
        if (s->tapModVk == 0) {
          s->tapModVk = tk.vkCode != 0 ? tk.vkCode : static_cast<uint16_t>(VK_SHIFT);
          s->tapModPressedAt = std::chrono::steady_clock::now();
        } else if (s->tapModVk != tk.vkCode) {
          s->tapModVk = 0;
        }
        fillFlags(hasPopupContent(*s), currentPreedit(*s));
        return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
      }

      s->tapModVk = 0;

      // 4. Configurable composing paging shortcuts (supports bare -, =, ,, ., [, ], PgUp/PgDn, arrows, Tab)
      const std::string input = rime.input(s->rimeSession);
      const bool englishWordNow = !s->englishWord.empty();
      const bool composingNowKey = englishWordNow || !input.empty() || !s->literals.empty();
      const int pageSize = std::max(1, settings_.pageSize);
      const int total = static_cast<int>(s->assembled.size());
      if (composingNowKey) {
        if (zg::matchesPagingShortcutListWinVk(settings_.pagePrevShortcuts, tk.ctrl,
                                              tk.alt, tk.shift, tk.super,
                                              tk.vkCode)) {
          bool showPopup = hasPopupContent(*s);
          std::string preedit = currentPreedit(*s);
          if (s->page > 0) {
            --s->page;
            s->highlighted = 0;
            updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
          }
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
        if (zg::matchesPagingShortcutListWinVk(settings_.pageNextShortcuts, tk.ctrl,
                                              tk.alt, tk.shift, tk.super,
                                              tk.vkCode)) {
          bool showPopup = hasPopupContent(*s);
          std::string preedit = currentPreedit(*s);
          if ((s->page + 1) * pageSize < total) {
            ++s->page;
            s->highlighted = 0;
            updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
          }
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      }

      // 5. Core key dispatch

      zg::KeyInput probe;
      probe.kind = tk.kind;
      probe.sym = tk.sym;
      probe.composing = englishWordNow || !input.empty() || !s->literals.empty();
      probe.onlyLiterals = !englishWordNow && input.empty() && !s->literals.empty();
      probe.englishWordMode = englishWordNow;
      probe.capitalEnglishCompose = settings_.capitalEnglishCompose;
      probe.capsLock = tk.capsLock;
      probe.asciiMode = rime.getOption(s->rimeSession, "ascii_mode");
      probe.hasCandidates = !s->assembled.empty();
      probe.hasNextPage = (s->page + 1) * pageSize < total;
      probe.hasPrevPage = s->page > 0;
      probe.verticalCandidates = isVerticalCandidateList();
      probe.highlightedSlot = s->highlighted;
      probe.shift = tk.shift;
      probe.ctrl = tk.ctrl;
      probe.alt = tk.alt;
      probe.super = tk.super;
      probe.clearOnEmptySpace = wubiSchema_;
      probe.semicolonInCode = (settings_.schema == "zheguang_microsoft");
      probe.apostropheInCode = !zg::isPureWubiSchema(settings_.schema);
      probe.semicolonSelectSecond = wubiSchema_ && settings_.wubiSemicolonSelect;
      probe.apostropheSelectThird = wubiSchema_ && settings_.wubiSemicolonSelect;
      probe.pageCandidateCount = std::min(pageSize, std::max(0, total - s->page * pageSize));

      const zg::KeyDecision decision = zg::decideKey(probe);

      // Capitalized English word mode (Shift+letter while idle in Chinese mode)
      if (decision.action == zg::KeyAction::Compose) {
        char typedLetter = '\0';
        if (tk.sym >= 'A' && tk.sym <= 'Z') {
          typedLetter = static_cast<char>(tk.sym);
        } else if (tk.sym >= 'a' && tk.sym <= 'z') {
          typedLetter = (tk.shift && !tk.capsLock)
                            ? static_cast<char>(tk.sym - 'a' + 'A')
                            : static_cast<char>(tk.sym);
        }
        if (englishWordNow) {
          recordKeySym(tk.sym);
          if (tk.sym == kSymBackSpace) {
            s->englishWord.pop_back();
            s->page = 0;
            s->highlighted = 0;
            bool showPopup = false;
            std::string preedit;
            updateSessionAndPopup(*s, showPopup, preedit);
            resp.eaten = 1;
            fillFlags(showPopup, preedit);
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
          if (typedLetter != '\0') {
            if (s->englishWord.size() < zg::EnglishLearned::kMaxLength) {
              s->englishWord.push_back(typedLetter);
            }
            s->demote.onComposingInput();
            s->smartPunct.onComposingInput();
            s->page = 0;
            s->highlighted = 0;
            bool showPopup = false;
            std::string preedit;
            updateSessionAndPopup(*s, showPopup, preedit);
            resp.eaten = 1;
            fillFlags(showPopup, preedit);
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
        } else if (input.empty() && s->literals.empty() &&
                   settings_.capitalEnglishCompose &&
                   typedLetter >= 'A' && typedLetter <= 'Z') {
          recordKeySym(tk.sym);
          s->englishWord.assign(1, typedLetter);
          s->directEnglish.reset();
          s->demote.onComposingInput();
          s->smartPunct.onComposingInput();
          s->page = 0;
          s->highlighted = 0;
          bool showPopup = false;
          std::string preedit;
          updateSessionAndPopup(*s, showPopup, preedit);
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      }

      // Uppercase literal queueing during Chinese composition only;
      // when not composing and capitalEnglishCompose is off (or CapsLock), decideKey forwards directly.
      const bool composingNow = !input.empty() || !s->literals.empty();
      const bool upperLetter =
          (tk.sym >= 'A' && tk.sym <= 'Z') ||
          (tk.shift && !tk.capsLock && tk.sym >= 'a' && tk.sym <= 'z');
      if (decision.action == zg::KeyAction::Compose && upperLetter &&
          composingNow) {
        zg::Literal lit;
        lit.keys = zg::keyCount(input);
        const char ch = (tk.sym >= 'A' && tk.sym <= 'Z')
                            ? static_cast<char>(tk.sym)
                            : static_cast<char>(tk.sym - 'a' + 'A');
        lit.text.assign(1, ch);
        s->demote.onComposingInput();
        s->smartPunct.onComposingInput();
        s->literals.push_back(std::move(lit));
        recordKeySym(tk.sym);
        s->page = 0;
        s->highlighted = 0;
        bool showPopup = false;
        std::string preedit;
        updateSessionAndPopup(*s, showPopup, preedit);
        resp.eaten = 1;
        fillFlags(showPopup, preedit);
        return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
      }

      // LIFO backspace on queued literal
      if (decision.action == zg::KeyAction::Compose && tk.sym == kSymBackSpace &&
          zg::deletesLiteral(input, s->literals)) {
        s->literals.pop_back();
        recordKeySym(tk.sym);
        s->page = 0;
        s->highlighted = 0;
        bool showPopup = false;
        std::string preedit;
        updateSessionAndPopup(*s, showPopup, preedit);
        resp.eaten = 1;
        fillFlags(showPopup, preedit);
        return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
      }

      switch (decision.action) {
        case zg::KeyAction::Ignore:
        case zg::KeyAction::ForwardAscii: {
          recordKeySym(tk.sym);
          const bool isPriv = zg::AppSceneClassifier::isPrivateScope(
              toCoreScopeFlags(s->inputScopeFlags));
          const std::string editorBeforeKey = s->editorContextBefore;
          if (!probe.composing) {
            if (tk.sym == kSymBackSpace) {
              s->demote.onBackspaceChars(1);
              s->smartPunct.onBackspace();
              s->directEnglish.onBackspace();
              if (ev.surroundingBeforeUTF8.empty() && ev.surroundingAfterUTF8.empty()) {
                popEditorContextChar(*s);
              }
            } else if (!isModifierVk(tk.vkCode)) {
              s->demote.reset();
              if (isPriv) {
                s->directEnglish.reset();
              } else {
                const std::string flushed = s->directEnglish.onKeySym(tk.sym);
                if (!flushed.empty()) {
                  zg::EnglishLearned::instance().learn(flushed);
                }
              }
              if (isNavigationOrEditResetVk(tk.vkCode)) {
                s->editorContextBefore.clear();
                s->editorContextAfter.clear();
              }
            }
          }
          if (!probe.composing && settings_.fullShape &&
              tk.sym >= 0x20 && tk.sym <= 0x7E) {
            const std::string fw =
                zg::toFullWidth(std::string(1, static_cast<char>(tk.sym)));
            resp.commitTextUTF8 = fw;
            s->smartPunct.onTextCommitted(fw);
            recordCommitForSession(s, fw, false);
            resp.eaten = 1;
            fillFlags(false, "");
            return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
          }
          const bool isAsciiAlnumKey =
              (tk.sym >= '0' && tk.sym <= '9') ||
              (tk.sym >= 'a' && tk.sym <= 'z') ||
              (tk.sym >= 'A' && tk.sym <= 'Z');
          if (!probe.composing && !settings_.fullShape && settings_.panguAutoSpace &&
              isAsciiAlnumKey && !isModifierVk(tk.vkCode) && !tk.ctrl && !tk.alt && !tk.super) {
            const std::string chStr(1, static_cast<char>(tk.sym));
            const auto pangu = planPanguAutoSpace(*s, editorBeforeKey, chStr, {});
            if (pangu.leadingSpaceAdded) {
              resp.commitTextUTF8 = pangu.text;
              s->smartPunct.onTextCommitted(pangu.text);
              if (!isPriv) {
                setEditorContextAfterFinalCommit(*s, editorBeforeKey, pangu.text);
              }
              resp.eaten = 1;
              fillFlags(hasPopupContent(*s), currentPreedit(*s));
              return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId,
                                 encodeKeyEventResponse(resp));
            }
          }
          if (!probe.composing && tk.sym != kSymBackSpace && !isModifierVk(tk.vkCode)) {
            if (!isNavigationOrEditResetVk(tk.vkCode) &&
                tk.sym >= 0x20u && tk.sym <= 0x7Eu && !isPriv) {
              updateEditorContextAfterCommit(
                  *s, std::string(1, static_cast<char>(tk.sym)));
            }
            s->smartPunct.onPassThroughKey(tk.sym);
          }
          resp.eaten = 0;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }

        case zg::KeyAction::Swallow:
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));

        case zg::KeyAction::SelectSlot: {
          recordKeySym(tk.sym);
          // Match Linux: when pageSize < 9, digits beyond current page are swallowed rather
          // than secretly selecting an off-page candidate.
          if (decision.slot < pageSize) {
            selectSlot(*s, s->page * pageSize + decision.slot, resp.commitTextUTF8);
          }
          resp.eaten = 1;
          fillFlags(hasPopupContent(*s), currentPreedit(*s));
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }

        case zg::KeyAction::CommitRaw:
          recordKeySym(tk.sym);
          resp.commitTextUTF8 = commitRaw(*s);
          resp.eaten = 1;
          fillFlags(false, "");
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));

        case zg::KeyAction::ClearComposition:
          clearCompositionState(*s);
          popup_->hide();
          resp.eaten = 1;
          fillFlags(false, "");
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));

        case zg::KeyAction::NextPage: {
          ++s->page;
          s->highlighted = 0;
          bool showPopup = false;
          std::string preedit;
          updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }

        case zg::KeyAction::PrevPage: {
          --s->page;
          s->highlighted = 0;
          bool showPopup = false;
          std::string preedit;
          updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true);
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }

        case zg::KeyAction::NextCandidate:
        case zg::KeyAction::PrevCandidate: {
          const int prevPage = s->page;
          zg::CandidateCursor cursor{s->page, s->highlighted};
          const int delta =
              (decision.action == zg::KeyAction::NextCandidate) ? 1 : -1;
          bool showPopup = hasPopupContent(*s);
          std::string preedit = currentPreedit(*s);
          if (zg::moveCandidateCursor(cursor, delta, total, pageSize)) {
            s->page = cursor.page;
            s->highlighted = cursor.highlighted;
            updateSessionAndPopup(*s, showPopup, preedit, /*reuseAssembled=*/true,
                                  /*expandLookahead=*/(s->page != prevPage));
          }
          resp.eaten = 1;
          fillFlags(showPopup, preedit);
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }

        case zg::KeyAction::Punctuation:
          recordKeySym(tk.sym);
          handlePunctuation(*s, tk, ev, resp.commitTextUTF8, resp.cursorBackSteps);
          resp.eaten = 1;
          fillFlags(false, "");
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));

        case zg::KeyAction::Compose: {
          recordKeySym(tk.sym);
          if (tk.sym != kSymBackSpace) {
            s->demote.onComposingInput();
            s->smartPunct.onComposingInput();
          }
          const int mask = tk.shift ? 1 : 0;
          if (rime.processKey(s->rimeSession, static_cast<int>(tk.sym), mask)) {
            const std::string editorBeforeCommit = s->editorContextBefore;
            const std::string editorAfterCommit = s->editorContextAfter;
            const std::string autoCommitted = flushCommit(*s);
            if (!autoCommitted.empty()) {
              cancelSessionGuess(*s);
              clearPicked(*s);
              const std::string finalOut =
                  applyPanguAutoSpace(*s, editorBeforeCommit, autoCommitted, editorAfterCommit);
              setEditorContextAfterFinalCommit(*s, editorBeforeCommit, finalOut);
              s->smartPunct.onTextCommitted(finalOut);
              s->directEnglish.reset();
              s->demote.onNonTopCommit();
              resp.commitTextUTF8 = finalOut;
            }
            s->page = 0;
            s->highlighted = 0;
            bool showPopup = false;
            std::string preedit;
            updateSessionAndPopup(*s, showPopup, preedit);
            resp.eaten = 1;
            fillFlags(showPopup, preedit);
          } else {
            // In Chinese mode when not composing, decideKey routes Backspace to Compose;
            // Rime returns false (unhandled), so track the deleted committed char here.
            if (!probe.composing && tk.sym == kSymBackSpace) {
              s->demote.onBackspaceChars(1);
              s->smartPunct.onBackspace();
              if (ev.surroundingBeforeUTF8.empty() && ev.surroundingAfterUTF8.empty()) {
                popEditorContextChar(*s);
              }
            }
            resp.eaten = 0;
            fillFlags(hasPopupContent(*s), currentPreedit(*s));
          }
          return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
        }
      }
      return encodeFrame(OP_KEY_EVENT, kFlagNone, s->sessionId, encodeKeyEventResponse(resp));
    }

    default:
      return {};  // Unknown opcode -> close malformed client connection
  }
}

uint16_t ServerEngine::effectiveVoiceHoldVk() const {
  if (!settings_.voiceEnabled) {
    return 0u;
  }
  return zg::voiceHoldKeyToWinVk(settings_.voiceHoldKey);
}

uint8_t ServerEngine::currentVoiceHelloFlags() const {
  const bool trackCaret =
      settings_.voiceEnabled &&
      (voiceModeActive_ || voiceState_ == VoiceState::ListeningPtt ||
       voiceState_ == VoiceState::ListeningToggle || voiceState_ == VoiceState::Finishing);
  const bool listening =
      voiceState_ == VoiceState::ArmingKey || voiceState_ == VoiceState::ListeningPtt ||
      voiceState_ == VoiceState::ListeningToggle;
  uint8_t flags = 0;
  if (trackCaret) flags |= zg::ipc::kVoiceFlagTrackCaret;
  if (listening) flags |= zg::ipc::kVoiceFlagListening;
  return flags;
}

void ServerEngine::sendVoiceConfigToSession(const SessionState& s) {
  const uint8_t flags = currentVoiceHelloFlags();
  const uint32_t packed = zg::ipc::packVoiceNotifyLParam(
      effectiveVoiceHoldVk(),
      (flags & zg::ipc::kVoiceFlagTrackCaret) != 0,
      (flags & zg::ipc::kVoiceFlagListening) != 0);
  notifyClient(s, zg::ipc::kNotifyVoiceConfig, packed);
}

void ServerEngine::broadcastVoiceConfigToClients() {
  sessions_.forEach([this](const SessionState& s) { sendVoiceConfigToSession(s); });
}

bool ServerEngine::needsFastVoiceTick() const {
  return voiceState_ != VoiceState::Idle || voiceErrorUntilMs_ > 0;
}

void ServerEngine::syncVoiceTickTimer() {
  const bool want = needsFastVoiceTick();
  if (want != voiceFastTickEnabled_) {
    voiceFastTickEnabled_ = want;
    if (voiceTickWakeCb_) {
      voiceTickWakeCb_(want);
    }
  }
}

void ServerEngine::updateVoiceBallPresentation() {
  if (!voiceBall_) return;

  const SessionState* active = sessions_.find(
      voiceTargetClientSessionId_ != 0 && voiceState_ != VoiceState::Idle
          ? voiceTargetClientSessionId_
          : activeSessionId_);
  const bool hasFocused = (active != nullptr && active->focused);

  VoiceBallView view;
  if (active != nullptr) {
    view.caret = active->caretRect;
    view.hasValidCaret = (active->caretRect.left != 0 || active->caretRect.top != 0 ||
                          active->caretRect.right != 0 || active->caretRect.bottom != 0);
    view.suppressIdleBall = active->clientPopup || active->uiLess;
  }
  view.rms = voiceLastRms_;
  const bool showDraftInCapsule =
      !voiceDraftText_.empty() &&
      (!settings_.embedPreedit || active == nullptr || active->uiLess);
  if (showDraftInCapsule) {
    view.draftTextUTF8 = voiceDraftText_;
  }

  if (voiceState_ == VoiceState::ListeningPtt) {
    view.mode = voiceModelLoading_ ? VoiceBallMode::Loading : VoiceBallMode::ListeningPtt;
    view.hintTextUTF8 = voiceModelLoading_
                            ? "加载模型中…"
                            : (voiceTriggeredByKeyboard_ ? "松手完成 · Esc 取消" : "松手完成 · 移出取消");
  } else if (voiceState_ == VoiceState::ListeningToggle) {
    view.mode = voiceModelLoading_ ? VoiceBallMode::Loading : VoiceBallMode::ListeningToggle;
    view.hintTextUTF8 = voiceModelLoading_ ? "加载模型中…" : "点击完成 · Esc 取消";
  } else if (voiceState_ == VoiceState::Finishing) {
    view.mode = VoiceBallMode::Finishing;
    view.hintTextUTF8 = "识别精校中…";
  } else if (voiceErrorUntilMs_ > 0 && !voiceErrorText_.empty()) {
    view.mode = VoiceBallMode::ErrorNotice;
    view.hintTextUTF8 = voiceErrorText_;
  } else if (settings_.voiceEnabled && voiceModeActive_ && !voiceBallHiddenWhileTyping_ &&
             hasFocused && !view.suppressIdleBall) {
    view.mode = VoiceBallMode::IdleBall;
  } else {
    view.mode = VoiceBallMode::Hidden;
  }

  if (view.mode == VoiceBallMode::Hidden) {
    voiceBall_->hide();
  } else {
    voiceBall_->present(view);
  }
}

void ServerEngine::showVoiceErrorNotice(const std::string& message) {
  voiceErrorText_ = message.empty() ? "语音识别出错，请检查语音设置" : message;
  voiceErrorUntilMs_ = zg::monotonicMs() + 3500;
  syncVoiceTickTimer();
  updateVoiceBallPresentation();
}

void ServerEngine::clearVoicePreeditOnTarget() {
  if (SessionState* s = sessions_.find(voiceTargetClientSessionId_)) {
    if (!s->voicePreeditUTF8.empty()) {
      s->voicePreeditUTF8.clear();
      notifyClient(*s, zg::ipc::kNotifyPendingCommit, 0);
    }
  }
  voiceDraftText_.clear();
}

void ServerEngine::commitVoiceTextToTarget(const std::string& text,
                                           bool clearPreedit,
                                           bool isFinal) {
  SessionState* s = sessions_.find(voiceTargetClientSessionId_);
  if (s == nullptr) {
    s = sessions_.find(activeSessionId_);
  }
  if (s == nullptr) {
    if (clearPreedit) voiceDraftText_.clear();
    if (isFinal) {
      statsSession_.voiceCancel();
      voiceSpeakingEndMs_ = 0;
    }
    return;
  }
  bool changed = false;
  if (clearPreedit) {
    if (!s->voicePreeditUTF8.empty()) {
      s->voicePreeditUTF8.clear();
      changed = true;
    }
    voiceDraftText_.clear();
  }
  if (!text.empty()) {
    const std::string editorBeforeCommit = s->editorContextBefore;
    const std::string editorAfterCommit = s->editorContextAfter;
    const std::string finalText =
        applyPanguAutoSpace(*s, editorBeforeCommit, text, editorAfterCommit);
    s->pendingCommits.push_back(finalText);
    lastActivityMs_ = zg::monotonicMs();
    const bool privateTarget =
        zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s->inputScopeFlags));
    if (!privateTarget) {
      recordCommitForSession(s, text, /*asWord=*/false, /*countInStats=*/false);
      setEditorContextAfterFinalCommit(*s, editorBeforeCommit, finalText);
      s->smartPunct.onTextCommitted(finalText);
      if (settings_.typingTodayEnabled) {
        statsSession_.voiceCommit(text, steadyNowMs(),
                                  settings_.typingTodayEnabled,
                                  isFinal ? voiceSpeakingEndMs_ : 0);
      }
    }
    changed = true;
  }
  if (isFinal) {
    statsSession_.voiceCancel();
    voiceSpeakingEndMs_ = 0;
  }
  if (changed) {
    notifyClient(*s, zg::ipc::kNotifyPendingCommit, 0);
  }
}

SpeechStartConfig ServerEngine::buildSpeechStartConfig(uint64_t sessionId) const {
  SpeechStartConfig cfg;
  cfg.sessionId = sessionId;
  cfg.mode = settings_.voiceEngineMode;
  cfg.offlineMode = settings_.voiceOfflineEngineMode;
  cfg.provider = settings_.voiceProvider;
  cfg.device = settings_.voiceMicDevice;
  cfg.denoise = settings_.voiceDenoiseEnabled;
  cfg.punctuationMode = settings_.voicePunctuationMode;
  cfg.keepPunctuation = settings_.voiceKeepPunctuation;
  cfg.traditional = settings_.traditional;
  cfg.hotwordsEnabled = settings_.voiceHotwordsEnabled;
  cfg.correctionRules = zg::readFile(zg::voiceCorrectionRulesFilePath());
  cfg.onlineProvider = settings_.voiceOnlineProvider;
  cfg.onlineApiKey = settings_.voiceOnlineApiKey;
  cfg.onlineUrl = settings_.voiceOnlineUrl;
  cfg.onlineModel = settings_.voiceOnlineModel;
  cfg.onlineFormat = settings_.voiceOnlineFormat;
  cfg.onlineJsonBody = settings_.voiceOnlineJsonBody;
  cfg.onlineResponsePath = settings_.voiceOnlineResponsePath;
  cfg.onlinePrompt = settings_.voiceOnlinePrompt;
  return cfg;
}

void ServerEngine::syncVoiceModelResidency(bool triggerWarmup) {
  if (!settings_.voiceEnabled) {
    speechBridge_->setIdleTimeoutSec(300);
    speechBridge_->unloadModels();
    return;
  }
  if (settings_.voiceKeepModelResident) {
    if (triggerWarmup && settings_.voiceEngineMode != "online_api") {
      speechBridge_->warmupModels(buildSpeechStartConfig(0), /*idleTimeoutSec=*/0);
    } else {
      speechBridge_->setIdleTimeoutSec(0);
    }
  } else {
    speechBridge_->setIdleTimeoutSec(300);
  }
}

void ServerEngine::startVoiceRecognition(VoiceState targetState,
                                         bool fromKeyboardHold,
                                         uint64_t targetSessionId) {
  if (!settings_.voiceEnabled) {
    return;
  }
  voiceErrorUntilMs_ = 0;
  voiceErrorText_.clear();
  voiceBallHiddenWhileTyping_ = false;
  voiceTriggeredByKeyboard_ = fromKeyboardHold;
  voiceActiveHoldVk_ = fromKeyboardHold ? voiceArmingVk_ : 0;
  voiceArmingVk_ = 0;
  voiceArmingEatenDown_ = false;
  voiceArmingShortCommitChar_ = 0;
  voiceTargetClientSessionId_ =
      targetSessionId != 0 ? targetSessionId : activeSessionId_;
  if (voiceSpeechSessionId_ == 0) {
    voiceSpeechSessionId_ = ++nextVoiceSpeechSessionId_;
  }
  voiceState_ = targetState;
  voiceModelLoading_ = true;
  voiceLastRms_ = 0.0f;
  voiceDraftText_.clear();
  voiceCommittedAnySegment_ = false;
  voiceStateSinceMs_ = zg::monotonicMs();
  voiceSpeakingEndMs_ = 0;
  voiceLastKeyGuardCheckMs_ = voiceStateSinceMs_;

  // Hide candidate popup if any, and clear pending pinyin composition cleanly
  if (SessionState* s = sessions_.find(voiceTargetClientSessionId_)) {
    if (!s->englishWord.empty() ||
        (s->rimeSession != 0 && !zg::RimeEngine::instance().input(s->rimeSession).empty()) ||
        !s->literals.empty()) {
      std::string committed = commitComposing(*s);
      clearCompositionState(*s);
      if (!committed.empty()) {
        s->pendingCommits.push_back(std::move(committed));
        notifyClient(*s, zg::ipc::kNotifyPendingCommit, 0);
      }
    }
    const bool privateTarget =
        zg::AppSceneClassifier::isPrivateScope(toCoreScopeFlags(s->inputScopeFlags));
    if (!privateTarget) {
      statsSession_.voiceStart(steadyNowMs());
    } else {
      statsSession_.voiceCancel();
    }
  } else {
    statsSession_.voiceStart(steadyNowMs());
  }
  popup_->hide();

  if (zg::WordPairs::instance().hasPendingFlush()) {
    zg::WordPairs::instance().flush(/*force=*/true);
  }
  speechBridge_->setIdleTimeoutSec(settings_.voiceKeepModelResident ? 0 : 300);
  speechBridge_->start(buildSpeechStartConfig(voiceSpeechSessionId_));
  syncVoiceTickTimer();
  broadcastVoiceConfigToClients();
  updateVoiceBallPresentation();
}

void ServerEngine::finishVoiceListening() {
  if (voiceState_ != VoiceState::ListeningPtt &&
      voiceState_ != VoiceState::ListeningToggle) {
    return;
  }
  voiceState_ = VoiceState::Finishing;
  voiceModelLoading_ = false;
  voiceActiveHoldVk_ = 0;
  voiceTriggeredByKeyboard_ = false;
  voiceStateSinceMs_ = zg::monotonicMs();
  voiceSpeakingEndMs_ = steadyNowMs();
  speechBridge_->stop(voiceSpeechSessionId_);
  syncVoiceTickTimer();
  broadcastVoiceConfigToClients();
  updateVoiceBallPresentation();
}

void ServerEngine::cancelVoiceListening(bool clearError) {
  const uint64_t sid = voiceSpeechSessionId_;
  const bool wasBusy = (voiceState_ != VoiceState::Idle);
  voiceState_ = VoiceState::Idle;
  voiceModelLoading_ = false;
  voiceTriggeredByKeyboard_ = false;
  voiceArmingVk_ = 0;
  voiceActiveHoldVk_ = 0;
  voiceArmingEatenDown_ = false;
  voiceArmingShortCommitChar_ = 0;
  voiceLastRms_ = 0.0f;
  voiceSpeechSessionId_ = 0;
  voiceCommittedAnySegment_ = false;
  voiceSpeakingEndMs_ = 0;
  statsSession_.voiceCancel();
  if (clearError) {
    voiceErrorUntilMs_ = 0;
    voiceErrorText_.clear();
  }
  clearVoicePreeditOnTarget();
  if (wasBusy && sid != 0) {
    speechBridge_->cancel(sid);
  }
  syncVoiceTickTimer();
  broadcastVoiceConfigToClients();
  updateVoiceBallPresentation();
}

void ServerEngine::toggleVoiceMode() {
  setVoiceModeActive(!voiceModeActive_);
}

void ServerEngine::setVoiceModeActive(bool active) {
  if (!settings_.voiceEnabled) {
    active = false;
  }
  if (voiceModeActive_ == active && !voiceBallHiddenWhileTyping_) {
    return;
  }
  voiceModeActive_ = active;
  voiceBallHiddenWhileTyping_ = false;
  if (!active && voiceState_ != VoiceState::Idle) {
    cancelVoiceListening(/*clearError=*/true);
  }
  publishTrayMenuState();
  broadcastVoiceConfigToClients();
  updateVoiceBallPresentation();
}

void ServerEngine::onVoiceTick() {
  const int64_t now = zg::monotonicMs();
  if (voiceErrorUntilMs_ > 0 && now >= voiceErrorUntilMs_) {
    voiceErrorUntilMs_ = 0;
    voiceErrorText_.clear();
    syncVoiceTickTimer();
    updateVoiceBallPresentation();
  }

  if (voiceState_ == VoiceState::ArmingKey) {
    if (asyncKeyDownCheck_ && voiceArmingVk_ != 0 &&
        (now - voiceArmingStartMs_) >= 60 &&
        !asyncKeyDownCheck_(voiceArmingVk_)) {
      // Physical key already released (missed KeyUp) -> abort arming cleanly.
      speechBridge_->cancel(voiceSpeechSessionId_);
      voiceState_ = VoiceState::Idle;
      voiceArmingVk_ = 0;
      voiceArmingEatenDown_ = false;
      voiceArmingShortCommitChar_ = 0;
      voiceSpeechSessionId_ = 0;
      syncVoiceTickTimer();
      broadcastVoiceConfigToClients();
      updateVoiceBallPresentation();
      return;
    }
    if ((now - voiceArmingStartMs_) >= settings_.voiceHoldThresholdMs) {
      startVoiceRecognition(VoiceState::ListeningPtt, /*fromKeyboardHold=*/true,
                            voiceTargetClientSessionId_);
    }
    return;
  }

  if (voiceState_ == VoiceState::ListeningPtt && voiceTriggeredByKeyboard_ &&
      voiceActiveHoldVk_ != 0 && asyncKeyDownCheck_) {
    if ((now - voiceLastKeyGuardCheckMs_) >= 100) {
      voiceLastKeyGuardCheckMs_ = now;
      if (!asyncKeyDownCheck_(voiceActiveHoldVk_)) {
        // Anti-stuck KeyUp fallback: key was released while focus moved / UAC popped up.
        finishVoiceListening();
      }
    }
    return;
  }

  if (voiceState_ == VoiceState::Finishing) {
    // Allow up to 35 s for whole-utterance CPU offline refine (e.g. Qwen3-ASR on a long dictation).
    if ((now - voiceStateSinceMs_) >= 35000) {
      const uint64_t timedOutSid = voiceSpeechSessionId_;
      std::string fallback = voiceDraftText_;
      if (voiceCommittedAnySegment_ && !fallback.empty() &&
          settings_.voicePunctuationMode == "space" && fallback.front() != ' ') {
        fallback.insert(fallback.begin(), ' ');
      }
      voiceState_ = VoiceState::Idle;
      voiceSpeechSessionId_ = 0;
      voiceLastRms_ = 0.0f;
      voiceCommittedAnySegment_ = false;
      if (timedOutSid != 0) {
        speechBridge_->cancel(timedOutSid);
      }
      commitVoiceTextToTarget(fallback, /*clearPreedit=*/true, /*isFinal=*/true);
      syncVoiceTickTimer();
      broadcastVoiceConfigToClients();
      updateVoiceBallPresentation();
    }
  }
}

void ServerEngine::onSpeechEvent(const SpeechEvent& ev) {
  if (ev.sessionId != 0 && voiceSpeechSessionId_ != 0 &&
      ev.sessionId != voiceSpeechSessionId_) {
    return;
  }
  auto refreshVoiceStatsStartIfReady = [this]() {
    if (!voiceCommittedAnySegment_ && voiceDraftText_.empty() &&
        (voiceState_ == VoiceState::ListeningPtt ||
         voiceState_ == VoiceState::ListeningToggle)) {
      const SessionState* s = sessions_.find(voiceTargetClientSessionId_);
      if (s == nullptr) {
        s = sessions_.find(activeSessionId_);
      }
      const bool privateTarget =
          s != nullptr && zg::AppSceneClassifier::isPrivateScope(
                              toCoreScopeFlags(s->inputScopeFlags));
      if (!privateTarget) {
        statsSession_.voiceStart(steadyNowMs());
      } else {
        statsSession_.voiceCancel();
      }
    }
  };
  switch (ev.kind) {
    case SpeechEventKind::Ready: {
      const bool wasLoading = voiceModelLoading_;
      voiceModelLoading_ = false;
      if (wasLoading) {
        refreshVoiceStatsStartIfReady();
      }
      updateVoiceBallPresentation();
      break;
    }
    case SpeechEventKind::State:
      if (ev.text == "loading") {
        voiceModelLoading_ = true;
      } else if (ev.text == "listening") {
        const bool wasLoading = voiceModelLoading_;
        voiceModelLoading_ = false;
        if (wasLoading) {
          refreshVoiceStatsStartIfReady();
        }
      }
      updateVoiceBallPresentation();
      break;
    case SpeechEventKind::Amplitude:
      if (voiceState_ == VoiceState::ListeningPtt ||
          voiceState_ == VoiceState::ListeningToggle) {
        voiceLastRms_ = ev.rms;
        updateVoiceBallPresentation();
      }
      break;
    case SpeechEventKind::Partial:
      if (voiceState_ == VoiceState::ListeningPtt ||
          voiceState_ == VoiceState::ListeningToggle ||
          voiceState_ == VoiceState::Finishing) {
        voiceModelLoading_ = false;
        voiceDraftText_ = ev.text;
        if (SessionState* s = sessions_.find(voiceTargetClientSessionId_)) {
          if (settings_.embedPreedit && !s->uiLess) {
            if (s->voicePreeditUTF8 != ev.text) {
              s->voicePreeditUTF8 = ev.text;
              notifyClient(*s, zg::ipc::kNotifyPendingCommit, 0);
            }
          }
        }
        updateVoiceBallPresentation();
      }
      break;
    case SpeechEventKind::SegmentFinal:
      if (voiceState_ != VoiceState::Idle) {
        if (!ev.text.empty()) {
          voiceCommittedAnySegment_ = true;
        }
        commitVoiceTextToTarget(ev.text, /*clearPreedit=*/true, /*isFinal=*/false);
        updateVoiceBallPresentation();
      }
      break;
    case SpeechEventKind::Final:
      if (voiceState_ != VoiceState::Idle) {
        voiceState_ = VoiceState::Idle;
        voiceModelLoading_ = false;
        voiceTriggeredByKeyboard_ = false;
        voiceActiveHoldVk_ = 0;
        voiceLastRms_ = 0.0f;
        voiceSpeechSessionId_ = 0;
        voiceCommittedAnySegment_ = false;
        commitVoiceTextToTarget(ev.text, /*clearPreedit=*/true, /*isFinal=*/true);
        syncVoiceTickTimer();
        broadcastVoiceConfigToClients();
        updateVoiceBallPresentation();
      }
      break;
    case SpeechEventKind::Cancelled:
      if (voiceState_ != VoiceState::Idle) {
        voiceState_ = VoiceState::Idle;
        voiceModelLoading_ = false;
        voiceTriggeredByKeyboard_ = false;
        voiceActiveHoldVk_ = 0;
        voiceLastRms_ = 0.0f;
        voiceSpeechSessionId_ = 0;
        voiceCommittedAnySegment_ = false;
        voiceSpeakingEndMs_ = 0;
        statsSession_.voiceCancel();
        clearVoicePreeditOnTarget();
        syncVoiceTickTimer();
        broadcastVoiceConfigToClients();
        updateVoiceBallPresentation();
      }
      break;
    case SpeechEventKind::Error:
      voiceState_ = VoiceState::Idle;
      voiceModelLoading_ = false;
      voiceTriggeredByKeyboard_ = false;
      voiceActiveHoldVk_ = 0;
      voiceLastRms_ = 0.0f;
      voiceSpeechSessionId_ = 0;
      voiceCommittedAnySegment_ = false;
      voiceSpeakingEndMs_ = 0;
      statsSession_.voiceCancel();
      clearVoicePreeditOnTarget();
      broadcastVoiceConfigToClients();
      showVoiceErrorNotice(ev.text);
      break;
  }
}

void ServerEngine::onVoiceBallPressDown() {
  if (!settings_.voiceEnabled || voiceState_ != VoiceState::Idle) return;
  voiceSpeechSessionId_ = ++nextVoiceSpeechSessionId_;
  voiceTargetClientSessionId_ = activeSessionId_;
  speechBridge_->prewarm(voiceSpeechSessionId_, settings_.voiceMicDevice);
}

void ServerEngine::onVoiceBallPressCancelled() {
  if (voiceState_ == VoiceState::Idle && voiceSpeechSessionId_ != 0) {
    const uint64_t sid = voiceSpeechSessionId_;
    voiceSpeechSessionId_ = 0;
    speechBridge_->cancel(sid);
  }
}

void ServerEngine::onVoiceBallShortClick() {
  if (!settings_.voiceEnabled) return;
  if (voiceState_ == VoiceState::Idle) {
    startVoiceRecognition(VoiceState::ListeningToggle, /*fromKeyboardHold=*/false,
                          activeSessionId_);
  } else if (voiceState_ == VoiceState::ListeningToggle) {
    finishVoiceListening();
  }
}

void ServerEngine::onVoiceBallHoldStart() {
  if (!settings_.voiceEnabled || voiceState_ != VoiceState::Idle) return;
  startVoiceRecognition(VoiceState::ListeningPtt, /*fromKeyboardHold=*/false,
                        activeSessionId_);
}

void ServerEngine::onVoiceBallHoldRelease(bool cancelled) {
  if (voiceState_ != VoiceState::ListeningPtt) return;
  if (cancelled) {
    cancelVoiceListening(/*clearError=*/true);
  } else {
    finishVoiceListening();
  }
}

void ServerEngine::onVoiceBallFinishClick() {
  finishVoiceListening();
}

void ServerEngine::onVoiceBallCancelClick() {
  cancelVoiceListening(/*clearError=*/true);
}

void ServerEngine::onVoiceBallExitModeClick() {
  setVoiceModeActive(false);
}

void ServerEngine::onVoiceBallOpenSettingsClick() {
  voiceErrorUntilMs_ = 0;
  voiceErrorText_.clear();
  updateVoiceBallPresentation();
  if (openVoiceSettingsCb_) {
    openVoiceSettingsCb_();
  }
}

}  // namespace zg::server
