// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_VOICE_DISFLUENCY_CLEAN_H_
#define ZG_SPEECH_VOICE_DISFLUENCY_CLEAN_H_

#include <string>
#include <string_view>

namespace zg::speech {

/** 1:1 port of VoiceDisfluencyResult in VoiceDisfluencyClean.kt. */
struct VoiceDisfluencyResult {
  std::string text;
  bool repaired = false;
  int removedFillers = 0;
  int collapsedStutters = 0;
  int selfRepairs = 0;
};

/**
 * 1:1 port of VoiceDisfluencyClean.clean():
 * - Clause/pause-boundary hesitation filler removal (preserving semantic uses & final particles)
 * - Immediate stutter collapse (protecting AA / AABB / ABAB lexical reduplications)
 * - Conservative slot-gated spoken self-repair (protecting normal negation clauses)
 */
VoiceDisfluencyResult cleanDisfluency(std::string_view text,
                                      bool enableFillers = true,
                                      bool enableStutters = true,
                                      bool enableSelfRepair = true);

}  // namespace zg::speech

#endif  // ZG_SPEECH_VOICE_DISFLUENCY_CLEAN_H_
