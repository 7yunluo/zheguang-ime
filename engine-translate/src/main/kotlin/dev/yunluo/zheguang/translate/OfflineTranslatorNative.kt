// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.translate

/**
 * libzheguang_translate.so（slimt 引擎 + JNI），仅内置 arm64-v8a 与 x86_64；
 * 其他架构 [load] 返回 false，离线翻译不可用。
 */
object OfflineTranslatorNative {

    @JvmStatic
    external fun nativeCreate(
        model: String,
        sourceVocabulary: String,
        targetVocabulary: String,
        shortlist: String,
    ): Long

    @JvmStatic
    external fun nativeTranslate(handle: Long, text: String): String

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    private var loaded: Boolean? = null

    @Synchronized
    fun load(): Boolean {
        loaded?.let { return it }
        return runCatching { System.loadLibrary("zheguang_translate") }.isSuccess.also { loaded = it }
    }
}
