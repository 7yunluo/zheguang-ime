// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/fuzzy_rules.h"

#include <algorithm>
#include <string>
#include <vector>

#include "core/text.h"

namespace zg {
namespace {

bool startsWithLit(const std::string &text, const char *prefix) {
  const std::string p(prefix);
  return text.size() >= p.size() && text.compare(0, p.size(), p) == 0;
}

bool endsWithLit(const std::string &text, const char *suffix) {
  const std::string s(suffix);
  return text.size() >= s.size() &&
         text.compare(text.size() - s.size(), s.size(), s) == 0;
}

void addUnique(std::vector<std::string> *out, const std::string &value) {
  if (value.empty()) return;
  for (const auto &item : *out) {
    if (item == value) return;
  }
  out->push_back(value);
}

std::string swapInitial(const std::string &reading, const std::string &id) {
  if (id == "zh_z") {
    if (startsWithLit(reading, "zh")) return "z" + reading.substr(2);
    if (startsWithLit(reading, "z")) return "zh" + reading.substr(1);
  } else if (id == "ch_c") {
    if (startsWithLit(reading, "ch")) return "c" + reading.substr(2);
    if (startsWithLit(reading, "c")) return "ch" + reading.substr(1);
  } else if (id == "sh_s") {
    if (startsWithLit(reading, "sh")) return "s" + reading.substr(2);
    if (startsWithLit(reading, "s")) return "sh" + reading.substr(1);
  } else if (id == "n_l") {
    if (startsWithLit(reading, "n")) return "l" + reading.substr(1);
    if (startsWithLit(reading, "l")) return "n" + reading.substr(1);
  } else if (id == "f_h") {
    if (startsWithLit(reading, "f")) return "h" + reading.substr(1);
    if (startsWithLit(reading, "h")) return "f" + reading.substr(1);
  } else if (id == "f_hu") {
    if (reading == "fa") return "hua";
    if (reading == "hua") return "fa";
    if (reading == "fan") return "huan";
    if (reading == "huan") return "fan";
    if (reading == "fang") return "huang";
    if (reading == "huang") return "fang";
    if (reading == "fo") return "huo";
    if (reading == "huo") return "fo";
    if (reading == "fei") return "hui";
    if (reading == "hui") return "fei";
    if (reading == "fen") return "hun";
    if (reading == "hun") return "fen";
    if (reading == "fu") return "hu";
    if (reading == "hu") return "fu";
  } else if (id == "r_l") {
    if (startsWithLit(reading, "r")) return "l" + reading.substr(1);
    if (startsWithLit(reading, "l")) return "r" + reading.substr(1);
  }
  return {};
}

std::string swapFinal(const std::string &reading, const std::string &id) {
  auto replaceSuffix = [&](const char *from, const char *to,
                           bool guardIu) -> std::string {
    if (!endsWithLit(reading, from)) return {};
    const size_t fromLen = std::string(from).size();
    const size_t prefixLen = reading.size() - fromLen;
    if (guardIu && prefixLen > 0) {
      const char prev = reading[prefixLen - 1];
      if (prev == 'i' || prev == 'u') return {};
    }
    return reading.substr(0, prefixLen) + to;
  };
  if (id == "ang_an") {
    const std::string s = replaceSuffix("ang", "an", true);
    return s.empty() ? replaceSuffix("an", "ang", true) : s;
  }
  if (id == "eng_en") {
    const std::string s = replaceSuffix("eng", "en", false);
    return s.empty() ? replaceSuffix("en", "eng", false) : s;
  }
  if (id == "ing_in") {
    const std::string s = replaceSuffix("ing", "in", false);
    return s.empty() ? replaceSuffix("in", "ing", false) : s;
  }
  if (id == "iang_ian") {
    const std::string s = replaceSuffix("iang", "ian", false);
    return s.empty() ? replaceSuffix("ian", "iang", false) : s;
  }
  if (id == "uang_uan") {
    const std::string s = replaceSuffix("uang", "uan", false);
    return s.empty() ? replaceSuffix("uan", "uang", false) : s;
  }
  if (id == "v_u") {
    if (reading == "nv") return "nu";
    if (reading == "nu") return "nv";
    if (reading == "nve") return "nue";
    if (reading == "nue") return "nve";
    if (reading == "lv") return "lu";
    if (reading == "lu") return "lv";
    if (reading == "lve") return "lue";
    if (reading == "lue") return "lve";
  }
  return {};
}

}  // namespace

const std::vector<FuzzyGroup> &fuzzyGroups() {
  static const std::vector<FuzzyGroup> groups = {
      {"zh_z", "zh ↔ z"},     {"ch_c", "ch ↔ c"},
      {"sh_s", "sh ↔ s"},     {"n_l", "n ↔ l"},
      {"f_h", "f ↔ h"},       {"r_l", "r ↔ l"},
      {"ang_an", "ang ↔ an"}, {"eng_en", "eng ↔ en"},
      {"ing_in", "ing ↔ in"}, {"iang_ian", "iang ↔ ian"},
      {"uang_uan", "uang ↔ uan"},
  };
  return groups;
}

std::vector<std::string> fuzzyRulesOf(const std::string &id) {
  if (id == "zh_z") {
    return {"derive/^zh/z/", "derive/^z([^h])/zh$1/"};
  }
  if (id == "ch_c") {
    return {"derive/^ch/c/", "derive/^c([^h])/ch$1/"};
  }
  if (id == "sh_s") {
    return {"derive/^sh/s/", "derive/^s([^h])/sh$1/"};
  }
  if (id == "n_l") {
    return {"derive/^n/l/", "derive/^l/n/"};
  }
  if (id == "f_h") {
    return {"derive/^f/h/", "derive/^h/f/"};
  }
  if (id == "f_hu") {
    return {
        "derive/^f(a|an|ang|o)$/hu$1/", "derive/^hu(a|an|ang|o)$/f$1/",
        "derive/^fei$/hui/",            "derive/^hui$/fei/",
        "derive/^fen$/hun/",            "derive/^hun$/fen/",
        "derive/^fu$/hu/",              "derive/^hu$/fu/",
    };
  }
  if (id == "r_l") {
    return {"derive/^r/l/", "derive/^l/r/"};
  }
  if (id == "ang_an") {
    return {"derive/(^|[^iu])ang$/$1an/", "derive/(^|[^iu])an$/$1ang/"};
  }
  if (id == "eng_en") {
    return {"derive/eng$/en/", "derive/en$/eng/"};
  }
  if (id == "ing_in") {
    return {"derive/ing$/in/", "derive/in$/ing/"};
  }
  if (id == "iang_ian") {
    return {"derive/iang$/ian/", "derive/ian$/iang/"};
  }
  if (id == "uang_uan") {
    return {"derive/uang$/uan/", "derive/uan$/uang/"};
  }
  if (id == "v_u") {
    return {"derive/^([nl])v(e?)$/$1u$2/", "derive/^([nl])u(e?)$/$1v$2/"};
  }
  return {};
}

std::set<std::string> normalizeFuzzyIds(const std::set<std::string> &ids) {
  std::set<std::string> result;
  for (const auto &group : fuzzyGroups()) {
    if (ids.count(group.id) > 0) {
      result.insert(group.id);
    }
  }
  // 兼容 Android 端扩展模糊音规则 f_hu / v_u，同时保持桌面设置页 fuzzyGroups() 11 组稳定
  if (ids.count("f_hu") > 0) result.insert("f_hu");
  if (ids.count("v_u") > 0) result.insert("v_u");
  return result;
}

std::vector<std::string> fuzzyAlternativeReadings(
    const std::string &reading, const std::set<std::string> &ids) {
  const std::set<std::string> active = normalizeFuzzyIds(ids);
  if (active.empty() || reading.empty()) return {};
  std::vector<std::string> starts;
  starts.push_back(reading);
  for (const std::string &id : active) {
    addUnique(&starts, swapInitial(reading, id));
  }
  std::vector<std::string> all = starts;
  for (const std::string &start : starts) {
    for (const std::string &id : active) {
      addUnique(&all, swapFinal(start, id));
    }
  }
  std::vector<std::string> out;
  out.reserve(all.size());
  for (const std::string &item : all) {
    if (item != reading) out.push_back(item);
  }
  return out;
}

bool spellingsFuzzyRelated(const std::string &left,
                           const std::string &right,
                           const std::set<std::string> &ids,
                           char sep) {
  if (left.empty() || right.empty()) return false;
  if (left == right) return true;
  const std::set<std::string> active = normalizeFuzzyIds(ids);
  if (active.empty()) return false;
  const auto lParts = splitKeepEmpty(left, sep);
  const auto rParts = splitKeepEmpty(right, sep);
  if (lParts.size() != rParts.size() || lParts.empty()) return false;
  for (size_t i = 0; i < lParts.size(); ++i) {
    if (lParts[i] == rParts[i]) continue;
    const auto alts = fuzzyAlternativeReadings(lParts[i], active);
    if (std::find(alts.begin(), alts.end(), rParts[i]) == alts.end()) {
      return false;
    }
  }
  return true;
}

}  // namespace zg
