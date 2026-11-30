// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// fcitx5-configtool 里的配置页：设置项已全部搬到独立的「晢珖设置」应用，
// 这里只剩一个「打开设置应用」的入口，不再保存任何输入开关。
#ifndef ZG_APP_ZHEGUANG_CONFIG_H_
#define ZG_APP_ZHEGUANG_CONFIG_H_

#include <fcitx-config/configuration.h>
#include <fcitx-config/option.h>

namespace zg {

using fcitx::Option;

/** 配置页：只提示去设置应用，设置本身一律写在 ~/.config/zheguang/settings.conf。 */
FCITX_CONFIGURATION(
    ZheGuangConfig,
    Option<bool> launchGui{
        this, "LaunchGui",
        "晢珖的设置已全部移到「晢珖设置」应用里：勾上并点确定即可打开", false};);

}  // namespace zg

#endif  // ZG_APP_ZHEGUANG_CONFIG_H_
