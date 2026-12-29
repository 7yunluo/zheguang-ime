// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/guess_model.h"

#include <algorithm>
#include <cctype>
#include <filesystem>
#include <fstream>
#include <system_error>

#include "core/paths.h"
#include "core/text.h"

namespace zg {
namespace {

bool readVarint(const uint8_t *buf, size_t len, size_t &offset,
                uint64_t &outValue) {
  uint64_t result = 0;
  int shift = 0;
  size_t idx = offset;
  while (idx < len && shift < 64) {
    const uint8_t b = buf[idx++];
    result |= static_cast<uint64_t>(b & 0x7Fu) << shift;
    if ((b & 0x80u) == 0) {
      offset = idx;
      outValue = result;
      return true;
    }
    shift += 7;
  }
  return false;
}

std::string toLowerAsciiToken(const std::string &token) {
  if (token.size() == 1 && token[0] >= 'A' && token[0] <= 'Z') {
    return std::string(1, static_cast<char>(token[0] - 'A' + 'a'));
  }
  return token;
}

}  // namespace

std::string guessModelsDir() {
  return pathToUtf8(utf8Path(homeDir()) / "guess" / "models");
}

std::string guessModelFilePath() {
  return pathToUtf8(utf8Path(guessModelsDir()) / kGuessModelFileName);
}

std::string guessVocabFilePath() {
  return pathToUtf8(utf8Path(guessModelsDir()) / kGuessVocabFileName);
}

std::string guessRerankerModelFilePath() {
  return pathToUtf8(utf8Path(sharedDir()) / "rerank" / kGuessRerankerModelFileName);
}

std::string guessRerankerVocabFilePath() {
  return pathToUtf8(utf8Path(sharedDir()) / "rerank" / kGuessRerankerVocabFileName);
}

std::string guessRerankerConfigFilePath() {
  return pathToUtf8(utf8Path(sharedDir()) / "rerank" / kGuessRerankerConfigFileName);
}

std::pair<std::string, std::string> resolveActiveGuessCscPaths(
    const std::string &modelsDir, bool preferNpuModel) {
  const std::string dir = modelsDir.empty() ? guessModelsDir() : modelsDir;
  const auto base = utf8Path(dir);
  const std::string qiVocab = pathToUtf8(base / kGuessQidebertaVocabFileName);
  const std::string macVocab = pathToUtf8(base / kGuessVocabFileName);
  const std::string qiNpuModel =
      pathToUtf8(base / kGuessQidebertaNpuModelFileName);
  const std::string macNpuModel = pathToUtf8(base / kGuessNpuModelFileName);
  const std::string qiModel = pathToUtf8(base / kGuessQidebertaModelFileName);
  const std::string macModel = pathToUtf8(base / kGuessModelFileName);

  if (preferNpuModel) {
    if (isValidOnnxFile(qiNpuModel) && isValidVocabFile(qiVocab)) {
      return {qiNpuModel, qiVocab};
    }
    if (isValidOnnxFile(macNpuModel) && isValidVocabFile(macVocab)) {
      return {macNpuModel, macVocab};
    }
  }
  if (isValidOnnxFile(qiModel) && isValidVocabFile(qiVocab)) {
    return {qiModel, qiVocab};
  }
  if (isValidOnnxFile(macModel) && isValidVocabFile(macVocab)) {
    return {macModel, macVocab};
  }
  // Fallback for NPU-only installs when preferNpuModel == false (still runs on CPU).
  if (!preferNpuModel) {
    if (isValidOnnxFile(qiNpuModel) && isValidVocabFile(qiVocab)) {
      return {qiNpuModel, qiVocab};
    }
    if (isValidOnnxFile(macNpuModel) && isValidVocabFile(macVocab)) {
      return {macNpuModel, macVocab};
    }
  }
  return {{}, {}};
}

RerankerModelPaths resolveGuessRerankerPaths(const std::string &modelsDir) {
  RerankerModelPaths out;
  const std::string dir = modelsDir.empty() ? sharedDir() + "/rerank" : modelsDir;
  const auto base = utf8Path(dir);
  const std::string ortPath = pathToUtf8(base / kGuessRerankerModelFileName);
  if (!isValidOrtFile(ortPath)) {
    return out;
  }
  std::string vocabPath = pathToUtf8(base / kGuessRerankerVocabFileName);
  if (!isValidRerankerVocabFile(vocabPath)) {
    const std::string fallback = pathToUtf8(base / "vocab.json");
    if (!isValidRerankerVocabFile(fallback)) {
      return out;
    }
    vocabPath = fallback;
  }
  std::string configPath = pathToUtf8(base / kGuessRerankerConfigFileName);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(utf8Path(configPath), ec) || ec) {
    const std::string fallbackCfg = pathToUtf8(base / "model.json");
    if (std::filesystem::is_regular_file(utf8Path(fallbackCfg), ec) && !ec) {
      configPath = fallbackCfg;
    } else {
      configPath.clear();
    }
  }
  out.ortPath = ortPath;
  out.vocabPath = vocabPath;
  out.configPath = configPath;
  return out;
}

bool isCommonHanCodepoint(uint32_t cp) {
  return cp >= 0x4E00u && cp <= 0x9FFFu;
}

bool isValidOnnxHeader(const uint8_t *header, size_t len, uint64_t fileSize,
                       uint64_t minBytes) {
  if (header == nullptr || len < 16 || fileSize < minBytes) {
    return false;
  }
  const uint8_t first = header[0];
  if (first == '<' || first == '{' || first == '[' || first == ' ' ||
      first == '\n' || first == '\r' || first == '\t') {
    return false;
  }
  size_t offset = 0;
  int validFields = 0;
  bool sawIrVersion = false;
  while (offset < len && validFields < 16) {
    uint64_t tag = 0;
    if (!readVarint(header, len, offset, tag)) {
      break;
    }
    if (tag == 0) {
      return false;
    }
    const uint64_t fieldNumber = tag >> 3;
    const uint32_t wireType = static_cast<uint32_t>(tag & 0x07u);
    if (fieldNumber < 1 || fieldNumber > 32) {
      return false;
    }
    if (wireType == 0) {
      uint64_t value = 0;
      if (!readVarint(header, len, offset, value)) {
        break;
      }
      if (fieldNumber == 1) {
        if (value < 1 || value > 100) {
          return false;
        }
        sawIrVersion = true;
      }
      ++validFields;
    } else if (wireType == 1) {
      if (offset + 8 > len) {
        break;
      }
      offset += 8;
      ++validFields;
    } else if (wireType == 2) {
      uint64_t length = 0;
      if (!readVarint(header, len, offset, length)) {
        break;
      }
      if (length > fileSize) {
        return false;
      }
      ++validFields;
      if (length > static_cast<uint64_t>(len - offset)) {
        break;
      }
      offset += static_cast<size_t>(length);
    } else if (wireType == 5) {
      if (offset + 4 > len) {
        break;
      }
      offset += 4;
      ++validFields;
    } else {
      return false;
    }
  }
  return sawIrVersion || validFields >= 2;
}

bool isValidOnnxFile(const std::string &path, uint64_t minBytes) {
  if (path.empty()) {
    return false;
  }
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(fsPath, ec) || ec) {
    return false;
  }
  const uint64_t size = std::filesystem::file_size(fsPath, ec);
  if (ec || size < minBytes || size < 16) {
    return false;
  }
  std::ifstream in(fsPath, std::ios::binary);
  if (!in) {
    return false;
  }
  const size_t want =
      static_cast<size_t>(std::min<uint64_t>(kOnnxHeaderBytes, size));
  std::vector<uint8_t> buf(want);
  in.read(reinterpret_cast<char *>(buf.data()),
          static_cast<std::streamsize>(want));
  if (in.gcount() != static_cast<std::streamsize>(want)) {
    return false;
  }
  return isValidOnnxHeader(buf.data(), buf.size(), size, minBytes);
}

bool isValidOrtHeader(const uint8_t *header, size_t len, uint64_t fileSize,
                      uint64_t minBytes) {
  if (header == nullptr || len < 16 || fileSize < minBytes) {
    return false;
  }
  // ONNX Runtime FlatBuffers file identifier at offset 4..7 is "ORTM".
  return header[4] == 'O' && header[5] == 'R' && header[6] == 'T' &&
         header[7] == 'M';
}

bool isValidOrtFile(const std::string &path, uint64_t minBytes) {
  if (path.empty()) return false;
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(fsPath, ec) || ec) return false;
  const uint64_t size = std::filesystem::file_size(fsPath, ec);
  if (ec || size < minBytes || size < 16) return false;
  std::ifstream in(fsPath, std::ios::binary);
  if (!in) return false;
  uint8_t buf[32] = {};
  in.read(reinterpret_cast<char *>(buf), 16);
  if (in.gcount() != 16) return false;
  return isValidOrtHeader(buf, 16, size, minBytes);
}

bool isValidVocabFile(const std::string &path) {
  if (path.empty()) {
    return false;
  }
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(fsPath, ec) || ec) {
    return false;
  }
  const uint64_t size = std::filesystem::file_size(fsPath, ec);
  if (ec || size < kGuessVocabMinBytes) {
    return false;
  }
  std::ifstream in(fsPath);
  if (!in) {
    return false;
  }
  size_t count = 0;
  bool hasBertUnk = false, hasBertCls = false, hasBertSep = false;
  bool hasSpUnk = false, hasSpBos = false, hasSpEos = false;
  std::string line;
  while (std::getline(in, line)) {
    if (count < 256) {
      const std::string t = trim(line);
      if (t == "[UNK]") hasBertUnk = true;
      else if (t == "[CLS]") hasBertCls = true;
      else if (t == "[SEP]") hasBertSep = true;
      else if (t == "<unk>") hasSpUnk = true;
      else if (t == "<s>") hasSpBos = true;
      else if (t == "</s>") hasSpEos = true;
    }
    ++count;
  }
  const bool validBert = hasBertUnk && hasBertCls && hasBertSep;
  const bool validSp = hasSpUnk && hasSpBos && hasSpEos;
  return count >= BertVocab::kMinTokens && (validBert || validSp);
}

bool isValidRerankerVocabFile(const std::string &path) {
  if (path.empty()) return false;
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(fsPath, ec) || ec) return false;
  const uint64_t size = std::filesystem::file_size(fsPath, ec);
  if (ec || size < kGuessRerankerVocabMinBytes) return false;
  std::ifstream in(fsPath, std::ios::binary);
  if (!in) return false;
  std::string head(256, '\0');
  in.read(head.data(), static_cast<std::streamsize>(head.size()));
  head.resize(static_cast<size_t>(in.gcount()));
  return head.find("\"tokens\"") != std::string::npos &&
         head.find("<bos>") != std::string::npos &&
         head.find("<unk>") != std::string::npos;
}

bool isGuessModelInstalled() {
  const auto paths = resolveActiveGuessCscPaths();
  return !paths.first.empty() && !paths.second.empty();
}

bool isGuessRerankerInstalled() {
  return resolveGuessRerankerPaths().valid();
}

void BertVocab::clear() {
  idToToken_.clear();
  tokenToId_.clear();
  singleHanMask_.clear();
  unkId_ = 100;
  clsId_ = 101;
  sepId_ = 102;
  maskId_ = 103;
  periodId_ = -1;
}

bool BertVocab::load(const std::string &path) {
  clear();
  if (path.empty()) {
    return false;
  }
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(fsPath, ec) || ec) {
    return false;
  }
  const uint64_t size = std::filesystem::file_size(fsPath, ec);
  if (ec || size < kGuessVocabMinBytes) {
    return false;
  }
  std::ifstream in(fsPath);
  if (!in) {
    return false;
  }
  std::vector<std::string> lines;
  lines.reserve(22000);
  std::string line;
  while (std::getline(in, line)) {
    lines.push_back(std::move(line));
  }
  return loadFromLines(lines);
}

bool BertVocab::loadFromLines(const std::vector<std::string> &lines) {
  clear();
  if (lines.size() < kMinTokens) {
    return false;
  }
  bool hasBertUnk = false, hasBertCls = false, hasBertSep = false;
  bool hasSpUnk = false, hasSpBos = false, hasSpEos = false;
  const size_t scan = std::min<size_t>(lines.size(), 256);
  for (size_t i = 0; i < scan; ++i) {
    const std::string t = trim(lines[i]);
    if (t == "[UNK]") hasBertUnk = true;
    else if (t == "[CLS]") hasBertCls = true;
    else if (t == "[SEP]") hasBertSep = true;
    else if (t == "<unk>") hasSpUnk = true;
    else if (t == "<s>") hasSpBos = true;
    else if (t == "</s>") hasSpEos = true;
  }
  const bool validBert = hasBertUnk && hasBertCls && hasBertSep;
  const bool validSp = hasSpUnk && hasSpBos && hasSpEos;
  if (!validBert && !validSp) {
    return false;
  }
  idToToken_.resize(lines.size());
  singleHanMask_.assign(lines.size(), 0);
  tokenToId_.reserve(lines.size() * 2);
  for (size_t i = 0; i < lines.size(); ++i) {
    const std::string tok = trim(lines[i]);
    idToToken_[i] = tok;
    if (!tok.empty() && tokenToId_.find(tok) == tokenToId_.end()) {
      tokenToId_.emplace(tok, static_cast<int32_t>(i));
    }
    if (tok == "[UNK]" || tok == "<unk>") unkId_ = static_cast<int32_t>(i);
    else if (tok == "[CLS]" || tok == "<s>") clsId_ = static_cast<int32_t>(i);
    else if (tok == "[SEP]" || tok == "</s>") sepId_ = static_cast<int32_t>(i);
    else if (tok == "[MASK]" || tok == "<mask>") maskId_ = static_cast<int32_t>(i);
    else if (tok == "。") periodId_ = static_cast<int32_t>(i);
    if (utf8Length(tok) == 1 && isCommonHanCodepoint(utf8Codepoint(tok))) {
      singleHanMask_[i] = 1;
    }
  }
  return true;
}

int32_t BertVocab::idOfToken(const std::string &token) const {
  const auto it = tokenToId_.find(token);
  return it == tokenToId_.end() ? unkId_ : it->second;
}

int32_t BertVocab::idOfChar(const std::string &utf8Char) const {
  const auto it = tokenToId_.find(utf8Char);
  if (it != tokenToId_.end()) return it->second;
  return idOfToken(toLowerAsciiToken(utf8Char));
}

namespace {

int parseJsonIntField(const std::string &json, const std::string &key, int fallback) {
  const std::string needle = "\"" + key + "\"";
  size_t pos = json.find(needle);
  if (pos == std::string::npos) return fallback;
  pos = json.find(':', pos + needle.size());
  if (pos == std::string::npos) return fallback;
  ++pos;
  while (pos < json.size() && (json[pos] == ' ' || json[pos] == '\t' || json[pos] == '\r' || json[pos] == '\n')) {
    ++pos;
  }
  bool neg = false;
  if (pos < json.size() && json[pos] == '-') {
    neg = true;
    ++pos;
  }
  if (pos >= json.size() || !std::isdigit(static_cast<unsigned char>(json[pos]))) {
    return fallback;
  }
  int val = 0;
  while (pos < json.size() && std::isdigit(static_cast<unsigned char>(json[pos]))) {
    val = val * 10 + (json[pos++] - '0');
  }
  return neg ? -val : val;
}

}  // namespace

void RerankerVocab::clear() {
  charToId_.clear();
  tokenCount_ = 0;
  config_ = RerankerModelConfig{};
}

bool RerankerVocab::load(const std::string &vocabJsonPath,
                         const std::string &configJsonPath) {
  clear();
  if (vocabJsonPath.empty()) return false;
  std::ifstream vin(utf8Path(vocabJsonPath), std::ios::binary);
  if (!vin) return false;
  std::string vbuf((std::istreambuf_iterator<char>(vin)),
                   std::istreambuf_iterator<char>());
  std::string cbuf;
  if (!configJsonPath.empty()) {
    std::ifstream cin(utf8Path(configJsonPath), std::ios::binary);
    if (cin) {
      cbuf.assign((std::istreambuf_iterator<char>(cin)),
                  std::istreambuf_iterator<char>());
    }
  }
  return loadFromJsonStrings(vbuf, cbuf);
}

bool RerankerVocab::loadFromJsonStrings(const std::string &vocabJson,
                                        const std::string &configJson) {
  clear();
  if (vocabJson.empty()) return false;
  size_t keyPos = vocabJson.find("\"tokens\"");
  size_t pos = vocabJson.find('[', keyPos == std::string::npos ? 0 : keyPos);
  if (pos == std::string::npos) return false;
  ++pos;

  int64_t id = 0;
  int64_t foundBos = -1;
  int64_t foundUnk = -1;
  charToId_.reserve(16384);
  while (pos < vocabJson.size()) {
    while (pos < vocabJson.size() &&
           (vocabJson[pos] == ' ' || vocabJson[pos] == ',' ||
            vocabJson[pos] == '\n' || vocabJson[pos] == '\r' ||
            vocabJson[pos] == '\t')) {
      ++pos;
    }
    if (pos >= vocabJson.size() || vocabJson[pos] == ']') break;
    if (vocabJson[pos] != '"') break;
    ++pos;
    std::string tok;
    while (pos < vocabJson.size() && vocabJson[pos] != '"') {
      if (vocabJson[pos] == '\\' && pos + 1 < vocabJson.size()) {
        ++pos;
        const char c = vocabJson[pos++];
        if (c == '"' || c == '\\' || c == '/') tok.push_back(c);
        else if (c == 'n') tok.push_back('\n');
        else if (c == 'r') tok.push_back('\r');
        else if (c == 't') tok.push_back('\t');
        else if (c == 'b') tok.push_back('\b');
        else if (c == 'f') tok.push_back('\f');
        else if (c == 'u' && pos + 4 <= vocabJson.size()) {
          unsigned cp = 0;
          for (int k = 0; k < 4; ++k) {
            const char h = vocabJson[pos++];
            cp <<= 4;
            if (h >= '0' && h <= '9') cp |= static_cast<unsigned>(h - '0');
            else if (h >= 'a' && h <= 'f') cp |= static_cast<unsigned>(h - 'a' + 10);
            else if (h >= 'A' && h <= 'F') cp |= static_cast<unsigned>(h - 'A' + 10);
          }
          if (cp < 0x80u) {
            tok.push_back(static_cast<char>(cp));
          } else if (cp < 0x800u) {
            tok.push_back(static_cast<char>(0xC0u | (cp >> 6)));
            tok.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
          } else {
            tok.push_back(static_cast<char>(0xE0u | (cp >> 12)));
            tok.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            tok.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
          }
        }
      } else {
        tok.push_back(vocabJson[pos++]);
      }
    }
    if (pos < vocabJson.size() && vocabJson[pos] == '"') ++pos;
    if (tok == "<bos>") foundBos = id;
    else if (tok == "<unk>") foundUnk = id;
    else if (utf8Length(tok) == 1) {
      charToId_.emplace(std::move(tok), id);
    }
    ++id;
  }
  tokenCount_ = static_cast<size_t>(id);
  if (charToId_.size() < 1000) {
    clear();
    return false;
  }

  config_.layers = parseJsonIntField(configJson, "layers", 8);
  config_.heads = parseJsonIntField(configJson, "heads", 8);
  config_.headDim = parseJsonIntField(configJson, "head_dim", 56);
  config_.width = parseJsonIntField(configJson, "width", 448);
  config_.contextChars = parseJsonIntField(configJson, "context_chars", 64);
  config_.bosId = parseJsonIntField(configJson, "bos", foundBos >= 0 ? static_cast<int>(foundBos) : 2);
  config_.unkId = parseJsonIntField(configJson, "unk", foundUnk >= 0 ? static_cast<int>(foundUnk) : 1);
  return true;
}

int64_t RerankerVocab::idOfChar(const std::string &utf8Char) const {
  const auto it = charToId_.find(utf8Char);
  return it == charToId_.end() ? config_.unkId : it->second;
}

}  // namespace zg
