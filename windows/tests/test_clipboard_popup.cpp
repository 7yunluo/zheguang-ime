// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "clipboard_popup_logic.h"

namespace {

#define ZG_CHECK(cond)                                                          \
  do {                                                                          \
    if (!(cond)) {                                                              \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);      \
      std::exit(1);                                                             \
    }                                                                           \
  } while (0)

zg::ClipboardHistoryEntry makeEntry(const std::string& text,
                                    bool cloud = false,
                                    const std::string& dev = "",
                                    int64_t timeMs = 1700000000000LL) {
  zg::ClipboardHistoryEntry e;
  e.text = text;
  e.fromCloud = cloud;
  e.device = dev;
  e.timeMs = timeMs;
  return e;
}

void testInitialCollapsedAndEnterExpandsThenPastes() {
  using namespace zg::clipboard_ui;
  ClipboardPopupModel m;
  std::vector<zg::ClipboardHistoryEntry> items;
  for (int i = 0; i < 8; ++i) {
    items.push_back(makeEntry("clip-item-" + std::to_string(i)));
  }
  m.setEntries(items);

  // Initially collapsed to just the single search bar
  ZG_CHECK(!m.isExpanded());
  ZG_CHECK(m.desiredHeightDp() == PopupMetricsDp::kSearchBarHeight);
  ZG_CHECK(m.selectedEntry() == nullptr);

  // Press Enter with empty query -> expands to show all items (capped at 6 visible rows)
  ZG_CHECK(m.onEnterKey() == EnterAction::ExpandList);
  ZG_CHECK(m.isExpanded());
  ZG_CHECK(m.isManualExpanded());
  ZG_CHECK(m.filtered().size() == 8);
  ZG_CHECK(m.visibleRowCount() == PopupMetricsDp::kMaxVisibleRows);
  ZG_CHECK(m.selectedIndex() == 0);
  ZG_CHECK(m.selectedEntry() != nullptr);
  ZG_CHECK(m.selectedEntry()->text == "clip-item-0");

  // Arrow down scrolls viewport when crossing visible limit
  for (int i = 0; i < 7; ++i) {
    ZG_CHECK(m.moveSelection(+1));
  }
  ZG_CHECK(m.selectedIndex() == 7);
  ZG_CHECK(m.scrollOffset() == 2);
  ZG_CHECK(m.selectedEntry()->text == "clip-item-7");

  // Pressing Enter while expanded selects item for immediate direct paste
  ZG_CHECK(m.onEnterKey() == EnterAction::PasteSelected);
}

void testDirectTypingAutoExpandsAndFiltersAndCollapses() {
  using namespace zg::clipboard_ui;
  ClipboardPopupModel m;
  m.setEntries({
      makeEntry("GitHub token for CI"),
      makeEntry("会议纪要 明天三点", true, "Pixel 9"),
      makeEntry("Rust Win32 popup"),
  });

  ZG_CHECK(!m.isExpanded());

  // Typing immediately expands & filters without needing Enter first
  ZG_CHECK(m.onQueryChanged("pixel 会议"));
  ZG_CHECK(m.isExpanded());
  ZG_CHECK(!m.isManualExpanded());
  ZG_CHECK(m.filtered().size() == 1);
  ZG_CHECK(m.selectedEntry() != nullptr);
  ZG_CHECK(m.selectedEntry()->text == "会议纪要 明天三点");
  ZG_CHECK(m.onEnterKey() == EnterAction::PasteSelected);

  // A live history replacement must invalidate the text index and point at the new original.
  m.setEntries({makeEntry("different"), makeEntry("会议安排", true, "Pixel 8")});
  ZG_CHECK(m.filtered().size() == 1);
  ZG_CHECK(m.selectedEntry() == &m.allEntries()[1]);
  ZG_CHECK(m.selectedEntry()->text == "会议安排");

  // No match shows compact empty state
  ZG_CHECK(m.onQueryChanged("no-such-keyword"));
  ZG_CHECK(m.isExpanded());
  ZG_CHECK(m.filtered().empty());
  ZG_CHECK(m.desiredHeightDp() ==
           PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
               PopupMetricsDp::kEmptyRowHeight);
  ZG_CHECK(m.onEnterKey() == EnterAction::None);

  // Clearing query when not manually expanded collapses cleanly back to search bar
  ZG_CHECK(m.onQueryChanged(""));
  ZG_CHECK(!m.isExpanded());
  ZG_CHECK(m.desiredHeightDp() == PopupMetricsDp::kSearchBarHeight);
}

void testPreviewAndHelpers() {
  using namespace zg::clipboard_ui;
  ZG_CHECK(collapsePreviewUtf8("  hello\r\n\tworld   foo  ", 96) == "hello world foo");
  ZG_CHECK(collapsePreviewUtf8("一二三四五", 3) == "一二三…");

  uintptr_t h = 0;
  ZG_CHECK(parseTargetHwndValue(L"123456", h) && h == 123456);
  ZG_CHECK(!parseTargetHwndValue(L"", h));
  ZG_CHECK(!parseTargetHwndValue(L"0", h));
  ZG_CHECK(!parseTargetHwndValue(L"abc", h));

  ZG_CHECK(isPasteableWindowClass(L"Notepad"));
  ZG_CHECK(isPasteableWindowClass(L"Chrome_WidgetWin_1"));
  ZG_CHECK(!isPasteableWindowClass(L"Shell_TrayWnd"));
  ZG_CHECK(!isPasteableWindowClass(L"Progman"));
  ZG_CHECK(!isPasteableWindowClass(L"ZheGuangServerTrayWindow"));
  ZG_CHECK(!isPasteableWindowClass(L"ZheGuangClipboardPopupWindow"));
}

}  // namespace

int main() {
  testInitialCollapsedAndEnterExpandsThenPastes();
  testDirectTypingAutoExpandsAndFiltersAndCollapses();
  testPreviewAndHelpers();
  std::printf("PASS test_clipboard_popup\n");
  return 0;
}
