// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 组字里攒下的原文（大写字母）的位置、显示与上屏。
#ifndef ZG_CORE_LITERALS_H_
#define ZG_CORE_LITERALS_H_

#include <string>
#include <vector>

namespace zg {

/** 一段原文：打进它之前已经按了几个键。 */
struct Literal {
  int keys = 0;
  std::string text;
};

/** 一串编码的按键数（分隔符不算）。 */
int keyCount(const std::string &code);

/** 攒下的原文按顺序拼起来。 */
std::string literalsText(const std::vector<Literal> &literals);

/**
 * 退格该不该先删攒下的原文。
 *
 * 编码退回到原文当初打的位置时才算轮到它，和 Android 的判据一致；
 * 原文后面还有没打完的键时先删编码。原文在气泡里夹在中间时，最右边的是编码。
 */
bool deletesLiteral(const std::string &code,
                    const std::vector<Literal> &literals);

/** 把原文按位置夹进编码里，得到气泡显示的样子。 */
std::string insertLiterals(const std::string &code,
                           const std::vector<Literal> &literals);

/**
 * 把原文按音节边界夹进词面。
 *
 * 一个音节出一个字才对得上位置；对不上时整段接在最后，与 Android 的
 * `splitByLiterals` 同一套判据。
 */
std::string splitByLiterals(const std::string &word, const std::string &code,
                            const std::vector<Literal> &literals,
                            bool doublePinyin, bool rawTailOnly = false);

}  // namespace zg

#endif  // ZG_CORE_LITERALS_H_
