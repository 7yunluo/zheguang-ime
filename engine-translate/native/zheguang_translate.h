// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once

#include <string>

namespace zheguang_translate {

struct Engine;

Engine *create(
    const std::string &model_path,
    const std::string &source_vocabulary,
    const std::string &target_vocabulary,
    const std::string &shortlist,
    std::string &error);

bool translate(Engine *engine, const std::string &text, std::string &out, std::string &error);

void destroy(Engine *engine);

}  // namespace zheguang_translate
