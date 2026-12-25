// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "engine/rime_engine.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef PSAPI_VERSION
#define PSAPI_VERSION 2
#endif
#include <windows.h>
#include <psapi.h>
#else
#include <sys/mman.h>
#endif

#include <rime_api.h>

#include "core/correction.h"
#include "core/grammar_model.h"
#include "core/paths.h"
#include "core/settings.h"
#include "core/mixed_table.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <mutex>

#ifdef ZG_RIME_STATIC_OCTAGRAM
void rime_require_module_grammar();
void rime_require_module_octagram();
#endif

namespace zg {
namespace {

std::mutex g_mutex;
bool g_deployOk = false;
bool g_everDeployed = false;

RimeApi *api() {
  static RimeApi *rime = rime_get_api();
  return rime;
}

void notification(void * /*context*/, RimeSessionId /*session*/,
                  const char *type, const char *value) {
  if (type == nullptr || std::strcmp(type, "deploy") != 0) {
    return;
  }
  if (value != nullptr && std::strcmp(value, "success") == 0) {
    g_deployOk = true;
    g_everDeployed = true;
  } else if (value != nullptr && std::strcmp(value, "failure") == 0) {
    g_deployOk = false;
  }
}

std::string safe(const char *value) { return value == nullptr ? "" : value; }

#ifdef __linux__
int optimizeLargeGrammarMapsImpl() {
  std::ifstream maps("/proc/self/maps");
  if (!maps) {
    return 0;
  }
  int advised = 0;
  std::string line;
  while (std::getline(maps, line)) {
    if (line.find(".gram") == std::string::npos) {
      continue;
    }
    unsigned long long start = 0;
    unsigned long long end = 0;
    char perms[8] = {};
    if (std::sscanf(line.c_str(), "%llx-%llx %7s", &start, &end, perms) != 3) {
      continue;
    }
    if (perms[0] != 'r' || perms[1] != '-' || end <= start) {
      continue;
    }
    const size_t len = static_cast<size_t>(end - start);
    if (len < static_cast<size_t>(kLargeGrammarThresholdBytes)) {
      continue;
    }
    if (::madvise(reinterpret_cast<void *>(static_cast<uintptr_t>(start)), len,
                  MADV_RANDOM) == 0) {
      ++advised;
    }
  }
  return advised;
}

int trimLargeGrammarMapsImpl(bool evictCache, int minRssMb) {
  if (minRssMb > 0) {
    std::ifstream smaps("/proc/self/smaps");
    if (smaps) {
      bool inLargeGram = false;
      unsigned long long totalRssKb = 0;
      std::string line;
      while (std::getline(smaps, line)) {
        unsigned long long start = 0;
        unsigned long long end = 0;
        char perms[8] = {};
        if (std::sscanf(line.c_str(), "%llx-%llx %7s", &start, &end, perms) == 3) {
          inLargeGram = false;
          if (line.find(".gram") != std::string::npos &&
              perms[0] == 'r' && perms[1] == '-' && end > start &&
              (end - start) >= kLargeGrammarThresholdBytes) {
            inLargeGram = true;
          }
          continue;
        }
        if (inLargeGram && line.rfind("Rss:", 0) == 0) {
          unsigned long long kb = 0;
          if (std::sscanf(line.c_str() + 4, "%llu", &kb) == 1) {
            totalRssKb += kb;
          }
        }
      }
      if (totalRssKb < static_cast<unsigned long long>(minRssMb) * 1024ULL) {
        return 0;
      }
    }
  }

  std::ifstream maps("/proc/self/maps");
  if (!maps) {
    return 0;
  }
  int trimmed = 0;
  std::string line;
  while (std::getline(maps, line)) {
    if (line.find(".gram") == std::string::npos) {
      continue;
    }
    unsigned long long start = 0;
    unsigned long long end = 0;
    char perms[8] = {};
    if (std::sscanf(line.c_str(), "%llx-%llx %7s", &start, &end, perms) != 3) {
      continue;
    }
    if (perms[0] != 'r' || perms[1] != '-' || end <= start) {
      continue;
    }
    const size_t len = static_cast<size_t>(end - start);
    if (len < static_cast<size_t>(kLargeGrammarThresholdBytes)) {
      continue;
    }
    void *addr = reinterpret_cast<void *>(static_cast<uintptr_t>(start));
    if (::madvise(addr, len, MADV_DONTNEED) == 0) {
      ++trimmed;
    }
#ifdef MADV_PAGEOUT
    if (evictCache) {
      (void)::madvise(addr, len, MADV_PAGEOUT);
    }
#else
    (void)evictCache;
#endif
  }
  return trimmed;
}
#endif

}  // namespace

RimeEngine &RimeEngine::instance() {
  static RimeEngine engine;
  return engine;
}

bool RimeEngine::initialize(const std::string &sharedDir,
                            const std::string &userDir) {
  std::lock_guard<std::mutex> lock(g_mutex);
  if (initialized_.load()) {
    return true;
  }
  RimeApi *rime = api();
  if (rime == nullptr) {
    failure_ = "librime 不可用";
    return false;
  }
  RIME_STRUCT(RimeTraits, traits);
  zg::ensureWordTables(userDir);
  zg::ensureMixedTables(userDir, sharedDir);
  traits.shared_data_dir = sharedDir.c_str();
  traits.user_data_dir = userDir.c_str();
  traits.distribution_name = "ZheGuang";
  traits.distribution_code_name = "zheguang";
  traits.distribution_version = "0.2.0";
  traits.app_name = "rime.zheguang";
  traits.log_dir = "";
  // ZHEGUANG_RIME_LOG=0..3 可以临时打开 librime 日志（排错用）
  const char *logLevel = std::getenv("ZHEGUANG_RIME_LOG");
  traits.min_log_level = logLevel == nullptr ? 2 : std::atoi(logLevel);
  userDir_ = userDir;
  if (!setupDone_) {
#ifdef ZG_RIME_STATIC_OCTAGRAM
    rime_require_module_grammar();
    rime_require_module_octagram();
#endif
    rime->setup(&traits);
    setupDone_ = true;
  }
  rime->set_notification_handler(notification, nullptr);
  rime->initialize(&traits);
  initialized_.store(true);
  return true;
}

void RimeEngine::finalize() {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load()) {
    return;
  }
  rime->finalize();
  initialized_.store(false);
}

int RimeEngine::optimizeGrammarMapping() {
#ifdef __linux__
  return optimizeLargeGrammarMapsImpl();
#else
  return 0;
#endif
}

int RimeEngine::trimGrammarMemory(bool evictCache, int minRssMb) {
#ifdef _WIN32
  (void)evictCache;
  HANDLE proc = GetCurrentProcess();
  if (minRssMb > 0) {
    PROCESS_MEMORY_COUNTERS pmc{};
    pmc.cb = sizeof(pmc);
    if (GetProcessMemoryInfo(proc, &pmc, sizeof(pmc))) {
      // 给词库表、prism、D2D 等常驻基线留 64 MB 余量，超过再裁剪工作集
      const SIZE_T threshold =
          static_cast<SIZE_T>(minRssMb + 64) * 1024ULL * 1024ULL;
      if (pmc.WorkingSetSize < threshold) {
        return 0;
      }
    }
  }
  return SetProcessWorkingSetSize(proc, static_cast<SIZE_T>(-1),
                                  static_cast<SIZE_T>(-1))
             ? 1
             : 0;
#elif defined(__linux__)
  return trimLargeGrammarMapsImpl(evictCache, minRssMb);
#else
  (void)evictCache;
  (void)minRssMb;
  return 0;
#endif
}

bool RimeEngine::deploy(bool fullCheck) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load()) {
    failure_ = "librime 未初始化";
    return false;
  }
  g_deployOk = false;
  const Bool started = rime->start_maintenance(fullCheck ? True : False);
  if (!started && !rime->is_maintenance_mode()) {
    // 没有要部署的东西时 start_maintenance 直接返回 false，产物还在就算成功
    std::error_code ec;
    const bool ok =
        g_everDeployed ||
        std::filesystem::exists(utf8Path(userDir_ + "/build"), ec);
    if (ok) {
      zg::writeFile(userDir_ + "/build/.zg_deploy_stamp", "ok\n");
    }
    return ok;
  }
  rime->join_maintenance_thread();
  if (!g_deployOk) {
    failure_ = "部署失败，详见日志";
  } else {
    zg::writeFile(userDir_ + "/build/.zg_deploy_stamp", "ok\n");
  }
  return g_deployOk;
}

std::vector<std::string> RimeEngine::schemas() const {
  std::lock_guard<std::mutex> lock(g_mutex);
  std::vector<std::string> result;
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load()) {
    return result;
  }
  RimeSchemaList list{};
  if (!rime->get_schema_list(&list)) {
    return result;
  }
  for (size_t i = 0; i < list.size; ++i) {
    result.push_back(safe(list.list[i].schema_id));
  }
  rime->free_schema_list(&list);
  return result;
}

int64_t RimeEngine::createSession() {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load()) {
    return 0;
  }
  return static_cast<int64_t>(rime->create_session());
}

void RimeEngine::destroySession(int64_t session) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime != nullptr && initialized_.load() && session != 0) {
    rime->destroy_session(static_cast<RimeSessionId>(session));
  }
}

bool RimeEngine::selectSchema(int64_t session, const std::string &schemaId) {
  bool ok = false;
  {
    std::lock_guard<std::mutex> lock(g_mutex);
    RimeApi *rime = api();
    if (rime == nullptr || !initialized_.load() || session == 0) {
      return false;
    }
    ok = rime->select_schema(static_cast<RimeSessionId>(session),
                             schemaId.c_str()) != 0;
  }
  if (ok && externalGrammarActive_.load()) {
    optimizeGrammarMapping();
  }
  return ok;
}

bool RimeEngine::processKey(int64_t session, int keysym, int mask) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return false;
  }
  return rime->process_key(static_cast<RimeSessionId>(session), keysym, mask);
}

RimeSnapshot RimeEngine::snapshot(int64_t session, int limit) const {
  RimeSnapshot result;
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return result;
  }
  const auto id = static_cast<RimeSessionId>(session);
  RIME_STRUCT(RimeContext, context);
  if (rime->get_context(id, &context)) {
    result.composing = context.composition.length > 0;
    result.preedit = safe(context.composition.preedit);
    result.caret = context.composition.cursor_pos;
    result.selStart = context.composition.sel_start;
    result.selEnd = context.composition.sel_end;
    result.commitPreview = safe(context.commit_text_preview);
    rime->free_context(&context);
  }
  // 候选跨页读：一页只放 9 条，裁剪与排序要看得到更多
  RimeCandidateListIterator iterator{};
  if (rime->candidate_list_begin(id, &iterator)) {
    int index = 0;
    while (index < limit &&
           rime->candidate_list_next(&iterator)) {
      RimeCandidateItem item;
      item.text = safe(iterator.candidate.text);
      item.comment = safe(iterator.candidate.comment);
      const size_t sep = item.comment.rfind('\x02');
      if (sep != std::string::npos) {
        const std::string tail = item.comment.substr(sep + 1);
        item.comment.resize(sep);
        int consumed = 0;
        for (char ch : tail) {
          if (ch < '0' || ch > '9') {
            consumed = 0;
            break;
          }
          consumed = consumed * 10 + (ch - '0');
        }
        if (consumed > 0) {
          item.correctedConsumed = consumed;
          result.hasNativeCorrection = true;
        }
      }
      item.index = index;
      result.candidates.push_back(std::move(item));
      ++index;
    }
    rime->candidate_list_end(&iterator);
  }
  return result;
}

bool RimeEngine::selectCandidate(int64_t session, int index) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0 || index < 0) {
    return false;
  }
  return rime->select_candidate(static_cast<RimeSessionId>(session),
                                static_cast<size_t>(index));
}

bool RimeEngine::deleteCandidate(int64_t session, int index) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0 || index < 0 ||
      rime->delete_candidate == nullptr) {
    return false;
  }
  return rime->delete_candidate(static_cast<RimeSessionId>(session),
                                static_cast<size_t>(index));
}

std::string RimeEngine::commit(int64_t session) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return {};
  }
  RIME_STRUCT(RimeCommit, commit);
  std::string text;
  if (rime->get_commit(static_cast<RimeSessionId>(session), &commit)) {
    text = safe(commit.text);
    rime->free_commit(&commit);
  }
  return text;
}

void RimeEngine::clearComposition(int64_t session) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime != nullptr && initialized_.load() && session != 0) {
    rime->clear_composition(static_cast<RimeSessionId>(session));
  }
}

void RimeEngine::clearCommitHistory(int64_t session) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return;
  }
  const auto id = static_cast<RimeSessionId>(session);
  rime->clear_composition(id);
  // librime 的 CommitHistory::Push 收到无修饰 XK_Return 会立即清空 commit_history
  rime->process_key(id, 0xff0d, 0);
  rime->clear_composition(id);
}

bool RimeEngine::commitComposition(int64_t session) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return false;
  }
  return rime->commit_composition(static_cast<RimeSessionId>(session));
}

bool RimeEngine::composing(int64_t session) const {
  return !input(session).empty();
}

std::string RimeEngine::input(int64_t session) const {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return {};
  }
  return safe(rime->get_input(static_cast<RimeSessionId>(session)));
}

int RimeEngine::caret(int64_t session) const {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return 0;
  }
  return static_cast<int>(rime->get_caret_pos(static_cast<RimeSessionId>(session)));
}

void RimeEngine::setCaret(int64_t session, int pos) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime != nullptr && initialized_.load() && session != 0 && pos >= 0) {
    rime->set_caret_pos(static_cast<RimeSessionId>(session),
                        static_cast<size_t>(pos));
  }
}

void RimeEngine::setOption(int64_t session, const std::string &name,
                           bool value) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime != nullptr && initialized_.load() && session != 0) {
    rime->set_option(static_cast<RimeSessionId>(session), name.c_str(),
                     value ? True : False);
  }
}

bool RimeEngine::getOption(int64_t session, const std::string &name) const {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return false;
  }
  return rime->get_option(static_cast<RimeSessionId>(session), name.c_str());
}

void RimeEngine::setProperty(int64_t session, const std::string &name,
                             const std::string &value) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0 ||
      rime->set_property == nullptr) {
    return;
  }
  rime->set_property(static_cast<RimeSessionId>(session), name.c_str(),
                     value.c_str());
}

void RimeEngine::applyCorrectionProperties(int64_t session,
                                           const Settings &settings,
                                           bool doublePinyin, bool probe) {
  if (session == 0) {
    return;
  }
  if (probe || !settings.correction) {
    setProperty(session, "zg_neighbors", "");
    setProperty(session, "zg_neighbor_weights", "");
    setProperty(session, "zg_typo_flags", "");
    setProperty(session, "zg_typo_lead", "");
    return;
  }
  std::string flags;
  if (settings.neighbor) flags.push_back('n');
  if (settings.transposition) flags.push_back('t');
  if (settings.extra) flags.push_back('e');
  if (settings.omission) flags.push_back('o');
  setProperty(session, "zg_neighbors",
              flags.empty() ? std::string() : encodeNeighbors(doublePinyin));
  setProperty(session, "zg_neighbor_weights",
              flags.empty() ? std::string() : encodeWeightedNeighbors(doublePinyin));
  setProperty(session, "zg_typo_flags", flags);
  setProperty(session, "zg_typo_lead",
              normalizeCorrectionStrength(settings.correctionStrength));
}

std::string RimeEngine::currentSchema(int64_t session) const {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi *rime = api();
  if (rime == nullptr || !initialized_.load() || session == 0) {
    return {};
  }
  RIME_STRUCT(RimeStatus, status);
  std::string schema;
  if (rime->get_status(static_cast<RimeSessionId>(session), &status)) {
    schema = safe(status.schema_id);
    rime->free_status(&status);
  }
  return schema;
}

}  // namespace zg
