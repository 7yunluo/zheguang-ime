// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/sentence_guess_engine.h"

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <filesystem>
#include <map>
#include <system_error>
#include <unordered_map>
#include <utility>
#include <vector>

#include "core/han_variant.h"
#include "core/npu_runtime.h"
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
#else
#include <dlfcn.h>
#endif

#if defined(__has_include)
#if __has_include(<onnxruntime_c_api.h>)
#include <onnxruntime_c_api.h>
#define ZG_HAS_ORT_C_API 1
#elif __has_include(<onnxruntime/core/session/onnxruntime_c_api.h>)
#include <onnxruntime/core/session/onnxruntime_c_api.h>
#define ZG_HAS_ORT_C_API 1
#else
#define ZG_HAS_ORT_C_API 0
#endif
#else
#define ZG_HAS_ORT_C_API 0
#endif

namespace zg {
namespace {

#if ZG_HAS_ORT_C_API
std::string fileStamp(const std::string &modelPath,
                      const std::string &vocabPath) {
  std::error_code ec1, ec2, ec3, ec4;
  const auto mp = utf8Path(modelPath);
  const auto vp = utf8Path(vocabPath);
  const auto ms = std::filesystem::file_size(mp, ec1);
  const auto mt = std::filesystem::last_write_time(mp, ec2);
  const auto vs = std::filesystem::file_size(vp, ec3);
  const auto vt = std::filesystem::last_write_time(vp, ec4);
  if (ec1 || ec2 || ec3 || ec4) return {};
  return std::to_string(ms) + ":" +
         std::to_string(mt.time_since_epoch().count()) + ":" +
         std::to_string(vs) + ":" +
         std::to_string(vt.time_since_epoch().count());
}

std::string guessDirQuickStamp(const std::string &dir) {
  static constexpr const char *kProbeFiles[] = {
      kGuessQidebertaNpuModelFileName,
      kGuessQidebertaModelFileName,
      kGuessQidebertaVocabFileName,
      kGuessNpuModelFileName,
      kGuessModelFileName,
      kGuessVocabFileName,
  };
  const auto root = utf8Path(dir);
  std::string out;
  out.reserve(256);
  for (const char *name : kProbeFiles) {
    std::error_code ec1, ec2;
    const auto p = root / name;
    const auto sz = std::filesystem::file_size(p, ec1);
    const auto mt = std::filesystem::last_write_time(p, ec2);
    if (!ec1 && !ec2) {
      out += name;
      out += '=';
      out += std::to_string(sz);
      out += ':';
      out += std::to_string(mt.time_since_epoch().count());
      out += ';';
    }
  }
  return out;
}

bool icaseContains(const std::string &haystack, const std::string &needle) {
  auto it = std::search(
      haystack.begin(), haystack.end(), needle.begin(), needle.end(),
      [](unsigned char a, unsigned char b) {
        return std::tolower(a) == std::tolower(b);
      });
  return it != haystack.end();
}

bool icaseEquals(const std::string &a, const std::string &b) {
  if (a.size() != b.size()) return false;
  for (size_t i = 0; i < a.size(); ++i) {
    if (std::tolower(static_cast<unsigned char>(a[i])) !=
        std::tolower(static_cast<unsigned char>(b[i]))) {
      return false;
    }
  }
  return true;
}
#endif

}  // namespace

struct OnnxSentenceGuessRunner::Impl {
  std::string modelsDir;
  std::string requestedProvider = "cpu";
  std::string activeProvider = "cpu";
  std::string fallbackReason;
  std::string registeredEpName;
  std::string asyncPendingCacheDir;
  std::string asyncPendingCacheKey;
  std::string cachedDir;
  std::string cachedDirStamp;
  bool cachedEpResolved = false;
  std::optional<npu::EpPluginInfo> cachedEp;
  std::string cachedModelPath;
  std::string cachedVocabPath;
  uint32_t maxOrtApiVersion = 0;
  size_t staticBatchSize = 0;
  size_t staticSeqLen = 0;
  BertVocab vocab;
  std::string loadedStamp;
  std::string inputIdsName = "input_ids";
  std::string attentionMaskName;
  std::string tokenTypeIdsName;
  std::string outputName = "logits";

  RerankerVocab rerankerVocab;
  std::string rerankerLoadedStamp;

  struct PrefixKvCache {
    std::vector<int64_t> tokens;
    std::vector<float> k;  // [layers, heads, M, head_dim]
    std::vector<float> v;  // [layers, heads, M, head_dim]
    std::vector<float> h;  // [M, width]
    std::vector<float> z;  // [M]
    void clear() {
      tokens.clear();
      k.clear();
      v.clear();
      h.clear();
      z.clear();
    }
  };
  mutable std::mutex kvMutex;
  mutable PrefixKvCache kvCache;
  mutable bool kvCacheEnabled = true;

#if ZG_HAS_ORT_C_API
#ifdef _WIN32
  HMODULE dll = nullptr;
#else
  void *dll = nullptr;
#endif
  const OrtApi *api = nullptr;
  OrtEnv *env = nullptr;
  OrtSession *session = nullptr;
  OrtSession *rerankerSession = nullptr;
  OrtMemoryInfo *memInfo = nullptr;

  bool loadOrtLibrary() {
    if (api != nullptr) return true;
    const std::string dir = modelsDir.empty() ? guessModelsDir() : modelsDir;
#ifdef _WIN32
    using GetApiBaseFn = const OrtApiBase *(ORT_API_CALL *)();
    std::vector<std::filesystem::path> candidates;
    wchar_t exeBuf[MAX_PATH] = {};
    if (GetModuleFileNameW(nullptr, exeBuf, MAX_PATH) > 0) {
      candidates.push_back(std::filesystem::path(exeBuf).parent_path() /
                           L"onnxruntime.dll");
    }
    candidates.push_back(utf8Path(dir) / L"onnxruntime.dll");
    candidates.push_back(std::filesystem::path(L"onnxruntime.dll"));
    for (const auto &cand : candidates) {
      HMODULE mod = LoadLibraryW(cand.c_str());
      if (!mod) continue;
      auto fn = reinterpret_cast<GetApiBaseFn>(
          GetProcAddress(mod, "OrtGetApiBase"));
      if (!fn) {
        FreeLibrary(mod);
        continue;
      }
      const OrtApiBase *base = fn();
      const OrtApi *resolved = base ? base->GetApi(ORT_API_VERSION) : nullptr;
      if (!resolved) {
        FreeLibrary(mod);
        continue;
      }
      dll = mod;
      api = resolved;
      maxOrtApiVersion = ORT_API_VERSION;
      if (const char *vs = base->GetVersionString()) {
        const std::string verStr(vs);
        const size_t dot1 = verStr.find('.');
        if (dot1 != std::string::npos) {
          const size_t dot2 = verStr.find('.', dot1 + 1);
          const std::string minorStr =
              dot2 == std::string::npos ? verStr.substr(dot1 + 1)
                                        : verStr.substr(dot1 + 1, dot2 - dot1 - 1);
          const unsigned long minor = std::strtoul(minorStr.c_str(), nullptr, 10);
          if (minor >= ORT_API_VERSION && minor <= 64 &&
              base->GetApi(static_cast<uint32_t>(minor)) != nullptr) {
            maxOrtApiVersion = static_cast<uint32_t>(minor);
          }
        }
      }
      return true;
    }
    return false;
#else
    using GetApiBaseFn = const OrtApiBase *(*)();
    std::vector<std::string> candidates;
#ifdef __APPLE__
    candidates.push_back("@executable_path/../Frameworks/libonnxruntime.dylib");
    candidates.push_back(pathToUtf8(utf8Path(dir) / "libonnxruntime.dylib"));
    candidates.push_back("libonnxruntime.dylib");
    candidates.push_back("/opt/homebrew/lib/libonnxruntime.dylib");
    candidates.push_back("/usr/local/lib/libonnxruntime.dylib");
#else
    candidates.push_back(systemSharedDir() + "/rerank/libonnxruntime.so");
    candidates.push_back(sharedDir() + "/rerank/libonnxruntime.so");
    candidates.push_back(pathToUtf8(utf8Path(dir) / "libonnxruntime.so"));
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
      maxOrtApiVersion = ORT_API_VERSION;
      return true;
    }
    return false;
#endif
  }

  void releaseReranker() {
    if (api && rerankerSession) {
      api->ReleaseSession(rerankerSession);
      rerankerSession = nullptr;
    }
    rerankerVocab.clear();
    rerankerLoadedStamp.clear();
    std::lock_guard<std::mutex> lock(kvMutex);
    kvCache.clear();
  }

  void clearDiscoveryCache() {
    cachedDir.clear();
    cachedDirStamp.clear();
    cachedEpResolved = false;
    cachedEp.reset();
    cachedModelPath.clear();
    cachedVocabPath.clear();
  }

  void releaseSession(bool resetDiscoveryCache = true) {
    releaseReranker();
    if (api) {
      if (session) {
        api->ReleaseSession(session);
        session = nullptr;
      }
      if (!registeredEpName.empty()) {
        npu::unregisterPluginEpIfNeeded(api, maxOrtApiVersion, env,
                                        registeredEpName);
        registeredEpName.clear();
      }
      if (memInfo) {
        api->ReleaseMemoryInfo(memInfo);
        memInfo = nullptr;
      }
    }
    vocab.clear();
    loadedStamp.clear();
    activeProvider = "cpu";
    fallbackReason.clear();
    asyncPendingCacheDir.clear();
    asyncPendingCacheKey.clear();
    staticBatchSize = 0;
    staticSeqLen = 0;
    if (resetDiscoveryCache) {
      clearDiscoveryCache();
    }
  }

  bool ensureRuntime() {
    if (!loadOrtLibrary()) return false;
    if (!env) {
      if (auto *st = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "zheguang", &env)) {
        api->ReleaseStatus(st);
        return false;
      }
    }
    if (!memInfo) {
      if (auto *st = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &memInfo)) {
        api->ReleaseStatus(st);
        return false;
      }
    }
    return true;
  }

  void ensureRerankerLoaded(const std::string &dir) {
    const RerankerModelPaths rp = resolveGuessRerankerPaths(dir);
    if (!rp.valid()) {
      releaseReranker();
      return;
    }
    const std::string stamp = rp.ortPath + "|" + fileStamp(rp.ortPath, rp.vocabPath);
    if (rerankerSession != nullptr && rerankerVocab.loaded() &&
        !stamp.empty() && stamp == rerankerLoadedStamp) {
      return;
    }
    releaseReranker();
    if (api == nullptr || env == nullptr) return;
    if (!rerankerVocab.load(rp.vocabPath, rp.configPath)) return;

    OrtSessionOptions *opts = nullptr;
    OrtStatus *st = api->CreateSessionOptions(&opts);
    if (st != nullptr || opts == nullptr) {
      if (st) api->ReleaseStatus(st);
      rerankerVocab.clear();
      return;
    }
    auto checkFree = [&](OrtStatus *s) {
      if (s) api->ReleaseStatus(s);
    };
    checkFree(api->SetIntraOpNumThreads(opts, 2));
    checkFree(api->SetInterOpNumThreads(opts, 1));
    checkFree(api->AddSessionConfigEntry(opts, "session.load_model_format", "ORT"));
    checkFree(api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0"));
    checkFree(api->AddSessionConfigEntry(opts, "session.inter_op.allow_spinning", "0"));

    const auto fsOrt = utf8Path(rp.ortPath);
    OrtSession *created = nullptr;
    st = api->CreateSession(env, fsOrt.c_str(), opts, &created);
    api->ReleaseSessionOptions(opts);
    if (st != nullptr || created == nullptr) {
      if (st) api->ReleaseStatus(st);
      rerankerVocab.clear();
      return;
    }
    rerankerSession = created;
    rerankerLoadedStamp = stamp;
  }

  std::vector<float> scoreRerankerBatch(
      const std::string &precedingContext,
      const std::vector<std::string> &cands,
      const std::string &rightContext = {}) const {
    if (api == nullptr || rerankerSession == nullptr || memInfo == nullptr ||
        !rerankerVocab.loaded() || cands.empty()) {
      return {};
    }
    constexpr size_t kKvEvictStride = 16;
    constexpr size_t kMaxRightContextChars = 4;
    constexpr float kRightContextWeight = 0.65f;
    constexpr size_t kMaxPositionsGuard = 250;

    const auto &cfg = rerankerVocab.config();
    auto encodeText = [&](const std::string &text) {
      std::vector<int64_t> ids;
      for (const auto &ch : utf8Split(text)) {
        ids.push_back(rerankerVocab.idOfChar(ch));
      }
      return ids;
    };

    std::string ctxSimp = precedingContext;
    if (!ctxSimp.empty() && HanVariant::instance().loaded()) {
      ctxSimp = HanVariant::instance().toSimplified(ctxSimp);
    }
    std::vector<int64_t> rawCi;
    if (!ctxSimp.empty()) {
      rawCi = encodeText(ctxSimp);
    }

    // 提取光标右侧 1..4 个连续简体词表内常用汉字用于同趟双向打分
    std::vector<int64_t> rightTokens;
    if (!rightContext.empty()) {
      std::string rSimp = HanVariant::instance().loaded()
                              ? HanVariant::instance().toSimplified(rightContext)
                              : rightContext;
      for (const auto &ch : utf8Split(rSimp)) {
        const uint32_t cp = utf8Codepoint(ch);
        if (cp < 0x4E00 || cp > 0x9FFF) break;
        const int64_t id = rerankerVocab.idOfChar(ch);
        if (id == cfg.unkId) break;
        rightTokens.push_back(id);
        if (rightTokens.size() >= kMaxRightContextChars) break;
      }
    }

    std::vector<std::vector<int64_t>> bodies;
    bodies.reserve(cands.size());
    size_t maxCandLen = 1;
    for (const auto &c : cands) {
      auto b = encodeText(c);
      if (b.empty()) b.push_back(cfg.unkId);
      maxCandLen = std::max(maxCandLen, b.size());
      bodies.push_back(std::move(b));
    }

    std::lock_guard<std::mutex> kvLock(kvMutex);
    const size_t maxCtx =
        static_cast<size_t>(std::clamp(cfg.contextChars, 1, 128));
    const size_t maxStridedCtx = maxCtx + kKvEvictStride;
    const size_t oldM = kvCache.tokens.size();
    const bool cacheValid =
        kvCacheEnabled && oldM > 0 &&
        kvCache.k.size() ==
            static_cast<size_t>(cfg.layers) * cfg.heads * oldM * cfg.headDim &&
        kvCache.v.size() ==
            static_cast<size_t>(cfg.layers) * cfg.heads * oldM * cfg.headDim &&
        kvCache.h.size() == oldM * cfg.width &&
        kvCache.z.size() == oldM;

    // 步长 16 字符 KV-Cache 淘汰策略：
    // 允许活跃缓存沿增量扩展至 maxCtx + 16（80 字）后再整块淘汰 16 字回到 64 字，
    // 同时兼容调用方已截断为 64 字的滑动窗口，彻底消除每上屏 1 词就全量重算 64 字的 5x 抖动。
    std::vector<int64_t> ctx = {cfg.bosId};
    if (!rawCi.empty()) {
      bool attachedToCache = false;
      if (cacheValid && oldM >= 2) {
        const size_t oldChars = oldM - 1;
        // 情况 A：新输入未截断且直接延续当前缓存前缀，总长未超过 maxCtx + 16
        if (rawCi.size() <= maxStridedCtx && rawCi.size() >= oldChars &&
            std::equal(kvCache.tokens.begin() + 1, kvCache.tokens.end(),
                       rawCi.begin())) {
          ctx.insert(ctx.end(), rawCi.begin(), rawCi.end());
          attachedToCache = true;
        }
        // 情况 B：新输入已被截断到滑动窗口（如 64 字），尾部相对于缓存向右平移了 1..16 字
        if (!attachedToCache && rawCi.size() <= maxCtx && oldChars >= 16) {
          const size_t maxShift = std::min(kKvEvictStride, oldChars - 1);
          for (size_t shift = 1; shift <= maxShift; ++shift) {
            const size_t overlap = oldChars - shift;
            if (overlap < 16 || overlap > rawCi.size()) continue;
            if (std::equal(kvCache.tokens.begin() + 1 + static_cast<ptrdiff_t>(shift),
                           kvCache.tokens.end(), rawCi.begin())) {
              const size_t tailLen = rawCi.size() - overlap;
              if (oldChars + tailLen <= maxStridedCtx) {
                ctx.insert(ctx.end(), kvCache.tokens.begin() + 1,
                           kvCache.tokens.end());
                ctx.insert(ctx.end(),
                           rawCi.begin() + static_cast<ptrdiff_t>(overlap),
                           rawCi.end());
                attachedToCache = true;
              }
              break;
            }
          }
        }
      }
      if (!attachedToCache) {
        if (rawCi.size() > maxCtx) {
          rawCi.erase(rawCi.begin(),
                      rawCi.end() - static_cast<ptrdiff_t>(maxCtx));
        }
        ctx.insert(ctx.end(), rawCi.begin(), rawCi.end());
      }
    }
    const size_t M = ctx.size();

    // 防止位置索引超出模型 max_positions (256)
    while (!rightTokens.empty() && M + maxCandLen + rightTokens.size() > kMaxPositionsGuard) {
      rightTokens.pop_back();
    }
    const bool useRight = !rightTokens.empty();
    const size_t R = rightTokens.size();

    std::map<std::vector<int64_t>, size_t> prefIndex;
    std::vector<std::vector<int64_t>> prefixes;
    auto registerPrefix = [&](std::vector<int64_t> p) {
      if (prefIndex.find(p) == prefIndex.end()) {
        prefIndex[p] = prefixes.size();
        prefixes.push_back(std::move(p));
      }
    };
    for (const auto &b : bodies) {
      for (size_t t = 1; t < b.size(); ++t) {
        registerPrefix(std::vector<int64_t>(
            b.begin(), b.begin() + static_cast<ptrdiff_t>(t)));
      }
      if (useRight) {
        std::vector<int64_t> ext = b;
        registerPrefix(ext);
        for (size_t rt = 0; rt + 1 < R; ++rt) {
          ext.push_back(rightTokens[rt]);
          registerPrefix(ext);
        }
      }
    }
    const size_t P = prefixes.size();

    size_t common = 0;
    if (cacheValid) {
      const size_t maxCommon = std::min(oldM, M);
      while (common < maxCommon && kvCache.tokens[common] == ctx[common]) {
        ++common;
      }
    }
    const bool exactCtxHit = cacheValid && (common == M);
    const bool needCacheUpdate = kvCacheEnabled && !exactCtxHit;
    if (M - common + P == 0) {
      // ORT requires N >= 1; rewind one cached context token for scoring without mutating cache.
      common = M - 1;
    }
    const size_t newCtx = M - common;
    const size_t N = newCtx + P;
    const size_t totalCols = common + N;  // == M + P

    // Prepare cache_k/v/h/z tensors of length `common`.
    std::vector<float> slicedK;
    std::vector<float> slicedV;
    float dummyF = 0.0f;
    void *ptrK = &dummyF;
    void *ptrV = &dummyF;
    void *ptrH = &dummyF;
    void *ptrZ = &dummyF;
    const size_t lh = static_cast<size_t>(cfg.layers) * static_cast<size_t>(cfg.heads);
    const size_t hd = static_cast<size_t>(cfg.headDim);
    const size_t w = static_cast<size_t>(cfg.width);
    if (common > 0) {
      if (common == oldM) {
        ptrK = kvCache.k.data();
        ptrV = kvCache.v.data();
      } else {
        slicedK.resize(lh * common * hd);
        slicedV.resize(lh * common * hd);
        for (size_t i = 0; i < lh; ++i) {
          const size_t srcOff = i * oldM * hd;
          const size_t dstOff = i * common * hd;
          std::copy_n(kvCache.k.data() + srcOff, common * hd, slicedK.data() + dstOff);
          std::copy_n(kvCache.v.data() + srcOff, common * hd, slicedV.data() + dstOff);
        }
        ptrK = slicedK.data();
        ptrV = slicedV.data();
      }
      ptrH = kvCache.h.data();
      ptrZ = kvCache.z.data();
    }

    std::vector<int64_t> nodes;
    std::vector<int64_t> positions;
    nodes.reserve(N);
    positions.reserve(N);
    for (size_t i = 0; i < newCtx; ++i) {
      nodes.push_back(ctx[common + i]);
      positions.push_back(static_cast<int64_t>(common + i));
    }
    for (const auto &p : prefixes) {
      nodes.push_back(p.back());
      positions.push_back(static_cast<int64_t>(M + p.size() - 1));
    }

    std::vector<uint8_t> visible(N * totalCols, 0);
    for (size_t i = 0; i < newCtx; ++i) {
      const size_t rowOff = i * totalCols;
      for (size_t j = 0; j <= common + i; ++j) {
        visible[rowOff + j] = 1;
      }
    }
    for (size_t pi = 0; pi < P; ++pi) {
      const size_t rowOff = (newCtx + pi) * totalCols;
      for (size_t j = 0; j < M; ++j) {
        visible[rowOff + j] = 1;
      }
      const auto &p = prefixes[pi];
      for (size_t qi = 0; qi < P; ++qi) {
        const auto &q = prefixes[qi];
        if (q.size() <= p.size() && std::equal(q.begin(), q.end(), p.begin())) {
          visible[rowOff + M + qi] = 1;
        }
      }
    }

    const int64_t baseB = static_cast<int64_t>(bodies.size());
    const int64_t B = useRight ? (baseB * 2) : baseB;
    const int64_t Lb = static_cast<int64_t>(std::max(maxCandLen, R));
    std::vector<int64_t> candMat(static_cast<size_t>(B * Lb), 0);
    std::vector<int64_t> stepsMat(static_cast<size_t>(B * Lb), 0);
    std::vector<int64_t> lengths(static_cast<size_t>(B), 0);
    for (int64_t i = 0; i < baseB; ++i) {
      const auto &b = bodies[static_cast<size_t>(i)];
      lengths[static_cast<size_t>(i)] = static_cast<int64_t>(b.size());
      for (size_t t = 0; t < b.size(); ++t) {
        candMat[static_cast<size_t>(i * Lb + static_cast<int64_t>(t))] = b[t];
        stepsMat[static_cast<size_t>(i * Lb + static_cast<int64_t>(t))] =
            (t == 0)
                ? static_cast<int64_t>(M - 1)
                : static_cast<int64_t>(
                      M + prefIndex[std::vector<int64_t>(
                              b.begin(), b.begin() + static_cast<ptrdiff_t>(t))]);
      }
      if (useRight) {
        const int64_t ri = baseB + i;
        lengths[static_cast<size_t>(ri)] = static_cast<int64_t>(R);
        std::vector<int64_t> stepPref = b;
        for (size_t t = 0; t < R; ++t) {
          candMat[static_cast<size_t>(ri * Lb + static_cast<int64_t>(t))] =
              rightTokens[t];
          stepsMat[static_cast<size_t>(ri * Lb + static_cast<int64_t>(t))] =
              static_cast<int64_t>(M + prefIndex[stepPref]);
          stepPref.push_back(rightTokens[t]);
        }
      }
    }

    const int64_t sCK[4] = {cfg.layers, cfg.heads, static_cast<int64_t>(common), cfg.headDim};
    const int64_t sCH[2] = {static_cast<int64_t>(common), cfg.width};
    const int64_t sCZ[1] = {static_cast<int64_t>(common)};
    const int64_t sN[1] = {static_cast<int64_t>(N)};
    const int64_t sVis[2] = {static_cast<int64_t>(N), static_cast<int64_t>(totalCols)};
    const int64_t sBL[2] = {B, Lb};
    const int64_t sB[1] = {B};

    OrtValue *ins[10] = {};
    bool ok = true;
    auto mk = [&](int idx, void *data, size_t bytes, const int64_t *sh, size_t rank,
                  ONNXTensorElementDataType dt) {
      if (!ok) return;
      OrtStatus *st = api->CreateTensorWithDataAsOrtValue(
          memInfo, data, bytes, sh, rank, dt, &ins[idx]);
      if (st != nullptr || ins[idx] == nullptr) {
        if (st) api->ReleaseStatus(st);
        ok = false;
      }
    };
    mk(0, ptrK, lh * common * hd * sizeof(float), sCK, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(1, ptrV, lh * common * hd * sizeof(float), sCK, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(2, ptrH, common * w * sizeof(float), sCH, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(3, ptrZ, common * sizeof(float), sCZ, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(4, nodes.data(), nodes.size() * sizeof(int64_t), sN, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(5, positions.data(), positions.size() * sizeof(int64_t), sN, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(6, visible.data(), visible.size(), sVis, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL);
    mk(7, candMat.data(), candMat.size() * sizeof(int64_t), sBL, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(8, stepsMat.data(), stepsMat.size() * sizeof(int64_t), sBL, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(9, lengths.data(), lengths.size() * sizeof(int64_t), sB, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);

    std::vector<float> scores;
    OrtValue *outs[5] = {};
    const size_t numOuts = needCacheUpdate ? 5 : 1;
    if (ok) {
      const char *inNames[10] = {"cache_k", "cache_v", "cache_h", "cache_z",
                                 "nodes", "positions", "visible",
                                 "candidates", "steps", "lengths"};
      const char *outNames[5] = {"scores", "next_k", "next_v", "next_h", "next_z"};
      OrtStatus *rst = api->Run(rerankerSession, nullptr, inNames, ins, 10,
                                outNames, numOuts, outs);
      if (rst == nullptr && outs[0] != nullptr) {
        float *rawScores = nullptr;
        OrtStatus *mst =
            api->GetTensorMutableData(outs[0], reinterpret_cast<void **>(&rawScores));
        if (mst == nullptr && rawScores != nullptr) {
          if (!useRight) {
            scores.assign(rawScores, rawScores + baseB);
          } else {
            scores.resize(static_cast<size_t>(baseB));
            const float rLen = static_cast<float>(R);
            for (int64_t i = 0; i < baseB; ++i) {
              const float cLen = static_cast<float>(bodies[static_cast<size_t>(i)].size());
              const float logPc = rawScores[i] * cLen;
              const float logPr = rawScores[baseB + i] * rLen;
              scores[static_cast<size_t>(i)] =
                  (logPc + kRightContextWeight * logPr) / cLen;
            }
          }
        } else if (mst != nullptr) {
          api->ReleaseStatus(mst);
        }

        if (needCacheUpdate && !scores.empty() &&
            outs[1] && outs[2] && outs[3] && outs[4]) {
          auto getDims = [&](OrtValue *val) -> std::vector<int64_t> {
            std::vector<int64_t> dims;
            OrtTensorTypeAndShapeInfo *info = nullptr;
            if (OrtStatus *ist = api->GetTensorTypeAndShape(val, &info);
                ist == nullptr && info != nullptr) {
              size_t rank = 0;
              if (OrtStatus *rst2 = api->GetDimensionsCount(info, &rank);
                  rst2 == nullptr && rank > 0) {
                dims.resize(rank);
                if (OrtStatus *gst = api->GetDimensions(info, dims.data(), rank);
                    gst != nullptr) {
                  api->ReleaseStatus(gst);
                  dims.clear();
                }
              } else if (rst2 != nullptr) {
                api->ReleaseStatus(rst2);
              }
              api->ReleaseTensorTypeAndShapeInfo(info);
            } else if (ist != nullptr) {
              api->ReleaseStatus(ist);
            }
            return dims;
          };
          const auto dk = getDims(outs[1]);
          const auto dv = getDims(outs[2]);
          const auto dh = getDims(outs[3]);
          const auto dz = getDims(outs[4]);
          float *pk = nullptr, *pv = nullptr, *ph = nullptr, *pz = nullptr;
          auto getData = [&](OrtValue *val, float **dst) -> bool {
            OrtStatus *st = api->GetTensorMutableData(val, reinterpret_cast<void **>(dst));
            if (st != nullptr) {
              api->ReleaseStatus(st);
              return false;
            }
            return *dst != nullptr;
          };
          const bool gotPtrs = getData(outs[1], &pk) && getData(outs[2], &pv) &&
                               getData(outs[3], &ph) && getData(outs[4], &pz);
          const bool shapesOk = gotPtrs &&
              dk.size() == 4 && dv == dk &&
              dk[0] == cfg.layers && dk[1] == cfg.heads && dk[3] == cfg.headDim &&
              dh.size() == 2 && dh[0] == dk[2] && dh[1] == cfg.width &&
              dz.size() == 1 && dz[0] == dk[2];
          if (shapesOk) {
            const size_t outLen = static_cast<size_t>(dk[2]);
            if (outLen == totalCols) {
              // Cumulative output: [0..M-1] holds updated full context cache.
              std::vector<float> nextK(lh * M * hd);
              std::vector<float> nextV(lh * M * hd);
              for (size_t i = 0; i < lh; ++i) {
                const size_t srcOff = i * outLen * hd;
                const size_t dstOff = i * M * hd;
                std::copy_n(pk + srcOff, M * hd, nextK.data() + dstOff);
                std::copy_n(pv + srcOff, M * hd, nextV.data() + dstOff);
              }
              std::vector<float> nextH(ph, ph + M * w);
              std::vector<float> nextZ(pz, pz + M);
              kvCache.tokens = ctx;
              kvCache.k = std::move(nextK);
              kvCache.v = std::move(nextV);
              kvCache.h = std::move(nextH);
              kvCache.z = std::move(nextZ);
            } else if (outLen == N) {
              // Delta-only output: concat sliced_cache[0..common-1] + next[0..newCtx-1].
              const float *baseK = (common > 0) ? static_cast<const float *>(ptrK) : nullptr;
              const float *baseV = (common > 0) ? static_cast<const float *>(ptrV) : nullptr;
              const float *baseH = (common > 0) ? static_cast<const float *>(ptrH) : nullptr;
              const float *baseZ = (common > 0) ? static_cast<const float *>(ptrZ) : nullptr;
              std::vector<float> nextK(lh * M * hd);
              std::vector<float> nextV(lh * M * hd);
              for (size_t i = 0; i < lh; ++i) {
                const size_t dstOff = i * M * hd;
                if (common > 0) {
                  std::copy_n(baseK + i * common * hd, common * hd, nextK.data() + dstOff);
                  std::copy_n(baseV + i * common * hd, common * hd, nextV.data() + dstOff);
                }
                std::copy_n(pk + i * outLen * hd, newCtx * hd, nextK.data() + dstOff + common * hd);
                std::copy_n(pv + i * outLen * hd, newCtx * hd, nextV.data() + dstOff + common * hd);
              }
              std::vector<float> nextH(M * w);
              std::vector<float> nextZ(M);
              if (common > 0) {
                std::copy_n(baseH, common * w, nextH.data());
                std::copy_n(baseZ, common, nextZ.data());
              }
              std::copy_n(ph, newCtx * w, nextH.data() + common * w);
              std::copy_n(pz, newCtx, nextZ.data() + common);
              kvCache.tokens = ctx;
              kvCache.k = std::move(nextK);
              kvCache.v = std::move(nextV);
              kvCache.h = std::move(nextH);
              kvCache.z = std::move(nextZ);
            }
          }
        }
      } else if (rst != nullptr) {
        api->ReleaseStatus(rst);
      }
    }
    for (OrtValue *ov : outs) {
      if (ov) api->ReleaseValue(ov);
    }
    for (OrtValue *v : ins) {
      if (v) api->ReleaseValue(v);
    }
    return scores;
  }

  ~Impl() {
    releaseSession();
    if (api && env) {
      api->ReleaseEnv(env);
      env = nullptr;
    }
    if (dll) {
#ifdef _WIN32
      FreeLibrary(dll);
#else
      dlclose(dll);
#endif
      dll = nullptr;
    }
  }
#endif
};

#if ZG_HAS_ORT_C_API
namespace {
std::mutex g_bundledRerankerMutex;
}  // namespace
#endif

OnnxSentenceGuessRunner::Impl &OnnxSentenceGuessRunner::bundledReranker() {
  // 有意使用进程级常驻单例，避免进程退出时 dlopen 加载的 libonnxruntime.so 先析构导致 ~Impl() 释放崩溃
  static Impl *runner = new Impl();
  return *runner;
}

bool OnnxSentenceGuessRunner::loadBundledReranker(const std::string &sharedDir) {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
  if (runner.rerankerSession != nullptr) return true;
  auto dir = sharedDir + "/rerank";
  if (!resolveGuessRerankerPaths(dir).valid()) dir = systemSharedDir() + "/rerank";
  if (runner.ensureRuntime()) runner.ensureRerankerLoaded(dir);
  if (runner.rerankerSession != nullptr && runner.rerankerVocab.loaded()) {
    // 预热空上下文 BOS KV-Cache（P=0），避免首轮动态量化批次污染 BOS 隐状态导致跨次评分漂移
    (void)runner.scoreRerankerBatch("", {"的"});
  }
  return runner.rerankerSession != nullptr;
#else
  (void)sharedDir;
  return false;
#endif
}

bool OnnxSentenceGuessRunner::isBundledRerankerLoaded() {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
  return runner.rerankerSession != nullptr && runner.rerankerVocab.loaded();
#else
  return false;
#endif
}

void OnnxSentenceGuessRunner::unloadBundledReranker() {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
  runner.releaseReranker();
#endif
}

bool OnnxSentenceGuessRunner::isTextInRerankerVocab(const std::string &text) {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
  if (!runner.rerankerVocab.loaded()) return true;
  const std::string simp = HanVariant::instance().loaded()
                               ? HanVariant::instance().toSimplified(text)
                               : text;
  const int64_t unkId = runner.rerankerVocab.config().unkId;
  for (const auto &ch : utf8Split(simp)) {
    if (runner.rerankerVocab.idOfChar(ch) == unkId) return false;
  }
  return true;
#else
  (void)text;
  return true;
#endif
}

void OnnxSentenceGuessRunner::clearRerankerKvCache() {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(runner.kvMutex);
  runner.kvCache.clear();
#endif
}

void OnnxSentenceGuessRunner::setRerankerKvCacheEnabled(bool enabled) {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(runner.kvMutex);
  runner.kvCacheEnabled = enabled;
  if (!enabled) runner.kvCache.clear();
#else
  (void)enabled;
#endif
}

void OnnxSentenceGuessRunner::warmRerankerContext(const std::string &context) {
#if ZG_HAS_ORT_C_API
  if (context.empty()) return;
  auto &runner = bundledReranker();
  {
    std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
    if (!runner.rerankerSession || !runner.rerankerVocab.loaded()) return;
  }
  // 使用单字探测推进左上下文 KV-Cache，不影响打字线程局部候选缓存
  (void)runner.scoreRerankerBatch(context, {"的"});
#else
  (void)context;
#endif
}

std::vector<float> OnnxSentenceGuessRunner::rankOrdinaryCandidates(
    const std::string &context,
    const std::vector<std::string> &words,
    int64_t *latencyUsOut,
    bool *cacheHitOut,
    const std::string &rightContext) {
  if (latencyUsOut) *latencyUsOut = 0;
  if (cacheHitOut) *cacheHitOut = false;
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  {
    std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
    if (!runner.rerankerSession || !runner.rerankerVocab.loaded()) return {};
    const int64_t unkId = runner.rerankerVocab.config().unkId;
    // 编码里出现词表外的字时保留原序，避免把专名当作通用占位符。
    for (const auto &word : words) {
      for (const auto &ch : utf8Split(word)) {
        if (runner.rerankerVocab.idOfChar(ch) == unkId) return {};
      }
    }
  }
  // 同一输入可能在预编辑、翻页和空格确认时重复装配。只缓存当前线程的最后一次结果。
  struct Batch {
    std::string context;
    std::string rightContext;
    std::vector<std::string> words;
    std::vector<float> scores;
  };
  static thread_local Batch last;
  if (last.context == context && last.rightContext == rightContext &&
      last.words == words) {
    if (cacheHitOut) *cacheHitOut = true;
    return last.scores;
  }
  const auto start = std::chrono::steady_clock::now();
  auto scores = runner.scoreRerankerBatch(context, words, rightContext);
  const int64_t elapsed = std::chrono::duration_cast<std::chrono::microseconds>(
                              std::chrono::steady_clock::now() - start)
                              .count();
  if (latencyUsOut) *latencyUsOut = elapsed;
  if (scores.size() == words.size()) {
    last = {context, rightContext, words, scores};
  }
  return scores;
#else
  (void)context;
  (void)words;
  (void)rightContext;
  return {};
#endif
}

std::vector<float> OnnxSentenceGuessRunner::rankCandidates(
    const std::string &context,
    const std::vector<std::string> &words,
    const std::string &rightContext) {
  return rankOrdinaryCandidates(context, words, nullptr, nullptr, rightContext);
}

std::vector<float> OnnxSentenceGuessRunner::scoreVoiceClauses(
    const std::string &context, const std::vector<std::string> &clauses) {
#if ZG_HAS_ORT_C_API
  if (clauses.empty()) return {};
  auto &runner = bundledReranker();
  std::lock_guard<std::mutex> lock(g_bundledRerankerMutex);
  if (!runner.rerankerSession || !runner.rerankerVocab.loaded()) return {};
  const int64_t unkId = runner.rerankerVocab.config().unkId;
  for (const auto &clause : clauses) {
    if (clause.empty()) return {};
    for (const auto &ch : utf8Split(clause)) {
      if (runner.rerankerVocab.idOfChar(ch) == unkId) return {};
    }
  }
  return runner.scoreRerankerBatch(context, clauses);
#else
  (void)context;
  (void)clauses;
  return {};
#endif
}

OnnxSentenceGuessRunner::OnnxSentenceGuessRunner()
    : impl_(std::make_unique<Impl>()) {}

OnnxSentenceGuessRunner::~OnnxSentenceGuessRunner() = default;

bool OnnxSentenceGuessRunner::compiledWithOrt() {
#if ZG_HAS_ORT_C_API
  return true;
#else
  return false;
#endif
}

void OnnxSentenceGuessRunner::setModelsDir(const std::string &dir) {
  if (impl_->modelsDir != dir) {
    impl_->modelsDir = dir;
    unload();
  }
}

void OnnxSentenceGuessRunner::setProvider(const std::string &provider) {
  const std::string norm = normalizeAcceleratorProvider(provider);
  if (impl_->requestedProvider != norm) {
    impl_->requestedProvider = norm;
    unload();
  }
}

std::string OnnxSentenceGuessRunner::activeProvider() const {
  return impl_->activeProvider;
}

std::string OnnxSentenceGuessRunner::providerFallbackReason() const {
  return impl_->fallbackReason;
}

bool OnnxSentenceGuessRunner::isLoaded() const {
#if ZG_HAS_ORT_C_API
  return impl_->session != nullptr && impl_->vocab.loaded();
#else
  return false;
#endif
}

void OnnxSentenceGuessRunner::unload() {
#if ZG_HAS_ORT_C_API
  impl_->releaseSession(/*resetDiscoveryCache=*/true);
#else
  impl_->vocab.clear();
  impl_->loadedStamp.clear();
  impl_->cachedDir.clear();
  impl_->cachedDirStamp.clear();
  impl_->cachedEpResolved = false;
  impl_->cachedEp.reset();
  impl_->cachedModelPath.clear();
  impl_->cachedVocabPath.clear();
#endif
}

bool OnnxSentenceGuessRunner::trimEncodedInputForStaticSeq(
    EncodedGuessInput &encoded, size_t staticSeqLen) {
  if (staticSeqLen == 0 || encoded.inputIds.size() <= staticSeqLen) {
    return true;
  }
  const size_t overflow = encoded.inputIds.size() - staticSeqLen;
  const size_t availCtx =
      encoded.candidateOffset > 1 ? (encoded.candidateOffset - 1) : 0;
  if (overflow > availCtx) {
    return false;
  }
  const auto drop = static_cast<std::ptrdiff_t>(overflow);
  encoded.inputIds.erase(encoded.inputIds.begin() + 1,
                         encoded.inputIds.begin() + 1 + drop);
  if (encoded.attentionMask.size() >= 1 + overflow) {
    encoded.attentionMask.erase(encoded.attentionMask.begin() + 1,
                                encoded.attentionMask.begin() + 1 + drop);
  }
  if (encoded.tokenTypeIds.size() >= 1 + overflow) {
    encoded.tokenTypeIds.erase(encoded.tokenTypeIds.begin() + 1,
                               encoded.tokenTypeIds.begin() + 1 + drop);
  }
  encoded.candidateOffset -= overflow;
  return encoded.inputIds.size() <= staticSeqLen;
}

bool OnnxSentenceGuessRunner::ensureLoaded() {
#if !ZG_HAS_ORT_C_API
  return false;
#else
  const std::string dir =
      impl_->modelsDir.empty() ? guessModelsDir() : impl_->modelsDir;
  const bool wantNpu = (impl_->requestedProvider != "cpu");
  const std::string quickStamp = guessDirQuickStamp(dir);

  // Hot-path fast check FIRST: avoid discoverEpPlugins() (WinML/COM/registry/junction)
  // and 21k-line vocab/ONNX header scans on every 200ms typing pause.
  bool asyncNowReady = false;
  if (impl_->session != nullptr && impl_->vocab.loaded() &&
      dir == impl_->cachedDir && quickStamp == impl_->cachedDirStamp &&
      !impl_->cachedModelPath.empty() && !impl_->cachedVocabPath.empty()) {
    if (impl_->fallbackReason == "compiling_async" &&
        !impl_->asyncPendingCacheKey.empty()) {
      auto pollManifest = [&]() {
        const auto m = npu::readCacheManifest(impl_->asyncPendingCacheDir,
                                              impl_->asyncPendingCacheKey);
        if (m.status == npu::CacheStatus::Ready) {
          asyncNowReady = true;
          return true;
        }
        if (m.status == npu::CacheStatus::Failed ||
            m.status == npu::CacheStatus::SlowerThanCpu) {
          impl_->fallbackReason =
              m.reason.empty() ? npu::cacheStatusToString(m.status) : m.reason;
          impl_->asyncPendingCacheDir.clear();
          impl_->asyncPendingCacheKey.clear();
          return true;
        }
        return false;
      };
      if (!pollManifest() &&
          !npu::isAsyncCompileRunning(impl_->asyncPendingCacheDir,
                                      impl_->asyncPendingCacheKey)) {
        // Re-check manifest once after confirming child exit to close write-then-exit race.
        if (!pollManifest()) {
          if (!impl_->cachedEp.has_value() ||
              !npu::launchAsyncCompileWorker(impl_->cachedModelPath,
                                             impl_->cachedEp->id,
                                             impl_->asyncPendingCacheDir,
                                             impl_->asyncPendingCacheKey)) {
            impl_->fallbackReason = "compile_worker_failed";
            impl_->asyncPendingCacheDir.clear();
            impl_->asyncPendingCacheKey.clear();
          }
        }
      }
    }
    if (!asyncNowReady) {
      const std::string stamp =
          impl_->requestedProvider + "|" + impl_->cachedModelPath + "|" +
          fileStamp(impl_->cachedModelPath, impl_->cachedVocabPath);
      if (!stamp.empty() && stamp == impl_->loadedStamp) {
        if (!impl_->modelsDir.empty()) impl_->ensureRerankerLoaded(dir);
        return true;
      }
    }
  }

  // If model dir was already scanned and found empty, short-circuit until dir changes or unload().
  if (impl_->cachedEpResolved && dir == impl_->cachedDir &&
      quickStamp == impl_->cachedDirStamp &&
      (impl_->cachedModelPath.empty() || impl_->cachedVocabPath.empty())) {
    impl_->releaseSession(/*resetDiscoveryCache=*/false);
    return false;
  }

  if (!impl_->cachedEpResolved) {
    impl_->cachedEp =
        wantNpu ? npu::selectEpPlugin(impl_->requestedProvider) : std::nullopt;
    impl_->cachedEpResolved = true;
  }
  const auto &epOpt = impl_->cachedEp;

  if (dir != impl_->cachedDir || quickStamp != impl_->cachedDirStamp ||
      impl_->cachedModelPath.empty() || impl_->cachedVocabPath.empty()) {
    const auto activeCsc = resolveActiveGuessCscPaths(
        dir, /*preferNpuModel=*/wantNpu && epOpt.has_value());
    impl_->cachedDir = dir;
    impl_->cachedDirStamp = quickStamp;
    impl_->cachedModelPath = activeCsc.first;
    impl_->cachedVocabPath = activeCsc.second;
  }

  const std::string modelPath = impl_->cachedModelPath;
  const std::string vocabPath = impl_->cachedVocabPath;
  if (modelPath.empty() || vocabPath.empty()) {
    impl_->releaseSession(/*resetDiscoveryCache=*/false);
    return false;
  }

  const std::string stamp = impl_->requestedProvider + "|" + modelPath + "|" +
                            fileStamp(modelPath, vocabPath);
  if (!asyncNowReady && impl_->session != nullptr && impl_->vocab.loaded() &&
      !stamp.empty() && stamp == impl_->loadedStamp) {
    if (!impl_->modelsDir.empty()) impl_->ensureRerankerLoaded(dir);
    return true;
  }
  impl_->releaseSession(/*resetDiscoveryCache=*/false);
  if (!impl_->ensureRuntime()) {
    return false;
  }
  if (!impl_->vocab.load(vocabPath)) {
    return false;
  }

  const OrtApi *api = impl_->api;
  auto checkFree = [&](OrtStatus *s) {
    if (s) api->ReleaseStatus(s);
  };

  auto createCpuSession = [&](const std::string &path) -> OrtSession * {
    OrtSessionOptions *opts = nullptr;
    OrtStatus *st = api->CreateSessionOptions(&opts);
    if (st != nullptr || opts == nullptr) {
      if (st) api->ReleaseStatus(st);
      return nullptr;
    }
    checkFree(api->SetIntraOpNumThreads(opts, 2));
    checkFree(api->SetInterOpNumThreads(opts, 1));
    checkFree(api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL));
    checkFree(api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0"));
    checkFree(api->AddSessionConfigEntry(opts, "session.inter_op.allow_spinning", "0"));
    OrtSession *s = nullptr;
    const auto fsPath = utf8Path(path);
    st = api->CreateSession(impl_->env, fsPath.c_str(), opts, &s);
    api->ReleaseSessionOptions(opts);
    if (st != nullptr || s == nullptr) {
      if (st) api->ReleaseStatus(st);
      return nullptr;
    }
    return s;
  };

  OrtSession *created = nullptr;
  impl_->activeProvider = "cpu";
  impl_->fallbackReason = wantNpu ? "ep_not_available" : "configured_cpu";

  auto cleanupFailedCreated = [&]() {
    if (created != nullptr) {
      api->ReleaseSession(created);
      created = nullptr;
    }
    if (!impl_->registeredEpName.empty()) {
      npu::unregisterPluginEpIfNeeded(api, impl_->maxOrtApiVersion, impl_->env,
                                      impl_->registeredEpName);
      impl_->registeredEpName.clear();
    }
    impl_->activeProvider = "cpu";
    impl_->staticBatchSize = 0;
    impl_->staticSeqLen = 0;
    impl_->vocab.clear();
  };

  if (wantNpu && epOpt.has_value()) {
    const npu::ModelInspection insp = npu::inspectOnnxModelForNpu(modelPath);
    if (!insp.npuCompatible) {
      impl_->fallbackReason = insp.reason;
    } else {
      const npu::HardwareNpuInfo hw = npu::detectHardwareNpu();
      const std::string cacheDir = npu::npuCacheDir();
      const std::string cacheKey =
          npu::computeModelCacheKey(modelPath, *epOpt, hw.driverVersion);
      const npu::CacheManifest manifest =
          npu::readCacheManifest(cacheDir, cacheKey);

      if (manifest.status == npu::CacheStatus::Ready &&
          !manifest.contextModel.empty()) {
        OrtSessionOptions *opts = nullptr;
        if (OrtStatus *st = api->CreateSessionOptions(&opts);
            st == nullptr && opts != nullptr) {
          checkFree(api->SetIntraOpNumThreads(opts, 2));
          checkFree(api->SetInterOpNumThreads(opts, 1));
          checkFree(api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0"));
          checkFree(api->AddSessionConfigEntry(opts, "session.inter_op.allow_spinning", "0"));
          std::vector<std::pair<std::string, std::string>> epOpts;
          const auto att = npu::attachPluginEpToSessionOptions(
              api, impl_->maxOrtApiVersion, impl_->env, opts, *epOpt, epOpts);
          if (att.attached) {
            OrtStatus *cst = api->CreateSession(
                impl_->env, utf8Path(manifest.contextModel).c_str(), opts, &created);
            if (cst == nullptr && created != nullptr) {
              impl_->activeProvider = epOpt->id;
              impl_->fallbackReason = "ok";
              impl_->registeredEpName = att.registrationName;
            } else {
              if (cst) api->ReleaseStatus(cst);
              npu::unregisterPluginEpIfNeeded(api, impl_->maxOrtApiVersion,
                                              impl_->env, att.registrationName);
              impl_->fallbackReason = "ep_session_failed";
            }
          } else {
            impl_->fallbackReason = att.error;
          }
          api->ReleaseSessionOptions(opts);
        } else if (st != nullptr) {
          api->ReleaseStatus(st);
        }
      } else if (manifest.status == npu::CacheStatus::Missing) {
        // Never compile in-process inside IME server: kick off isolated worker and serve on CPU meanwhile.
        if (npu::launchAsyncCompileWorker(modelPath, epOpt->id, cacheDir, cacheKey)) {
          impl_->asyncPendingCacheDir = cacheDir;
          impl_->asyncPendingCacheKey = cacheKey;
          impl_->fallbackReason = "compiling_async";
        } else {
          impl_->asyncPendingCacheDir.clear();
          impl_->asyncPendingCacheKey.clear();
          impl_->fallbackReason = "compile_spawn_failed";
        }
      } else {
        impl_->fallbackReason =
            manifest.reason.empty() ? npu::cacheStatusToString(manifest.status)
                                    : manifest.reason;
      }
    }
  }

  if (created == nullptr) {
    created = createCpuSession(modelPath);
    if (created == nullptr) {
      cleanupFailedCreated();
      return false;
    }
  }

  OrtAllocator *allocator = nullptr;
  OrtStatus *st = api->GetAllocatorWithDefaultOptions(&allocator);
  if (st != nullptr || allocator == nullptr) {
    if (st) api->ReleaseStatus(st);
    cleanupFailedCreated();
    return false;
  }

  size_t numInputs = 0;
  size_t numOutputs = 0;
  checkFree(api->SessionGetInputCount(created, &numInputs));
  checkFree(api->SessionGetOutputCount(created, &numOutputs));

  std::vector<std::string> inputNames;
  size_t inputIdsIndex = 0;
  for (size_t i = 0; i < numInputs; ++i) {
    char *name = nullptr;
    OrtStatus *nst = api->SessionGetInputName(created, i, allocator, &name);
    if (nst == nullptr && name != nullptr) {
      if (icaseEquals(name, "input_ids")) inputIdsIndex = i;
      inputNames.emplace_back(name);
      checkFree(api->AllocatorFree(allocator, name));
    } else if (nst != nullptr) {
      api->ReleaseStatus(nst);
    }
  }
  // Detect static [batch, seq_len] input constraints (required for NPU static-QDQ models).
  impl_->staticBatchSize = 0;
  impl_->staticSeqLen = 0;
  if (numInputs > 0) {
    OrtTypeInfo *ti = nullptr;
    if (OrtStatus *tst = api->SessionGetInputTypeInfo(created, inputIdsIndex, &ti);
        tst == nullptr && ti != nullptr) {
      const OrtTensorTypeAndShapeInfo *tti = nullptr;
      if (OrtStatus *cst = api->CastTypeInfoToTensorInfo(ti, &tti);
          cst == nullptr && tti != nullptr) {
        size_t nd = 0;
        if (OrtStatus *dst = api->GetDimensionsCount(tti, &nd);
            dst == nullptr && nd == 2) {
          int64_t dims[2] = {0, 0};
          if (OrtStatus *gst = api->GetDimensions(tti, dims, 2); gst == nullptr) {
            if (dims[0] > 0) impl_->staticBatchSize = static_cast<size_t>(dims[0]);
            if (dims[1] > 0) impl_->staticSeqLen = static_cast<size_t>(dims[1]);
          } else {
            api->ReleaseStatus(gst);
          }
        } else if (dst != nullptr) {
          api->ReleaseStatus(dst);
        }
      } else if (cst != nullptr) {
        api->ReleaseStatus(cst);
      }
      api->ReleaseTypeInfo(ti);
    } else if (tst != nullptr) {
      api->ReleaseStatus(tst);
    }
  }
  std::vector<std::string> outputNames;
  for (size_t i = 0; i < numOutputs; ++i) {
    char *name = nullptr;
    OrtStatus *nst = api->SessionGetOutputName(created, i, allocator, &name);
    if (nst == nullptr && name != nullptr) {
      outputNames.emplace_back(name);
      checkFree(api->AllocatorFree(allocator, name));
    } else if (nst != nullptr) {
      api->ReleaseStatus(nst);
    }
  }
  if (inputNames.empty() || outputNames.empty()) {
    cleanupFailedCreated();
    return false;
  }

  impl_->inputIdsName = inputNames.front();
  impl_->attentionMaskName.clear();
  impl_->tokenTypeIdsName.clear();
  for (const auto &n : inputNames) {
    if (icaseEquals(n, "input_ids")) impl_->inputIdsName = n;
    else if (icaseContains(n, "mask")) impl_->attentionMaskName = n;
    else if (icaseContains(n, "type")) impl_->tokenTypeIdsName = n;
  }
  impl_->outputName = outputNames.front();
  for (const auto &n : outputNames) {
    if (icaseEquals(n, "logits")) {
      impl_->outputName = n;
      break;
    }
  }

  impl_->session = created;
  impl_->loadedStamp = stamp;
  if (!impl_->modelsDir.empty()) impl_->ensureRerankerLoaded(dir);
  return true;
#endif
}

std::string OnnxSentenceGuessRunner::run(const SentenceGuessRequest &request) {
#if !ZG_HAS_ORT_C_API
  (void)request;
  return {};
#else
  if (!shouldTriggerSentenceGuess(request.rawInput, request.candidate,
                                  request.doublePinyin)) {
    return {};
  }
  if (!ensureLoaded()) {
    return {};
  }
  EncodedGuessInput encoded = encodeSentenceGuessInput(
      impl_->vocab, request.candidate, request.precedingContext,
      /*appendTrailingPeriod=*/true);
  // If loaded model uses a static sequence length (e.g. NPU QDQ [1, 64]), drop
  // overflow tokens right after [CLS] from the already-extracted trailing context
  // and shift candidateOffset accordingly (works reliably even with multi-sentence context).
  if (impl_->staticSeqLen > 0 && encoded.inputIds.size() > impl_->staticSeqLen) {
    if (!trimEncodedInputForStaticSeq(encoded, impl_->staticSeqLen)) {
      return {};
    }
  }
  const size_t seqLen = encoded.inputIds.size();
  const size_t candLen = encoded.simplifiedChars.size();
  if (seqLen < 4 || candLen == 0) return {};

  const OrtApi *api = impl_->api;
  auto runSingleOrBatch = [&](const int64_t *idsData,
                              const int64_t *maskData,
                              const int64_t *typesData,
                              size_t batch,
                              size_t effectiveSeq,
                              std::vector<float> &outBuf,
                              size_t &outSeq,
                              size_t &vocabDim) -> bool {
    const int64_t shape[2] = {static_cast<int64_t>(batch),
                              static_cast<int64_t>(effectiveSeq)};
    std::vector<const char *> inNames;
    std::vector<OrtValue *> inValues;
    auto addTensor = [&](const std::string &name,
                         const int64_t *dataPtr,
                         size_t elemCount) -> bool {
      if (name.empty()) return true;
      OrtValue *val = nullptr;
      OrtStatus *st = api->CreateTensorWithDataAsOrtValue(
          impl_->memInfo, const_cast<int64_t *>(dataPtr),
          elemCount * sizeof(int64_t), shape, 2,
          ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &val);
      if (st != nullptr || val == nullptr) {
        if (st) api->ReleaseStatus(st);
        return false;
      }
      inNames.push_back(name.c_str());
      inValues.push_back(val);
      return true;
    };

    const size_t totalElems = batch * effectiveSeq;
    const bool ok = addTensor(impl_->inputIdsName, idsData, totalElems) &&
                    addTensor(impl_->attentionMaskName, maskData, totalElems) &&
                    addTensor(impl_->tokenTypeIdsName, typesData, totalElems);

    OrtValue *outVal = nullptr;
    bool extracted = false;
    if (ok) {
      const char *outNamePtr = impl_->outputName.c_str();
      OrtStatus *st = api->Run(impl_->session, nullptr, inNames.data(),
                               inValues.data(), inValues.size(), &outNamePtr, 1,
                               &outVal);
      if (st == nullptr && outVal != nullptr) {
        OrtTensorTypeAndShapeInfo *info = nullptr;
        if (OrtStatus *ist = api->GetTensorTypeAndShape(outVal, &info);
            ist == nullptr && info != nullptr) {
          size_t dimsCount = 0;
          if (OrtStatus *dst = api->GetDimensionsCount(info, &dimsCount);
              dst == nullptr && dimsCount == 3) {
            int64_t dims[3] = {0, 0, 0};
            if (OrtStatus *gst = api->GetDimensions(info, dims, 3);
                gst == nullptr && dims[0] == static_cast<int64_t>(batch) &&
                dims[1] > 0 && dims[2] > 0) {
              outSeq = static_cast<size_t>(dims[1]);
              vocabDim = static_cast<size_t>(dims[2]);
              float *rawLogits = nullptr;
              if (encoded.candidateOffset + candLen <= outSeq) {
                OrtStatus *mst = api->GetTensorMutableData(
                    outVal, reinterpret_cast<void **>(&rawLogits));
                if (mst == nullptr && rawLogits != nullptr) {
                  outBuf.assign(rawLogits,
                                rawLogits + batch * outSeq * vocabDim);
                  extracted = true;
                } else if (mst != nullptr) {
                  api->ReleaseStatus(mst);
                }
              }
            } else if (gst != nullptr) {
              api->ReleaseStatus(gst);
            }
          } else if (dst != nullptr) {
            api->ReleaseStatus(dst);
          }
          api->ReleaseTensorTypeAndShapeInfo(info);
        } else if (ist != nullptr) {
          api->ReleaseStatus(ist);
        }
      } else if (st != nullptr) {
        api->ReleaseStatus(st);
      }
    }

    if (outVal) api->ReleaseValue(outVal);
    for (OrtValue *v : inValues) api->ReleaseValue(v);
    return extracted;
  };

  auto runForwardBatch = [&](std::vector<int64_t> &ids,
                             std::vector<int64_t> &mask,
                             std::vector<int64_t> &types,
                             size_t batch,
                             std::vector<float> &outBuf,
                             size_t &outSeq,
                             size_t &vocabDim) -> bool {
    const size_t targetSeq =
        (impl_->staticSeqLen > 0) ? impl_->staticSeqLen : seqLen;
    if (seqLen > targetSeq) return false;

    std::vector<int64_t> paddedIds;
    std::vector<int64_t> paddedMask;
    std::vector<int64_t> paddedTypes;
    const int64_t *idsPtr = ids.data();
    const int64_t *maskPtr = mask.data();
    const int64_t *typesPtr = types.data();
    if (targetSeq != seqLen) {
      paddedIds.assign(batch * targetSeq, 0);
      paddedMask.assign(batch * targetSeq, 0);
      paddedTypes.assign(batch * targetSeq, 0);
      for (size_t b = 0; b < batch; ++b) {
        for (size_t t = 0; t < seqLen; ++t) {
          paddedIds[b * targetSeq + t] = ids[b * seqLen + t];
          paddedMask[b * targetSeq + t] = mask[b * seqLen + t];
          paddedTypes[b * targetSeq + t] = types[b * seqLen + t];
        }
      }
      idsPtr = paddedIds.data();
      maskPtr = paddedMask.data();
      typesPtr = paddedTypes.data();
    }

    // Static batch=1 models (e.g. NPU QDQ) execute multi-item batches as sequential B=1 slices.
    if (impl_->staticBatchSize == 1 && batch > 1) {
      outBuf.clear();
      outSeq = 0;
      vocabDim = 0;
      for (size_t b = 0; b < batch; ++b) {
        std::vector<float> sliceOut;
        size_t sSeq = 0;
        size_t sVocab = 0;
        if (!runSingleOrBatch(idsPtr + b * targetSeq, maskPtr + b * targetSeq,
                              typesPtr + b * targetSeq, 1, targetSeq, sliceOut,
                              sSeq, sVocab)) {
          return false;
        }
        if (b == 0) {
          outSeq = sSeq;
          vocabDim = sVocab;
          outBuf.reserve(batch * outSeq * vocabDim);
        } else if (sSeq != outSeq || sVocab != vocabDim) {
          return false;
        }
        outBuf.insert(outBuf.end(), sliceOut.begin(), sliceOut.end());
      }
      return !outBuf.empty();
    }

    return runSingleOrBatch(idsPtr, maskPtr, typesPtr, batch, targetSeq,
                            outBuf, outSeq, vocabDim);
  };

  // Pass 1：带尾句号的标准前向（快速命中所有同音/近音高置信度错字，约 12~15ms）
  std::vector<float> logits1;
  size_t outSeq1 = 0;
  size_t vocabDim1 = 0;
  if (!runForwardBatch(encoded.inputIds, encoded.attentionMask,
                       encoded.tokenTypeIds, 1, logits1, outSeq1, vocabDim1)) {
    return {};
  }

  std::vector<GuessPositionLogits> positions1;
  positions1.reserve(candLen);
  for (size_t i = 0; i < candLen; ++i) {
    const size_t tokenPos = encoded.candidateOffset + i;
    const float *row = logits1.data() + tokenPos * vocabDim1;
    const int32_t origId = static_cast<int32_t>(encoded.inputIds[tokenPos]);
    positions1.push_back(extractGuessPositionTopK(
        row, vocabDim1, origId, impl_->vocab, 64, 1.0f));
  }

  const auto &ranker = impl_->modelsDir.empty() ? bundledReranker() : *impl_;
  const bool hasReranker = ranker.rerankerSession != nullptr && ranker.rerankerVocab.loaded();

  // 无重排模型时保持 V3 单模型快速路径
  if (!hasReranker) {
    const auto pass1 = scoreSentenceGuess(request, positions1, {}, /*maskPass=*/false);
    if (pass1.has_value()) {
      return pass1->text;
    }
  }

  // V5 双模型模式：
  // 1) 先汇总「键盘词格召回 + MacBERT Pass 1 + 同音成词」（按窗口均衡配额，最多 32 条），
  //    由 msime 25M 一次前缀树打分终审；若已命中高置信整句直接返回（跳过 Pass 2 省 ~15ms）；
  // 2) 若首轮未命中强结果，再对可疑位置执行 MacBERT Pass 2 [MASK]/[MASK][MASK] 补全非邻键错字并二次重排。
  auto appendUnique = [&](std::vector<GuessProposal> &dest,
                          std::unordered_map<std::string, size_t> &indexMap,
                          const std::vector<GuessProposal> &list,
                          size_t maxTotal) {
    for (const auto &p : list) {
      if (p.text.empty() || p.text == encoded.simplifiedCandidate) continue;
      auto it = indexMap.find(p.text);
      if (it == indexMap.end()) {
        if (dest.size() >= maxTotal) continue;
        indexMap[p.text] = dest.size();
        dest.push_back(p);
      } else if (p.totalKeyCost < dest[it->second].totalKeyCost ||
                 (p.totalKeyCost == dest[it->second].totalKeyCost &&
                  p.lexAdj > dest[it->second].lexAdj)) {
        dest[it->second] = p;
      }
    }
  };

  auto rerankCandidates =
      [&](const std::vector<GuessProposal> &props) -> std::optional<SentenceGuessResult> {
    if (props.empty()) return std::nullopt;
    std::vector<std::string> batchCands;
    batchCands.reserve(1 + props.size());
    batchCands.push_back(encoded.simplifiedCandidate);
    for (const auto &p : props) batchCands.push_back(p.text);
    const std::vector<float> scores =
        ranker.scoreRerankerBatch(request.precedingContext, batchCands,
                                  request.rightContext);
    return selectBestRerankedGuess(request, props, scores);
  };

  std::unordered_map<std::string, size_t> scoredIndex;
  std::optional<SentenceGuessResult> bestSoFar;
  if (hasReranker) {
    std::vector<GuessProposal> stage1Props;
    stage1Props.reserve(32);
    // 优先保留键盘词格的窗口轮询多样性，再并入 MacBERT Pass 1 与同音单字成词
    appendUnique(stage1Props, scoredIndex,
                 proposeKeyboardLatticeCandidates(request), 26);
    appendUnique(stage1Props, scoredIndex,
                 proposeSentenceGuessPass1(request, positions1), 30);
    appendUnique(stage1Props, scoredIndex,
                 proposeHomophoneLexiconCandidates(request), 32);
    bestSoFar = rerankCandidates(stage1Props);
    if (bestSoFar.has_value() && bestSoFar->score >= 4.0) {
      return bestSoFar->text;
    }
  }

  // Pass 2：若首轮未给出强置信度改写，跳过受保护专名后，
  // 合并最多 2 个单字 [MASK] + 最多 2 个相邻双字 [MASK][MASK] 跨度做单次批量前向，
  // 补齐非邻键漏键错字（如全拼/双拼「我的电脑花了→坏了」）与双字强耦合误打。
  const int32_t maskId = impl_->vocab.maskId();
  if (candLen >= 3 && maskId >= 0) {
    const std::vector<bool> protectedMask =
        computeGuessProtectedMask(encoded.simplifiedChars, request.protectedWords);
    const std::vector<size_t> suspicious = selectSuspiciousGuessPositions(
        encoded.simplifiedChars, positions1, 4, protectedMask);
    if (!suspicious.empty()) {
      std::vector<size_t> singles;
      for (size_t idx : suspicious) {
        if (singles.size() < 2) singles.push_back(idx);
      }
      const std::vector<size_t> spans = selectSuspiciousGuessSpans(
          encoded.simplifiedChars, suspicious, protectedMask, 2);
      const size_t batch = singles.size() + spans.size();
      if (batch > 0) {
        std::vector<int64_t> batchIds;
        batchIds.reserve(batch * seqLen);
        for (size_t sIdx : singles) {
          const size_t maskPos = encoded.candidateOffset + sIdx;
          for (size_t j = 0; j < seqLen; ++j) {
            batchIds.push_back(j == maskPos ? static_cast<int64_t>(maskId)
                                            : encoded.inputIds[j]);
          }
        }
        for (size_t sp : spans) {
          const size_t m0 = encoded.candidateOffset + sp;
          const size_t m1 = m0 + 1;
          for (size_t j = 0; j < seqLen; ++j) {
            batchIds.push_back((j == m0 || j == m1) ? static_cast<int64_t>(maskId)
                                                    : encoded.inputIds[j]);
          }
        }
        std::vector<int64_t> batchMask(batch * seqLen, 1);
        std::vector<int64_t> batchTypes(batch * seqLen, 0);

        std::vector<float> logits2;
        size_t outSeq2 = 0;
        size_t vocabDim2 = 0;
        if (runForwardBatch(batchIds, batchMask, batchTypes, batch, logits2,
                            outSeq2, vocabDim2)) {
          std::vector<GuessPositionLogits> positions2(candLen);
          for (size_t k = 0; k < singles.size(); ++k) {
            const size_t candIdx = singles[k];
            const size_t tokenPos = encoded.candidateOffset + candIdx;
            const float *row = logits2.data() + (k * outSeq2 + tokenPos) * vocabDim2;
            const int32_t origId = static_cast<int32_t>(encoded.inputIds[tokenPos]);
            positions2[candIdx] = extractGuessPositionTopK(
                row, vocabDim2, origId, impl_->vocab, 64, 1.5f);
          }
          std::vector<GuessSpanLogits> spanLogits;
          spanLogits.reserve(spans.size());
          for (size_t k = 0; k < spans.size(); ++k) {
            const size_t sp = spans[k];
            const size_t rowIdx = singles.size() + k;
            const size_t tp0 = encoded.candidateOffset + sp;
            const size_t tp1 = tp0 + 1;
            GuessSpanLogits item;
            item.startIndex = sp;
            item.first = extractGuessPositionTopK(
                logits2.data() + (rowIdx * outSeq2 + tp0) * vocabDim2, vocabDim2,
                static_cast<int32_t>(encoded.inputIds[tp0]), impl_->vocab, 64, 1.5f);
            item.second = extractGuessPositionTopK(
                logits2.data() + (rowIdx * outSeq2 + tp1) * vocabDim2, vocabDim2,
                static_cast<int32_t>(encoded.inputIds[tp1]), impl_->vocab, 64, 1.5f);
            spanLogits.push_back(std::move(item));
          }

          if (hasReranker) {
            const auto p2All =
                proposeSentenceGuessPass2(request, positions2, spanLogits);
            std::vector<GuessProposal> stage2Props;
            std::unordered_map<std::string, size_t> s2Index;
            for (const auto &p : p2All) {
              if (scoredIndex.count(p.text) > 0) continue;
              appendUnique(stage2Props, s2Index, {p}, 16);
            }
            const auto best2 = rerankCandidates(stage2Props);
            if (best2.has_value() &&
                (!bestSoFar.has_value() || best2->score > bestSoFar->score)) {
              bestSoFar = best2;
            }
          } else {
            const auto pass2Single =
                scoreSentenceGuess(request, positions2, {}, /*maskPass=*/true);
            const auto pass2Span = scoreSentenceGuessSpans(request, spanLogits);
            if (pass2Span.has_value() &&
                (!pass2Single.has_value() || pass2Span->score >= pass2Single->score)) {
              return pass2Span->text;
            }
            return pass2Single.has_value() ? pass2Single->text : std::string();
          }
        }
      }
    }
  }

  return bestSoFar.has_value() ? bestSoFar->text : std::string();
#endif
}

SentenceGuessWorker::SentenceGuessWorker() = default;

SentenceGuessWorker::~SentenceGuessWorker() { shutdown(); }

void SentenceGuessWorker::setReadyCallback(ReadyCallback cb) {
  std::lock_guard<std::mutex> lock(mutex_);
  readyCb_ = std::move(cb);
}

void SentenceGuessWorker::setCustomInferForTest(CustomInferFn fn) {
  std::lock_guard<std::mutex> lock(mutex_);
  customInfer_ = std::move(fn);
}

void SentenceGuessWorker::setProvider(const std::string &provider) {
  const std::string norm = normalizeAcceleratorProvider(provider);
  std::lock_guard<std::mutex> lock(mutex_);
  if (requestedProvider_ == norm) return;
  requestedProvider_ = norm;
  providerDirty_ = true;
  if (threadStarted_) {
    cv_.notify_one();
  } else {
    runner_.setProvider(norm);
    providerDirty_ = false;
  }
}

void SentenceGuessWorker::ensureThreadStartedLocked() {
  if (threadStarted_ || stopping_) return;
  threadStarted_ = true;
  worker_ = std::thread([this]() { workerLoop(); });
}

void SentenceGuessWorker::schedule(uint64_t sessionId, uint64_t generation,
                                   SentenceGuessRequest request,
                                   int debounceMs) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (stopping_) return;
  latestGen_[sessionId] = generation;
  ready_.erase(sessionId);
  PendingTask task;
  task.sessionId = sessionId;
  task.generation = generation;
  task.request = std::move(request);
  task.runAt = std::chrono::steady_clock::now() +
               std::chrono::milliseconds(std::max(0, debounceMs));
  pending_ = std::move(task);
  ensureThreadStartedLocked();
  cv_.notify_one();
}

void SentenceGuessWorker::cancel(uint64_t sessionId) {
  std::lock_guard<std::mutex> lock(mutex_);
  ++latestGen_[sessionId];
  ready_.erase(sessionId);
  if (pending_.has_value() && pending_->sessionId == sessionId) {
    pending_.reset();
    cv_.notify_one();
  }
}

void SentenceGuessWorker::requestUnload() {
  std::lock_guard<std::mutex> lock(mutex_);
  for (auto &kv : latestGen_) {
    ++kv.second;
  }
  ready_.clear();
  pending_.reset();
  unloadRequested_ = true;
  if (threadStarted_) {
    cv_.notify_one();
  } else {
    runner_.unload();
    unloadRequested_ = false;
  }
}

std::optional<std::string> SentenceGuessWorker::takeReady(
    uint64_t sessionId, uint64_t expectedGeneration) {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = ready_.find(sessionId);
  if (it == ready_.end()) return std::nullopt;
  if (it->second.generation < expectedGeneration) {
    ready_.erase(it);
    return std::nullopt;
  }
  if (it->second.generation != expectedGeneration) {
    return std::nullopt;
  }
  std::string text = std::move(it->second.text);
  ready_.erase(it);
  return text;
}

void SentenceGuessWorker::shutdown() {
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!threadStarted_) {
      runner_.unload();
      return;
    }
    stopping_ = true;
    pending_.reset();
    ready_.clear();
    readyCb_ = nullptr;
  }
  cv_.notify_all();
  if (worker_.joinable()) {
    worker_.join();
  }
  std::lock_guard<std::mutex> lock(mutex_);
  threadStarted_ = false;
  stopping_ = false;
}

void SentenceGuessWorker::workerLoop() {
  while (true) {
    PendingTask task;
    CustomInferFn customInfer;
    bool doUnload = false;
    bool applyProvider = false;
    std::string newProvider;
    {
      std::unique_lock<std::mutex> lock(mutex_);
      cv_.wait(lock, [this]() {
        return stopping_ || unloadRequested_ || providerDirty_ || pending_.has_value();
      });
      if (stopping_) break;
      if (providerDirty_) {
        providerDirty_ = false;
        applyProvider = true;
        newProvider = requestedProvider_;
      }
      if (unloadRequested_) {
        unloadRequested_ = false;
        doUnload = true;
      } else if (!applyProvider && pending_.has_value()) {
        const auto runAt = pending_->runAt;
        const uint64_t sid = pending_->sessionId;
        const uint64_t gen = pending_->generation;
        if (std::chrono::steady_clock::now() < runAt) {
          cv_.wait_until(lock, runAt, [this, sid, gen]() {
            return stopping_ || unloadRequested_ || providerDirty_ ||
                   !pending_.has_value() || pending_->sessionId != sid ||
                   pending_->generation != gen;
          });
          continue;
        }
        task = std::move(*pending_);
        pending_.reset();
        customInfer = customInfer_;
      } else if (!applyProvider) {
        continue;
      }
    }

    if (applyProvider) {
      runner_.setProvider(newProvider);
      if (doUnload) runner_.unload();
      continue;
    }
    if (doUnload) {
      runner_.unload();
      continue;
    }

    std::string guessed;
    try {
      guessed = customInfer ? customInfer(task.request)
                            : runner_.run(task.request);
    } catch (...) {
      guessed.clear();
    }

    if (guessed.empty() || guessed == task.request.candidate) {
      continue;
    }

    ReadyCallback cb;
    {
      std::lock_guard<std::mutex> lock(mutex_);
      if (stopping_) break;
      const auto it = latestGen_.find(task.sessionId);
      if (it == latestGen_.end() || it->second != task.generation) {
        continue;
      }
      ready_[task.sessionId] = {task.generation, std::move(guessed)};
      cb = readyCb_;
    }
    if (cb) {
      cb(task.sessionId, task.generation);
    }
  }
  runner_.unload();
}

}  // namespace zg
