// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 「猜你想打」桌面端核心单测：ONNX 二进制头校验、BERT 词表、联合打分、候选二号位插入、
// settings.conf 存取以及 SentenceGuessWorker 防抖与取消逻辑。
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include "core/guess_model.h"
#include "core/paths.h"
#include "core/pipeline.h"
#include "core/sentence_guess_engine.h"
#include "core/sentence_guess_scorer.h"
#include "core/settings.h"
#include "core/text.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

std::vector<uint8_t> makeValidOnnxHeader() {
  // ModelProto: field 1 ir_version=8, field 2 producer_name="pytorch", field 3="2.2", field 4="v1"
  return {
      0x08, 0x08,
      0x12, 0x07, 'p', 'y', 't', 'o', 'r', 'c', 'h',
      0x1A, 0x03, '2', '.', '2',
      0x22, 0x02, 'v', '1',
  };
}

zg::GuessPositionLogits keepPos(const std::string &ch) {
  zg::GuessPositionLogits p;
  p.origLogProb = static_cast<float>(std::log(0.95));
  p.topK.push_back({ch, static_cast<float>(std::log(0.95))});
  return p;
}

zg::GuessPositionLogits suggestPos(double origProb, const std::string &altCh,
                                   double altProb) {
  zg::GuessPositionLogits p;
  p.origLogProb = static_cast<float>(std::log(origProb));
  p.topK.push_back({altCh, static_cast<float>(std::log(altProb))});
  return p;
}

uint32_t singleCp(const std::string &utf8) { return zg::utf8Codepoint(utf8); }

}  // namespace

int main() {
  // 1. ONNX Protobuf header validation
  {
    const auto hdr = makeValidOnnxHeader();
    check("合法 ONNX ModelProto 头通过",
          zg::isValidOnnxHeader(hdr.data(), hdr.size(), zg::kGuessModelMinBytes));
    check("截断大小被拒绝",
          !zg::isValidOnnxHeader(hdr.data(), hdr.size(), zg::kGuessModelMinBytes - 1));

    const std::string html = "<!DOCTYPE html><html><body>502</body></html>";
    check("HTML 错误页被拒绝",
          !zg::isValidOnnxHeader(reinterpret_cast<const uint8_t *>(html.data()),
                                 html.size(), zg::kGuessModelApproxBytes));

    const std::string json = "{\"error\":\"not found\",\"code\":404}";
    check("JSON 错误页被拒绝",
          !zg::isValidOnnxHeader(reinterpret_cast<const uint8_t *>(json.data()),
                                 json.size(), zg::kGuessModelApproxBytes));

    auto badIr = hdr;
    badIr[1] = 120;
    check("非法 ir_version 被拒绝",
          !zg::isValidOnnxHeader(badIr.data(), badIr.size(), zg::kGuessModelApproxBytes));

    std::vector<uint8_t> badWire(24, 0x0B);
    check("非法 wire type 被拒绝",
          !zg::isValidOnnxHeader(badWire.data(), badWire.size(), zg::kGuessModelApproxBytes));

    // V4: ORT FlatBuffers header validation
    const std::vector<uint8_t> validOrt = {
        0x10, 0x00, 0x00, 0x00, 'O', 'R', 'T', 'M',
        0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00,
    };
    check("合法 ORT FlatBuffers 头通过",
          zg::isValidOrtHeader(validOrt.data(), validOrt.size(), zg::kGuessRerankerMinBytes));
    check("过小 ORT 文件被拒绝",
          !zg::isValidOrtHeader(validOrt.data(), validOrt.size(), zg::kGuessRerankerMinBytes - 1));
    check("非 ORTM 魔数被拒绝",
          !zg::isValidOrtHeader(hdr.data(), hdr.size(), zg::kGuessRerankerApproxBytes));
  }

  // 2. BertVocab loading & single-Han mask
  zg::BertVocab vocab;
  {
    std::vector<std::string> lines;
    lines.reserve(zg::BertVocab::kMinTokens);
    lines.push_back("[PAD]");
    lines.push_back("[UNK]");
    lines.push_back("[CLS]");
    lines.push_back("[SEP]");
    lines.push_back("电");
    lines.push_back("脑");
    lines.push_back("花");
    lines.push_back("坏");
    lines.push_back("a");
    lines.push_back("##ing");
    while (lines.size() < zg::BertVocab::kMinTokens) {
      lines.push_back("tok_" + std::to_string(lines.size()));
    }
    check("合法 BERT 词表加载成功", vocab.loadFromLines(lines));
    check("特殊标记 ID 准确",
          vocab.unkId() == 1 && vocab.clsId() == 2 && vocab.sepId() == 3);
    check("汉字与小写 ASCII 查表准确",
          vocab.idOfChar("花") == 6 && vocab.idOfChar("A") == 8 &&
              vocab.idOfChar("囧") == vocab.unkId());
    check("单汉字掩码仅标记单汉字",
          vocab.singleHanMask()[6] == 1 && vocab.singleHanMask()[0] == 0 &&
              vocab.singleHanMask()[8] == 0 && vocab.singleHanMask()[9] == 0);

    std::vector<std::string> broken = lines;
    broken[3] = "[OTHER]";
    zg::BertVocab badVocab;
    check("缺失 [SEP] 词表被拒绝", !badVocab.loadFromLines(broken));

    // V4: SentencePiece vocab format (QiDeBERTa-CSC)
    std::vector<std::string> spLines;
    spLines.reserve(zg::BertVocab::kMinTokens);
    spLines.push_back("<pad>");
    spLines.push_back("<s>");
    spLines.push_back("</s>");
    spLines.push_back("<unk>");
    spLines.push_back("<mask>");
    spLines.push_back("天");
    spLines.push_back("气");
    while (spLines.size() < zg::BertVocab::kMinTokens) {
      spLines.push_back("sp_" + std::to_string(spLines.size()));
    }
    zg::BertVocab spVocab;
    check("SentencePiece 词表加载成功",
          spVocab.loadFromLines(spLines) && spVocab.clsId() == 1 &&
              spVocab.sepId() == 2 && spVocab.unkId() == 3 &&
              spVocab.maskId() == 4 && spVocab.idOfChar("天") == 5);

    // V4: RerankerVocab JSON parsing
    auto encodeBmp = [](uint32_t cp) -> std::string {
      std::string out;
      out.push_back(static_cast<char>(0xE0 | ((cp >> 12) & 0x0F)));
      out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
      out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
      return out;
    };
    std::string rJson = "{\"tokens\":[\"<pad>\",\"<unk>\",\"<bos>\"";
    for (uint32_t cp = 0x4E00; cp < 0x4E00 + 1100; ++cp) {
      rJson += ",\"";
      rJson += encodeBmp(cp);
      rJson += "\"";
    }
    rJson += "]}";
    const std::string cfgJson =
        "{\"layers\":8,\"heads\":8,\"head_dim\":56,\"width\":448,\"context_chars\":64,\"bos\":2,\"unk\":1}";
    zg::RerankerVocab rVocab;
    check("msime 重排词表与配置解析成功",
          rVocab.loadFromJsonStrings(rJson, cfgJson) &&
              rVocab.loaded() && rVocab.config().layers == 8 &&
              rVocab.config().contextChars == 64 &&
              rVocab.config().bosId == 2 &&
              rVocab.idOfChar(encodeBmp(0x4E00)) == 3);
  }

  // 3. Trigger gate, trailing context, encoding, and top-K extraction
  {
    check("单字不触发", !zg::shouldTriggerSentenceGuess("wo", "我", false));
    check("双音节全拼触发", zg::shouldTriggerSentenceGuess("nihao", "你好", false));
    check("双拼需至少 4 键", !zg::shouldTriggerSentenceGuess("ni", "你好", true));
    check("双拼 4 键触发", zg::shouldTriggerSentenceGuess("nihk", "你好", true));

    check("上文在句末标点截断",
          zg::extractTrailingGuessContext("上一句。我想说", 16) == "我想说");

    const auto enc = zg::encodeSentenceGuessInput(vocab, "花", "电脑");
    check("编码长度与偏移准确",
          enc.candidateOffset == 3 && enc.inputIds.size() == 5 &&
              enc.inputIds.front() == vocab.clsId() &&
              enc.inputIds.back() == vocab.sepId());

    std::vector<float> logits(vocab.size(), -5.0f);
    logits[6] = 0.5f;  // 花
    logits[7] = 6.0f;  // 坏
    const auto pos = zg::extractGuessPositionTopK(logits.data(), logits.size(), 6, vocab, 4);
    check("Top-K 提取命中最高概率单字",
          !pos.topK.empty() && pos.topK[0].ch == "坏" &&
              pos.topK[0].logProb > pos.origLogProb + 4.0f);
  }

  // 4. CharReadings dictionary parser & joint scorer
  {
    const std::string miniDict =
        "---\nname: test\n...\n"
        "我\two\t100\n"
        "的\tde\t100\n"
        "电\tdian\t100\n"
        "脑\tnao\t100\n"
        "花\thua\t100\n"
        "坏\thuai\t100\n"
        "了\tle\t100\n"
        "苹\tping\t100\n"
        "果\tguo\t100\n"
        "手\tshou\t100\n"
        "机\tji\t100\n"
        "华\thua\t100\n"
        "为\twei\t100\n"
        "今\tjin\t100\n"
        "天\ttian\t100\n"
        "新\txin\t100\n"
        "心\txin\t100\n"
        "情\tqing\t100\n"
        "很\then\t100\n"
        "好\thao\t100\n"
        "点\tdian\t1000\n"
        "个\tge\t1000\n"
        "外\twai\t1000\n"
        "卖\tmai\t900\n"
        "买\tmai\t800\n"
        "我们\two men\t50\n";  // multi-char word should be ignored by CharReadings

    std::unordered_map<uint32_t, std::vector<std::string>> table;
    table[singleCp("我")] = {"wo"};
    table[singleCp("的")] = {"de"};
    table[singleCp("电")] = {"dian"};
    table[singleCp("脑")] = {"nao"};
    table[singleCp("花")] = {"hua"};
    table[singleCp("坏")] = {"huai"};
    table[singleCp("了")] = {"le"};
    table[singleCp("苹")] = {"ping"};
    table[singleCp("果")] = {"guo"};
    table[singleCp("手")] = {"shou"};
    table[singleCp("机")] = {"ji"};
    table[singleCp("华")] = {"hua"};
    table[singleCp("为")] = {"wei"};
    table[singleCp("今")] = {"jin"};
    table[singleCp("天")] = {"tian"};
    table[singleCp("新")] = {"xin"};
    table[singleCp("心")] = {"xin"};
    table[singleCp("情")] = {"qing"};
    table[singleCp("很")] = {"hen"};
    table[singleCp("好")] = {"hao"};
    auto lookup = [&table](uint32_t cp) -> std::vector<std::string> {
      auto it = table.find(cp);
      return it == table.end() ? std::vector<std::string>{} : it->second;
    };

    check("CharReadings 解析单字读音",
          zg::CharReadings::instance().loadFromDictBuffer(miniDict) &&
              !zg::CharReadings::instance().readingsOf(singleCp("坏")).empty());

    // Omission typo: 我的电脑花了 -> 我的电脑坏了
    zg::SentenceGuessRequest req1;
    req1.candidate = "我的电脑花了";
    req1.rawInput = "wodediannaohuale";
    req1.reading = "wo de dian nao hua le";
    const std::vector<zg::GuessPositionLogits> pos1 = {
        keepPos("我"),
        keepPos("的"),
        keepPos("电"),
        keepPos("脑"),
        suggestPos(0.01, "坏", 0.92),
        keepPos("了"),
    };
    const auto res1 = zg::scoreSentenceGuess(req1, pos1, lookup);
    check("全拼漏键错句纠正为 我的电脑坏了",
          res1.has_value() && res1->text == "我的电脑坏了" && res1->edits == 1);

    // Unrelated rewrite blocked: 苹果手机 -x-> 华为手机
    zg::SentenceGuessRequest req2;
    req2.candidate = "苹果手机";
    req2.rawInput = "pingguoshouji";
    req2.reading = "ping guo shou ji";
    const std::vector<zg::GuessPositionLogits> pos2 = {
        suggestPos(0.02, "华", 0.85),
        suggestPos(0.02, "为", 0.85),
        keepPos("手"),
        keepPos("机"),
    };
    const auto res2 = zg::scoreSentenceGuess(req2, pos2, lookup);
    check("高按键距离的无关替换被拦截", !res2.has_value());

    // Protected word respected
    zg::SentenceGuessRequest req3;
    req3.candidate = "今天新情很好";
    req3.rawInput = "jintianxinqinghenhao";
    req3.reading = "jin tian xin qing hen hao";
    req3.protectedWords.insert("今天新情很好");
    const std::vector<zg::GuessPositionLogits> pos3 = {
        keepPos("今"),
        keepPos("天"),
        suggestPos(0.01, "心", 0.95),
        keepPos("情"),
        keepPos("很"),
        keepPos("好"),
    };
    check("用户词保护列表生效", !zg::scoreSentenceGuess(req3, pos3, lookup).has_value());

    // V3: Dictionary >=3-char proper noun protection (明日方舟好玩 must NOT become 明日方最好玩)
    table[singleCp("明")] = {"ming"};
    table[singleCp("日")] = {"ri"};
    table[singleCp("方")] = {"fang"};
    table[singleCp("舟")] = {"zhou"};
    table[singleCp("最")] = {"zui"};
    table[singleCp("玩")] = {"wan"};
    table[singleCp("挑")] = {"tiao"};
    table[singleCp("起")] = {"qi"};
    table[singleCp("气")] = {"qi"};
    table[singleCp("不")] = {"bu"};
    table[singleCp("咋")] = {"za"};
    table[singleCp("地")] = {"di", "de"};
    table[singleCp("觉")] = {"jue", "jiao"};
    auto dictFn = [](const std::string &w) -> bool {
      return w == "明日方舟" || w == "好玩" || w == "天气" || w == "挑起" || w == "今天";
    };

    zg::SentenceGuessRequest reqProper;
    reqProper.candidate = "明日方舟好玩";
    reqProper.rawInput = "mkrifhvzhcwj";
    reqProper.reading = "ming ri fang zhou hao wan";
    reqProper.schema = "zheguang_flypy";
    reqProper.doublePinyin = true;
    const std::vector<zg::GuessPositionLogits> posProper = {
        keepPos("明"),
        keepPos("日"),
        keepPos("方"),
        suggestPos(0.01, "最", 0.90),
        keepPos("好"),
        keepPos("玩"),
    };
    check("词典专名保护拦截 明日方舟 -> 明日方最",
          !zg::scoreSentenceGuess(reqProper, posProper, lookup, false, dictFn).has_value());

    // V3: Strict double-pinyin neighbor cost rejects qi<->di and tiao<->jiao, accepts tiao(tn)<->tian(tm)
    const double dpNear = zg::guessSyllablePairCost("tiao", "tian", true, "zheguang_flypy");
    const double dpFar1 = zg::guessSyllablePairCost("qi", "di", true, "zheguang_flypy");
    const double dpFar2 = zg::guessSyllablePairCost("tiao", "jiao", true, "zheguang_flypy");
    check("双拼邻键 tn<->tm 代价低且非邻键 qi<->di 与 tiao<->jiao 被拦",
          dpNear < 0.70 && dpFar1 >= 2.2 && dpFar2 >= 2.2);

    // V3: 2-char [MASK][MASK] span scoring corrects 今天挑起不咋地 -> 今天天气不咋地
    zg::SentenceGuessRequest reqSpan;
    reqSpan.candidate = "今天挑起不咋地";
    reqSpan.rawInput = "jbtmtnqibuzadi";
    reqSpan.reading = "jin tian tiao qi bu za di";
    reqSpan.schema = "zheguang_flypy";
    reqSpan.doublePinyin = true;
    zg::GuessSpanLogits sp;
    sp.startIndex = 2;
    sp.first.origLogProb = static_cast<float>(std::log(1e-5));
    sp.first.topK = {{"天", static_cast<float>(std::log(0.012))},
                     {"觉", static_cast<float>(std::log(0.014))}};
    sp.second.origLogProb = static_cast<float>(std::log(1e-5));
    sp.second.topK = {{"得", static_cast<float>(std::log(0.75))},
                      {"气", static_cast<float>(std::log(0.018))}};
    const auto spanRes = zg::scoreSentenceGuessSpans(reqSpan, {sp}, lookup, dictFn);
    check("双字跨度纠错命中 今天挑起不咋地 -> 今天天气不咋地",
          spanRes.has_value() && spanRes->text == "今天天气不咋地" && spanRes->edits == 2);

    // V4: Homophone-lexicon proposer + msime reranker selection
    const auto topMai = zg::CharReadings::instance().topCharsForSyllable("mai", 8);
    check("CharReadings 音节高频字索引按权重排序",
          topMai.size() == 2 && topMai[0] == "卖" && topMai[1] == "买");
    table[singleCp("点")] = {"dian"};
    table[singleCp("个")] = {"ge"};
    table[singleCp("外")] = {"wai"};
    table[singleCp("买")] = {"mai"};
    table[singleCp("卖")] = {"mai"};
    auto dictV4 = [](const std::string &w) -> bool {
      return w == "外卖" || w == "奶茶";
    };
    zg::SentenceGuessRequest reqV4;
    reqV4.candidate = "点个外买";
    reqV4.rawInput = "diangewaimai";
    reqV4.reading = "dian ge wai mai";
    const auto homoProps = zg::proposeHomophoneLexiconCandidates(reqV4, lookup, dictV4);
    bool proposedWaimai = false;
    for (const auto &p : homoProps) {
      if (p.text == "点个外卖" && p.edits == 1 && p.totalKeyCost == 0.0) {
        proposedWaimai = true;
      }
    }
    check("同音词库召回命中 点个外买 -> 点个外卖", proposedWaimai);

    // Reranker selection accepts strong semantic gain and rejects weak gain
    const std::vector<zg::GuessProposal> rProps = {
        {"点个外卖", 0.0, 1, 0.85, 0.0},
        {"点个外脉", 0.0, 1, 0.0, 0.0},
    };
    const auto picked = zg::selectBestRerankedGuess(reqV4, rProps, {-4.20f, -2.50f, -4.10f});
    check("阶段二重排正确选中高语义增益候选 点个外卖",
          picked.has_value() && picked->text == "点个外卖");
    const auto rejected = zg::selectBestRerankedGuess(reqV4, rProps, {-2.50f, -2.45f, -3.50f});
    check("阶段二重排拦截低语义增益误改", !rejected.has_value());

    // V5: Keyboard Word-Lattice proposer (raw DP neighbors, 7-char sentence, Viterbi boundary repair)
    table[singleCp("想")] = {"xiang"};
    table[singleCp("廷")] = {"ting"};
    table[singleCp("出")] = {"chu"};
    table[singleCp("去")] = {"qu"};
    table[singleCp("匿")] = {"ni"};
    table[singleCp("名")] = {"ming"};
    table[singleCp("吗")] = {"ma"};
    table[singleCp("你")] = {"ni"};
    table[singleCp("许")] = {"xu"};
    table[singleCp("晴")] = {"qing"};
    auto v5Words = [](const std::string &sylKey) -> std::vector<zg::GuessSyllableWord> {
      if (sylKey == "ming tian") return {{"明天", 50000}};
      if (sylKey == "qi shi") return {{"其实", 244945}};
      if (sylKey == "qi shi wo") return {{"其实我", 5506}};
      if (sylKey == "xin qing") return {{"心情", 20000}};
      return {};
    };
    auto v5Dict = [](const std::string &w) -> bool {
      return w == "明廷" || w == "明天" || w == "出去" || w == "匿名" ||
             w == "许晴" || w == "心情" || w == "今天" || w == "很好";
    };

    zg::SentenceGuessRequest reqV5a;
    reqV5a.candidate = "我想明廷出去玩";
    reqV5a.rawInput = "woxlmktkiuquwj";
    reqV5a.schema = "zheguang_flypy";
    reqV5a.doublePinyin = true;
    const auto latticeA = zg::proposeKeyboardLatticeCandidates(reqV5a, lookup, v5Dict, v5Words);
    bool gotMingtian = false;
    for (const auto &p : latticeA) {
      if (p.text == "我想明天出去玩" && p.edits == 1 && p.totalKeyCost <= 0.60) {
        gotMingtian = true;
      }
    }
    check("V5 键盘词格召回命中 我想明廷出去玩 -> 我想明天出去玩", gotMingtian);

    // V5 raw double-pinyin key neighbor matching: xv -> xb (许晴 -> 心情)
    zg::SentenceGuessRequest reqV5b;
    reqV5b.candidate = "今天许晴很好";
    reqV5b.rawInput = "jbtmxvqkhfhc";
    reqV5b.schema = "zheguang_flypy";
    reqV5b.doublePinyin = true;
    const auto latticeB = zg::proposeKeyboardLatticeCandidates(reqV5b, lookup, v5Dict, v5Words);
    bool gotXinqing = false;
    for (const auto &p : latticeB) {
      if (p.text == "今天心情很好" && p.edits == 2 && p.totalKeyCost <= 0.60) {
        gotXinqing = true;
      }
    }
    check("V5 双拼原码邻键 xv->xb 召回 今天许晴很好 -> 今天心情很好", gotXinqing);

    auto multiple = reqV5a;
    multiple.candidate = "起是我想明廷出去玩";
    multiple.rawInput = "qiuiwoxlmktkiuquwj";
    const auto joint = zg::proposeKeyboardLatticeCandidates(multiple, lookup, v5Dict, v5Words);
    bool combined = false;
    for (const auto &p : joint) {
      if (p.text == "其实我想明天出去玩" && p.edits == 3 && p.totalKeyCost <= 0.60) {
        combined = true;
      }
    }
    check("同一候选同时修复句首同音和句中邻键", combined && joint.size() <= 28);
    multiple.protectedWords.insert("起是");
    const auto locked = zg::proposeKeyboardLatticeCandidates(multiple, lookup, v5Dict, v5Words);
    bool keptPrefix = !locked.empty();
    for (const auto &p : locked) {
      keptPrefix = keptPrefix && p.text.rfind("起是", 0) == 0;
    }
    check("组合与跨词窗口都保留用户保护的片段", keptPrefix);
    check("多音字的未输入读音不能获得同音零代价",
          zg::guessKeystrokeCost("hang", {"xing", "hang"}, {"xing"}, false, "") > 0 &&
          zg::guessKeystrokeCost("", {"xing", "hang"}, {"xing"}, false, "") == 0);
  }

  // 5. Slot-2 insertion & deduplication
  {
    zg::Candidates items = {
        {"我的电脑花了", ""},
        {"我的电脑", ""},
        {"我的电脑坏了", ""},
        {"我的", ""},
    };
    const auto merged = zg::insertGuessCandidate(items, "我的电脑坏了");
    check("猜测候选插到二号位并标记 guessed 与 预测",
          merged.size() == 4 &&
              merged[0].text == "我的电脑花了" && !merged[0].guessed &&
              merged[1].text == "我的电脑坏了" && merged[1].guessed &&
              merged[1].comment == "预测" &&
              merged[2].text == "我的电脑" &&
              merged[3].text == "我的");

    const auto sameAsFirst = zg::insertGuessCandidate(items, "我的电脑花了");
    check("猜测与一号位相同则不重复插入",
          sameAsFirst.size() == 4 && !sameAsFirst[0].guessed && !sameAsFirst[1].guessed);
  }

  // 6. SentenceGuessWorker async debounce, superseding, and cancellation
  {
    zg::SentenceGuessWorker worker;
    std::atomic<int> calls{0};
    std::atomic<uint64_t> readyGen{0};
    worker.setCustomInferForTest([&calls](const zg::SentenceGuessRequest &req) -> std::string {
      ++calls;
      if (req.candidate == "我的电脑花了") {
        return "我的电脑坏了";
      }
      return {};
    });
    worker.setReadyCallback([&readyGen](uint64_t /*sid*/, uint64_t gen) {
      readyGen.store(gen, std::memory_order_relaxed);
    });

    zg::SentenceGuessRequest r1;
    r1.candidate = "我的电";
    r1.rawInput = "wodedian";
    zg::SentenceGuessRequest r2;
    r2.candidate = "我的电脑花了";
    r2.rawInput = "wodediannaohuale";

    // Schedule gen 1 then quickly supersede with gen 2
    worker.schedule(1, 1, r1, 60);
    worker.schedule(1, 2, r2, 30);

    for (int i = 0; i < 60 && readyGen.load(std::memory_order_relaxed) != 2; ++i) {
      std::this_thread::sleep_for(std::chrono::milliseconds(10));
    }
    check("后一次输入取代旧防抖任务并只执行最新代次",
          readyGen.load(std::memory_order_relaxed) == 2 && calls.load() == 1);

    const auto stale = worker.takeReady(1, 1);
    check("旧代次无法取走新结果", !stale.has_value());

    const auto fresh = worker.takeReady(1, 2);
    check("当前代次取回猜测整句", fresh.has_value() && *fresh == "我的电脑坏了");

    // Schedule and cancel before debounce fires
    worker.schedule(1, 3, r2, 80);
    worker.cancel(1);
    std::this_thread::sleep_for(std::chrono::milliseconds(120));
    check("取消后不再触发推理", calls.load() == 1);

    worker.shutdown();
  }

  // 7. Settings roundtrip (in isolated temp dir)
  {
    const auto tmpRoot =
        std::filesystem::temp_directory_path() / "zg_test_sentence_guess_settings";
    std::error_code ec;
    std::filesystem::remove_all(tmpRoot, ec);
    std::filesystem::create_directories(tmpRoot, ec);
    const std::string tmpStr = zg::pathToUtf8(tmpRoot);

#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", tmpStr.c_str());
#else
    const char *prevHome = std::getenv("ZHEGUANG_HOME");
    const std::string savedHome = prevHome ? prevHome : "";
    const bool hadHome = prevHome != nullptr;
    const char *prevXdg = std::getenv("XDG_CONFIG_HOME");
    const std::string savedXdg = prevXdg ? prevXdg : "";
    const bool hadXdg = prevXdg != nullptr;
    setenv("ZHEGUANG_HOME", tmpStr.c_str(), 1);
    setenv("XDG_CONFIG_HOME", tmpStr.c_str(), 1);
#endif

    zg::Settings s = zg::Settings::load();
    check("sentenceGuess 默认关闭", !s.sentenceGuess && s.sentenceGuessModelRevision == 0);
    s.sentenceGuess = true;
    s.sentenceGuessModelRevision = 5;
    check("settings.conf 保存成功", s.save());

    const zg::Settings loaded = zg::Settings::load();
    check("settings.conf 正确读写 sentence_guess 与 revision",
          loaded.sentenceGuess && loaded.sentenceGuessModelRevision == 5);

#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", "");
#else
    if (hadHome) {
      setenv("ZHEGUANG_HOME", savedHome.c_str(), 1);
    } else {
      unsetenv("ZHEGUANG_HOME");
    }
    if (hadXdg) {
      setenv("XDG_CONFIG_HOME", savedXdg.c_str(), 1);
    } else {
      unsetenv("XDG_CONFIG_HOME");
    }
#endif
    std::filesystem::remove_all(tmpRoot, ec);
  }

  // 8. Proposal source tagging & detailed rerank selection diagnostics
  {
    zg::SentenceGuessRequest req;
    req.candidate = "点个外买";
    req.rawInput = "diangewaimai";
    req.reading = "dian ge wai mai";
    req.doublePinyin = false;

    const auto emptySel = zg::selectBestRerankedGuessDetailed(req, {}, {-3.0f});
    check("空提案拒绝原因 empty_proposals", emptySel.rejectedReason == "empty_proposals");

    zg::GuessProposal p1;
    p1.text = "点个外卖";
    p1.totalKeyCost = 0.0;
    p1.edits = 1;
    p1.lexAdj = 0.85;
    p1.source = zg::CandidateSource::HomophoneLexicon;
    const auto lowDelta =
        zg::selectBestRerankedGuessDetailed(req, {p1}, {-3.0f, -2.8f});
    check("低于 minDelta 拒绝原因 below_min_delta",
          !lowDelta.result.has_value() && lowDelta.rejectedReason == "below_min_delta");

    zg::GuessProposal p2;
    p2.text = "点个外卖";
    p2.totalKeyCost = 0.5;
    p2.edits = 1;
    p2.lexAdj = 0.0;
    p2.source = zg::CandidateSource::MacBert;
    const auto lowThresh =
        zg::selectBestRerankedGuessDetailed(req, {p2}, {-3.0f, -2.2f});
    check("低于 threshold 拒绝原因 below_threshold",
          !lowThresh.result.has_value() && lowThresh.rejectedReason == "below_threshold");

    const auto accepted =
        zg::selectBestRerankedGuessDetailed(req, {p1}, {-4.2f, -2.5f});
    check("高分提案 accepted 并保留来源",
          accepted.result.has_value() && accepted.result->text == "点个外卖" &&
              accepted.rejectedReason == "accepted" &&
              accepted.winningProposal.has_value() &&
              accepted.winningProposal->source == zg::CandidateSource::HomophoneLexicon);
  }

  if (failures == 0) {
    std::puts("OK: 智能预测核心用例全部通过");
  }
  return failures == 0 ? 0 : 1;
}
