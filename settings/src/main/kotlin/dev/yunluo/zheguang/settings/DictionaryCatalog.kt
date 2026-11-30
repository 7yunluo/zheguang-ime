// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

/** 可在线安装的词库。 */
internal data class DownloadableDictionary(
    val id: String,
    val title: String,
    val summary: String,
    val license: String,
    val urls: List<String>,
    val approxCount: Int,
    val approxBytes: Long,
)

/** 在线词库目录。 */
internal object DictionaryCatalog {

    private const val THUOCL_CDN = "https://cdn.jsdelivr.net/gh/ksqsf/THUOCL-pinyin@master/output"
    private const val THUOCL_RAW = "https://raw.githubusercontent.com/ksqsf/THUOCL-pinyin/master/output"
    private const val SOGOU_CDN = "https://cdn.jsdelivr.net/gh/ASC8384/SogouPopularDict@main/data"
    private const val SOGOU_RAW = "https://raw.githubusercontent.com/ASC8384/SogouPopularDict/main/data"

    private fun thuocl(id: String, file: String, title: String, summary: String, count: Int, bytes: Long) =
        DownloadableDictionary(
            id = id,
            title = title,
            summary = summary,
            license = "MIT · THUOCL-pinyin",
            urls = listOf("$THUOCL_CDN/$file", "$THUOCL_RAW/$file"),
            approxCount = count,
            approxBytes = bytes,
        )

    private fun sogou(id: String, file: String, title: String, summary: String, count: Int, bytes: Long) =
        DownloadableDictionary(
            id = id,
            title = title,
            summary = summary,
            license = "MIT · SogouPopularDict",
            urls = listOf("$SOGOU_CDN/$file", "$SOGOU_RAW/$file"),
            approxCount = count,
            approxBytes = bytes,
        )

    /** 全部可选词库。 */
    val all: List<DownloadableDictionary> = listOf(
        sogou("net", "sogou_network_words_current_pinyin.tsv", "网络热词", "搜狗网络流行新词，每日更新", 7_846, 154_535),
        thuocl("it", "IT.csv", "IT 互联网", "编程、软件、硬件与互联网词汇", 16_001, 750_254),
        thuocl("medical", "medical.csv", "医学", "医学、药品与临床常用词", 18_750, 892_145),
        thuocl("law", "law.csv", "法律", "法律、诉讼与合同常用词", 9_896, 844_528),
        thuocl("caijing", "caijing.csv", "财经", "财经、金融与投资常用词", 3_831, 145_687),
        thuocl("chengyu", "chengyu.csv", "成语", "成语与四字熟语", 8_520, 409_031),
        thuocl("diming", "diming.csv", "地名", "中国地名与行政区划", 44_803, 1_814_150),
        thuocl("food", "food.csv", "美食", "食材、菜品与饮食词汇", 8_974, 406_983),
        thuocl("animal", "animal.csv", "动物", "动物与动植物名称", 17_286, 961_985),
        thuocl("car", "car.csv", "汽车", "汽车、车型与驾驶词汇", 1_753, 91_680),
        thuocl("poem", "poem.csv", "诗词", "诗词名句与古典词汇", 13_704, 900_867),
        thuocl("lishimingren", "lishimingren.csv", "历史名人", "历史人物与典故", 13_659, 441_433),
        sogou("net_full", "sogou_network_words_accumulated_pinyin.tsv", "网络热词 · 完整", "历次收集的网络流行新词", 163_806, 5_203_496),
    )
}
