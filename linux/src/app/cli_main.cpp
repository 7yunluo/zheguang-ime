// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 命令行驱动：部署、列方案、按一串按键取候选，用来在桌面上验证候选与智能输入。
#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>
#endif

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <set>
#include <string>
#include <vector>

#include "core/contextual_regret.h"
#include "core/correction.h"
#include "core/english_learned.h"
#include "core/fuzzy.h"
#include "core/grammar_model.h"
#include "core/han_variant.h"
#include "core/npu_runtime.h"
#include "core/paths.h"
#include "core/pipeline.h"
#include "core/punctuation.h"
#include "core/schema_kind.h"
#include "core/session_topic_cache.h"
#include "core/settings.h"
#include "core/shortcut.h"
#include "core/syllable.h"
#include "core/text.h"
#include "core/typing_stats.h"
#include "core/user_words.h"
#include "core/word_pairs.h"
#include "engine/rime_engine.h"

namespace {

struct CliTypeOverrides {
  std::string editorContext;
  std::string rightContext;
  std::string appId;
  bool enableSmartHelpers = true;
  int mixedOverride = -1;   // -1: follow settings, 0: off, 1: on
  int abbrevOverride = -1;  // -1: follow settings, 0: off, 1: on
};

bool g_raw = false;

int keysymOf(const std::string &token) {
  if (token.size() == 1) {
    return static_cast<unsigned char>(token[0]);
  }
  if (token == "space") return 0x20;
  if (token == "Return") return 0xFF0D;
  if (token == "BackSpace") return 0xFF08;
  if (token == "Escape") return 0xFF1B;
  if (token == "Tab") return 0xFF09;
  if (token == "Up") return 0xFF52;
  if (token == "Down") return 0xFF54;
  if (token == "Left") return 0xFF51;
  if (token == "Right") return 0xFF53;
  if (token == "Page_Up") return 0xFF55;
  if (token == "Page_Down") return 0xFF56;
  return 0;
}

zg::Candidates toCandidates(const zg::RimeSnapshot &snapshot) {
  zg::Candidates result;
  result.reserve(snapshot.candidates.size());
  for (const auto &item : snapshot.candidates) {
    zg::Candidate candidate;
    candidate.text = item.text;
    candidate.comment = item.comment;
    candidate.index = item.index;
    candidate.corrected = item.correctedConsumed > 0;
    candidate.correctedConsumed = item.correctedConsumed;
    result.push_back(std::move(candidate));
  }
  return result;
}

/** 独立会话，用来探测某个编码的候选（纠错用），不打扰正在打的会话。 */
class Probe {
 public:
  explicit Probe(std::string schema, bool traditional = false)
      : schema_(std::move(schema)), traditional_(traditional) {}
  ~Probe() {
    if (session_ != 0) {
      zg::RimeEngine::instance().destroySession(session_);
    }
  }

  zg::Candidates operator()(const std::string &code) {
    auto &engine = zg::RimeEngine::instance();
    if (session_ == 0) {
      session_ = engine.createSession();
      if (session_ != 0) {
        engine.selectSchema(session_, schema_);
        engine.setOption(session_, "ascii_mode", false);
        engine.setOption(session_, "traditional", traditional_);
        engine.setProperty(session_, "zg_neighbors", "");
        engine.setProperty(session_, "zg_neighbor_weights", "");
        engine.setProperty(session_, "zg_typo_flags", "");
        engine.setProperty(session_, "zg_typo_lead", "");
      }
    }
    if (session_ == 0) {
      return {};
    }
    engine.clearComposition(session_);
    for (char ch : code) {
      engine.processKey(session_, static_cast<unsigned char>(ch), 0);
    }
    auto result = toCandidates(engine.snapshot(session_, 12));
    engine.clearComposition(session_);
    return result;
  }

 private:
  std::string schema_;
  bool traditional_ = false;
  int64_t session_ = 0;
};

zg::AssembleOptions optionsOf(const zg::Settings &settings,
                              const std::string &schema, bool doublePinyin,
                              const std::string &input,
                              const CliTypeOverrides &overrides = {}) {
  zg::AssembleOptions options;
  options.doublePinyin = doublePinyin;
  options.enableAbbreviation = (overrides.abbrevOverride >= 0)
                                   ? (overrides.abbrevOverride != 0)
                                   : settings.abbrevEnabledFor(doublePinyin);
  options.correction = settings.correction;
  options.neighbor = settings.neighbor;
  options.transposition = settings.transposition;
  options.extra = settings.extra;
  options.omission = settings.omission;
  options.correctionStrength = settings.correctionStrength;
  options.rareChars = settings.rareChars;
  options.mixed = (overrides.mixedOverride >= 0) ? (overrides.mixedOverride != 0)
                                                 : settings.mixedInput;
  options.mixedPinyinValid =
      doublePinyin ? zg::readsDoublePinyin(input, schema)
                   : zg::strictPinyinSplits(zg::asciiLetters(input));
  options.precedingContext = zg::WordPairs::instance().activeRecentContext();
  options.editorContext = overrides.editorContext;
  options.rightContext = overrides.rightContext;
  options.appId = overrides.appId;
  options.enableSmartHelpers = overrides.enableSmartHelpers;
  options.allowZeroContextNBest = true;
  options.blocked.insert(settings.blockedWords.begin(),
                         settings.blockedWords.end());
  return options;
}

zg::Candidates assembleSnapshot(const zg::Settings &settings,
                                const std::string &schema,
                                const zg::RimeSnapshot &snapshot,
                                const std::string &input,
                                const std::string &preedit,
                                const zg::ProbeFn &probe,
                                const CliTypeOverrides &overrides = {}) {
  const bool doublePinyin = zg::isDoublePinyinSchema(schema);
  const bool wubi = zg::isWubiSchema(schema);
  zg::AssembleOptions options =
      optionsOf(settings, schema, doublePinyin, input, overrides);
  // 用户词置顶：按气泡里还没选的那段编码查，已选的字不能算进去
  const std::set<std::string> fuzzyIds =
      (!wubi && settings.fuzzyEnabled) ? settings.fuzzyRules
                                       : std::set<std::string>{};
  const std::string activeCode = zg::appendedCode(preedit, input);
  options.hasNativeCorrection = !wubi && snapshot.hasNativeCorrection;
  options.schema = schema;
  options.uncommittedInput = activeCode;
  options.fuzzyRules = fuzzyIds;
  options.priorityWords.clear();
  options.learnedCandidates.clear();
  if (!wubi) {
    const auto priorityEntries = zg::UserWords::instance().priorityEntriesFor(
        activeCode, schema, fuzzyIds);
    for (const auto &entry : priorityEntries) {
      if (entry.manual) {
        options.priorityWords.push_back(entry.word);
      } else {
        options.learnedCandidates.push_back(
            {entry.word, entry.count, entry.recentAt, entry.personalScore,
             entry.exactMatch});
      }
    }
    if (options.mixed) {
      options.learnedEnglish = zg::EnglishLearned::instance().candidates(
          zg::asciiLetters(activeCode));
    }
  }
  return zg::assemble(toCandidates(snapshot), input, options, probe);
}

void printItems(const zg::Candidates &items, const std::string &label,
                const std::string &preedit) {
  std::printf("[%s] preedit=\"%s\" %zu 条\n", label.c_str(), preedit.c_str(),
              items.size());
  size_t slot = 1;
  for (const auto &item : items) {
    std::printf("   %zu. %s%s%s%s\n", slot, item.text.c_str(),
                item.comment.empty() ? "" : "  —  ", item.comment.c_str(),
                item.rare ? "  (生僻)" : "");
    ++slot;
  }
}

#ifdef _WIN32
std::string wideToUtf8(const wchar_t *wide) {
  if (wide == nullptr || *wide == L'\0') {
    return {};
  }
  const int needed = WideCharToMultiByte(CP_UTF8, 0, wide, -1, nullptr, 0,
                                         nullptr, nullptr);
  if (needed <= 1) {
    return {};
  }
  std::string out(static_cast<size_t>(needed - 1), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide, -1, out.data(), needed, nullptr,
                      nullptr);
  return out;
}
#endif

}  // namespace

int main(int argc, char **argv) {
#ifdef _WIN32
  SetConsoleOutputCP(CP_UTF8);
  SetConsoleCP(CP_UTF8);
  std::vector<std::string> utf8ArgsStorage;
  std::vector<char *> utf8Argv;
  int wargc = 0;
  if (LPWSTR *wargv = CommandLineToArgvW(GetCommandLineW(), &wargc)) {
    utf8ArgsStorage.reserve(static_cast<size_t>(wargc));
    utf8Argv.reserve(static_cast<size_t>(wargc));
    for (int i = 0; i < wargc; ++i) {
      utf8ArgsStorage.push_back(wideToUtf8(wargv[i]));
    }
    LocalFree(wargv);
    for (auto &s : utf8ArgsStorage) {
      utf8Argv.push_back(s.data());
    }
    argc = wargc;
    argv = utf8Argv.data();
  }
#endif
  // NPU 探测/编译/测速/清缓存子命令独立于 librime，直接快速执行。
  if (argc >= 2) {
    const std::string preCmd = argv[1];
    if (preCmd == "npu-probe") {
      bool asJson = false;
      for (int i = 2; i < argc; ++i) {
        if (std::strcmp(argv[i], "--json") == 0) asJson = true;
      }
      const auto probe = zg::npu::probeDesktopAccelerators();
      if (asJson) {
        std::printf("%s", zg::npu::desktopAcceleratorProbeToJson(probe).c_str());
      } else {
        std::printf("platform       : %s\n", probe.platform.c_str());
        std::printf("onnxruntime    : %s (API v%u)\n",
                    probe.ortVersion.empty() ? "not found" : probe.ortVersion.c_str(),
                    probe.ortApiVersion);
        std::printf("npu            : %s (%s, driver=%s)\n",
                    probe.npuDetected ? "detected" : "none",
                    probe.npuName.empty() ? "-" : probe.npuName.c_str(),
                    probe.driverVersion.empty() ? "-" : probe.driverVersion.c_str());
        std::printf("ep_user_dir    : %s\n", probe.epUserDir.c_str());
        std::printf("cache_dir      : %s\n", probe.cacheDir.c_str());
        std::printf("providers (%zu):\n", probe.providers.size());
        for (const auto &p : probe.providers) {
          std::printf("  - %-12s %-30s [%s/%s] src=%s avail=%s cert=%s path=%s\n",
                      p.id.c_str(), p.epName.c_str(), p.deviceType.c_str(),
                      p.vendor.c_str(), p.source.c_str(),
                      p.available ? "yes" : "no", p.certified ? "yes" : "no",
                      (p.resolvedLibraryPath.empty() ? p.libraryPath : p.resolvedLibraryPath).c_str());
        }
        auto printSlot = [](const char *label, const zg::npu::ModelProbeEntry &m) {
          std::printf("model.%-8s : %s format=%s npu_compat=%s active=%s cache=%s reason=%s\n",
                      label, m.installed ? m.modelName.c_str() : "(not installed)",
                      m.format.c_str(), m.npuCompatible ? "yes" : "no",
                      m.activeProvider.c_str(), m.cacheStatus.c_str(),
                      m.reason.c_str());
        };
        printSlot("reranker", probe.reranker);
        printSlot("guess", probe.guess);
        printSlot("speech", probe.speech);
      }
      return 0;
    }
    if (preCmd == "npu-compile") {
      std::string modelPath;
      std::string ep = "auto";
      std::string cacheDir;
      bool skipBench = false;
      for (int i = 2; i < argc; ++i) {
        if (std::strcmp(argv[i], "--model") == 0 && i + 1 < argc) {
          modelPath = argv[++i];
        } else if (std::strcmp(argv[i], "--ep") == 0 && i + 1 < argc) {
          ep = argv[++i];
        } else if (std::strcmp(argv[i], "--cache-dir") == 0 && i + 1 < argc) {
          cacheDir = argv[++i];
        } else if (std::strcmp(argv[i], "--skip-bench") == 0) {
          skipBench = true;
        }
      }
      if (modelPath.empty()) {
        std::fprintf(stderr,
                     "用法: zheguang-cli npu-compile --model <path> [--ep auto|npu|vitisai|openvino|qnn] [--cache-dir <dir>] [--skip-bench]\n");
        return 2;
      }
      const auto r = zg::npu::compileModelToEpContext(modelPath, ep, cacheDir, skipBench);
      std::printf("status=%s ep=%s compile_ms=%.1f cpu_ms=%.2f npu_ms=%.2f max_abs_diff=%.6f context=%s reason=%s\n",
                  zg::npu::cacheStatusToString(r.manifest.status).c_str(),
                  r.manifest.epName.c_str(), r.manifest.compileMs,
                  r.manifest.cpuMs, r.manifest.npuMs, r.manifest.maxAbsDiff,
                  r.manifest.contextModel.c_str(),
                  (r.error.empty() ? r.manifest.reason : r.error).c_str());
      return r.ok ? 0 : 1;
    }
    if (preCmd == "npu-bench") {
      std::string modelPath;
      std::string ep = "cpu";
      std::string cacheDir;
      int iters = 20;
      int warmup = 5;
      for (int i = 2; i < argc; ++i) {
        if (std::strcmp(argv[i], "--model") == 0 && i + 1 < argc) {
          modelPath = argv[++i];
        } else if (std::strcmp(argv[i], "--ep") == 0 && i + 1 < argc) {
          ep = argv[++i];
        } else if (std::strcmp(argv[i], "--cache-dir") == 0 && i + 1 < argc) {
          cacheDir = argv[++i];
        } else if (std::strcmp(argv[i], "--iters") == 0 && i + 1 < argc) {
          iters = std::atoi(argv[++i]);
        } else if (std::strcmp(argv[i], "--warmup") == 0 && i + 1 < argc) {
          warmup = std::atoi(argv[++i]);
        }
      }
      if (modelPath.empty()) {
        std::fprintf(stderr,
                     "用法: zheguang-cli npu-bench --model <path> [--ep cpu|auto|npu|vitisai|...] [--iters 20] [--warmup 5] [--cache-dir <dir>]\n");
        return 2;
      }
      const auto r = zg::npu::benchmarkModel(modelPath, ep, iters, warmup, cacheDir);
      if (!r.ok) {
        std::fprintf(stderr, "npu-bench failed: %s\n", r.error.c_str());
        return 1;
      }
      std::printf("ep=%s create_ms=%.1f first_ms=%.2f median_ms=%.2f p95_ms=%.2f min_ms=%.2f\n",
                  r.epUsed.c_str(), r.createMs, r.firstRunMs, r.medianMs, r.p95Ms, r.minMs);
      return 0;
    }
    if (preCmd == "npu-clear-cache") {
      std::string cacheDir;
      for (int i = 2; i < argc; ++i) {
        if (std::strcmp(argv[i], "--cache-dir") == 0 && i + 1 < argc) {
          cacheDir = argv[++i];
        }
      }
      const bool ok = zg::npu::clearNpuCache(cacheDir);
      std::printf("npu-clear-cache: %s\n", ok ? "ok" : "failed");
      return ok ? 0 : 1;
    }
  }

  zg::ensureDir(zg::userDir());
  if (!zg::RimeEngine::instance().initialize(zg::sharedDir(), zg::userDir())) {
    std::fprintf(stderr, "librime 初始化失败：%s\n",
                 zg::RimeEngine::instance().failure().c_str());
    return 1;
  }
  zg::preparePipeline(zg::dataDir(), zg::sharedDir());
  if (argc < 2) {
    std::printf(
        "用法: zheguang-cli <doctor|deploy|schemas|type|config|punct|option|stats|npu-probe|npu-compile|npu-bench|npu-clear-cache>\n");
    return 2;
  }
  const std::string command = argv[1];
  auto &engine = zg::RimeEngine::instance();
  zg::Settings settings = zg::Settings::load();
  const auto activeGrammar =
      zg::resolveActiveGrammarPatch(settings, zg::userDir());
  engine.setExternalGrammarActive(activeGrammar.has_value());

  if (command == "stats") {
    const zg::TypingStatsRepository repo(zg::typingStatsDir());
    if (argc > 2 && std::strcmp(argv[2], "clear") == 0) {
      repo.clear();
      std::printf("stats: cleared\n");
      return 0;
    }
    const std::string date =
        argc > 2 ? std::string(argv[2]) : zg::TypingStatsSession::defaultToday();
    const zg::TypingStats today = repo.read(date);
    const int totalChars = repo.totalCommitted();
    const zg::TypingLevelProgress level = zg::TypingLevelProgress::of(totalChars);
    std::printf("等级   : Lv.%d %s（累计 %d 字，当前级 %d/%d）\n", level.number,
                level.title.c_str(), level.chars, level.intoLevel, level.span);
    std::printf("日期   : %s\n", date.c_str());
    std::printf("今日   : %d 字 · %d 字/分 · 按键 %d 次 · 退格 %d 次 · 上屏 %d 次\n",
                today.committed, today.charsPerMinute(), today.keystrokes,
                today.deletes, today.commits);
    const auto topKeys = today.topKeys(5);
    if (!topKeys.empty()) {
      std::printf("高频键 :");
      for (const auto &kv : topKeys) {
        std::printf(" %s(%d)", kv.first.c_str(), kv.second);
      }
      std::printf("\n");
    }
    const auto topWords = today.topWords(5);
    if (!topWords.empty()) {
      std::printf("高频词 :");
      for (const auto &kv : topWords) {
        std::printf(" %s(%d)", kv.first.c_str(), kv.second);
      }
      std::printf("\n");
    }
    const auto topTypos = today.topTypos(5);
    if (!topTypos.empty()) {
      std::printf("改错   :");
      for (const auto &kv : topTypos) {
        std::printf(" %s->%s(%d)", kv.first.typed.c_str(),
                    kv.first.intended.c_str(), kv.second);
      }
      std::printf("\n");
    }
    return 0;
  }

  if (command == "doctor") {
    std::printf("home   : %s\n", zg::homeDir().c_str());
    std::printf("shared : %s\n", zg::sharedDir().c_str());
    std::printf("user   : %s\n", zg::userDir().c_str());
    std::printf("data   : %s\n", zg::dataDir().c_str());
    std::printf("grammar: %s (%s)\n", settings.grammarModel.c_str(),
                activeGrammar.has_value() ? activeGrammar->language.c_str()
                                          : "builtin:zh-moqi");
    for (const auto &schema : engine.schemas()) {
      std::printf("schema : %s\n", schema.c_str());
    }
    return 0;
  }
  if (command == "deploy") {
    const std::set<std::string> effectiveFuzzy =
        settings.fuzzyEnabled ? settings.fuzzyRules : std::set<std::string>();
    const zg::SchemaAbbrevOptions abbrev{settings.fullPinyinAbbrev,
                                         settings.doublePinyinAbbrev};
    const auto patchRes = zg::writeSchemaPatches(
        zg::sharedDir(), zg::userDir(), effectiveFuzzy, activeGrammar, abbrev);
    const auto wubiPatchRes =
        zg::writeWubiSchemaPatches(zg::sharedDir(), zg::userDir(), settings);
    const bool full = (argc > 2 && std::strcmp(argv[2], "--full") == 0) ||
                      patchRes.anyChanged || patchRes.anyDeleted ||
                      wubiPatchRes.anyChanged || wubiPatchRes.anyDeleted;
    const bool ok = engine.deploy(full);
    std::printf("deploy: %s\n", ok ? "ok" : "failed");
    return ok ? 0 : 1;
  }
  if (command == "schemas") {
    for (const auto &schema : engine.schemas()) {
      std::printf("%s\n", schema.c_str());
    }
    return 0;
  }
  if (command == "punct") {
    if (argc < 3) {
      std::fprintf(stderr, "用法: zheguang-cli punct <半角标点>\n");
      return 2;
    }
    const std::string text = zg::convertPunctuation(argv[2], true);
    const std::string closing = zg::closingPunctOf(text);
    std::printf("中文标点：%s\n成对标点：%s\n", text.c_str(),
                closing.empty() ? "（无）" : (text + closing).c_str());
    return 0;
  }
  if (command == "config") {
    bool changed = false;
    bool patchChanged = false;
    bool wubiPatchChanged = false;
    for (int i = 2; i < argc; ++i) {
      const std::string arg = argv[i];
      const size_t eq = arg.find('=');
      if (eq == std::string::npos) {
        continue;
      }
      const std::string key = arg.substr(0, eq);
      const std::string value = arg.substr(eq + 1);
      const bool on =
          value == "true" || value == "1" || value == "on" || value == "yes";
      if (key == "schema") {
        settings.schema = value;
        if (zg::isDoublePinyinSchema(value)) {
          settings.lastDoubleSchema = value;
        } else if (zg::isWubiSchema(value)) {
          settings.lastWubiSchema = value;
        }
      } else if (key == "last_double_schema") {
        if (zg::isDoublePinyinSchema(value)) {
          settings.lastDoubleSchema = value;
        }
      } else if (key == "last_wubi_schema") {
        if (zg::isWubiSchema(value)) {
          settings.lastWubiSchema = value;
        }
      } else if (key == "wubi_auto_select") {
        settings.wubiAutoSelect = on;
        wubiPatchChanged = true;
      } else if (key == "wubi_auto_clear") {
        settings.wubiAutoClear = zg::normalizeWubiAutoClear(value);
        wubiPatchChanged = true;
      } else if (key == "wubi_code_hint") {
        settings.wubiCodeHint = on;
      } else if (key == "wubi_user_dict") {
        settings.wubiUserDict = on;
        wubiPatchChanged = true;
      } else if (key == "wubi_auto_encode") {
        settings.wubiAutoEncode = on;
        wubiPatchChanged = true;
      } else if (key == "wubi_single_char_first") {
        settings.wubiSingleCharFirst = on;
        wubiPatchChanged = true;
      } else if (key == "wubi_semicolon_select") {
        settings.wubiSemicolonSelect = on;
      } else if (key == "correction") {
        settings.correction = on;
      } else if (key == "correction_neighbor") {
        settings.neighbor = on;
      } else if (key == "correction_transposition") {
        settings.transposition = on;
      } else if (key == "correction_extra") {
        settings.extra = on;
      } else if (key == "correction_omission") {
        settings.omission = on;
      } else if (key == "correction_strength") {
        settings.correctionStrength = zg::normalizeCorrectionStrength(value);
      } else if (key == "rare_chars") {
        settings.rareChars = on;
      } else if (key == "mixed_input") {
        settings.mixedInput = on;
      } else if (key == "pangu_auto_space") {
        settings.panguAutoSpace = on;
      } else if (key == "full_pinyin_abbrev") {
        settings.fullPinyinAbbrev = on;
        patchChanged = true;
      } else if (key == "double_pinyin_abbrev") {
        settings.doublePinyinAbbrev = on;
        patchChanged = true;
      } else if (key == "capital_english_compose") {
        settings.capitalEnglishCompose = on;
      } else if (key == "chinese_punct") {
        settings.chinesePunct = on;
      } else if (key == "auto_pair") {
        settings.autoPair = on;
      } else if (key == "show_pinyin") {
        settings.showPinyin = on;
      } else if (key == "embed_preedit") {
        settings.embedPreedit = on;
      } else if (key == "switch_behavior") {
        if (zg::isValidSwitchBehavior(value)) {
          settings.switchBehavior = value;
        }
      } else if (key == "traditional") {
        settings.traditional = on;
      } else if (key == "emoji") {
        settings.emoji = on;
      } else if (key == "full_shape") {
        settings.fullShape = on;
      } else if (key == "blocked_words") {
        settings.blockedWords.clear();
        for (const auto &part : zg::splitKeepEmpty(value, ',')) {
          const std::string word = zg::trim(part);
          if (!word.empty()) {
            settings.blockedWords.push_back(word);
          }
        }
      } else if (key == "delete_candidate_shortcut") {
        settings.deleteCandidateShortcut =
            zg::normalizeDeleteCandidateShortcut(value);
      } else if (key == "traditional_shortcut") {
        settings.traditionalShortcut = zg::normalizeShortcut(value);
      } else if (key == "ascii_mode_shortcut") {
        settings.asciiModeShortcut = zg::normalizeAsciiModeShortcut(value);
      } else if (key == "full_shape_shortcut") {
        settings.fullShapeShortcut = zg::normalizeShortcut(value);
      } else if (key == "fuzzy_enabled") {
        settings.fuzzyEnabled = on;
        patchChanged = true;
      } else if (key == "fuzzy_rules") {
        settings.fuzzyRules.clear();
        for (const auto &part : zg::splitKeepEmpty(value, ',')) {
          const std::string id = zg::trim(part);
          if (!id.empty()) {
            settings.fuzzyRules.insert(id);
          }
        }
        patchChanged = true;
      } else if (key == "grammar_model") {
        settings.grammarModel =
            zg::grammarModelIdToString(zg::parseGrammarModelId(value));
        patchChanged = true;
      } else if (key == "grammar_model_revision") {
        settings.grammarModelRevision = std::strtoll(value.c_str(), nullptr, 10);
        patchChanged = true;
      } else if (key == "page_size") {
        settings.pageSize = std::atoi(value.c_str());
      } else if (key == "candidate_limit") {
        settings.candidateLimit = std::atoi(value.c_str());
      } else if (key == "typing_today_enabled") {
        settings.typingTodayEnabled = on;
      } else if (key == "typing_analysis_enabled") {
        settings.typingAnalysisEnabled = on;
      } else if (key == "typing_words_enabled") {
        settings.typingWordsEnabled = on;
      } else if (key == "device_name") {
        const std::string oldEffective = zg::effectiveDeviceName(settings);
        settings.deviceName = zg::trim(value);
        const std::string newEffective = zg::effectiveDeviceName(settings);
        if (oldEffective != newEffective) {
          const zg::TypingStatsRepository repo(zg::typingStatsDir());
          repo.renameDevice(oldEffective, newEffective, zg::persistentDeviceId());
        }
      } else {
        std::fprintf(stderr, "未知键：%s\n", key.c_str());
        continue;
      }
      changed = true;
    }
    if (changed) {
      settings.save();
    }
    if (patchChanged) {
      const auto nextGrammar =
          zg::resolveActiveGrammarPatch(settings, zg::userDir());
      const zg::SchemaAbbrevOptions abbrev{settings.fullPinyinAbbrev,
                                           settings.doublePinyinAbbrev};
      const auto res = zg::writeSchemaPatches(
          zg::sharedDir(), zg::userDir(),
          settings.fuzzyEnabled ? settings.fuzzyRules : std::set<std::string>(),
          nextGrammar, abbrev);
      std::printf("方案补丁：写了 %d 个方案，跑一次 zheguang-cli deploy 生效\n",
                  res.written);
    }
    if (wubiPatchChanged) {
      const auto res =
          zg::writeWubiSchemaPatches(zg::sharedDir(), zg::userDir(), settings);
      std::printf(
          "五笔方案补丁：写了 %d 个方案，跑一次 zheguang-cli deploy 生效\n",
          res.written);
    }
    std::string blockedWordsText;
    for (const auto &word : settings.blockedWords) {
      if (!blockedWordsText.empty()) {
        blockedWordsText += ",";
      }
      blockedWordsText += word;
    }
    std::string fuzzyRulesText;
    for (const auto &id : settings.fuzzyRules) {
      if (!fuzzyRulesText.empty()) {
        fuzzyRulesText += ",";
      }
      fuzzyRulesText += id;
    }
    std::printf(
        "schema=%s\nlast_double_schema=%s\nlast_wubi_schema=%s\n"
        "wubi_auto_select=%d\nwubi_auto_clear=%s\nwubi_code_hint=%d\n"
        "wubi_user_dict=%d\nwubi_auto_encode=%d\nwubi_single_char_first=%d\n"
        "wubi_semicolon_select=%d\n"
        "correction=%d\ncorrection_neighbor=%d\n"
        "correction_transposition=%d\ncorrection_extra=%d\n"
        "correction_omission=%d\ncorrection_strength=%s\n"
        "rare_chars=%d\nmixed_input=%d\npangu_auto_space=%d\n"
        "full_pinyin_abbrev=%d\ndouble_pinyin_abbrev=%d\n"
        "capital_english_compose=%d\n"
        "chinese_punct=%d\nauto_pair=%d\nshow_pinyin=%d\nembed_preedit=%d\n"
        "switch_behavior=%s\ntraditional=%d\n"
        "emoji=%d\nfull_shape=%d\n"
        "blocked_words=%s\ndelete_candidate_shortcut=%s\ntraditional_shortcut=%s\n"
        "ascii_mode_shortcut=%s\nfull_shape_shortcut=%s\n"
        "fuzzy_enabled=%d\nfuzzy_rules=%s\ngrammar_model=%s\n"
        "grammar_model_revision=%lld\npage_size=%d\n"
        "candidate_limit=%d\ntyping_today_enabled=%d\n"
        "typing_analysis_enabled=%d\ntyping_words_enabled=%d\n",
        settings.schema.c_str(), settings.lastDoubleSchema.c_str(),
        settings.lastWubiSchema.c_str(), settings.wubiAutoSelect ? 1 : 0,
        settings.wubiAutoClear.c_str(), settings.wubiCodeHint ? 1 : 0,
        settings.wubiUserDict ? 1 : 0, settings.wubiAutoEncode ? 1 : 0,
        settings.wubiSingleCharFirst ? 1 : 0,
        settings.wubiSemicolonSelect ? 1 : 0,
        settings.correction ? 1 : 0,
        settings.neighbor ? 1 : 0, settings.transposition ? 1 : 0,
        settings.extra ? 1 : 0, settings.omission ? 1 : 0,
        settings.correctionStrength.c_str(),
        settings.rareChars ? 1 : 0, settings.mixedInput ? 1 : 0,
        settings.panguAutoSpace ? 1 : 0,
        settings.fullPinyinAbbrev ? 1 : 0,
        settings.doublePinyinAbbrev ? 1 : 0,
        settings.capitalEnglishCompose ? 1 : 0,
        settings.chinesePunct ? 1 : 0, settings.autoPair ? 1 : 0,
        settings.showPinyin ? 1 : 0, settings.embedPreedit ? 1 : 0,
        settings.switchBehavior.c_str(), settings.traditional ? 1 : 0,
        settings.emoji ? 1 : 0, settings.fullShape ? 1 : 0,
        blockedWordsText.c_str(), settings.deleteCandidateShortcut.c_str(),
        settings.traditionalShortcut.c_str(),
        settings.asciiModeShortcut.c_str(),
        settings.fullShapeShortcut.c_str(), settings.fuzzyEnabled ? 1 : 0,
        fuzzyRulesText.c_str(), settings.grammarModel.c_str(),
        static_cast<long long>(settings.grammarModelRevision),
        settings.pageSize, settings.candidateLimit,
        settings.typingTodayEnabled ? 1 : 0,
        settings.typingAnalysisEnabled ? 1 : 0,
        settings.typingWordsEnabled ? 1 : 0);
    return 0;
  }
  if (command == "option") {
    // 临时试开关：option <方案> <名字> <0|1> <按键...>，只用来验证简繁、表情这类 rime 选项
    if (argc < 5) {
      std::fprintf(stderr, "用法: zheguang-cli option <方案> <名字> <0|1> <按键...>\n");
      return 2;
    }
    const std::string schema = argv[2];
    const int64_t session = engine.createSession();
    if (session == 0) {
      std::fprintf(stderr, "建会话失败\n");
      return 1;
    }
    engine.selectSchema(session, schema);
    engine.setOption(session, "ascii_mode", false);
    engine.setOption(session, "traditional", settings.traditional);
    engine.setOption(session, "emoji", settings.emoji);
    engine.setOption(session, "full_shape", settings.fullShape);
    engine.applyCorrectionProperties(session, settings,
                                     zg::isDoublePinyinSchema(schema),
                                     zg::isWubiSchema(schema));
    engine.setOption(session, argv[3], std::string(argv[4]) == "1");
    for (int i = 5; i < argc; ++i) {
      const int keysym = keysymOf(argv[i]);
      if (keysym != 0) {
        engine.processKey(session, keysym, 0);
        const std::string committed = engine.commit(session);
        if (!committed.empty()) {
          std::printf("[commit] %s\n", committed.c_str());
        }
      }
    }
    const auto snapshot = engine.snapshot(session, settings.candidateLimit);
    const std::string input = engine.input(session);
    const std::string preedit =
        snapshot.preedit.empty() ? input : snapshot.preedit;
    const std::string activeSchema = engine.currentSchema(session);
    const std::string effectiveSchema =
        activeSchema.empty() ? schema : activeSchema;
    Probe probe(effectiveSchema, engine.getOption(session, "traditional"));
    const zg::Candidates assembled = assembleSnapshot(
        settings, effectiveSchema, snapshot, input, preedit, probe);
    printItems(assembled, std::string(argv[3]) + "=" + argv[4], preedit);
    engine.destroySession(session);
    return 0;
  }
  if (command == "type") {
    int start = 2;
    CliTypeOverrides overrides;
    while (start < argc) {
      if (std::strcmp(argv[start], "--raw") == 0) {
        g_raw = true;
        ++start;
      } else if (std::strcmp(argv[start], "--context") == 0 && start + 1 < argc) {
        overrides.editorContext = argv[start + 1];
        start += 2;
      } else if (std::strcmp(argv[start], "--right-context") == 0 && start + 1 < argc) {
        overrides.rightContext = argv[start + 1];
        start += 2;
      } else if (std::strcmp(argv[start], "--app") == 0 && start + 1 < argc) {
        overrides.appId = argv[start + 1];
        start += 2;
      } else if (std::strcmp(argv[start], "--no-smart-helpers") == 0) {
        overrides.enableSmartHelpers = false;
        ++start;
      } else if (std::strcmp(argv[start], "--mixed") == 0) {
        overrides.mixedOverride = 1;
        ++start;
      } else if (std::strcmp(argv[start], "--no-mixed") == 0) {
        overrides.mixedOverride = 0;
        ++start;
      } else if (std::strcmp(argv[start], "--abbrev") == 0) {
        overrides.abbrevOverride = 1;
        ++start;
      } else if (std::strcmp(argv[start], "--no-abbrev") == 0) {
        overrides.abbrevOverride = 0;
        ++start;
      } else {
        break;
      }
    }
    if (argc < start + 2) {
      std::fprintf(
          stderr,
          "用法: zheguang-cli type [--raw] [--context <上文>] [--right-context <下文>] "
          "[--app <应用>] [--mixed|--no-mixed] [--abbrev|--no-abbrev] "
          "[--no-smart-helpers] <方案> <按键...>\n");
      return 2;
    }
    if (!overrides.editorContext.empty() || !overrides.rightContext.empty()) {
      zg::SessionTopicCache::instance().seedFromEditor(
          overrides.editorContext, overrides.rightContext, false);
    }
    const std::string schema = argv[start];
    const int64_t session = engine.createSession();
    if (session == 0) {
      std::fprintf(stderr, "建会话失败\n");
      return 1;
    }
    engine.selectSchema(session, schema);
    engine.setOption(session, "ascii_mode", false);
    engine.setOption(session, "traditional", settings.traditional);
    engine.setOption(session, "emoji", settings.emoji);
    engine.setOption(session, "full_shape", settings.fullShape);
    engine.applyCorrectionProperties(session, settings,
                                     zg::isDoublePinyinSchema(schema),
                                     zg::isWubiSchema(schema));
    const std::string activeSchema = engine.currentSchema(session);
    const std::string effectiveSchema =
        activeSchema.empty() ? schema : activeSchema;
    std::printf("schema=%s\n", activeSchema.c_str());
    Probe probe(effectiveSchema, settings.traditional);
    zg::Candidates assembled;

    const auto refresh = [&](const std::string &label) {
      const auto snapshot = engine.snapshot(session, settings.candidateLimit);
      const std::string input = engine.input(session);
      const std::string preedit =
          snapshot.preedit.empty() ? input : snapshot.preedit;
      if (g_raw) {
        printItems(toCandidates(snapshot), label, preedit);
        return;
      }
      assembled = assembleSnapshot(settings, effectiveSchema, snapshot, input,
                                   preedit, probe, overrides);
      printItems(assembled, label, preedit);
    };

    for (int i = start + 1; i < argc; ++i) {
      const std::string token = argv[i];
      // selN：选装配后第 N 条（从 0 数），与插件里点候选同一条路
      if (token.rfind("sel", 0) == 0 && token.size() > 3) {
        const int slot = std::atoi(token.c_str() + 3);
        if (g_raw) {
          engine.selectCandidate(session, slot);
          const std::string committed = engine.commit(session);
          if (!committed.empty()) {
            std::printf("   => 上屏 \"%s\"\n", committed.c_str());
          }
          refresh(token);
          continue;
        }
        if (slot >= 0 && slot < static_cast<int>(assembled.size())) {
          const auto chosen = assembled[static_cast<size_t>(slot)];
          const std::string topBefore = assembled.front().text;
          const bool topCoveredWhole = assembled.front().coversWholeInput;
          const std::string slotCtx =
              zg::WordPairs::instance().activeRecentContext();
          const std::string beforeInput = engine.input(session);
          if (chosen.index >= 0) {
            engine.selectCandidate(session, chosen.index);
          } else {
            // 注入的候选（纠错 / 生僻字 / 整句参组）直接上屏，与插件里的处理一致
            engine.clearComposition(session);
            std::printf("   => 上屏 \"%s\"\n", chosen.text.c_str());
          }
          const std::string committed = engine.commit(session);
          if (!committed.empty()) {
            std::printf("   => 上屏 \"%s\"\n", committed.c_str());
          }
          if (engine.input(session).empty()) {
            const std::string finalWord =
                !committed.empty() ? committed : chosen.text;
            zg::WordPairs::instance().onCommittedText(finalWord);
            zg::SessionTopicCache::instance().recordCommitted(finalWord);
            if (!zg::isWubiSchema(effectiveSchema)) {
              const std::string learnWord =
                  zg::HanVariant::instance().loaded()
                      ? zg::HanVariant::instance().toSimplified(chosen.text)
                      : chosen.text;
              const bool hasCommentPinyin =
                  !chosen.comment.empty() &&
                  !zg::startsWith(chosen.comment, "纠:");
              if (!hasCommentPinyin ||
                  !zg::UserWords::instance().learnPinyin(
                      learnWord, chosen.comment, slot == 0, true)) {
                zg::UserWords::instance().learn(learnWord, beforeInput,
                                                effectiveSchema, slot == 0);
              }
              if (slot > 0 && chosen.coversWholeInput && topCoveredWhole &&
                  zg::isCompleteCode(beforeInput,
                                     zg::isDoublePinyinSchema(effectiveSchema)) &&
                  !topBefore.empty() && topBefore != chosen.text) {
                zg::ContextualRegret::instance().recordSkipTop1(
                    slotCtx, beforeInput, topBefore, chosen.text);
                zg::ContextualRegret::instance().flush(/*force=*/false);
              }
              if (zg::EnglishLearned::isPureEnglish(chosen.text)) {
                zg::EnglishLearned::instance().learn(chosen.text);
              }
            }
          }
        }
        refresh(token);
        continue;
      }
      // token 前加 + 表示按住 Shift，用来验证大写字母
      std::string typed = token;
      int mask = 0;
      if (typed.size() > 1 && typed[0] == '+') {
        mask = 1;
        typed = typed.substr(1);
      }
      const int keysym = keysymOf(typed);
      if (keysym == 0) {
        std::fprintf(stderr, "未知按键：%s\n", token.c_str());
        continue;
      }
      engine.processKey(session, keysym, mask);
      const std::string committed = engine.commit(session);
      if (!committed.empty()) {
        zg::WordPairs::instance().onCommittedText(committed);
        zg::SessionTopicCache::instance().recordCommitted(committed);
        std::printf("[commit] %s\n", committed.c_str());
      }
      refresh(token);
    }
    engine.destroySession(session);
    return 0;
  }
  std::fprintf(stderr, "未知命令：%s\n", command.c_str());
  return 2;
}
