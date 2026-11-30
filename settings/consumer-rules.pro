# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# zstd-jni 的保命规则：native 代码按字段名取解压状态，release 包不能改名或删减
-keep class com.github.luben.zstd.** { *; }
