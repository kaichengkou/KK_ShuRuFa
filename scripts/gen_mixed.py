#!/usr/bin/env python3
"""Rebuild the small, exact-match Chinese-keyboard lexicon. No network or submodules.

Run: python3 scripts/gen_mixed.py [--check]
Source tables are the committed outputs of gen_predict_words.py (FrequencyWords,
CC BY-SA 4.0, and Tatoeba, CC BY 2.0 FR). Keep one sorted row per raw key.
English words retain case; '=' means use the key itself. Russian keys are the
physical QWERTY equivalents of ЙЦУКЕН. Never reinterpret punctuation.
"""
import argparse
import re
from pathlib import Path

DATA = Path(__file__).resolve().parents[1] / "app/src/main/assets/data"
EN = "qwertyuiopasdfghjklzxcvbnm"
RU = "йцукенгшщзфывапролдячсмить"
TO_EN = str.maketrans(RU, EN)

# Reject an ordinary dictionary hit when the *entire* input is also plausible
# full pinyin, e.g. long, song, change (chang + e) or data (da + ta).
SYLLABLES = frozenset("""
a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong
chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo
da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du
duan dui dun duo e ei en eng er fa fan fang fei fen feng fo fou fu
ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
ka kai kan kang kao ke ken keng kong kou ku kua kuai kuan kuang kui kun kuo
la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long
lou lu luan lue lun luo lv lve ma mai man mang mao me mei men meng mi mian miao
mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian niang
niao nie nin ning niu nong nou nu nuan nue nuo nv nve o ou
pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo
sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng
shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo
ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu
xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng
zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
""".split())

TECH = """
InSe LaTeX TeX XeLaTeX BibTeX Git GitHub GitLab OpenAI ChatGPT Codex Claude Gemini
Python NumPy SciPy Jupyter Kotlin Java JavaScript TypeScript Android Linux Ubuntu
Windows macOS iOS iPhone iPad MacBook Microsoft Google Chrome Gmail WhatsApp Telegram
WeChat YouTube Spotify Reddit Discord Zoom Slack Notion Figma VSCode Rime Whisper
ONNX PyTorch TensorFlow CUDA CPU GPU RAM SSD USB WiFi Bluetooth API SDK APK IME
PDF PPT Excel Word PowerPoint HTML CSS JSON XML YAML SQL HTTP HTTPS SSH VPN URL
UTF Markdown Docker Gradle ADB DFT DFTD VASP PBE GGA LDA HSE SOC XRD STM AFM
PhD DOI arXiv ORCID MATLAB Mathematica Wolfram Zotero Overleaf
""".split()

# Names often score below the subtitle cutoff. Preserve a small exact set
# with reliable capitalization rather than admitting every rare dictionary word.
NAMES = """
Tom Sam Bob Alex Alice Anna Max John James Jack Mary David Emma Julia Daniel
Andrew Peter Paul Michael Kate Emily George Nick Harry Helen Chris Steven
Андрей Алексей Алекс Александр Анна Алиса Мария Иван Иванов Сергей
Олег Елена Ирина Наташа Павел Роман Светлана Максим Дмитрий Владимир
Москва Россия Китай МГУ физика математика физфак университет семинар лекция
""".split()

# Widely used romanizations, including words with Russian letters that are
# punctuation on a US keyboard (б, ю, ж, х, ъ, э). Do not guess individual
# letters from phonetics or generate extra spellings on the phone.
ALIASES = {
    "privet": "привет", "spasibo": "спасибо", "pozhaluysta": "пожалуйста",
    "horosho": "хорошо", "khorosho": "хорошо", "konechno": "конечно",
    "zdravstvuyte": "здравствуйте", "zdravstvuite": "здравствуйте",
    "poka": "пока", "dobroe": "доброе", "utro": "утро", "vecher": "вечер",
    "moskva": "Москва", "rossiya": "Россия", "rossia": "Россия", "mgu": "МГУ",
    "andrey": "Андрей", "andrei": "Андрей", "ivan": "Иван", "mikhail": "Михаил",
    "dmitry": "Дмитрий", "sergey": "Сергей", "natasha": "Наташа",
}


def pinyin(key):
    ends = {0}
    for stop in range(1, len(key) + 1):
        if any(start in ends and key[start:stop] in SYLLABLES for start in range(max(0, stop - 6), stop)):
            ends.add(stop)
    return len(key) in ends


def ambiguous(key):
    # Also protect an abbreviated first/last syllable (e.g. mai + l).
    return (pinyin(key) or
            (key[0] in "bpmfdtnlgkhjqxrzcswy" and pinyin(key[1:])) or
            (key[-1] in "bpmfdtnlgkhjqxrzcswy" and pinyin(key[:-1])))


def build():
    rows = {}

    def add(word, english, curated=False):
        key = word.lower() if english else word.lower().translate(TO_EN)
        if not (3 if curated else 4) <= len(key) <= 20 or not re.fullmatch("[a-z]+", key):
            return
        if not curated and ambiguous(key):
            return
        # An English/Russian overlap can keep both, English first. Either
        # language may be independently disabled in the keyboard settings.
        pair = rows.setdefault(key, ["", ""])
        pair[0 if english else 1] = "=" if word == key else word

    for lang in ("en", "ru"):
        with (DATA / f"{lang}_words.txt").open(encoding="utf-8") as source:
            for line in source:
                word, score, *forms = line.rstrip().split("\t")
                if int(score) >= 125:
                    add(forms[0] if forms else word, lang == "en")
    for word in TECH + NAMES:
        add(word, word.isascii(), curated=True)
    for key, word in ALIASES.items():
        rows.setdefault(key, ["", ""])[1] = word

    lines = []
    for key, (en, ru) in sorted(rows.items()):
        lines.append(f"{key}\t{en}" + (f"\t{ru}" if ru else "") + "\n")
    return "".join(lines).encode("utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="compare against the committed asset")
    args = parser.parse_args()
    path = DATA / "mixed_words.txt"
    content = build()
    if args.check:
        if not path.is_file() or path.read_bytes() != content:
            parser.error("mixed_words.txt is stale, run scripts/gen_mixed.py")
    else:
        path.write_bytes(content)
    print(content.count(b"\n"), "keys,", len(content), "bytes")
