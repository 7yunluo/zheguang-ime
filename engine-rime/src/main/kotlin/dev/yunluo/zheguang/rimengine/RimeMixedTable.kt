// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import dev.yunluo.zheguang.engine.MixedTables
import java.io.File

/** 从 APK 安装预编译混输表，沿用已部署的同版本表。 */
object RimeMixedTable {
    private const val TAG = "ZheGuangRime"
    private const val FORMAT = 3

    /** 某个方案在 user 目录里会读到的中英混输表文件名（用于页缓存预读）。 */
    internal fun filesFor(schema: String): List<String> = when (schema) {
        "zheguang_pinyin" -> listOf("mixed_en.txt", "mixed_pinyin.txt")
        "zheguang_flypy" -> listOf("mixed_en.txt", "mixed_flypy.txt")
        "zheguang_ziranma" -> listOf("mixed_en.txt", "mixed_ziranma.txt")
        "zheguang_microsoft" -> listOf("mixed_en.txt", "mixed_microsoft.txt")
        "zheguang_t9" -> listOf("mixed_en_t9.txt", "mixed_t9.txt")
        else -> emptyList()
    }

    @Synchronized
    fun sync(userDataDir: File, sharedDataDir: File, assets: AssetManager? = null): Boolean {
        val signature = "$FORMAT:${RimeAssets.VERSION}"
        val missing = MixedTables.tables.filterNot { table ->
            val file = File(userDataDir, table.file)
            val stamp = File(userDataDir, "${table.file}.hash")
            file.isFile && file.length() > 0 && stamp.isFile &&
                runCatching { stamp.readText() == signature }.getOrDefault(false)
        }
        if (missing.isEmpty()) return false
        val startedAt = SystemClock.elapsedRealtime()
        return runCatching {
            val fallback = missing.filterNot { assets != null && install(assets, userDataDir, it.file) }
            if (fallback.isNotEmpty()) MixedTables.generate(sharedDataDir, userDataDir, fallback)
            for (table in missing) {
                RimePhraseTable.writeText(File(userDataDir, "${table.file}.hash"), signature)
            }
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            Log.i(TAG, "mixed tables 安装 ${missing.size} 张，现场生成 ${fallback.size} 张 ${elapsed}ms")
            true
        }.getOrElse { error ->
            Log.w(TAG, "安装中英混输表失败", error)
            false
        }
    }

    private fun install(assets: AssetManager, dir: File, name: String): Boolean {
        val temp = File(dir, "$name.tmp")
        return try {
            assets.open("mixed-tables/$name").use { input ->
                temp.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
            temp.length() > 0 && temp.renameTo(File(dir, name))
        } catch (error: java.io.IOException) {
            Log.w(TAG, "读取预编译表 $name 失败，改为现场生成", error)
            false
        } finally {
            temp.delete()
        }
    }
}
