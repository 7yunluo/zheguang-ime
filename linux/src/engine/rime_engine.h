// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// librime C API 的薄封装：会话、按键、候选、上屏。
#ifndef ZG_ENGINE_RIME_ENGINE_H_
#define ZG_ENGINE_RIME_ENGINE_H_

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

namespace zg {

/** 一条候选：词面、拼音注释（拼写提示），以及它在 rime 候选表里的全局序号。 */
struct RimeCandidateItem {
  std::string text;
  std::string comment;
  int index = -1;
  int correctedConsumed = 0;
};

/** 一次取样的会话快照。 */
struct RimeSnapshot {
  bool composing = false;
  std::string preedit;
  int caret = 0;
  int selStart = 0;
  int selEnd = 0;
  std::string commitPreview;
  bool hasNativeCorrection = false;
  std::vector<RimeCandidateItem> candidates;
};

struct Settings;

class RimeEngine {
 public:
  static RimeEngine &instance();

  /** 初始化 librime；sharedDir 是随包资源，userDir 是用户数据。finalize() 后可重新调用。 */
  bool initialize(const std::string &sharedDir, const std::string &userDir);
  /** 关闭 librime 运行时并释放已映射的 .gram / 词库文件句柄（不卸载全局 setup）。 */
  void finalize();
  bool initialized() const { return initialized_.load(); }
  /** 标记当前是否启用了大型外置语法模型（用于控制按需映射优化与内存裁剪）。 */
  void setExternalGrammarActive(bool active) { externalGrammarActive_.store(active); }
  bool externalGrammarActive() const { return externalGrammarActive_.load(); }
  /** Linux 上对大型只读 .gram 映射施加 MADV_RANDOM，抑制随机访问时的顺序预读放大。 */
  int optimizeGrammarMapping();
  /**
   * 裁剪大型外置 .gram 占用的常驻页（Linux: MADV_DONTNEED / 可选 MADV_PAGEOUT；
   * Windows: SetProcessWorkingSetSize 移入 Standby List）。
   * minRssMb > 0 时仅在当前占用超过阈值后才裁剪。
   */
  int trimGrammarMemory(bool evictCache, int minRssMb);
  /** 部署（资源变了或首次启动）；fullCheck 为真时重建全部表。 */
  bool deploy(bool fullCheck);
  /** 已部署过的方案 id 列表。 */
  std::vector<std::string> schemas() const;

  int64_t createSession();
  void destroySession(int64_t session);
  bool selectSchema(int64_t session, const std::string &schemaId);

  bool processKey(int64_t session, int keysym, int mask);
  /** 取组字状态与最多 limit 条候选（跨页读，供应用层自己裁剪与分页）。 */
  RimeSnapshot snapshot(int64_t session, int limit) const;
  /** 按 rime 侧全局序号选词。 */
  bool selectCandidate(int64_t session, int index);
  /** 按 rime 侧全局序号删除用户词典里的候选。 */
  bool deleteCandidate(int64_t session, int index);
  std::string commit(int64_t session);
  void clearComposition(int64_t session);
  /** 清空组字并重置会话的 commit_history（换焦点、重置或断句时用）。 */
  void clearCommitHistory(int64_t session);
  bool commitComposition(int64_t session);
  bool composing(int64_t session) const;
  std::string input(int64_t session) const;
  int caret(int64_t session) const;
  void setCaret(int64_t session, int pos);
  void setOption(int64_t session, const std::string &name, bool value);
  bool getOption(int64_t session, const std::string &name) const;
  void setProperty(int64_t session, const std::string &name,
                   const std::string &value);
  /** 把智能纠错配置推给 librime 运行时属性（probe 会话清空 zg_neighbors）。 */
  void applyCorrectionProperties(int64_t session, const Settings &settings,
                                 bool doublePinyin, bool probe = false);
  /** 当前会话所用方案的 id。 */
  std::string currentSchema(int64_t session) const;
  /** 部署失败或未就绪时的原因，供界面提示。 */
  const std::string &failure() const { return failure_; }

 private:
  RimeEngine() = default;
  bool setupDone_ = false;
  std::atomic<bool> initialized_{false};
  std::atomic<bool> externalGrammarActive_{false};
  std::string userDir_;
  std::string failure_;
};

}  // namespace zg

#endif  // ZG_ENGINE_RIME_ENGINE_H_
