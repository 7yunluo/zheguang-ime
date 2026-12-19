// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面端共用的本地剪贴板历史存储与搜索（JSON 格式与 Android history.json 对齐）。
#ifndef ZG_CORE_CLIPBOARD_HISTORY_H_
#define ZG_CORE_CLIPBOARD_HISTORY_H_

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace zg {

struct ClipboardHistoryEntry {
  std::string text;
  std::string mime = "text/plain";
  int64_t timeMs = 0;
  bool fromCloud = false;
  std::string device;
  std::string deviceId;
};

/** 弹窗连续输入时复用小写正文，结果只保存原列表下标。 */
class ClipboardSearchIndex {
 public:
  explicit ClipboardSearchIndex(const std::vector<ClipboardHistoryEntry> &entries);
  std::vector<size_t> search(const std::string &query) const;

 private:
  struct Row {
    std::string text;
    std::string device;
  };
  std::vector<Row> rows_;
};

class ClipboardHistoryStore {
 public:
  static constexpr size_t kMaxPersistUtf16Chars = 20000;
  static constexpr int kDefaultLimit = 100;
  static constexpr int kMinLimit = 20;
  static constexpr int kMaxLimit = 1000;

  explicit ClipboardHistoryStore(std::string filePath = {});

  const std::string &filePath() const { return filePath_; }

  std::vector<ClipboardHistoryEntry> load() const;
  bool save(const std::vector<ClipboardHistoryEntry> &entries) const;

  /**
   * 记录一条新的剪贴板文本：自动去重置顶并按 limit 裁剪后原子落盘。
   * 空文本或超长文本（> 20000 UTF-16 code units）会被忽略并返回 false。
   */
  bool record(const std::string &text,
              bool fromCloud,
              const std::string &device,
              const std::string &deviceId,
              int64_t timeMs,
              int limit = kDefaultLimit) const;

  /** 删除所有正文等于 text 的记录并落盘。 */
  bool removeByText(const std::string &text) const;

  /** 清空全部本地历史并落盘。 */
  bool clear() const;

  /** 统计 UTF-8 字符串对应的 UTF-16 码元长度，用于跨端上限对齐。 */
  static size_t utf16Length(const std::string &utf8);

  /**
   * 跨端一致的多关键词搜索：
   * - 按空白分词，大小写不敏感 AND 匹配（匹配正文与来源设备名）
   * - 排序：完整短语命中正文 > 全部分词命中正文 > 结合来源设备命中，同级保持原有顺序
   */
  static std::vector<ClipboardHistoryEntry> search(
      const std::vector<ClipboardHistoryEntry> &entries,
      const std::string &query);

  static std::string serializeJson(const std::vector<ClipboardHistoryEntry> &entries);
  static std::vector<ClipboardHistoryEntry> parseJson(const std::string &json);

 private:
  std::string filePath_;
};

/** 当前 Unix 毫秒时间戳。 */
int64_t clipboardNowEpochMs();

/** 便捷记录一条来自本机的剪贴板文本到默认 history.json（读取当前设置里的条数上限与设备名）。 */
bool recordLocalClipboardText(const std::string &text, int64_t timeMs = 0);

/**
 * 检查 text 是否与刚刚由晢珖设置/浮窗写回系统剪贴板的内部标记匹配（6 秒内有效）；
 * 若匹配则消费并删除标记文件返回 true，用于避免云端条目被宿主监听覆写为本机或重复推送。
 */
bool consumeClipboardReapplyMarker(const std::string &text, int64_t nowMs = 0);

}  // namespace zg

#endif  // ZG_CORE_CLIPBOARD_HISTORY_H_
