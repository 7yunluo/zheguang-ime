// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Pure state machine and layout helpers for the minimalist Windows clipboard spotlight popup.

#ifndef ZG_WINDOWS_CLIPBOARD_CLIPBOARD_POPUP_LOGIC_H_
#define ZG_WINDOWS_CLIPBOARD_CLIPBOARD_POPUP_LOGIC_H_

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

#include "core/clipboard_history.h"

namespace zg::clipboard_ui {

enum class EnterAction {
  None,
  ExpandList,
  PasteSelected,
};

struct PopupMetricsDp {
  static constexpr int kWindowWidth = 380;
  static constexpr int kSearchBarHeight = 44;
  static constexpr int kDividerHeight = 1;
  static constexpr int kRowHeight = 38;
  static constexpr int kListPadTop = 4;
  static constexpr int kListPadBottom = 6;
  static constexpr int kEmptyRowHeight = 44;
  static constexpr int kMaxVisibleRows = 6;
};

class ClipboardPopupModel {
 public:
  void setEntries(std::vector<zg::ClipboardHistoryEntry> entries);

  bool onQueryChanged(const std::string& query);
  EnterAction onEnterKey();
  bool moveSelection(int delta);
  bool setSelectedIndex(int index);
  bool scrollByRows(int deltaRows);

  bool isExpanded() const { return expanded_; }
  bool isManualExpanded() const { return manualExpand_; }
  const std::string& query() const { return query_; }
  const std::vector<zg::ClipboardHistoryEntry>& allEntries() const { return allEntries_; }
  // 空查询直接借用原列表，搜索后按下标访问；滚动与粘贴始终读取原文。
  struct FilteredEntries {
    const std::vector<zg::ClipboardHistoryEntry>& entries;
    const std::vector<size_t>& indices;
    bool showAll;

    size_t size() const { return showAll ? entries.size() : indices.size(); }
    bool empty() const { return size() == 0; }
    const zg::ClipboardHistoryEntry& operator[](size_t i) const {
      return entries[showAll ? i : indices[i]];
    }
  };
  FilteredEntries filtered() const { return {allEntries_, indices_, showAll_}; }
  int selectedIndex() const { return selectedIndex_; }
  int scrollOffset() const { return scrollOffset_; }
  int maxScrollOffset() const;
  int visibleRowCount() const;
  int desiredHeightDp() const;
  const zg::ClipboardHistoryEntry* selectedEntry() const;

 private:
  void recomputeFiltered();
  void ensureSelectionVisible();

  std::vector<zg::ClipboardHistoryEntry> allEntries_;
  std::optional<zg::ClipboardSearchIndex> searchIndex_;
  std::vector<size_t> indices_;
  bool showAll_ = false;
  std::string query_;
  bool expanded_ = false;
  bool manualExpand_ = false;
  int selectedIndex_ = 0;
  int scrollOffset_ = 0;
};

/** Collapses line breaks/tabs/runs of whitespace into single spaces and truncates cleanly. */
std::string collapsePreviewUtf8(const std::string& utf8, size_t maxCodePoints = 96);

/** Formats an epoch-ms timestamp compactly ("HH:MM" for today, "MM-DD" otherwise). */
std::string formatShortLocalTime(int64_t timeMs, int64_t nowMs);

/** Parses an unsigned integer window handle passed via `--target <hwnd>`. */
bool parseTargetHwndValue(const std::wstring& value, uintptr_t& outHwnd);

/** Returns false for desktop/taskbar/shell chrome classes where Ctrl+V must not be sent. */
bool isPasteableWindowClass(const std::wstring& className);

}  // namespace zg::clipboard_ui

#endif  // ZG_WINDOWS_CLIPBOARD_CLIPBOARD_POPUP_LOGIC_H_
