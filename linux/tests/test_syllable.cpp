// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 音节表与音节切分的自测。
#include <iostream>
#include <string>
#include <vector>

#include "syllable.h"

namespace {

int failures = 0;
int checks = 0;

void check(bool ok, const std::string &what) {
  ++checks;
  if (ok) return;
  ++failures;
  std::cerr << "FAIL: " << what << "\n";
}

std::string join(const std::vector<std::string> &parts, const char *sep) {
  std::string out;
  for (size_t index = 0; index < parts.size(); ++index) {
    if (index != 0) out += sep;
    out += parts[index];
  }
  return out;
}

void checkSplit(const std::string &input, const std::string &expected) {
  const std::string actual = join(zg::splitFullPinyin(input), "'");
  check(actual == expected, "splitFullPinyin(\"" + input + "\") = \"" + actual + "\" != \"" +
                                expected + "\"");
}

void checkCount(bool doublePinyin, const std::string &input, int expected) {
  const int actual = doublePinyin ? zg::doublePinyinSyllableCount(input)
                                  : zg::fullPinyinSyllableCount(input);
  check(actual == expected, std::string(doublePinyin ? "doublePinyinSyllableCount" :
                                                       "fullPinyinSyllableCount") +
                                "(\"" + input + "\") = " + std::to_string(actual) +
                                " != " + std::to_string(expected));
}

void checkSingle(const std::string &input, bool doublePinyin, bool expected) {
  const bool actual = zg::isSingleSyllable(input, doublePinyin);
  check(actual == expected, std::string("isSingleSyllable(\"") + input + "\", " +
                                (doublePinyin ? "true" : "false") + ") = " +
                                (actual ? "true" : "false"));
}

void checkReads(const std::string &input, bool expected) {
  const bool actual = zg::doublePinyinReads(input);
  check(actual == expected, "doublePinyinReads(\"" + input + "\") = " +
                                (actual ? "true" : "false"));
}

// 音节表：条数、去重、全部合法、明显非音节不合法。
void testTable() {
  const std::vector<std::string> &table = zg::allSyllables();
  check(table.size() == 411, "allSyllables().size() == " + std::to_string(table.size()));
  for (size_t left = 0; left < table.size(); ++left) {
    check(zg::isValidSyllable(table[left]), "isValidSyllable(\"" + table[left] + "\")");
    for (size_t right = left + 1; right < table.size(); ++right) {
      check(table[left] != table[right], "duplicate syllable " + table[left]);
    }
  }
  check(zg::isValidSyllable("lve"), "isValidSyllable(\"lve\")");
  check(zg::isValidSyllable("biang"), "isValidSyllable(\"biang\")");
  check(zg::isValidSyllable("jv"), "isValidSyllable(\"jv\")");
  check(zg::isValidSyllable("xve"), "isValidSyllable(\"xve\")");
  check(zg::isValidSyllable("yvan"), "isValidSyllable(\"yvan\")");
  check(zg::isValidSyllable("qvn"), "isValidSyllable(\"qvn\")");
  check(zg::canonicalFullPinyin("xvesheng") == "xuesheng", "canonicalFullPinyin(\"xvesheng\")");
  check(zg::canonicalFullPinyin("zhanlve") == "zhanlve", "canonicalFullPinyin(\"zhanlve\")");
  check(zg::canonicalFullPinyin("zhanlue") == "zhanlve", "canonicalFullPinyin(\"zhanlue\")");
  check(zg::canonicalFullPinyin("nuedai") == "nvedai", "canonicalFullPinyin(\"nuedai\")");
  check(zg::canonicalFullPinyin("lueren") == "lveren", "canonicalFullPinyin(\"lueren\")");
  check(zg::canonicalFullPinyin("luer") == "luer", "canonicalFullPinyin(\"luer\")");
  check(zg::canonicalFullPinyin("luen") == "luen", "canonicalFullPinyin(\"luen\")");
  check(zg::canonicalFullPinyin("luei") == "luei", "canonicalFullPinyin(\"luei\")");
  check(!zg::isValidSyllable("zzz"), "!isValidSyllable(\"zzz\")");
  check(!zg::isValidSyllable("zh"), "!isValidSyllable(\"zh\")");
  check(!zg::isValidSyllable(""), "!isValidSyllable(\"\")");
}

// 全拼切分：贪心取长音节、尾巴残片保留。
void testSplit() {
  checkSplit("nihao", "ni'hao");
  checkSplit("xian", "xian");
  checkSplit("zhongguo", "zhong'guo");
  checkSplit("fang'an", "fang'an");
  checkSplit("fangan", "fang'an");
  checkSplit("nanan", "nan'an");
  checkSplit("xinguan", "xin'guan");
  checkSplit("jianguan", "jian'guan");
  checkSplit("wenguan", "wen'guan");
  checkSplit("dier", "di'er");
  checkSplit("xier", "xi'er");
  checkSplit("xinguanbingdu", "xin'guan'bing'du");
  checkSplit("ws", "w's");
  checkSplit("jttqrh", "j't't'q'r'h");
  checkSplit("nt", "n't");
  checkSplit("nih", "ni'h");
  checkSplit("zh", "zh");
  checkSplit("n", "n");
  checkSplit("dnysi", "d'n'y'si");
  checkSplit("nysi", "n'y'si");
  checkSplit("dnihao", "d'ni'hao");
  checkSplit("wsi", "w'si");
  checkSplit("dnys", "d'n'y's");
  checkSplit("w's", "w's");
  checkSplit("j't", "j't");
  checkSplit("ni'hao'ma", "ni'hao'ma");
  checkSplit("w''s", "w's");
  checkSplit("hmian", "h'mian");
  checkSplit("hm", "h'm");
  checkSplit("nihm", "ni'h'm");
  checkSplit("nge", "n'ge");
  checkSplit("ng", "n'g");
  checkSplit("ngao", "n'gao");
  checkSplit("zhdao", "zh'dao");
  checkSplit("shme", "sh'me");
  checkSplit("chfan", "ch'fan");
  checkSplit("wsh", "w'sh");
  checkSplit("wshm", "w'sh'm");
  checkSplit("wobzhdao", "wo'b'zh'dao");
  checkSplit("wzhon", "w'zhon");
  checkSplit("wtianan", "w'tian'an");
  checkSplit("xvesheng", "xve'sheng");
  checkSplit("yvanwang", "yvan'wang");
  checkSplit("qvnzi", "qvn'zi");
  check(zg::splitFullPinyin("").empty(), "splitFullPinyin(\"\") empty");
}

// 音节数。
void testCounts() {
  checkCount(false, "", 0);
  checkCount(false, "n", 1);
  checkCount(false, "ni", 1);
  checkCount(false, "sh", 1);
  checkCount(false, "zh", 1);
  checkCount(false, "nh", 2);
  checkCount(false, "nih", 2);
  checkCount(false, "niha", 2);
  checkCount(false, "nihao", 2);
  checkCount(false, "nihaom", 3);
  checkCount(false, "xian", 1);
  checkCount(false, "zhongg", 2);
  checkCount(false, "zhongguo", 2);
  checkCount(false, "jintiantianq", 4);
  checkCount(false, "jintiantianqi", 4);
  checkCount(false, "w's", 2);
  checkCount(false, "j't", 2);
  checkCount(false, "ni'h", 2);
  checkCount(false, "ni'hao", 2);
  checkCount(false, "ni'hao'", 2);
  checkCount(false, "hmian", 2);
  checkCount(false, "hm", 2);
  checkCount(false, "nihm", 3);
  checkCount(false, "zhdao", 2);
  checkCount(false, "wzhon", 2);

  checkCount(true, "", 0);
  checkCount(true, "n", 1);
  checkCount(true, "nh", 1);
  checkCount(true, "nih", 2);
  checkCount(true, "nihc", 2);
  checkCount(true, "ni'h", 2);
  checkCount(true, "ni'hao", 3);
  checkCount(true, "ni;h", 2);
}

// 单个完整音节：全拼看切分，双拼看两键能不能退回音节。
void testSingle() {
  checkSingle("", false, false);
  checkSingle("n", false, true);
  checkSingle("zh", false, false);
  checkSingle("xian", false, true);
  checkSingle("zhong", false, true);
  checkSingle("lve", false, true);
  checkSingle("nihao", false, false);
  checkSingle("nih", false, false);
  checkSingle("ni'hao", false, false);

  checkSingle("ni", true, true);
  checkSingle("zh", true, true);
  checkSingle("hv", true, true);
  checkSingle("n'i", true, true);
  checkSingle("xian", true, false);
  checkSingle("n", true, false);
  checkSingle("nihc", true, false);
  checkSingle("zq", true, false);
  checkSingle("", true, false);
}

// 小写化只留 a-z。
void testNormalize() {
  check(zg::normalizePinyin("Ni Hao'Xi An") == "nihaoxian",
        "normalizePinyin 去掉空格与分隔符");
  check(zg::normalizePinyin("ABCz09") == "abcz", "normalizePinyin 去掉数字");
  check(zg::normalizePinyin("") == "", "normalizePinyin 空串");
}

// 派生码：rime 的 derive/^([jqxy])u$/$1v/ 让 ju/qu/xu/yu 多一个码可打。
void testDerivedCodes() {
  struct SchemeCase {
    const char *schema;
    const char *codes[4];
    const char *syllables[4];
  };
  const SchemeCase cases[] = {
      {"zheguang_flypy", {"jv", "qv", "xv", "yv"}, {"ju", "qu", "xu", "yu"}},
      {"zheguang_ziranma", {"jv", "qv", "xv", "yv"}, {"ju", "qu", "xu", "yu"}},
      {"zheguang_microsoft", {"jy", "qy", "xy", "yy"}, {"ju", "qu", "xu", "yu"}},
  };
  for (const SchemeCase &item : cases) {
    for (int index = 0; index < 4; ++index) {
      const std::string code = item.codes[index];
      const std::string plain = item.syllables[index];
      check(zg::encodeDoublePinyin(plain, item.schema) == plain,
            std::string("encodeDoublePinyin(\"") + plain + "\", " + item.schema +
                ") = " + zg::encodeDoublePinyin(plain, item.schema));
      check(zg::readsDoublePinyin(code, item.schema),
            std::string("readsDoublePinyin(\"") + code + "\", " + item.schema + ")");
      check(zg::isSingleSyllable(code, true), "isSingleSyllable(\"" + code + "\", true)");
      checkReads(code, true);
    }
  }
}

// 双拼码读不读得下去：末音节打一半也算，一个音节都解不出才算读不通。
void testDoublePinyinReads() {
  checkReads("", false);
  checkReads("j", true);
  checkReads("jv", true);
  checkReads("nih", true);
  checkReads("ab", false);
  checkReads("ni", true);
  checkReads("ni hao", true);
}

void testFormatPreedit() {
  check(zg::formatPreedit("ni hao", "nihao", false) == "ni'hao",
        "全拼空格转分隔符");
  check(zg::formatPreedit("", "nihao", false) == "ni'hao",
        "全拼无 rime preedit 时自动按音节切分");
  check(zg::formatPreedit("wo mf uu ru fa", "womfuurufa", true) == "wo'mf'uu'ru'fa",
        "双拼空格转分隔符");
  check(zg::formatPreedit("womf", "womf", true) == "wo'mf",
        "双拼连续编码按两键自动分词");
  check(zg::formatPreedit("我们uu ru fa", "womfuurufa", true) == "我们uu'ru'fa",
        "部分选字保留已选汉字并分隔剩余编码");
  check(zg::formatPreedit("📖zd na", "uuzdna", true) == "📖zd'na",
        "部分选字保留已选 emoji 并分隔剩余双拼编码");
  check(zg::formatPreedit("📖zai na", "shuzaina", false) == "📖zai'na",
        "部分选字保留已选 emoji 并分隔剩余全拼编码");
  check(zg::formatPreedit("1️⃣zd na", "yizdna", true) == "1️⃣zd'na",
        "部分选字保留键帽 emoji 并分隔剩余编码");
  check(zg::formatPreedit("xi'", "xi'", false) == "xi'",
        "保留手打的末尾分隔符");
  check(zg::formatPreedit("he llo", "hello", false, true) == "hello",
        "混输英文模式不插分隔符");
  check(zg::formatPreedit("", "hmian", false) == "h'mian",
        "全拼简拼加全拼不被 hm 劫持");
  check(zg::formatPreedit("", "hm", false) == "h'm",
        "全拼 hm 按两段简拼切分");
  check(zg::formatPreedit("", "zhdao", false) == "zh'dao",
        "全拼 zh/ch/sh 双字母简拼保持完整");
}

}  // namespace

int main() {
  testTable();
  testSplit();
  testCounts();
  testSingle();
  testNormalize();
  testDerivedCodes();
  testDoublePinyinReads();
  testFormatPreedit();

  std::cout << " syllables: " << zg::allSyllables().size() << "\n";
  std::cout << " checks: " << checks << ", failures: " << failures << "\n";
  if (failures != 0) {
    std::cout << " RESULT: FAILED\n";
    return 1;
  }
  std::cout << " RESULT: OK\n";
  return 0;
}
