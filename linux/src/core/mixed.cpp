// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/mixed.h"

#include <algorithm>
#include <cctype>
#include <cstddef>
#include <string>
#include <unordered_set>
#include <vector>

#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

/** 混词在中文候选里的目标下标。 */
constexpr int kMixedSlot = 1;

/** 补全候选一次最多放几条。 */
constexpr int kCompletionLimit = 3;

/** 输入至少这么多个键才放补全候选。 */
constexpr int kCompletionMinKeys = 3;

/** 高频开发/技术/通用短词集合：即便碰巧可切分为生僻拼音，仍以概率竞争进入前排候选。 */
const std::unordered_set<std::string> &techEnglishVocabulary() {
  static const std::unordered_set<std::string> kTech = {
      // 高频中英混输碰撞词（cache/data/demo/time/mode/line/api/gemini/cuda/share/menu 等）
      "cache", "data",  "demo",   "time",   "mode",   "line",   "api",
      "gemini","cuda",  "share",  "menu",   "code",   "file",   "test",
      "git",   "app",   "bug",    "pdf",    "llm",    "json",   "wifi",
      "http",  "https", "html",   "css",    "sql",    "ssh",    "url",
      "uri",   "dns",   "vpn",    "tcp",    "udp",    "rpc",    "grpc",
      "rest",  "sdk",   "cli",    "gui",    "ide",    "cpu",    "gpu",
      "ram",   "ssd",   "ios",    "mac",    "win",    "dev",    "ops",
      "env",   "log",   "doc",    "docs",   "run",    "tag",    "pod",
      "npm",   "pip",   "pkg",    "bin",    "src",    "lib",    "var",
      "tmp",   "opt",   "etc",    "usr",    "root",   "sudo",   "bash",
      "zsh",   "fish",  "vim",    "nvim",   "tmux",   "curl",   "wget",
      "grep",  "sed",   "awk",    "ping",   "diff",   "fork",   "push",
      "pull",  "init",  "main",   "make",   "node",   "deno",   "rust",
      "java",  "ruby",  "perl",   "lisp",   "dart",   "swift",  "scala",
      "cmake", "cargo", "maven",  "gradle", "conda",  "docker", "linux",
      "macos", "redis", "nginx",  "mysql",  "mongo",  "kafka",  "spark",
      "flink", "torch", "onnx",   "tensor", "token",  "model",  "agent",
      "batch", "queue", "stack",  "slice",  "tuple",  "async",  "await",
      "panic", "debug", "build",  "merge",  "patch",  "clean",  "clone",
      "stage", "stash", "fetch",  "shell",  "proxy",  "port",   "host",
      "path",  "link",  "sync",   "hash",   "salt",   "auth",   "cert",
      "key",   "keys",  "lock",   "pool",   "heap",   "core",   "task",
      "job",   "jobs",  "cron",   "pipe",   "hook",   "flag",   "yaml",
      "toml",  "xml",   "csv",    "tsv",    "svg",    "png",    "jpg",
      "webp",  "mp4",   "utf",    "ascii",  "regex",  "glob",   "lint",
      "mock",  "stub",  "spec",   "unit",   "bench",  "prof",   "trace",
      "span",  "llama", "qwen",   "kimi",   "claude", "openai", "gpt",
      "rag",   "mcp",   "lora",   "vllm",   "sglang", "triton", "flash",
      "github","gitlab","vercel", "figma",  "notion", "slack",  "zoom",
      "cpp",   "nodejs","k8s",    "gpt4",   "gpt4o",  "rtx",    "ps5",
      "h5",    "b2b",   "a4",     "m4",     "5g",     "utf8",
  };
  return kTech;
}

bool isPureEnglish(const std::string &word) {
  return isLatinText(word) && hanCount(word) == 0;
}

/** 输入的编码部分：去掉分隔符与空白，转小写。 */
std::string inputCode(const std::string &input) {
  std::string out;
  out.reserve(input.size());
  for (char c : input) {
    const unsigned char byte = static_cast<unsigned char>(c);
    if (std::isalnum(byte) != 0) {
      out.push_back(static_cast<char>(std::tolower(byte)));
    }
  }
  return out;
}

/** 纯英文候选是不是整码匹配：编码与整串输入一致，大小写、撇号与分隔符不影响。 */
bool isExactEnglish(const std::string &word, const std::string &input) {
  const std::string inCode = inputCode(input);
  if (!isPureEnglish(word) || inCode.empty()) return false;
  if (englishCode(word) == inCode) return true;
  if ((word == "C++" || word == "c++") && inCode == "cpp") return true;
  if ((word == "C#" || word == "c#") && inCode == "csharp") return true;
  // 也兼容含数字/点号的安全技术词面（如 k8s / MP4 / UTF8 / Node.js / GPT4o / 5G）
  std::string alnum;
  for (char c : word) {
    const unsigned char b = static_cast<unsigned char>(c);
    if (std::isalnum(b) != 0) {
      alnum.push_back(static_cast<char>(std::tolower(b)));
    }
  }
  return !alnum.empty() && alnum == inCode;
}

/** 补全候选：纯英文候选的编码与当前输入不一致且不是驼峰缩写整词命中。 */
bool isCompletion(const std::string &word, const std::string &input) {
  return isPureEnglish(word) && !isExactEnglish(word, input) &&
         !matchesCamelOrAcronym(word, input);
}

/** 输入里真正算键的字符数：分隔符与空白不算。 */
int keyCount(const std::string &input) {
  int count = 0;
  for (char c : input) {
    if (c == '\'' || std::isspace(static_cast<unsigned char>(c)) != 0) {
      continue;
    }
    ++count;
  }
  return count;
}

/**
 * 输入像不像拼音：
 * - 双拼模式下严格按当前双拼方案键位判定（不再用全拼音节切分误判 code/push/node）；
 * - 全拼模式下按音节表与末音节单字母前缀判定。
 */
bool looksLikePinyin(const std::string &input, bool doublePinyin,
                     const std::string &schema) {
  const std::string code = inputCode(input);
  if (code.empty()) {
    return false;
  }
  if (doublePinyin) {
    const std::string effSchema =
        (schema == "zheguang_ziranma" || schema == "zheguang_microsoft" ||
         schema == "zheguang_flypy")
            ? schema
            : std::string("zheguang_flypy");
    if (code.size() == 1) return doublePinyinReads(code);
    const size_t paired = code.size() % 2 == 0 ? code.size() : code.size() - 1;
    for (size_t i = 0; i < paired; i += 2) {
      if (doublePinyinSyllablesOf(code.substr(i, 2), effSchema).empty()) {
        return false;
      }
    }
    return true;
  }
  if (code.size() <= 2 && isPinyinInitial(code)) {
    return true;
  }
  const std::vector<std::string> parts = splitFullPinyin(code);
  if (parts.empty()) {
    return false;
  }
  for (size_t i = 0; i < parts.size(); ++i) {
    if (isValidSyllable(parts[i])) {
      continue;
    }
    const bool last = i + 1 == parts.size();
    if (last && parts[i].size() <= 1 && isSyllablePrefix(parts[i])) {
      continue;
    }
    return false;
  }
  return true;
}

bool hasAsciiUpper(const std::string &word) {
  for (char c : word) {
    if (c >= 'A' && c <= 'Z') return true;
  }
  return false;
}

const std::unordered_set<std::string> &highFreqPinyinCollisionBlocklist() {
  static const std::unordered_set<std::string> kBlock = {
      "name", "women", "hen", "he", "me", "she", "we", "men",
      "mama", "baba", "gege", "haha", "hehe", "nana", "lala",
      "dada", "kaka", "bubu", "gugu", "mumu", "susu", "tutu", "yaya",
  };
  return kBlock;
}

/**
 * 合法拼音碰撞下的中英似然放行判定（取代旧版一刀切 0% 抹杀）：
 * - 命中自学习整码长词（>=5 字母）、含大写词（API / iOS / ZheGuang）、或驼峰缩写（gh->GitHub）；
 * - 命中高频开发/技术词汇（cache/data/demo/time/mode/line/api/gemini/cuda/share/menu 等）；
 * - 长精确英文词（>=5 字母）且中文首选并非超高频单一大词；
 * - 处于 CodeTerminal 场景下的任意 3+ 字母精确英文词或自学习前缀补全；
 * - 避免 3-4 字母普通小写非技术词（如 name vs 那么、women vs 我们）污染超高频日常中文候选。
 */
bool allowEnglishOnPinyinCollision(const std::string &word,
                                   const std::string &input,
                                   const MixedOptions &options) {
  const bool learned = options.learnedWords.count(word) > 0;
  const bool exact = isExactEnglish(word, input);
  const bool camel = matchesCamelOrAcronym(word, input);
  const std::string code = englishCode(word);
  const std::string prefix = inputCode(input);

  if (camel && (learned || hasAsciiUpper(word))) {
    return true;
  }
  if (exact) {
    if (learned && (code.size() >= 5 || hasAsciiUpper(word))) {
      return true;
    }
    if (techEnglishVocabulary().count(code) > 0) {
      return true;
    }
    // 精确大写缩写（AI / PR / UX / OS / IP / UI / QA / ML / DL / CI / CD / DB 等）
    if (code.size() >= 2 && hasAsciiUpper(word)) {
      return true;
    }
    if (options.scene == InputScene::CodeTerminal && code.size() >= 3) {
      return true;
    }
    // 避开超高频日常中文碰撞词（name->那么, women->我们 等）
    if (highFreqPinyinCollisionBlocklist().count(code) > 0) {
      return false;
    }
    // 4+ 字母精确英文词（date/case/base/page/rule/meta/like/take/side/site/game/sure/more 等）：
    // 由 placeMixed 温和摆放在槽位 #3，不压过中文首选与次选，同时避免 0% 抹杀常用英文碰撞词
    if (code.size() >= 4) {
      return true;
    }
    if (code.size() >= 3 && !options.hasWholeDictHit &&
        options.cnTopWeight < 2000) {
      return true;
    }
    return false;
  }
  // 合法拼音下仅对代码场景或自学习 4+ 键高贴合前缀放行补全
  if ((options.scene == InputScene::CodeTerminal || learned) &&
      prefix.size() >= 4 && startsWith(code, prefix) &&
      code.size() <= prefix.size() + 3) {
    return true;
  }
  return false;
}

/** 像拼音但非完整合法拼音时的补全过滤：整码与驼峰缩写必过，长词放高匹配前缀。 */
bool shouldShowEnglishWhenPinyinLike(const std::string &word,
                                     const std::string &input,
                                     bool learned) {
  if (isExactEnglish(word, input) || matchesCamelOrAcronym(word, input)) {
    return true;
  }
  const std::string code = englishCode(word);
  const std::string prefix = inputCode(input);
  const size_t length = prefix.size();
  if (length == 0) {
    return true;
  }
  const std::ptrdiff_t diff =
      static_cast<std::ptrdiff_t>(code.size()) - static_cast<std::ptrdiff_t>(length);
  if (diff == 0) {
    return true;
  }
  if (learned && length >= 4 && startsWith(code, prefix)) {
    return true;
  }
  return length >= 4 && startsWith(code, prefix) && diff >= 1 && diff <= 2;
}

Candidates concat(const Candidates &head, const Candidates &tail) {
  if (tail.empty()) {
    return head;
  }
  Candidates out = head;
  out.insert(out.end(), tail.begin(), tail.end());
  return out;
}

void append(Candidates *items, const Candidates &extra) {
  if (!extra.empty()) {
    items->insert(items->end(), extra.begin(), extra.end());
  }
}

void insertAt(Candidates *items, int index, const Candidates &extra) {
  if (extra.empty()) {
    return;
  }
  const int size = static_cast<int>(items->size());
  const int at = std::max(0, std::min(index, size));
  items->insert(items->begin() + at, extra.begin(), extra.end());
}

}  // namespace

bool isLatinText(const std::string &text) {
  for (char c : text) {
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
      return true;
    }
  }
  return false;
}

std::string englishCode(const std::string &word) {
  std::string out;
  out.reserve(word.size());
  for (char c : word) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if (c >= 'a' && c <= 'z') {
      out.push_back(c);
    }
  }
  return out;
}

bool matchesCamelOrAcronym(const std::string &word, const std::string &input) {
  if (!isPureEnglish(word)) return false;
  const std::string query = inputCode(input);
  if (query.size() < 2 || word.size() <= query.size()) return false;
  std::string acronym;
  for (size_t i = 0; i < word.size(); ++i) {
    const char c = word[i];
    if (i == 0 || (c >= 'A' && c <= 'Z')) {
      acronym.push_back((c >= 'A' && c <= 'Z')
                            ? static_cast<char>(c - 'A' + 'a')
                            : c);
    }
  }
  if (acronym.size() < 2) return false;
  if (acronym == query) return true;
  size_t qi = 0;
  for (size_t i = 0; i < word.size() && qi < query.size(); ++i) {
    const bool boundary = (i == 0) || (word[i] >= 'A' && word[i] <= 'Z');
    const char low = (word[i] >= 'A' && word[i] <= 'Z')
                         ? static_cast<char>(word[i] - 'A' + 'a')
                         : word[i];
    if (boundary && low == query[qi]) {
      ++qi;
    }
  }
  return qi == query.size();
}

void splitLatinCandidates(const Candidates &items, Candidates *chinese,
                          Candidates *latin) {
  for (const auto &item : items) {
    if (isLatinText(item.text)) {
      latin->push_back(item);
    } else {
      chinese->push_back(item);
    }
  }
}

Candidates placeMixed(const Candidates &chinese, const Candidates &latin,
                      const std::string &input, const MixedOptions &options) {
  if (!options.enabled || latin.empty()) {
    return chinese;
  }
  const bool pinyinLike =
      options.pinyinValid ||
      looksLikePinyin(input, options.doublePinyin, options.schema);

  Candidates visible;
  for (const auto &item : latin) {
    const bool han = hanCount(item.text) > 0;
    const bool learned = options.learnedWords.count(item.text) > 0;
    if (han) {
      visible.push_back(item);
    } else if (options.pinyinValid) {
      if (allowEnglishOnPinyinCollision(item.text, input, options)) {
        visible.push_back(item);
      }
    } else if (!pinyinLike ||
               shouldShowEnglishWhenPinyinLike(item.text, input, learned)) {
      visible.push_back(item);
    }
  }
  if (visible.empty()) {
    return chinese;
  }

  Candidates mixed;
  Candidates exactEnglish;
  Candidates acronymEnglish;
  Candidates completions;
  for (const auto &item : visible) {
    if (hanCount(item.text) > 0) {
      mixed.push_back(item);
    } else if (isExactEnglish(item.text, input)) {
      exactEnglish.push_back(item);
    } else if (matchesCamelOrAcronym(item.text, input)) {
      acronymEnglish.push_back(item);
    } else if (isCompletion(item.text, input)) {
      completions.push_back(item);
    } else {
      exactEnglish.push_back(item);
    }
  }

  const int keys = keyCount(input);
  const int visibleCompletions = static_cast<int>(completions.size());
  const int allowedCount = keys >= kCompletionMinKeys
                               ? std::min(kCompletionLimit, visibleCompletions)
                               : 0;
  const Candidates allowed(completions.begin(),
                           completions.begin() + allowedCount);
  const Candidates leftover(completions.begin() + allowedCount,
                            completions.end());

  // 1) 中文候选为空且无混词：英文直接置顶（精确词永远排在补全之前）
  if (chinese.empty() && mixed.empty()) {
    Candidates result = concat(concat(exactEnglish, acronymEnglish), allowed);
    append(&result, leftover);
    return result;
  }

  // 2) 非拼音输入或代码终端场景且无中文整码词典命中：
  // 彻底废除旧版 kShortEnglishLetters=4 流放至 #33 的惩罚，
  // 3+ 字母精确英文词（code/file/test/git/app/bug/pdf/llm/json/wifi/http 等）或 5+ 键非拼音长补全直接竞争首位！
  const bool codeNoDict = (options.scene == InputScene::CodeTerminal) &&
                          !options.hasWholeDictHit;
  const bool exactTechNonPinyin =
      !options.pinyinValid && !options.hasWholeDictHit &&
      !exactEnglish.empty() &&
      techEnglishVocabulary().count(inputCode(input)) > 0;
  const bool strongEnglishLead =
      (!pinyinLike && !options.hasWholeDictHit &&
       ((!exactEnglish.empty() && keys >= 3) ||
        (!allowed.empty() && keys >= 5))) ||
      exactTechNonPinyin ||
      (codeNoDict && !exactEnglish.empty() && keys >= 2);
  if (strongEnglishLead) {
    Candidates lead = concat(exactEnglish, acronymEnglish);
    if (!pinyinLike && keys >= 5) {
      append(&lead, allowed);
      Candidates result = chinese;
      insertAt(&result, 0, concat(lead, mixed));
      append(&result, leftover);
      return result;
    }
    Candidates result = chinese;
    insertAt(&result, 0, concat(lead, mixed));
    // 补全紧随英文主词与首条中文之后，绝不压过精确短词
    insertAt(&result, static_cast<int>(lead.size() + mixed.size()) + 1, allowed);
    append(&result, leftover);
    return result;
  }

  // 3) 常规似然竞争摆放：中文首选保住槽位 #1，
  // 混词 → 精确英文/驼峰缩写 → 前排补全 依次进入槽位 #2/#3/#4（彻底告别流放至第 33 位！）。
  // 当输入是合法拼音且非代码场景、英文并非技术/自学习/驼峰词（或中文为超高频整码大词）时，
  // 精确英文退让至槽位 #3，既保住纯中文前两位，又让碰撞英文词一屏可见。
  const bool techOrLearnedOrCamel =
      !acronymEnglish.empty() ||
      (!exactEnglish.empty() &&
       (techEnglishVocabulary().count(englishCode(exactEnglish.front().text)) > 0 ||
        options.learnedWords.count(exactEnglish.front().text) > 0));
  const int baseSlot =
      (options.pinyinValid && options.scene != InputScene::CodeTerminal &&
       chinese.size() >= 2 &&
       (!techOrLearnedOrCamel ||
        (options.hasWholeDictHit && options.cnTopWeight >= 80000)))
          ? 2
          : kMixedSlot;

  Candidates frontEnglish =
      concat(concat(exactEnglish, acronymEnglish), allowed);
  Candidates result = chinese;
  insertAt(&result, kMixedSlot, mixed);
  const int engSlot = std::max(baseSlot, kMixedSlot + static_cast<int>(mixed.size()));
  insertAt(&result, engSlot, frontEnglish);
  append(&result, leftover);
  return result;
}

}  // namespace zg
