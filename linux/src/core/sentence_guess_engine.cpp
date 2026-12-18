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
#include "core/paths.h"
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
  BertVocab vocab;
  std::string loadedStamp;
  std::string inputIdsName = "input_ids";
  std::string attentionMaskName;
  std::string tokenTypeIdsName;
  std::string outputName = "logits";

  RerankerVocab rerankerVocab;
  std::string rerankerLoadedStamp;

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
  }

  void releaseSession() {
    releaseReranker();
    if (api) {
      if (session) {
        api->ReleaseSession(session);
        session = nullptr;
      }
      if (memInfo) {
        api->ReleaseMemoryInfo(memInfo);
        memInfo = nullptr;
      }
    }
    vocab.clear();
    loadedStamp.clear();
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

  std::vector<float> scoreRerankerBatch(const std::string &precedingContext,
                                        const std::vector<std::string> &cands) const {
    if (api == nullptr || rerankerSession == nullptr || memInfo == nullptr ||
        !rerankerVocab.loaded() || cands.empty()) {
      return {};
    }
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
    std::vector<int64_t> ctx = {cfg.bosId};
    if (!ctxSimp.empty()) {
      auto ci = encodeText(ctxSimp);
      const size_t maxCtx = static_cast<size_t>(std::clamp(cfg.contextChars, 1, 128));
      if (ci.size() > maxCtx) {
        ci.erase(ci.begin(), ci.end() - static_cast<ptrdiff_t>(maxCtx));
      }
      ctx.insert(ctx.end(), ci.begin(), ci.end());
    }
    const int64_t nCtx = static_cast<int64_t>(ctx.size());

    std::vector<std::vector<int64_t>> bodies;
    bodies.reserve(cands.size());
    size_t maxLen = 1;
    for (const auto &c : cands) {
      auto b = encodeText(c);
      if (b.empty()) b.push_back(cfg.unkId);
      maxLen = std::max(maxLen, b.size());
      bodies.push_back(std::move(b));
    }

    std::map<std::vector<int64_t>, int64_t> prefIndex;
    std::vector<std::vector<int64_t>> prefixes;
    for (const auto &b : bodies) {
      for (size_t t = 1; t < b.size(); ++t) {
        std::vector<int64_t> p(b.begin(), b.begin() + static_cast<ptrdiff_t>(t));
        if (prefIndex.find(p) == prefIndex.end()) {
          prefIndex[p] = nCtx + static_cast<int64_t>(prefixes.size());
          prefixes.push_back(std::move(p));
        }
      }
    }

    const int64_t N = nCtx + static_cast<int64_t>(prefixes.size());
    std::vector<int64_t> nodes;
    std::vector<int64_t> positions;
    nodes.reserve(static_cast<size_t>(N));
    positions.reserve(static_cast<size_t>(N));
    for (int64_t i = 0; i < nCtx; ++i) {
      nodes.push_back(ctx[static_cast<size_t>(i)]);
      positions.push_back(i);
    }
    for (const auto &p : prefixes) {
      nodes.push_back(p.back());
      positions.push_back(nCtx + static_cast<int64_t>(p.size()) - 1);
    }

    std::vector<uint8_t> visible(static_cast<size_t>(N * N), 0);
    for (int64_t i = 0; i < nCtx; ++i) {
      for (int64_t j = 0; j <= i; ++j) {
        visible[static_cast<size_t>(i * N + j)] = 1;
      }
    }
    for (size_t pi = 0; pi < prefixes.size(); ++pi) {
      const int64_t row = nCtx + static_cast<int64_t>(pi);
      for (int64_t j = 0; j < nCtx; ++j) {
        visible[static_cast<size_t>(row * N + j)] = 1;
      }
      const auto &p = prefixes[pi];
      for (size_t qi = 0; qi < prefixes.size(); ++qi) {
        const auto &q = prefixes[qi];
        if (q.size() <= p.size() && std::equal(q.begin(), q.end(), p.begin())) {
          visible[static_cast<size_t>(row * N + (nCtx + static_cast<int64_t>(qi)))] = 1;
        }
      }
    }

    const int64_t B = static_cast<int64_t>(bodies.size());
    const int64_t Lb = static_cast<int64_t>(maxLen);
    std::vector<int64_t> candMat(static_cast<size_t>(B * Lb), 0);
    std::vector<int64_t> stepsMat(static_cast<size_t>(B * Lb), 0);
    std::vector<int64_t> lengths(static_cast<size_t>(B), 0);
    for (int64_t i = 0; i < B; ++i) {
      const auto &b = bodies[static_cast<size_t>(i)];
      lengths[static_cast<size_t>(i)] = static_cast<int64_t>(b.size());
      for (size_t t = 0; t < b.size(); ++t) {
        candMat[static_cast<size_t>(i * Lb + static_cast<int64_t>(t))] = b[t];
        stepsMat[static_cast<size_t>(i * Lb + static_cast<int64_t>(t))] =
            (t == 0)
                ? (nCtx - 1)
                : prefIndex[std::vector<int64_t>(b.begin(), b.begin() + static_cast<ptrdiff_t>(t))];
      }
    }

    float dummyF = 0.0f;
    const int64_t sCK[4] = {cfg.layers, cfg.heads, 0, cfg.headDim};
    const int64_t sCH[2] = {0, cfg.width};
    const int64_t sCZ[1] = {0};
    const int64_t sN[1] = {N};
    const int64_t sVis[2] = {N, N};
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
    mk(0, &dummyF, 0, sCK, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(1, &dummyF, 0, sCK, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(2, &dummyF, 0, sCH, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(3, &dummyF, 0, sCZ, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
    mk(4, nodes.data(), nodes.size() * sizeof(int64_t), sN, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(5, positions.data(), positions.size() * sizeof(int64_t), sN, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(6, visible.data(), visible.size(), sVis, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL);
    mk(7, candMat.data(), candMat.size() * sizeof(int64_t), sBL, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(8, stepsMat.data(), stepsMat.size() * sizeof(int64_t), sBL, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);
    mk(9, lengths.data(), lengths.size() * sizeof(int64_t), sB, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64);

    std::vector<float> scores;
    OrtValue *outVal = nullptr;
    if (ok) {
      const char *inNames[10] = {"cache_k", "cache_v", "cache_h", "cache_z",
                                 "nodes", "positions", "visible",
                                 "candidates", "steps", "lengths"};
      const char *outName = "scores";
      OrtStatus *rst = api->Run(rerankerSession, nullptr, inNames, ins, 10,
                                &outName, 1, &outVal);
      if (rst == nullptr && outVal != nullptr) {
        float *raw = nullptr;
        OrtStatus *mst =
            api->GetTensorMutableData(outVal, reinterpret_cast<void **>(&raw));
        if (mst == nullptr && raw != nullptr) {
          scores.assign(raw, raw + B);
        } else if (mst != nullptr) {
          api->ReleaseStatus(mst);
        }
      } else if (rst != nullptr) {
        api->ReleaseStatus(rst);
      }
    }
    if (outVal) api->ReleaseValue(outVal);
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

OnnxSentenceGuessRunner::Impl &OnnxSentenceGuessRunner::bundledReranker() {
  static Impl runner;
  return runner;
}

bool OnnxSentenceGuessRunner::loadBundledReranker(const std::string &sharedDir) {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  static std::once_flag once;
  std::call_once(once, [&] {
    auto dir = sharedDir + "/rerank";
    if (!resolveGuessRerankerPaths(dir).valid()) dir = systemSharedDir() + "/rerank";
    if (runner.ensureRuntime()) runner.ensureRerankerLoaded(dir);
  });
  return runner.rerankerSession != nullptr;
#else
  return false;
#endif
}

std::vector<float> OnnxSentenceGuessRunner::rankCandidates(
    const std::string &context, const std::vector<std::string> &words) {
#if ZG_HAS_ORT_C_API
  auto &runner = bundledReranker();
  if (!runner.rerankerSession) return {};
  // 编码里出现词表外的字时保留原序，避免把专名当作通用占位符。
  for (const auto &word : words) {
    for (const auto &ch : utf8Split(word)) {
      if (runner.rerankerVocab.idOfChar(ch) == runner.rerankerVocab.config().unkId) return {};
    }
  }
  // 同一输入可能在预编辑、翻页和空格确认时重复装配。只缓存当前线程的最后一次结果。
  struct Batch {
    std::string context;
    std::vector<std::string> words;
    std::vector<float> scores;
  };
  static thread_local Batch last;
  if (last.context == context && last.words == words) return last.scores;
  auto scores = runner.scoreRerankerBatch(context, words);
  if (scores.size() == words.size()) last = {context, words, scores};
  return scores;
#else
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
  impl_->modelsDir = dir;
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
  impl_->releaseSession();
#else
  impl_->vocab.clear();
  impl_->loadedStamp.clear();
#endif
}

bool OnnxSentenceGuessRunner::ensureLoaded() {
#if !ZG_HAS_ORT_C_API
  return false;
#else
  const std::string dir =
      impl_->modelsDir.empty() ? guessModelsDir() : impl_->modelsDir;
  const auto activeCsc = resolveActiveGuessCscPaths(dir);
  const std::string &modelPath = activeCsc.first;
  const std::string &vocabPath = activeCsc.second;
  if (modelPath.empty() || vocabPath.empty()) {
    impl_->releaseSession();
    return false;
  }
  const std::string stamp = modelPath + "|" + fileStamp(modelPath, vocabPath);
  if (impl_->session != nullptr && impl_->vocab.loaded() &&
      !stamp.empty() && stamp == impl_->loadedStamp) {
    if (!impl_->modelsDir.empty()) impl_->ensureRerankerLoaded(dir);
    return true;
  }
  impl_->releaseSession();
  if (!impl_->ensureRuntime()) {
    return false;
  }
  if (!impl_->vocab.load(vocabPath)) {
    return false;
  }

  const OrtApi *api = impl_->api;
  OrtSessionOptions *opts = nullptr;
  OrtStatus *st = api->CreateSessionOptions(&opts);
  if (st != nullptr || opts == nullptr) {
    if (st) api->ReleaseStatus(st);
    impl_->vocab.clear();
    return false;
  }
  auto checkFree = [&](OrtStatus *s) {
    if (s) api->ReleaseStatus(s);
  };
  checkFree(api->SetIntraOpNumThreads(opts, 2));
  checkFree(api->SetInterOpNumThreads(opts, 1));
  checkFree(api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL));
  checkFree(api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0"));
  checkFree(api->AddSessionConfigEntry(opts, "session.inter_op.allow_spinning", "0"));

  const auto fsModel = utf8Path(modelPath);
  OrtSession *created = nullptr;
  st = api->CreateSession(impl_->env, fsModel.c_str(), opts, &created);
  api->ReleaseSessionOptions(opts);
  if (st != nullptr || created == nullptr) {
    if (st) api->ReleaseStatus(st);
    impl_->vocab.clear();
    return false;
  }

  OrtAllocator *allocator = nullptr;
  st = api->GetAllocatorWithDefaultOptions(&allocator);
  if (st != nullptr || allocator == nullptr) {
    if (st) api->ReleaseStatus(st);
    api->ReleaseSession(created);
    impl_->vocab.clear();
    return false;
  }

  size_t numInputs = 0;
  size_t numOutputs = 0;
  checkFree(api->SessionGetInputCount(created, &numInputs));
  checkFree(api->SessionGetOutputCount(created, &numOutputs));

  std::vector<std::string> inputNames;
  for (size_t i = 0; i < numInputs; ++i) {
    char *name = nullptr;
    OrtStatus *nst = api->SessionGetInputName(created, i, allocator, &name);
    if (nst == nullptr && name != nullptr) {
      inputNames.emplace_back(name);
      checkFree(api->AllocatorFree(allocator, name));
    } else if (nst != nullptr) {
      api->ReleaseStatus(nst);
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
    api->ReleaseSession(created);
    impl_->vocab.clear();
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
  const size_t seqLen = encoded.inputIds.size();
  const size_t candLen = encoded.simplifiedChars.size();
  if (seqLen < 4 || candLen == 0) return {};

  const OrtApi *api = impl_->api;
  auto runForwardBatch = [&](std::vector<int64_t> &ids,
                             std::vector<int64_t> &mask,
                             std::vector<int64_t> &types,
                             size_t batch,
                             std::vector<float> &outBuf,
                             size_t &outSeq,
                             size_t &vocabDim) -> bool {
    const int64_t shape[2] = {static_cast<int64_t>(batch),
                              static_cast<int64_t>(seqLen)};
    std::vector<const char *> inNames;
    std::vector<OrtValue *> inValues;
    auto addTensor = [&](const std::string &name,
                         std::vector<int64_t> &vec) -> bool {
      if (name.empty()) return true;
      OrtValue *val = nullptr;
      OrtStatus *st = api->CreateTensorWithDataAsOrtValue(
          impl_->memInfo, vec.data(), vec.size() * sizeof(int64_t), shape, 2,
          ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &val);
      if (st != nullptr || val == nullptr) {
        if (st) api->ReleaseStatus(st);
        return false;
      }
      inNames.push_back(name.c_str());
      inValues.push_back(val);
      return true;
    };

    const bool ok = addTensor(impl_->inputIdsName, ids) &&
                    addTensor(impl_->attentionMaskName, mask) &&
                    addTensor(impl_->tokenTypeIdsName, types);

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
        ranker.scoreRerankerBatch(request.precedingContext, batchCands);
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
    {
      std::unique_lock<std::mutex> lock(mutex_);
      cv_.wait(lock, [this]() {
        return stopping_ || unloadRequested_ || pending_.has_value();
      });
      if (stopping_) break;
      if (unloadRequested_) {
        unloadRequested_ = false;
        doUnload = true;
      } else if (pending_.has_value()) {
        const auto runAt = pending_->runAt;
        const uint64_t sid = pending_->sessionId;
        const uint64_t gen = pending_->generation;
        if (std::chrono::steady_clock::now() < runAt) {
          cv_.wait_until(lock, runAt, [this, sid, gen]() {
            return stopping_ || unloadRequested_ || !pending_.has_value() ||
                   pending_->sessionId != sid || pending_->generation != gen;
          });
          continue;
        }
        task = std::move(*pending_);
        pending_.reset();
        customInfer = customInfer_;
      } else {
        continue;
      }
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
