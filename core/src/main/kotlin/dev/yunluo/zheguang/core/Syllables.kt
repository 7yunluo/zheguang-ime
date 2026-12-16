// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 拼音音节表与声韵母拆分。 */
object Syllables {

    /** 《汉语拼音音节表》的 411 个常规拼音音节。 */
    val BASE: List<String> = """
        a ai an ang ao ba bai ban bang bao bei ben beng bi
        bian biao bie bin bing bo bu ca cai can cang cao ce cen
        ceng cha chai chan chang chao che chen cheng chi chong chou chu chua
        chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo
        da dai dan dang dao de dei deng di dia dian diao die ding
        diu dong dou du duan dui dun duo e ei en eng er fa
        fan fang fei fen feng fo fou fu ga gai gan gang gao ge
        gei gen geng gong gou gu gua guai guan guang gui gun guo ha
        hai han hang hao he hei hen heng hm hong hou hu hua huai
        huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong
        jiu ju juan jue jun ka kai kan kang kao ke ken keng kong
        kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao
        le lei leng li lia lian liang liao lie lin ling liu lo long
        lou lu luan lue lun luo lv m ma mai man mang mao me
        mei men meng mi mian miao mie min ming miu mo mou mu n
        na nai nan nang nao ne nei nen neng ng ni nian niang niao
        nie nin ning niu nong nou nu nuan nue nuo nv o ou pa
        pai pan pang pao pei pen peng pi pian piao pie pin ping po
        pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan
        que qun ran rang rao re ren reng ri rong rou ru ruan rui
        run ruo sa sai san sang sao se sen seng sha shai shan shang
        shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun
        shuo si song sou su suan sui sun suo ta tai tan tang tao
        te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
        wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao
        xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye
        yi yin ying yo yong you yu yuan yue yun za zai zan zang
        zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng
        zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou
        zu zuan zui zun zuo
    """.trim().split(Regex("\\s+"))

    /** 词库里出现的非常用音节，以及 lve/nve 这种 lue/nue 的异拼。 */
    val EXTRA: List<String> = """
        lve nve biang cei rua den fiao kei tei
    """.trim().split(Regex("\\s+"))

    /**
     * 按字母序的 413 个普通话音节，搜狗与微软的用户词库用它当音节下标表。
     *
     * 两家在 lue/lve、nue/nve 上拼法不同，这里统一写成 v 的形式。
     */
    val INDEXED: List<String> = """
        a ai an ang ao ba bai ban bang bao
        bei ben beng bi bian biao bie bin bing bo
        bu ca cai can cang cao ce cen ceng cha
        chai chan chang chao che chen cheng chi chong chou
        chu chua chuai chuan chuang chui chun chuo ci cong
        cou cu cuan cui cun cuo da dai dan dang
        dao de dei den deng di dia dian diao die
        ding diu dong dou du duan dui dun duo e
        ei en eng er fa fan fang fei fen feng
        fiao fo fou fu ga gai gan gang gao ge
        gei gen geng gong gou gu gua guai guan guang
        gui gun guo ha hai han hang hao he hei
        hen heng hong hou hu hua huai huan huang hui
        hun huo ji jia jian jiang jiao jie jin jing
        jiong jiu ju juan jue jun ka kai kan kang
        kao ke kei ken keng kong kou ku kua kuai
        kuan kuang kui kun kuo la lai lan lang lao
        le lei leng li lia lian liang liao lie lin
        ling liu lo long lou lu luan lve lun luo
        lv ma mai man mang mao me mei men meng
        mi mian miao mie min ming miu mo mou mu
        na nai nan nang nao ne nei nen neng ni
        nian niang niao nie nin ning niu nong nou nu
        nuan nve nun nuo nv o ou pa pai pan
        pang pao pei pen peng pi pian piao pie pin
        ping po pou pu qi qia qian qiang qiao qie
        qin qing qiong qiu qu quan que qun ran rang
        rao re ren reng ri rong rou ru rua ruan
        rui run ruo sa sai san sang sao se sen
        seng sha shai shan shang shao she shei shen sheng
        shi shou shu shua shuai shuan shuang shui shun shuo
        si song sou su suan sui sun suo ta tai
        tan tang tao te tei teng ti tian tiao tie
        ting tong tou tu tuan tui tun tuo wa wai
        wan wang wei wen weng wo wu xi xia xian
        xiang xiao xie xin xing xiong xiu xu xuan xue
        xun ya yan yang yao ye yi yin ying yo
        yong you yu yuan yue yun za zai zan zang
        zao ze zei zen zeng zha zhai zhan zhang zhao
        zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai
        zhuan zhuang zhui zhun zhuo zi zong zou zu zuan
        zui zun zuo
        """.trim().split(Regex("\\s+"))

    /** 引擎实际接受的音节集合。 */
    val ALL: List<String> = BASE + EXTRA

    /** 26 键全拼下 j/q/x/y 后的 ü 用 v 代替的兼容拼法（ju/jv、jue/jve、juan/jvan、jun/jvn）。 */
    val FULL_PINYIN_V_VARIANTS: List<String> = listOf(
        "jv", "jvan", "jve", "jvn",
        "qv", "qvan", "qve", "qvn",
        "xv", "xvan", "xve", "xvn",
        "yv", "yvan", "yve", "yvn",
    )

    private val FULL_PINYIN_V_SET: Set<String> = FULL_PINYIN_V_VARIANTS.toHashSet()

    /** 26 键全拼合法音节集合（常规音节 + 异拼 + j/q/x/y+v）。 */
    val FULL_PINYIN_ALL: List<String> = ALL + FULL_PINYIN_V_VARIANTS

    /** 把单个 26 键全拼音节里的 j/q/x/y+v 还原成 j/q/x/y+u，并把 lue/nue 归一成词库标准拼法 lve/nve。 */
    fun canonicalFullPinyinSyllable(syllable: String): String = when {
        syllable in FULL_PINYIN_V_SET -> "${syllable[0]}u${syllable.substring(2)}"
        syllable == "lue" -> "lve"
        syllable == "nue" -> "nve"
        else -> syllable
    }

    /** 把全拼输入串里的 j/q/x/y+v 还原成 j/q/x/y+u、lue/nue 归一成 lve/nve，避免跨音节误改 lu+en/er/ei。 */
    fun canonicalFullPinyin(input: String): String {
        if (input.length < 2) return input
        var builder: StringBuilder? = null
        var index = 0
        while (index < input.length) {
            val ch = input[index]
            if (index + 1 < input.length &&
                (ch == 'j' || ch == 'q' || ch == 'x' || ch == 'y' ||
                    ch == 'J' || ch == 'Q' || ch == 'X' || ch == 'Y') &&
                (input[index + 1] == 'v' || input[index + 1] == 'V')
            ) {
                if (builder == null) {
                    builder = StringBuilder(input.length).append(input, 0, index)
                }
                builder.append(ch)
                builder.append(if (input[index + 1] == 'V') 'U' else 'u')
                index += 2
                continue
            }
            if (index + 2 < input.length &&
                (ch == 'l' || ch == 'n' || ch == 'L' || ch == 'N') &&
                (input[index + 1] == 'u' || input[index + 1] == 'U') &&
                (input[index + 2] == 'e' || input[index + 2] == 'E') &&
                isCanonicalUeBoundary(input, index + 3)
            ) {
                if (builder == null) {
                    builder = StringBuilder(input.length).append(input, 0, index)
                }
                builder.append(ch)
                builder.append(if (input[index + 1] == 'U') 'V' else 'v')
                builder.append(input[index + 2])
                index += 3
                continue
            }
            builder?.append(ch)
            index++
        }
        return builder?.toString() ?: input
    }

    /** 判断 lue/nue 之后是否构成独立音节边界（排除 lu+ei、lu+en、lu+er 等跨音节误判）。 */
    private fun isCanonicalUeBoundary(input: String, after: Int): Boolean {
        if (after >= input.length) return true
        val next = input[after].lowercaseChar()
        if (next == 'i') return false
        if (next == 'n' || next == 'r') {
            if (after + 1 >= input.length) return false
            val afterNext = input[after + 1].lowercaseChar()
            return afterNext == 'a' || afterNext == 'e' || afterNext == 'i' ||
                afterNext == 'o' || afterNext == 'u' || afterNext == 'v'
        }
        return true
    }

    /** 声母表，按长度优先匹配。 */
    val INITIALS: List<String> = listOf(
        "zh", "ch", "sh",
        "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
        "j", "q", "x", "r", "z", "c", "s", "y", "w",
    )

    /** 零声母音节。 */
    private val ZERO_INITIAL: Set<String> = setOf(
        "a", "ai", "an", "ang", "ao",
        "e", "ei", "en", "eng", "er",
        "o", "ou", "m", "n", "ng", "hm",
    )

    /** 拆分声母与韵母；零声母音节返回空声母。 */
    fun split(syllable: String): Pair<String, String> {
        if (syllable in ZERO_INITIAL) return "" to syllable
        for (initial in INITIALS) {
            if (syllable.length > initial.length && syllable.startsWith(initial)) {
                return initial to syllable.substring(initial.length)
            }
        }
        return "" to syllable
    }

    fun initialOf(syllable: String): String = split(syllable).first

    fun finalOf(syllable: String): String = split(syllable).second
}
