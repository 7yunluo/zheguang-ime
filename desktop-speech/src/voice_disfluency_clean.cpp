// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "voice_disfluency_clean.h"

#include <algorithm>
#include <cstdint>
#include <optional>
#include <unordered_set>
#include <utility>
#include <vector>

#include "core/text.h"

namespace zg::speech {
namespace {

bool isHanCp(uint32_t cp) {
  return cp >= 0x4E00u && cp <= 0x9FFFu;
}

bool isWsCp(uint32_t cp) {
  return cp == ' ' || cp == '\t' || cp == '\r' || cp == '\n' || cp == 0x3000u || cp == 0x00A0u;
}

bool isPauseSepCp(uint32_t cp) {
  return cp == 0xFF0Cu || cp == ',' || cp == 0x3001u || isWsCp(cp);  // ， , 、 ws
}

bool isMidBoundaryCp(uint32_t cp) {
  return isPauseSepCp(cp) || cp == 0xFF1Bu || cp == ';' || cp == 0xFF1Au || cp == ':';
}

bool isSentenceEndCp(uint32_t cp) {
  return cp == 0x3002u || cp == 0xFF1Fu || cp == 0xFF01u || cp == '.' || cp == '?' ||
         cp == '!' || cp == 0xFF1Bu || cp == ';';
}

bool isPauseOrEndCp(uint32_t cp) {
  return isMidBoundaryCp(cp) || isSentenceEndCp(cp);
}

bool isClauseBreakCp(uint32_t cp) {
  return cp == 0xFF0Cu || cp == ',' || cp == 0x3002u || cp == 0xFF1Fu || cp == 0xFF01u ||
         cp == '?' || cp == '!' || cp == 0xFF1Bu || cp == ';' || cp == 0xFF1Au || cp == ':' ||
         cp == '\n';
}

bool isDigitCp(uint32_t cp) {
  return cp >= '0' && cp <= '9';
}

bool isCnNumCp(uint32_t cp) {
  switch (cp) {
    case 0x96F6u: case 0x3007u: case 0x4E00u: case 0x4E8Cu: case 0x4E24u:
    case 0x4E09u: case 0x56DBu: case 0x4E94u: case 0x516Du: case 0x4E03u:
    case 0x516Bu: case 0x4E5Du: case 0x5341u: case 0x767Eu: case 0x5343u:
    case 0x4E07u: case 0x4EBFu:
      return true;
    default:
      return false;
  }
}

bool isCnSmallNumCp(uint32_t cp) {
  switch (cp) {
    case 0x96F6u: case 0x4E00u: case 0x4E8Cu: case 0x4E24u: case 0x4E09u:
    case 0x56DBu: case 0x4E94u: case 0x516Du: case 0x4E03u: case 0x516Bu:
    case 0x4E5Du: case 0x5341u:
      return true;
    default:
      return false;
  }
}

std::string joinSlice(const std::vector<std::string> &chars, size_t start, size_t end) {
  std::string out;
  for (size_t i = start; i < end && i < chars.size(); ++i) out += chars[i];
  return out;
}

bool allHanChars(const std::vector<std::string> &chars, size_t start, size_t end) {
  if (start >= end || end > chars.size()) return false;
  for (size_t i = start; i < end; ++i) {
    if (!isHanCp(zg::utf8Codepoint(chars[i]))) return false;
  }
  return true;
}

bool matchesWordsAt(const std::vector<std::string> &chars,
                    size_t pos,
                    const std::vector<std::string> &pat) {
  if (pos + pat.size() > chars.size()) return false;
  for (size_t k = 0; k < pat.size(); ++k) {
    if (chars[pos + k] != pat[k]) return false;
  }
  return true;
}

std::vector<std::vector<std::string>> splitList(std::initializer_list<const char *> items) {
  std::vector<std::vector<std::string>> out;
  out.reserve(items.size());
  for (const char *s : items) out.push_back(zg::utf8Split(s));
  return out;
}

size_t matchFillerAt(const std::vector<std::string> &chars, size_t pos, bool allowAh) {
  if (pos >= chars.size()) return 0;
  // Repeated single hesitation particles: 嗯+, 呃+, 额+, (optional 啊+)
  const std::string &c0 = chars[pos];
  if (c0 == "嗯" || c0 == "呃" || c0 == "额" || (allowAh && c0 == "啊")) {
    // Check multi-char filler first: 呃那个 / 嗯那个
    if (pos + 2 < chars.size() && (c0 == "呃" || c0 == "嗯") &&
        chars[pos + 1] == "那" && chars[pos + 2] == "个") {
      return 3;
    }
    size_t len = 1;
    while (pos + len < chars.size() && chars[pos + len] == c0) ++len;
    return len;
  }
  static const auto kMulti = splitList({"就是那个", "就是说", "然后呢", "其实呢", "那个"});
  for (const auto &pat : kMulti) {
    if (matchesWordsAt(chars, pos, pat)) return pat.size();
  }
  return 0;
}

bool isStutterSingleChar(const std::string &ch) {
  static const std::unordered_set<std::string> kSet = {
      "我", "你", "他", "她", "它", "这", "那", "就", "是", "在", "有", "不",
      "要", "想", "说", "把", "给", "会", "能", "也", "都", "很", "太", "还",
  };
  return kSet.find(ch) != kSet.end();
}

bool isProtectedAA(const std::string &pair) {
  static const std::unordered_set<std::string> kSet = {
      "慢慢", "看看", "好好", "试试", "天天", "刚刚", "往往", "常常", "小小", "大大",
      "早早", "悄悄", "轻轻", "多多", "少少", "高高", "低低", "远远", "近近", "静静",
      "紧紧", "稳稳", "顺顺", "乖乖", "棒棒", "美美", "甜甜", "暖暖", "满满", "空空",
      "重重", "层层", "步步", "次次", "年年", "月月", "日日", "时时", "处处", "人人",
      "家家", "个个", "件件", "条条", "句句", "字字", "点点", "滴滴", "偷偷", "偏偏",
      "仅仅", "渐渐", "纷纷", "默默", "念念", "妈妈", "爸爸", "哥哥", "姐姐", "弟弟",
      "妹妹", "爷爷", "奶奶", "叔叔", "阿姨", "宝宝", "狗狗", "猫猫", "星星", "泡泡",
      "谢谢", "拜拜", "哈哈", "呵呵", "嘿嘿", "嘻嘻", "啦啦", "稍微",
  };
  return kSet.find(pair) != kSet.end();
}

bool isProtectedABAB(const std::string &phrase) {
  static const std::unordered_set<std::string> kSet = {
      "商量", "讨论", "研究", "考虑", "休息", "打听", "收拾", "活动", "放松", "了解",
      "锻炼", "热闹", "开心", "高兴", "轻松", "舒服", "暖和", "凉快", "干净", "清楚",
      "明白", "学习", "练习", "检查", "测试", "体验", "感受", "整理", "处理", "准备",
      "联系", "沟通", "帮忙", "打扮", "折腾", "介绍", "琢磨", "溜达", "散步", "逛逛",
      "参考", "对照", "核对", "确认", "思考", "反思", "冷静", "调整", "适应", "配合",
      "演示", "示范", "比划", "商议", "切磋", "交流", "汇报", "复盘", "总结", "回顾",
  };
  return kSet.find(phrase) != kSet.end();
}

bool isEntityIntroChar(const std::string &ch) {
  static const std::unordered_set<std::string> kSet = {
      "给", "找", "叫", "把", "去", "到", "用", "发", "买", "选", "看", "在",
      "跟", "和", "向", "对", "约", "问", "带", "送", "寄", "改", "换", "写",
      "是", "成", "为", "让", "请",
  };
  return kSet.find(ch) != kSet.end();
}

std::pair<std::string, int> removeFillers(const std::string &input) {
  auto chars = zg::utf8Split(input);
  int removed = 0;

  // 1. Leading fillers followed by pause sep
  while (!chars.empty()) {
    const size_t flen = matchFillerAt(chars, 0, /*allowAh=*/true);
    if (flen == 0 || flen >= chars.size()) break;
    size_t sepEnd = flen;
    while (sepEnd < chars.size() && isPauseSepCp(zg::utf8Codepoint(chars[sepEnd]))) ++sepEnd;
    if (sepEnd == flen || sepEnd >= chars.size()) break;
    bool allPunct = true;
    for (size_t k = sepEnd; k < chars.size(); ++k) {
      if (!isPauseOrEndCp(zg::utf8Codepoint(chars[k]))) {
        allPunct = false;
        break;
      }
    }
    if (allPunct) break;
    chars.erase(chars.begin(), chars.begin() + static_cast<ptrdiff_t>(sepEnd));
    ++removed;
  }

  // 2. Mid-clause fillers bounded by pause/clause punctuation
  bool changed = true;
  while (changed) {
    changed = false;
    for (size_t i = 0; i < chars.size(); ++i) {
      const uint32_t c0 = zg::utf8Codepoint(chars[i]);
      if (!isMidBoundaryCp(c0) || isWsCp(c0)) continue;
      size_t j = i + 1;
      while (j < chars.size() && isWsCp(zg::utf8Codepoint(chars[j]))) ++j;
      const size_t flen = matchFillerAt(chars, j, /*allowAh=*/false);
      if (flen == 0) continue;
      size_t k = j + flen;
      while (k < chars.size() && isWsCp(zg::utf8Codepoint(chars[k]))) ++k;
      if (k < chars.size() && isMidBoundaryCp(zg::utf8Codepoint(chars[k])) &&
          !isWsCp(zg::utf8Codepoint(chars[k]))) {
        chars.erase(chars.begin() + static_cast<ptrdiff_t>(i + 1),
                    chars.begin() + static_cast<ptrdiff_t>(k + 1));
        ++removed;
        changed = true;
        break;
      }
    }
  }

  // 3. Space-wrapped fillers
  changed = true;
  while (changed) {
    changed = false;
    for (size_t i = 0; i < chars.size(); ++i) {
      if (!isWsCp(zg::utf8Codepoint(chars[i]))) continue;
      size_t j = i;
      while (j < chars.size() && isWsCp(zg::utf8Codepoint(chars[j]))) ++j;
      const size_t flen = matchFillerAt(chars, j, /*allowAh=*/false);
      if (flen == 0) continue;
      size_t k = j + flen;
      if (k < chars.size() && isWsCp(zg::utf8Codepoint(chars[k]))) {
        while (k < chars.size() && isWsCp(zg::utf8Codepoint(chars[k]))) ++k;
        const bool hanLeft = (i > 0 && isHanCp(zg::utf8Codepoint(chars[i - 1])));
        const bool hanRight = (k < chars.size() && isHanCp(zg::utf8Codepoint(chars[k])));
        chars.erase(chars.begin() + static_cast<ptrdiff_t>(i),
                    chars.begin() + static_cast<ptrdiff_t>(k));
        if (!(hanLeft && hanRight) && i > 0 && i < chars.size()) {
          chars.insert(chars.begin() + static_cast<ptrdiff_t>(i), " ");
        }
        ++removed;
        changed = true;
        break;
      }
    }
  }

  return {joinSlice(chars, 0, chars.size()), removed};
}

std::pair<std::string, int> collapseStutters(const std::string &input) {
  auto chars = zg::utf8Split(input);
  int collapsed = 0;

  // 1. 2..4 char immediate phrase repeat (allowing pause separators between repeats)
  for (int guard = 0; guard < 8; ++guard) {
    bool changed = false;
    std::vector<std::string> next;
    next.reserve(chars.size());
    size_t i = 0;
    while (i < chars.size()) {
      bool matched = false;
      if (isHanCp(zg::utf8Codepoint(chars[i]))) {
        for (size_t len = 4; len >= 2; --len) {
          if (i + len > chars.size() || !allHanChars(chars, i, i + len)) continue;
          const std::string phrase = joinSlice(chars, i, i + len);
          if (len == 2 && (isProtectedABAB(phrase) || chars[i] == chars[i + 1])) continue;
          size_t sepEnd = i + len;
          while (sepEnd < chars.size() && isPauseSepCp(zg::utf8Codepoint(chars[sepEnd]))) ++sepEnd;
          if (sepEnd + len <= chars.size() && joinSlice(chars, sepEnd, sepEnd + len) == phrase) {
            for (size_t k = 0; k < len; ++k) next.push_back(chars[i + k]);
            size_t end = sepEnd + len;
            while (true) {
              size_t ns = end;
              while (ns < chars.size() && isPauseSepCp(zg::utf8Codepoint(chars[ns]))) ++ns;
              if (ns + len <= chars.size() && joinSlice(chars, ns, ns + len) == phrase) {
                end = ns + len;
              } else {
                break;
              }
            }
            i = end;
            ++collapsed;
            changed = true;
            matched = true;
            break;
          }
        }
      }
      if (!matched) {
        next.push_back(chars[i]);
        ++i;
      }
    }
    chars = std::move(next);
    if (!changed) break;
  }

  // 2. Single-char stutter collapse (protecting AA & AABB)
  std::vector<std::string> out;
  out.reserve(chars.size());
  size_t i = 0;
  while (i < chars.size()) {
    const std::string &ch = chars[i];
    if (isStutterSingleChar(ch) && !isProtectedAA(ch + ch)) {
      size_t end = i + 1;
      int repeats = 1;
      while (end < chars.size()) {
        size_t sep = end;
        while (sep < chars.size() && isPauseSepCp(zg::utf8Codepoint(chars[sep]))) ++sep;
        if (sep < chars.size() && chars[sep] == ch) {
          end = sep + 1;
          ++repeats;
        } else {
          break;
        }
      }
      const bool isAabb = (repeats == 2 && end + 1 < chars.size() &&
                           isHanCp(zg::utf8Codepoint(chars[end])) && chars[end] == chars[end + 1]);
      if (repeats >= 2 && !isAabb) {
        out.push_back(ch);
        i = end;
        ++collapsed;
        continue;
      }
    }
    out.push_back(chars[i]);
    ++i;
  }
  return {joinSlice(out, 0, out.size()), collapsed};
}

enum class SlotType { kDate, kDay, kClock, kQuantity, kNumber, kNone };

struct SlotMatch {
  SlotType type = SlotType::kNone;
  size_t len = 0;
};

size_t matchAsciiNumAt(const std::vector<std::string> &chars, size_t pos) {
  size_t i = pos;
  while (i < chars.size() && isDigitCp(zg::utf8Codepoint(chars[i]))) ++i;
  if (i == pos) return 0;
  if (i + 1 < chars.size() && chars[i] == "." && isDigitCp(zg::utf8Codepoint(chars[i + 1]))) {
    ++i;
    while (i < chars.size() && isDigitCp(zg::utf8Codepoint(chars[i]))) ++i;
  }
  if (i < chars.size() && chars[i] == "%") ++i;
  return i - pos;
}

size_t matchCnNumAt(const std::vector<std::string> &chars, size_t pos) {
  size_t i = pos;
  while (i < chars.size() && isCnNumCp(zg::utf8Codepoint(chars[i]))) ++i;
  return i - pos;
}

size_t matchMeasureAt(const std::vector<std::string> &chars, size_t pos) {
  static const auto kTwo = splitList({"分钟", "小时", "公里", "公斤", "毫升", "厘米", "毫米", "千米"});
  for (const auto &p : kTwo) {
    if (matchesWordsAt(chars, pos, p)) return 2;
  }
  static const std::unordered_set<std::string> kOne = {
      "个", "人", "位", "名", "次", "遍", "天", "年", "月", "日", "号", "岁",
      "秒", "元", "块", "米", "斤", "件", "条", "张", "本", "页", "家", "款",
      "台", "辆", "度", "折", "倍", "份", "杯", "盒", "瓶", "箱", "包",
  };
  if (pos < chars.size() && kOne.find(chars[pos]) != kOne.end()) return 1;
  return 0;
}

std::optional<SlotMatch> matchHeadSlot(const std::vector<std::string> &chars, size_t pos) {
  if (pos >= chars.size()) return std::nullopt;

  // 1. Date: (1-2 digits | 1-2 cnSmall) 月 (1-2 digits | 1-3 cnSmall) [日号]
  {
    size_t i = pos;
    size_t mLen = 0;
    while (i < chars.size() && mLen < 2 && isDigitCp(zg::utf8Codepoint(chars[i]))) { ++i; ++mLen; }
    if (mLen == 0) {
      while (i < chars.size() && mLen < 2 && isCnSmallNumCp(zg::utf8Codepoint(chars[i]))) { ++i; ++mLen; }
    }
    if (mLen > 0 && i < chars.size() && chars[i] == "月") {
      ++i;
      size_t dLen = 0;
      const size_t ds = i;
      while (i < chars.size() && dLen < 2 && isDigitCp(zg::utf8Codepoint(chars[i]))) { ++i; ++dLen; }
      if (dLen == 0) {
        i = ds;
        while (i < chars.size() && dLen < 3 && isCnSmallNumCp(zg::utf8Codepoint(chars[i]))) { ++i; ++dLen; }
      }
      if (dLen > 0 && i < chars.size() && (chars[i] == "日" || chars[i] == "号")) {
        return SlotMatch{SlotType::kDate, (i + 1) - pos};
      }
    }
  }

  // 2. Clock: HH:MM or (1-2 digits | 1-3 cnSmall) 点 (...)
  {
    size_t i = pos;
    size_t hDigits = 0;
    while (i < chars.size() && hDigits < 2 && isDigitCp(zg::utf8Codepoint(chars[i]))) { ++i; ++hDigits; }
    if (hDigits > 0 && i + 2 < chars.size() && chars[i] == ":" &&
        isDigitCp(zg::utf8Codepoint(chars[i + 1])) && isDigitCp(zg::utf8Codepoint(chars[i + 2]))) {
      return SlotMatch{SlotType::kClock, (i + 3) - pos};
    }
    i = pos;
    size_t hLen = 0;
    while (i < chars.size() && hLen < 2 && isDigitCp(zg::utf8Codepoint(chars[i]))) { ++i; ++hLen; }
    if (hLen == 0) {
      while (i < chars.size() && hLen < 3 && isCnSmallNumCp(zg::utf8Codepoint(chars[i]))) { ++i; ++hLen; }
    }
    if (hLen > 0 && i < chars.size() && chars[i] == "点") {
      ++i;
      if (i < chars.size() && (chars[i] == "半" || chars[i] == "整")) {
        ++i;
      } else {
        size_t mLen = 0;
        const size_t ms = i;
        while (i < chars.size() && mLen < 2 && isDigitCp(zg::utf8Codepoint(chars[i]))) { ++i; ++mLen; }
        if (mLen == 0) {
          i = ms;
          while (i < chars.size() && mLen < 3 && isCnSmallNumCp(zg::utf8Codepoint(chars[i]))) { ++i; ++mLen; }
        }
        if (mLen > 0 && i < chars.size() && chars[i] == "分") ++i;
      }
      return SlotMatch{SlotType::kClock, i - pos};
    }
  }

  // 3. Day / time-of-day words
  static const auto kDays = splitList({
      "大后天", "大前天", "今天", "明天", "后天", "昨天", "前天",
      "下周一", "下周二", "下周三", "下周四", "下周五", "下周六", "下周日", "下周天",
      "本周一", "本周二", "本周三", "本周四", "本周五", "本周六", "本周日", "本周天",
      "周一", "周二", "周三", "周四", "周五", "周六", "周日", "周天",
      "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日", "星期天",
      "礼拜一", "礼拜二", "礼拜三", "礼拜四", "礼拜五", "礼拜六", "礼拜日", "礼拜天",
      "今早", "今晚", "明早", "明晚", "凌晨", "早上", "早晨", "上午", "中午", "下午", "傍晚", "晚上",
  });
  for (const auto &d : kDays) {
    if (matchesWordsAt(chars, pos, d)) {
      return SlotMatch{SlotType::kDay, d.size()};
    }
  }

  // 4. Quantity / Number
  const size_t numLen = std::max(matchAsciiNumAt(chars, pos), matchCnNumAt(chars, pos));
  if (numLen > 0) {
    const size_t mLen = matchMeasureAt(chars, pos + numLen);
    if (mLen > 0) return SlotMatch{SlotType::kQuantity, numLen + mLen};
    return SlotMatch{SlotType::kNumber, numLen};
  }
  return std::nullopt;
}

size_t lastClauseStart(const std::vector<std::string> &chars) {
  for (size_t i = chars.size(); i > 0; --i) {
    if (isClauseBreakCp(zg::utf8Codepoint(chars[i - 1]))) return i;
  }
  return 0;
}

std::optional<std::pair<size_t, size_t>> findLastSlotInRange(
    const std::vector<std::string> &chars, size_t from, size_t to, SlotType type) {
  std::optional<std::pair<size_t, size_t>> best;
  for (size_t i = from; i < to; ++i) {
    const auto m = matchHeadSlot(chars, i);
    if (!m.has_value() || i + m->len > to) continue;
    const bool compat = (m->type == type) ||
                        (type == SlotType::kNumber && m->type == SlotType::kQuantity) ||
                        (type == SlotType::kQuantity && m->type == SlotType::kNumber);
    if (!compat) continue;
    const size_t end = i + m->len;
    if (!best.has_value() || end > best->second || (end == best->second && i < best->first)) {
      best = std::make_pair(i, end);
    }
  }
  return best;
}

size_t leadingHanLen(const std::vector<std::string> &chars, size_t start) {
  size_t e = start;
  while (e < chars.size() && isHanCp(zg::utf8Codepoint(chars[e]))) ++e;
  return e - start;
}

std::optional<std::string> applyOneSelfRepair(const std::string &text) {
  const auto chars = zg::utf8Split(text);
  if (chars.size() < 4) return std::nullopt;

  static const auto kPauseMarkers = splitList({
      "不对不对", "不是不是", "说错了", "打错了", "搞错了",
      "呃不对", "啊不是", "哦不对", "哦不是", "不对", "不是", "错了",
  });
  static const auto kExplicitMarkers = splitList({"我是说", "应该是", "改成", "换成"});

  size_t bestPos = chars.size();
  bool bestExplicit = false;
  size_t bestAfterStart = chars.size();

  for (const auto &pat : kPauseMarkers) {
    for (size_t i = 1; i + pat.size() < chars.size(); ++i) {
      if (!isPauseSepCp(zg::utf8Codepoint(chars[i - 1]))) continue;
      if (!matchesWordsAt(chars, i, pat)) continue;
      const size_t after = i + pat.size();
      if (after >= chars.size() || !isPauseSepCp(zg::utf8Codepoint(chars[after]))) continue;
      size_t rs = after;
      while (rs < chars.size() && isPauseSepCp(zg::utf8Codepoint(chars[rs]))) ++rs;
      if (rs >= chars.size()) continue;
      if (i < bestPos) {
        bestPos = i;
        bestExplicit = false;
        bestAfterStart = rs;
      }
      break;
    }
  }

  for (const auto &pat : kExplicitMarkers) {
    for (size_t i = 1; i + pat.size() < chars.size(); ++i) {
      if (!isPauseSepCp(zg::utf8Codepoint(chars[i - 1]))) continue;
      if (!matchesWordsAt(chars, i, pat)) continue;
      size_t rs = i + pat.size();
      while (rs < chars.size() && isPauseSepCp(zg::utf8Codepoint(chars[rs]))) ++rs;
      if (rs >= chars.size()) continue;
      if (i < bestPos) {
        bestPos = i;
        bestExplicit = true;
        bestAfterStart = rs;
      }
      break;
    }
  }

  if (bestPos >= chars.size() || bestAfterStart >= chars.size()) return std::nullopt;

  size_t leftEnd = bestPos;
  while (leftEnd > 0 && isPauseSepCp(zg::utf8Codepoint(chars[leftEnd - 1]))) --leftEnd;
  if (leftEnd == 0) return std::nullopt;

  const std::vector<std::string> left(chars.begin(), chars.begin() + static_cast<ptrdiff_t>(leftEnd));
  const std::vector<std::string> right(chars.begin() + static_cast<ptrdiff_t>(bestAfterStart), chars.end());
  if (right.empty()) return std::nullopt;

  const size_t clauseStart = lastClauseStart(left);

  // Strategy 1: Slot-type match
  if (const auto rSlot = matchHeadSlot(right, 0); rSlot.has_value()) {
    const auto lSlot = findLastSlotInRange(left, clauseStart, left.size(), rSlot->type);
    if (lSlot.has_value() && lSlot->second == left.size()) {
      return joinSlice(left, 0, lSlot->first) + joinSlice(right, 0, right.size());
    }
    size_t rPureEnd = right.size();
    while (rPureEnd > 0 && isSentenceEndCp(zg::utf8Codepoint(right[rPureEnd - 1]))) --rPureEnd;
    if (rPureEnd == rSlot->len && lSlot.has_value()) {
      return joinSlice(left, 0, lSlot->first) + joinSlice(right, 0, rPureEnd) +
             joinSlice(left, lSlot->second, left.size()) + joinSlice(right, rPureEnd, right.size());
    }
    if (lSlot.has_value() && lSlot->second < left.size()) {
      const std::string leftAfter = joinSlice(left, lSlot->second, left.size());
      const std::string rightAfter = joinSlice(right, rSlot->len, right.size());
      if (!leftAfter.empty() && rightAfter.rfind(leftAfter, 0) == 0) {
        return joinSlice(left, 0, lSlot->first) + joinSlice(right, 0, right.size());
      }
    }
  }

  // Strategy 2: Shared leading intro verb/preposition ("用微信，不对，用飞书发给他")
  {
    const size_t clauseLen = left.size() - clauseStart;
    if (clauseLen >= 2 && right.size() >= 2) {
      const size_t maxSpan = std::min<size_t>(5, clauseLen);
      for (size_t span = 2; span <= maxSpan; ++span) {
        const size_t startAt = left.size() - span;
        if (!isEntityIntroChar(left[startAt])) continue;
        if (right[0] != left[startAt]) continue;
        if (!allHanChars(left, startAt, left.size())) continue;
        const size_t rLead = leadingHanLen(right, 0);
        if (rLead >= 2 && rLead <= 6 &&
            joinSlice(right, 0, rLead) != joinSlice(left, startAt, left.size())) {
          return joinSlice(left, 0, startAt) + joinSlice(right, 0, right.size());
        }
      }
    }
  }

  // Strategy 3: Explicit replace marker + equal-length 2..4 Han entity ("发给张三，改成李四")
  if (bestExplicit) {
    const size_t rCoreLen = leadingHanLen(right, 0);
    if (rCoreLen >= 2 && rCoreLen <= 4 && left.size() - clauseStart >= rCoreLen) {
      const size_t replaceStart = left.size() - rCoreLen;
      const bool validBoundary =
          (replaceStart == clauseStart) || isEntityIntroChar(left[replaceStart - 1]);
      if (validBoundary && allHanChars(left, replaceStart, left.size()) &&
          joinSlice(left, replaceStart, left.size()) != joinSlice(right, 0, rCoreLen)) {
        return joinSlice(left, 0, replaceStart) + joinSlice(right, 0, right.size());
      }
    }
  }

  return std::nullopt;
}

std::string cleanupPunctuation(const std::string &text) {
  auto chars = zg::utf8Split(text);
  std::vector<std::string> dedup;
  dedup.reserve(chars.size());
  for (const auto &ch : chars) {
    const uint32_t cp = zg::utf8Codepoint(ch);
    const bool isP = (cp == 0xFF0Cu || cp == ',' || cp == 0x3001u);
    if (isP && !dedup.empty()) {
      const uint32_t prev = zg::utf8Codepoint(dedup.back());
      if (prev == 0xFF0Cu || prev == ',' || prev == 0x3001u) continue;
    }
    dedup.push_back(ch);
  }
  size_t b = 0;
  while (b < dedup.size() && isPauseSepCp(zg::utf8Codepoint(dedup[b]))) ++b;
  size_t e = dedup.size();
  while (e > b && isWsCp(zg::utf8Codepoint(dedup[e - 1]))) --e;
  return joinSlice(dedup, b, e);
}

}  // namespace

VoiceDisfluencyResult cleanDisfluency(std::string_view text,
                                      bool enableFillers,
                                      bool enableStutters,
                                      bool enableSelfRepair) {
  VoiceDisfluencyResult res;
  res.text = std::string(text);
  if (text.empty()) return res;

  std::string cur(text);
  int removedFillers = 0;
  int collapsedStutters = 0;
  int selfRepairs = 0;

  if (enableFillers) {
    auto [next, cnt] = removeFillers(cur);
    cur = std::move(next);
    removedFillers = cnt;
  }
  if (enableStutters) {
    auto [next, cnt] = collapseStutters(cur);
    cur = std::move(next);
    collapsedStutters = cnt;
  }
  if (enableSelfRepair) {
    for (int pass = 0; pass < 3; ++pass) {
      auto next = applyOneSelfRepair(cur);
      if (!next.has_value()) break;
      cur = std::move(*next);
      ++selfRepairs;
    }
  }
  if (enableFillers && selfRepairs > 0) {
    auto [next, cnt] = removeFillers(cur);
    cur = std::move(next);
    removedFillers += cnt;
  }

  cur = cleanupPunctuation(cur);
  if (cur.empty()) return res;

  if (cur != text) {
    res.text = std::move(cur);
    res.repaired = true;
    res.removedFillers = removedFillers;
    res.collapsedStutters = collapsedStutters;
    res.selfRepairs = selfRepairs;
  }
  return res;
}

}  // namespace zg::speech
