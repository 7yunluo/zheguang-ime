// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 中英混输：摆位规则、混输表的生成与双拼编码。
#include <cstdio>
#include <filesystem>
#include <string>
#include <vector>

#include "mixed.h"
#include "mixed_table.h"
#include "paths.h"
#include "syllable.h"
#include "text.h"
#include "types.h"

namespace {

int checks = 0;
int failures = 0;

void expectEqual(const std::string &actual, const std::string &expected,
                 const std::string &what) {
  ++checks;
  if (actual != expected) {
    ++failures;
    std::printf("FAIL %s：期望 [%s] 实得 [%s]\n", what.c_str(), expected.c_str(),
                actual.c_str());
  }
}

void expectTrue(bool value, const std::string &what) {
  ++checks;
  if (!value) {
    ++failures;
    std::printf("FAIL %s\n", what.c_str());
  }
}

/** 候选表拼成 `a,b,c` 方便比较。 */
std::string join(const zg::Candidates &items) {
  std::string out;
  for (const auto &item : items) {
    if (!out.empty()) {
      out += ",";
    }
    out += item.text;
  }
  return out;
}

zg::Candidates candidates(const std::vector<std::string> &texts) {
  zg::Candidates items;
  for (const auto &text : texts) {
    zg::Candidate item;
    item.text = text;
    items.push_back(item);
  }
  return items;
}

zg::MixedOptions options(bool enabled, bool pinyinValid) {
  zg::MixedOptions result;
  result.enabled = enabled;
  result.pinyinValid = pinyinValid;
  return result;
}

/** 读一行里以某段开头的行（诊断用）。 */
bool hasLine(const std::string &content, const std::string &line) {
  const std::string target = line + "\n";
  size_t at = 0;
  while (true) {
    const size_t found = content.find(target, at);
    if (found == std::string::npos) {
      return false;
    }
    if (found == 0 || content[found - 1] == '\n') {
      return true;
    }
    at = found + 1;
  }
}

void testSplit() {
  expectTrue(zg::isLatinText("hello"), "英文词算拉丁候选");
  expectTrue(zg::isLatinText("看go"), "含字母的混词也算拉丁候选");
  expectTrue(!zg::isLatinText("你好"), "纯中文不算拉丁候选");
  expectEqual(zg::englishCode("Hello!"), "hello", "英文编码只留小写字母");

  zg::Candidates chinese;
  zg::Candidates latin;
  zg::splitLatinCandidates(candidates({"你好", "hello", "看go", "拟好"}), &chinese,
                           &latin);
  expectEqual(join(chinese), "你好,拟好", "中文候选保持原序");
  expectEqual(join(latin), "hello,看go", "拉丁候选按引擎顺序");
}

void testPlace() {
  const zg::Candidates chinese = candidates({"你好", "拟好", "尼好"});

  // 整串是合法拼音：纯英文整批不要，混词占第 2 位
  expectEqual(join(zg::placeMixed(chinese, candidates({"hello", "看go"}), "nihao",
                                  options(true, true))),
              "你好,看go,拟好,尼好", "合法拼音只留混词并占第 2 位");

  // 读不成拼音且中文为空时英文才允许置顶
  expectEqual(join(zg::placeMixed({}, candidates({"word"}), "word",
                                  options(true, false))),
              "word", "没有中文候选时英文置顶");

  // 有中文候选时长英文排在第一条中文之后
  expectEqual(join(zg::placeMixed(candidates({"你好"}), candidates({"hello"}),
                                  "nihao", options(true, false))),
              "你好,hello", "长英文排在第一条中文之后");

  // 废除旧版短英文流放 #33：非拼音短英文（如 cat / code / file / test / git / app / bug / pdf / llm / json / wifi / http）直接进前排！
  zg::Candidates many;
  for (int i = 0; i < 40; ++i) {
    zg::Candidate item;
    item.text = "词" + std::to_string(i);
    many.push_back(item);
  }
  const zg::Candidates placed =
      zg::placeMixed(many, candidates({"cat"}), "cat", options(true, false));
  expectTrue(!placed.empty() && (placed[0].text == "cat" || placed[1].text == "cat"),
             "短英文不再被流放至 #33，进入前两位");

  // 常见短技术词（无中文整词命中时直接前排且精确词压过补全词）
  for (const char *tok :
       {"code", "file", "test", "git", "app", "bug", "pdf", "llm", "json", "wifi", "http"}) {
    const zg::Candidates out = zg::placeMixed(
        many, candidates({tok, std::string(tok) + "s"}), tok, options(true, false));
    expectTrue(!out.empty() && out[0].text == tok,
               std::string("短技术词进入首位且优于补全: ") + tok);
  }

  // 合法拼音碰撞词（cache/data/demo/time/mode/line/api/gemini/cuda/share/menu）不再 0% 抹杀，安全摆到第 2 位！
  for (const char *tok :
       {"cache", "data", "demo", "time", "mode", "line", "api", "gemini", "cuda", "share", "menu"}) {
    const zg::Candidates out = zg::placeMixed(
        candidates({"中文首", "中文次"}), candidates({tok}), tok, options(true, true));
    expectTrue(out.size() >= 2 && out[0].text == "中文首" && out[1].text == tok,
               std::string("拼音碰撞英文词成功召回至第 2 位: ") + tok);
  }

  // 合法拼音碰撞的非技术 4+ 字母英文词（date/case/base/page/meta）与精确大写缩写（AI/PR/UX/OS）：
  // 温和露出至槽位 #3，绝不抢占中文前两位！
  for (const auto &[code, word] : std::vector<std::pair<std::string, std::string>>{
           {"ai", "AI"},
           {"date", "date"},
           {"base", "base"},
           {"case", "case"},
           {"meta", "meta"},
       }) {
    const zg::Candidates out = zg::placeMixed(
        candidates({"中文首", "中文次", "中文三"}), candidates({word}), code,
        options(true, true));
    expectTrue(out.size() >= 3 && out[0].text == "中文首" &&
                   out[1].text == "中文次" && out[2].text == word,
               std::string("拼音碰撞英文词温和露于槽位 #3 且保住纯中文前两位: ") + word);
  }

  // 双拼 looksLikePinyin 修复：code 在小鹤双拼下 co/de 为合法键对时仍可在 CodeTerminal/技术词下召回
  {
    zg::MixedOptions dpOpts = options(true, true);
    dpOpts.doublePinyin = true;
    dpOpts.schema = "zheguang_flypy";
    const zg::Candidates out = zg::placeMixed(
        candidates({"测试"}), candidates({"code"}), "code", dpOpts);
    expectTrue(out.size() >= 2 && out[1].text == "code", "双拼模式下技术词 code 可召回");
  }

  // 驼峰/缩写匹配（gh -> GitHub, ts -> TypeScript）
  {
    expectTrue(zg::matchesCamelOrAcronym("GitHub", "gh"), "gh 匹配 GitHub");
    expectTrue(zg::matchesCamelOrAcronym("TypeScript", "ts"), "ts 匹配 TypeScript");
    expectTrue(zg::matchesCamelOrAcronym("ChatGPT", "cgpt"), "cgpt 匹配 ChatGPT");
    zg::MixedOptions camelOpts = options(true, true);
    camelOpts.learnedWords.insert("GitHub");
    const zg::Candidates out = zg::placeMixed(
        candidates({"更好", "规划"}), candidates({"GitHub"}), "gh", camelOpts);
    expectTrue(out.size() >= 2 && out[1].text == "GitHub", "驼峰缩写 gh 召回 GitHub");
  }

  // 开关关掉时拉丁候选整批不要
  expectEqual(join(zg::placeMixed(chinese, candidates({"hello"}), "nihao",
                                  options(false, false))),
              "你好,拟好,尼好", "关掉混输时不摆拉丁候选");
}

void testDoublePinyin() {
  expectEqual(zg::encodeDoublePinyin("zhong", "zheguang_flypy"), "vs",
              "小鹤 zhong");
  expectEqual(zg::encodeDoublePinyin("shi", "zheguang_ziranma"), "ui",
              "自然码 shi");
  expectEqual(zg::encodeDoublePinyin("ying", "zheguang_microsoft"), "y;",
              "微软 ying");
  expectEqual(zg::encodeDoublePinyin("zhong", "zheguang_pinyin"), "",
              "全拼方案不编双拼码");

  expectTrue(zg::readsDoublePinyin("nihc", "zheguang_flypy"), "小鹤 ni+hc 读得通");
  expectTrue(zg::readsDoublePinyin("ni'ni", "zheguang_flypy"), "分隔符照读");
  expectTrue(!zg::readsDoublePinyin("nih", "zheguang_flypy"), "半个音节的尾巴读不通");
  expectTrue(!zg::readsDoublePinyin("zq", "zheguang_flypy"), "码表里没有的码读不通");
}

void testTables() {
  const auto root = std::filesystem::temp_directory_path() / "zg-mixed-test";
  std::filesystem::remove_all(root);
  const std::string shared = zg::pathToUtf8(root / "shared");
  const std::string user = zg::pathToUtf8(root / "user");
  zg::ensureDir(shared + "/mixed");

  zg::writeFile(shared + "/mixed/en.txt",
                "# 注释行\nhello\t100\nworld\t90\nhelmet\t80\nk8s\t70\nC++\t60\n");
  zg::writeFile(shared + "/mixed/cn_en.txt", "看go\tkan go\tpl\t250\n");

  expectTrue(zg::ensureMixedTables(user, shared), "混输表生成成功");
  for (const char *file :
       {"mixed_en.txt", "mixed_pinyin.txt", "mixed_flypy.txt",
        "mixed_ziranma.txt", "mixed_microsoft.txt"}) {
    expectTrue(std::filesystem::is_regular_file(root / "user" / file),
               std::string("生成了 ") + file);
  }
  const std::string english = zg::readFile(user + "/mixed_en.txt");
  expectTrue(
      zg::startsWith(english,
                     "# Rime table\n#@db_name\tmixed_en\n#@db_type\ttabledb\n"),
      "英文表带制表符表头");
  expectTrue(hasLine(english, "hello\thello\t100"), "英文表有整码行");
  expectTrue(hasLine(english, "hello\thel\t100"), "英文表有补全行");
  expectTrue(hasLine(english, "helmet\thel\t80"), "同前缀按权重排");
  expectTrue(hasLine(english, "k8s\tk8s\t70"), "技术词 k8s 保留数字编码");
  expectTrue(hasLine(english, "C++\tcpp\t60"), "技术词 C++ 编为 cpp");

  const std::string full = zg::readFile(user + "/mixed_pinyin.txt");
  expectTrue(hasLine(full, "看go\tkango\t250"), "混词按全拼编码并支持第 4 列权重");
  const std::string flypy = zg::readFile(user + "/mixed_flypy.txt");
  expectTrue(hasLine(flypy, "看go\tkjgo\t250"), "混词按小鹤编码并支持第 4 列权重");

  // 第二次签名没变，内容不动
  zg::writeFile(user + "/mixed_en.txt", "被改过\n");
  zg::ensureMixedTables(user, shared);
  expectTrue(zg::startsWith(zg::readFile(user + "/mixed_en.txt"), "被改过"),
             "签名没变时不重写表");

  // 签名没变但表文件被删或被清空时，必须补回缺失文件
  expectTrue(zg::removeFile(user + "/mixed_en.txt"), "删除 mixed_en.txt");
  expectTrue(!zg::readFile(user + "/mixed.hash").empty(), "mixed.hash 仍在");
  expectTrue(zg::ensureMixedTables(user, shared), "删 mixed_en.txt 后重建成功");
  expectTrue(hasLine(zg::readFile(user + "/mixed_en.txt"), "hello\thello\t100"),
             "删掉 mixed_en.txt 后按同签名恢复");

  expectTrue(zg::removeFile(user + "/mixed_flypy.txt"), "删除 mixed_flypy.txt");
  expectTrue(zg::writeFile(user + "/mixed_microsoft.txt", ""),
             "清空 mixed_microsoft.txt");
  expectTrue(zg::ensureMixedTables(user, shared), "删表/空表后重建成功");
  expectTrue(hasLine(zg::readFile(user + "/mixed_flypy.txt"), "看go\tkjgo\t250"),
             "删掉 mixed_flypy.txt 后恢复");
  expectTrue(zg::startsWith(zg::readFile(user + "/mixed_microsoft.txt"),
                            "# Rime table\n"),
             "0 字节 mixed_microsoft.txt 恢复");

  // userDir 被普通文件占住时返回 false
  const std::string blockedUser = zg::pathToUtf8(root / "blocked_user");
  zg::writeFile(blockedUser, "not a dir");
  expectTrue(!zg::ensureMixedTables(blockedUser, shared),
             "userDir 是普通文件时返回 false");
  expectTrue(!zg::ensureMixedTables("", shared), "空 userDir 返回 false");

  // 词条缺失时也要铺空表，否则 deploy 会整份失败
  const std::string bare = zg::pathToUtf8(root / "bare");
  zg::ensureMixedTables(user, bare);
  expectTrue(zg::startsWith(zg::readFile(user + "/mixed_en.txt"), "# Rime table\n"),
             "词条缺失时铺空表");
  std::filesystem::remove_all(root);
}

void testWordTables() {
  const auto root = std::filesystem::temp_directory_path() / "zg-word-tables-test";
  std::filesystem::remove_all(root);
  const std::string user = zg::pathToUtf8(root) + "/中文_user";

  zg::ensureWordTables(user);
  for (const auto &entry : {
           std::pair{"custom_phrase_pinyin.txt", "custom_phrase_pinyin"},
           std::pair{"custom_phrase_flypy.txt", "custom_phrase_flypy"},
           std::pair{"custom_phrase_ziranma.txt", "custom_phrase_ziranma"},
           std::pair{"custom_phrase_microsoft.txt", "custom_phrase_microsoft"},
           std::pair{"zheguang_synced_pinyin.txt", "zheguang_synced_pinyin"},
           std::pair{"zheguang_synced_flypy.txt", "zheguang_synced_flypy"},
           std::pair{"zheguang_synced_ziranma.txt", "zheguang_synced_ziranma"},
           std::pair{"zheguang_synced_microsoft.txt", "zheguang_synced_microsoft"},
           std::pair{"quick_phrase_pinyin.txt", "quick_phrase_pinyin"},
           std::pair{"quick_phrase_flypy.txt", "quick_phrase_flypy"},
           std::pair{"quick_phrase_ziranma.txt", "quick_phrase_ziranma"},
           std::pair{"quick_phrase_microsoft.txt", "quick_phrase_microsoft"},
       }) {
    const std::string content = zg::readFile(user + "/" + entry.first);
    expectTrue(zg::startsWith(content, std::string("# Rime table\n#@db_name\t") +
                                           entry.second + "\n"),
               std::string("初始化词表 ") + entry.first);
  }

  // 已有内容不覆盖
  zg::writeFile(user + "/custom_phrase_flypy.txt", "# 自定义\nfoo\tbar\t1\n");
  zg::ensureWordTables(user);
  expectTrue(zg::startsWith(zg::readFile(user + "/custom_phrase_flypy.txt"), "# 自定义"),
             "已有 custom_phrase_flypy.txt 不覆盖");

  // 删掉后重新铺好
  expectTrue(zg::removeFile(user + "/custom_phrase_flypy.txt"),
             "删除 custom_phrase_flypy.txt");
  zg::ensureWordTables(user);
  expectTrue(zg::startsWith(zg::readFile(user + "/custom_phrase_flypy.txt"),
                            "# Rime table\n#@db_name\tcustom_phrase_flypy\n"),
             "删除后恢复 custom_phrase_flypy.txt");

  // 中文路径下的混输表也正常工作
  const std::string sharedUtf8 = zg::pathToUtf8(root) + "/中文_shared";
  const std::string userUtf8 = zg::pathToUtf8(root) + "/中文_mixed_user";
  zg::ensureDir(sharedUtf8 + "/mixed");
  zg::writeFile(sharedUtf8 + "/mixed/en.txt", "alpha\t100\n");
  zg::writeFile(sharedUtf8 + "/mixed/cn_en.txt", "看go\tkan go\tpl\n");
  expectTrue(zg::ensureMixedTables(userUtf8, sharedUtf8), "UTF-8 路径生成混输表");
  expectTrue(hasLine(zg::readFile(userUtf8 + "/mixed_en.txt"), "alpha\talpha\t100"),
             "UTF-8 路径混输表可读");

  std::filesystem::remove_all(root);
}

}  // namespace

int main() {
  testSplit();
  testPlace();
  testDoublePinyin();
  testTables();
  testWordTables();
  std::printf("%d 项检查，%d 项失败\n", checks, failures);
  return failures == 0 ? 0 : 1;
}
