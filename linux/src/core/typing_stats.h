// 输入统计：按天记录字数、速度、按键热力、改错与词频，格式与 Android 端 TypingStats 完全一致。
#ifndef ZG_CORE_TYPING_STATS_H_
#define ZG_CORE_TYPING_STATS_H_

#include <cstdint>
#include <functional>
#include <map>
#include <string>
#include <utility>
#include <vector>

namespace zg {

/** 按键落点在键内的相对位置（0..100）。 */
struct TouchPoint {
  int x = 50;
  int y = 50;

  static constexpr int kScale = 100;
  bool operator==(const TouchPoint &other) const {
    return x == other.x && y == other.y;
  }
};

/** 一次改错：按了 typed，退格删掉，再按 intended。 */
struct KeyPair {
  std::string typed;
  std::string intended;

  bool operator<(const KeyPair &other) const {
    return typed != other.typed ? typed < other.typed : intended < other.intended;
  }
  bool operator==(const KeyPair &other) const {
    return typed == other.typed && intended == other.intended;
  }
};

/** 单日按设备统计的复合键（允许同名但 deviceId 不同的设备共存）。 */
struct DeviceKey {
  std::string name;
  std::string deviceId;

  bool operator<(const DeviceKey &other) const {
    return name != other.name ? name < other.name : deviceId < other.deviceId;
  }
  bool operator==(const DeviceKey &other) const {
    return name == other.name && deviceId == other.deviceId;
  }
};

/** 单台设备在一天（或一段时间）内的输入统计。 */
struct DeviceTypingStats {
  int committed = 0;
  int keystrokes = 0;
  int64_t typingMs = 0;
  int deletes = 0;
  int commits = 0;
  std::string deviceId;

  bool isEmpty() const {
    return committed <= 0 && keystrokes <= 0 && typingMs <= 0 && deletes <= 0 &&
           commits <= 0;
  }

  int charsPerMinute() const;
  double charsPerCommit() const;
  double deleteRatio() const;
  DeviceTypingStats plus(const DeviceTypingStats &other) const;
  bool operator==(const DeviceTypingStats &other) const {
    return committed == other.committed && keystrokes == other.keystrokes &&
           typingMs == other.typingMs && deletes == other.deletes &&
           commits == other.commits && deviceId == other.deviceId;
  }
};

/** 一天的输入统计，磁盘格式与 Android 的 filesDir/typing_stats/yyyy-MM-dd.txt 逐行对齐。 */
struct TypingStats {
  std::string date;
  int committed = 0;
  int keystrokes = 0;
  int64_t typingMs = 0;
  std::map<std::string, int> keyCounts;
  std::map<std::string, int> wordCounts;
  int deletes = 0;
  int commits = 0;
  std::map<std::string, std::vector<TouchPoint>> touches;
  std::map<KeyPair, int> typos;
  std::map<DeviceKey, DeviceTypingStats> devices;

  static constexpr int64_t kMinSpeedMs = 5000;
  static constexpr int64_t kIdleGapMs = 2000;
  static constexpr int kStoreKeys = 120;
  static constexpr int kStoreWords = 300;
  static constexpr int kStoreTouchesPerKey = 60;
  static constexpr int kStoreTypos = 60;
  static constexpr int kDisplayKeys = 120;
  static constexpr int kDisplayWords = 36;
  static constexpr int kDisplayTypos = 10;
  static constexpr int kMaxWordLength = 12;
  static constexpr int kMaxCommitLength = 24;
  static constexpr int64_t kMaxVoiceMsPerChar = kIdleGapMs;

  bool isEmpty() const {
    return committed == 0 && keystrokes == 0 && keyCounts.empty() &&
           wordCounts.empty();
  }

  /** 每分钟输入字数，有效时长不足 5 秒时记 0。 */
  int charsPerMinute() const;

  /** 平均每次上屏字数，保留一位小数。 */
  double charsPerCommit() const;

  /** 退格占全部按键的比例。 */
  double deleteRatio() const;

  std::vector<std::pair<std::string, int>> topKeys(int limit = kDisplayKeys) const;
  std::vector<std::pair<std::string, int>> topWords(int limit = kDisplayWords) const;
  std::vector<std::pair<KeyPair, int>> topTypos(int limit = kDisplayTypos) const;

  /** 累加另一份统计。 */
  TypingStats plus(const TypingStats &other) const;

  /** 若当前记录尚未绑定设备，把这份统计的总量记到 deviceName（及可选 deviceId）名下。 */
  TypingStats withDevice(const std::string &deviceName,
                         const std::string &deviceId = std::string()) const;

  /** 落盘前裁剪到上限，防止单日文件无限膨胀。 */
  TypingStats trimmed(int maxKeys = kStoreKeys, int maxWords = kStoreWords,
                      int maxTouches = kStoreTouchesPerKey,
                      int maxTypos = kStoreTypos) const;

  /** 合并多天统计。 */
  static TypingStats sum(const std::vector<TypingStats> &days);
};

/** 按键在统计里的类别，用来识别改错。 */
enum class StatsKeyKind {
  Letter,
  Delete,
  Other,
};

/**
 * 按键与上屏的即时内存累加器，按日期分批，由调用方定期 drain() 落盘。
 */
class TypingStatsSession {
 public:
  using TodayProvider = std::function<std::string()>;

  static constexpr int64_t kTypoWindowMs = 3000;

  explicit TypingStatsSession(TodayProvider today = defaultToday);

  /** 记一次按键。 */
  void key(const std::string &label, int64_t atMs,
           StatsKeyKind kind = StatsKeyKind::Other, bool trackToday = true,
           bool trackAnalysis = true);

  /** 记一次上屏。 */
  void commit(const std::string &word, int64_t atMs, bool trackWord = true,
              bool trackToday = true);

  /** 标记语音识别开始（或重置当前语音段起点），用于计算语音输入耗时。 */
  void voiceStart(int64_t atMs);

  /** 取消或收尾当前语音计时，避免残留起点影响后续输入。 */
  void voiceCancel();

  /**
   * 记一次语音上屏：计入上屏字数、上屏次数与本段语音有效耗时（不受 24 字粘贴上限限制），
   * 不计入按键次数与词频，并推进段起点避免多段 `SegmentFinal + Final` 重复计时。
   * 当 [endAtMs] > 0（如松手结束说话后等待离线精校）时，以 [endAtMs] 作为说话结束时刻。
   */
  void voiceCommit(const std::string &text, int64_t atMs,
                   bool trackToday = true, int64_t endAtMs = 0);

  /** 打断正在识别的改错。 */
  void breakCorrection();

  /** 是否有尚未落盘的统计增量。 */
  bool hasPending() const { return !batches_.empty(); }

  /** 取出并清空尚未落盘的增量。 */
  std::vector<TypingStats> drain();

  /** 当前本地日期 yyyy-MM-dd。 */
  static std::string defaultToday();

  /** 归一化键面标签（单字母转大写，半角逗句号转全角）。 */
  static std::string normalizeLabel(const std::string &label);

 private:
  struct Batch {
    int committed = 0;
    int keystrokes = 0;
    int64_t typingMs = 0;
    int64_t lastKeyAt = 0;
    int deletes = 0;
    int commits = 0;
    std::map<std::string, int> keys;
    std::map<std::string, int> words;
    std::map<std::string, std::vector<TouchPoint>> touches;
    std::map<KeyPair, int> typos;

    TypingStats toStats(const std::string &date) const;
  };

  Batch &batchOf(const std::string &date);
  void trackTypo(Batch &batch, const std::string &name, int64_t atMs,
                 StatsKeyKind kind, bool trackToday, bool trackAnalysis);
  void resetTypo();

  TodayProvider today_;
  std::map<std::string, Batch> batches_;
  std::vector<std::string> batchOrder_;
  std::string lastLetter_;
  int64_t lastLetterAt_ = 0;
  std::string deletedLetter_;
  int deleteRun_ = 0;
  int64_t voiceStartAt_ = 0;
};

/** 每日输入统计的文件存储（一天一个 yyyy-MM-dd.txt）。 */
class TypingStatsRepository {
 public:
  explicit TypingStatsRepository(std::string rootDir);

  /** 读取某一天的统计，不存在时返回空统计。 */
  TypingStats read(const std::string &date) const;

  /** 把一份增量累加进对应日期的文件；若提供 deviceName（与可选 deviceId）则一并计入按设备统计。 */
  bool merge(const TypingStats &delta,
             const std::string &deviceName = std::string(),
             const std::string &deviceId = std::string()) const;

  /** 设备改名后，把本地历史统计文件里 oldName（或同 deviceId）的数据迁移并合并到 newName 下。 */
  void renameDevice(const std::string &oldName,
                    const std::string &newName,
                    const std::string &deviceId = std::string()) const;

  /** 删除本地历史统计文件里指定设备（按 deviceId 或 deviceName 匹配）的分设备统计，保留天级总量。 */
  bool deleteDevice(const std::string &deviceName,
                    const std::string &deviceId = std::string()) const;

  /** 所有日期的上屏字数合计，只读每个文件的第一行。 */
  int totalCommitted() const;

  /** 有记录的日期列表，按字典序从早到晚。 */
  std::vector<std::string> dates() const;

  /** 清空所有统计文件。 */
  void clear() const;

  /** 序列化与反序列化，供测试直接校验。 */
  static std::string format(const TypingStats &stats);
  static TypingStats parse(const std::string &date, const std::string &text);

 private:
  std::string fileOf(const std::string &date) const;
  std::string rootDir_;
};

/** 输入等级进度，与 core/TypingLevel.kt 对齐（50 级，门槛 (n-1)^2 * 800）。 */
struct TypingLevelProgress {
  int number = 1;
  std::string title;
  int chars = 0;
  int intoLevel = 0;
  int span = 800;
  int toNext = 800;
  std::string nextTitle;
  bool isMax = false;
  double progress = 0.0;

  static TypingLevelProgress of(int totalChars);
};

}  // namespace zg

#endif  // ZG_CORE_TYPING_STATS_H_
