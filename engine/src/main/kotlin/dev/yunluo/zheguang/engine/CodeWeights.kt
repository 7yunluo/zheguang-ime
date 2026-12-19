// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/**
 * 读音（无声调、无分隔符）到最高词频的紧凑表，纠错变体按它排先后。
 *
 * 每条只存「31 位哈希 + 词频」挤进一个 Long，整体按哈希排序二分查找。
 * 哈希撞上顶多多给一点权重，只用于排序、不改语义；低于 [MIN_WEIGHT] 的读音不收，压体积。
 */
class CodeWeights private constructor(private val table: LongArray) {

    /** 表里有几条读音。 */
    val size: Int get() = table.size

    /** 词库里没有这个读音、或者它太冷门时返回 0。 */
    fun weightOf(code: String): Int {
        if (table.isEmpty() || code.isEmpty()) return 0
        val hash = hashOf(code).toLong() and HASH_MASK
        var low = 0
        var high = table.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val key = table[middle] ushr 32
            when {
                key < hash -> low = middle + 1
                key > hash -> high = middle - 1
                else -> return table[middle].toInt()
            }
        }
        return 0
    }

    companion object {
        /** 低于这个词频的读音不参与排序。 */
        const val MIN_WEIGHT = 100

        /** 哈希只留 31 位，保证打包后仍是正数、排序与二分一致。 */
        private const val HASH_MASK = 0x7FFFFFFFL

        val EMPTY = CodeWeights(LongArray(0))

        /** 由「读音 → 词频」建表，同一读音取最大值，太冷门的丢掉。 */
        fun of(entries: Sequence<Pair<String, Int>>): CodeWeights {
            val best = HashMap<String, Int>()
            for ((code, weight) in entries) {
                if (code.isEmpty() || weight < MIN_WEIGHT) continue
                if (weight > (best[code] ?: 0)) best[code] = weight
            }
            return fromBest(best)
        }

        /** 词典解析器已完成去重与最低词频过滤，直接打包，避免再建一张读音表。 */
        internal fun fromBest(best: Map<String, Int>): CodeWeights {
            if (best.isEmpty()) return EMPTY
            val packed = LongArray(best.size)
            var index = 0
            for ((code, weight) in best) {
                packed[index++] = ((hashOf(code).toLong() and HASH_MASK) shl 32) or weight.toLong()
            }
            packed.sort()
            return CodeWeights(packed)
        }

        /** 读 rime 词典正文（`...` 之后每行 `词<TAB>编码<TAB>词频`）。 */
        fun fromRimeDict(lines: Sequence<String>): CodeWeights {
            var body = false
            return of(
                lines.mapNotNull { line ->
                    if (!body) {
                        if (line.trim() == "...") body = true
                        return@mapNotNull null
                    }
                    val parts = line.split('\t')
                    if (parts.size < 3) return@mapNotNull null
                    val weight = parts[2].toIntOrNull() ?: return@mapNotNull null
                    parts[1].replace(" ", "") to weight
                },
            )
        }

        /** FNV-1a 32 位哈希，同一串读音每次都落同一格。 */
        private fun hashOf(code: String): Int {
            var hash = -0x7ee3623b
            for (char in code) {
                hash = hash xor char.code
                hash *= 0x01000193
            }
            return hash
        }
    }
}
