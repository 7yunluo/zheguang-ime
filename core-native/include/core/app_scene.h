// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 应用场景分类器、按应用持久化中英文模式记忆与 PMI/Lift 门控应用词库。
#ifndef ZG_CORE_APP_SCENE_H_
#define ZG_CORE_APP_SCENE_H_

#include <cstddef>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <unordered_map>
#include <vector>

namespace zg {

enum class InputScene {
  General,
  Chat,
  CodeTerminal,
  UrlBrowser,
  Email,
  DocsNotes,
  Social,
  NumericForm,
  Password,
};

enum InputScopeFlags : uint32_t {
  kScopeNone = 0u,
  kScopePassword = 1u << 0,
  kScopeUrl = 1u << 1,
  kScopeEmail = 1u << 2,
  kScopeNumber = 1u << 3,
  kScopeSearch = 1u << 4,
  kScopeChat = 1u << 5,
  kScopeCode = 1u << 6,
  kScopePrivate = 1u << 7,
};

const char *inputSceneName(InputScene scene);

class AppSceneClassifier {
 public:
  /** 归一化进程名 / 路径 / macOS Bundle ID（如 "C:\\...\\Code.exe" -> "code"）。 */
  static std::string normalizeAppId(const std::string &rawAppId);

  /** 综合前景应用与输入域标志判断当前场景。 */
  static InputScene classify(const std::string &appId,
                             uint32_t inputScopeFlags = kScopeNone);

  /** 是否属于密码/网址/邮箱/数字等应强制临时英文直通的输入域。 */
  static bool isForcedAsciiScope(uint32_t inputScopeFlags);

  /** 是否属于隐私敏感输入（密码或隐身框），禁用个性化学习与上下文采集。 */
  static bool isPrivateScope(uint32_t inputScopeFlags);

  /** 场景的默认中英文模式（终端/IDE 与密码/网址/数字默认英文，其余默认中文）。 */
  static bool defaultAsciiForScene(InputScene scene);
};

/**
 * 按应用持久化中英文模式记忆（app_modes.tsv）。
 * - 终端/IDE 自动种子默认英文，聊天/文档默认中文；
 * - 用户手动按 Shift 切换后调用 rememberMode() 记住该应用偏好；
 * - 密码/URL/邮箱/数字框触发临时强制英文，不覆写该应用的长期记忆。
 */
class AppModeMemory {
 public:
  AppModeMemory() = default;

  static AppModeMemory &instance();

  void load(const std::string &path);
  bool flush(bool force = true);
  void reset();

  bool isTemporaryAsciiForced(uint32_t inputScopeFlags) const;

  /** 决定当前窗口应使用的 ASCII 模式（临时强制域 > 用户记忆 > 场景种子 > fallbackAscii）。 */
  bool resolveAsciiMode(const std::string &appId,
                        uint32_t inputScopeFlags,
                        bool fallbackAscii) const;

  /** 用户在某应用中手动切换中英文后更新并持久化该应用偏好。 */
  void rememberMode(const std::string &appId, bool asciiMode);

  std::optional<bool> savedMode(const std::string &appId) const;

 private:
  mutable std::mutex mutex_;
  std::string path_;
  std::unordered_map<std::string, bool> modes_;
  bool dirty_ = false;
};

/** AppWords 的应用标识归一化策略：桌面端归一进程名/Bundle ID，Android 端保留完整包名。 */
enum class AppIdPolicy {
  NormalizeDesktop,
  PreserveRaw,
};

/**
 * 按应用编码索引的高区分度词表（app_words.tsv，仅本地存储，不跨端同步敏感上下文）。
 * 采用 PMI/Lift 门控（lift > 0.7 且衰减频次 >= 2）过滤跨应用高频通用词。
 */
class AppWords {
 public:
  static constexpr size_t kMaxWordsPerApp = 500;
  static constexpr size_t kMaxApps = 200;
  static constexpr double kHalfLifeDays = 30.0;
  static constexpr int64_t kMaxAgeSec = 180LL * 24 * 3600;
  static constexpr double kMinLift = 0.7;
  static constexpr double kMinCount = 2.0;

  struct ScoredAppWord {
    std::string word;
    double effectiveCount = 0.0;
    double lift = 0.0;
    float boost = 0.0f;
  };

  explicit AppWords(AppIdPolicy policy = AppIdPolicy::NormalizeDesktop)
      : policy_(policy) {}

  static AppWords &instance();

  void load(const std::string &path);
  /** 从 TSV 文本解析（兼容桌面 5 列与 Android 3/4/5 列格式）。 */
  void parseFromText(const std::string &text, int64_t nowSec = 0);
  /** 序列化为 TSV 文本。 */
  std::string toText(int64_t nowSec = 0) const;
  bool flush(bool force = true);
  void reset();

  void record(const std::string &appId,
              const std::string &word,
              const std::string &code = {},
              int64_t nowSec = 0,
              const std::string &initialsCode = {});

  /** 原子回滚指定应用下某个词的频次（退格误上屏撤销用）。 */
  bool decrement(const std::string &appId,
                 const std::string &word,
                 double amount = 1.0,
                 int64_t nowSec = 0);

  /** 从所有应用中删除指定词（及其简体形式）；有删除返回 true。 */
  bool removeWord(const std::string &word);

  /** 返回指定应用下衰减频次最高的若干词（>= minCount）。 */
  std::vector<std::string> top(const std::string &appId,
                               size_t limit = 2,
                               int minCount = 1,
                               int64_t nowSec = 0) const;

  /** 按编码（精确编码、简拼首字母或英文前缀）召回通过 PMI/Lift 门控的专属词及打分。 */
  std::vector<ScoredAppWord> lookupByCode(const std::string &appId,
                                          const std::string &code,
                                          size_t limit = 6,
                                          double minCount = kMinCount,
                                          double minLift = kMinLift,
                                          int64_t nowSec = 0) const;

  /** 计算某个词在指定应用下的 PMI/Lift 门控增益（[0, 2.2]）。 */
  float boostFor(const std::string &appId,
                 const std::string &word,
                 int64_t nowSec = 0,
                 double minCount = kMinCount,
                 double minLift = kMinLift) const;

  /** 按编码返回该应用下通过 PMI/Lift 门控的专属词列表。 */
  std::vector<std::string> candidatesFor(const std::string &appId,
                                         const std::string &code,
                                         size_t limit = 4,
                                         int64_t nowSec = 0) const;

 private:
  struct WordStat {
    double count = 0.0;
    std::string code;
    std::string initialsCode;
    int64_t lastSec = 0;
  };

  struct AppBucket {
    std::unordered_map<std::string, WordStat> words;
    int64_t lastSec = 0;
  };

  static int64_t resolveNowSec(int64_t nowSec);
  static double decayFactor(int64_t lastSec, int64_t nowSec);
  std::string resolveAppKey(const std::string &appId) const;
  double computeLiftLocked(const std::string &appKey,
                           const std::string &word,
                           int64_t nowSec,
                           double *decayedAppCountOut = nullptr) const;
  void pruneAppLocked(AppBucket &bucket, int64_t nowSec);
  void evictOldestAppLocked(int64_t nowSec);

  AppIdPolicy policy_ = AppIdPolicy::NormalizeDesktop;
  mutable std::mutex mutex_;
  std::string path_;
  std::unordered_map<std::string, AppBucket> apps_;
  bool dirty_ = false;
  size_t pendingWrites_ = 0;
  int64_t lastFlushSec_ = 0;
};

}  // namespace zg

#endif  // ZG_CORE_APP_SCENE_H_
