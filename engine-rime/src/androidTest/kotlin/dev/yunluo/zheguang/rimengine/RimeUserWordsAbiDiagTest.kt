// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** userdb 通道的 ABI 冒烟测试：自声明的 librime 结构能真写进用户词典并落盘。 */
@RunWith(AndroidJUnit4::class)
class RimeUserWordsAbiDiagTest {

    @Test
    fun userDictChannelWorks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val created = RimeEngine.createOrNull(context, japanese = false)
        assertTrue("引擎未能加载或部署", created != null)
        assertTrue("so 未加载", RimeNative.ensureLoaded())

        val prepared = RimeNative.nativePrepareUserWords("user_words")
        println("prepare=$prepared")
        assertEquals(1, prepared)

        val written = RimeNative.nativeUpdateUserWords(
            "user_words",
            arrayOf("li zhi yan", "zhe guang"),
            arrayOf("李织烟", "折光"),
            intArrayOf(20, 5),
        )
        println("written=$written")
        assertEquals(2, written)

        val again = RimeNative.nativeUpdateUserWords(
            "user_words",
            arrayOf("li zhi yan"),
            arrayOf("李织烟"),
            intArrayOf(3),
        )
        println("again=$again")
        assertEquals(1, again)

        val removed = RimeNative.nativeDeleteUserWord("user_words", "zhe guang", "折光")
        println("removed=$removed")
        assertEquals(1, removed)

        val empty = RimeNative.nativeUpdateUserWords(
            "user_words",
            emptyArray(),
            emptyArray(),
            intArrayOf(),
        )
        println("empty=$empty")
        assertEquals(0, empty)

        val denied = RimeNative.nativePrepareUserWords("")
        println("denied=$denied")
        assertEquals(-2, denied)

        val dir = File(File(RimeAssets.root(context), "user"), "user_words.userdb")
        val files = dir.listFiles()?.map { it.name }?.sorted().orEmpty()
        println("dbdir=${dir.absolutePath} files=$files")
        assertTrue("userdb 目录应已落盘：${dir.absolutePath}", dir.isDirectory && files.isNotEmpty())
    }
}
