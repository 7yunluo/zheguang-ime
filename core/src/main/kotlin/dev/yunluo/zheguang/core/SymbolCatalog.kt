// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 符页的分类表与「常用」的使用记录。 */
object SymbolCatalog {

    /** 「常用」最多保留多少个用过的符号。 */
    const val MAX_RECENT: Int = 40

    /** 「常用」分类的 id，符号表为空，内容由使用记录填。 */
    const val COMMON_ID: String = "common"

    /** 一个符号分类。 */
    data class Category(val id: String, val title: String, val symbols: List<String>)

    /** 还没有使用记录时「常用」展示的符号，按大致使用频率排。 */
    val defaults: List<String> = listOf(
        "，", "。", "、", "？", "！", "：", "；", "…",
        "“", "”", "‘", "’", "（", "）", "《", "》",
        "【", "】", "—", "～", "·", "￥", "……", "※",
        "℃", "°", "©", "®", "™", "★", "→", "◎",
        ",", ".", "?", "!", ":", ";", "\"", "'",
        "(", ")", "[", "]", "@", "#", "$", "%",
        "&", "*", "+", "=", "-", "_", "/", "\\",
        "|", "~", "^", "<", ">", "€", "£", "¥",
    )

    /** 侧栏顺序，第一项固定是「常用」，符号表为空、内容由使用记录填。 */
    val categories: List<Category> = listOf(
        Category(COMMON_ID, "常用", emptyList()),
        Category(
            "zh",
            "中文",
            listOf(
                "，", "。", "、", "；", "：", "？", "！", "…",
                "……", "——", "—", "～", "·", "﹏", "《", "》",
                "〈", "〉", "【", "】", "〔", "〕", "（", "）",
                "「", "」", "『", "』", "“", "”", "‘", "’",
                "￥", "＃", "％", "＆", "＊", "＠",
            ),
        ),
        Category(
            "en",
            "英文",
            chars(",.;:?!\"'()[]{}/\\|`~@#$%^&*-_+=<>"),
        ),
        Category(
            "math",
            "数学",
            chars("＋－×÷＝≠≈≡≤≥＜＞±∓∞∵∴∝∽≌∠⊥∥∪∩∈∉⊂⊃⊆⊇⊕⊗∅∑∏∫∮√∛∜∂∆∇°′″‰％"),
        ),
        Category(
            "number",
            "序号",
            chars("①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳") +
                chars("⑴⑵⑶⑷⑸⑹⑺⑻⑼⑽⑾⑿⒀⒁⒂") +
                chars("⒈⒉⒊⒋⒌⒍⒎⒏⒐⒑⒒⒓⒔⒕⒖") +
                chars("㈠㈡㈢㈣㈤㈥㈦㈧㈨㈩") +
                chars("ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ") +
                chars("ⅰⅱⅲⅳⅴⅵⅶⅷⅸⅹ") +
                chars("½⅓⅔¼¾⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞"),
        ),
        Category(
            "unit",
            "单位",
            chars("℃℉°％‰‱￥＄￡€¥¢₩₽¤§№℡℠™©®㎜㎝㎞㎏㎎㎖㎡㎥Ωμµ㏑㏒㏕"),
        ),
        Category(
            "symbol",
            "符号",
            chars("●○◉◎◐◑◒◓◔◕◖◗◍◌◆◇◈■□▣▤▥▦▧▨▩") +
                chars("▲△▴▵▼▽▾▿▶▷▸▹◀◁◂◃◢◣◤◥") +
                chars("★☆✦✧✪✰✡❂✿❀") +
                chars("♠♣♥♦♤♡♢♧♨♪♫♬♩♭♯♮") +
                chars("⚑⚐☑☒✓✔✕✖✗✘☯☮☭⚡⌘⌥⇧"),
        ),
        Category(
            "arrow",
            "箭头",
            chars("←↑→↓↔↕↖↗↘↙↚↛↞↠") +
                chars("⇐⇒⇔⇖⇗⇘⇙⇧⇩⇦⇨⇪") +
                chars("⇄⇅⇆➔➜➝➞➟➡➢➣➤➥➦➧➨➩➪➫➬➭➮➯➱") +
                chars("⟵⟶⟷⟹⟺"),
        ),
        Category(
            "box",
            "制表符",
            chars("─│┌┐└┘├┤┬┴┼") +
                chars("═║╒╓╔╗╘╙╚╝╞╟╠╣╤╥╦╧╨╩╪╫╬") +
                chars("▀▄█░▒▓▔▕▏▎▍▌▋▊▉"),
        ),
        Category(
            "greek",
            "希腊",
            chars("αβγδεζηθικλμνξοπρστυφχψως") +
                chars("ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ"),
        ),
        Category(
            "russian",
            "俄文",
            chars("АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ") +
                chars("абвгдеёжзийклмнопрстуфхцчшщъыьэюя"),
        ),
        Category(
            "japanese",
            "日文",
            chars("あいうえおかきくけこさしすせそたちつてと") +
                chars("なにぬねのはひふへほまみむめもやゆよ") +
                chars("らりるれろわをん") +
                chars("アイウエオカキクケコサシスセソタチツテト") +
                chars("ナニヌネノハヒフヘホマミムメモヤユヨ") +
                chars("ラリルレロワヲン") +
                chars("ー・〜゛゜ヽヾゝゞ"),
        ),
        Category(
            "special",
            "特殊",
            chars("°§¶†‡•‥※′″¨´ˊˋ―‐‑‒–—‖¦") +
                chars("‹›«»„‟‚‛") +
                chars("♀♂⚥☥✝☦☪☸☯") +
                chars("♈♉♊♋♌♍♎♏♐♑♒♓"),
        ),
    )

    /** 分类 id 对应的分类，找不到返回 null。 */
    fun of(id: String): Category? = categories.firstOrNull { it.id == id }

    /** 把用过的符号挪到最前，去重后截到 [limit] 条。 */
    fun rememberRecent(recent: List<String>, symbol: String, limit: Int = MAX_RECENT): List<String> {
        if (symbol.isEmpty()) return recent
        val next = ArrayList<String>(recent.size + 1)
        next += symbol
        recent.forEach { if (it != symbol) next += it }
        return if (next.size > limit) next.subList(0, limit).toList() else next
    }

    /** 把一段连续字符拆成单个符号。 */
    private fun chars(text: String): List<String> = text.map { it.toString() }
}
