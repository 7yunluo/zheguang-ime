// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// user_words 的自测：词库加载、按方案编解码、置顶顺序。断言式 main，全通过退出码 0。
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

#include "paths.h"
#include "pipeline.h"
#include "sentence_guess_scorer.h"
#include "syllable.h"
#include "text.h"
#include "user_words.h"
#include "wordset.h"

namespace {

int gChecks = 0;
int gFailures = 0;

void check(bool ok, const char *expr, int line) {
  ++gChecks;
  if (ok) {
    return;
  }
  ++gFailures;
  std::cout << "FAIL line " << line << ": " << expr << "\n";
}

#define CHECK(expr) check((expr), #expr, __LINE__)

void writeFile(const std::filesystem::path &path, const std::string &text) {
  std::filesystem::create_directories(path.parent_path());
  std::ofstream out(path);
  out << text;
}

std::filesystem::path makeFixture() {
  const std::filesystem::path root =
      std::filesystem::temp_directory_path() / "zg_test_user_words";
  std::filesystem::remove_all(root);
  std::filesystem::create_directories(root / "dicts");
  writeFile(root / "user_words.txt",
            "测试\tce shi\t5\n"
            "呜呜\twu wu\t20\n"
            "无望\twu wang\t2\n"
            "时候\tshi hou\t30\n"
            "适合\tshi he\t4\n"
            "市场\tshi chang\t3\n"
            "策\tce\t8\n"
            "测\tce\t3\n"
            "嫩\tnen\t500\n"
            "恁\tnen\t4\n"
            "能\tneng\t621\n"
            "死\tsi\t52\n"
            "事\tshi\t52\n"
            "能不能\tneng bu neng\t318\n"
            "能干\tneng gan\t12\n");
  writeFile(root / "learned.txt",
            "测试\tce shi\t9\n"
            "我来试是\two lai shi shi\t1\n"
            "看\tkan\t1253\n"
            "是\tshi\t17495\n"
            "次\tci\t1\n");
  // 清单里 source = user 的那份进索引，download 的分类词库不进
  writeFile(root / "dicts.tsv",
            "user-imported\timported\t导入\t本地文件\tuser\t1\t1\t0\n"
            "dl-big\tbig\t下载\t本地文件\tdownload\t1\t1\t0\n");
  writeFile(root / "dicts" / "user-imported.txt",
            "词库\tci ku\t7\n"
            "是我想\tshi wo xiang\t2\n"
            "是看\tshi kan\t2\n"
            "自己把\tzi ji ba\t2\n");
  writeFile(root / "dicts" / "dl-big.txt",
            "大词库\tda ci ku\t9\n");
  return root;
}

zg::Candidates makeRaw() {
  zg::Candidates raw;
  for (const std::string &text : {"测", "侧", "策"}) {
    zg::Candidate item;
    item.text = text;
    item.comment = "ce";
    item.index = static_cast<int>(raw.size());
    raw.push_back(item);
  }
  return raw;
}

void testPriority() {
  zg::UserWords &words = zg::UserWords::instance();
  // 同键取次数大的那条：手动词 5、学习词 9，按 9 算
  const auto ce = words.priorityFor("ce", "zheguang_pinyin");
  CHECK(ce == (std::vector<std::string>{"策", "测"}));
  // 没命中
  CHECK(words.priorityFor("zzzz", "zheguang_pinyin").empty());
  // 空输入
  CHECK(words.priorityFor("", "zheguang_pinyin").empty());
  // 分隔符不影响命中
  CHECK(words.priorityFor("ce'shi", "zheguang_pinyin") ==
        (std::vector<std::string>{"测试"}));
  // 末音节单声母：全拼下按次数置顶
  CHECK(words.priorityFor("wu'w", "zheguang_pinyin") ==
        (std::vector<std::string>{"呜呜", "无望"}));
  CHECK(words.priorityFor("shih", "zheguang_pinyin") ==
        (std::vector<std::string>{"时候", "适合"}));
  CHECK(words.priorityFor("shich", "zheguang_pinyin") ==
        (std::vector<std::string>{"市场"}));
  // 导入的那份词库也参与置顶
  CHECK(words.priorityFor("ciku", "zheguang_pinyin") ==
        (std::vector<std::string>{"词库"}));
  // 下载的分类词库不参与置顶
  CHECK(words.priorityFor("daciku", "zheguang_pinyin").empty());
}

void testDoublePinyin() {
  zg::UserWords &words = zg::UserWords::instance();
  const std::string ce = zg::encodeDoublePinyin("ce", "zheguang_flypy");
  const std::string shi = zg::encodeDoublePinyin("shi", "zheguang_flypy");
  CHECK(!ce.empty());
  CHECK(!shi.empty());
  // 双拼按方案编的码命中
  CHECK(words.priorityFor(ce + shi, "zheguang_flypy") ==
        (std::vector<std::string>{"测试"}));
  // 双拼末音节单声母命中（wu'w -> 呜呜，ui'h -> 时候 > 适合）
  CHECK(words.priorityFor("wu'w", "zheguang_flypy") ==
        (std::vector<std::string>{"呜呜", "无望"}));
  CHECK(words.priorityFor("ui'h", "zheguang_flypy") ==
        (std::vector<std::string>{"时候", "适合"}));
  // 全拼码在双拼方案下不该命中
  CHECK(words.priorityFor("ceshi", "zheguang_flypy").empty());
}

void testPromoteInAssemble() {
  zg::AssembleOptions options;
  options.correction = false;
  options.rareChars = false;
  options.mixed = false;
  options.priorityWords = {"策", "新词"};
  const zg::Candidates out = zg::assemble(
      makeRaw(), "ce", options,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!out.empty());
  CHECK(out.front().text == "策");
  // 原候选里同名的「策」不再出现第二次
  int shown = 0;
  for (const auto &item : out) {
    if (item.text == "策") {
      ++shown;
    }
  }
  CHECK(shown == 1);
  // 字数多于输入音节数的用户词不置顶
  bool injected = false;
  for (const auto &item : out) {
    if (item.text == "新词") {
      injected = true;
    }
  }
  CHECK(!injected);

  // 长度对得上的用户词可以整条注入（引擎候选里没有也置顶）
  zg::AssembleOptions two;
  two.correction = false;
  two.rareChars = false;
  two.mixed = false;
  two.priorityWords = {"测试"};
  const zg::Candidates pair = zg::assemble(
      makeRaw(), "ce shi", two,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!pair.empty() && pair.front().text == "测试");
  CHECK(pair.size() > 1 && pair[1].text == "测");
}

void testAppendedCode() {
  // 已选的字留在 preedit 里，查用户词要按剩下的那段
  CHECK(zg::appendedCode("你hc", "nihc") == "hc");
  CHECK(zg::appendedCode("你hao", "nihao") == "hao");
  // 已选的是 emoji（含键帽表情）时同样只提取剩余未选编码
  CHECK(zg::appendedCode("📖zd na", "uuzdna") == "zd na");
  CHECK(zg::appendedCode("📖zai na", "shuzaina") == "zai na");
  CHECK(zg::appendedCode("1️⃣zd na", "yizdna") == "zd na");
  CHECK(zg::appendedCode("书📖na", "uuzdna") == "na");
  CHECK(zg::hasSelectedPreedit("📖zd na"));
  CHECK(zg::hasSelectedPreedit("1️⃣zd na"));
  CHECK(!zg::hasSelectedPreedit("uu zd na"));
  CHECK(zg::selectedPreeditPrefix("📖zd na") == "📖");
  CHECK(zg::selectedPreeditPrefix("1️⃣zd na") == "1️⃣");
  CHECK(zg::selectedPreeditPrefix("uu zd na").empty());
  // 没选过字时就是整串输入
  CHECK(zg::appendedCode("nihao", "nihao") == "nihao");
  CHECK(zg::appendedCode("", "nihao") == "nihao");
  // 整串都选完了
  CHECK(zg::appendedCode("你好", "nihao").empty());
  CHECK(zg::appendedCode("📖", "uu").empty());
}

void testFuzzyPriority() {
  zg::UserWords &words = zg::UserWords::instance();
  // 没开模糊音时小鹤 nf 只命中精确编码
  CHECK(words.priorityFor("nf", "zheguang_flypy") ==
        (std::vector<std::string>{"嫩", "恁"}));
  // 开启 eng_en 后把近音编码 ng 下的「能」(621) 并入排序，排到「嫩」(500) 前面
  CHECK(words.priorityFor("nf", "zheguang_flypy", {"eng_en"}) ==
        (std::vector<std::string>{"能", "嫩", "恁"}));
  CHECK(words.priorityFor("nfbunf", "zheguang_flypy", {"eng_en"}) ==
        (std::vector<std::string>{"能不能"}));
  CHECK(words.priorityFor("nfg", "zheguang_flypy", {"eng_en"}) ==
        (std::vector<std::string>{"能干"}));

  // 全拼下同理，且次数完全相同时精确读音「死」排在近音「事」前面（自动学习单字「是」也带入个人排序但 manual=false）
  CHECK(words.priorityFor("nen", "zheguang_pinyin", {"eng_en"}) ==
        (std::vector<std::string>{"能", "嫩", "恁"}));
  const auto siEntries = words.priorityEntriesFor("si", "zheguang_pinyin", {"sh_s"});
  CHECK(siEntries.size() == 3);
  CHECK(siEntries[0].word == "死" && siEntries[0].manual);
  CHECK(siEntries[1].word == "事" && siEntries[1].manual);
  CHECK(siEntries[2].word == "是" && !siEntries[2].manual);
}

void testRecentLearning() {
  zg::UserWords &words = zg::UserWords::instance();
  // 导入词库（dicts/user-imported.txt）里的高频历史单字走软前移（manual=false），不强置顶压死刚学到的字
  const auto imported = words.priorityEntriesFor("ciku", "zheguang_pinyin");
  CHECK(imported.size() == 1 && imported[0].word == "词库" && !imported[0].manual);

  // 显式手动词（user_words.txt）保持按永久累计次数排序
  words.upsert("甲", "jia", 4);
  words.upsert("乙", "jia", 6);
  CHECK(words.priorityFor("jia", "zheguang_pinyin") ==
        (std::vector<std::string>{"乙", "甲"}));
  CHECK(words.learn("甲", "jia", "zheguang_pinyin", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  // 手动词不叠加近期抢位：甲(manual=true) 变成 5 次，仍排在 6 次的乙后面
  CHECK(words.priorityFor("jia", "zheguang_pinyin") ==
        (std::vector<std::string>{"乙", "甲"}));
  CHECK(words.learn("甲", "jia", "zheguang_pinyin", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  CHECK(words.learn("甲", "jia", "zheguang_pinyin", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  CHECK(words.priorityFor("jia", "zheguang_pinyin") ==
        (std::vector<std::string>{"甲", "乙"}));

  // 自动学习/导入单字：同音已有高频守擂字（玲 662）时，刚主动选中的「泠」走第 2 位热槽，绝不抢走第 1 位
  words.upsert("玲", "ling", 662, false, false);
  words.upsert("灵", "ling", 66, false, false);
  words.upsert("领", "ling", 26, false, false);
  words.upsert("泠", "ling", 1, false, false);
  CHECK(words.learnPinyin("泠", "ling", /*wasFirstSlot=*/false, /*persist=*/false));
  const auto lingEntries = words.priorityEntriesFor("ling", "zheguang_pinyin");
  CHECK(lingEntries.size() >= 4);
  CHECK(lingEntries[0].word == "玲" && lingEntries[0].count == 662);
  CHECK(lingEntries[1].word == "泠" && !lingEntries[1].manual &&
        lingEntries[1].recentAt > 0 && lingEntries[1].exactMatch);

  // 对数词频 + 7 天半衰期受限余温（kWarmBoostMax=1.5）：
  // 1) 刚学冷门字退下第 2 位热槽后 1~7 天内仍高于低频旧词（count=4），90 天外回落；
  // 2) 40 倍次数差距（99 vs 3978）跨重启永不翻盘
  const int64_t nowSec = 1800000000LL;
  const double lingTop = zg::UserWords::personalScoreOf(662, 0, nowSec);
  const double lingMid = zg::UserWords::personalScoreOf(26, 0, nowSec);
  const double lingLow = zg::UserWords::personalScoreOf(4, 0, nowSec);
  const double warmDay1 = zg::UserWords::personalScoreOf(3, nowSec - 86400LL, nowSec);
  const double warmDay7 = zg::UserWords::personalScoreOf(3, nowSec - 7LL * 86400LL, nowSec);
  const double coldDay100 = zg::UserWords::personalScoreOf(3, nowSec - 100LL * 86400LL, nowSec);
  CHECK(warmDay1 < lingTop && warmDay1 < lingMid && warmDay1 > lingLow);
  CHECK(warmDay7 > lingLow);
  CHECK(coldDay100 < lingLow);
  const double warm99 = zg::UserWords::personalScoreOf(99, nowSec - 3600LL, nowSec);
  const double old3978 = zg::UserWords::personalScoreOf(3978, 0, nowSec);
  CHECK(warm99 < old3978);

  // 残缺前缀竞争检测（hasCompetingEntry）：当「适合(shi he)」存在时，
  // 首槽确认「时候(shi hou)」命中共享前缀桶 uih / shih，开始记录真实计数避免不对称学习
  words.remove("时候", false);
  words.remove("适合", false);
  CHECK(!words.learnPinyin("时候", "shi hou", /*wasFirstSlot=*/true, /*persist=*/false));
  CHECK(words.learnPinyin("适合", "shi he", /*wasFirstSlot=*/false, /*persist=*/false));
  // 先建小鹤双拼索引，再验证 uih 前缀桶触发首槽防御学习，且 uih 查桶标记 exactMatch=false、不热槽抢首位
  const auto uihBefore = words.priorityEntriesFor("uih", "zheguang_flypy");
  CHECK(uihBefore.size() == 1 && uihBefore[0].word == "适合" && !uihBefore[0].exactMatch);
  CHECK(words.learnPinyin("时候", "shi hou", /*wasFirstSlot=*/true, /*persist=*/false));
  CHECK(words.contains("时候"));
  words.upsert("时候", "shi hou", 1000, false, false);
  words.upsert("适合", "shi he", 10, false, false);
  CHECK(words.learnPinyin("适合", "shi he", /*wasFirstSlot=*/false, /*persist=*/false));
  const auto uihAfter = words.priorityEntriesFor("uih", "zheguang_flypy");
  CHECK(uihAfter.size() >= 2 && uihAfter[0].word == "时候" && !uihAfter[0].exactMatch &&
        uihAfter[1].word == "适合" && !uihAfter[1].exactMatch);
  const auto uiheExact = words.priorityEntriesFor("uihe", "zheguang_flypy");
  CHECK(uiheExact.size() == 1 && uiheExact[0].word == "适合" && uiheExact[0].exactMatch);
  // 恢复原有夹具中的「时候」「适合」
  words.remove("时候", false);
  words.remove("适合", false);
  words.upsert("时候", "shi hou", 30, false, true);
  words.upsert("适合", "shi he", 4, false, true);

  // 部分选字用候选拼音学习：两字词按「ni hao」写入
  CHECK(words.learnPinyin("拟好", "ni hao", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  const auto nihaoEntries = words.priorityEntriesFor("nihao", "zheguang_pinyin");
  CHECK(nihaoEntries.size() == 1 && nihaoEntries[0].word == "拟好" &&
        !nihaoEntries[0].manual && nihaoEntries[0].count == 1 &&
        nihaoEntries[0].recentAt > 0);
}

void testSentenceComposition() {
  zg::WordSet::instance().load(std::string(ZG_ASSETS_DIR) +
                               "/zheguang_pinyin_26.dict.yaml");
  CHECK(zg::WordSet::instance().loaded());

  zg::UserWords &words = zg::UserWords::instance();
  // 1. 实时学会非首选单字「喵」（小鹤双拼 mn -> miao）后，参与「不是喵」整句解码
  CHECK(words.learn("喵", "mn", "zheguang_flypy", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  zg::Candidates buuiRaw = {
      {"不是秒", "bu shi miao", 0, false},
      {"不是妙", "bu shi miao", 1, false},
      {"不是", "bu shi", 2, false},
      {"不", "bu", 3, false},
  };
  zg::AssembleOptions flypyOpts;
  flypyOpts.doublePinyin = true;
  flypyOpts.schema = "zheguang_flypy";
  flypyOpts.correction = false;
  flypyOpts.mixed = false;
  const zg::Candidates buuiOut = zg::assemble(
      buuiRaw, "buuimn", flypyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!buuiOut.empty() && buuiOut.front().text == "不是喵");

  // 全拼 bushimiao 同样首条出「不是喵」
  zg::AssembleOptions pyOpts;
  pyOpts.doublePinyin = false;
  pyOpts.schema = "zheguang_pinyin";
  pyOpts.correction = false;
  pyOpts.mixed = false;
  const zg::Candidates bushiOut = zg::assemble(
      buuiRaw, "bushimiao", pyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!bushiOut.empty() && bushiOut.front().text == "不是喵");

  // 2. 系统词典已有等长现成词（「疫苗」「一秒」）时，不拿「一喵」盖掉常用词
  zg::Candidates yimiaoRaw = {
      {"疫苗", "yi miao", 0, false},
      {"一秒", "yi miao", 1, false},
      {"一", "yi", 2, false},
  };
  const zg::Candidates yimiaoOut = zg::assemble(
      yimiaoRaw, "yimiao", pyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!yimiaoOut.empty() && yimiaoOut.front().text == "疫苗");

  // 句尾字已绑定在系统双字词「吃饭」内时，不拆成单字替换
  words.upsert("烦", "fan", 47);
  zg::Candidates chifanRaw = {
      {"我们去吃饭", "wo men qu chi fan", 0, false},
      {"我们", "wo men", 1, false},
  };
  const zg::Candidates chifanOut = zg::assemble(
      chifanRaw, "womenquchifan", pyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!chifanOut.empty() && chifanOut.front().text == "我们去吃饭");

  // 3. 「不对(204) > 部队(2)」+「喵(134) > 秒(71) > 妙(6)」：budvmn 首条应为「不对喵」而非「部队喵」
  words.upsert("不对", "bu dui", 204);
  words.upsert("部队", "bu dui", 2);
  words.upsert("喵", "miao", 134);
  words.upsert("秒", "miao", 71);
  words.upsert("妙", "miao", 6);
  zg::Candidates budvmnRaw = {
      {"部队喵", "bu dui miao", 0, false},
      {"部队妙", "bu dui miao", 1, false},
      {"不对秒", "bu dui miao", 2, false},
      {"不对", "bu dui", 3, false},
      {"部队", "bu dui", 4, false},
  };
  const zg::Candidates budvmnOut = zg::assemble(
      budvmnRaw, "budvmn", flypyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(budvmnOut.size() >= 2);
  CHECK(budvmnOut[0].text == "不对喵");

  // 4. 多字用户词参与长句组合（「我不认识李织烟」），且备选整句保留
  words.upsert("李织烟", "li zhi yan", 5);
  zg::Candidates longRaw = {
      {"我不认识李之眼", "wo bu ren shi li zhi yan", 0, false},
      {"我", "wo", 1, false},
  };
  const zg::Candidates longOut = zg::assemble(
      longRaw, "woburenshilizhiyan", pyOpts,
      [](const std::string &code) -> zg::Candidates {
        if (code == "woburenshi") {
          return {{"我不认识", "wo bu ren shi", -1, false}};
        }
        return {};
      });
  CHECK(longOut.size() >= 2);
  CHECK(longOut[0].text == "我不认识李织烟");
  CHECK(longOut[1].text == "我不认识李之眼");

  // 删掉「喵」之后整句回落
  words.remove("喵");
  const zg::Candidates afterRemove = zg::assemble(
      buuiRaw, "buuimn", flypyOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(!afterRemove.empty() && afterRemove.front().text == "不是秒");
}

void testHybridPromotionRules() {
  zg::UserWords &words = zg::UserWords::instance();
  CHECK(zg::WordSet::instance().loaded());

  // 1. 单字不锁首：自动学习非首选单字「喵」优先于未学过的系统单字「秒」上首位；
  // 且同码存在竞争学习单字时，确认系统原首选「秒」也同步累加计数以防倒挂死锁
  CHECK(!words.learn("秒", "miao", "zheguang_pinyin", /*wasFirstSlot=*/true,
                     /*persist=*/false));
  CHECK(words.learn("喵", "miao", "zheguang_pinyin", /*wasFirstSlot=*/false,
                    /*persist=*/false));
  const auto miaoEntries = words.priorityEntriesFor("miao", "zheguang_pinyin");
  CHECK(miaoEntries.size() == 1 && miaoEntries[0].word == "喵" &&
        !miaoEntries[0].manual && miaoEntries[0].count == 2);
  CHECK(words.pinyinFor("喵", "miao", "zheguang_pinyin") == "miao");
  {
    zg::AssembleOptions charOpts;
    charOpts.schema = "zheguang_pinyin";
    charOpts.correction = false;
    charOpts.learnedCandidates = {{miaoEntries[0].word, miaoEntries[0].count}};
    const zg::Candidates miaoRaw = {{"秒", "miao", 0}, {"妙", "miao", 1}, {"庙", "miao", 2},
                                    {"描", "miao", 3}, {"瞄", "miao", 4}, {"喵", "miao", 5}};
    const auto miaoOut = zg::assemble(miaoRaw, "miao", charOpts, {});
    CHECK(miaoOut.size() == 6 && miaoOut[0].text == "喵" && miaoOut[1].text == "秒");
  }
  CHECK(words.learn("秒", "miao", "zheguang_pinyin", /*wasFirstSlot=*/true,
                    /*persist=*/false));
  words.remove("秒", false);
  words.remove("喵", false);

  // 2. 词典外自造新词（如「晢珖」「鱼八股」）：首次学习即进入个人排序并优先于系统候选居首
  CHECK(!zg::WordSet::instance().contains("晢珖"));
  CHECK(words.learnPinyin("晢珖", "zhe guang", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  const auto zheguangEntries =
      words.priorityEntriesFor("zheguang", "zheguang_pinyin");
  CHECK(zheguangEntries.size() == 1 && zheguangEntries[0].word == "晢珖" &&
        !zheguangEntries[0].manual && zheguangEntries[0].count == 1);
  CHECK(words.pinyinFor("晢珖", "zheguang", "zheguang_pinyin") == "zhe guang");
  {
    zg::AssembleOptions oovOpts;
    oovOpts.schema = "zheguang_pinyin";
    oovOpts.correction = false;
    oovOpts.learnedCandidates = {{zheguangEntries[0].word,
                                  zheguangEntries[0].count,
                                  zheguangEntries[0].recentAt,
                                  zheguangEntries[0].personalScore,
                                  zheguangEntries[0].exactMatch}};
    zg::Candidates longRaw = {{"折光", "zhe guang", 0}, {"遮光", "zhe guang", 1}};
    for (int i = 2; i < 40; ++i) {
      longRaw.push_back({"这", "zhe", i});
    }
    const auto oovOut = zg::assemble(longRaw, "zheguang", oovOpts, {});
    CHECK(oovOut.size() >= 2 && oovOut[0].text == "晢珖" && oovOut[1].text == "折光");
  }
  words.remove("晢珖", false);

  // 3. 系统已有词（如「时常」）：默认首槽上屏无竞争时不污染词库；
  // 主动选 1 次即以永久次数进入个人软排序（不再有 30 分钟衰减或 3 次门槛），但 manual 为 false
  CHECK(zg::WordSet::instance().contains("时常"));
  CHECK(!words.learnPinyin("天气", "tian qi", /*wasFirstSlot=*/true,
                           /*persist=*/false));
  CHECK(words.learnPinyin("时常", "shi chang", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  // 按永久累计次数排序：市场(3, manual=true) > 时常(1, manual=false)
  const auto firstPick = words.priorityEntriesFor("shichang", "zheguang_pinyin");
  CHECK(firstPick.size() == 2);
  CHECK(firstPick[0].word == "市场" && firstPick[0].manual);
  CHECK(firstPick[1].word == "时常" && !firstPick[1].manual &&
        firstPick[1].count == 1);
  // 再次主动选「时常」：count=2，无近期临时加分，仍排在 count=3 的「市场」后面
  CHECK(words.learnPinyin("时常", "shi chang", /*wasFirstSlot=*/false,
                          /*persist=*/false));
  CHECK(words.priorityFor("shichang", "zheguang_pinyin") ==
        (std::vector<std::string>{"市场", "时常"}));
  // 末音节前缀编码同样保留自动学习多字词的永久软排序（只影响第 2 位及之后）
  CHECK(words.priorityFor("shich", "zheguang_pinyin") ==
        (std::vector<std::string>{"市场", "时常"}));

  // 在 assemble 中：学习词优先于系统首选，同词多条时取最高次数
  zg::AssembleOptions opts;
  opts.schema = "zheguang_pinyin";
  opts.correction = false;
  opts.learnedCandidates = {{"时常", 1}, {"时常", 10}};
  const zg::Candidates raw = {{"首选", "shi chang", 0}, {"甲", "shi chang", 1},
                              {"乙", "shi chang", 2}, {"时常", "shi chang", 3}};
  const auto softOut = zg::assemble(raw, "shichang", opts, {});
  CHECK(softOut.size() == 4 && softOut[0].text == "时常" &&
        softOut[1].text == "首选");
  // 平滑效用防 1 次误点劫持首位：已有候选仅被 1 次轻触（count=1, recentAt=0）时退居第 2 位，不抢走系统首选
  {
    zg::AssembleOptions oneClickOpts;
    oneClickOpts.schema = "zheguang_pinyin";
    oneClickOpts.correction = false;
    oneClickOpts.learnedCandidates = {{"时常", 1, 0, 0.0}};
    const auto guarded = zg::assemble(raw, "shichang", oneClickOpts, {});
    CHECK(guarded.size() == 4 && guarded[0].text == "首选" &&
          guarded[1].text == "时常");
  }
  words.remove("时常", false);
}

void testSentenceBoundaries() {
  zg::UserWords &words = zg::UserWords::instance();
  CHECK(words.priorityFor("uikj", "zheguang_flypy") ==
        std::vector<std::string>{"是看"});
  // 单独查片段时，词义可能完全不同。整句已覆盖时不要重新解码左右文。
  int probes = 0;
  const auto probe = [&probes](const std::string &) -> zg::Candidates {
    ++probes;
    return {{"我向来是", ""}};
  };
  const auto checkSentence = [&](const std::string &code, const std::string &text,
                                 const std::string &reading) {
    zg::AssembleOptions opts;
    opts.doublePinyin = true;
    opts.schema = "zheguang_flypy";
    opts.correction = false;
    const auto out = zg::assemble({{text, reading, 7}}, code, opts, probe);
    CHECK(out.size() == 1 && out[0].text == text && out[0].index == 7);
  };
  checkSentence("qiuiwoxlmktmiuquwj", "其实我想明天出去玩",
                "qi shi wo xiang ming tian chu qu wan");
  checkSentence("wolduiuikj", "我来试试看", "wo lai shi shi kan");
  checkSentence("woxllduiuikj", "我想来试试看", "wo xiang lai shi shi kan");
  checkSentence("vuychduikjzijiba", "主要还是看自己吧", "zhu yao hai shi kan zi ji ba");
  // 局部词即使已达到学习门槛，也不能从「试试看」中间切开。
  words.upsert("是看", "shi kan", 100, false, false);
  checkSentence("nixmuiuikj", "你先试试看", "ni xian shi shi kan");
  CHECK(words.sentenceWordsFor("wolaishishikan", "zheguang_pinyin", {},
                              {{"我来试试看", "wo lai shi shi kan", 0}}, probe).empty());
  CHECK(probes == 0);

  zg::AssembleOptions opts;
  opts.doublePinyin = true;
  opts.schema = "zheguang_flypy";
  opts.priorityWords = words.priorityFor("wolduiui", opts.schema);
  const zg::Candidates raw = {{"我来试是", "", 0}, {"我来试试", "wo lai shi shi", 1}};
  const auto repaired = zg::assemble(raw, "wolduiui", opts, probe);
  CHECK(repaired.size() == 2 && repaired[0].index == 1 && repaired[1].index == 0);
  words.upsert("我来试是", "wo lai shi shi", 1, false, true);
  CHECK(zg::assemble(raw, "wolduiui", opts, probe).front().text == "我来试是");
}

void testSentenceCorrection() {
  CHECK(zg::CharReadings::instance().loadFromDictBuffer(zg::readTextFile(
      std::string(ZG_ASSETS_DIR) + "/zheguang_pinyin_26.dict.yaml")));
  zg::UserWords::instance().upsert("收到", "shou dao", 12, false, false);
  const auto alternatives = zg::assemble({{"受到谢谢", "shou dao xie xie", 4}},
                                         "shoudaoxiexie", {}, {});
  CHECK(alternatives.size() == 2 && alternatives[0].index == 4 &&
        alternatives[1].text == "收到谢谢" && alternatives[1].index == -1);
  const zg::Candidates raw = {
      {"其实我想明廷出去玩", "qi shi wo xiang ming ting chu qu wan", 5},
  };
  zg::AssembleOptions opts;
  opts.schema = "zheguang_flypy";
  opts.doublePinyin = true;
  const auto assemble = [&] {
    return zg::assemble(raw, "qiuiwoxlmktkiuquwj", opts, {});
  };
  const auto out = assemble();
  CHECK(out.size() >= 2 && out.front().text == "其实我想明天出去玩");
  CHECK(out.front().corrected && out.front().index == -1);
  CHECK(out.front().comment == "qi shi wo xiang ming tian chu qu wan");
  CHECK(out.size() >= 2 && out[1].text == raw[0].text && out[1].index == 5);
  opts.correction = false;
  CHECK(assemble().front().text == raw[0].text);
  opts.correction = true;
  opts.neighbor = false;
  CHECK(assemble().front().text == raw[0].text);
  opts.neighbor = true;
  opts.correctionStrength = "never";
  CHECK(assemble().front().text == raw[0].text);
  opts.correctionStrength = "careful";
  opts.priorityWords = {raw.front().text};
  CHECK(assemble().front().text == raw[0].text);
  opts.priorityWords.clear();
  const auto history = zg::assemble(
      {{"明廷的历史", "ming ting de li shi", 0}}, "mktkdeliui", opts, {});
  CHECK(history.front().text == "明廷的历史");
  zg::UserWords::instance().upsert("明廷", "ming ting", 1);
  CHECK(assemble().front().text == raw[0].text);
}

void testRemovePersisted(const std::filesystem::path &root) {
  zg::UserWords &words = zg::UserWords::instance();
  // 持久化余温测试：落盘「泠」后模拟重启（reset + load），无内存热窗口时凭借受限 7 天余温
  // 高于低频历史字「凌(6)」，但不再越过高频历史字「玲(662) / 灵(66) / 领(26)」
  words.upsert("玲", "ling", 662, true, false);
  words.upsert("灵", "ling", 66, true, false);
  words.upsert("领", "ling", 26, true, false);
  words.upsert("凌", "ling", 6, true, false);
  CHECK(words.learnPinyin("泠", "ling", /*wasFirstSlot=*/false, /*persist=*/true));
  words.reset();
  words.load(zg::pathToUtf8(root));
  const auto afterRestart = words.priorityEntriesFor("ling", "zheguang_pinyin");
  CHECK(afterRestart.size() >= 5);
  CHECK(afterRestart[0].word == "玲");
  CHECK(afterRestart[1].word == "灵");
  CHECK(afterRestart[2].word == "领");
  CHECK(afterRestart[3].word == "泠" && afterRestart[3].recentAt == 0 &&
        afterRestart[3].personalScore > afterRestart[4].personalScore);
  CHECK(afterRestart[4].word == "凌");

  CHECK(words.contains("测试"));
  CHECK(words.contains("词库"));
  words.remove("测试", true);
  CHECK(!words.contains("测试"));
  words.reset();
  words.load(zg::pathToUtf8(root));
  CHECK(!words.contains("测试"));
  CHECK(words.contains("词库"));
}

void testLongFuzzyAndPerReadingHotSlot(const std::filesystem::path &root) {
  zg::WordSet::instance().load(
      std::string(ZG_TEST_DIR) +
      "/../../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml");
  zg::UserWords &words = zg::UserWords::instance();
  words.reset();
  words.load(zg::pathToUtf8(root));

  // 1) kMaxFuzzySyllables >= 6：4 音节双拼模糊音 xkbnqmye (ing_in) 命中 新标签页 (xin biao qian ye)
  words.upsert("新标签页", "xin biao qian ye", 5, /*persist=*/false,
               /*manual=*/false);
  const auto fuzzy4 = words.priorityEntriesFor("xkbnqmye", "zheguang_flypy",
                                               {"ing_in"});
  CHECK(!fuzzy4.empty() && fuzzy4.front().word == "新标签页");

  // 2) 30 分钟热槽按「词\t拼音」隔离：刚打 na -> 哪 不得污染 ne -> 哪 的热槽与跨重启余温
  words.upsert("呢", "ne", 50, /*persist=*/true, /*manual=*/false);
  words.upsert("哪", "ne", 2, /*persist=*/true, /*manual=*/false);
  CHECK(words.learnPinyin("哪", "na", /*wasFirstSlot=*/false, /*persist=*/true));
  const auto neNow = words.priorityEntriesFor("ne", "zheguang_flypy");
  CHECK(neNow.size() >= 2 && neNow[0].word == "呢");
  bool naInNeHasRecent = false;
  double naInNeScore = 0.0;
  for (const auto &e : neNow) {
    if (e.word == "哪") {
      naInNeHasRecent = (e.recentAt > 0);
      naInNeScore = e.personalScore;
    }
  }
  CHECK(!naInNeHasRecent);
  // 罕见多音字读法 哪@ne 不得继承 哪@na 写入 learned_recent.tsv 的跨重启余温（应仅等于 ln(1+2)）
  CHECK(naInNeScore < 1.2);
}

void testPrepareIndexReloadsImmediately(const std::filesystem::path &root) {
  zg::UserWords &words = zg::UserWords::instance();
  words.reset();
  words.load(zg::pathToUtf8(root));
  words.prepareIndex("zheguang_pinyin");
  CHECK(!words.contains("预热词"));

  // 立即追加 learned.txt（间隔远小于 1.5s），prepareIndex 必须强制检测到磁盘变化并刷新索引
  {
    std::ofstream out(root / "learned.txt", std::ios::binary | std::ios::app);
    out << "预热词\tyu re ci\t7\n";
  }
  words.prepareIndex("zheguang_pinyin");
  CHECK(words.contains("预热词"));
  CHECK(words.priorityFor("yureci", "zheguang_pinyin") ==
        (std::vector<std::string>{"预热词"}));
}

}  // namespace

int main() {
  const std::filesystem::path root = makeFixture();
  zg::UserWords::instance().reset();
  zg::UserWords::instance().load(zg::pathToUtf8(root));

  testPriority();
  testDoublePinyin();
  // 换了方案要按新方案重建索引
  testPriority();
  testPromoteInAssemble();
  testAppendedCode();
  testFuzzyPriority();
  testRecentLearning();
  testSentenceComposition();
  // 重新加载，隔离前一用例手动写入的「秒」「妙」等同音竞争项。
  zg::UserWords::instance().reset();
  zg::UserWords::instance().load(zg::pathToUtf8(root));
  testSentenceBoundaries();
  testHybridPromotionRules();
  testSentenceCorrection();
  testRemovePersisted(root);
  testLongFuzzyAndPerReadingHotSlot(root);
  testPrepareIndexReloadsImmediately(root);

  std::filesystem::remove_all(root);
  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
