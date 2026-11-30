// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

use crate::pinyin_lexicon;

const BASE_STR: &str = "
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
";

const EXTRA_STR: &str = "lve nve biang cei rua den fiao kei tei";

const INDEXED_STR: &str = "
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
";

const INITIALS: &[&str] = &[
    "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r",
    "z", "c", "s", "y", "w",
];

const ZERO_INITIAL: &[&str] = &[
    "a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng", "er", "o", "ou", "m", "n", "ng", "hm",
];

static ALL_VEC: OnceLock<Vec<&'static str>> = OnceLock::new();
static ALL_SET: OnceLock<HashSet<&'static str>> = OnceLock::new();
static INDEXED_VEC: OnceLock<Vec<&'static str>> = OnceLock::new();
static INDEXED_SET: OnceLock<HashSet<&'static str>> = OnceLock::new();

pub fn all() -> &'static [&'static str] {
    ALL_VEC.get_or_init(|| {
        BASE_STR
            .split_whitespace()
            .chain(EXTRA_STR.split_whitespace())
            .collect()
    })
}

pub fn all_set() -> &'static HashSet<&'static str> {
    ALL_SET.get_or_init(|| all().iter().copied().collect())
}

pub fn indexed() -> &'static [&'static str] {
    INDEXED_VEC.get_or_init(|| INDEXED_STR.split_whitespace().collect())
}

pub fn indexed_set() -> &'static HashSet<&'static str> {
    INDEXED_SET.get_or_init(|| indexed().iter().copied().collect())
}

pub fn split(syllable: &str) -> (&str, &str) {
    if ZERO_INITIAL.contains(&syllable) {
        return ("", syllable);
    }
    for &initial in INITIALS {
        if syllable.len() > initial.len() && syllable.starts_with(initial) {
            return (initial, &syllable[initial.len()..]);
        }
    }
    ("", syllable)
}

/* ---------------- NineKeyDigits ---------------- */

const LETTERS: &[u8] = b"abcdefghijklmnopqrstuvwxyz";
const DIGITS: &[u8] = b"22233344455566677778889999";
const ERASED: &[&str] = &["m", "n", "lue", "ng", "hm"];
const MAX_SYLLABLE_DIGITS: usize = 6;
const MAX_PATHS: usize = 16;

static BY_DIGITS: OnceLock<HashMap<String, Vec<&'static str>>> = OnceLock::new();

fn by_digits() -> &'static HashMap<String, Vec<&'static str>> {
    BY_DIGITS.get_or_init(|| {
        let mut map: HashMap<String, Vec<&'static str>> = HashMap::new();
        for &syl in all() {
            if ERASED.contains(&syl) {
                continue;
            }
            let d = digits_of(syl);
            if !d.is_empty() {
                map.entry(d).or_default().push(syl);
            }
        }
        map
    })
}

pub fn digits_of(syllable: &str) -> String {
    let mut out = String::with_capacity(syllable.len());
    for b in syllable.bytes() {
        let Some(pos) = LETTERS.iter().position(|&c| c == b) else {
            return String::new();
        };
        out.push(DIGITS[pos] as char);
    }
    out
}

pub fn is_digits(text: &str) -> bool {
    !text.is_empty() && text.bytes().all(|b| b.is_ascii_digit())
}

pub fn nine_key_to_pinyin(digits: &str, word: Option<&str>) -> Option<String> {
    if !is_digits(digits) {
        return None;
    }
    let map = by_digits();
    let n = digits.len();
    let mut paths: Vec<Option<Vec<Vec<&'static str>>>> = vec![None; n + 1];
    paths[0] = Some(vec![Vec::new()]);
    for end in 1..=n {
        let mut found: Vec<Vec<&'static str>> = Vec::new();
        let start_min = end.saturating_sub(MAX_SYLLABLE_DIGITS);
        for start in start_min..end {
            let Some(head) = paths[start].as_ref() else {
                continue;
            };
            let Some(syllables) = map.get(&digits[start..end]) else {
                continue;
            };
            for path in head {
                for &syl in syllables {
                    if found.len() >= MAX_PATHS {
                        break;
                    }
                    let mut next = path.clone();
                    next.push(syl);
                    found.push(next);
                }
            }
        }
        if !found.is_empty() {
            found.sort_by(|a, b| {
                a.len()
                    .cmp(&b.len())
                    .then_with(|| a.concat().cmp(&b.concat()))
            });
            found.truncate(MAX_PATHS);
            paths[end] = Some(found);
        }
    }
    let candidates = paths[n].as_ref()?;
    if let Some(w) = word {
        if let Some(dict_py) = pinyin_lexicon::pinyin(w) {
            let dict_parts: Vec<&str> = dict_py.split(' ').collect();
            if let Some(hit) = candidates.iter().find(|c| c.as_slice() == dict_parts.as_slice()) {
                return Some(hit.join(" "));
            }
        }
        let char_len = w.chars().count();
        if let Some(hit) = candidates.iter().find(|c| c.len() == char_len) {
            return Some(hit.join(" "));
        }
    }
    candidates.first().map(|c| c.join(" "))
}
