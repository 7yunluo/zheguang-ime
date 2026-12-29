// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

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

#include "core/guess_model.h"
#include "core/npu_runtime.h"
#include "core/paths.h"
#include "core/sentence_guess_engine.h"
#include "core/sentence_guess_scorer.h"
#include "core/settings.h"

#define ZG_CHECK(cond)                                                     \
  do {                                                                     \
    if (!(cond)) {                                                         \
      std::fprintf(stderr, "[FAIL] %s:%d: %s\n", __FILE__, __LINE__, #cond); \
      std::exit(1);                                                        \
    }                                                                      \
  } while (0)

namespace {

namespace fs = std::filesystem;

// Minimal ONNX protobuf writer for self-contained graph inspection unit tests.
void appendVarint(std::vector<uint8_t> &buf, uint64_t v) {
  while (true) {
    uint8_t b = static_cast<uint8_t>(v & 0x7Fu);
    v >>= 7;
    if (v != 0) {
      buf.push_back(static_cast<uint8_t>(b | 0x80u));
    } else {
      buf.push_back(b);
      break;
    }
  }
}

void appendFieldVarint(std::vector<uint8_t> &buf, uint32_t fn, uint64_t v) {
  appendVarint(buf, (static_cast<uint64_t>(fn) << 3) | 0u);
  appendVarint(buf, v);
}

void appendFieldBytes(std::vector<uint8_t> &buf, uint32_t fn,
                      const std::vector<uint8_t> &data) {
  appendVarint(buf, (static_cast<uint64_t>(fn) << 3) | 2u);
  appendVarint(buf, data.size());
  buf.insert(buf.end(), data.begin(), data.end());
}

void appendFieldStr(std::vector<uint8_t> &buf, uint32_t fn,
                    const std::string &s) {
  appendVarint(buf, (static_cast<uint64_t>(fn) << 3) | 2u);
  appendVarint(buf, s.size());
  buf.insert(buf.end(), s.begin(), s.end());
}

std::vector<uint8_t> makeInputValueInfo(const std::string &name,
                                        int32_t elemType,
                                        const std::vector<int64_t> &dims) {
  std::vector<uint8_t> shape;
  for (int64_t d : dims) {
    std::vector<uint8_t> dim;
    if (d > 0) {
      appendFieldVarint(dim, 1, static_cast<uint64_t>(d));
    } else {
      appendFieldStr(dim, 2, "seq_len");
    }
    appendFieldBytes(shape, 1, dim);
  }
  std::vector<uint8_t> tensorType;
  appendFieldVarint(tensorType, 1, static_cast<uint64_t>(elemType));
  appendFieldBytes(tensorType, 2, shape);
  std::vector<uint8_t> typeProto;
  appendFieldBytes(typeProto, 1, tensorType);
  std::vector<uint8_t> vi;
  appendFieldStr(vi, 1, name);
  appendFieldBytes(vi, 2, typeProto);
  return vi;
}

std::vector<uint8_t> makeNode(const std::string &opType,
                              const std::string &name) {
  std::vector<uint8_t> n;
  appendFieldStr(n, 1, "X");
  appendFieldStr(n, 2, "Y");
  appendFieldStr(n, 3, name);
  appendFieldStr(n, 4, opType);
  return n;
}

std::vector<uint8_t> buildTestOnnx(const std::vector<std::string> &ops,
                                   const std::vector<int64_t> &inputDims) {
  std::vector<uint8_t> graph;
  for (size_t i = 0; i < ops.size(); ++i) {
    appendFieldBytes(graph, 1, makeNode(ops[i], "n" + std::to_string(i)));
  }
  appendFieldStr(graph, 2, "g");
  appendFieldBytes(graph, 11, makeInputValueInfo("input_ids", 7, inputDims));

  std::vector<uint8_t> opset;
  appendFieldVarint(opset, 2, 17);

  std::vector<uint8_t> model;
  appendFieldVarint(model, 1, 8);  // ir_version = 8
  appendFieldBytes(model, 7, graph);
  appendFieldBytes(model, 8, opset);
  return model;
}

void writeBytes(const fs::path &p, const std::vector<uint8_t> &data) {
  std::ofstream out(p, std::ios::binary | std::ios::trunc);
  ZG_CHECK(out.good());
  out.write(reinterpret_cast<const char *>(data.data()),
            static_cast<std::streamsize>(data.size()));
  ZG_CHECK(out.good());
}

void testNormalizeAcceleratorProvider() {
  ZG_CHECK(zg::normalizeAcceleratorProvider("cpu") == "cpu");
  ZG_CHECK(zg::normalizeAcceleratorProvider("AUTO") == "auto");
  ZG_CHECK(zg::normalizeAcceleratorProvider("  NPU  ") == "npu");
  ZG_CHECK(zg::normalizeAcceleratorProvider("VitisAI") == "vitisai");
  ZG_CHECK(zg::normalizeAcceleratorProvider("OpenVINO") == "openvino");
  ZG_CHECK(zg::normalizeAcceleratorProvider("QNN") == "qnn");
  ZG_CHECK(zg::normalizeAcceleratorProvider("DirectML") == "directml");
  ZG_CHECK(zg::normalizeAcceleratorProvider("CUDA") == "cuda");
  ZG_CHECK(zg::normalizeAcceleratorProvider("CoreML") == "coreml");
  ZG_CHECK(zg::normalizeAcceleratorProvider("") == "cpu");
  ZG_CHECK(zg::normalizeAcceleratorProvider("invalid_ep") == "cpu");
  std::printf("[PASS] testNormalizeAcceleratorProvider\n");
}

void testOnnxGraphInspector(const fs::path &tmpDir) {
  // 1. .ort FlatBuffers magic "ORTM"
  {
    std::vector<uint8_t> ort(64, 0);
    ort[4] = 'O';
    ort[5] = 'R';
    ort[6] = 'T';
    ort[7] = 'M';
    const fs::path p = tmpDir / "test_rerank.ort";
    writeBytes(p, ort);
    const auto r = zg::npu::inspectOnnxModelForNpu(zg::pathToUtf8(p));
    ZG_CHECK(r.valid);
    ZG_CHECK(r.format == zg::npu::ModelFormat::OrtCpuFused);
    ZG_CHECK(!r.npuCompatible);
    ZG_CHECK(r.reason == "ort_cpu_fused");
  }

  // 2. DynamicQuantizeLinear + MatMulInteger
  {
    const fs::path p = tmpDir / "test_dyn.onnx";
    writeBytes(p, buildTestOnnx({"DynamicQuantizeLinear", "MatMulInteger", "Add"},
                                {1, -1}));
    const auto r = zg::npu::inspectOnnxModelForNpu(zg::pathToUtf8(p));
    ZG_CHECK(r.valid);
    ZG_CHECK(r.format == zg::npu::ModelFormat::OnnxDynamicInt8);
    ZG_CHECK(!r.npuCompatible);
    ZG_CHECK(r.dynamicQuantNodes == 2);
    ZG_CHECK(r.hasDynamicInputShapes);
    ZG_CHECK(r.reason == "model_dynamic_int8");
  }

  // 3. Static QDQ INT8 with static [1, 64] input
  {
    const fs::path p = tmpDir / "test_static_qdq.onnx";
    writeBytes(p, buildTestOnnx({"QuantizeLinear", "DequantizeLinear", "MatMul"},
                                {1, 64}));
    const auto r = zg::npu::inspectOnnxModelForNpu(zg::pathToUtf8(p));
    ZG_CHECK(r.valid);
    ZG_CHECK(r.format == zg::npu::ModelFormat::OnnxStaticQdq);
    ZG_CHECK(r.npuCompatible);
    ZG_CHECK(!r.hasDynamicInputShapes);
    ZG_CHECK(r.qdqNodes == 2);
    ZG_CHECK(r.inputs.size() == 1);
    ZG_CHECK(r.inputs[0].dims.size() == 2 && r.inputs[0].dims[0] == 1 &&
             r.inputs[0].dims[1] == 64);
    ZG_CHECK(r.reason == "ok");
  }

  // 4. QDQ with dynamic input shapes -> flagged dynamic_shapes
  {
    const fs::path p = tmpDir / "test_dyn_qdq.onnx";
    writeBytes(p, buildTestOnnx({"QuantizeLinear", "DequantizeLinear", "MatMul"},
                                {1, -1}));
    const auto r = zg::npu::inspectOnnxModelForNpu(zg::pathToUtf8(p));
    ZG_CHECK(r.valid);
    ZG_CHECK(r.format == zg::npu::ModelFormat::OnnxStaticQdq);
    ZG_CHECK(!r.npuCompatible);
    ZG_CHECK(r.hasDynamicInputShapes);
    ZG_CHECK(r.reason == "dynamic_shapes");
  }

  // 5. EPContext precompiled model
  {
    const fs::path p = tmpDir / "test_ctx.onnx";
    writeBytes(p, buildTestOnnx({"EPContext"}, {1, 64}));
    const auto r = zg::npu::inspectOnnxModelForNpu(zg::pathToUtf8(p));
    ZG_CHECK(r.valid);
    ZG_CHECK(r.format == zg::npu::ModelFormat::OnnxPreCompiledContext);
    ZG_CHECK(r.npuCompatible);
    ZG_CHECK(r.epContextNodes == 1);
    ZG_CHECK(r.reason == "ok");
  }

  std::printf("[PASS] testOnnxGraphInspector\n");
}

void testCacheManifestAndSherpaConfig(const fs::path &tmpDir) {
  const std::string cacheDir = zg::pathToUtf8(tmpDir / "cache");
  ZG_CHECK(zg::ensureDir(cacheDir));

  const fs::path dummyModel = tmpDir / "dummy.onnx";
  writeBytes(dummyModel, buildTestOnnx({"QuantizeLinear", "DequantizeLinear"}, {1, 64}));
  const fs::path dummyCtx = fs::path(cacheDir) / "key1.ctx.onnx";
  writeBytes(dummyCtx, buildTestOnnx({"EPContext"}, {1, 64}));

  zg::npu::EpPluginInfo ep;
  ep.id = "vitisai";
  ep.epName = "VitisAIExecutionProvider";
  ep.deviceType = "npu";
  ep.vendor = "AMD";
  ep.version = "2.1000.81.0";
  ep.libraryPath = "C:\\fake\\onnxruntime_vitisai_ep.dll";
  ep.resolvedLibraryPath = ep.libraryPath;
  ep.available = true;

  const std::string key1 = zg::npu::computeModelCacheKey(
      zg::pathToUtf8(dummyModel), ep, "32.0.20102.4480");
  const std::string key2 = zg::npu::computeModelCacheKey(
      zg::pathToUtf8(dummyModel), ep, "32.0.99999.0");
  ZG_CHECK(!key1.empty());
  ZG_CHECK(key1 != key2);  // Driver change must invalidate cache key!

  zg::npu::CacheManifest m;
  m.status = zg::npu::CacheStatus::Ready;
  m.cacheKey = key1;
  m.epName = ep.epName;
  m.epVersion = ep.version;
  m.driverVersion = "32.0.20102.4480";
  m.sourceModel = zg::pathToUtf8(dummyModel);
  m.contextModel = zg::pathToUtf8(dummyCtx);
  m.cpuMs = 6.71;
  m.npuMs = 0.43;
  m.compileMs = 2411.2;
  m.maxAbsDiff = 0.00125;
  m.reason = "ok";

  ZG_CHECK(zg::npu::writeCacheManifest(cacheDir, m));
  const auto loaded = zg::npu::readCacheManifest(cacheDir, key1);
  ZG_CHECK(loaded.status == zg::npu::CacheStatus::Ready);
  ZG_CHECK(loaded.epName == ep.epName);
  ZG_CHECK(loaded.contextModel == m.contextModel);
  ZG_CHECK(std::fabs(loaded.cpuMs - 6.71) < 0.01);
  ZG_CHECK(std::fabs(loaded.npuMs - 0.43) < 0.01);
  ZG_CHECK(loaded.reason == "ok");

  // Missing context file must downgrade Ready -> Missing!
  zg::removeFile(zg::pathToUtf8(dummyCtx));
  const auto missingCtx = zg::npu::readCacheManifest(cacheDir, key1);
  ZG_CHECK(missingCtx.status == zg::npu::CacheStatus::Missing);

  // Failed / SlowerThanCpu statuses must round-trip cleanly!
  m.status = zg::npu::CacheStatus::Failed;
  m.reason = "context_not_generated";
  ZG_CHECK(zg::npu::writeCacheManifest(cacheDir, m));
  const auto failedM = zg::npu::readCacheManifest(cacheDir, key1);
  ZG_CHECK(failedM.status == zg::npu::CacheStatus::Failed);
  ZG_CHECK(failedM.reason == "context_not_generated");

  // Sherpa Plugin EP v2 config writer
  const std::string cfgPath = zg::npu::writeSherpaPluginEpConfig(
      ep, cacheDir, zg::pathToUtf8(dummyCtx), true,
      {{"enable_cache_file_io_in_mem", "0"}});
  ZG_CHECK(!cfgPath.empty());
  const std::string cfgText = zg::readFile(cfgPath);
  ZG_CHECK(cfgText.find("ep_name=VitisAIExecutionProvider") != std::string::npos);
  ZG_CHECK(cfgText.find("ep_context_enable=1") != std::string::npos);
  ZG_CHECK(cfgText.find("opt.enable_cache_file_io_in_mem=0") != std::string::npos);

  ZG_CHECK(zg::npu::clearNpuCache(cacheDir));
  std::printf("[PASS] testCacheManifestAndSherpaConfig\n");
}

void testResolveActiveGuessCscPathsNpuAndFallback(const fs::path &tmpDir) {
  const fs::path dir = tmpDir / "csc_paths";
  std::error_code ec;
  fs::create_directories(dir, ec);

  // Build valid BERT vocab (>= BertVocab::kMinTokens = 10000 lines and >= kGuessVocabMinBytes)
  const fs::path vocabPath = dir / zg::kGuessVocabFileName;
  {
    std::ofstream vf(vocabPath, std::ios::binary | std::ios::trunc);
    ZG_CHECK(vf.good());
    vf << "[PAD]\n[UNK]\n[CLS]\n[SEP]\n[MASK]\n";
    for (int i = 0; i < 10500; ++i) {
      vf << "tok_" << i << "\n";
    }
    ZG_CHECK(vf.good());
  }
  ZG_CHECK(zg::isValidVocabFile(zg::pathToUtf8(vocabPath)));

  // Build valid ONNX payloads padded to >= kGuessModelMinBytes (20 MB) using a valid
  // protobuf field (ModelProto.doc_string = field 6, wire 2) so the 512-byte header has no tag=0.
  auto writeValidSizedOnnx = [&](const fs::path &p, const std::vector<std::string> &ops) {
    auto bytes = buildTestOnnx(ops, {1, 64});
    const uint64_t padLen = zg::kGuessModelMinBytes;
    appendVarint(bytes, (6ULL << 3) | 2ULL);
    appendVarint(bytes, padLen);
    std::ofstream out(p, std::ios::binary | std::ios::trunc);
    ZG_CHECK(out.good());
    out.write(reinterpret_cast<const char *>(bytes.data()),
              static_cast<std::streamsize>(bytes.size()));
    out.seekp(static_cast<std::streamoff>(bytes.size() + padLen - 1));
    char ch = 'a';
    out.write(&ch, 1);
    ZG_CHECK(out.good());
  };

  const fs::path cpuPath = dir / zg::kGuessModelFileName;
  const fs::path npuPath = dir / zg::kGuessNpuModelFileName;

  // Case 1: NPU-only install still resolves even when preferNpuModel == false!
  writeValidSizedOnnx(npuPath, {"QuantizeLinear", "DequantizeLinear", "MatMul"});
  ZG_CHECK(zg::isValidOnnxFile(zg::pathToUtf8(npuPath)));
  {
    const auto rCpuPref = zg::resolveActiveGuessCscPaths(zg::pathToUtf8(dir), false);
    ZG_CHECK(!rCpuPref.first.empty());
    ZG_CHECK(zg::utf8Path(rCpuPref.first).filename() == zg::kGuessNpuModelFileName);
    const auto rNpuPref = zg::resolveActiveGuessCscPaths(zg::pathToUtf8(dir), true);
    ZG_CHECK(!rNpuPref.first.empty());
    ZG_CHECK(zg::utf8Path(rNpuPref.first).filename() == zg::kGuessNpuModelFileName);
  }

  // Case 2: Both CPU and NPU models installed -> preferNpuModel switches cleanly!
  writeValidSizedOnnx(cpuPath, {"DynamicQuantizeLinear", "MatMulInteger"});
  ZG_CHECK(zg::isValidOnnxFile(zg::pathToUtf8(cpuPath)));
  {
    const auto rCpuPref = zg::resolveActiveGuessCscPaths(zg::pathToUtf8(dir), false);
    ZG_CHECK(!rCpuPref.first.empty());
    ZG_CHECK(zg::utf8Path(rCpuPref.first).filename() == zg::kGuessModelFileName);
    const auto rNpuPref = zg::resolveActiveGuessCscPaths(zg::pathToUtf8(dir), true);
    ZG_CHECK(!rNpuPref.first.empty());
    ZG_CHECK(zg::utf8Path(rNpuPref.first).filename() == zg::kGuessNpuModelFileName);
  }

  fs::remove_all(dir, ec);
  std::printf("[PASS] testResolveActiveGuessCscPathsNpuAndFallback\n");
}

void testEpDeduplicationAndCertifiedSafety() {
  using zg::npu::EpPluginInfo;

  // 1. Newer Appx vs older Appx (both orders) -> newer version always wins.
  {
    EpPluginInfo newer;
    newer.id = "vitisai";
    newer.epName = "VitisAIExecutionProvider";
    newer.source = "appx_workload";
    newer.version = "2.1000.81.0";
    newer.libraryPath = "C:\\WindowsApps\\VitisAI_2.1000.81.0\\ep.dll";
    newer.certified = true;
    newer.available = true;

    EpPluginInfo older = newer;
    older.version = "2.900.10.0";
    older.libraryPath = "C:\\WindowsApps\\VitisAI_2.900.10.0\\ep.dll";

    const auto m1 = zg::npu::mergeDiscoveredEpPlugins({newer, older});
    ZG_CHECK(m1.size() == 1);
    ZG_CHECK(m1[0].version == "2.1000.81.0");
    ZG_CHECK(m1[0].libraryPath == newer.libraryPath);
    ZG_CHECK(m1[0].certified);

    const auto m2 = zg::npu::mergeDiscoveredEpPlugins({older, newer});
    ZG_CHECK(m2.size() == 1);
    ZG_CHECK(m2[0].version == "2.1000.81.0");
    ZG_CHECK(m2[0].libraryPath == newer.libraryPath);
  }

  // 2. OS-signed WinML/Appx MUST outrank uncertified user_dir regardless of input order.
  {
    EpPluginInfo userEp;
    userEp.id = "vitisai";
    userEp.epName = "VitisAIExecutionProvider";
    userEp.source = "user_dir";
    userEp.version = "9.9.9.9";
    userEp.libraryPath = "C:\\Users\\test\\runtime\\ep\\onnxruntime_vitisai_ep.dll";
    userEp.certified = false;
    userEp.available = true;

    EpPluginInfo appxEp;
    appxEp.id = "vitisai";
    appxEp.epName = "VitisAIExecutionProvider";
    appxEp.source = "appx_workload";
    appxEp.version = "2.1000.81.0";
    appxEp.libraryPath = "C:\\WindowsApps\\VitisAI\\ep.dll";
    appxEp.certified = true;
    appxEp.available = true;

    EpPluginInfo winmlEp = appxEp;
    winmlEp.source = "winml_catalog";

    const auto mUserVsAppx = zg::npu::mergeDiscoveredEpPlugins({userEp, appxEp});
    ZG_CHECK(mUserVsAppx.size() == 1);
    ZG_CHECK(mUserVsAppx[0].source == "appx_workload");
    ZG_CHECK(mUserVsAppx[0].certified);

    const auto mAppxVsWinml = zg::npu::mergeDiscoveredEpPlugins({appxEp, winmlEp});
    ZG_CHECK(mAppxVsWinml.size() == 1);
    ZG_CHECK(mAppxVsWinml[0].source == "winml_catalog");
  }

  // 3. CRITICAL: Certified flag must NEVER propagate from discarded unavailable WinML/Appx
  //    entry onto an available uncertified user_dir DLL!
  {
    EpPluginInfo unavailOs;
    unavailOs.id = "openvino";
    unavailOs.epName = "OpenVINOExecutionProvider";
    unavailOs.source = "winml_catalog";
    unavailOs.version = "1.0.0.0";
    unavailOs.certified = true;
    unavailOs.available = false;

    EpPluginInfo availUser;
    availUser.id = "openvino";
    availUser.epName = "OpenVINOExecutionProvider";
    availUser.source = "user_dir";
    availUser.libraryPath = "C:\\Users\\test\\runtime\\ep\\openvino_ep.dll";
    availUser.certified = false;
    availUser.available = true;

    const auto m1 = zg::npu::mergeDiscoveredEpPlugins({unavailOs, availUser});
    ZG_CHECK(m1.size() == 1);
    ZG_CHECK(m1[0].source == "user_dir");
    ZG_CHECK(m1[0].available);
    ZG_CHECK(!m1[0].certified);

    const auto m2 = zg::npu::mergeDiscoveredEpPlugins({availUser, unavailOs});
    ZG_CHECK(m2.size() == 1);
    ZG_CHECK(m2[0].source == "user_dir");
    ZG_CHECK(m2[0].available);
    ZG_CHECK(!m2[0].certified);
  }

  std::printf("[PASS] testEpDeduplicationAndCertifiedSafety\n");
}

void testPathContainmentGuard(const fs::path &tmpDir) {
  const fs::path pkgRoot = tmpDir / "pkg_1.0";
  const fs::path siblingRoot = tmpDir / "pkg_1.0_evil";
  std::error_code ec;
  fs::create_directories(pkgRoot / "Public", ec);
  fs::create_directories(siblingRoot, ec);

  const fs::path insideDll = pkgRoot / "Public" / "ep.dll";
  const fs::path outsideDll = tmpDir / "outside.dll";
  const fs::path siblingDll = siblingRoot / "ep.dll";
  writeBytes(insideDll, {'M', 'Z'});
  writeBytes(outsideDll, {'M', 'Z'});
  writeBytes(siblingDll, {'M', 'Z'});

  const std::string rootStr = zg::pathToUtf8(pkgRoot);
  ZG_CHECK(zg::npu::isPathStrictlyContainedIn(zg::pathToUtf8(insideDll), rootStr));
  ZG_CHECK(!zg::npu::isPathStrictlyContainedIn(
      zg::pathToUtf8(pkgRoot / "Public" / ".." / ".." / "outside.dll"), rootStr));
  ZG_CHECK(!zg::npu::isPathStrictlyContainedIn(zg::pathToUtf8(siblingDll), rootStr));
  ZG_CHECK(!zg::npu::isPathStrictlyContainedIn(rootStr, rootStr));

  std::printf("[PASS] testPathContainmentGuard\n");
}

void testManifestJsonParserSafety(const fs::path &tmpDir) {
  const std::string cacheDir = zg::pathToUtf8(tmpDir / "json_cache");
  ZG_CHECK(zg::ensureDir(cacheDir));
  const fs::path dummyCtx = fs::path(cacheDir) / "escaped_key.ctx.onnx";
  writeBytes(dummyCtx, buildTestOnnx({"EPContext"}, {1, 64}));

  // Craft a manifest with embedded fake keys inside a string value, nested object
  // colliding keys, and \b / \f / \uXXXX / surrogate-pair escapes BEFORE real keys!
  const std::string ctxEscaped = [&]() {
    std::string s = zg::pathToUtf8(dummyCtx);
    std::string out;
    for (char c : s) {
      if (c == '\\') out += "\\\\";
      else if (c == '"') out += "\\\"";
      else out.push_back(c);
    }
    return out;
  }();

  const std::string rawJson =
      "{\n"
      "  \"source_model\": \"C:\\\\models\\\\\\\"status\\\":\\\"failed\\\"\\\\\\u4e2d\\u6587\\b\\f\\\\model.onnx\",\n"
      "  \"nested_meta\": {\"status\": \"failed\", \"cpu_ms\": 999.5, \"arr\": [{\"status\": \"missing\"}]},\n"
      "  \"status\": \"ready\",\n"
      "  \"cache_key\": \"escaped_key\",\n"
      "  \"ep_name\": \"VitisAIExecutionProvider\",\n"
      "  \"context_model\": \"" + ctxEscaped + "\",\n"
      "  \"cpu_ms\": 4.25,\n"
      "  \"npu_ms\": 0.55,\n"
      "  \"reason\": \"ok \\u667a\\u80fd \\ud83d\\ude80\"\n"
      "}\n";
  ZG_CHECK(zg::writeFile(zg::npu::cacheManifestPath(cacheDir, "escaped_key"), rawJson));

  const auto loaded = zg::npu::readCacheManifest(cacheDir, "escaped_key");
  ZG_CHECK(loaded.status == zg::npu::CacheStatus::Ready);
  ZG_CHECK(loaded.epName == "VitisAIExecutionProvider");
  ZG_CHECK(std::fabs(loaded.cpuMs - 4.25) < 1e-6);
  ZG_CHECK(std::fabs(loaded.npuMs - 0.55) < 1e-6);
  ZG_CHECK(loaded.sourceModel.find("\"status\":\"failed\"") != std::string::npos);
  ZG_CHECK(loaded.sourceModel.find("\xE4\xB8\xAD\xE6\x96\x87\b\f") != std::string::npos);
  ZG_CHECK(loaded.reason == "ok \xE6\x99\xBA\xE8\x83\xBD \xF0\x9F\x9A\x80");

  // Non-finite doubles in writeCacheManifest must be clamped to 0.0 (valid JSON).
  zg::npu::CacheManifest nanM;
  nanM.status = zg::npu::CacheStatus::Failed;
  nanM.cacheKey = "nan_key";
  nanM.epName = "VitisAIExecutionProvider";
  nanM.cpuMs = std::numeric_limits<double>::quiet_NaN();
  nanM.npuMs = std::numeric_limits<double>::infinity();
  nanM.compileMs = -std::numeric_limits<double>::infinity();
  nanM.maxAbsDiff = std::numeric_limits<double>::quiet_NaN();
  nanM.cosineSimilarity = std::numeric_limits<double>::quiet_NaN();
  nanM.reason = "nan_guard_check";
  ZG_CHECK(zg::npu::writeCacheManifest(cacheDir, nanM));
  const auto nanLoaded = zg::npu::readCacheManifest(cacheDir, "nan_key");
  ZG_CHECK(nanLoaded.status == zg::npu::CacheStatus::Failed);
  ZG_CHECK(nanLoaded.reason == "nan_guard_check");
  ZG_CHECK(std::isfinite(nanLoaded.cpuMs) && nanLoaded.cpuMs == 0.0);
  ZG_CHECK(std::isfinite(nanLoaded.npuMs) && nanLoaded.npuMs == 0.0);
  ZG_CHECK(std::isfinite(nanLoaded.maxAbsDiff) && nanLoaded.maxAbsDiff == 0.0);

  std::printf("[PASS] testManifestJsonParserSafety\n");
}

void testAccuracyGateCosineAndNonFinite() {
  // 1. Valid QDQ logits (range [-20, 20], max_abs_diff ~ 6.2, cosine >= 0.98) -> PASS!
  {
    std::vector<float> cpu(256), npu(256);
    for (size_t i = 0; i < cpu.size(); ++i) {
      cpu[i] = static_cast<float>((static_cast<int>(i % 41) - 20));
      npu[i] = cpu[i] + ((i == 10) ? 6.2f : 0.15f);
    }
    const auto r = zg::npu::evaluateOutputAccuracy(cpu, npu);
    ZG_CHECK(r.passed);
    ZG_CHECK(r.allFinite);
    ZG_CHECK(r.sizeMatched);
    ZG_CHECK(r.cosineSimilarity >= 0.98);
    ZG_CHECK(r.maxAbsDiff >= 6.1);
    ZG_CHECK(r.reason == "ok");
  }

  // 2. NaN in NPU output -> REJECT immediately as npu_output_non_finite!
  {
    std::vector<float> cpu = {1.0f, 2.0f, 3.0f};
    std::vector<float> npu = {1.0f, std::numeric_limits<float>::quiet_NaN(), 3.0f};
    const auto r = zg::npu::evaluateOutputAccuracy(cpu, npu);
    ZG_CHECK(!r.passed);
    ZG_CHECK(!r.allFinite);
    ZG_CHECK(r.reason == "npu_output_non_finite");
  }

  // 3. Inf in NPU output -> REJECT immediately as npu_output_non_finite!
  {
    std::vector<float> cpu = {1.0f, 2.0f, 3.0f};
    std::vector<float> npu = {1.0f, std::numeric_limits<float>::infinity(), 3.0f};
    const auto r = zg::npu::evaluateOutputAccuracy(cpu, npu);
    ZG_CHECK(!r.passed);
    ZG_CHECK(!r.allFinite);
    ZG_CHECK(r.reason == "npu_output_non_finite");
  }

  // 4. Size mismatch -> REJECT immediately as npu_output_non_finite!
  {
    std::vector<float> cpu = {1.0f, 2.0f, 3.0f};
    std::vector<float> npu = {1.0f, 2.0f};
    const auto r = zg::npu::evaluateOutputAccuracy(cpu, npu);
    ZG_CHECK(!r.passed);
    ZG_CHECK(!r.sizeMatched);
    ZG_CHECK(r.reason == "npu_output_non_finite");
  }

  // 5. All-zero NPU output against active CPU output -> REJECT as npu_accuracy_mismatch!
  {
    std::vector<float> cpu = {5.0f, -3.0f, 8.0f, -1.0f};
    std::vector<float> npu = {0.0f, 0.0f, 0.0f, 0.0f};
    const auto r = zg::npu::evaluateOutputAccuracy(cpu, npu);
    ZG_CHECK(!r.passed);
    ZG_CHECK(r.allFinite);
    ZG_CHECK(r.reason == "npu_accuracy_mismatch");
  }

  // 6. Corrupted/orthogonal output (cosine < 0.90) -> REJECT as npu_accuracy_mismatch!
  {
    std::vector<float> cpu = {10.0f, 0.0f, 10.0f, 0.0f};
    std::vector<float> npu = {0.0f, 10.0f, 0.0f, 10.0f};
    const auto r = zg::npu::evaluateOutputAccuracy(cpu, npu);
    ZG_CHECK(!r.passed);
    ZG_CHECK(r.cosineSimilarity < 0.1);
    ZG_CHECK(r.reason == "npu_accuracy_mismatch");
  }

  std::printf("[PASS] testAccuracyGateCosineAndNonFinite\n");
}

void testWin32CommandLineQuoting() {
  const std::vector<std::string> args = {
      "C:\\Program Files\\ZheGuang\\zheguang-cli.exe",
      "npu-compile",
      "C:\\cache\\",
      "C:\\My Cache Dir\\",
      "C:\\My Cache Dir\\\\",
      "embed\"quote",
      "slash\\\"quote",
      "two\\\\\"quote",
      "",
      "C:\\\xE7\x94\xA8\xE6\x88\xB7\\\xE6\x99\xA2\xE7\x8F\x96 \xE7\xBC\x93\xE5\xAD\x98\\",
  };

  std::string cmdLine;
  for (size_t i = 0; i < args.size(); ++i) {
    if (i > 0) cmdLine.push_back(' ');
    cmdLine += zg::npu::quoteWin32CommandLineArg(args[i]);
  }
  ZG_CHECK(zg::npu::quoteWin32CommandLineArg("") == "\"\"");
  ZG_CHECK(zg::npu::quoteWin32CommandLineArg("C:\\My Cache Dir\\") ==
           "\"C:\\My Cache Dir\\\\\"");
  ZG_CHECK(zg::npu::quoteWin32CommandLineArg("embed\"quote") ==
           "\"embed\\\"quote\"");

#ifdef _WIN32
  auto utf8ToWide = [](const std::string &s) -> std::wstring {
    if (s.empty()) return {};
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
    std::wstring w(static_cast<size_t>(n), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), n);
    return w;
  };
  const std::wstring cmdW = utf8ToWide(cmdLine);
  int argc = 0;
  LPWSTR *argv = CommandLineToArgvW(cmdW.c_str(), &argc);
  ZG_CHECK(argv != nullptr);
  ZG_CHECK(argc == static_cast<int>(args.size()));
  for (size_t i = 0; i < args.size(); ++i) {
    const std::wstring expected = utf8ToWide(args[i]);
    ZG_CHECK(std::wstring(argv[i]) == expected);
  }
  LocalFree(argv);
#endif

  std::printf("[PASS] testWin32CommandLineQuoting\n");
}

void testStaticShapeLongContextTrim() {
  // Build a minimal valid BertVocab containing special tokens, punctuation, and test Han chars.
  std::vector<std::string> lines;
  lines.reserve(zg::BertVocab::kMinTokens + 64);
  lines.push_back("[PAD]");
  lines.push_back("[UNK]");
  lines.push_back("[CLS]");
  lines.push_back("[SEP]");
  lines.push_back("[MASK]");
  lines.push_back("\xE3\x80\x82");  // 。

  // 20 distinct Han chars for earlier sentence + 16 distinct for trailing clause + 48 for candidate.
  auto encodeBmp = [](uint32_t cp) -> std::string {
    std::string out;
    out.push_back(static_cast<char>(0xE0u | ((cp >> 12) & 0x0Fu)));
    out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
    out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    return out;
  };
  std::string earlierSentence;
  std::string trailingClause;
  std::string candidate;
  std::vector<std::string> trailingChars;
  std::vector<std::string> candChars;
  for (uint32_t i = 0; i < 20; ++i) {
    const std::string ch = encodeBmp(0x4E00u + i);
    lines.push_back(ch);
    earlierSentence += ch;
  }
  for (uint32_t i = 0; i < 16; ++i) {
    const std::string ch = encodeBmp(0x4E20u + i);
    lines.push_back(ch);
    trailingClause += ch;
    trailingChars.push_back(ch);
  }
  for (uint32_t i = 0; i < 48; ++i) {
    const std::string ch = encodeBmp(0x4E40u + i);
    lines.push_back(ch);
    candidate += ch;
    candChars.push_back(ch);
  }
  while (lines.size() < zg::BertVocab::kMinTokens) {
    lines.push_back("tok_" + std::to_string(lines.size()));
  }

  zg::BertVocab vocab;
  ZG_CHECK(vocab.loadFromLines(lines));

  // Long multi-sentence precedingContext (20 + 1 + 16 = 37 chars > 16) + 48-char candidate.
  // Encoded length = 1 ([CLS]) + 16 (trailing clause) + 48 (cand) + 1 (。) + 1 ([SEP]) = 67 > 64!
  const std::string longPreceding = earlierSentence + "\xE3\x80\x82" + trailingClause;
  auto encoded = zg::encodeSentenceGuessInput(vocab, candidate, longPreceding,
                                              /*appendTrailingPeriod=*/true);
  ZG_CHECK(encoded.inputIds.size() == 67);
  ZG_CHECK(encoded.candidateOffset == 17);

  ZG_CHECK(zg::OnnxSentenceGuessRunner::trimEncodedInputForStaticSeq(encoded, 64));
  ZG_CHECK(encoded.inputIds.size() == 64);
  ZG_CHECK(encoded.attentionMask.size() == 64);
  ZG_CHECK(encoded.tokenTypeIds.size() == 64);
  ZG_CHECK(encoded.candidateOffset == 14);
  ZG_CHECK(encoded.inputIds.front() == vocab.clsId());
  ZG_CHECK(encoded.inputIds.back() == vocab.sepId());

  // The 13 remaining context tokens must be trailingChars[3..15] (left-trimmed by 3).
  for (size_t i = 0; i < 13; ++i) {
    ZG_CHECK(encoded.inputIds[1 + i] == vocab.idOfChar(trailingChars[3 + i]));
  }
  // All 48 candidate tokens starting at candidateOffset must be intact.
  for (size_t i = 0; i < 48; ++i) {
    ZG_CHECK(encoded.inputIds[encoded.candidateOffset + i] ==
             vocab.idOfChar(candChars[i]));
  }
  ZG_CHECK(encoded.inputIds[encoded.candidateOffset + 48] == vocab.periodId());

  // Candidate that cannot fit even after dropping all context must return false.
  auto tooLong = zg::encodeSentenceGuessInput(vocab, candidate, longPreceding,
                                              /*appendTrailingPeriod=*/true);
  ZG_CHECK(!zg::OnnxSentenceGuessRunner::trimEncodedInputForStaticSeq(tooLong, 32));

  std::printf("[PASS] testStaticShapeLongContextTrim\n");
}

struct ScopedEnvVar {
  std::string name;
  bool hadOld = false;
  std::string oldVal;

  ScopedEnvVar(std::string n, const std::string &val) : name(std::move(n)) {
#ifdef _WIN32
    auto toW = [](const std::string &s) -> std::wstring {
      if (s.empty()) return {};
      const int k = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
      std::wstring w(static_cast<size_t>(k), L'\0');
      MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), k);
      return w;
    };
    const std::wstring wName = toW(name);
    const DWORD len = GetEnvironmentVariableW(wName.c_str(), nullptr, 0);
    if (len > 0) {
      hadOld = true;
      std::wstring buf(len, L'\0');
      const DWORD got = GetEnvironmentVariableW(wName.c_str(), buf.data(), len);
      buf.resize(got);
      const int u8 = WideCharToMultiByte(CP_UTF8, 0, buf.data(), static_cast<int>(buf.size()), nullptr, 0, nullptr, nullptr);
      oldVal.assign(static_cast<size_t>(u8), '\0');
      WideCharToMultiByte(CP_UTF8, 0, buf.data(), static_cast<int>(buf.size()), oldVal.data(), u8, nullptr, nullptr);
    }
    SetEnvironmentVariableW(wName.c_str(), toW(val).c_str());
#else
    if (const char *v = std::getenv(name.c_str())) {
      hadOld = true;
      oldVal = v;
    }
    setenv(name.c_str(), val.c_str(), 1);
#endif
  }

  ~ScopedEnvVar() {
#ifdef _WIN32
    auto toW = [](const std::string &s) -> std::wstring {
      if (s.empty()) return {};
      const int k = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
      std::wstring w(static_cast<size_t>(k), L'\0');
      MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), k);
      return w;
    };
    const std::wstring wName = toW(name);
    if (hadOld) {
      SetEnvironmentVariableW(wName.c_str(), toW(oldVal).c_str());
    } else {
      SetEnvironmentVariableW(wName.c_str(), nullptr);
    }
#else
    if (hadOld) setenv(name.c_str(), oldVal.c_str(), 1);
    else unsetenv(name.c_str());
#endif
  }
};

void testLiveProbeSmoke(const fs::path &tmpDir) {
  // Isolate NPU root and ZHEGUANG_HOME so testLiveProbeSmoke never mutates real %LOCALAPPDATA%\ZheGuang!
  const fs::path sandboxNpu = tmpDir / "probe_npu_root";
  const fs::path sandboxHome = tmpDir / "probe_home";
  std::error_code ec;
  fs::create_directories(sandboxNpu, ec);
  fs::create_directories(sandboxHome / "models" / "speech" / "sensevoice-multilingual-int8", ec);

  ScopedEnvVar envNpu("ZHEGUANG_NPU_ROOT", zg::pathToUtf8(sandboxNpu));
  ScopedEnvVar envHome("ZHEGUANG_HOME", zg::pathToUtf8(sandboxHome));

  // Verify offline static QDQ speech model stays on CPU with dynamic_frames_unsupported_on_npu (P0 #1).
  zg::Settings s;
  s.voiceEngineMode = "sensevoice";
  s.voiceProvider = "auto";
  ZG_CHECK(s.save());
  writeBytes(sandboxHome / "models" / "speech" / "sensevoice-multilingual-int8" / "model.npu.qdq.onnx",
             buildTestOnnx({"QuantizeLinear", "DequantizeLinear", "MatMul"}, {1, 100, 560}));

  const auto probe = zg::npu::probeDesktopAccelerators();
  ZG_CHECK(probe.schemaVersion == 1);
  ZG_CHECK(!probe.platform.empty());
  ZG_CHECK(probe.epUserDir.find("probe_npu_root") != std::string::npos);
  ZG_CHECK(probe.cacheDir.find("probe_npu_root") != std::string::npos);
  ZG_CHECK(probe.speech.installed);
  ZG_CHECK(probe.speech.modelName == "model.npu.qdq.onnx");
  ZG_CHECK(probe.speech.activeProvider == "cpu");
  ZG_CHECK(!probe.speech.npuCompatible);
  ZG_CHECK(probe.speech.reason == "dynamic_frames_unsupported_on_npu");
  ZG_CHECK(probe.speech.hasSherpaPluginEpV2);

  const std::string json = zg::npu::desktopAcceleratorProbeToJson(probe);
  ZG_CHECK(json.find("\"schema_version\": 1") != std::string::npos);
  ZG_CHECK(json.find("\"providers\": [") != std::string::npos);
  ZG_CHECK(json.find("\"models\": {") != std::string::npos);
  ZG_CHECK(json.find("\"reranker\":") != std::string::npos);
  ZG_CHECK(json.find("\"guess\":") != std::string::npos);
  ZG_CHECK(json.find("\"speech\":") != std::string::npos);
  ZG_CHECK(json.find("\"sherpa_plugin_ep_v2\":") != std::string::npos);
  ZG_CHECK(json.find("\"configured_provider\": \"auto\"") != std::string::npos);
  std::printf("[PASS] testLiveProbeSmoke (platform=%s ort=%s api=%u npu=%s providers=%zu sherpa_v2=%s)\n",
              probe.platform.c_str(), probe.ortVersion.c_str(),
              probe.ortApiVersion, probe.npuDetected ? probe.npuName.c_str() : "none",
              probe.providers.size(), probe.speech.sherpaPluginEpV2 ? "true" : "false");
}

}  // namespace

int main() {
  const fs::path tmpDir =
      fs::temp_directory_path() / "zheguang_test_npu_runtime";
  std::error_code ec;
  fs::remove_all(tmpDir, ec);
  fs::create_directories(tmpDir, ec);

  testNormalizeAcceleratorProvider();
  testOnnxGraphInspector(tmpDir);
  testCacheManifestAndSherpaConfig(tmpDir);
  testResolveActiveGuessCscPathsNpuAndFallback(tmpDir);
  testEpDeduplicationAndCertifiedSafety();
  testPathContainmentGuard(tmpDir);
  testManifestJsonParserSafety(tmpDir);
  testAccuracyGateCosineAndNonFinite();
  testWin32CommandLineQuoting();
  testStaticShapeLongContextTrim();
  testLiveProbeSmoke(tmpDir);

  fs::remove_all(tmpDir, ec);
  std::printf("ALL test_npu_runtime PASSED\n");
  return 0;
}
