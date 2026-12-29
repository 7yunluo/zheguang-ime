// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 「智能预测」端侧 ONNX/ORT 模型路径、二进制头校验与双模型词表。
#ifndef ZG_CORE_GUESS_MODEL_H_
#define ZG_CORE_GUESS_MODEL_H_

#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace zg {

constexpr size_t kOnnxHeaderBytes = 512;
constexpr uint64_t kGuessModelMinBytes = 20ULL * 1024 * 1024;
constexpr uint64_t kGuessModelApproxBytes = 103079215ULL;
constexpr uint64_t kGuessVocabMinBytes = 10ULL * 1024;
constexpr uint64_t kGuessVocabApproxBytes = 112640ULL;
constexpr uint64_t kGuessRerankerMinBytes = 4ULL * 1024 * 1024;
constexpr uint64_t kGuessRerankerApproxBytes = 30834960ULL;
constexpr uint64_t kGuessRerankerVocabMinBytes = 8ULL * 1024;
constexpr uint64_t kGuessRequiredFreeBytes = 200ULL * 1024 * 1024;

constexpr int kGuessMinSyllables = 2;
constexpr int kGuessMaxCandidateChars = 48;
constexpr int kGuessMaxContextChars = 16;
constexpr int kGuessRerankerMaxContextChars = 64;
constexpr int kGuessDebounceMs = 200;

constexpr const char *kGuessModelFileName = "macbert4csc-int8.onnx";
constexpr const char *kGuessNpuModelFileName = "macbert4csc-npu-qdq.onnx";
constexpr const char *kGuessVocabFileName = "vocab.txt";
constexpr const char *kGuessQidebertaModelFileName = "qideberta-csc-int8.onnx";
constexpr const char *kGuessQidebertaNpuModelFileName = "qideberta-csc-npu-qdq.onnx";
constexpr const char *kGuessQidebertaVocabFileName = "qideberta-vocab.txt";
constexpr const char *kGuessRerankerModelFileName = "lm_step.ort";
constexpr const char *kGuessRerankerVocabFileName = "rerank-vocab.json";
constexpr const char *kGuessRerankerConfigFileName = "rerank-model.json";

/** 「智能预测」模型持久化目录：<home>/guess/models（独立于 rime 同步与词库部署）。 */
std::string guessModelsDir();
std::string guessModelFilePath();
std::string guessVocabFilePath();
std::string guessRerankerModelFilePath();
std::string guessRerankerVocabFilePath();
std::string guessRerankerConfigFilePath();

/**
 * 解析当前生效的 CSC 主模型与词表路径。
 * 当 `preferNpuModel == true` 时优先匹配 `qideberta-csc-npu-qdq.onnx` / `macbert4csc-npu-qdq.onnx`，
 * 否则（或 NPU 模型不存在时）回落到 `qideberta-csc-int8.onnx` / `macbert4csc-int8.onnx`。
 * 未找到合法对时返回空串对。
 */
std::pair<std::string, std::string> resolveActiveGuessCscPaths(
    const std::string &modelsDir = {},
    bool preferNpuModel = false);

/** 解析重排模型路径（兼容 `rerank-vocab.json`/`vocab.json` 与 `rerank-model.json`/`model.json`）。 */
struct RerankerModelPaths {
  std::string ortPath;
  std::string vocabPath;
  std::string configPath;
  bool valid() const { return !ortPath.empty() && !vocabPath.empty(); }
};
RerankerModelPaths resolveGuessRerankerPaths(const std::string &modelsDir = {});

/**
 * 校验 ONNX ModelProto 二进制前缀，拦截 HTML/JSON 错误页与截断文件。
 * 与 Android `OnnxHeaderValidator` 及 Rust `is_valid_onnx_header` 保持字节级一致。
 */
bool isValidOnnxHeader(const uint8_t *header, size_t len, uint64_t fileSize,
                       uint64_t minBytes = kGuessModelMinBytes);

bool isValidOnnxFile(const std::string &path,
                     uint64_t minBytes = kGuessModelMinBytes);

/** 校验 ONNX Runtime FlatBuffers `.ort` 文件头（offset 4..7 为 "ORTM"）。 */
bool isValidOrtHeader(const uint8_t *header, size_t len, uint64_t fileSize,
                      uint64_t minBytes = kGuessRerankerMinBytes);

bool isValidOrtFile(const std::string &path,
                    uint64_t minBytes = kGuessRerankerMinBytes);

bool isValidVocabFile(const std::string &path);

bool isValidRerankerVocabFile(const std::string &path);

/** CSC 主模型与词表是否已在默认目录就绪（支持 MacBERT 与 QiDeBERTa）。 */
bool isGuessModelInstalled();

/** 现代中文整句重排模型（msime `lm_step.ort` + 词表）是否已就绪。 */
bool isGuessRerankerInstalled();

/** 常见汉字区间（CJK Unified Ideographs U+4E00..U+9FFF）。 */
bool isCommonHanCodepoint(uint32_t cp);

/** CSC 单字词表：兼容 BERT WordPiece（[CLS]/[SEP]/[MASK]）与 QiDeBERTa SentencePiece（<s>/</s>/<mask>）。 */
class BertVocab {
 public:
  static constexpr size_t kMinTokens = 10000;

  bool load(const std::string &path);
  bool loadFromLines(const std::vector<std::string> &lines);
  void clear();

  bool loaded() const { return !idToToken_.empty(); }
  size_t size() const { return idToToken_.size(); }
  int32_t unkId() const { return unkId_; }
  int32_t clsId() const { return clsId_; }
  int32_t sepId() const { return sepId_; }
  int32_t maskId() const { return maskId_; }
  int32_t periodId() const { return periodId_; }

  int32_t idOfToken(const std::string &token) const;
  int32_t idOfChar(const std::string &utf8Char) const;

  const std::vector<uint8_t> &singleHanMask() const { return singleHanMask_; }
  const std::vector<std::string> &idToToken() const { return idToToken_; }

 private:
  std::vector<std::string> idToToken_;
  std::unordered_map<std::string, int32_t> tokenToId_;
  std::vector<uint8_t> singleHanMask_;
  int32_t unkId_ = 100;
  int32_t clsId_ = 101;
  int32_t sepId_ = 102;
  int32_t maskId_ = 103;
  int32_t periodId_ = -1;
};

/** msime 字符级重排器配置与词表（兼容 8x448 25M 与 6x256 8M）。 */
struct RerankerModelConfig {
  int layers = 8;
  int heads = 8;
  int headDim = 56;
  int width = 448;
  int contextChars = 64;
  int64_t bosId = 2;
  int64_t unkId = 1;
};

class RerankerVocab {
 public:
  bool load(const std::string &vocabJsonPath,
            const std::string &configJsonPath = {});
  bool loadFromJsonStrings(const std::string &vocabJson,
                           const std::string &configJson = {});
  void clear();

  bool loaded() const { return !charToId_.empty(); }
  size_t size() const { return tokenCount_; }
  const RerankerModelConfig &config() const { return config_; }
  int64_t idOfChar(const std::string &utf8Char) const;

 private:
  std::unordered_map<std::string, int64_t> charToId_;
  size_t tokenCount_ = 0;
  RerankerModelConfig config_{};
};

}  // namespace zg

#endif  // ZG_CORE_GUESS_MODEL_H_
