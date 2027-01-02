// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cmath>
#include <cstdio>
#include <fstream>
#include <functional>
#include <iostream>
#include <sstream>
#include <string>
#include <unordered_set>
#include <vector>

#include "core/app_scene.h"
#include "core/candidate_gate.h"
#include "core/contextual_regret.h"
#include "core/han_variant.h"
#include "core/pipeline.h"
#include "core/sentence_guess_engine.h"
#include "core/sentence_guess_scorer.h"
#include "core/session_topic_cache.h"
#include "core/text.h"
#include "core/wordset.h"

namespace {

int g_failures = 0;

void check(const std::string &name, bool ok, const std::string &detail = {}) {
  if (!ok) {
    ++g_failures;
    std::fprintf(stderr, "FAIL: %s%s%s\n", name.c_str(),
                 detail.empty() ? "" : " — ", detail.c_str());
  }
}

std::string replaceLiteralNewline(const std::string &s) {
  std::string out;
  out.reserve(s.size());
  for (size_t i = 0; i < s.size(); ++i) {
    if (s[i] == '\\' && i + 1 < s.size() && s[i + 1] == 'n') {
      out.push_back('\n');
      ++i;
    } else {
      out.push_back(s[i]);
    }
  }
  return out;
}

zg::CandidateSource parseSource(const std::string &name) {
  if (name == "rime_dictionary") return zg::CandidateSource::RimeDictionary;
  if (name == "rime_lattice") return zg::CandidateSource::RimeLattice;
  if (name == "rime_corrected") return zg::CandidateSource::RimeCorrected;
  if (name == "user_pinned") return zg::CandidateSource::UserPinned;
  if (name == "user_learned") return zg::CandidateSource::UserLearned;
  if (name == "quick_phrase") return zg::CandidateSource::QuickPhrase;
  if (name == "association_completion") return zg::CandidateSource::AssociationCompletion;
  return zg::CandidateSource::RimeLattice;
}

void parseGateSpec(const std::string &spec, zg::Candidates &cands,
                   zg::CandidateEvidenceList &evs) {
  cands.clear();
  evs.clear();
  const auto items = zg::splitKeepEmpty(spec, '|');
  for (size_t idx = 0; idx < items.size(); ++idx) {
    const auto p = zg::splitKeepEmpty(items[idx], ',');
    if (p.size() < 9) continue;
    zg::CandidateEvidence ev;
    ev.text = p[0];
    ev.spelling = p[1];
    ev.originalIndex = static_cast<int>(idx);
    ev.source = parseSource(p[2]);
    ev.coversWholeInput = (p[3] == "1");
    ev.corrected = (p[4] == "1");
    ev.trustedDictionaryHit = (p[5] == "1");
    ev.dictionaryWeight = static_cast<uint64_t>(std::stoull(p[6]));
    ev.userPinned = (p[7] == "1");
    ev.userLearned = (p[8] == "1");
    ev.completion = (ev.source == zg::CandidateSource::AssociationCompletion);

    zg::Candidate c;
    c.text = ev.text;
    c.comment = ev.spelling;
    c.index = static_cast<int>(idx + 100);  // non-trivial original Rime index
    c.corrected = ev.corrected;
    c.source = ev.source;
    c.coversWholeInput = ev.coversWholeInput;
    c.trustedDictionaryHit = ev.trustedDictionaryHit;
    c.dictionaryWeight = ev.dictionaryWeight;
    c.userPinned = ev.userPinned;
    c.userLearned = ev.userLearned;
    c.completion = ev.completion;

    cands.push_back(std::move(c));
    evs.push_back(std::move(ev));
  }
}

std::string joinTexts(const zg::Candidates &cands) {
  std::string out;
  for (size_t i = 0; i < cands.size(); ++i) {
    if (i) out.push_back('|');
    out += cands[i].text;
  }
  return out;
}

bool isCommonHanChar(const std::string &ch) {
  const uint32_t cp = zg::utf8Codepoint(ch);
  return cp >= 0x4E00 && cp <= 0x9FFF;
}

void testSharedGateFixtures() {
  const std::string path =
      std::string(ZG_TEST_DIR) + "/../../eval/fixtures/candidate_gate_cases.tsv";
  std::ifstream in(path);
  check("打开 candidate_gate_cases.tsv", in.is_open(), path);
  if (!in.is_open()) return;

  const std::unordered_set<std::string> protectedWords = {"我的地址"};
  std::string line;
  int checked = 0;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#' || zg::startsWith(line, "id\t")) continue;
    const auto f = zg::splitKeepEmpty(line, '\t');
    if (f.size() < 10) continue;
    const std::string &id = f[0];
    const std::string &context = f[1];
    const std::string &reading = f[2];
    const std::string &spec = f[3];
    const std::string &scoresSpec = f[4];
    const bool expectCalled = (f[5] == "true");
    const bool expectLockTop = (f[6] == "true");
    const bool expectAllowComp = (f[7] == "true");
    const std::string &expectOrder = f[8];
    const std::string &expectResult = f[9];

    zg::Candidates cands;
    zg::CandidateEvidenceList evs;
    parseGateSpec(spec, cands, evs);

    const auto decision = zg::evaluateCandidateGate(
        evs, context, reading, protectedWords, isCommonHanChar);
    check(id + " lockTopSlot", decision.lockTopSlot == expectLockTop);
    check(id + " allowCompletions", decision.allowCompletions == expectAllowComp);

    bool called = false;
    auto scoreFn = [&](const std::string &,
                       const std::vector<std::string> &batch) -> std::vector<float> {
      called = true;
      if (scoresSpec == "null") return {};
      if (scoresSpec == "mismatch") {
        return std::vector<float>(batch.size() + 1, -1.0f);
      }
      if (scoresSpec == "nan") {
        return std::vector<float>(batch.size(), std::numeric_limits<float>::quiet_NaN());
      }
      std::vector<float> vals;
      for (const auto &tok : zg::splitKeepEmpty(scoresSpec, ',')) {
        if (!tok.empty()) vals.push_back(std::stof(tok));
      }
      return vals;
    };

    const zg::RerankTrace trace = zg::rerankCandidatesWithGate(
        cands, evs, context, reading, zg::RerankMode::CoordinatedV1, scoreFn,
        protectedWords, isCommonHanChar);
    check(id + " modelCalled", called == expectCalled && trace.modelCalled == expectCalled);
    const std::string gotOrder = joinTexts(cands);
    check(id + " order", gotOrder == expectOrder,
          "expected=" + expectOrder + " got=" + gotOrder);
    check(id + " result", trace.modelResult == expectResult,
          "expected=" + expectResult + " got=" + trace.modelResult);
    ++checked;
  }
  check("candidate_gate_cases.tsv 条数 >= 15", checked >= 15,
        "checked=" + std::to_string(checked));
}

void testSharedContextFixtures() {
  const std::string path =
      std::string(ZG_TEST_DIR) + "/../../eval/fixtures/context_cases.tsv";
  std::ifstream in(path);
  check("打开 context_cases.tsv", in.is_open(), path);
  if (!in.is_open()) return;

  std::string line;
  int checked = 0;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#' || zg::startsWith(line, "id\t")) continue;
    const auto f = zg::splitKeepEmpty(line, '\t');
    if (f.size() < 8) continue;
    const std::string &id = f[0];
    const std::string editor = replaceLiteralNewline(f[1]);
    const std::string recent = replaceLiteralNewline(f[2]);
    const std::string picked = replaceLiteralNewline(f[3]);
    const bool isPrivate = (f[4] == "1");
    const bool noPersonal = (f[5] == "1");
    const size_t maxChars = static_cast<size_t>(std::stoul(f[6]));
    const std::string &expected = f[7];

    const std::string actual = zg::extractContextForReranker(
        editor, recent, picked, isPrivate, noPersonal, maxChars);
    check("context " + id, actual == expected,
          "expected=" + expected + " got=" + actual);
    ++checked;
  }
  check("context_cases.tsv 条数 >= 15", checked >= 15,
        "checked=" + std::to_string(checked));
}

void testCoreInvariantsAndBmpOov() {
  // BMP 词表外字符（囧）
  auto vocabFilter = [](const std::string &ch) { return ch != "囧"; };
  check("BMP OOV 囧 被拒绝", !zg::isEligibleCandidateText("囧", {}, vocabFilter));
  check("BMP 正常字 与 通过", zg::isEligibleCandidateText("与", {}, vocabFilter));

  // 全拼 / 双拼 / 微软双拼(;) 完整覆盖
  check("全拼完整覆盖", zg::candidateCoversWholeInput("你好", "ni hao", "nihao", false, "zheguang_pinyin"));
  check("全拼前缀不覆盖", !zg::candidateCoversWholeInput("你", "ni", "nihao", false, "zheguang_pinyin"));
  check("小鹤双拼完整覆盖", zg::candidateCoversWholeInput("你好", "ni hao", "nihc", true, "zheguang_flypy"));
  check("微软双拼分号完整覆盖", zg::candidateCoversWholeInput("明天", "ming tian", "m;tm", true, "zheguang_microsoft"));
  check("纠错候选 consumedKeys 精确覆盖",
        zg::candidateCoversWholeInput("你好", "ni hao", "nihaoo", false, "zheguang_pinyin", true, 6));
  check("纠错候选 consumedKeys 不完整",
        !zg::candidateCoversWholeInput("你", "ni", "nihaoo", false, "zheguang_pinyin", true, 2));

  // BaselineRime & MsimeOff 不调用模型
  {
    zg::Candidates cands;
    zg::CandidateEvidenceList evs;
    parseGateSpec("实施,shi'shi,rime_lattice,1,0,0,0,0,0|试试,shi'shi,rime_lattice,1,0,0,0,0,0", cands, evs);
    for (auto mode : {zg::RerankMode::BaselineRime, zg::RerankMode::MsimeOff}) {
      bool called = false;
      const auto tr = zg::rerankCandidatesWithGate(
          cands, evs, "我来", "shi'shi", mode,
          [&](const std::string &, const std::vector<std::string> &) {
            called = true;
            return std::vector<float>{-5.0f, -1.0f};
          });
      check(std::string(zg::rerankModeName(mode)) + " 跳过模型",
            !called && !tr.modelCalled && tr.modelResult == "skipped" &&
                joinTexts(cands) == "实施|试试");
    }
  }

  // Candidate.index 随换位保持指向原 Rime 候选
  {
    zg::Candidates raw;
    zg::Candidate c0;
    c0.text = "实施";
    c0.comment = "shi shi";
    c0.index = 7;
    zg::Candidate c1;
    c1.text = "事实";
    c1.comment = "shi shi";
    c1.index = 19;
    zg::Candidate c2;
    c2.text = "试试";
    c2.comment = "shi shi";
    c2.index = 42;
    raw = {c0, c1, c2};

    zg::AssembleOptions opts;
    opts.precedingContext = "我来";
    opts.correction = false;
    opts.rerankMode = zg::RerankMode::CoordinatedV1;
    opts.customRerankerFn = [](const std::string &, const std::vector<std::string> &texts) {
      std::vector<float> s;
      for (const auto &t : texts) {
        s.push_back(t == "试试" ? -1.0f : (t == "实施" ? -5.0f : -6.0f));
      }
      return s;
    };
    zg::RerankTrace tr;
    zg::CandidateEvidenceList evOut;
    opts.rerankTraceOut = &tr;
    opts.evidencesOut = &evOut;
    // 确保 WordSet 未误把测试词标成可信命中时允许首位重排；
    // 若已加载真实词库且 "实施" 命中，则首位锁定而 "试试" 仍须提至第 2 位且保留原 index=42
    const auto out = zg::assemble(raw, "shishi", opts, [](const std::string &) {
      return zg::Candidates{};
    });
    check("assemble 返回长度不变", out.size() == 3 && evOut.size() == 3);
    bool indexOk = true;
    for (const auto &item : out) {
      if (item.text == "实施" && item.index != 7) indexOk = false;
      if (item.text == "事实" && item.index != 19) indexOk = false;
      if (item.text == "试试" && item.index != 42) indexOk = false;
    }
    check("重排后 Candidate.index 仍绑定原 Rime 候选", indexOk);
  }

  // insertGuessCandidate 二号位逻辑不变
  {
    zg::Candidates base = {
        {"我的电脑花了", "wo de dian nao hua le", 0},
        {"我的电脑", "wo de dian nao", 1},
        {"我的电脑坏了", "wo de dian nao huai le", 2},
    };
    const auto updated = zg::insertGuessCandidate(base, "我的电脑坏了");
    check("insertGuessCandidate 置入二号位并去重",
          updated.size() == 3 && updated[0].text == "我的电脑花了" &&
              updated[1].text == "我的电脑坏了" && updated[1].guessed &&
              updated[2].text == "我的电脑");
  }
}

void testRealRerankerModel() {
  const std::string assetsRoot =
      std::string(ZG_TEST_DIR) + "/../../engine-handwriting/src/main/assets";
  if (!zg::OnnxSentenceGuessRunner::compiledWithOrt()) {
    std::puts("SKIP: 未编译 ORT C API，跳过真实模型测试");
    return;
  }
  const bool loaded = zg::OnnxSentenceGuessRunner::loadBundledReranker(assetsRoot);
  check("加载随包 lm_step.ort 重排模型", loaded, assetsRoot);
  if (!loaded) return;

  const std::vector<std::string> words = {"实施", "事实", "试试"};
  const std::vector<std::string> ctxList = {
      "",
      "我们要认真地尊重",
      "刚才讨论了实验结果我们现在应该尊重",
      "进展大家一致认为在汇报之前一定要认真核对数据确保每一个结论都符合",
      "非常好我们去了海边的咖啡店一边看着远处的海浪一边讨论新版本的设计方案大家最后一致同意在正式发布前先把测试做好认真核对并且始终尊重",
  };
  for (const auto &ctx : ctxList) {
    int64_t latUs = 0;
    bool hit = false;
    const auto scores =
        zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx, words, &latUs, &hit);
    bool finite = scores.size() == words.size();
    for (float v : scores) {
      if (!std::isfinite(v)) finite = false;
    }
    check("真实模型打分 ctxLen=" + std::to_string(zg::utf8Length(ctx)),
          finite && !hit);
  }
  // 再次同批调用应命中线程局部缓存
  int64_t hitLatUs = 0;
  bool hit = false;
  const auto cached = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(
      ctxList.back(), words, &hitLatUs, &hit);
  check("真实模型同批重复调用命中缓存", cached.size() == words.size() && hit);

  // 词表外字符（𠀀）应安全返回空分且 isTextInRerankerVocab 为 false
  check("isTextInRerankerVocab 识别 𠀀 为 OOV",
        !zg::OnnxSentenceGuessRunner::isTextInRerankerVocab("𠀀"));
  const auto oovScores =
      zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates("这是", {"𠀀", "与", "于"});
  check("真实模型遇 OOV 字符返回空结果", oovScores.empty());

  // KV Cache 数值一致性校验（exact multi / exact 1-char / incremental / shrink / switch）
  const std::string ctx16 = "才讨论了实验结果我们现在应该尊重";
  const std::string ctx20 = "才讨论了实验结果我们现在应该尊重并且认真";
  const std::string ctx32 = "进展大家一致认为在汇报之前一定要认真核对数据确保每一个结论都符合";
  const std::string ctx64 = "非常好我们去了海边的咖啡店一边看着远处的海浪一边讨论新版本的设计方案大家最后一致同意在正式发布前先把测试做好认真核对并且始终尊重";
  const std::string ctxSwitch = "今天晚上打算和朋友去吃火锅顺便看电影";
  const std::vector<std::string> multiWords = {"实施", "事实", "试试"};
  const std::vector<std::string> singleWords = {"是", "时", "事", "十"};

  auto runUncached = [&](const std::string &ctx, const std::vector<std::string> &w) {
    zg::OnnxSentenceGuessRunner::setRerankerKvCacheEnabled(false);
    auto s = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx, w);
    zg::OnnxSentenceGuessRunner::setRerankerKvCacheEnabled(true);
    return s;
  };
  auto checkClose = [&](const std::string &label,
                        const std::vector<float> &a,
                        const std::vector<float> &b) {
    if (a.size() != b.size() || a.empty()) {
      check(label + " size match", false,
            "a=" + std::to_string(a.size()) + " b=" + std::to_string(b.size()));
      return;
    }
    float maxDiff = 0.0f;
    size_t bestA = 0, bestB = 0;
    for (size_t i = 0; i < a.size(); ++i) {
      maxDiff = std::max(maxDiff, std::fabs(a[i] - b[i]));
      if (a[i] > a[bestA]) bestA = i;
      if (b[i] > b[bestB]) bestB = i;
    }
    // lm_step.ort uses DynamicQuantizeLinear (UINT8): excluding cached BOS/context tokens shifts
    // per-tensor activation scale slightly (~0.05-0.25), while preserving exact argmax & ordering.
    check(label + " argmax match & maxDiff<0.35", bestA == bestB && maxDiff < 0.35f,
          "bestA=" + std::to_string(bestA) + " bestB=" + std::to_string(bestB) +
              " maxDiff=" + std::to_string(maxDiff));
  };

  // Precompute ground truth (uncached)
  const auto gt64Multi = runUncached(ctx64, multiWords);
  const auto gt64Single = runUncached(ctx64, singleWords);
  const auto gt16Multi = runUncached(ctx16, multiWords);
  const auto gt20Multi = runUncached(ctx20, multiWords);
  const auto gt32Multi = runUncached(ctx32, multiWords);
  const auto gtSwitchMulti = runUncached(ctxSwitch, multiWords);

  zg::OnnxSentenceGuessRunner::clearRerankerKvCache();
  // 1) Prefill ctx64 multi, then hit exact ctx64 with different candidate order (bypass thread_local batch cache!)
  zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, {"试试", "事实", "实施"});
  const auto c64Multi = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, multiWords);
  checkClose("KV exact hit 64ch multi", gt64Multi, c64Multi);

  // 2) Exact ctx64 hit with 1-char candidates (newCtx=1, P=0)
  const auto c64Single = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, singleWords);
  checkClose("KV exact hit 64ch 1-char", gt64Single, c64Single);

  // 3) Incremental growth: 16 -> 20 -> 32 -> 64
  zg::OnnxSentenceGuessRunner::clearRerankerKvCache();
  checkClose("KV inc 16ch", gt16Multi, zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx16, multiWords));
  checkClose("KV inc 20ch", gt20Multi, zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx20, multiWords));
  checkClose("KV inc 32ch", gt32Multi, zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx32, multiWords));
  checkClose("KV inc 64ch", gt64Multi, zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, multiWords));

  // 4) Backspace shrink: 64 -> 32 (common prefix differs or shrinks)
  checkClose("KV shrink 64->32", gt32Multi, zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx32, multiWords));

  // 5) Sentence switch
  checkClose("KV switch", gtSwitchMulti, zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctxSwitch, multiWords));

  // 6) Quick 64-char timing printout (uncached vs cached hit vs +2 char append)
  const std::string ctx64Plus2 = ctx64 + "事实";  // sliding window still 64 chars
  int64_t tUncached = 0, tCached = 0, tInc = 0;
  zg::OnnxSentenceGuessRunner::setRerankerKvCacheEnabled(false);
  zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, {"试试", "事实"}, &tUncached);
  zg::OnnxSentenceGuessRunner::setRerankerKvCacheEnabled(true);
  zg::OnnxSentenceGuessRunner::clearRerankerKvCache();
  zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, multiWords);
  zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64, {"试试", "事实"}, &tCached);
  zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(ctx64Plus2, {"试试", "事实"}, &tInc);
  std::printf("KV_TIMING_64CH uncached_us=%lld cached_hit_us=%lld slide2_us=%lld\n",
              static_cast<long long>(tUncached), static_cast<long long>(tCached),
              static_cast<long long>(tInc));
  // 步长 16 字 KV-Cache 淘汰应把 slide2_us 压到显著低于 uncached（目标 <= 8ms 或 <= 0.6x uncached）
  check("步长 16 字 KV-Cache 显著加速 slide2",
        tInc < tUncached * 6 / 10 || tInc <= 8000,
        "uncached=" + std::to_string(tUncached) + " slide2=" + std::to_string(tInc));

  // 7) 真实 lm_step.ort 双向右文重排测试：同音词在右侧上下文约束下区分胜出
  {
    const auto sNoRight = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(
        "请", {"提交", "提焦"}, nullptr, nullptr, "");
    const auto sWithRight = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(
        "请", {"提交", "提焦"}, nullptr, nullptr, "代码");
    check("双向右文打分返回有效分值且正确偏好 提交+代码",
          sNoRight.size() == 2 && sWithRight.size() == 2 &&
              std::isfinite(sWithRight[0]) && std::isfinite(sWithRight[1]) &&
              sWithRight[0] > sWithRight[1]);
    const auto sRightFile = zg::OnnxSentenceGuessRunner::rankOrdinaryCandidates(
        "正在", {"打开", "打凯"}, nullptr, nullptr, "文件");
    check("右文 文件 助推 打开 胜出",
          sRightFile.size() == 2 && sRightFile[0] > sRightFile[1]);
  }

  // 8) 真实 lm_step.ort + 词典端到端整句精修与正反问噪声沉降校验
  {
    const std::string dictPath =
        std::string(ZG_TEST_DIR) +
        "/../../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml";
    const std::string dictBuf = zg::readTextFile(dictPath);
    if (!dictBuf.empty()) {
      zg::WordSet::instance().loadFromBuffer(dictBuf);
      zg::CharReadings::instance().loadFromDictBuffer(dictBuf);
    }
    check("真实词典与读音表已加载",
          zg::WordSet::instance().loaded() && zg::CharReadings::instance().loaded());

    auto makeOpts = [](const std::string &ctx = {}, bool dp = false) {
      zg::AssembleOptions opts;
      opts.editorContext = ctx;
      opts.doublePinyin = dp;
      opts.schema = dp ? "zheguang_flypy" : "zheguang_pinyin";
      opts.correction = false;
      opts.enableSmartHelpers = false;
      opts.allowZeroContextNBest = true;
      return opts;
    };

    // 8a) 4 字词边界孤字救援：这些候选完全不同顺 -> 这些候选完全不通顺（真实模型）
    {
      zg::Candidates raw = {
          {"这些候选完全不同顺", "zhe xie hou xuan wan quan bu tong shun", 0},
          {"这些候选完全不通顺", "zhe xie hou xuan wan quan bu tong shun", 1},
          {"这些候选完全不同瞬", "zhe xie hou xuan wan quan bu tong shun", 2},
          {"这些", "zhe xie", 3},
      };
      const auto out = zg::assemble(
          raw, "zhexiehouxuanwanquanbutongshun", makeOpts(), {});
      check("真实模型：这些候选完全不同顺 精修为 这些候选完全不通顺",
            !out.empty() && out.front().text == "这些候选完全不通顺",
            joinTexts(out));
    }

    // 8b) 负对照：这些候选完全不同意 保持不动
    {
      zg::Candidates raw = {
          {"这些候选完全不同意", "zhe xie hou xuan wan quan bu tong yi", 0},
          {"这些", "zhe xie", 1},
      };
      const auto out = zg::assemble(
          raw, "zhexiehouxuanwanquanbutongyi", makeOpts(), {});
      check("真实模型：合法句 这些候选完全不同意 保持首位不变",
            !out.empty() && out.front().text == "这些候选完全不同意",
            joinTexts(out));
    }

    // 8c) 非空上文正反问保护与噪声沉降：ctx=到底 qubuquxiao -> 取不取消，去不去小 沉降到前缀后
    {
      zg::Candidates raw = {
          {"去不去小", "qu bu qu xiao", 0},
          {"去不去笑", "qu bu qu xiao", 1},
          {"去不去", "qu bu qu", 2},
          {"去", "qu", 3},
      };
      const auto out = zg::assemble(raw, "qubuquxiao", makeOpts("到底"), {});
      check("真实模型：ctx=到底 qubuquxiao 首位 取不取消 且 去不去小 沉降到前缀后",
            out.size() >= 2 && out[0].text == "取不取消" && out[1].text == "去不去",
            joinTexts(out));
    }

    // 8d) 非空上文异字 X部+AB：ctx=这个 mmbummfw -> 免不免费，面部免费 / 棉布免费 沉降到前缀后
    {
      zg::Candidates raw = {
          {"面部免费", "mian bu mian fei", 0},
          {"棉布免费", "mian bu mian fei", 1},
          {"面部", "mian bu", 2},
          {"棉布", "mian bu", 3},
      };
      const auto out = zg::assemble(raw, "mmbummfw", makeOpts("这个", true), {});
      check("真实模型：ctx=这个 mmbummfw 首位 免不免费 且 面部免费/棉布免费 沉降到前缀后",
            out.size() >= 2 && out[0].text == "免不免费" && out[1].text == "面部",
            joinTexts(out));
    }

    // 8e) 负对照：ctx=这个 内部内容 保持不动
    {
      zg::Candidates raw = {
          {"内部内容", "nei bu nei rong", 0},
          {"内部", "nei bu", 1},
      };
      const auto out = zg::assemble(raw, "neibuneirong", makeOpts("这个"), {});
      check("真实模型：ctx=这个 内部内容 保持首位不变",
            !out.empty() && out.front().text == "内部内容",
            joinTexts(out));
    }

    // 8f) A不A得B 首尾字不一致：你自己做不作的完 -> 你自己做不做得完
    {
      zg::Candidates raw = {
          {"你自己做不作的完", "ni zi ji zuo bu zuo de wan", 0},
          {"你自己", "ni zi ji", 1},
      };
      const auto out = zg::assemble(
          raw, "nizijizuobuzuodewan", makeOpts(), {});
      check("真实模型：A不A得B 首尾字不一致 你自己做不作的完 -> 你自己做不做得完",
            !out.empty() && out.front().text == "你自己做不做得完",
            joinTexts(out));
    }
  }
}

void testUpgradedDesktopCoreIntelligence() {
  // 1) 三源上下文合并（editorContext + precedingContext + pickedText）与右文提取
  {
    const std::string ctx = zg::extractContextForReranker(
        "我们在讨论新的", "新的架构", "方案");
    check("三源上下文去重合并", ctx == "我们在讨论新的架构方案", ctx);
    const std::string rctx = zg::extractRightContextForReranker("文件。后文");
    check("右文提取遇句号截断", rctx == "文件", rctx);
    check("隐私输入域返回空右文",
          zg::extractRightContextForReranker("文件", true).empty());
  }

  // 2) 跨读音竞争 + 无上文 4+ 字 N-best 整句消歧
  {
    zg::AssembleOptions opts;
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.allowZeroContextNBest = true;
    opts.customRerankerFn = [](const std::string &,
                               const std::vector<std::string> &texts) {
      std::vector<float> s;
      for (const auto &t : texts) {
        s.push_back(t == "今天天气不错" ? -1.5f : -4.2f);
      }
      return s;
    };
    zg::Candidates raw = {
        {"今天天汽不错", "jin tian tian qi bu cuo", 0},
        {"今天天气不错", "jin tian tian qi bu cuo", 1},
    };
    zg::RerankTrace tr;
    opts.rerankTraceOut = &tr;
    const auto out = zg::assemble(raw, "jintiantianqibucuo", opts, {});
    check("无上文 4+ 字 N-best 整句重排选出更流畅句",
          !out.empty() && out.front().text == "今天天气不错" && tr.modelCalled);
  }

  // 3) 1-shot ContextualRegret 在 assemble 中实时生效
  {
    zg::SessionTopicCache::instance().reset();
    zg::ContextualRegret::instance().reset();
    zg::ContextualRegret::instance().recordBackspaceReplace(
        "尊重", "shishi", "实施", "事实");
    zg::AssembleOptions opts;
    opts.editorContext = "我们要尊重";
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.customRerankerFn = [](const std::string &,
                               const std::vector<std::string> &texts) {
      return std::vector<float>(texts.size(), -3.0f);
    };
    zg::Candidates raw = {
        {"实施", "shi shi", 0},
        {"事实", "shi shi", 1},
    };
    const auto out = zg::assemble(raw, "shishi", opts, {});
    check("1-shot ContextualRegret 立即把 事实 推上首位",
          !out.empty() && out.front().text == "事实");
    zg::ContextualRegret::instance().reset();
  }

  // 4) SmartHelpers 接入 pipeline：摆在槽位 #2/#3，绝不抢占槽位 #1
  {
    zg::AssembleOptions opts;
    opts.correction = false;
    opts.enableSmartHelpers = true;
    opts.nowEpochSec = 1781533805;
    zg::Candidates raw = {{"日期", "ri qi", 0}, {"日起", "ri qi", 1}};
    const auto out = zg::assemble(raw, "rq", opts, {});
    check("SmartHelpers 在 rq 下保住槽位 #1 并把日期插入槽位 #2",
          out.size() >= 2 && out[0].text == "日期" &&
              out[1].text.find("年") != std::string::npos);

    const auto mathOut = zg::assemble({}, "128*3", opts, {});
    check("SmartHelpers 算式求值 128*3 -> =384",
          !mathOut.empty() && mathOut[0].text == "=384");
  }

  // 5) 简拼开关：控制 CandidateGate 简拼覆盖判定与双拼 shapeByLength 长度放宽
  {
    check("双拼关闭简拼时 udyx 不覆盖 稍等一下",
          !zg::candidateCoversWholeInput("稍等一下", "shao deng yi xia", "udyx",
                                         true, "zheguang_flypy", false, -1, "",
                                         false));
    check("双拼开启简拼时 udyx 覆盖 稍等一下",
          zg::candidateCoversWholeInput("稍等一下", "shao deng yi xia", "udyx",
                                        true, "zheguang_flypy", false, -1, "",
                                        true));
    check("全拼关闭简拼时 nh 不覆盖 你好",
          !zg::candidateCoversWholeInput("你好", "ni hao", "nh", false,
                                         "zheguang_pinyin", false, -1, "",
                                         false));
    check("全拼开启简拼时 nh 覆盖 你好",
          zg::candidateCoversWholeInput("你好", "ni hao", "nh", false,
                                        "zheguang_pinyin", false, -1, "",
                                        true));
    check("全拼开启简拼时 smsh 覆盖 什么时候",
          zg::candidateCoversWholeInput("什么时候", "shen me shi hou", "smsh",
                                        false, "zheguang_pinyin", false, -1, "",
                                        true));

    // 双拼下 raw 含 4 字简拼词 + 3 条 2 字词：
    // enableAbbreviation=false 时不放宽 shapeExpected，2 字词排前且 稍等一下 coversWholeInput=false；
    // enableAbbreviation=true 时放宽到 4 字，稍等一下 保持首位且 coversWholeInput=true。
    const zg::Candidates dpRaw = {
        {"稍等一下", "shao deng yi xia", 0},
        {"是的", "shi de", 1},
        {"数的", "shu de", 2},
        {"树的", "shu de", 3},
    };
    {
      zg::AssembleOptions optsOff;
      optsOff.doublePinyin = true;
      optsOff.enableAbbreviation = false;
      optsOff.schema = "zheguang_flypy";
      optsOff.correction = false;
      optsOff.enableSmartHelpers = false;
      zg::CandidateEvidenceList evOff;
      optsOff.evidencesOut = &evOff;
      const auto outOff = zg::assemble(dpRaw, "udyx", optsOff, {});
      check("双拼关简拼时 shapeByLength 将 4 字词后置",
            outOff.size() == 4 && outOff.front().text == "是的" &&
                outOff.back().text == "稍等一下");
      check("双拼关简拼时 稍等一下 coversWholeInput=false",
            evOff.size() == 4 && !evOff.back().coversWholeInput);
    }
    {
      zg::AssembleOptions optsOn;
      optsOn.doublePinyin = true;
      optsOn.enableAbbreviation = true;
      optsOn.schema = "zheguang_flypy";
      optsOn.correction = false;
      optsOn.enableSmartHelpers = false;
      zg::CandidateEvidenceList evOn;
      optsOn.evidencesOut = &evOn;
      const auto outOn = zg::assemble(dpRaw, "udyx", optsOn, {});
      check("双拼开简拼时 shapeByLength 放宽上限保住 稍等一下 首位",
            outOn.size() == 4 && outOn.front().text == "稍等一下");
      check("双拼开简拼时 稍等一下 coversWholeInput=true",
            evOn.size() == 4 && evOn.front().coversWholeInput);
    }
  }
}

void testCoordinatedV2Rules() {
  auto makeEv = [](const std::string &text, const std::string &spelling, int idx,
                   zg::CandidateSource src, bool trusted, uint64_t weight,
                   bool corrected = false, bool learned = false) {
    zg::CandidateEvidence ev;
    ev.text = text;
    ev.spelling = spelling;
    ev.originalIndex = idx;
    ev.source = src;
    ev.coversWholeInput = true;
    ev.corrected = corrected;
    ev.trustedDictionaryHit = trusted;
    ev.dictionaryWeight = weight;
    ev.userLearned = learned;
    zg::Candidate c;
    c.text = text;
    c.comment = spelling;
    c.index = idx + 10;
    c.corrected = corrected;
    c.source = src;
    c.coversWholeInput = true;
    c.trustedDictionaryHit = trusted;
    c.dictionaryWeight = weight;
    c.userLearned = learned;
    return std::make_pair(c, ev);
  };
  auto build = [](std::vector<std::pair<zg::Candidate, zg::CandidateEvidence>> items,
                  zg::Candidates &cs, zg::CandidateEvidenceList &es) {
    cs.clear();
    es.clear();
    for (auto &p : items) {
      cs.push_back(std::move(p.first));
      es.push_back(std::move(p.second));
    }
  };

  // 1) Unique trusted long proper noun stays hard-locked against untrusted lattice
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({makeEv("明日方舟", "ming'ri'fang'zhou", 0, zg::CandidateSource::RimeDictionary, true, 50000),
           makeEv("明日方周", "ming'ri'fang'zhou", 1, zg::CandidateSource::RimeLattice, false, 0)}, cs, es);
    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, "我很喜欢", "ming'ri'fang'zhou", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-5.0f, -0.5f};
        });
    check("v2 硬锁唯一可信专名", cs.front().text == "明日方舟" && !tr.untrustedOverTrusted);
  }
  // 2) Competing trusted homophones swap with 2-char context, block untrusted/corrected
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({makeEv("事实", "shi'shi", 0, zg::CandidateSource::RimeDictionary, true, 24913),
           makeEv("实施", "shi'shi", 1, zg::CandidateSource::RimeDictionary, true, 24082),
           makeEv("试试", "shi'shi", 2, zg::CandidateSource::RimeDictionary, true, 9424)}, cs, es);
    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, "我来", "shi'shi", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-5.0f, -5.5f, -2.0f};
        });
    check("v2 2字上文放行同音词典消歧",
          cs.front().text == "试试" && tr.trustedTopChanged && !tr.untrustedOverTrusted);
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({makeEv("事实", "shi'shi", 0, zg::CandidateSource::RimeDictionary, true, 24913),
           makeEv("实施", "shi'shi", 1, zg::CandidateSource::RimeDictionary, true, 24082),
           makeEv("试试", "shi'shi", 2, zg::CandidateSource::RimeDictionary, true, 9424)}, cs, es);
    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, "我", "shi'shi", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-3.0f, -3.5f, -2.3f};
        });
    check("v2 1字上文提高门槛避免噪声误换", cs.front().text == "事实" && !tr.trustedTopChanged);
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({makeEv("你好", "ni'hao", 0, zg::CandidateSource::RimeDictionary, true, 7014),
           makeEv("你豪", "ni'hao", 1, zg::CandidateSource::RimeCorrected, false, 0, true),
           makeEv("泥好", "ni'hao", 2, zg::CandidateSource::RimeLattice, false, 0),
           makeEv("拟好", "ni'hao", 3, zg::CandidateSource::RimeDictionary, true, 1000)}, cs, es);
    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, "今天", "ni'hao", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-4.0f, -0.5f, -0.5f, -4.5f};
        });
    check("v2 严禁纠错与非可信词典词抢占可信首位",
          cs.front().text == "你好" && !tr.untrustedOverTrusted && !tr.correctedPromoted);
  }
  // 3) High-confidence collocation completion under strict threshold (-5.5 / 2.8)
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({makeEv("前夕", "qian'xi", 0, zg::CandidateSource::RimeDictionary, true, 3533)}, cs, es);
    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, "易烊", "qian'xi", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &texts) {
          std::vector<float> s;
          for (const auto &t : texts) s.push_back(t == "千玺" ? -2.0f : -5.0f);
          return s;
        },
        {}, nullptr,
        [](size_t cap, bool collocationOnly) -> std::vector<std::string> {
          return (collocationOnly && cap > 0) ? std::vector<std::string>{"千玺"} : std::vector<std::string>{};
        });
    check("v2 高置信搭配补词晋升",
          cs.front().text == "千玺" && cs.front().completion && !tr.untrustedOverTrusted);
  }
  // 4) Do not let unlearned candidates demote a user-learned candidate at slot #2
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({makeEv("与八股", "yu'ba'gu", 0, zg::CandidateSource::RimeLattice, false, 0),
           makeEv("鱼八股", "yu'ba'gu", 1, zg::CandidateSource::UserLearned, false, 0, false, true),
           makeEv("余八股", "yu'ba'gu", 2, zg::CandidateSource::RimeLattice, false, 0)}, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "我今天看了", "yu'ba'gu", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-3.0f, -9.0f, -3.2f};
        });
    check("v2 不把已前移到次选位的用户学习词顶下去",
          cs.size() >= 2 && cs[0].text == "与八股" && cs[1].text == "鱼八股");
  }
}

void testSlot1MuscleMemoryAndBoostGates() {
  zg::WordSet::instance().load(std::string(ZG_TEST_DIR) +
                               "/../../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml");

  // 1) RC4+RC5 回归：残缺前缀 uih 绝不被 SessionTopicCache / AppWords / ContextualRegret 改写首位
  {
    zg::SessionTopicCache::instance().reset();
    zg::ContextualRegret::instance().reset();
    zg::SessionTopicCache::instance().seedFromClipboard("非常适合", false);
    zg::SessionTopicCache::instance().recordCommitted("适合");
    zg::SessionTopicCache::instance().recordCommitted("适合");
    zg::ContextualRegret::instance().recordSkipTop1("", "uih", "时候", "适合");

    zg::AssembleOptions opts;
    opts.doublePinyin = true;
    opts.enableAbbreviation = false;
    opts.schema = "zheguang_flypy";
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.learnedCandidates = {
        {"适合", 2, 1000, 0.0, false},
        {"是会", 2, 2000, 0.0, false},
    };
    const zg::Candidates uihRaw = {
        {"时候", "shi hou", 0},
        {"适合", "shi he", 1},
        {"是很", "shi hen", 2},
        {"事后", "shi hou", 3},
        {"是", "shi", 4},
    };
    zg::RerankTrace tr;
    opts.rerankTraceOut = &tr;
    const auto out = zg::assemble(uihRaw, "uih", opts, {});
    check("uih 残缺前缀守住 1时候 2适合 3是很 4事后 且 OOV 是会 不抢 #3",
          out.size() >= 5 && out[0].text == "时候" && out[1].text == "适合" &&
              out[2].text == "是很" && out[3].text == "事后" &&
              out[4].text == "是会");
    check("uih 残缺前缀不触发 boost_reordered", tr.modelResult != "boost_reordered");
  }

  // 2) RC5 回归：空上文下 SessionTopicCache 停用词不对称（因为=0 vs 引文=1.1）绝不劫持首位
  {
    zg::SessionTopicCache::instance().reset();
    zg::ContextualRegret::instance().reset();
    zg::SessionTopicCache::instance().seedFromClipboard("引文 适合", false);
    zg::SessionTopicCache::instance().recordCommitted("引文");
    zg::SessionTopicCache::instance().recordCommitted("引文");

    zg::Candidates cs = {{"因为", "yin wei", 0}, {"引文", "yin wen", 1}};
    zg::CandidateEvidenceList es(2);
    es[0].text = "因为";
    es[0].spelling = "yin'wei";
    es[0].originalIndex = 0;
    es[0].source = zg::CandidateSource::RimeDictionary;
    es[0].coversWholeInput = true;
    es[0].trustedDictionaryHit = true;
    es[0].dictionaryWeight = 487000;
    es[1].text = "引文";
    es[1].spelling = "yin'wen";
    es[1].originalIndex = 1;
    es[1].source = zg::CandidateSource::RimeDictionary;
    es[1].coversWholeInput = true;
    es[1].trustedDictionaryHit = true;
    es[1].dictionaryWeight = 511;

    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, /*context=*/"", "yin'wei", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &t) {
          return std::vector<float>(t.size(), -3.0f);
        },
        {}, nullptr, nullptr, false, /*allowCrossReading=*/true,
        /*allowZeroContextNBest=*/true,
        /*extraBoosts=*/{{"引文", 1.2f}},
        /*explicitRegretBoosts=*/{});
    check("空上文环境主题增益不得借停用词不对称劫持高频词首位",
          cs.front().text == "因为" && tr.modelResult != "boost_reordered");
  }

  // 3) 正向保留：空上文下显式 1-shot 退格重选（recordBackspaceReplace）仍能立即纠偏完整编码同音词
  {
    zg::SessionTopicCache::instance().reset();
    zg::ContextualRegret::instance().reset();
    zg::ContextualRegret::instance().recordBackspaceReplace(
        "", "shishi", "实施", "事实");
    zg::AssembleOptions opts;
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.customRerankerFn = [](const std::string &,
                               const std::vector<std::string> &texts) {
      return std::vector<float>(texts.size(), -3.0f);
    };
    zg::Candidates raw = {{"实施", "shi shi", 0}, {"事实", "shi shi", 1}};
    zg::RerankTrace tr;
    opts.rerankTraceOut = &tr;
    const auto out = zg::assemble(raw, "shishi", opts, {});
    check("空上文显式 1-shot 退格重选仍立即将 事实 推上首位",
          !out.empty() && out.front().text == "事实" &&
              tr.modelResult == "boost_reordered");
    zg::ContextualRegret::instance().reset();
  }

  // 4) 正向保留：非空上文下同读音 SessionTopicCache 主题召回（B7）仍然生效
  {
    zg::SessionTopicCache::instance().reset();
    zg::ContextualRegret::instance().reset();
    zg::SessionTopicCache::instance().seedFromClipboard("瑞金医院", false);
    zg::AssembleOptions opts;
    opts.editorContext = "明天去";
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.customRerankerFn = [](const std::string &,
                               const std::vector<std::string> &texts) {
      return std::vector<float>(texts.size(), -3.5f);
    };
    zg::Candidates raw = {
        {"锐进医院", "rui jin yi yuan", 0},
        {"瑞金医院", "rui jin yi yuan", 1},
    };
    const auto out = zg::assemble(raw, "ruijinyiyuan", opts, {});
    check("非空上文同读音主题召回（瑞金医院）保持生效",
          !out.empty() && out.front().text == "瑞金医院");
    zg::SessionTopicCache::instance().reset();
  }
}

void testLongSentenceAndGarbageDemotion() {
  auto makeEv = [](const std::string &text, const std::string &spelling, int idx,
                   zg::CandidateSource src, bool covers, bool trusted,
                   uint64_t weight, bool corrected = false) {
    zg::CandidateEvidence ev;
    ev.text = text;
    ev.spelling = spelling;
    ev.originalIndex = idx;
    ev.source = src;
    ev.coversWholeInput = covers;
    ev.corrected = corrected;
    ev.trustedDictionaryHit = trusted;
    ev.dictionaryWeight = weight;
    zg::Candidate c;
    c.text = text;
    c.comment = spelling;
    c.index = idx;
    c.corrected = corrected;
    c.source = src;
    c.coversWholeInput = covers;
    c.trustedDictionaryHit = trusted;
    c.dictionaryWeight = weight;
    return std::make_pair(c, ev);
  };
  auto build = [](std::vector<std::pair<zg::Candidate, zg::CandidateEvidence>> items,
                  zg::Candidates &cs, zg::CandidateEvidenceList &es) {
    cs.clear();
    es.clear();
    for (auto &p : items) {
      cs.push_back(std::move(p.first));
      es.push_back(std::move(p.second));
    }
  };

  // 1) 不通顺整句碎片沉降到前缀词之后，保留合理备选（想喝人贴贴）并排好无上文次选位
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("想和人贴贴", "xiang'he'ren'tie'tie", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("祥和人贴贴", "xiang'he'ren'tie'tie", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("想喝人贴贴", "xiang'he'ren'tie'tie", 2, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("相合人贴贴", "xiang'he'ren'tie'tie", 3, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("想和", "xiang'he", 4, zg::CandidateSource::RimeDictionary, false, true, 1123),
        makeEv("祥和", "xiang'he", 5, zg::CandidateSource::RimeDictionary, false, true, 1013),
    }, cs, es);
    const auto tr = zg::rerankCandidatesWithGate(
        cs, es, "", "xiang'he'ren'tie'tie", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-3.6f, -5.2f, -3.85f, -4.9f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("不通顺碎片沉降到前缀之后且合理次选升至第 2 位",
          joinTexts(cs) == "想和人贴贴|想喝人贴贴|想和|祥和|相合人贴贴|祥和人贴贴",
          joinTexts(cs));
    check("沉降后 trace 结果非 kept", tr.modelResult == "reordered");
  }

  // 2) 长句小幅差异（15 字 gap=4.35, avgGap=0.29）保留在第 2 位不被误沉降
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("帮我浮现一下这个界面闪退的问题", "bang'wo'fu'xian'yi'xia'zhe'ge'jie'mian'shan'tui'de'wen'ti", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("帮我复现一下这个界面闪退的问题", "bang'wo'fu'xian'yi'xia'zhe'ge'jie'mian'shan'tui'de'wen'ti", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("帮我", "bang'wo", 2, zg::CandidateSource::RimeDictionary, false, true, 5000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "", "bang'wo'fu'xian'yi'xia'zhe'ge'jie'mian'shan'tui'de'wen'ti",
        zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-3.77f, -4.06f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("长句小幅差异（复现）保住第 2 位",
          cs.size() == 3 && cs[1].text == "帮我复现一下这个界面闪退的问题",
          joinTexts(cs));
  }

  // 3) 4+ 字无纠错完整整句：拦截低字均增幅误纠（连接处 +0.42）并放行高字均增幅真实错字（谢谢你的帮助 +1.92）
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("数据库连接池偶尔会出现卡顿", "shu'ju'ku'lian'jie'chi'ou'er'hui'chu'xian'ka'dun", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("数据库连接处偶尔会出现卡顿", "shu'ju'ku'lian'jie'chu'ou'er'hui'chu'xian'ka'dun", 1, zg::CandidateSource::RimeCorrected, true, false, 0, true),
        makeEv("数据库", "shu'ju'ku", 2, zg::CandidateSource::RimeDictionary, false, true, 5000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "", "shu'ju'ku'lian'jie'chi'ou'er'hui'chu'xian'ka'dun",
        zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-4.14f, -3.72f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("4+ 字干净整句拦截轻微纠错并把误纠沉降到前缀后",
          cs.size() == 3 && cs[0].text == "数据库连接池偶尔会出现卡顿" &&
              cs[1].text == "数据库",
          joinTexts(cs));
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("谢谢你的帮足", "xie'xie'ni'de'bang'zu", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("谢谢你的帮助", "xie'xie'ni'de'bang'zhu", 1, zg::CandidateSource::RimeCorrected, true, false, 0, true),
        makeEv("谢谢你", "xie'xie'ni", 2, zg::CandidateSource::RimeDictionary, false, true, 5000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "", "xie'xie'ni'de'bang'zu",
        zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-4.53f, -2.61f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("4+ 字真实错字高字均增幅放行晋升首位",
          !cs.empty() && cs[0].text == "谢谢你的帮助", joinTexts(cs));
  }

  // 4) 保护合法 A不AB 首位免遭非词典纠错劫持（凑不凑单 vs 都不错但）与零上下文倒挂（开不开始 vs 开不开是）
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("凑不凑单", "cou'bu'cou'dan", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("都不错但", "dou'bu'cuo'dan", 1, zg::CandidateSource::RimeCorrected, true, false, 0, true),
        makeEv("凑", "cou", 2, zg::CandidateSource::RimeDictionary, false, true, 1000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "", "cou'bu'cou'dan", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-6.16f, -4.40f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("精确 A不AB 首位拦截非词典纠错劫持并把误纠沉降到前缀后",
          cs.size() == 3 && cs[0].text == "凑不凑单" && cs[1].text == "凑",
          joinTexts(cs));
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("开不开始", "kai'bu'kai'shi", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("开不开是", "kai'bu'kai'shi", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("开不开", "kai'bu'kai", 2, zg::CandidateSource::RimeDictionary, false, true, 1000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "", "kai'bu'kai'shi", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-5.28f, -4.89f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("有效 A不AB 首位不被零上下文 N-best 翻回 开不开是",
          !cs.empty() && cs[0].text == "开不开始", joinTexts(cs));
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("一会把文件发我一下", "yi'hui'ba'wen'jian'fa'wo'yi'xia", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("一会吧文件发我一下", "yi'hui'ba'wen'jian'fa'wo'yi'xia", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("一会", "yi'hui", 2, zg::CandidateSource::RimeDictionary, false, true, 5000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "", "yi'hui'ba'wen'jian'fa'wo'yi'xia", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-4.20f, -4.75f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("长句单字不通顺噪声（一会吧...）被沉降到前缀词后",
          cs.size() == 3 && cs[0].text == "一会把文件发我一下" && cs[1].text == "一会",
          joinTexts(cs));
  }

  // 5) 非空上文下保护有效正反问首位，并把 X部+AB / 残尾 A不A+孤字 / A不A的B 噪声沉降到前缀后
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("取不取消", "qu'bu'qu'xiao", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("去不去小", "qu'bu'qu'xiao", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("去不去笑", "qu'bu'qu'xiao", 2, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("去不去", "qu'bu'qu", 3, zg::CandidateSource::RimeDictionary, false, true, 383),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "到底", "qu'bu'qu'xiao", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-3.884f, -3.648f, -4.487f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("非空上文保护 取不取消 首位并沉降 去不去小 / 去不去笑",
          cs.size() == 4 && cs[0].text == "取不取消" && cs[1].text == "去不去",
          joinTexts(cs));
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("免不免费", "mian'bu'mian'fei", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("面部免费", "mian'bu'mian'fei", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("棉布免费", "mian'bu'mian'fei", 2, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("面部", "mian'bu", 3, zg::CandidateSource::RimeDictionary, false, true, 2430),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "这个", "mian'bu'mian'fei", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-5.820f, -5.172f, -6.686f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("非空上文保护 免不免费 首位并沉降 面部免费 / 棉布免费",
          cs.size() == 4 && cs[0].text == "免不免费" && cs[1].text == "面部",
          joinTexts(cs));
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("退不退货", "tui'bu'tui'huo", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("退步退货", "tui'bu'tui'huo", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("腿部", "tui'bu", 2, zg::CandidateSource::RimeDictionary, false, true, 1000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "这个", "tui'bu'tui'huo", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-6.066f, -6.573f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("非空上文 退步退货 被沉降到前缀后",
          cs.size() == 3 && cs[0].text == "退不退货" && cs[1].text == "腿部",
          joinTexts(cs));
  }
  // 合法例外：同为合法正反问的长句备选 / 强显式退格纠偏 仍可正常翻转首位
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("我不知道他参不参与", "wo'bu'zhi'dao'ta'can'bu'can'yu", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("我不知道她参不参与", "wo'bu'zhi'dao'ta'can'bu'can'yu", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("我不知道", "wo'bu'zhi'dao", 2, zg::CandidateSource::RimeDictionary, false, true, 5000),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "小红说", "wo'bu'zhi'dao'ta'can'bu'can'yu", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-4.5f, -3.5f};
        },
        {}, nullptr, nullptr, false, true, true);
    check("含同一合法正反问的长句备选允许按上下文翻转首位",
          !cs.empty() && cs[0].text == "我不知道她参不参与", joinTexts(cs));
  }
  {
    zg::Candidates cs;
    zg::CandidateEvidenceList es;
    build({
        makeEv("免不免费", "mian'bu'mian'fei", 0, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("面部免费", "mian'bu'mian'fei", 1, zg::CandidateSource::RimeLattice, true, false, 0),
        makeEv("面部", "mian'bu", 2, zg::CandidateSource::RimeDictionary, false, true, 2430),
    }, cs, es);
    zg::rerankCandidatesWithGate(
        cs, es, "这个", "mian'bu'mian'fei", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-5.820f, -5.172f};
        },
        {}, nullptr, nullptr, false, true, true, {},
        {{"面部免费", 2.2f}, {"免不免费", -2.2f}});
    check("强显式退格纠偏允许翻转正反问首位",
          !cs.empty() && cs[0].text == "面部免费", joinTexts(cs));
  }
}

void testPolyphoneGuardAndAppWordsSlot2() {
  zg::WordSet::instance().load(
      std::string(ZG_TEST_DIR) +
      "/../../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml");
  const auto &dict = zg::WordSet::instance();

  // 1) 单字分读音词频与罕见多音字识别
  check("哪@na 权重远大于 哪@ne",
        dict.weightOfReading("哪", "na") > dict.weightOfReading("哪", "ne") * 100);
  check("说@shuo 权重远大于 说@shui",
        dict.weightOfReading("说", "shuo") > dict.weightOfReading("说", "shui") * 100);
  check("没@mei 权重远大于 没@mo",
        dict.weightOfReading("没", "mei") > dict.weightOfReading("没", "mo") * 5);
  check("哪@ne / 说@shui / 没@mo 判为罕见多音字读法",
        dict.isRarePolyphoneReading("哪", "ne") &&
            dict.isRarePolyphoneReading("说", "shui") &&
            dict.isRarePolyphoneReading("没", "mo") &&
            !dict.isRarePolyphoneReading("呢", "ne") &&
            !dict.isRarePolyphoneReading("谁", "shui") &&
            !dict.isRarePolyphoneReading("摸", "mo"));
  check("词典二字词尾音节校验区分 淹没@mo 与 还没@mei",
        dict.hasCompoundReading("淹", "没", "mo") &&
            !dict.hasCompoundReading("还", "没", "mo") &&
            dict.hasCompoundReading("归", "还", "huan") &&
            !dict.hasCompoundReading("我", "还", "huan"));

  // 2) 单字多音字伪友护栏：字符级 ONNX LM 绝不能把 哪@ne / 说@shui / 没@mo / 还@huan 提拔至首位
  auto runSingle = [](const std::string &ctx, const std::string &code,
                      const std::string &first, const std::string &second,
                      const std::string &syl,
                      const std::unordered_map<std::string, float> &regret = {}) {
    zg::AssembleOptions opts;
    opts.doublePinyin = true;
    opts.schema = "zheguang_flypy";
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.editorContext = ctx;
    opts.customRerankerFn = [](const std::string &,
                               const std::vector<std::string> &) {
      // 模拟字符级 LM 给多音字伪友极高分（+5.0 领先）
      return std::vector<float>{-6.0f, -1.0f};
    };
    zg::Candidates raw = {{first, syl, 0}, {second, syl, 1}};
    if (!regret.empty()) {
      zg::CandidateEvidenceList evs;
      for (int i = 0; i < 2; ++i) {
        zg::CandidateEvidence e;
        e.text = raw[i].text;
        e.spelling = syl;
        e.originalIndex = i;
        e.source = zg::CandidateSource::RimeDictionary;
        e.coversWholeInput = true;
        e.trustedDictionaryHit = true;
        e.dictionaryWeight = static_cast<uint64_t>(
            std::max(0, zg::WordSet::instance().weightOfReading(e.text, syl)));
        e.readingWeight = e.dictionaryWeight;
        e.maxWordWeight = static_cast<uint64_t>(
            std::max(0, zg::WordSet::instance().weightOf(e.text)));
        evs.push_back(e);
      }
      zg::rerankCandidatesWithGate(
          raw, evs, ctx, syl, zg::RerankMode::CoordinatedV2,
          opts.customRerankerFn, {}, nullptr, nullptr, false, false, false, {},
          regret);
      return raw.front().text;
    }
    const auto out = zg::assemble(raw, code, opts, {});
    return out.empty() ? std::string() : out.front().text;
  };

  check("在 + ne -> 呢（拦截 哪@ne）", runSingle("在", "ne", "呢", "哪", "ne") == "呢");
  check("这是 + ne -> 呢（拦截 哪@ne）", runSingle("这是", "ne", "呢", "哪", "ne") == "呢");
  check("去 + ne -> 呢（拦截 哪@ne）", runSingle("去", "ne", "呢", "哪", "ne") == "呢");
  check("我 + uv(shui) -> 谁（拦截 说@shui）",
        runSingle("我", "uv", "谁", "说", "shui") == "谁");
  check("还 + mo -> 摸（拦截 没@mo，还没 是 hai mei）",
        runSingle("还", "mo", "摸", "没", "mo") == "摸");
  check("淹 + mo -> 没（淹没@yan mo 合法放行）",
        runSingle("淹", "mo", "摸", "没", "mo") == "没");
  check("归 + hr(huan) -> 还（归还@gui huan 合法放行）",
        runSingle("归", "hr", "换", "还", "huan") == "还");
  check("我 + hr(huan) -> 换（拦截 还@huan）",
        runSingle("我", "hr", "换", "还", "huan") == "换");
  check("首 + du -> 都（首都@shou du 合法放行）",
        runSingle("首", "du", "读", "都", "du") == "都");
  check("不 + liao -> 了（不了@bu liao 合法放行）",
        runSingle("不", "ln", "聊", "了", "liao") == "了");
  check("供 + ji -> 给（供给@gong ji 合法放行）",
        runSingle("供", "ji", "机", "给", "ji") == "给");
  check("显式退格纠偏 >= 1.5 允许突破罕见多音字护栏",
        runSingle("在", "ne", "呢", "哪", "ne",
                  {{"哪", 2.2f}, {"呢", -2.2f}}) == "哪");

  // 3) userLearnedCount 巨大次数差（2231 vs 3）应阻止轻度 LM 领先翻转首位
  {
    zg::Candidates cs = {{"呢", "ne", 0}, {"讷", "ne", 1}};
    zg::CandidateEvidenceList es(2);
    es[0].text = "呢";
    es[0].spelling = "ne";
    es[0].originalIndex = 0;
    es[0].source = zg::CandidateSource::UserLearned;
    es[0].coversWholeInput = true;
    es[0].trustedDictionaryHit = true;
    es[0].dictionaryWeight = 50000;
    es[0].userLearned = true;
    es[0].userLearnedCount = 2231;
    es[1].text = "讷";
    es[1].spelling = "ne";
    es[1].originalIndex = 1;
    es[1].source = zg::CandidateSource::UserLearned;
    es[1].coversWholeInput = true;
    es[1].trustedDictionaryHit = true;
    es[1].dictionaryWeight = 50000;
    es[1].userLearned = true;
    es[1].userLearnedCount = 3;
    zg::rerankCandidatesWithGate(
        cs, es, "这是什么", "ne", zg::RerankMode::CoordinatedV2,
        [](const std::string &, const std::vector<std::string> &) {
          return std::vector<float>{-3.0f, -1.6f};
        },
        {}, nullptr, nullptr, false, false, false);
    check("userLearnedCount 2231 vs 3 保护高频学习首位不被轻度 LM 领先翻转",
          !cs.empty() && cs.front().text == "呢", joinTexts(cs));
  }

  // 4) AppWords 走 promoteToSecondSlot，绝不劫持第 1 位
  {
    zg::AppWords::instance().reset();
    zg::SessionTopicCache::instance().reset();
    zg::ContextualRegret::instance().reset();
    for (int i = 0; i < 4; ++i) {
      zg::AppWords::instance().record("microsoft-edge", "星标钱也", "xkbnqmye", 0);
      zg::AppWords::instance().record("wechat", "晚安故事", "wjangxui", 0);
    }
    zg::AssembleOptions opts;
    opts.doublePinyin = true;
    opts.schema = "zheguang_flypy";
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.appId = "microsoft-edge";
    zg::Candidates raw = {
        {"新标签页", "xin biao qian ye", 0},
        {"星标", "xing biao", 1},
    };
    const auto out = zg::assemble(raw, "xkbnqmye", opts, {});
    check("AppWords 仅软前移到第 2 位，绝不劫持第 1 位 新标签页",
          out.size() >= 2 && out[0].text == "新标签页" && out[1].text == "星标钱也",
          joinTexts(out));
    zg::AppWords::instance().reset();
  }

  // 5) 桌面端 rankWithLearnedBoost 单字按当前读音取系统权重：哪@ne(cnt=2) 绝不借 哪@na(54439) 权重反超 呢@ne
  {
    zg::AssembleOptions opts;
    opts.doublePinyin = true;
    opts.schema = "zheguang_flypy";
    opts.correction = false;
    opts.enableSmartHelpers = false;
    opts.learnedCandidates = {zg::LearnedCandidate{"哪", 2, 0, 0.0, true}};
    zg::Candidates raw = {{"呢", "ne", 0}, {"哪", "ne", 1}};
    const auto out = zg::assemble(raw, "ne", opts, {});
    check("桌面端 rankWithLearnedBoost 单字分读音权保护 呢@ne 不被 哪@ne(cnt=2) 劫持首位",
          !out.empty() && out.front().text == "呢", joinTexts(out));
  }
}

}  // namespace

int main() {
  const std::string resDir =
      std::string(ZG_TEST_DIR) + "/../../core/src/main/resources";
  zg::HanVariant::instance().load(resDir + "/han_t2s.tsv.gz",
                                  resDir + "/han_s2t.tsv.gz");
  testSharedGateFixtures();
  testSharedContextFixtures();
  testCoreInvariantsAndBmpOov();
  testCoordinatedV2Rules();
  testUpgradedDesktopCoreIntelligence();
  testSlot1MuscleMemoryAndBoostGates();
  testLongSentenceAndGarbageDemotion();
  testPolyphoneGuardAndAppWordsSlot2();
  testRealRerankerModel();

  if (g_failures == 0) {
    std::puts("OK: test_pipeline 全部通过");
  }
  return g_failures == 0 ? 0 : 1;
}
