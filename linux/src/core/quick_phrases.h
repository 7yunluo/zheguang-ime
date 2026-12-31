// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 快捷短语的存储格式：一行一条，名称与内容用制表符隔开，内容里的换行/制表符/反斜杠转义。
#ifndef ZG_CORE_QUICK_PHRASES_H_
#define ZG_CORE_QUICK_PHRASES_H_

#include <cstdint>
#include <mutex>
#include <set>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace zg {

/** 一条快捷短语：名称做列表标签，内容是要上屏的文字。 */
struct QuickPhrase {
  std::string label;    // 名称，可以为空
  std::string content;  // 内容，可含换行
};

/** 一条可按编码快速打出的快捷短语：编码、候选栏单行预览、完整上屏内容。 */
struct QuickPhraseEntry {
  std::string code;
  std::string display;
  std::string text;
};

/** 解析存储串；空条目、坏行与内容为空的条目跳过。 */
std::vector<QuickPhrase> parseQuickPhrases(const std::string &stored);
/** 写回存储串，内容为空的条目不写。 */
std::string formatQuickPhrases(const std::vector<QuickPhrase> &phrases);
/** 面板里显示用的标题：名称优先，否则取内容第一行开头十个字。 */
std::string quickPhraseTitle(const QuickPhrase &phrase);

/** 名称压成单行并去掉首尾空白。 */
std::string cleanQuickPhraseLabel(const std::string &value);
/** 内容统一成换行符并去掉首尾空白。 */
std::string cleanQuickPhraseContent(const std::string &value);

/**
 * 候选栏上的单行预览写法（对齐安卓端 QuickPhraseTyping.displayOf）：
 * 换行与连续空白压成一个空格，超过 24 字截断并加「…」，上屏仍使用完整内容。
 */
std::string quickPhraseDisplay(const std::string &text);

/**
 * 从随包拼音词库（zheguang_pinyin_26.dict.yaml）正文构建快捷短语名称拼音索引，
 * 与安卓端 PinyinLexicon / dict/build_pinyin_lexicon.py 口径一致。
 */
bool loadQuickPhraseLexiconFromDictBuffer(std::string_view data);
/** 重置快捷短语名称拼音索引（仅供单元测试使用）。 */
void resetQuickPhraseLexiconForTest();

/** 把纯汉字短语名称转为规范空格分隔全拼；查不出读音返回空串。 */
std::string quickPhrasePinyinOfHan(const std::string &han);
/** 按指定输入方案把短语名称编成快速输入码（对齐安卓端 QuickPhraseTyping.codeOf）。 */
std::string quickPhraseCodeOf(const std::string &title,
                              const std::string &schemaId);
/** 把短语表编成指定方案的快速输入索引；没填名称或读不出拼音的条目跳过。 */
std::vector<QuickPhraseEntry> indexQuickPhrases(
    const std::vector<QuickPhrase> &phrases, const std::string &schemaId);
/** 整串编码（忽略音节分隔符与空白，大小写不敏感）精准命中短语索引时返回匹配条目。 */
std::vector<QuickPhraseEntry> matchQuickPhrases(
    const std::vector<QuickPhraseEntry> &entries, const std::string &input);

/**
 * 从整段上屏文本中按顺序剔除本次部分选字已选中的快捷短语片段，
 * 仅保留用户真实拼写上屏的文字用于输入统计。
 */
std::string stripQuickPhraseParts(
    const std::string &committed,
    const std::vector<std::string> &pickedQuickPhrases);

/**
 * 快捷短语实时查询与匹配器：
 * - 主源直接热读取 `config/phrases.tsv`（按路径与 mtime/size 惰性缓存，改完即生效，无需部署 Rime）；
 * - 兼容仅存在 `user/quick_phrase_<schema>.txt` 的旧表与五笔码表；
 * - 同时用于候选前端注入（对齐安卓端 QuickPhraseTyping）与输入统计排除识别。
 */
class QuickPhraseLookup {
 public:
  static QuickPhraseLookup &instance();

  /** 返回 [schemaId] 下整串输入 [input] 命中的快捷短语候选（按短语表原序）。 */
  std::vector<QuickPhraseEntry> matchForInput(const std::string &schemaId,
                                              const std::string &input);

  /** 当前配置目录下是否存在权威的 `phrases.tsv` 文件。 */
  bool hasAuthoritativePhrasesFile();

  /**
   * 仅检查旧版 `quick_phrase_<schema>.txt` 表中是否包含 [code] -> [text]
   *（用于关闭开关或已由 phrases.tsv 接管时剔除 Rime 内存中残留的旧表候选）。
   */
  bool matchesTable(const std::string &schemaId, const std::string &code,
                    const std::string &text);

  /**
   * 判断在 [schemaId] 下使用编码 [code] 选出的候选 [text] 是否来自快捷短语。
   * 支持 `phrases.tsv` 与 `quick_phrase_<schema>.txt`，支持繁体回查简体及部分选字前缀匹配。
   */
  bool matches(const std::string &schemaId, const std::string &code,
               const std::string &text);

  /** 清空内存缓存（重新部署或测试切换目录时调用）。 */
  void reset();

 private:
  struct TableRow {
    std::string word;
    std::string code;
  };

  struct TableCache {
    std::string path;
    bool exists = false;
    int64_t mtimeTicks = 0;
    uintmax_t fileSize = 0;
    std::unordered_map<std::string, std::set<std::string>> codesByWord;
    std::vector<TableRow> rows;
  };

  struct SchemaIndexCache {
    uint64_t phrasesGen = 0;
    uint64_t lexiconGen = 0;
    std::vector<QuickPhraseEntry> entries;
  };

  struct PhrasesFileCache {
    std::string path;
    bool exists = false;
    int64_t mtimeTicks = 0;
    uintmax_t fileSize = 0;
    uint64_t generation = 0;
    std::vector<QuickPhrase> phrases;
    std::set<std::string> liveContents;
  };

  void reloadTableLocked(TableCache &cache, const std::string &path);
  void reloadPhrasesLocked();
  const std::vector<QuickPhraseEntry> &schemaEntriesLocked(
      const std::string &schemaId);

  std::mutex mutex_;
  std::unordered_map<std::string, TableCache> tablesBySuffix_;
  PhrasesFileCache phrasesCache_;
  std::unordered_map<std::string, SchemaIndexCache> indexBySchema_;
};

}  // namespace zg

#endif  // ZG_CORE_QUICK_PHRASES_H_
