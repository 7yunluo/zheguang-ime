// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/contextual_regret.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <vector>

#include "core/han_variant.h"
#include "core/paths.h"
#include "core/text.h"

namespace zg {
namespace {

constexpr float kMaxSingleSignal = 4.5f;
constexpr float kMinAliveSignal = 0.02f;
constexpr double kSecondsPerDay = 86400.0;
constexpr size_t kFlushBatch = 6;
constexpr int64_t kFlushIntervalSec = 10;

int64_t wallNowSec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

}  // namespace

ContextualRegret &ContextualRegret::instance() {
  static ContextualRegret inst;
  return inst;
}

int64_t ContextualRegret::resolveNowSec(int64_t nowSec) {
  return nowSec > 0 ? nowSec : wallNowSec();
}

std::string ContextualRegret::normalizeCtx2(const std::string &context) {
  if (context.empty()) return {};
  const std::string simp = HanVariant::instance().loaded()
                               ? HanVariant::instance().toSimplified(context)
                               : context;
  const auto chars = utf8Split(simp);
  std::vector<std::string> tail;
  tail.reserve(2);
  for (size_t i = chars.size(); i > 0 && tail.size() < 2; --i) {
    const uint32_t cp = utf8Codepoint(chars[i - 1]);
    if (cp >= 0x4E00 && cp <= 0x9FFF) {
      tail.push_back(chars[i - 1]);
    } else if (!tail.empty()) {
      break;
    }
  }
  std::string out;
  for (size_t i = tail.size(); i > 0; --i) out += tail[i - 1];
  return out;
}

std::string ContextualRegret::normalizeCode(const std::string &code) {
  std::string out;
  out.reserve(code.size());
  for (char c : code) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if ((c >= 'a' && c <= 'z') || c == ';') {
      out.push_back(c);
    }
  }
  return out;
}

std::string ContextualRegret::normalizeWord(const std::string &word) {
  const std::string cleaned = trim(word);
  if (cleaned.empty()) return {};
  return HanVariant::instance().loaded()
             ? HanVariant::instance().toSimplified(cleaned)
             : cleaned;
}

std::string ContextualRegret::makeKey(const std::string &ctx2,
                                      const std::string &code,
                                      const std::string &word) {
  std::string key;
  key.reserve(ctx2.size() + code.size() + word.size() + 2);
  key += ctx2;
  key.push_back('\x1f');
  key += code;
  key.push_back('\x1f');
  key += word;
  return key;
}

float ContextualRegret::decayFactor(int64_t lastSec, int64_t nowSec) {
  if (lastSec <= 0 || nowSec <= lastSec) return 1.0f;
  const double dtDays = static_cast<double>(nowSec - lastSec) / kSecondsPerDay;
  return static_cast<float>(std::pow(0.5, dtDays / kHalfLifeDays));
}

void ContextualRegret::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  path_.clear();
  entries_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = 0;
}

void ContextualRegret::load(const std::string &path) {
  std::lock_guard<std::mutex> lock(mutex_);
  path_ = path;
  entries_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = wallNowSec();
  if (path.empty()) return;

  const std::string text = readTextFile(path);
  if (text.empty()) return;
  const int64_t now = wallNowSec();
  std::istringstream iss(text);
  std::string line;
  while (std::getline(iss, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const auto fields = splitKeepEmpty(line, '\t');
    if (fields.size() < 6) continue;
    const std::string ctx2 = normalizeCtx2(fields[0]);
    const std::string code = normalizeCode(fields[1]);
    const std::string word = normalizeWord(fields[2]);
    if (code.empty() || word.empty()) continue;
    const float regret = std::strtof(fields[3].c_str(), nullptr);
    const float boost = std::strtof(fields[4].c_str(), nullptr);
    const int64_t lastSec = std::strtoll(fields[5].c_str(), nullptr, 10);
    if (!std::isfinite(regret) || !std::isfinite(boost)) continue;
    const float df = decayFactor(lastSec, now);
    if (regret * df < kMinAliveSignal && boost * df < kMinAliveSignal) {
      continue;
    }
    RegretEntry e;
    e.ctx2 = ctx2;
    e.code = code;
    e.word = word;
    e.regret = std::clamp(regret, 0.0f, kMaxSingleSignal);
    e.boost = std::clamp(boost, 0.0f, kMaxSingleSignal);
    e.lastSec = lastSec > 0 ? lastSec : now;
    entries_[makeKey(ctx2, code, word)] = std::move(e);
  }
  pruneLocked(now);
}

bool ContextualRegret::flush(bool force) {
  std::string targetPath;
  std::string payload;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!dirty_ || path_.empty()) return false;
    const int64_t now = wallNowSec();
    if (!force && pendingWrites_ < kFlushBatch &&
        (now - lastFlushSec_) < kFlushIntervalSec) {
      return false;
    }
    pruneLocked(now);
    targetPath = path_;
    std::vector<const RegretEntry *> rows;
    rows.reserve(entries_.size());
    for (const auto &kv : entries_) rows.push_back(&kv.second);
    std::sort(rows.begin(), rows.end(), [](const RegretEntry *a, const RegretEntry *b) {
      if (a->lastSec != b->lastSec) return a->lastSec > b->lastSec;
      if (a->code != b->code) return a->code < b->code;
      return a->word < b->word;
    });
    std::ostringstream oss;
    oss << "# ctx2\tcode\tword\tregret\tboost\tlast_sec\n";
    for (const RegretEntry *e : rows) {
      const float df = decayFactor(e->lastSec, now);
      const float r = e->regret * df;
      const float b = e->boost * df;
      if (r < kMinAliveSignal && b < kMinAliveSignal) continue;
      oss << e->ctx2 << '\t' << e->code << '\t' << e->word << '\t'
          << r << '\t' << b << '\t' << now << '\n';
    }
    payload = oss.str();
    dirty_ = false;
    pendingWrites_ = 0;
    lastFlushSec_ = now;
  }

  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path dst = utf8Path(targetPath);
  fs::create_directories(dst.parent_path(), ec);
  const fs::path tmp = utf8Path(targetPath + ".tmp");
  {
    std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out.write(payload.data(), static_cast<std::streamsize>(payload.size()));
    out.flush();
    if (!out) return false;
  }
  fs::rename(tmp, dst, ec);
  if (ec) {
    ec.clear();
    fs::copy_file(tmp, dst, fs::copy_options::overwrite_existing, ec);
    std::error_code rmEc;
    fs::remove(tmp, rmEc);
    return !ec;
  }
  return true;
}

void ContextualRegret::applyDeltaLocked(const std::string &ctx2,
                                        const std::string &code,
                                        const std::string &word,
                                        float addRegret,
                                        float addBoost,
                                        bool clearOpposite,
                                        int64_t nowSec) {
  if (code.empty() || word.empty()) return;
  const std::string key = makeKey(ctx2, code, word);
  auto &e = entries_[key];
  if (e.code.empty()) {
    e.ctx2 = ctx2;
    e.code = code;
    e.word = word;
    e.lastSec = nowSec;
  } else {
    const float df = decayFactor(e.lastSec, nowSec);
    e.regret *= df;
    e.boost *= df;
    e.lastSec = nowSec;
  }
  if (addRegret > 0.0f) {
    e.regret = std::min(kMaxSingleSignal, e.regret + addRegret);
    if (clearOpposite) e.boost = 0.0f;
  }
  if (addBoost > 0.0f) {
    e.boost = std::min(kMaxSingleSignal, e.boost + addBoost);
    if (clearOpposite) e.regret = 0.0f;
  }
  dirty_ = true;
  ++pendingWrites_;
}

void ContextualRegret::pruneLocked(int64_t nowSec) {
  if (entries_.size() <= kMaxEntries) return;
  std::vector<std::pair<float, std::string>> ranked;
  ranked.reserve(entries_.size());
  for (const auto &kv : entries_) {
    const float df = decayFactor(kv.second.lastSec, nowSec);
    const float mag = (kv.second.regret + kv.second.boost) * df;
    ranked.emplace_back(mag, kv.first);
  }
  std::sort(ranked.begin(), ranked.end(),
            [](const auto &a, const auto &b) { return a.first > b.first; });
  for (size_t i = kMaxEntries; i < ranked.size(); ++i) {
    entries_.erase(ranked[i].second);
  }
}

void ContextualRegret::recordBackspaceReplace(const std::string &context,
                                              const std::string &code,
                                              const std::string &wrong,
                                              const std::string &right,
                                              int64_t nowSec) {
  const std::string c = normalizeCode(code);
  const std::string w = normalizeWord(wrong);
  const std::string r = normalizeWord(right);
  if (c.empty() || w.empty() || r.empty() || w == r) return;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ctx2.empty()) {
    applyDeltaLocked(ctx2, c, w, 2.2f, 0.0f, true, now);
    applyDeltaLocked(ctx2, c, r, 0.0f, 2.2f, true, now);
    // 同步记一条弱化全局纠偏，跨句再打同类错选也能记住
    applyDeltaLocked("", c, w, 0.9f, 0.0f, true, now);
    applyDeltaLocked("", c, r, 0.0f, 0.9f, true, now);
  } else {
    applyDeltaLocked("", c, w, 2.2f, 0.0f, true, now);
    applyDeltaLocked("", c, r, 0.0f, 2.2f, true, now);
  }
  pruneLocked(now);
}

void ContextualRegret::recordSkipTop1(const std::string &context,
                                      const std::string &code,
                                      const std::string &skippedTop1,
                                      const std::string &chosen,
                                      int64_t nowSec) {
  const std::string c = normalizeCode(code);
  const std::string s = normalizeWord(skippedTop1);
  const std::string ch = normalizeWord(chosen);
  if (c.empty() || s.empty() || ch.empty() || s == ch) return;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ctx2.empty()) {
    applyDeltaLocked(ctx2, c, s, 0.35f, 0.0f, false, now);
    applyDeltaLocked(ctx2, c, ch, 0.0f, 1.0f, true, now);
    applyDeltaLocked("", c, ch, 0.0f, 0.4f, false, now);
  } else {
    applyDeltaLocked("", c, s, 0.35f, 0.0f, false, now);
    applyDeltaLocked("", c, ch, 0.0f, 1.0f, true, now);
  }
  pruneLocked(now);
}

void ContextualRegret::recordIntentionalPick(const std::string &context,
                                             const std::string &code,
                                             const std::string &word,
                                             int64_t nowSec) {
  const std::string c = normalizeCode(code);
  const std::string w = normalizeWord(word);
  if (c.empty() || w.empty()) return;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  auto clearRegret = [&](const std::string &kCtx) {
    auto it = entries_.find(makeKey(kCtx, c, w));
    if (it == entries_.end()) return;
    if (it->second.regret > 0.0f) {
      it->second.regret = 0.0f;
      it->second.lastSec = now;
      dirty_ = true;
      ++pendingWrites_;
    }
  };
  if (!ctx2.empty()) clearRegret(ctx2);
  clearRegret("");
}

float ContextualRegret::netDelta(const std::string &context,
                                 const std::string &code,
                                 const std::string &word,
                                 int64_t nowSec) const {
  const std::string c = normalizeCode(code);
  const std::string w = normalizeWord(word);
  if (c.empty() || w.empty()) return 0.0f;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);

  auto queryKey = [&](const std::string &kCtx) -> float {
    const auto it = entries_.find(makeKey(kCtx, c, w));
    if (it == entries_.end()) return 0.0f;
    const float df = decayFactor(it->second.lastSec, now);
    return (it->second.boost - it->second.regret) * df;
  };

  float delta = 0.0f;
  if (!ctx2.empty()) {
    const float ctxDelta = queryKey(ctx2);
    const float globalDelta = queryKey("");
    delta = ctxDelta + 0.55f * globalDelta;
  } else {
    delta = queryKey("");
  }
  return std::clamp(delta, -kMaxSingleSignal, kMaxSingleSignal);
}

size_t ContextualRegret::size() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return entries_.size();
}

}  // namespace zg
