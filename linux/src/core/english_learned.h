// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 自学习的纯英文单词表（保留大小写），Linux 与 Windows 共用。
#ifndef ZG_CORE_ENGLISH_LEARNED_H_
#define ZG_CORE_ENGLISH_LEARNED_H_

#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#include "core/types.h"

namespace zg {

/**
 * 本机自学习的纯英文单词表（2..48 个 ASCII 字母，保留原始大小写）。
 *
 * 落盘格式为 `单词<TAB>次数\n`，按最近使用排在最前；查询时按
 * 「整词命中 > 次数 > 最近使用」排序，同一小写词只保留最高优先级的大小写形式。
 */
class EnglishLearned {
 public:
  struct Entry {
    std::string word;
    int count = 1;
  };

  static constexpr size_t kMaxEntries = 2000;
  static constexpr int kMaxCount = 999;
  static constexpr size_t kMinLength = 2;
  static constexpr size_t kMaxLength = 48;

  static EnglishLearned &instance();

  /** 是不是可学习的纯英文字母串（2..48 个 ASCII 字母）。 */
  static bool isPureEnglish(const std::string &word);

  /** 解析 `单词<TAB>次数` 文本，跳过非法行。 */
  static std::vector<Entry> parse(const std::string &text);

  /** 编回落盘文本，保持表内顺序。 */
  static std::string encode(const std::vector<Entry> &entries);

  /** 绑定落盘文件并读取已有词表；之后文件在磁盘上变化时会自动重读。 */
  void load(const std::string &filePath);

  /** 清空内存内容与路径，供单元测试隔离使用。 */
  void reset();

  /** 记一次纯英文词（保留大小写）；persist 为真且已绑定路径时原子落盘。 */
  bool learn(const std::string &word, bool persist = true);

  /** 移除精确词面；不在表里时返回 false。 */
  bool remove(const std::string &word, bool persist = true);

  /** 表里有没有这个精确词面。 */
  bool contains(const std::string &word);

  /** 按前缀（忽略大小写）取学过的英文词；exactOnly 为真时只返回整词命中。 */
  std::vector<std::string> candidates(const std::string &prefix, int limit = 8,
                                      bool exactOnly = false);

 private:
  void reloadIfChangedLocked(bool force = false);
  bool saveLocked() const;
  static void trim(std::vector<Entry> *entries);

  mutable std::mutex mutex_;
  std::vector<Entry> entries_;
  std::string filePath_;
  std::string stamp_;
  int64_t lastStampCheckMs_ = 0;
  bool loaded_ = false;
};

/**
 * 追踪不经组字直接上屏的 ASCII 字母流（英文直通模式、中文模式下 Shift 首字母等），
 * 在词尾分隔符或与紧随的 raw 组字拼接时吐出完整的纯英文词。
 *
 * 遇到数字、下划线、连字符或 `@` 视为标识符/邮箱片段，整段作废直到下一个词边界。
 */
class DirectEnglishTracker {
 public:
  /** 处理一个直通按键（X11/ASCII KeySym），遇到词尾分隔符时返回结算出的英文词，否则返回空串。 */
  std::string onKeySym(uint32_t sym);

  /** 退格删除缓冲末尾一个字母。 */
  void onBackspace();

  /** 主动结算当前缓冲（如按回车或切出英文模式前），非纯英文词返回空串。 */
  std::string flush();

  /** 把前导直通字母（如中文下先按 Shift+A）与紧随的 raw 组字拼成完整英文词。 */
  std::string consumeWithRaw(const std::string &raw);

  /** 清空状态（焦点切换、方向键、快捷键、中文选词等）。 */
  void reset();

 private:
  std::string buffer_;
  bool poisoned_ = false;
};

/**
 * 桌面端静态英文词表（从随包 `shared/mixed/en.txt` 加载），供首字母大写英文单词模式前缀补全。
 */
class EnglishDict {
 public:
  static EnglishDict &instance();

  /** 从文件加载 `词<TAB>权重`；文件不存在或为空时静默留空。 */
  void load(const std::string &filePath);

  /** 直接从文本加载（供单元测试使用）。 */
  void loadFromText(const std::string &text);

  /** 清空词表。 */
  void reset();

  /** 按前缀（忽略大小写）查词，按「整词命中 > 权重 > 字典序」返回最多 limit 条。 */
  std::vector<std::string> prefixMatches(const std::string &prefix,
                                         int limit = 40) const;

 private:
  struct Item {
    std::string lower;
    std::string word;
    int weight = 0;
  };

  mutable std::mutex mutex_;
  std::vector<Item> items_;
};

/**
 * 生成桌面端英文单词模式候选（合并自学习英文词与静态英文词表，并按当前输入大小写适配）。
 */
Candidates englishWordCandidates(const std::string &typed, int limit = 40);

}  // namespace zg

#endif  // ZG_CORE_ENGLISH_LEARNED_H_
