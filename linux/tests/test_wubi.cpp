// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面五笔 86 核心逻辑单元测试：方案分类、配置持久化、五笔补丁、按键、预编辑、装配与共享表隔离。
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <set>
#include <string>
#include <vector>

#include "core/auto_sync.h"
#include "core/fuzzy.h"
#include "core/keys.h"
#include "core/literals.h"
#include "core/paths.h"
#include "core/pipeline.h"
#include "core/quick_phrases.h"
#include "core/schema_kind.h"
#include "core/settings.h"
#include "core/syllable.h"
#include "core/user_words.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

void setEnvVar(const char *name, const std::string &value) {
#ifdef _WIN32
  _putenv_s(name, value.c_str());
#else
  if (value.empty()) {
    unsetenv(name);
  } else {
    setenv(name, value.c_str(), 1);
  }
#endif
}

const char *kPureWubiSchema = R"(schema:
  schema_id: zheguang_wubi86
engine:
  processors:
    - ascii_composer
    - speller
  filters:
    - simplifier@emoji
    - simplifier@traditional
    - uniquifier
speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
  max_code_length: 4
  auto_select: true
  auto_clear: max_length
)";

const char *kMixedWubiSchema = R"(schema:
  schema_id: zheguang_wubi86_pinyin
engine:
  processors:
    - ascii_composer
    - speller
  filters:
    - reverse_lookup_filter@wubi_reverse_lookup  # 五笔编码反查
    - simplifier@emoji
    - simplifier@traditional
    - uniquifier
speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
)";

const char *kPinyinSchema = R"(schema:
  schema_id: zheguang_pinyin
speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
  algebra:
    - erase/^xx$/
    - abbrev/^([a-z]).+$/$1/
)";

}  // namespace

int main() {
  namespace fs = std::filesystem;

  // 1. schema_kind 分类与共享表后缀
  {
    check("全拼分类",
          zg::schemaKindOf("zheguang_pinyin") == zg::SchemaKind::FullPinyin);
    check("小鹤双拼分类",
          zg::schemaKindOf("zheguang_flypy") == zg::SchemaKind::DoublePinyin);
    check("自然码分类",
          zg::schemaKindOf("zheguang_ziranma") == zg::SchemaKind::DoublePinyin);
    check("微软双拼分类", zg::schemaKindOf("zheguang_microsoft") ==
                              zg::SchemaKind::DoublePinyin);
    check("纯五笔分类",
          zg::schemaKindOf("zheguang_wubi86") == zg::SchemaKind::WubiPure);
    check("五笔拼音分类", zg::schemaKindOf("zheguang_wubi86_pinyin") ==
                              zg::SchemaKind::WubiPinyin);
    check("未知方案回落全拼",
          zg::schemaKindOf("unknown_schema") == zg::SchemaKind::FullPinyin);

    check("isDoublePinyinSchema",
          zg::isDoublePinyinSchema("zheguang_flypy") &&
              !zg::isDoublePinyinSchema("zheguang_wubi86") &&
              !zg::isDoublePinyinSchema("zheguang_pinyin"));
    check("isWubiSchema",
          zg::isWubiSchema("zheguang_wubi86") &&
              zg::isWubiSchema("zheguang_wubi86_pinyin") &&
              !zg::isWubiSchema("zheguang_pinyin") &&
              !zg::isWubiSchema("zheguang_flypy"));
    check("isPureWubiSchema",
          zg::isPureWubiSchema("zheguang_wubi86") &&
              !zg::isPureWubiSchema("zheguang_wubi86_pinyin"));
    check("isWubiPinyinSchema",
          zg::isWubiPinyinSchema("zheguang_wubi86_pinyin") &&
              !zg::isWubiPinyinSchema("zheguang_wubi86"));
    check("isKnownDesktopSchema 覆盖 6 个桌面方案",
          zg::isKnownDesktopSchema("zheguang_pinyin") &&
              zg::isKnownDesktopSchema("zheguang_flypy") &&
              zg::isKnownDesktopSchema("zheguang_ziranma") &&
              zg::isKnownDesktopSchema("zheguang_microsoft") &&
              zg::isKnownDesktopSchema("zheguang_wubi86") &&
              zg::isKnownDesktopSchema("zheguang_wubi86_pinyin") &&
              !zg::isKnownDesktopSchema("zheguang_t9") &&
              !zg::isKnownDesktopSchema(""));

    check("schemaTableSuffix 全拼",
          zg::schemaTableSuffix("zheguang_pinyin") == "pinyin");
    check("schemaTableSuffix 小鹤",
          zg::schemaTableSuffix("zheguang_flypy") == "flypy");
    check("schemaTableSuffix 自然码",
          zg::schemaTableSuffix("zheguang_ziranma") == "ziranma");
    check("schemaTableSuffix 微软",
          zg::schemaTableSuffix("zheguang_microsoft") == "microsoft");
    check("schemaTableSuffix 纯五笔共用 wubi86",
          zg::schemaTableSuffix("zheguang_wubi86") == "wubi86");
    check("schemaTableSuffix 五笔拼音共用 wubi86",
          zg::schemaTableSuffix("zheguang_wubi86_pinyin") == "wubi86");
  }

  // 2. Settings 五笔配置项默认值、规范化、保存与回读
  const fs::path tmpRoot = fs::temp_directory_path() / "zg_test_wubi";
  std::error_code ec;
  fs::remove_all(tmpRoot, ec);
  fs::create_directories(tmpRoot, ec);
  {
    const fs::path fakeHome = tmpRoot / "home";
    const fs::path fakeCfg = tmpRoot / "xdg_config";
    fs::create_directories(fakeHome, ec);
    fs::create_directories(fakeCfg, ec);
    setEnvVar("ZHEGUANG_HOME", zg::pathToUtf8(fakeHome));
    setEnvVar("XDG_CONFIG_HOME", zg::pathToUtf8(fakeCfg));

    check("normalizeWubiAutoClear 合法值",
          zg::normalizeWubiAutoClear("max_length") == "max_length" &&
              zg::normalizeWubiAutoClear("AUTO") == "auto" &&
              zg::normalizeWubiAutoClear(" manual ") == "manual");
    check("normalizeWubiAutoClear 非法值回落 max_length",
          zg::normalizeWubiAutoClear("none") == "max_length" &&
              zg::normalizeWubiAutoClear("") == "max_length");

    zg::Settings defaults = zg::Settings::load();
    check("Settings 默认五笔配置",
          defaults.lastWubiSchema == "zheguang_wubi86" &&
              defaults.wubiAutoSelect == true &&
              defaults.wubiAutoClear == "max_length" &&
              defaults.wubiCodeHint == true &&
              defaults.wubiUserDict == false &&
              defaults.wubiAutoEncode == true &&
              defaults.wubiSingleCharFirst == false &&
              defaults.wubiSemicolonSelect == false);

    // 仅写 schema=zheguang_wubi86_pinyin 时应同步更新 lastWubiSchema
    check("写入精简配置文件",
          zg::writeFile(zg::settingsFilePath(),
                        "schema=zheguang_wubi86_pinyin\n"
                        "wubi_auto_select=false\n"
                        "wubi_auto_clear=auto\n"
                        "wubi_code_hint=false\n"
                        "wubi_user_dict=true\n"
                        "wubi_auto_encode=false\n"
                        "wubi_single_char_first=true\n"
                        "wubi_semicolon_select=true\n"));
    zg::Settings loaded = zg::Settings::load();
    check("schema 同步 lastWubiSchema",
          loaded.schema == "zheguang_wubi86_pinyin" &&
              loaded.lastWubiSchema == "zheguang_wubi86_pinyin");
    check("回读全部 7 个五笔开关",
          !loaded.wubiAutoSelect && loaded.wubiAutoClear == "auto" &&
              !loaded.wubiCodeHint && loaded.wubiUserDict &&
              !loaded.wubiAutoEncode && loaded.wubiSingleCharFirst &&
              loaded.wubiSemicolonSelect);

    // 保存后再次读取保持一致，且切回拼音后仍记住 lastWubiSchema
    loaded.schema = "zheguang_pinyin";
    loaded.wubiAutoClear = "manual";
    check("Settings::save 成功", loaded.save());
    zg::Settings reloaded = zg::Settings::load();
    check("切回拼音后保留 lastWubiSchema 与五笔配置",
          reloaded.schema == "zheguang_pinyin" &&
              reloaded.lastWubiSchema == "zheguang_wubi86_pinyin" &&
              reloaded.wubiAutoClear == "manual" &&
              !reloaded.wubiAutoSelect && reloaded.wubiUserDict &&
              !reloaded.wubiAutoEncode && reloaded.wubiSingleCharFirst &&
              reloaded.wubiSemicolonSelect);

    // 非法 last_wubi_schema 不覆盖合法值
    check("写入非法 last_wubi_schema",
          zg::writeFile(zg::settingsFilePath(),
                        "last_wubi_schema=zheguang_pinyin\n"
                        "wubi_auto_clear=invalid\n"));
    zg::Settings guarded = zg::Settings::load();
    check("非法 last_wubi_schema 保持默认",
          guarded.lastWubiSchema == "zheguang_wubi86" &&
              guarded.wubiAutoClear == "max_length");

    // 共享表创建与 QuickPhraseLookup / auto_sync 接入
    const std::string uDir = zg::userDir();
    zg::ensureWordTables(uDir);
    check("ensureWordTables 创建 3 张 wubi86 共享表",
          fs::exists(zg::utf8Path(uDir + "/custom_phrase_wubi86.txt"), ec) &&
              fs::exists(zg::utf8Path(uDir + "/zheguang_synced_wubi86.txt"),
                         ec) &&
              fs::exists(zg::utf8Path(uDir + "/quick_phrase_wubi86.txt"), ec));

    const auto tablePaths = zg::rimeTablePaths();
    auto hasTableNamed = [&](const std::string &suffix) {
      return std::any_of(tablePaths.begin(), tablePaths.end(),
                         [&](const std::string &p) {
                           return p.size() >= suffix.size() &&
                                  p.compare(p.size() - suffix.size(),
                                            suffix.size(), suffix) == 0;
                         });
    };
    check("rimeTablePaths 监听 3 张 wubi86 表",
          hasTableNamed("custom_phrase_wubi86.txt") &&
              hasTableNamed("zheguang_synced_wubi86.txt") &&
              hasTableNamed("quick_phrase_wubi86.txt"));

    check("写入 quick_phrase_wubi86.txt",
          zg::writeFile(uDir + "/quick_phrase_wubi86.txt",
                        "# Rime table\n#@db_name\tquick_phrase_wubi86\n"
                        "测试地址\tiybf\t1\n"));
    zg::QuickPhraseLookup::instance().reset();
    check("纯五笔命中 quick_phrase_wubi86",
          zg::QuickPhraseLookup::instance().matches("zheguang_wubi86", "iybf",
                                                    "测试地址"));
    check("五笔拼音共享 quick_phrase_wubi86",
          zg::QuickPhraseLookup::instance().matches("zheguang_wubi86_pinyin",
                                                    "iybf", "测试地址"));

    setEnvVar("ZHEGUANG_HOME", "");
    setEnvVar("XDG_CONFIG_HOME", "");
  }

  // 3. writeWubiSchemaPatches 与 parseEngineFilters
  {
    const auto pureFilters = zg::parseEngineFilters(kPureWubiSchema);
    check("parseEngineFilters 纯五笔 3 条",
          pureFilters == std::vector<std::string>{"simplifier@emoji",
                                                  "simplifier@traditional",
                                                  "uniquifier"});
    const auto mixedFilters = zg::parseEngineFilters(kMixedWubiSchema);
    check("parseEngineFilters 五笔拼音 4 条且去掉行尾注释",
          mixedFilters ==
              std::vector<std::string>{
                  "reverse_lookup_filter@wubi_reverse_lookup",
                  "simplifier@emoji", "simplifier@traditional", "uniquifier"});

    zg::Settings s;
    check("全默认时纯五笔不产补丁",
          zg::wubiSchemaPatch("zheguang_wubi86", pureFilters, s).empty());
    check("全默认时五笔拼音不产补丁",
          zg::wubiSchemaPatch("zheguang_wubi86_pinyin", mixedFilters, s)
              .empty());
    check("拼音方案不走五笔补丁",
          zg::wubiSchemaPatch("zheguang_pinyin", pureFilters, s).empty());

    s.wubiAutoSelect = false;
    const std::string pureAutoSelectOff =
        zg::wubiSchemaPatch("zheguang_wubi86", pureFilters, s);
    const std::string mixedAutoSelectOff =
        zg::wubiSchemaPatch("zheguang_wubi86_pinyin", mixedFilters, s);
    check("关闭四码自动上屏仅影响纯五笔",
          pureAutoSelectOff.find("speller/auto_select: false") !=
                  std::string::npos &&
              mixedAutoSelectOff.empty());

    s.wubiAutoClear = "auto";
    s.wubiUserDict = true;
    s.wubiAutoEncode = false;
    s.wubiSingleCharFirst = true;

    const std::string purePatch =
        zg::wubiSchemaPatch("zheguang_wubi86", pureFilters, s);
    const std::string mixedPatch =
        zg::wubiSchemaPatch("zheguang_wubi86_pinyin", mixedFilters, s);
    check("纯五笔完整补丁字段齐全",
          purePatch.find("speller/auto_select: false") != std::string::npos &&
              purePatch.find("speller/auto_clear: auto") != std::string::npos &&
              purePatch.find("translator/enable_user_dict: true") !=
                  std::string::npos &&
              purePatch.find("translator/enable_encoder: false") !=
                  std::string::npos &&
              purePatch.find("translator/encode_commit_history: false") !=
                  std::string::npos);
    const size_t pureSinglePos = purePatch.find("- single_char_filter");
    const size_t pureEmojiPos = purePatch.find("- simplifier@emoji");
    const size_t pureUniqPos = purePatch.find("- uniquifier");
    check("纯五笔 single_char_filter 插在 simplifier@emoji 与 uniquifier 之前",
          pureSinglePos != std::string::npos &&
              pureEmojiPos != std::string::npos &&
              pureUniqPos != std::string::npos &&
              pureSinglePos < pureEmojiPos && pureEmojiPos < pureUniqPos);

    check("五笔拼音不强设 auto_select/max_code_length 且保留反查过滤器",
          mixedPatch.find("auto_select") == std::string::npos &&
              mixedPatch.find("max_code_length") == std::string::npos &&
              mixedPatch.find("speller/auto_clear: auto") !=
                  std::string::npos &&
              mixedPatch.find("translator/enable_user_dict: true") !=
                  std::string::npos &&
              mixedPatch.find("- reverse_lookup_filter@wubi_reverse_lookup") !=
                  std::string::npos);
    const size_t mixedRevPos =
        mixedPatch.find("- reverse_lookup_filter@wubi_reverse_lookup");
    const size_t mixedSinglePos = mixedPatch.find("- single_char_filter");
    const size_t mixedEmojiPos = mixedPatch.find("- simplifier@emoji");
    const size_t mixedUniqPos = mixedPatch.find("- uniquifier");
    check("五笔拼音 single_char_filter 在 reverse_lookup_filter 与 simplifier@emoji 之间",
          mixedRevPos != std::string::npos &&
              mixedSinglePos != std::string::npos &&
              mixedEmojiPos != std::string::npos &&
              mixedUniqPos != std::string::npos &&
              mixedRevPos < mixedSinglePos && mixedSinglePos < mixedEmojiPos &&
              mixedEmojiPos < mixedUniqPos);

    // 磁盘写入 / 幂等不重写 / 恢复默认删除 / 不干扰拼音补丁
    const fs::path shared = tmpRoot / "shared";
    const fs::path user = tmpRoot / "user";
    fs::create_directories(shared, ec);
    fs::create_directories(user, ec);
    zg::writeFile(zg::pathToUtf8(shared / "zheguang_pinyin.schema.yaml"),
                  kPinyinSchema);
    zg::writeFile(zg::pathToUtf8(shared / "zheguang_wubi86.schema.yaml"),
                  kPureWubiSchema);
    // 先故意不放 mixed schema，确认缺失方案不写孤立补丁
    const auto rOnlyPure = zg::writeWubiSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), s);
    check("缺失基础方案时不写孤立五笔补丁",
          rOnlyPure.written == 1 && rOnlyPure.anyChanged &&
              fs::exists(user / "zheguang_wubi86.custom.yaml", ec) &&
              !fs::exists(user / "zheguang_wubi86_pinyin.custom.yaml", ec) &&
              !fs::exists(user / "zheguang_pinyin.custom.yaml", ec));

    zg::writeFile(zg::pathToUtf8(shared / "zheguang_wubi86_pinyin.schema.yaml"),
                  kMixedWubiSchema);
    const auto rBoth = zg::writeWubiSchemaPatches(zg::pathToUtf8(shared),
                                                  zg::pathToUtf8(user), s);
    check("两个五笔方案均写出补丁",
          rBoth.written == 2 && rBoth.anyChanged &&
              fs::exists(user / "zheguang_wubi86_pinyin.custom.yaml", ec));

    const auto rIdempotent = zg::writeWubiSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), s);
    check("无改动再次写入不触发 anyChanged",
          rIdempotent.written == 2 && !rIdempotent.anyChanged &&
              !rIdempotent.anyDeleted);

    // 确认拼音 writeSchemaPatches 绝不删五笔 custom.yaml
    const auto rPinyin = zg::writeSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), {}, std::nullopt,
        zg::SchemaAbbrevOptions{true, false});
    check("拼音 writeSchemaPatches 不碰五笔 custom.yaml",
          rPinyin.written == 0 &&
              fs::exists(user / "zheguang_wubi86.custom.yaml", ec) &&
              fs::exists(user / "zheguang_wubi86_pinyin.custom.yaml", ec));

    zg::Settings resetSettings;
    const auto rDelete = zg::writeWubiSchemaPatches(
        zg::pathToUtf8(shared), zg::pathToUtf8(user), resetSettings);
    check("恢复默认后删掉全部五笔补丁",
          rDelete.written == 0 && rDelete.anyDeleted && rDelete.anyChanged &&
              !fs::exists(user / "zheguang_wubi86.custom.yaml", ec) &&
              !fs::exists(user / "zheguang_wubi86_pinyin.custom.yaml", ec));
  }

  // 4. keys.cpp 五笔按键行为
  {
    zg::KeyInput space;
    space.kind = zg::KeyKind::Space;
    space.composing = true;
    space.hasCandidates = false;
    space.clearOnEmptySpace = true;
    check("五笔空码按空格清屏",
          zg::decideKey(space).action == zg::KeyAction::ClearComposition);

    zg::KeyInput semi;
    semi.kind = zg::KeyKind::Punctuation;
    semi.sym = ';';
    semi.composing = true;
    semi.hasCandidates = true;
    semi.semicolonSelectSecond = true;
    semi.pageCandidateCount = -1;
    auto semiLegacy = zg::decideKey(semi);
    check("分号选重在 pageCandidateCount=-1 时选第2格",
          semiLegacy.action == zg::KeyAction::SelectSlot &&
              semiLegacy.slot == 1);
    semi.pageCandidateCount = 1;
    check("分号选重在仅1条候选时回落标点",
          zg::decideKey(semi).action == zg::KeyAction::Punctuation);

    zg::KeyInput quote;
    quote.kind = zg::KeyKind::Punctuation;
    quote.sym = '\'';
    quote.composing = true;
    quote.hasCandidates = true;
    quote.apostropheSelectThird = true;
    quote.apostropheInCode = true;
    quote.pageCandidateCount = 3;
    auto q3 = zg::decideKey(quote);
    check("引号选重在>=3条候选时选第3格",
          q3.action == zg::KeyAction::SelectSlot && q3.slot == 2);
    quote.pageCandidateCount = 2;
    check("混输模式引号在<3条候选且 apostropheInCode=true 时进编码",
          zg::decideKey(quote).action == zg::KeyAction::Compose);
    quote.apostropheInCode = false;
    check("纯五笔模式引号在<3条候选时走标点",
          zg::decideKey(quote).action == zg::KeyAction::Punctuation);
  }

  // 5. formatWubiPreedit 与 splitByLiterals(rawTailOnly=true)
  {
    check("formatWubiPreedit 保留原码不插撇号",
          zg::formatWubiPreedit("ggll", "ggll") == "ggll");
    check("formatWubiPreedit 空预编辑回落 input",
          zg::formatWubiPreedit("", "wwtt") == "wwtt");
    check("formatWubiPreedit 保留部分已选汉字",
          zg::formatWubiPreedit("五笔ggll", "ggll") == "五笔ggll");
    check("splitByLiterals rawTailOnly 直接尾接",
          zg::splitByLiterals("中国", "khl", {{1, "A"}, {2, "B"}}, false,
                              true) == "中国AB");
  }

  // 6. pipeline assembleWubi：零长度裁剪、零同音重排、零纠错探针、保留表情/屏蔽/退格后移
  {
    zg::Candidates raw = {
        zg::Candidate{"中华人民共和国", "ll", 0},
        zg::Candidate{"中国", "kh", 1},
        zg::Candidate{"🇨🇳", "", 2},
        zg::Candidate{"中", "k", 3},
        zg::Candidate{"禁止词", "ss", 4},
    };
    zg::AssembleOptions opts;
    opts.schema = "zheguang_wubi86";
    opts.correction = true;
    opts.blocked = {"禁止词"};
    opts.demoted = {"中华人民共和国"};
    bool demotedApplied = false;
    opts.demotedApplied = &demotedApplied;
    opts.enableSmartHelpers = true;
    opts.editorContext = "12+34";
    zg::CandidateEvidenceList evidences;
    zg::RerankTrace trace;
    opts.evidencesOut = &evidences;
    opts.rerankTraceOut = &trace;
    int probeCalls = 0;
    zg::ProbeFn probe = [&](const std::string &) {
      ++probeCalls;
      return zg::Candidates{zg::Candidate{"误纠词", "err", -1}};
    };

    const zg::Candidates out = zg::assemble(raw, "gg", opts, probe);
    check("五笔装配零纠错探针调用", probeCalls == 0);
    check("五笔装配触发退格后移", demotedApplied);
    check("五笔装配保留四字以上长词且顺序正确、屏蔽词已过滤、表情仍紧跟中国",
          out.size() == 4 && out[0].text == "中国" && out[1].text == "🇨🇳" &&
              out[2].text == "中华人民共和国" && out[3].text == "中");
    check("五笔装配 1-4 码纯字母不插入算式智能助手",
          std::none_of(out.begin(), out.end(), [](const zg::Candidate &c) {
            return c.text.find("46") != std::string::npos;
          }));
    check("五笔装配填充 evidencesOut 与 rerankTraceOut",
          evidences.size() == out.size() && trace.rerankKind == "wubi" &&
              trace.modelResult == "skipped");

    // 五笔常见不同字数重码（如 办理[2] 与 输[1]）：退格后移跨字数顺延生效
    {
      const zg::Candidates mixedLenRaw = {
          zg::Candidate{"办理", "", 0},
          zg::Candidate{"输", "", 1},
      };
      zg::AssembleOptions demoteOpts;
      demoteOpts.schema = "zheguang_wubi86";
      demoteOpts.demoted = {"办理"};
      bool applied = false;
      demoteOpts.demotedApplied = &applied;
      const zg::Candidates demoteOut =
          zg::assemble(mixedLenRaw, "lwgj", demoteOpts, probe);
      check("五笔跨字数重码退格后移把单字输提到首位",
            applied && demoteOut.size() == 2 && demoteOut[0].text == "输" &&
                demoteOut[1].text == "办理");
    }

    // 含非字母算式输入时仍允许槽位 #2 智能助手，绝不抢占槽位 #1
    zg::AssembleOptions helperOpts;
    helperOpts.schema = "zheguang_wubi86_pinyin";
    helperOpts.enableSmartHelpers = true;
    const zg::Candidates calcRaw = {zg::Candidate{"原候选", "", 0}};
    const zg::Candidates calcOut =
        zg::assemble(calcRaw, "12+34", helperOpts, probe);
    check("非字母算式输入允许槽位 #2 算式助手且不抢首位",
          calcOut.size() >= 2 && calcOut[0].text == "原候选" &&
              calcOut[1].text == "=46");
  }

  // 7. UserWords 五笔隔离：绝不建索引、不查置顶、不学习污染
  {
    auto &uw = zg::UserWords::instance();
    uw.reset();
    uw.upsert("中国", "zhong guo", 5, false, true);
    uw.prepareIndex("zheguang_wubi86");
    uw.prepareIndex("zheguang_wubi86_pinyin");
    check("UserWords::priorityEntriesFor 五笔恒空",
          uw.priorityEntriesFor("zhongguo", "zheguang_wubi86").empty() &&
              uw.priorityEntriesFor("zhongguo", "zheguang_wubi86_pinyin")
                  .empty());
    check("UserWords::priorityFor 五笔恒空",
          uw.priorityFor("zhongguo", "zheguang_wubi86").empty());
    check("UserWords::pinyinFor 五笔恒空",
          uw.pinyinFor("中国", "zhongguo", "zheguang_wubi86").empty());
    check("UserWords::learn 五笔拒绝学习",
          !uw.learn("测试", "iybf", "zheguang_wubi86", false, false) &&
              !uw.learn("测试", "iybf", "zheguang_wubi86_pinyin", false,
                        false) &&
              !uw.contains("测试"));
    check("UserWords::sentenceWordsFor 五笔恒空",
          uw.sentenceWordsFor("zhongguo", "zheguang_wubi86", {}, {}, nullptr)
              .empty());
    uw.reset();
  }

  fs::remove_all(tmpRoot, ec);
  if (failures == 0) {
    std::puts("OK: 桌面五笔 86 核心用例全部通过");
  }
  return failures == 0 ? 0 : 1;
}
