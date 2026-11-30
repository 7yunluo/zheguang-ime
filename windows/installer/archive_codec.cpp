// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "archive_codec.h"

#include <zlib.h>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

#include <algorithm>
#include <cstring>
#include <fstream>
#include <limits>

namespace zg::installer {
namespace {

constexpr uint32_t kMaxEntries = 100000u;
constexpr uint16_t kMaxPathLen = 1024u;
constexpr uint64_t kMaxSingleFileBytes = 512ull * 1024ull * 1024ull;  // 512 MiB
constexpr size_t kChunkBytes = 64u * 1024u;

void writeU16LE(std::vector<uint8_t>& out, uint16_t v) {
  out.push_back(static_cast<uint8_t>(v & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
}

void writeU32LE(std::vector<uint8_t>& out, uint32_t v) {
  out.push_back(static_cast<uint8_t>(v & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 16) & 0xFFu));
  out.push_back(static_cast<uint8_t>((v >> 24) & 0xFFu));
}

void writeU64LE(std::vector<uint8_t>& out, uint64_t v) {
  for (int i = 0; i < 8; ++i) {
    out.push_back(static_cast<uint8_t>((v >> (8 * i)) & 0xFFu));
  }
}

uint16_t readU16LE(const uint8_t* p) {
  return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

uint32_t readU32LE(const uint8_t* p) {
  return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

uint64_t readU64LE(const uint8_t* p) {
  uint64_t v = 0;
  for (int i = 0; i < 8; ++i) {
    v |= static_cast<uint64_t>(p[i]) << (8 * i);
  }
  return v;
}

std::wstring utf8ToWideLocal(std::string_view utf8) {
  if (utf8.empty()) return {};
#ifdef _WIN32
  const int needed = MultiByteToWideChar(
      CP_UTF8, MB_ERR_INVALID_CHARS, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
  if (needed <= 0) return {};
  std::wstring out(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(
      CP_UTF8, MB_ERR_INVALID_CHARS, utf8.data(), static_cast<int>(utf8.size()), out.data(), needed);
  return out;
#else
  return std::wstring(utf8.begin(), utf8.end());
#endif
}

std::wstring joinTargetPath(const std::wstring& targetDir, const std::string& normRelPath) {
  std::wstring out = targetDir;
  if (!out.empty() && out.back() != L'\\' && out.back() != L'/') {
    out.push_back(L'\\');
  }
  out.append(utf8ToWideLocal(normRelPath));
  return out;
}

// Streaming parser fed inflated bytes from zlib.
class PackStreamDecoder {
 public:
  PackStreamDecoder(std::wstring targetDir,
                    const ArchiveWriteFileFn& writer,
                    const ArchiveProgressFn& onProgress)
      : targetDir_(std::move(targetDir)), writer_(writer), onProgress_(onProgress) {}

  bool feed(const uint8_t* data, size_t len, std::string& errOut) {
    size_t pos = 0;
    while (pos < len) {
      switch (state_) {
        case State::Header: {
          const size_t need = 12 - buf_.size();
          const size_t take = (std::min)(need, len - pos);
          buf_.insert(buf_.end(), data + pos, data + pos + take);
          pos += take;
          if (buf_.size() == 12) {
            if (std::memcmp(buf_.data(), kPackMagic, 8) != 0) {
              errOut = "Invalid archive magic header";
              return false;
            }
            entryCount_ = readU32LE(buf_.data() + 8);
            if (entryCount_ > kMaxEntries) {
              errOut = "Archive entry count exceeds safety limit";
              return false;
            }
            buf_.clear();
            currentIndex_ = 0;
            if (entryCount_ == 0) {
              state_ = State::Done;
            } else {
              state_ = State::PathLen;
            }
          }
          break;
        }
        case State::PathLen: {
          const size_t need = 2 - buf_.size();
          const size_t take = (std::min)(need, len - pos);
          buf_.insert(buf_.end(), data + pos, data + pos + take);
          pos += take;
          if (buf_.size() == 2) {
            pathLen_ = readU16LE(buf_.data());
            buf_.clear();
            if (pathLen_ == 0 || pathLen_ > kMaxPathLen) {
              errOut = "Invalid entry path length in archive";
              return false;
            }
            state_ = State::PathBytes;
          }
          break;
        }
        case State::PathBytes: {
          const size_t need = pathLen_ - buf_.size();
          const size_t take = (std::min)(need, len - pos);
          buf_.insert(buf_.end(), data + pos, data + pos + take);
          pos += take;
          if (buf_.size() == pathLen_) {
            const std::string rawPath(reinterpret_cast<const char*>(buf_.data()), buf_.size());
            buf_.clear();
            if (!isSafeArchiveRelativePath(rawPath, currentRelPath_)) {
              errOut = "Unsafe archive entry path: " + rawPath;
              return false;
            }
            state_ = State::EntryMeta;
          }
          break;
        }
        case State::EntryMeta: {
          const size_t need = 12 - buf_.size();
          const size_t take = (std::min)(need, len - pos);
          buf_.insert(buf_.end(), data + pos, data + pos + take);
          pos += take;
          if (buf_.size() == 12) {
            currentFileSize_ = readU64LE(buf_.data());
            currentExpectedCrc_ = readU32LE(buf_.data() + 8);
            buf_.clear();
            if (currentFileSize_ > kMaxSingleFileBytes) {
              errOut = "Archive entry exceeds max file size: " + currentRelPath_;
              return false;
            }
            fileData_.clear();
            fileData_.reserve(static_cast<size_t>(currentFileSize_));
            if (currentFileSize_ == 0) {
              if (!commitCurrentFile(errOut)) {
                return false;
              }
            } else {
              state_ = State::EntryData;
            }
          }
          break;
        }
        case State::EntryData: {
          const uint64_t remaining = currentFileSize_ - static_cast<uint64_t>(fileData_.size());
          const size_t take = static_cast<size_t>(
              (std::min)(remaining, static_cast<uint64_t>(len - pos)));
          fileData_.insert(fileData_.end(), data + pos, data + pos + take);
          pos += take;
          if (static_cast<uint64_t>(fileData_.size()) == currentFileSize_) {
            if (!commitCurrentFile(errOut)) {
              return false;
            }
          }
          break;
        }
        case State::Done:
          errOut = "Unexpected trailing data after archive entries";
          return false;
      }
    }
    return true;
  }

  bool finish(std::string& errOut) const {
    if (state_ != State::Done) {
      errOut = "Truncated archive payload before all entries completed";
      return false;
    }
    return true;
  }

 private:
  enum class State { Header, PathLen, PathBytes, EntryMeta, EntryData, Done };

  bool commitCurrentFile(std::string& errOut) {
    const uint32_t actualCrc =
        computeCrc32(fileData_.empty() ? nullptr : fileData_.data(), fileData_.size());
    if (actualCrc != currentExpectedCrc_) {
      errOut = "CRC32 mismatch extracting entry: " + currentRelPath_;
      return false;
    }
    const std::wstring targetPath = joinTargetPath(targetDir_, currentRelPath_);
    if (targetPath.empty()) {
      errOut = "Failed converting entry path to UTF-16: " + currentRelPath_;
      return false;
    }
    if (!writer_(targetPath, fileData_.empty() ? nullptr : fileData_.data(), fileData_.size(),
                 errOut)) {
      return false;
    }
    fileData_.clear();
    fileData_.shrink_to_fit();
    ++currentIndex_;
    if (onProgress_) {
      if (!onProgress_(currentIndex_, entryCount_, currentRelPath_)) {
        errOut = "Installation cancelled";
        return false;
      }
    }
    state_ = (currentIndex_ == entryCount_) ? State::Done : State::PathLen;
    return true;
  }

  std::wstring targetDir_;
  ArchiveWriteFileFn writer_;
  ArchiveProgressFn onProgress_;
  State state_ = State::Header;
  std::vector<uint8_t> buf_;
  uint32_t entryCount_ = 0;
  uint32_t currentIndex_ = 0;
  uint16_t pathLen_ = 0;
  std::string currentRelPath_;
  uint64_t currentFileSize_ = 0;
  uint32_t currentExpectedCrc_ = 0;
  std::vector<uint8_t> fileData_;
};

}  // namespace

uint32_t updateCrc32(uint32_t current, const void* data, size_t size) {
  if (data == nullptr || size == 0) {
    return current;
  }
  const auto* ptr = static_cast<const Bytef*>(data);
  size_t remaining = size;
  uLong crc = static_cast<uLong>(current);
  while (remaining > 0) {
    const uInt chunk = static_cast<uInt>((std::min)(
        remaining, static_cast<size_t>((std::numeric_limits<uInt>::max)())));
    crc = ::crc32(crc, ptr, chunk);
    ptr += chunk;
    remaining -= chunk;
  }
  return static_cast<uint32_t>(crc);
}

uint32_t computeCrc32(const void* data, size_t size) {
  const uLong initial = ::crc32(0L, Z_NULL, 0);
  return updateCrc32(static_cast<uint32_t>(initial), data, size);
}

bool isSafeArchiveRelativePath(std::string_view relPath, std::string& normalizedOut) {
  normalizedOut.clear();
  if (relPath.empty() || relPath.size() > kMaxPathLen) {
    return false;
  }
  if (relPath.front() == '/' || relPath.front() == '\\') {
    return false;
  }
  if (relPath.size() >= 2 && relPath[1] == ':') {
    return false;
  }
  for (unsigned char ch : relPath) {
    if (ch < 0x20u || ch == '<' || ch == '>' || ch == '"' || ch == '|' || ch == '?' ||
        ch == '*') {
      return false;
    }
  }

  std::string part;
  auto flushPart = [&](bool trailing) -> bool {
    if (part.empty()) {
      return !trailing;
    }
    if (part == "." || part == "..") {
      return false;
    }
    if (!normalizedOut.empty()) {
      normalizedOut.push_back('\\');
    }
    normalizedOut.append(part);
    part.clear();
    return true;
  };

  for (char ch : relPath) {
    if (ch == '/' || ch == '\\') {
      if (part.empty()) {
        return false;  // reject empty segment '//'
      }
      if (!flushPart(false)) {
        return false;
      }
    } else {
      if (ch == ':') {
        return false;
      }
      part.push_back(ch);
    }
  }
  if (!flushPart(true)) {
    return false;
  }
  return !normalizedOut.empty();
}

bool packEntriesToCompressed(const std::vector<ArchiveEntry>& entries,
                             std::vector<uint8_t>& outCompressed,
                             std::string* errOut) {
  outCompressed.clear();
  if (entries.size() > kMaxEntries) {
    if (errOut) *errOut = "Too many archive entries";
    return false;
  }

  std::vector<uint8_t> raw;
  raw.insert(raw.end(), kPackMagic, kPackMagic + 8);
  writeU32LE(raw, static_cast<uint32_t>(entries.size()));

  for (const auto& entry : entries) {
    std::string norm;
    if (!isSafeArchiveRelativePath(entry.relativePath, norm)) {
      if (errOut) *errOut = "Unsafe archive entry path: " + entry.relativePath;
      return false;
    }
    std::string unixPath = norm;
    std::replace(unixPath.begin(), unixPath.end(), '\\', '/');
    if (unixPath.size() > kMaxPathLen) {
      if (errOut) *errOut = "Archive entry path too long: " + unixPath;
      return false;
    }
    writeU16LE(raw, static_cast<uint16_t>(unixPath.size()));
    raw.insert(raw.end(), unixPath.begin(), unixPath.end());
    writeU64LE(raw, static_cast<uint64_t>(entry.data.size()));
    writeU32LE(raw, computeCrc32(entry.data.empty() ? nullptr : entry.data.data(), entry.data.size()));
    raw.insert(raw.end(), entry.data.begin(), entry.data.end());
  }

  z_stream zs{};
  if (deflateInit(&zs, 6) != Z_OK) {
    if (errOut) *errOut = "deflateInit failed";
    return false;
  }
  zs.next_in = raw.empty() ? nullptr : raw.data();
  zs.avail_in = static_cast<uInt>(raw.size());

  std::vector<uint8_t> chunk(kChunkBytes);
  int rc = Z_OK;
  do {
    zs.next_out = chunk.data();
    zs.avail_out = static_cast<uInt>(chunk.size());
    rc = deflate(&zs, Z_FINISH);
    if (rc == Z_STREAM_ERROR) {
      deflateEnd(&zs);
      if (errOut) *errOut = "deflate failed";
      return false;
    }
    const size_t produced = chunk.size() - zs.avail_out;
    outCompressed.insert(outCompressed.end(), chunk.data(), chunk.data() + produced);
  } while (zs.avail_out == 0);

  deflateEnd(&zs);
  if (rc != Z_STREAM_END) {
    if (errOut) *errOut = "deflate did not finish cleanly";
    return false;
  }
  return true;
}

bool appendTrailerToStub(const std::filesystem::path& stubPath,
                         const std::vector<uint8_t>& compressedPayload,
                         const std::filesystem::path& outSetupPath,
                         std::string* errOut) {
  if (compressedPayload.empty()) {
    if (errOut) *errOut = "Compressed payload cannot be empty";
    return false;
  }
  std::ifstream in(stubPath, std::ios::binary);
  if (!in) {
    if (errOut) *errOut = "Failed to open stub executable";
    return false;
  }
  std::error_code ec;
  if (!outSetupPath.parent_path().empty()) {
    std::filesystem::create_directories(outSetupPath.parent_path(), ec);
  }
  std::ofstream out(outSetupPath, std::ios::binary | std::ios::trunc);
  if (!out) {
    if (errOut) *errOut = "Failed to open output setup executable";
    return false;
  }

  std::vector<char> buf(kChunkBytes);
  while (in) {
    in.read(buf.data(), static_cast<std::streamsize>(buf.size()));
    const std::streamsize got = in.gcount();
    if (got > 0) {
      out.write(buf.data(), got);
    }
  }
  if (!in.eof() || !out) {
    if (errOut) *errOut = "Failed copying stub executable bytes";
    return false;
  }

  out.write(reinterpret_cast<const char*>(compressedPayload.data()),
            static_cast<std::streamsize>(compressedPayload.size()));

  std::vector<uint8_t> footer;
  footer.reserve(kTrailerFooterBytes);
  writeU64LE(footer, static_cast<uint64_t>(compressedPayload.size()));
  writeU32LE(footer, computeCrc32(compressedPayload.data(), compressedPayload.size()));
  footer.insert(footer.end(), kTrailerMagic, kTrailerMagic + 8);
  out.write(reinterpret_cast<const char*>(footer.data()),
            static_cast<std::streamsize>(footer.size()));
  out.flush();
  if (!out) {
    if (errOut) *errOut = "Failed writing setup trailer";
    return false;
  }
  return true;
}

bool readTrailerHeader(const std::filesystem::path& exePath,
                       uint64_t& payloadOffsetOut,
                       uint64_t& payloadSizeOut,
                       uint32_t& payloadCrcOut,
                       std::string* errOut) {
  std::ifstream in(exePath, std::ios::binary | std::ios::ate);
  if (!in) {
    if (errOut) *errOut = "Failed to open installer executable";
    return false;
  }
  const std::streamoff totalOff = in.tellg();
  if (totalOff < static_cast<std::streamoff>(kTrailerFooterBytes)) {
    if (errOut) *errOut = "Executable does not contain a setup payload trailer";
    return false;
  }
  const uint64_t totalSize = static_cast<uint64_t>(totalOff);
  in.seekg(static_cast<std::streamoff>(totalSize - kTrailerFooterBytes), std::ios::beg);
  uint8_t footer[kTrailerFooterBytes]{};
  in.read(reinterpret_cast<char*>(footer), static_cast<std::streamsize>(kTrailerFooterBytes));
  if (!in) {
    if (errOut) *errOut = "Failed reading setup trailer footer";
    return false;
  }
  if (std::memcmp(footer + 12, kTrailerMagic, 8) != 0) {
    if (errOut) *errOut = "Missing setup trailer magic (ZGSETUP1)";
    return false;
  }
  const uint64_t payloadSize = readU64LE(footer);
  const uint32_t payloadCrc = readU32LE(footer + 8);
  if (payloadSize == 0 || payloadSize > totalSize - kTrailerFooterBytes) {
    if (errOut) *errOut = "Invalid payload size in setup trailer";
    return false;
  }
  payloadOffsetOut = totalSize - kTrailerFooterBytes - payloadSize;
  payloadSizeOut = payloadSize;
  payloadCrcOut = payloadCrc;
  return true;
}

bool extractCompressedArchive(const uint8_t* compressed,
                              size_t compressedSize,
                              const std::wstring& targetDir,
                              const ArchiveWriteFileFn& writer,
                              const ArchiveProgressFn& onProgress,
                              std::string* errOut) {
  if (compressed == nullptr || compressedSize == 0) {
    if (errOut) *errOut = "Compressed archive is empty";
    return false;
  }
  z_stream zs{};
  if (inflateInit(&zs) != Z_OK) {
    if (errOut) *errOut = "inflateInit failed";
    return false;
  }

  PackStreamDecoder decoder(targetDir, writer, onProgress);
  std::vector<uint8_t> outBuf(kChunkBytes);
  std::string localErr;
  size_t offset = 0;
  int rc = Z_OK;

  while (rc != Z_STREAM_END) {
    if (zs.avail_in == 0 && offset < compressedSize) {
      const size_t feed = (std::min)(
          compressedSize - offset,
          static_cast<size_t>((std::numeric_limits<uInt>::max)()));
      zs.next_in = const_cast<Bytef*>(compressed + offset);
      zs.avail_in = static_cast<uInt>(feed);
      offset += feed;
    }
    zs.next_out = outBuf.data();
    zs.avail_out = static_cast<uInt>(outBuf.size());
    rc = inflate(&zs, Z_NO_FLUSH);
    if (rc != Z_OK && rc != Z_STREAM_END) {
      inflateEnd(&zs);
      if (errOut) *errOut = "Corrupt compressed archive stream";
      return false;
    }
    const size_t produced = outBuf.size() - zs.avail_out;
    if (produced > 0 && !decoder.feed(outBuf.data(), produced, localErr)) {
      inflateEnd(&zs);
      if (errOut) *errOut = localErr;
      return false;
    }
    if (rc == Z_OK && zs.avail_in == 0 && offset == compressedSize && produced == 0) {
      inflateEnd(&zs);
      if (errOut) *errOut = "Truncated zlib stream";
      return false;
    }
  }

  inflateEnd(&zs);
  if (!decoder.finish(localErr)) {
    if (errOut) *errOut = localErr;
    return false;
  }
  return true;
}

bool extractArchiveFromFile(const std::filesystem::path& exePath,
                            const std::wstring& targetDir,
                            const ArchiveWriteFileFn& writer,
                            const ArchiveProgressFn& onProgress,
                            std::string* errOut) {
  uint64_t payloadOffset = 0;
  uint64_t payloadSize = 0;
  uint32_t expectedCrc = 0;
  if (!readTrailerHeader(exePath, payloadOffset, payloadSize, expectedCrc, errOut)) {
    return false;
  }

  std::ifstream in(exePath, std::ios::binary);
  if (!in) {
    if (errOut) *errOut = "Failed to reopen installer executable";
    return false;
  }

  // Pass 1: verify outer trailer CRC32 before writing anything to targetDir.
  in.seekg(static_cast<std::streamoff>(payloadOffset), std::ios::beg);
  std::vector<uint8_t> inBuf(kChunkBytes);
  uint32_t actualCrc = static_cast<uint32_t>(::crc32(0L, Z_NULL, 0));
  uint64_t left = payloadSize;
  while (left > 0) {
    const size_t toRead = static_cast<size_t>((std::min)(left, static_cast<uint64_t>(inBuf.size())));
    in.read(reinterpret_cast<char*>(inBuf.data()), static_cast<std::streamsize>(toRead));
    if (static_cast<size_t>(in.gcount()) != toRead) {
      if (errOut) *errOut = "Failed reading setup payload for CRC verification";
      return false;
    }
    actualCrc = updateCrc32(actualCrc, inBuf.data(), toRead);
    left -= toRead;
  }
  if (actualCrc != expectedCrc) {
    if (errOut) *errOut = "Installer payload CRC32 mismatch (corrupt setup file)";
    return false;
  }

  // Pass 2: stream-inflate and extract entries.
  in.clear();
  in.seekg(static_cast<std::streamoff>(payloadOffset), std::ios::beg);
  z_stream zs{};
  if (inflateInit(&zs) != Z_OK) {
    if (errOut) *errOut = "inflateInit failed";
    return false;
  }

  PackStreamDecoder decoder(targetDir, writer, onProgress);
  std::vector<uint8_t> outBuf(kChunkBytes);
  std::string localErr;
  left = payloadSize;
  int rc = Z_OK;

  while (rc != Z_STREAM_END) {
    if (zs.avail_in == 0 && left > 0) {
      const size_t toRead = static_cast<size_t>((std::min)(left, static_cast<uint64_t>(inBuf.size())));
      in.read(reinterpret_cast<char*>(inBuf.data()), static_cast<std::streamsize>(toRead));
      if (static_cast<size_t>(in.gcount()) != toRead) {
        inflateEnd(&zs);
        if (errOut) *errOut = "Unexpected EOF reading setup payload";
        return false;
      }
      left -= toRead;
      zs.next_in = inBuf.data();
      zs.avail_in = static_cast<uInt>(toRead);
    }
    zs.next_out = outBuf.data();
    zs.avail_out = static_cast<uInt>(outBuf.size());
    rc = inflate(&zs, Z_NO_FLUSH);
    if (rc != Z_OK && rc != Z_STREAM_END) {
      inflateEnd(&zs);
      if (errOut) *errOut = "Corrupt compressed archive stream";
      return false;
    }
    const size_t produced = outBuf.size() - zs.avail_out;
    if (produced > 0 && !decoder.feed(outBuf.data(), produced, localErr)) {
      inflateEnd(&zs);
      if (errOut) *errOut = localErr;
      return false;
    }
    if (rc == Z_OK && zs.avail_in == 0 && left == 0 && produced == 0) {
      inflateEnd(&zs);
      if (errOut) *errOut = "Truncated zlib payload in setup executable";
      return false;
    }
  }

  inflateEnd(&zs);
  if (!decoder.finish(localErr)) {
    if (errOut) *errOut = localErr;
    return false;
  }
  return true;
}

}  // namespace zg::installer
