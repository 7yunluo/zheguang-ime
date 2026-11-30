// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Pure C++20 zlib trailer/archive packer & streaming extractor for ZheGuangSetup.exe.

#ifndef ZG_WINDOWS_INSTALLER_ARCHIVE_CODEC_H_
#define ZG_WINDOWS_INSTALLER_ARCHIVE_CODEC_H_

#include <cstdint>
#include <filesystem>
#include <functional>
#include <string>
#include <string_view>
#include <vector>

namespace zg::installer {

inline constexpr char kPackMagic[8] = {'Z', 'G', 'P', 'A', 'C', 'K', '0', '1'};
inline constexpr char kTrailerMagic[8] = {'Z', 'G', 'S', 'E', 'T', 'U', 'P', '1'};
inline constexpr size_t kTrailerFooterBytes = 8 + 4 + 8;  // uint64 size + uint32 crc32 + magic[8]

struct ArchiveEntry {
  std::string relativePath;  // UTF-8 relative path (e.g. "shared/default.yaml")
  std::vector<uint8_t> data;
};

using ArchiveWriteFileFn = std::function<bool(
    const std::wstring& fullTargetPath, const uint8_t* data, size_t size, std::string& errOut)>;

using ArchiveProgressFn = std::function<bool(
    size_t completedEntries, size_t totalEntries, const std::string& relPath)>;

// Standard IEEE 802.3 CRC32 (matches Python zlib.crc32).
uint32_t computeCrc32(const void* data, size_t size);
uint32_t updateCrc32(uint32_t current, const void* data, size_t size);

// Validates and normalizes an archive relative path ('/' -> '\\', rejects empty,
// absolute paths, drive letters, UNC paths, NUL/control chars, and '..' traversal).
bool isSafeArchiveRelativePath(std::string_view relPath, std::string& normalizedOut);

// Compresses a list of entries into a zlib-deflated ZGPACK01 stream.
bool packEntriesToCompressed(const std::vector<ArchiveEntry>& entries,
                             std::vector<uint8_t>& outCompressed,
                             std::string* errOut = nullptr);

// Copies stubPath -> outSetupPath and appends [compressed][uint64 size][uint32 crc32][ZGSETUP1].
bool appendTrailerToStub(const std::filesystem::path& stubPath,
                         const std::vector<uint8_t>& compressedPayload,
                         const std::filesystem::path& outSetupPath,
                         std::string* errOut = nullptr);

// Reads and validates the 20-byte trailer footer of an installer executable.
bool readTrailerHeader(const std::filesystem::path& exePath,
                       uint64_t& payloadOffsetOut,
                       uint64_t& payloadSizeOut,
                       uint32_t& payloadCrcOut,
                       std::string* errOut = nullptr);

// Extracts an in-memory compressed ZGPACK01 archive into targetDir.
bool extractCompressedArchive(const uint8_t* compressed,
                              size_t compressedSize,
                              const std::wstring& targetDir,
                              const ArchiveWriteFileFn& writer,
                              const ArchiveProgressFn& onProgress = {},
                              std::string* errOut = nullptr);

// Verifies the trailer CRC32 of exePath and streams-extracts the payload into targetDir.
bool extractArchiveFromFile(const std::filesystem::path& exePath,
                            const std::wstring& targetDir,
                            const ArchiveWriteFileFn& writer,
                            const ArchiveProgressFn& onProgress = {},
                            std::string* errOut = nullptr);

}  // namespace zg::installer

#endif  // ZG_WINDOWS_INSTALLER_ARCHIVE_CODEC_H_
