// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// ZheGuang Windows native skin package loader (<home>/skins/<id>/skin.json).

#ifndef ZG_WINDOWS_SERVER_SKIN_PACKAGE_H_
#define ZG_WINDOWS_SERVER_SKIN_PACKAGE_H_

#include <cstdint>
#include <filesystem>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace zg::server {

enum class SliceMode {
  Stretch = 0,
  Tile = 1,
};

enum class ImageFitMode {
  NineSlice = 0,
  Cover = 1,
};

struct SliceAxis {
  SliceMode mode = SliceMode::Stretch;
  int start = 0;
  int end = 0;

  bool operator==(const SliceAxis&) const = default;
};

struct MarginBox {
  int top = 0;
  int bottom = 0;
  int left = 0;
  int right = 0;

  bool operator==(const MarginBox&) const = default;
};

struct SeparatorSpec {
  bool enabled = false;
  std::string image;
  uint32_t color = 0;
  int thickness = 1;
  int left = 0;
  int right = 0;
};

struct PageButtonSpec {
  std::string image;
  std::string hoverImage;
  std::string downImage;
  int x = -1;
  int y = -1;
};

struct OverlaySpec {
  std::string image;
  std::string anchor = "top_left";
  int offsetX = 0;
  int offsetY = 0;
  bool aboveText = false;
};

struct SkinDisplayConfig {
  int fontSize = 16;
  std::string fontCh = "Microsoft YaHei UI";
  std::string fontEn = "Microsoft YaHei UI";
  uint32_t pinyinColor = 0xFF191B23u;
  uint32_t firstCandidateColor = 0xFF455D97u;
  uint32_t candidateColor = 0xFF191B23u;
  uint32_t numberColor = 0;
  uint32_t firstNumberColor = 0;
  uint32_t commentColor = 0;
  uint32_t controlColor = 0;
  uint32_t separatorColor = 0;
  uint32_t highlightBgColor = 0;
  uint32_t hoverPillColor = 0x26808080u;
  uint32_t textShadowColor = 0;
  uint32_t backgroundColor = 0;
  uint32_t borderColor = 0;
  float borderWidth = 0.0f;
  int boardRadius = 12;
  int pillRadius = 8;
  int candidateGap = 12;
  int verticalItemGap = 4;
  std::string numberFormat = "dot";  // "space" | "dot" | "comma" | "none"
  bool firstBold = false;
  bool showPageArrows = true;
  bool showLanguageBadge = false;
  bool highlightFirstPill = false;
  float opacity = 1.0f;
  bool glow = false;
};

struct CombinedScheme {
  std::string image;
  ImageFitMode imageMode = ImageFitMode::NineSlice;
  float imageScale = 1.0f;
  float imageOffsetX = 0.0f;
  float imageOffsetY = 0.0f;
  float imageOpacity = 1.0f;
  SliceAxis horizontalSlice;
  SliceAxis verticalSlice;
  MarginBox pinyinMargin;
  MarginBox candidateMargin;
  SeparatorSpec separator;
  PageButtonSpec prevPage;
  PageButtonSpec nextPage;
  std::string highlightImage;
  MarginBox highlightSlice;
  std::vector<OverlaySpec> overlays;

  bool hasImage() const { return !image.empty(); }
};

struct SplitScheme {
  std::string pinyinImage;
  ImageFitMode pinyinImageMode = ImageFitMode::NineSlice;
  float pinyinImageScale = 1.0f;
  float pinyinImageOffsetX = 0.0f;
  float pinyinImageOffsetY = 0.0f;
  float pinyinImageOpacity = 1.0f;
  SliceAxis pinyinHorizontalSlice;
  SliceAxis pinyinVerticalSlice;
  MarginBox pinyinMargin;
  std::string candidateImage;
  ImageFitMode candidateImageMode = ImageFitMode::NineSlice;
  float candidateImageScale = 1.0f;
  float candidateImageOffsetX = 0.0f;
  float candidateImageOffsetY = 0.0f;
  float candidateImageOpacity = 1.0f;
  SliceAxis candidateHorizontalSlice;
  SliceAxis candidateVerticalSlice;
  MarginBox candidateMargin;
  int windowGap = 4;
  PageButtonSpec prevPage;
  PageButtonSpec nextPage;
  std::vector<OverlaySpec> overlays;

  bool hasPinyinImage() const { return !pinyinImage.empty(); }
  bool hasCandidateImage() const { return !candidateImage.empty(); }
};

struct StatusBarButton {
  std::string role;
  int x = 0;
  int y = 0;
  std::vector<std::string> images;
  std::vector<std::string> hoverImages;
  std::vector<std::string> downImages;
};

struct StatusBarSpec {
  std::string image;
  ImageFitMode imageMode = ImageFitMode::NineSlice;
  float imageScale = 1.0f;
  float imageOffsetX = 0.0f;
  float imageOffsetY = 0.0f;
  float imageOpacity = 1.0f;
  std::vector<StatusBarButton> buttons;
  std::vector<OverlaySpec> overlays;

  bool hasContent() const {
    return !image.empty() || !buttons.empty() || !overlays.empty();
  }
};

struct SkinPackage {
  int schemaVersion = 1;
  std::string id;
  std::string name;
  std::string author;
  std::string version;
  std::string description;
  std::string sourceFormat;
  std::filesystem::path dirPath;

  SkinDisplayConfig display;
  CombinedScheme horizontalCombined;
  SplitScheme horizontalSplit;
  CombinedScheme verticalCombined;
  SplitScheme verticalSplit;
  StatusBarSpec statusBar;

  bool hasAnyCandidateImage() const {
    return horizontalCombined.hasImage() || verticalCombined.hasImage() ||
           horizontalSplit.hasCandidateImage() || verticalSplit.hasCandidateImage();
  }
};

// Validates relative skin asset filename (rejects absolute paths and ".." traversal).
bool isSafeSkinAssetRel(std::string_view rel);

// Resolves an asset path inside a skin directory (with case-insensitive fallback).
std::filesystem::path resolveSkinAssetPath(const std::filesystem::path& skinDir,
                                           std::string_view rel);

// Parses "#RRGGBB", "#AARRGGBB", "0xAARRGGBB" into ARGB u32 (0 if empty/invalid).
uint32_t parseSkinHexArgb(std::string_view raw);

// Parses skin.json text directly (pure, unit-testable without filesystem).
std::optional<SkinPackage> parseSkinPackageJson(std::string_view jsonText,
                                                const std::filesystem::path& dirPath = {});

// Loads <dir>/skin.json from disk.
std::optional<SkinPackage> loadSkinPackageFromDir(const std::filesystem::path& dirPath);

// Loads <ZHEGUANG_HOME>/skins/<id>/skin.json from disk.
std::optional<SkinPackage> loadSkinPackageById(std::string_view skinId);

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_SKIN_PACKAGE_H_
