// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "clipboard_popup_logic.h"

#include <algorithm>
#include <cstdio>
#include <ctime>
#include <cwctype>

namespace zg::clipboard_ui {
namespace {

bool isBlankQuery(const std::string& s) {
  for (unsigned char ch : s) {
    if (ch != ' ' && ch != '\t' && ch != '\r' && ch != '\n') {
      return false;
    }
  }
  return true;
}

bool toLocalTm(int64_t timeMs, std::tm& out) {
  if (timeMs <= 0) {
    return false;
  }
  const std::time_t secs = static_cast<std::time_t>(timeMs / 1000);
#ifdef _WIN32
  return localtime_s(&out, &secs) == 0;
#else
  return localtime_r(&secs, &out) != nullptr;
#endif
}

bool equalsIgnoreCase(const std::wstring& a, const wchar_t* b) {
  size_t i = 0;
  for (; b[i] != L'\0'; ++i) {
    if (i >= a.size() || std::towlower(a[i]) != std::towlower(b[i])) {
      return false;
    }
  }
  return i == a.size();
}

}  // namespace

void ClipboardPopupModel::setEntries(std::vector<zg::ClipboardHistoryEntry> entries) {
  searchIndex_.reset();
  allEntries_ = std::move(entries);
  recomputeFiltered();
}

bool ClipboardPopupModel::onQueryChanged(const std::string& query) {
  if (query == query_) {
    return false;
  }
  query_ = query;
  if (!isBlankQuery(query_)) {
    expanded_ = true;
  } else if (!manualExpand_) {
    expanded_ = false;
  }
  selectedIndex_ = 0;
  scrollOffset_ = 0;
  recomputeFiltered();
  return true;
}

EnterAction ClipboardPopupModel::onEnterKey() {
  if (!expanded_) {
    manualExpand_ = true;
    expanded_ = true;
    selectedIndex_ = 0;
    scrollOffset_ = 0;
    recomputeFiltered();
    return EnterAction::ExpandList;
  }
  if (selectedEntry() != nullptr) {
    return EnterAction::PasteSelected;
  }
  return EnterAction::None;
}

bool ClipboardPopupModel::moveSelection(int delta) {
  if (!expanded_) {
    if (delta > 0) {
      manualExpand_ = true;
      expanded_ = true;
      selectedIndex_ = 0;
      scrollOffset_ = 0;
      recomputeFiltered();
      return true;
    }
    return false;
  }
  if (filtered().empty()) {
    return false;
  }
  const int count = static_cast<int>(filtered().size());
  const int next = std::clamp(selectedIndex_ + delta, 0, count - 1);
  if (next == selectedIndex_) {
    return false;
  }
  selectedIndex_ = next;
  ensureSelectionVisible();
  return true;
}

bool ClipboardPopupModel::setSelectedIndex(int index) {
  if (!expanded_ || filtered().empty()) {
    return false;
  }
  const int count = static_cast<int>(filtered().size());
  const int clamped = std::clamp(index, 0, count - 1);
  if (clamped == selectedIndex_) {
    return false;
  }
  selectedIndex_ = clamped;
  return true;
}

bool ClipboardPopupModel::scrollByRows(int deltaRows) {
  if (!expanded_ || filtered().empty()) {
    return false;
  }
  const int maxScroll = maxScrollOffset();
  const int next = std::clamp(scrollOffset_ + deltaRows, 0, maxScroll);
  if (next == scrollOffset_) {
    return false;
  }
  scrollOffset_ = next;
  return true;
}

int ClipboardPopupModel::maxScrollOffset() const {
  const int total = static_cast<int>(filtered().size());
  return std::max(0, total - PopupMetricsDp::kMaxVisibleRows);
}

int ClipboardPopupModel::visibleRowCount() const {
  if (!expanded_) {
    return 0;
  }
  return std::min(static_cast<int>(filtered().size()), PopupMetricsDp::kMaxVisibleRows);
}

int ClipboardPopupModel::desiredHeightDp() const {
  if (!expanded_) {
    return PopupMetricsDp::kSearchBarHeight;
  }
  if (filtered().empty()) {
    return PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
           PopupMetricsDp::kEmptyRowHeight;
  }
  return PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
         PopupMetricsDp::kListPadTop + visibleRowCount() * PopupMetricsDp::kRowHeight +
         PopupMetricsDp::kListPadBottom;
}

const zg::ClipboardHistoryEntry* ClipboardPopupModel::selectedEntry() const {
  if (!expanded_ || filtered().empty()) {
    return nullptr;
  }
  if (selectedIndex_ < 0 || selectedIndex_ >= static_cast<int>(filtered().size())) {
    return nullptr;
  }
  return &filtered()[static_cast<size_t>(selectedIndex_)];
}

void ClipboardPopupModel::recomputeFiltered() {
  showAll_ = expanded_ && isBlankQuery(query_);
  indices_.clear();
  if (expanded_ && !showAll_) {
    if (!searchIndex_) searchIndex_.emplace(allEntries_);
    indices_ = searchIndex_->search(query_);
  }
  if (filtered().empty()) {
    selectedIndex_ = 0;
    scrollOffset_ = 0;
    return;
  }
  selectedIndex_ = std::clamp(selectedIndex_, 0, static_cast<int>(filtered().size()) - 1);
  scrollOffset_ = std::clamp(scrollOffset_, 0, maxScrollOffset());
  ensureSelectionVisible();
}

void ClipboardPopupModel::ensureSelectionVisible() {
  if (selectedIndex_ < scrollOffset_) {
    scrollOffset_ = selectedIndex_;
  } else if (selectedIndex_ >= scrollOffset_ + PopupMetricsDp::kMaxVisibleRows) {
    scrollOffset_ = selectedIndex_ - PopupMetricsDp::kMaxVisibleRows + 1;
  }
  scrollOffset_ = std::clamp(scrollOffset_, 0, maxScrollOffset());
}

std::string collapsePreviewUtf8(const std::string& utf8, size_t maxCodePoints) {
  std::string out;
  out.reserve(std::min<size_t>(utf8.size(), maxCodePoints * 3 + 4));
  bool prevWs = true;
  size_t cpCount = 0;
  size_t i = 0;
  while (i < utf8.size()) {
    const unsigned char b = static_cast<unsigned char>(utf8[i]);
    if (b == ' ' || b == '\t' || b == '\r' || b == '\n' || b == '\v' || b == '\f') {
      if (!prevWs) {
        if (cpCount >= maxCodePoints) {
          out += "\xE2\x80\xA6";
          return out;
        }
        out.push_back(' ');
        ++cpCount;
        prevWs = true;
      }
      ++i;
      continue;
    }
    size_t seqLen = 1;
    if ((b & 0xE0u) == 0xC0u) {
      seqLen = 2;
    } else if ((b & 0xF0u) == 0xE0u) {
      seqLen = 3;
    } else if ((b & 0xF8u) == 0xF0u) {
      seqLen = 4;
    }
    if (i + seqLen > utf8.size()) {
      seqLen = utf8.size() - i;
    }
    if (cpCount >= maxCodePoints) {
      while (!out.empty() && out.back() == ' ') {
        out.pop_back();
      }
      out += "\xE2\x80\xA6";
      return out;
    }
    out.append(utf8, i, seqLen);
    ++cpCount;
    prevWs = false;
    i += seqLen;
  }
  while (!out.empty() && out.back() == ' ') {
    out.pop_back();
  }
  return out;
}

std::string formatShortLocalTime(int64_t timeMs, int64_t nowMs) {
  std::tm itemTm{};
  if (!toLocalTm(timeMs, itemTm)) {
    return {};
  }
  std::tm nowTm{};
  const bool hasNow = toLocalTm(nowMs, nowTm);
  char buf[32]{};
  if (hasNow && itemTm.tm_year == nowTm.tm_year && itemTm.tm_mon == nowTm.tm_mon &&
      itemTm.tm_mday == nowTm.tm_mday) {
    std::snprintf(buf, sizeof(buf), "%02d:%02d", itemTm.tm_hour, itemTm.tm_min);
  } else {
    std::snprintf(buf, sizeof(buf), "%02d-%02d", itemTm.tm_mon + 1, itemTm.tm_mday);
  }
  return buf;
}

bool parseTargetHwndValue(const std::wstring& value, uintptr_t& outHwnd) {
  if (value.empty()) {
    return false;
  }
  uintptr_t acc = 0;
  for (wchar_t ch : value) {
    if (ch < L'0' || ch > L'9') {
      return false;
    }
    const uintptr_t digit = static_cast<uintptr_t>(ch - L'0');
    if (acc > (static_cast<uintptr_t>(-1) - digit) / 10u) {
      return false;
    }
    acc = acc * 10u + digit;
  }
  outHwnd = acc;
  return acc != 0;
}

bool isPasteableWindowClass(const std::wstring& className) {
  if (className.empty()) {
    return false;
  }
  return !equalsIgnoreCase(className, L"Shell_TrayWnd") &&
         !equalsIgnoreCase(className, L"Shell_SecondaryTrayWnd") &&
         !equalsIgnoreCase(className, L"Progman") &&
         !equalsIgnoreCase(className, L"WorkerW") &&
         !equalsIgnoreCase(className, L"ZheGuangServerTrayWindow") &&
         !equalsIgnoreCase(className, L"ZheGuangServerHiddenWindow") &&
         !equalsIgnoreCase(className, L"ZheGuangClipboardPopupWindow") &&
         !equalsIgnoreCase(className, L"ZheGuangCandidatePopup") &&
         !equalsIgnoreCase(className, L"ZheGuangStatusBar");
}

}  // namespace zg::clipboard_ui
