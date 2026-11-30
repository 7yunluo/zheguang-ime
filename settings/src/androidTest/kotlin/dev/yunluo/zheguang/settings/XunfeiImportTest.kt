// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.PinyinLexicon
import dev.yunluo.zheguang.core.UserDictRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 词库导入拼音表在设备上的加载与多音字。 */
@RunWith(AndroidJUnit4::class)
class XunfeiImportTest {

    @Test
    fun 拼音表可以加载() {
        assertEquals("chong qing", PinyinLexicon.pinyin("重庆"))
        assertEquals("yin hang", PinyinLexicon.pinyin("银行"))
        assertEquals("zhe guang", PinyinLexicon.pinyin("折光"))
    }

    @Test
    fun 压缩包可以导进我的词库() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "xunfei-import-test.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("user_dict.txt"))
            zip.write(
                """
                    ###以下为正文内容###
                    重庆 0
                    银行 1
                    折光 0
                """.trimIndent().toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
        }
        val imported = importDictionary(context, Uri.fromFile(file))
        val dictionary = assertIsInstalled(imported)
        try {
            assertEquals(3, dictionary.count)
            assertEquals("chong qing", UserDictStore.repository(context).dictionaryEntries(dictionary.id)
                .first { it.word == "重庆" }.pinyin)
        } finally {
            UserDictStore.repository(context).removeDictionary(dictionary.id)
            file.delete()
        }
    }
}

/** 断言导入结果是一条新词库。 */
private fun assertIsInstalled(imported: DictionaryImport): UserDictRepository.Dictionary {
    assertTrue(imported is DictionaryImport.Installed)
    return (imported as DictionaryImport.Installed).dictionary
}

