// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// shape.h / shape.cpp 的自测：断言式 main，全部通过退出码 0。
#include <iostream>
#include <string>
#include <vector>

#include "shape.h"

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

zg::Candidate make(const std::string &text, int index) {
  zg::Candidate item;
  item.text = text;
  item.index = index;
  return item;
}

std::vector<std::string> textsOf(const zg::Candidates &items) {
  std::vector<std::string> texts;
  texts.reserve(items.size());
  for (const auto &item : items) {
    texts.push_back(item.text);
  }
  return texts;
}

std::vector<int> indicesOf(const zg::Candidates &items) {
  std::vector<int> indices;
  indices.reserve(items.size());
  for (const auto &item : items) {
    indices.push_back(item.index);
  }
  return indices;
}

void expectTexts(const zg::Candidates &items, const std::vector<std::string> &want, int line) {
  check(textsOf(items) == want, "texts", line);
}

void expectIndices(const zg::Candidates &items, const std::vector<int> &want, int line) {
  check(indicesOf(items) == want, "indices", line);
}

// candidateFitsLength 的表格化用例。
void testFitsTable() {
  struct FitsCase {
    const char *text;
    int expected;
    bool want;
  };
  const FitsCase cases[] = {
      {"", 0, true},
      {"", 3, true},
      {"你好", 2, true},
      {"你好", 1, false},
      {"你好世界", 2, false},
      {"你好世界", 4, true},
      {"hello", 1, true},
      {"hello world", 1, true},
      {"你好abcdef", 1, true},  // 含非汉字，整条算不超长
      {"你好😊", 1, true},
      {"𬬸𬬸", 1, true},  // 扩展区 B 在 UTF-16 里是代理对，不算汉字
      {"龘", 1, true},
      {"龘靐", 1, false},
      {"你好", 0, true},
      {"你好", -2, true},
      {"，", 1, true},
      {"，。", 1, true},
  };
  for (const auto &item : cases) {
    const bool got = zg::candidateFitsLength(item.text, item.expected);
    if (got != item.want) {
      std::cout << "fits case failed: [" << item.text << "] expected=" << item.expected
                << " want=" << item.want << " got=" << got << "\n";
      ++gFailures;
    }
    ++gChecks;
  }
}

// 长度裁剪：MIN_SHAPED 边界、不删候选、index 跟着走。
void testShapeByLength() {
  // 不超长的只有 2 条（< kMinShaped），原样返回
  zg::Candidates few = {make("你好世界", 0), make("你好", 1), make("hello", 2), make("世界和平", 3)};
  const zg::Candidates fewOut = zg::shapeByLength(few, 2);
  expectTexts(fewOut, {"你好世界", "你好", "hello", "世界和平"}, __LINE__);
  expectIndices(fewOut, {0, 1, 2, 3}, __LINE__);
  CHECK(fewOut.size() == few.size());

  // 不超长的满 3 条，切分生效且不删候选
  zg::Candidates many = {make("你好世界", 0), make("你好", 1), make("hello", 2), make("世界和平", 3),
                         make("世界", 4)};
  const zg::Candidates manyOut = zg::shapeByLength(many, 2);
  expectTexts(manyOut, {"你好", "hello", "世界", "你好世界", "世界和平"}, __LINE__);
  expectIndices(manyOut, {1, 2, 4, 0, 3}, __LINE__);
  CHECK(manyOut.size() == many.size());

  // expected <= 0 原样返回
  const zg::Candidates none = zg::shapeByLength(many, 0);
  expectTexts(none, {"你好世界", "你好", "hello", "世界和平", "世界"}, __LINE__);

  // 全部超长：前段 0 条，原样返回
  const zg::Candidates allOver = zg::shapeByLength({make("你好世界", 0), make("世界和平", 1)}, 1);
  expectTexts(allOver, {"你好世界", "世界和平"}, __LINE__);

  // shapedCount 与裁剪口径一致
  CHECK(zg::shapedCount(many, 2) == 3);
  CHECK(zg::shapedCount(many, 0) == 5);
  CHECK(zg::shapedCount(many, 4) == 5);
}

// 表情判定与拆分/挂回。
void testEmoji() {
  CHECK(zg::isEmoji("📖"));
  CHECK(zg::isEmoji("😊"));
  CHECK(zg::isEmoji("㊙️"));   // 带变体选择符
  CHECK(zg::isEmoji("1️⃣"));   // 键帽
  CHECK(zg::isEmoji("©"));
  CHECK(zg::isEmoji("→"));    // 0x2190–0x2BFF 也算表情写法
  CHECK(!zg::isEmoji("龘"));
  CHECK(!zg::isEmoji("你好😊"));
  CHECK(!zg::isEmoji("…"));
  CHECK(!zg::isEmoji(""));

  zg::Candidates raw = {make("书", 0), make("📖", 1), make("📚", 2), make("数", 3), make("术", 4)};
  const zg::EmojiSplit split = zg::splitEmoji(raw);
  expectTexts(split.words, {"书", "数", "术"}, __LINE__);
  expectIndices(split.words, {0, 3, 4}, __LINE__);
  CHECK(split.emojiByWord.size() == 1);
  CHECK(split.emojiByWord.at("书").text == "📖");  // 同一个词只留第一条
  CHECK(split.emojiByWord.at("书").index == 1);    // 保留原始 rime index

  // 表情前面没有词就丢掉
  const zg::EmojiSplit leading = zg::splitEmoji({make("😊", 0), make("你好", 1)});
  expectTexts(leading.words, {"你好"}, __LINE__);
  CHECK(leading.emojiByWord.empty());

  // 整表只有表情
  const zg::EmojiSplit onlyEmoji = zg::splitEmoji({make("😊", 0)});
  CHECK(onlyEmoji.words.empty());
  CHECK(onlyEmoji.emojiByWord.empty());

  // 排完再挂回：挂在它那个词后面，保留原始 rime index 以支持部分选字
  const zg::Candidates attached =
      zg::attachEmoji({make("数", 3), make("术", 4), make("书", 0)}, split.emojiByWord);
  expectTexts(attached, {"数", "术", "书", "📖"}, __LINE__);
  expectIndices(attached, {3, 4, 0, 1}, __LINE__);

  // 词没了就不挂
  const zg::Candidates gone = zg::attachEmoji({make("数", 3), make("术", 4)}, split.emojiByWord);
  expectTexts(gone, {"数", "术"}, __LINE__);

  // 整表只挂一条
  std::map<std::string, zg::Candidate> two = {{"书", make("📖", 10)}, {"数", make("🔢", 20)}};
  const zg::Candidates firstOnly = zg::attachEmoji({make("数", 0), make("书", 1)}, two);
  expectTexts(firstOnly, {"数", "🔢", "书"}, __LINE__);
  expectIndices(firstOnly, {0, 20, 1}, __LINE__);

  // 空表原样返回
  const zg::Candidates empty = zg::attachEmoji({make("书", 0)},
                                               std::map<std::string, zg::Candidate>());
  expectTexts(empty, {"书"}, __LINE__);
}

// 生僻字后置：常用字、用户词、非汉字都留前段，其余稳定挪后面。
void testPartitionRare() {
  const std::set<std::string> common = {"你", "好", "世", "界", "是"};
  const std::set<std::string> users = {"龘靐"};
  zg::Candidates items = {make("你", 0),   make("龘", 1),   make("好", 2),   make("世界", 3),
                          make("龘靐", 4), make("𬬸", 5),   make("hello", 6)};
  const zg::Candidates out = zg::partitionRare(items, common, users);
  expectTexts(out, {"你", "好", "世界", "龘靐", "hello", "龘", "𬬸"}, __LINE__);
  expectIndices(out, {0, 2, 3, 4, 6, 1, 5}, __LINE__);
  CHECK(out.size() == items.size());

  // 常用字表为空：不排序
  const zg::Candidates noCommon = zg::partitionRare(items, {}, users);
  expectTexts(noCommon, {"你", "龘", "好", "世界", "龘靐", "𬬸", "hello"}, __LINE__);

  // 只有一条：原样返回
  const zg::Candidates single = zg::partitionRare({make("龘", 0)}, common, users);
  expectTexts(single, {"龘"}, __LINE__);

  // 没有生僻字：原样返回
  const zg::Candidates clean = zg::partitionRare({make("你好", 0), make("世界", 1)}, common, users);
  expectTexts(clean, {"你好", "世界"}, __LINE__);

  // 用户词按词面精确命中，不当生僻
  const zg::Candidates userFirst = zg::partitionRare({make("龘", 0), make("龘靐", 1)}, common, users);
  expectTexts(userFirst, {"龘靐", "龘"}, __LINE__);
}

// 用户词置顶：按给定顺序，已有的整条搬过来保留 index。
void testPromote() {
  zg::Candidates items = {make("a", 5), make("你好", 7), make("b", 9), make("a", 11)};
  const zg::Candidates out = zg::promote(items, {"你好", "新词"});
  expectTexts(out, {"你好", "新词", "a", "b"}, __LINE__);
  expectIndices(out, {7, -1, 5, 9}, __LINE__);

  // 没有置顶词：原样返回（含重复项）
  const zg::Candidates keep = zg::promote(items, {});
  expectTexts(keep, {"a", "你好", "b", "a"}, __LINE__);

  // 置顶词重复只留一条
  const zg::Candidates dedup = zg::promote({make("a", 1)}, {"a", "a"});
  expectTexts(dedup, {"a"}, __LINE__);
  expectIndices(dedup, {1}, __LINE__);

  // 置顶词都不在候选里
  const zg::Candidates injected = zg::promote({make("a", 1)}, {"甲", "乙"});
  expectTexts(injected, {"甲", "乙", "a"}, __LINE__);
  expectIndices(injected, {-1, -1, 1}, __LINE__);
}

void testRankWithLearnedBoost() {
  // 饱和加分随次数增加但不超过上限
  CHECK(zg::permanentLearnedBoost(1) > 0.0);
  CHECK(zg::permanentLearnedBoost(2) > zg::permanentLearnedBoost(1));
  CHECK(zg::permanentLearnedBoost(20) < zg::kLearnedBoostMax);

  // 用户词（含学习词与导入词库）整体优先于系统词典，可进入第 1 位，多条按累计次数降序
  zg::Candidates items = {make("首选", 0), make("甲", 1), make("乙", 2),
                          make("丙", 3), make("丁", 4)};
  for (int i = 5; i < 40; ++i) {
    items.push_back(make("普通" + std::to_string(i), i));
  }
  items.push_back(make("远词", 40));

  // 仅 1 次非近期偶发选中不劫持系统首位，平滑落到第 2 位；>=2 次真实个人词稳进首位
  const zg::Candidates once = zg::rankWithLearnedBoost(items, {{"远词", 1}});
  CHECK(once.size() == items.size());
  CHECK(once[0].text == "首选" && once[0].index == 0);
  CHECK(once[1].text == "远词" && once[1].index == 40);
  CHECK(once[2].text == "甲" && once[2].index == 1);

  const zg::Candidates multi =
      zg::rankWithLearnedBoost(items, {{"远词", 1}, {"丁", 10}});
  CHECK(multi[0].text == "丁" && multi[0].index == 4);
  CHECK(multi[1].text == "远词" && multi[1].index == 40);
  CHECK(multi[2].text == "首选" && multi[2].index == 0);
  CHECK(multi[3].text == "甲" && multi[3].index == 1);

  // 系统首选本身也在用户词中时按用户次数竞争第 1 位（呜呜 3427 > 无畏 4）
  const zg::Candidates wuw = zg::rankWithLearnedBoost(
      {make("无畏", 0), make("无误", 1), make("呜呜", 6)},
      {{"呜呜", 3427}, {"无畏", 4}});
  expectTexts(wuw, {"呜呜", "无畏", "无误"}, __LINE__);
  expectIndices(wuw, {6, 0, 1}, __LINE__);

  // 引擎原本已在第 1 位的学习词保持第 1 位
  const zg::Candidates keepFirst = zg::rankWithLearnedBoost(
      {make("首选", 0), make("甲", 1), make("乙", 2)}, {{"首选", 5}});
  expectTexts(keepFirst, {"首选", "甲", "乙"}, __LINE__);

  // 重复学习词取最高次数，候选里没有的新学词（如「鱼八股」）即使原候选很长也直接补到第 1 位
  const zg::Candidates missing =
      zg::rankWithLearnedBoost(items, {{"鱼八股", 1}, {"鱼八股", 3}});
  CHECK(missing.size() == items.size() + 1);
  CHECK(missing[0].text == "鱼八股" && missing[0].index == -1);
  CHECK(missing[1].text == "首选" && missing[1].index == 0);
  CHECK(missing[2].text == "甲" && missing[2].index == 1);

  // 30 分钟热槽降级到第 2 位：刚选中的低次数单字（泠 count=3）不得越过历史高频守擂字（玲 count=662）劫持第 1 位，
  // 而是稳居第 2 位，其余按长期累计次数降序排列
  const zg::Candidates recent = zg::rankWithLearnedBoost(
      {make("领", 0), make("灵", 1), make("玲", 2), make("泠", 8)},
      {{"玲", 662, 0}, {"灵", 66, 0}, {"泠", 3, 1000}});
  expectTexts(recent, {"玲", "泠", "灵", "领"}, __LINE__);
  expectIndices(recent, {2, 8, 1, 0}, __LINE__);

  // 接入系统词频权重后的平滑对数几率竞争 + 残缺前缀首位与 OOV 保护（复现并封堵 uih 全部退化路径）
  const auto dictWeight = [](const std::string &w) -> int64_t {
    if (w == "时候") return 74737;
    if (w == "适合") return 41978;
    if (w == "是很") return 5997;
    if (w == "事后") return 5516;
    if (w == "是") return 500000;
    if (w == "因为") return 487000;
    if (w == "引文") return 511;
    if (w == "领") return 16433;
    if (w == "灵") return 10984;
    if (w == "玲") return 1914;
    if (w == "泠") return 113;
    return 0;
  };
  const zg::Candidates uihRaw = {make("时候", 0), make("适合", 1), make("是很", 2),
                                 make("事后", 3), make("是", 4)};

  // RC1: 30 分钟热槽不得在残缺前缀 uih 劫持首位
  {
    zg::LearnedRankOptions opts;
    opts.incompletePrefix = true;
    opts.systemWeightOf = dictWeight;
    const zg::Candidates out = zg::rankWithLearnedBoost(
        uihRaw,
        {{"时候", 1000, 0, 0.0, false}, {"适合", 10, 1000, 0.0, false}},
        opts);
    expectTexts(out, {"时候", "适合", "是很", "事后", "是"}, __LINE__);
  }

  // RC2: 时候未学习(cnt=0) + 适合(cnt=2) + OOV 是会(cnt=2, dict=0)：
  // 时候保住 #1，且低次 OOV「是会」不得抢在常见系统词「是很」「事后」前面（仅排在单字尾「是」前）
  {
    zg::LearnedRankOptions opts;
    opts.incompletePrefix = true;
    opts.systemWeightOf = dictWeight;
    const zg::Candidates out = zg::rankWithLearnedBoost(
        uihRaw,
        {{"适合", 2, 0, 0.0, false}, {"是会", 2, 0, 0.0, false}},
        opts);
    expectTexts(out, {"时候", "适合", "是很", "事后", "是会", "是"}, __LINE__);
  }

  // RC3: 跨重启余温（适合 cnt=99, 1h 前 vs 时候 cnt=3978）不得在残缺前缀翻盘
  {
    zg::LearnedRankOptions opts;
    opts.incompletePrefix = true;
    opts.systemWeightOf = dictWeight;
    const zg::Candidates out = zg::rankWithLearnedBoost(
        uihRaw,
        {{"时候", 3978, 0, 8.289, false}, {"适合", 99, 0, 6.10, false}},
        opts);
    expectTexts(out, {"时候", "适合", "是很", "事后", "是"}, __LINE__);
  }

  // 极端词频差距残缺前缀（ybw: 因为 487k vs 引文 511 cnt=10 热槽）：绝对保住「因为」首位
  {
    zg::LearnedRankOptions opts;
    opts.incompletePrefix = true;
    opts.systemWeightOf = dictWeight;
    const zg::Candidates ybwRaw = {make("因为", 0), make("以为", 1), make("引文", 5)};
    const zg::Candidates out = zg::rankWithLearnedBoost(
        ybwRaw, {{"引文", 10, 1000, 0.0, false}}, opts);
    CHECK(!out.empty() && out[0].text == "因为");
  }

  // 完整编码下接入系统词频：领(16433) vs 单次刚选中的泠(113, cnt=1, recentAt=1000) -> 领稳守 #1，泠进 #2 热槽
  {
    zg::LearnedRankOptions opts;
    opts.incompletePrefix = false;
    opts.systemWeightOf = dictWeight;
    const zg::Candidates lingRaw = {make("领", 0), make("灵", 1), make("玲", 2),
                                    make("泠", 8)};
    const zg::Candidates out = zg::rankWithLearnedBoost(
        lingRaw, {{"泠", 1, 1000, 0.0, true}}, opts);
    expectTexts(out, {"领", "泠", "灵", "玲"}, __LINE__);
  }

  // OOV 快道收紧：count==1 且非近期（recentAt==0）的导入误词（星标钱也）绝不劫持非空系统第 1 位（新标签页）
  {
    zg::LearnedRankOptions opts;
    opts.incompletePrefix = false;
    opts.systemWeightOf = [](const std::string &w) -> int64_t {
      return w == "新标签页" ? 8000 : 0;
    };
    const zg::Candidates raw = {make("新标签页", 0), make("星标", 1)};
    const zg::Candidates guarded = zg::rankWithLearnedBoost(
        raw, {{"星标钱也", 1, 0, 0.693, true}}, opts);
    CHECK(!guarded.empty() && guarded[0].text == "新标签页");

    // 无词典回退路径同样拦截 count==1 非近期 OOV 劫持非空系统第 1 位
    const zg::Candidates guardedNoDict = zg::rankWithLearnedBoost(
        raw, {{"星标钱也", 1, 0, 0.693, true}});
    CHECK(!guardedNoDict.empty() && guardedNoDict[0].text == "新标签页");

    // 完整编码下 count>=2 的确认 OOV 词（是会）仍可领跑 #1
    const zg::Candidates confirmed = zg::rankWithLearnedBoost(
        {make("时会", 0), make("十惠", 1)}, {{"是会", 2, 0, 0.0, true}}, opts);
    CHECK(!confirmed.empty() && confirmed[0].text == "是会");
    CHECK(!zg::canClaimTopSlot(1, 0, 0.7, false, false));
    CHECK(zg::canClaimTopSlot(2, 0, 1.1, false, false));
    CHECK(zg::canClaimTopSlot(1, 1000, 0.7, false, false));
  }

  // promoteToSecondSlot 严格保护第 1 位，把软置顶词提到第 2 位起并去重
  {
    const zg::Candidates base = {make("新标签页", 0), make("星标", 1), make("信标", 2)};
    const zg::Candidates out = zg::promoteToSecondSlot(base, {"星标钱也", "信标"});
    expectTexts(out, {"新标签页", "星标钱也", "信标", "星标"}, __LINE__);
    expectIndices(out, {0, -1, 2, 1}, __LINE__);
  }
}

// 屏蔽过滤：词面或简体形式命中就摘掉。
void testFilterBlocked() {
  const auto toSimplified = [](const std::string &word) {
    return word == "後" ? std::string("后") : word;
  };
  const std::set<std::string> blocked = {"后"};
  zg::Candidates items = {make("後", 1), make("后", 2), make("你好", 3)};
  const zg::Candidates out = zg::filterBlocked(items, blocked, toSimplified);
  expectTexts(out, {"你好"}, __LINE__);
  expectIndices(out, {3}, __LINE__);

  // 名单为空：原样返回
  const zg::Candidates keep = zg::filterBlocked(items, {}, toSimplified);
  expectTexts(keep, {"後", "后", "你好"}, __LINE__);

  // 没给转简函数：只按词面比
  const zg::Candidates raw = zg::filterBlocked(items, blocked, nullptr);
  expectTexts(raw, {"後", "你好"}, __LINE__);
}

// 整条链路上 index 跟着候选走。
void testPipelineKeepsIndex() {
  const std::set<std::string> common = {"你", "好", "世", "界"};
  zg::Candidates raw = {make("你好世界", 0), make("📖", 1), make("你好", 2), make("hello", 3),
                        make("世界", 4)};
  const zg::EmojiSplit split = zg::splitEmoji(raw);
  zg::Candidates out = zg::shapeByLength(split.words, 2);
  out = zg::partitionRare(std::move(out), common, {});
  out = zg::promote(std::move(out), {"世界"});
  out = zg::filterBlocked(std::move(out), {"不存在的词"}, nullptr);
  out = zg::attachEmoji(std::move(out), split.emojiByWord);
  expectTexts(out, {"世界", "你好", "hello", "你好世界", "📖"}, __LINE__);
  expectIndices(out, {4, 2, 3, 0, 1}, __LINE__);
}

void testTrimNative() {
  const std::set<std::string> common = {"你", "好", "吗", "呢", "吧", "啊", "呀", "啦", "哦", "哈",
                                        "嘛", "呵", "哇", "天", "国", "人", "大", "小", "上", "下"};
  zg::Candidates raw;
  const std::vector<std::string> chars = {"好", "吗", "呢", "吧", "啊", "呀", "啦", "哦", "哈", "嘛",
                                          "呵", "哇", "天", "国", "人", "大", "小", "上", "下"};
  for (int i = 0; i < 15; ++i) {
    raw.push_back(make("你" + chars[i], i));
  }
  for (int i = 0; i < 12; ++i) {
    raw.push_back(make(chars[i], 20 + i));
  }
  raw.push_back(make("齯", 40));
  const std::set<std::string> users = {"你" + chars[14]};
  const zg::Candidates out = zg::trimNativeCandidates(raw, 2, users);
  // 完整保留全部 15 条多字词与 13 个单字，不再按上限截断原生词组候选
  CHECK(out.size() == raw.size());

  // 单音节输入不截断单字数量（方便翻页找字）
  zg::Candidates manySingles;
  const std::vector<std::string> yi = {
      "一", "以", "已", "意", "义", "移", "艺", "易", "议", "益", "异", "亿",
      "遗", "疑", "仪", "译", "依", "亦", "医", "宜", "乙", "抑", "翼", "逸",
      "毅", "邑", "役", "疫", "椅", "忆", "蚁", "夷", "怡", "诣", "颐", "弈",
      "屹", "熠", "漪", "揖", "壹", "伊"};
  for (size_t i = 0; i < yi.size(); ++i) {
    manySingles.push_back(make(yi[i], static_cast<int>(i)));
  }
  const zg::Candidates singleOut = zg::trimNativeCandidates(manySingles, 1, {});
  CHECK(singleOut.size() == yi.size());
}

}  // namespace

int main() {
  testFitsTable();
  testShapeByLength();
  testEmoji();
  testPartitionRare();
  testPromote();
  testRankWithLearnedBoost();
  testFilterBlocked();
  testPipelineKeepsIndex();
  testTrimNative();

  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
