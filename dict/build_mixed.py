#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成 Android 与桌面端共用的 Rime 中英混输词表（mixed/en.txt 与 mixed/cn_en.txt）。

数据来源与权重设计：
1. 基础英文词面来自 rime-ice 的 `en.dict.yaml` + `en_ext.dict.yaml`（或离线沿用仓库现有表），
   基础权重取自 `engine/src/main/resources/english_words.txt` 的对数刻度（1..1000）。
   **不要**把词面换成词频表：词频表来自字幕语料，含大量碎词（`hel`、`wom` 等），
   进了混输表会在拼音模式下把整码英文顶到中文前面。
2. 针对 2018 字幕语料缺失导致的现代科技 / AI / 开发 / 操作系统 / 品牌 / 日常英文词
   `weight = 1` 缺陷，叠加精选高频现代词分层权重（550..950），保证 `API`、`ChatGPT`、
   `GitHub`、`TypeScript`、`JavaScript`、`Docker`、`iOS`、`macOS` 等在补全与整码中
   压过生僻词（如 `javelin`、`chatter`）。
3. 显式白名单支持安全的字母数字 / 带点 / 符号科技词（如 `k8s`、`MP4`、`5G`、`GPT4o`、
   `C++`、`Node.js`、`RTX` 等）。
4. 中英混词（`mixed/cn_en.txt`）在 rime-ice 基础上补充 240+ 高频日常中英混输短语，
   并输出向后兼容的第 4 列权重（`词<TAB>块…<TAB>块类型<TAB>权重`），同时校验全部拼音读音
   并双端同步写入 `engine-rime/.../mixed/` 与 `linux/.../mixed/`。
"""

from __future__ import annotations

import argparse
import math
import re
import urllib.request
from pathlib import Path

SOURCE_TEMPLATE = "https://raw.githubusercontent.com/iDvel/rime-ice/main/en_dicts/{name}"
CACHE_DIR = Path("/tmp/rime-ice-mixed")
ROOT = Path(__file__).resolve().parent.parent
ANDROID_MIXED_DIR = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "mixed"
DESKTOP_MIXED_DIR = ROOT / "linux" / "src" / "rime" / "mixed"
EN_OUTPUT = ANDROID_MIXED_DIR / "en.txt"
CN_EN_OUTPUT = ANDROID_MIXED_DIR / "cn_en.txt"
FREQ_FILE = ROOT / "engine" / "src" / "main" / "resources" / "english_words.txt"
PINYIN_DICT = ROOT / "dict" / "zheguang_pinyin.dict.yaml"

# 英文词库：正经单词 + 缩写与互联网词
EN_TABLES = ("en.dict.yaml", "en_ext.dict.yaml")
CN_EN_TABLE = "cn_en.txt"

EN_HEADER = """\
# Rime mixed english table
# 格式：词<TAB>权重（数据由 dict/build_mixed.py 生成）
# 词面来自 rime-ice 的 en.dict / en_ext.dict（GPL-3.0）与现代科技/高频精选表，权重融合 english_words.txt（CC BY-SA 4.0）
"""
CN_EN_HEADER = """\
# Rime mixed cn_en table
# 格式：词<TAB>块 块 …<TAB>块类型（p 拼音音节，l 拉丁字母段）<TAB>权重
# 数据由 dict/build_mixed.py 生成，基础来源 rime-ice（GPL-3.0），补充高频日常中英混输短语与分层权重
"""

# 两字母词只留缩写（OK、TV、AI），另放行这两个常用小写词
TWO_LETTER_WHITELIST = {"ok", "hi"}
# 普通英文词面形状：纯字母，或带撇号的缩写（don't）
WORD_FORM = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*")
# 精选科技词允许的安全形状：字母数字、带点框架名（Node.js）、C++ / C#
TECH_TOKEN_FORM = re.compile(r"[A-Za-z0-9]+(?:[.+][A-Za-z0-9]+|\+{2}|#)?")
# 阿拉伯数字的读音，每位数占一个音节
DIGIT_READINGS = ("ling", "yi", "yao", "er", "liang", "san", "si", "wu", "liu", "qi", "ba", "jiu")
# 英文权重的对数刻度上限
MAX_WEIGHT = 1000
# 上游未分级混词的默认权重
DEFAULT_CN_EN_WEIGHT = 100

# 现代科技 / AI / 开发 / 系统 / 品牌 / 高频日常英文分层权重（550..950）
# 规则：
# - 保持 MixedInputSmokeTest 约束：不把任何 `hel*` 词抬到 `hell`(735) 之上
# - 专有名词 / 缩写使用规范大小写；通用英文高频词保持小写
# - 最终权重取 max(字幕语料权重, 精选权重)
CURATED_ENGLISH_TIER: dict[str, tuple[str, int]] = {
    # Tier 1 (860..950): 每日超高频 AI / 开发 / 系统 / 品牌 / 缩写
    "ai": ("AI", 920),
    "api": ("API", 910),
    "chatgpt": ("ChatGPT", 900),
    "github": ("GitHub", 900),
    "wifi": ("WiFi", 890),
    "python": ("Python", 880),
    "pdf": ("PDF", 880),
    "iphone": ("iPhone", 870),
    "ios": ("iOS", 870),
    "android": ("Android", 870),
    "google": ("Google", 870),
    "wechat": ("WeChat", 870),
    "javascript": ("JavaScript", 870),
    "git": ("Git", 870),
    "go": ("Go", 870),
    "gpt": ("GPT", 870),
    "gpu": ("GPU", 870),
    "json": ("JSON", 870),
    "ppt": ("PPT", 870),
    "claude": ("Claude", 860),
    "gemini": ("Gemini", 860),
    "openai": ("OpenAI", 860),
    "deepseek": ("DeepSeek", 860),
    "llm": ("LLM", 860),
    "typescript": ("TypeScript", 860),
    "java": ("Java", 860),
    "docker": ("Docker", 860),
    "linux": ("Linux", 860),
    "windows": ("Windows", 860),
    "vscode": ("VSCode", 860),
    "http": ("HTTP", 860),
    "sql": ("SQL", 860),
    "vpn": ("VPN", 860),
    "qq": ("QQ", 860),
    # Tier 2 (790..855): 核心开发 / 框架 / 协议 / 硬件 / 常用科技与日常词
    "https": ("HTTPS", 850),
    "url": ("URL", 850),
    "cpu": ("CPU", 850),
    "ui": ("UI", 850),
    "apple": ("Apple", 850),
    "html": ("HTML", 840),
    "css": ("CSS", 840),
    "kotlin": ("Kotlin", 840),
    "ssh": ("SSH", 840),
    "pr": ("PR", 840),
    "react": ("React", 840),
    "app": ("app", 840),
    "rust": ("Rust", 830),
    "kubernetes": ("Kubernetes", 830),
    "sdk": ("SDK", 830),
    "bilibili": ("Bilibili", 830),
    "bug": ("bug", 830),
    "time": ("time", 830),
    "macos": ("macOS", 820),
    "ipad": ("iPad", 820),
    "leetcode": ("LeetCode", 820),
    "vue": ("Vue", 820),
    "code": ("code", 820),
    "data": ("data", 820),
    "chrome": ("Chrome", 820),
    "mac": ("Mac", 820),
    "excel": ("Excel", 820),
    "ux": ("UX", 810),
    "nginx": ("Nginx", 810),
    "redis": ("Redis", 810),
    "email": ("email", 810),
    "usb": ("USB", 810),
    "vip": ("VIP", 810),
    "ok": ("OK", 810),
    "pytorch": ("PyTorch", 800),
    "test": ("test", 800),
    "demo": ("demo", 800),
    "ps": ("PS", 800),
    "mysql": ("MySQL", 800),
    "ip": ("IP", 800),
    "id": ("ID", 800),
    "pc": ("PC", 800),
    "os": ("OS", 800),
    "yaml": ("YAML", 790),
    "macbook": ("MacBook", 790),
    "cursor": ("Cursor", 790),
    "copilot": ("Copilot", 790),
    "qwen": ("Qwen", 790),
    "utf": ("UTF", 790),
    "file": ("file", 790),
    "push": ("push", 790),
    "node": ("node", 790),
    "aws": ("AWS", 790),
    "youtube": ("YouTube", 790),
    "tiktok": ("TikTok", 790),
    "steam": ("Steam", 790),
    "switch": ("Switch", 790),
    "word": ("word", 790),
    # Tier 3 (710..785): 高频工程 / AI / 云服务 / 工具 / 日常开发动词
    "cuda": ("CUDA", 780),
    "gitlab": ("GitLab", 780),
    "cache": ("cache", 780),
    "emoji": ("emoji", 780),
    "log": ("log", 780),
    "copy": ("copy", 780),
    "save": ("save", 780),
    "next": ("next", 780),
    "prompt": ("prompt", 780),
    "token": ("token", 780),
    "branch": ("branch", 780),
    "commit": ("commit", 780),
    "merge": ("merge", 780),
    "deploy": ("deploy", 780),
    "debug": ("debug", 780),
    "notion": ("Notion", 780),
    "figma": ("Figma", 780),
    "markdown": ("Markdown", 780),
    "ssd": ("SSD", 780),
    "ram": ("RAM", 780),
    "dns": ("DNS", 780),
    "tcp": ("TCP", 780),
    "cli": ("CLI", 780),
    "ide": ("IDE", 780),
    "rag": ("RAG", 780),
    "mcp": ("MCP", 780),
    "apk": ("APK", 780),
    "png": ("PNG", 780),
    "jpg": ("JPG", 780),
    "svg": ("SVG", 780),
    "gif": ("GIF", 780),
    "csv": ("CSV", 780),
    "xml": ("XML", 780),
    "ollama": ("Ollama", 770),
    "anthropic": ("Anthropic", 770),
    "tensorflow": ("TensorFlow", 770),
    "postgresql": ("PostgreSQL", 770),
    "sqlite": ("SQLite", 770),
    "mongodb": ("MongoDB", 770),
    "flutter": ("Flutter", 770),
    "swift": ("Swift", 770),
    "gradle": ("Gradle", 770),
    "cmake": ("CMake", 770),
    "ubuntu": ("Ubuntu", 770),
    "safari": ("Safari", 770),
    "telegram": ("Telegram", 770),
    "discord": ("Discord", 770),
    "slack": ("Slack", 770),
    "alipay": ("Alipay", 770),
    "nvidia": ("NVIDIA", 770),
    "link": ("link", 770),
    "pull": ("pull", 770),
    "share": ("share", 770),
    "web": ("web", 770),
    "llama": ("Llama", 770),
    "otp": ("OTP", 770),
    "nfc": ("NFC", 770),
    "gps": ("GPS", 770),
    "sim": ("SIM", 770),
    "sms": ("SMS", 770),
    "kpi": ("KPI", 770),
    "okr": ("OKR", 770),
    "ddl": ("DDL", 770),
    "bgm": ("BGM", 770),
    "vlog": ("Vlog", 770),
    "airpods": ("AirPods", 760),
    "bash": ("bash", 760),
    "sudo": ("sudo", 760),
    "sync": ("sync", 760),
    "line": ("line", 760),
    "page": ("page", 760),
    "case": ("case", 760),
    "agent": ("agent", 760),
    "model": ("model", 760),
    "server": ("server", 760),
    "client": ("client", 760),
    "config": ("config", 760),
    "script": ("script", 760),
    "plugin": ("plugin", 760),
    "issue": ("issue", 760),
    "repo": ("repo", 760),
    "regex": ("regex", 760),
    "graphql": ("GraphQL", 760),
    "fastapi": ("FastAPI", 760),
    "cargo": ("Cargo", 760),
    "firefox": ("Firefox", 760),
    "cloudflare": ("Cloudflare", 760),
    "vercel": ("Vercel", 760),
    "azure": ("Azure", 760),
    "gcp": ("GCP", 760),
    "feishu": ("Feishu", 760),
    "dingtalk": ("DingTalk", 760),
    "zoom": ("Zoom", 760),
    "teams": ("Teams", 760),
    "outlook": ("Outlook", 760),
    "powerpoint": ("PowerPoint", 760),
    "photoshop": ("Photoshop", 760),
    "ssl": ("SSL", 760),
    "tls": ("TLS", 760),
    "jwt": ("JWT", 760),
    "ocr": ("OCR", 760),
    "asr": ("ASR", 760),
    "tts": ("TTS", 760),
    "ime": ("IME", 760),
    "onnx": ("ONNX", 760),
    "vllm": ("vLLM", 760),
    "lora": ("LoRA", 760),
    "aigc": ("AIGC", 760),
    "agi": ("AGI", 760),
    "fps": ("FPS", 760),
    "hdr": ("HDR", 760),
    "oled": ("OLED", 760),
    "hdmi": ("HDMI", 760),
    "rmb": ("RMB", 760),
    "usd": ("USD", 760),
    "ktv": ("KTV", 760),
    "nba": ("NBA", 760),
    "diy": ("DIY", 760),
    "mode": ("mode", 750),
    "base": ("base", 750),
    "core": ("core", 740),
    "menu": ("menu", 740),
    "build": ("build", 740),
    "cloud": ("cloud", 740),
    "proxy": ("proxy", 740),
    "shell": ("shell", 740),
    "cookie": ("cookie", 740),
    "review": ("review", 740),
    "wiki": ("wiki", 740),
    "doc": ("doc", 740),
    "status": ("status", 740),
    "update": ("update", 740),
    "upload": ("upload", 740),
    "debian": ("Debian", 740),
    "edge": ("Edge", 740),
    "twitter": ("Twitter", 740),
    "spotify": ("Spotify", 740),
    "netflix": ("Netflix", 740),
    "supabase": ("Supabase", 740),
    "firebase": ("Firebase", 740),
    "tesla": ("Tesla", 740),
    "xbox": ("Xbox", 740),
    "latex": ("LaTeX", 740),
    "unicode": ("Unicode", 740),
    "grpc": ("gRPC", 740),
    "wasm": ("WASM", 740),
    "rest": ("REST", 740),
    "crud": ("CRUD", 740),
    "saas": ("SaaS", 740),
    "cdn": ("CDN", 740),
    "udp": ("UDP", 740),
    "gui": ("GUI", 740),
    "orm": ("ORM", 740),
    "npu": ("NPU", 740),
    "rgb": ("RGB", 740),
    "dpi": ("DPI", 740),
    "toml": ("TOML", 740),
    "tsv": ("TSV", 740),
    "jni": ("JNI", 740),
    "ndk": ("NDK", 740),
    "ipa": ("IPA", 740),
    "dmg": ("DMG", 740),
    "exe": ("EXE", 740),
    "msi": ("MSI", 740),
    "nlp": ("NLP", 740),
    "mvp": ("MVP", 740),
    "roi": ("ROI", 740),
    "ceo": ("CEO", 740),
    "cto": ("CTO", 740),
    "tv": ("TV", 740),
    "vr": ("VR", 740),
    "ar": ("AR", 740),
    "qa": ("QA", 740),
    "pm": ("PM", 740),
    "hr": ("HR", 740),
    "ci": ("CI", 740),
    "cd": ("CD", 740),
    "js": ("JS", 740),
    "ts": ("TS", 740),
    "qr": ("QR", 740),
    "suv": ("SUV", 740),
    "bmi": ("BMI", 740),
    "spa": ("SPA", 740),
    # Tier 4 (600..700): 重要科技/生态补充词（不干扰 hell=735 等核心常用词）
    "gguf": ("GGUF", 700),
    "rlhf": ("RLHF", 700),
    "sft": ("SFT", 700),
    "cors": ("CORS", 700),
    "oauth": ("OAuth", 700),
    "sftp": ("SFTP", 690),
    "ftp": ("FTP", 690),
    "smtp": ("SMTP", 690),
    "imap": ("IMAP", 690),
    "simd": ("SIMD", 690),
    "cny": ("CNY", 690),
    "utc": ("UTC", 690),
    "gmt": ("GMT", 680),
    "iso": ("ISO", 680),
    "helm": ("Helm", 680),  # 严格低于 hell(735)，保护 hel 补全前三位 help/hello/hell
    "tailwind": ("Tailwind", 700),
    "electron": ("Electron", 700),
    "huggingface": ("HuggingFace", 700),
    "taobao": ("Taobao", 680),
    "douyin": ("Douyin", 680),
    "zhihu": ("Zhihu", 680),
    "weibo": ("Weibo", 680),
    "xiaomi": ("Xiaomi", 700),
    "huawei": ("Huawei", 700),
    "bytedance": ("ByteDance", 690),
    "tencent": ("Tencent", 700),
    "alibaba": ("Alibaba", 690),
}

# 安全的字母数字 / 带点 / 符号科技词白名单（写入 en.txt）
# 权重经过对齐：避免在仅保留 a-z 的旧版编码下压过同名基础词（如 Base64 < base, Python3 < Python）
CURATED_TECH_TOKENS: list[tuple[str, int]] = [
    ("GPT4o", 850),
    ("5G", 840),
    ("C++", 840),
    ("GPT4", 830),
    ("Node.js", 830),
    ("k8s", 820),
    ("3D", 810),
    ("GPT5", 810),
    ("MP4", 800),
    ("RTX", 800),
    ("4G", 790),
    ("4K", 790),
    ("Next.js", 790),
    ("PS5", 790),
    ("H5", 780),
    ("UTF8", 780),
    ("C#", 770),
    ("M4", 770),
    ("MP3", 770),
    ("Vue.js", 770),
    ("2D", 760),
    ("A4", 760),
    ("B2B", 760),
    ("IPv6", 760),
    ("2K", 750),
    ("B2C", 750),
    ("Llama3", 750),
    ("MD5", 750),
    ("Qwen3", 750),
    ("React.js", 750),
    ("8K", 740),
    ("IPv4", 740),
    ("M3", 740),
    ("Python3", 740),
    ("SHA256", 740),
    ("Vue3", 740),
    ("Web3", 740),
    ("1080p", 730),
    ("ES6", 730),
    ("M1", 730),
    ("M2", 730),
    ("Base64", 720),
    ("HTTP2", 720),
    ("HTTP3", 720),
    ("O2O", 720),
]

# 上游 rime-ice cn_en.txt 里高频日常词的分层提权（无须重复写块定义）
UPSTREAM_CN_EN_BOOSTS: dict[str, int] = {
    "B站": 450,
    "T恤": 420,
    "OK了": 420,
    "OK吗": 400,
    "很OK": 400,
    "不OK": 360,
    "加QQ": 420,
    "QQ群": 420,
    "QQ号": 400,
    "QQ邮箱": 380,
    "P图": 420,
    "P个图": 360,
    "P一下": 350,
    "U盘": 430,
    "IP地址": 400,
    "SIM卡": 380,
    "SD卡": 380,
    "5G网络": 400,
    "4G网络": 360,
    "A4纸": 400,
    "3D打印": 380,
    "3D电影": 360,
    "Wi-Fi密码": 380,
    "VIP会员": 380,
    "AA制": 380,
    "卡拉OK": 380,
    "哆啦A梦": 380,
    "打call": 360,
    "改bug": 440,
    "写bug": 420,
    "有bug": 420,
    "没bug": 380,
    "没有bug": 360,
    "查bug": 380,
    "找bug": 380,
    "提bug": 380,
    "卡bug": 360,
    "立Flag": 360,
    "K歌": 360,
    "唱K": 360,
    "做B超": 360,
    "ATM机": 340,
    "POS机": 340,
    "Go语言": 380,
    "C语言": 400,
    "R语言": 340,
    "Android版": 340,
    "Android端": 340,
    "iOS版": 350,
    "iOS端": 350,
    "Mac版": 350,
    "Mac端": 350,
    "macOS版": 340,
    "Windows版": 340,
    "Windows端": 340,
    "Web端": 360,
    "Web开发": 360,
    "PC端": 360,
    "Ctrl键": 340,
    "Shift键": 340,
    "Enter键": 340,
    "Esc键": 340,
    "Tab键": 340,
    "Up主": 380,
    "查IP": 340,
    "换IP": 340,
    "公网IP": 350,
    "USB接口": 350,
    "USB线": 350,
    "第N次": 360,
    "N多次": 340,
    "N多个": 340,
    "N年": 340,
    "大V": 360,
    "嗑CP": 360,
    "A股": 380,
    "X光": 350,
    "CT检查": 340,
    "BOSS直聘": 360,
    "hold住": 350,
    "红Buff": 320,
    "蓝Buff": 320,
    "维生素C": 360,
    "维C": 360,
}

# 精选 250+ 高频日常中英混输短语：(词面, 块序列, 块类型, 权重)
# 所有 `p` 块在生成时会逐一校验在 zheguang_pinyin.dict.yaml 中存在，所有 `l` 块为纯小写 ASCII 字母
CURATED_CN_EN: list[tuple[str, str, str, int]] = [
    # --- 开发 / Git / 代码 / 工程 ---
    ("打开GitHub", "da kai github", "ppl", 460),
    ("上GitHub", "shang github", "pl", 420),
    ("看GitHub", "kan github", "pl", 400),
    ("传GitHub", "chuan github", "pl", 380),
    ("推GitHub", "tui github", "pl", 380),
    ("提PR", "ti pr", "pl", 460),
    ("合PR", "he pr", "pl", 420),
    ("审PR", "shen pr", "pl", 400),
    ("看PR", "kan pr", "pl", 410),
    ("写PR", "xie pr", "pl", 390),
    ("发PR", "fa pr", "pl", 380),
    ("修bug", "xiu bug", "pl", 470),
    ("调bug", "tiao bug", "pl", 410),
    ("解bug", "jie bug", "pl", 410),
    ("抓bug", "zhua bug", "pl", 370),
    ("复现bug", "fu xian bug", "ppl", 390),
    ("改Code", "gai code", "pl", 430),
    ("写Code", "xie code", "pl", 430),
    ("看Code", "kan code", "pl", 410),
    ("读Code", "du code", "pl", 380),
    ("跑Test", "pao test", "pl", 430),
    ("写Test", "xie test", "pl", 410),
    ("测Test", "ce test", "pl", 360),
    ("写Demo", "xie demo", "pl", 440),
    ("跑Demo", "pao demo", "pl", 420),
    ("看Demo", "kan demo", "pl", 400),
    ("做Demo", "zuo demo", "pl", 410),
    ("写SQL", "xie sql", "pl", 450),
    ("查SQL", "cha sql", "pl", 410),
    ("跑SQL", "pao sql", "pl", 400),
    ("调API", "diao api", "pl", 460),
    ("接API", "jie api", "pl", 430),
    ("写API", "xie api", "pl", 420),
    ("查API", "cha api", "pl", 400),
    ("看API", "kan api", "pl", 390),
    ("拉Git", "la git", "pl", 440),
    ("推Git", "tui git", "pl", 420),
    ("用Git", "yong git", "pl", 420),
    ("切Branch", "qie branch", "pl", 430),
    ("建Branch", "jian branch", "pl", 390),
    ("合Branch", "he branch", "pl", 390),
    ("删Branch", "shan branch", "pl", 360),
    ("清Cache", "qing cache", "pl", 430),
    ("加Cache", "jia cache", "pl", 380),
    ("看log", "kan log", "pl", 450),
    ("查log", "cha log", "pl", 420),
    ("打log", "da log", "pl", 410),
    ("翻log", "fan log", "pl", 370),
    ("跑Docker", "pao docker", "pl", 450),
    ("装Docker", "zhuang docker", "pl", 410),
    ("用Docker", "yong docker", "pl", 420),
    ("起Docker", "qi docker", "pl", 390),
    ("写Python", "xie python", "pl", 460),
    ("用Python", "yong python", "pl", 440),
    ("跑Python", "pao python", "pl", 410),
    ("学Python", "xue python", "pl", 420),
    ("写Java", "xie java", "pl", 440),
    ("用Java", "yong java", "pl", 410),
    ("学Java", "xue java", "pl", 400),
    ("写Kotlin", "xie kotlin", "pl", 420),
    ("用Kotlin", "yong kotlin", "pl", 400),
    ("写Rust", "xie rust", "pl", 420),
    ("用Rust", "yong rust", "pl", 400),
    ("学Rust", "xue rust", "pl", 390),
    ("写Go", "xie go", "pl", 410),
    ("用Go", "yong go", "pl", 390),
    ("写JS", "xie js", "pl", 410),
    ("写TS", "xie ts", "pl", 410),
    ("写CSS", "xie css", "pl", 400),
    ("写HTML", "xie html", "pl", 400),
    ("写JSON", "xie json", "pl", 400),
    ("改JSON", "gai json", "pl", 390),
    ("看JSON", "kan json", "pl", 380),
    ("转JSON", "zhuan json", "pl", 400),
    ("改YAML", "gai yaml", "pl", 380),
    ("配Nginx", "pei nginx", "pl", 400),
    ("用Redis", "yong redis", "pl", 400),
    ("连Redis", "lian redis", "pl", 380),
    ("查Redis", "cha redis", "pl", 380),
    ("用Linux", "yong linux", "pl", 430),
    ("装Linux", "zhuang linux", "pl", 400),
    ("连SSH", "lian ssh", "pl", 430),
    ("走SSH", "zou ssh", "pl", 380),
    ("开SSH", "kai ssh", "pl", 390),
    ("配SSH", "pei ssh", "pl", 390),
    ("用VSCode", "yong vscode", "pl", 440),
    ("开VSCode", "kai vscode", "pl", 410),
    ("装VSCode", "zhuang vscode", "pl", 390),
    ("做UI", "zuo ui", "pl", 440),
    ("画UI", "hua ui", "pl", 410),
    ("调UI", "tiao ui", "pl", 400),
    ("改UI", "gai ui", "pl", 400),
    ("做UX", "zuo ux", "pl", 390),
    ("接SDK", "jie sdk", "pl", 420),
    ("装SDK", "zhuang sdk", "pl", 390),
    ("用SDK", "yong sdk", "pl", 390),
    ("写Shell", "xie shell", "pl", 390),
    ("跑Script", "pao script", "pl", 370),
    ("拉Repo", "la repo", "pl", 380),
    ("提Issue", "ti issue", "pl", 420),
    ("看Issue", "kan issue", "pl", 390),
    ("写README", "xie readme", "pl", 380),
    ("改Config", "gai config", "pl", 390),
    ("跑Build", "pao build", "pl", 390),
    ("做Debug", "zuo debug", "pl", 390),
    ("用Cursor", "yong cursor", "pl", 410),
    ("写Markdown", "xie markdown", "pl", 390),
    ("用Regex", "yong regex", "pl", 370),
    ("跑CI", "pao ci", "pl", 390),
    ("过CI", "guo ci", "pl", 380),
    ("上K8s", "shang k ba s", "plpl", 390),
    ("部署K8s", "bu shu k ba s", "pplpl", 390),
    ("写C++", "xie c jia jia", "plpp", 420),
    ("学C++", "xue c jia jia", "plpp", 400),
    ("用Node", "yong node", "pl", 390),
    ("跑Node", "pao node", "pl", 380),
    ("装Node", "zhuang node", "pl", 370),
    ("给个Star", "gei ge star", "ppl", 390),
    ("点Star", "dian star", "pl", 380),
    ("拉代码", "la dai ma", "ppp", 0),  # 占位检测：下面会过滤纯中文，避免误写

    # --- AI / 大模型 / 算力 ---
    ("用AI", "yong ai", "pl", 480),
    ("问AI", "wen ai", "pl", 460),
    ("做AI", "zuo ai", "pl", 430),
    ("学AI", "xue ai", "pl", 420),
    ("靠AI", "kao ai", "pl", 390),
    ("AI助手", "ai zhu shou", "lpp", 440),
    ("AI工具", "ai gong ju", "lpp", 440),
    ("AI模型", "ai mo xing", "lpp", 440),
    ("AI绘图", "ai hui tu", "lpp", 420),
    ("AI写作", "ai xie zuo", "lpp", 410),
    ("AI生成", "ai sheng cheng", "lpp", 430),
    ("AI编程", "ai bian cheng", "lpp", 420),
    ("问ChatGPT", "wen chatgpt", "pl", 460),
    ("用ChatGPT", "yong chatgpt", "pl", 450),
    ("问GPT", "wen gpt", "pl", 450),
    ("用GPT", "yong gpt", "pl", 440),
    ("问Claude", "wen claude", "pl", 440),
    ("用Claude", "yong claude", "pl", 440),
    ("问Gemini", "wen gemini", "pl", 430),
    ("用Gemini", "yong gemini", "pl", 430),
    ("问DeepSeek", "wen deepseek", "pl", 450),
    ("用DeepSeek", "yong deepseek", "pl", 450),
    ("跑LLM", "pao llm", "pl", 410),
    ("调LLM", "diao llm", "pl", 390),
    ("用LLM", "yong llm", "pl", 400),
    ("本地LLM", "ben di llm", "ppl", 390),
    ("写Prompt", "xie prompt", "pl", 430),
    ("调Prompt", "tiao prompt", "pl", 410),
    ("改Prompt", "gai prompt", "pl", 400),
    ("吃GPU", "chi gpu", "pl", 390),
    ("占GPU", "zhan gpu", "pl", 390),
    ("换GPU", "huan gpu", "pl", 380),
    ("跑CUDA", "pao cuda", "pl", 380),
    ("占CPU", "zhan cpu", "pl", 400),
    ("吃CPU", "chi cpu", "pl", 390),
    ("装PyTorch", "zhuang pytorch", "pl", 390),
    ("跑Ollama", "pao ollama", "pl", 390),
    ("接MCP", "jie mcp", "pl", 390),

    # --- 办公 / 文档 / 职场沟通 ---
    ("发个PDF", "fa ge pdf", "ppl", 470),
    ("发PDF", "fa pdf", "pl", 450),
    ("转PDF", "zhuan pdf", "pl", 450),
    ("看PDF", "kan pdf", "pl", 430),
    ("导PDF", "dao pdf", "pl", 410),
    ("打印PDF", "da yin pdf", "ppl", 410),
    ("看PPT", "kan ppt", "pl", 470),
    ("做PPT", "zuo ppt", "pl", 470),
    ("改PPT", "gai ppt", "pl", 450),
    ("写PPT", "xie ppt", "pl", 440),
    ("放PPT", "fang ppt", "pl", 410),
    ("发PPT", "fa ppt", "pl", 430),
    ("做Excel", "zuo excel", "pl", 440),
    ("导Excel", "dao excel", "pl", 420),
    ("看Excel", "kan excel", "pl", 420),
    ("写Excel", "xie excel", "pl", 410),
    ("写Word", "xie word", "pl", 420),
    ("转Word", "zhuan word", "pl", 420),
    ("发Word", "fa word", "pl", 400),
    ("发Email", "fa email", "pl", 450),
    ("回Email", "hui email", "pl", 430),
    ("看Email", "kan email", "pl", 410),
    ("收Email", "shou email", "pl", 400),
    ("写Email", "xie email", "pl", 410),
    ("发Mail", "fa mail", "pl", 390),
    ("回Mail", "hui mail", "pl", 380),
    ("开Meeting", "kai meeting", "pl", 410),
    ("定Meeting", "ding meeting", "pl", 380),
    ("用Notion", "yong notion", "pl", 410),
    ("画Figma", "hua figma", "pl", 400),
    ("看Figma", "kan figma", "pl", 390),
    ("发Slack", "fa slack", "pl", 390),
    ("开Zoom", "kai zoom", "pl", 410),
    ("开Teams", "kai teams", "pl", 390),
    ("过Review", "guo review", "pl", 400),
    ("写Doc", "xie doc", "pl", 400),
    ("看Doc", "kan doc", "pl", 390),
    ("写Wiki", "xie wiki", "pl", 400),
    ("看Wiki", "kan wiki", "pl", 390),
    ("赶DDL", "gan ddl", "pl", 430),
    ("背KPI", "bei kpi", "pl", 410),
    ("定OKR", "ding okr", "pl", 410),
    ("看OKR", "kan okr", "pl", 380),
    ("做MVP", "zuo mvp", "pl", 390),
    ("看ROI", "kan roi", "pl", 390),
    ("做ToB", "zuo tob", "pl", 380),
    ("做ToC", "zuo toc", "pl", 380),
    ("搞SaaS", "gao saas", "pl", 370),

    # --- 网络 / 设备 / 系统 / 数码生活 ---
    ("连WiFi", "lian wifi", "pl", 480),
    ("开WiFi", "kai wifi", "pl", 450),
    ("关WiFi", "guan wifi", "pl", 430),
    ("断WiFi", "duan wifi", "pl", 410),
    ("搜WiFi", "sou wifi", "pl", 400),
    ("换WiFi", "huan wifi", "pl", 410),
    ("WiFi密码", "wifi mi ma", "lpp", 460),
    ("WiFi信号", "wifi xin hao", "lpp", 420),
    ("开VPN", "kai vpn", "pl", 470),
    ("连VPN", "lian vpn", "pl", 450),
    ("关VPN", "guan vpn", "pl", 430),
    ("挂VPN", "gua vpn", "pl", 430),
    ("换VPN", "huan vpn", "pl", 400),
    ("买iPhone", "mai iphone", "pl", 460),
    ("换iPhone", "huan iphone", "pl", 440),
    ("用iPhone", "yong iphone", "pl", 440),
    ("买iPad", "mai ipad", "pl", 440),
    ("用iPad", "yong ipad", "pl", 430),
    ("用Mac", "yong mac", "pl", 460),
    ("买Mac", "mai mac", "pl", 440),
    ("换Mac", "huan mac", "pl", 420),
    ("用MacBook", "yong macbook", "pl", 430),
    ("买MacBook", "mai macbook", "pl", 420),
    ("戴AirPods", "dai airpods", "pl", 410),
    ("买AirPods", "mai airpods", "pl", 400),
    ("升iOS", "sheng ios", "pl", 410),
    ("用iOS", "yong ios", "pl", 420),
    ("升macOS", "sheng macos", "pl", 400),
    ("用macOS", "yong macos", "pl", 410),
    ("用Android", "yong android", "pl", 420),
    ("换Android", "huan android", "pl", 390),
    ("装Windows", "zhuang windows", "pl", 420),
    ("用Windows", "yong windows", "pl", 420),
    ("开Chrome", "kai chrome", "pl", 410),
    ("用Chrome", "yong chrome", "pl", 420),
    ("用Safari", "yong safari", "pl", 400),
    ("刷B站", "shua b zhan", "plp", 470),
    ("看B站", "kan b zhan", "plp", 450),
    ("上B站", "shang b zhan", "plp", 440),
    ("逛B站", "guang b zhan", "plp", 400),
    ("刷LeetCode", "shua leetcode", "pl", 450),
    ("写LeetCode", "xie leetcode", "pl", 400),
    ("加WeChat", "jia wechat", "pl", 410),
    ("发WeChat", "fa wechat", "pl", 390),
    ("登QQ", "deng qq", "pl", 420),
    ("上QQ", "shang qq", "pl", 430),
    ("聊QQ", "liao qq", "pl", 410),
    ("拉QQ群", "la qq qun", "plp", 400),
    ("刷YouTube", "shua youtube", "pl", 430),
    ("看YouTube", "kan youtube", "pl", 430),
    ("上YouTube", "shang youtube", "pl", 410),
    ("玩Steam", "wan steam", "pl", 420),
    ("买Switch", "mai switch", "pl", 420),
    ("玩Switch", "wan switch", "pl", 420),
    ("买PS5", "mai ps wu", "plp", 420),
    ("玩PS5", "wan ps wu", "plp", 420),
    ("换TypeC", "huan typec", "pl", 400),
    ("插USB", "cha usb", "pl", 410),
    ("连HDMI", "lian hdmi", "pl", 390),
    ("买SSD", "mai ssd", "pl", 400),
    ("加RAM", "jia ram", "pl", 380),
    ("买RTX", "mai rtx", "pl", 380),
    ("4K视频", "si k shi pin", "plpp", 420),
    ("4K屏", "si k ping", "plp", 400),
    ("8K视频", "ba k shi pin", "plpp", 370),
    ("5G手机", "wu g shou ji", "plpp", 430),
    ("5G信号", "wu g xin hao", "plpp", 420),
    ("4G信号", "si g xin hao", "plpp", 390),
    ("H5页面", "h wu ye mian", "lppp", 410),
    ("MP4格式", "mp si ge shi", "lppp", 400),
    ("MP3音乐", "mp san yin yue", "lppp", 390),
    ("发URL", "fa url", "pl", 400),
    ("复制URL", "fu zhi url", "ppl", 400),
    ("发Link", "fa link", "pl", 400),
    ("给Link", "gei link", "pl", 380),
    ("扫QR码", "sao qr ma", "plp", 390),
    ("收OTP", "shou otp", "pl", 380),
    ("清Cookie", "qing cookie", "pl", 400),
    ("改DNS", "gai dns", "pl", 400),
    ("配DNS", "pei dns", "pl", 380),

    # --- 高频口语混搭与字母数字拼音直出 ---
    ("太Cool了", "tai cool le", "plp", 390),
    ("很Nice", "hen nice", "pl", 420),
    ("真Nice", "zhen nice", "pl", 400),
    ("太Nice了", "tai nice le", "plp", 410),
    ("加个Buff", "jia ge buff", "ppl", 390),
    ("叠Buff", "die buff", "pl", 400),
    ("上Buff", "shang buff", "pl", 390),
    ("太EMO了", "tai emo le", "plp", 410),
    ("别EMO", "bie emo", "pl", 400),
    ("发个Emoji", "fa ge emoji", "ppl", 400),
    ("刷App", "shua app", "pl", 400),
    ("下App", "xia app", "pl", 420),
    ("装App", "zhuang app", "pl", 420),
    ("删App", "shan app", "pl", 400),
    ("开VIP", "kai vip", "pl", 430),
    ("充VIP", "chong vip", "pl", 420),
    ("买VIP", "mai vip", "pl", 410),
    ("当UP主", "dang up zhu", "plp", 400),
    ("做UP主", "zuo up zhu", "plp", 400),
    ("打PK", "da pk", "pl", 410),
    ("去KTV", "qu ktv", "pl", 430),
    ("看NBA", "kan nba", "pl", 430),
    ("看F1", "kan f yi", "plp", 390),
    ("看UFC", "kan ufc", "pl", 380),
    ("听BGM", "ting bgm", "pl", 400),
    ("换BGM", "huan bgm", "pl", 390),
    ("配BGM", "pei bgm", "pl", 400),
    ("看Vlog", "kan vlog", "pl", 410),
    ("拍Vlog", "pai vlog", "pl", 420),
    ("剪Vlog", "jian vlog", "pl", 400),
    ("买SUV", "mai suv", "pl", 400),
    ("开SUV", "kai suv", "pl", 390),
    ("查BMI", "cha bmi", "pl", 390),
    ("测IQ", "ce iq", "pl", 380),
    ("高EQ", "gao eq", "pl", 390),
    ("做SPA", "zuo spa", "pl", 400),
    ("去DIY", "qu diy", "pl", 390),
    ("自己DIY", "zi ji diy", "ppl", 400),
    # 字母+数字/符号科技词的中文拼音直出（26键/双拼/九键无须切数字即可直出）
    ("C++", "c jia jia", "lpp", 440),
    ("5G", "wu g", "pl", 440),
    ("4G", "si g", "pl", 400),
    ("H5", "h wu", "lp", 400),
    ("A4", "a si", "lp", 390),
    ("MP4", "mp si", "lp", 410),
    ("MP3", "mp san", "lp", 390),
    ("PS5", "ps wu", "lp", 410),
    ("M4", "m si", "lp", 380),
    ("K8s", "k ba s", "lpl", 410),
    ("GPT4", "gpt si", "lp", 420),
    ("GPT4o", "gpt si o", "lpl", 430),
    ("UTF8", "utf ba", "lp", 400),
    ("B2B", "b er b", "lpl", 390),
    ("B2C", "b er c", "lpl", 380),
    ("4K", "si k", "pl", 410),
    ("3D", "san d", "pl", 420),
    ("2D", "er d", "pl", 390),
]
# 过滤掉任何纯中文误入项（只保留含 ASCII 字母的混词）
CURATED_CN_EN = [row for row in CURATED_CN_EN if any(ch.isascii() and ch.isalpha() for ch in row[0])]


def fetch(name: str, source: Path | None) -> Path:
    """取一张 rime-ice 数据文件：有本地副本就读本地，否则下载到 /tmp。"""
    if source is not None:
        return source / "en_dicts" / name
    cached = CACHE_DIR / "en_dicts" / name
    if not cached.exists():
        cached.parent.mkdir(parents=True, exist_ok=True)
        url = SOURCE_TEMPLATE.format(name=name)
        print(f"下载 {url}")
        urllib.request.urlretrieve(url, cached)
    return cached


def read_en_dict(path: Path) -> list[str]:
    """读英文词库正文的词面（第一列）。"""
    words: list[str] = []
    in_body = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            word = line.split("\t")[0].strip()
            if word:
                words.append(word)
    return words


def read_existing_en(path: Path) -> list[str]:
    """读现有 mixed/en.txt 的词面（离线重算权重与合并精选表时使用）。"""
    words: list[str] = []
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            word = line.split("\t")[0].strip()
            if word:
                words.append(word)
    return words


def read_cn_en(path: Path) -> list[tuple[str, str]]:
    """读 rime-ice 中英混输词表的 词、编码 两列。"""
    rows: list[tuple[str, str]] = []
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            word, code = fields[0].strip(), fields[1].strip()
            if word and code:
                rows.append((word, code))
    return rows


def read_existing_cn_en(path: Path) -> list[tuple[str, str, str, int]]:
    """读现有 mixed/cn_en.txt（兼容 3 列或 4 列格式）。"""
    rows: list[tuple[str, str, str, int]] = []
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 3:
                continue
            word, blocks, kinds = fields[0].strip(), fields[1].strip(), fields[2].strip()
            weight = DEFAULT_CN_EN_WEIGHT
            if len(fields) >= 4:
                try:
                    weight = int(fields[3].strip())
                except ValueError:
                    weight = DEFAULT_CN_EN_WEIGHT
            if word and blocks and kinds:
                rows.append((word, blocks, kinds, weight))
    return rows


def read_freqs(path: Path) -> dict[str, int]:
    """读英文词频表：`词<TAB>词频`。"""
    freqs: dict[str, int] = {}
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) != 2:
                continue
            try:
                freqs[fields[0]] = int(fields[1])
            except ValueError:
                continue
    return freqs


def read_char_readings(path: Path) -> tuple[dict[str, list[str]], set[str]]:
    """读单字读音表：字 → 音节列表（长的排前面），以及全部合法全拼音节集合。"""
    readings: dict[str, list[str]] = {}
    all_syllables: set[str] = set()
    in_body = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            word, code = fields[0].strip(), fields[1].strip()
            syllables = [part for part in code.lower().split() if part]
            if not syllables or any(ch not in "abcdefghijklmnopqrstuvwxyz" for ch in "".join(syllables)):
                continue
            all_syllables.update(syllables)
            if len(word) != 1:
                continue
            readings.setdefault(word, []).extend(syllables)
    for syllables in readings.values():
        syllables.sort(key=len, reverse=True)
    return readings, all_syllables


def english_code(word: str) -> str:
    """纯字母英文编码：转小写后只留 a-z。"""
    return "".join(ch for ch in word.lower() if "a" <= ch <= "z")


def token_code(word: str) -> str:
    """科技词与英文词统一去重键：保留小写 a-z、0-9 及 +/#（忽略撇号与点）。"""
    return "".join(ch for ch in word.lower() if ("a" <= ch <= "z") or ("0" <= ch <= "9") or ch in "+#")


def is_hanzi(char: str) -> bool:
    return (
        "㐀" <= char <= "䶿"
        or "一" <= char <= "鿿"
        or "豈" <= char <= "﫿"
        or "\U00020000" <= char <= "\U0002ffff"
    )


def split_blocks(word: str) -> list[tuple[str, str]]:
    """词面切成块：汉字、单个数字、连续的拉丁字母段，其余符号丢掉。"""
    blocks: list[tuple[str, str]] = []
    index = 0
    while index < len(word):
        char = word[index]
        if char.isascii() and char.isdigit():
            blocks.append(("d", char))
            index += 1
        elif char.isascii() and char.isalpha():
            end = index
            while end < len(word) and word[end].isascii() and word[end].isalpha():
                end += 1
            blocks.append(("l", word[index:end].lower()))
            index = end
        elif is_hanzi(char):
            blocks.append(("h", char))
            index += 1
        else:
            index += 1
    return blocks


def align(
    blocks: list[tuple[str, str]], code: str, readings: dict[str, list[str]]
) -> list[str] | None:
    """把编码按块切分对齐到词面；对不齐返回 None。"""
    options: list[list[str]] = []
    for kind, text in blocks:
        if kind == "l":
            options.append([text])
        elif kind == "d":
            options.append(list(DIGIT_READINGS))
        else:
            options.append(readings.get(text, []))
    failed: set[tuple[int, int]] = set()

    def walk(pos: int, index: int, picked: list[str]) -> list[str] | None:
        if pos == len(blocks):
            return picked if index == len(code) else None
        key = (pos, index)
        if key in failed:
            return None
        for option in options[pos]:
            if option and code.startswith(option, index):
                found = walk(pos + 1, index + len(option), picked + [option])
                if found is not None:
                    return found
        failed.add(key)
        return None

    return walk(0, 0, [])


def build_english(
    source: Path | None,
    freqs: dict[str, int],
    from_existing: Path | None = None,
) -> tuple[list[tuple[str, int]], dict[str, int]]:
    """生成英文词、权重与过滤统计（融合字幕词频与现代科技/高频精选表）。"""
    top = max(freqs.values()) if freqs else 0
    log_top = math.log(top + 1) if top > 1 else 0.0
    dropped = {
        "含数字": 0,
        "词面含符号": 0,
        "编码短于两位": 0,
        "两字母非缩写": 0,
        "撞码让位": 0,
        "大小写重复": 0,
    }
    tech_by_code: dict[str, tuple[str, int]] = {}
    for word, weight in CURATED_TECH_TOKENS:
        if not TECH_TOKEN_FORM.fullmatch(word):
            raise ValueError(f"非法科技词条：{word}")
        tcode = token_code(word)
        if len(tcode) < 2:
            raise ValueError(f"科技词编码过短：{word} -> {tcode}")
        tech_by_code[tcode] = (word, weight)

    seen: set[str] = set()
    candidates: list[tuple[str, int, str]] = []
    surface: list[str] = []
    if from_existing is not None:
        surface = read_existing_en(from_existing)
    else:
        for name in EN_TABLES:
            surface += read_en_dict(fetch(name, source))

    for raw in surface:
        word = raw.strip()
        if not word or word in seen:
            continue
        tcode = token_code(word)
        if tcode in tech_by_code:
            # 精选科技词在后面统一注入（保持幂等）
            seen.add(word)
            continue
        if any(ch.isascii() and ch.isdigit() for ch in word):
            dropped["含数字"] += 1
            continue
        if not WORD_FORM.fullmatch(word):
            dropped["词面含符号"] += 1
            continue
        code = english_code(word)
        if len(code) < 2:
            dropped["编码短于两位"] += 1
            continue
        if len(code) == 2 and code not in TWO_LETTER_WHITELIST and not any(
            ch.isupper() for ch in word
        ):
            dropped["两字母非缩写"] += 1
            continue
        freq = freqs.get(code, 0)
        weight = 1 if freq <= 0 or log_top <= 0 else max(
            1, round(MAX_WEIGHT * math.log(freq + 1) / log_top)
        )
        seen.add(word)
        candidates.append((word, weight, code))

    # 撇号词抹掉撇号后与真词同码时让位给真词（he'll → hell、we're → were）
    plain = {code for word, _, code in candidates if "'" not in word and "’" not in word}
    # 同一编码的大小写两种写法只留一条，优先全小写（Sir/sir、May/may 不重复占候选位）
    by_code: dict[str, tuple[str, int]] = {}
    for word, weight, code in candidates:
        if code in plain and ("'" in word or "’" in word):
            dropped["撞码让位"] += 1
            continue
        kept = by_code.get(code)
        if kept is None:
            by_code[code] = (word, weight)
            continue
        dropped["大小写重复"] += 1
        if word.islower() and not kept[0].islower():
            by_code[code] = (word, weight)

    # 叠加现代科技 / AI / 开发 / 品牌 / 高频词精选分层权重与规范大小写
    for code, (canonical, curated_weight) in CURATED_ENGLISH_TIER.items():
        if not WORD_FORM.fullmatch(canonical):
            raise ValueError(f"非法精选英文词：{canonical}")
        if english_code(canonical) != code:
            raise ValueError(f"精选词编码不匹配：{canonical} != {code}")
        existing = by_code.get(code)
        base_weight = existing[1] if existing is not None else 1
        by_code[code] = (canonical, max(base_weight, curated_weight))

    # 注入安全的字母数字 / 带点 / 符号科技词
    for tcode, (word, curated_weight) in tech_by_code.items():
        existing = by_code.get(tcode)
        base_weight = existing[1] if existing is not None else 1
        by_code[tcode] = (word, max(base_weight, curated_weight))

    rows: list[tuple[str, int]] = list(by_code.values())
    rows.sort(key=lambda row: (-row[1], row[0]))
    return rows, dropped


def validate_cn_en_row(
    word: str, blocks_str: str, kinds: str, weight: int, all_syllables: set[str]
) -> None:
    """校验混词块序列与块类型，确保每段拼音都可在全拼/双拼/九键下编码。"""
    parts = [p for p in blocks_str.split(" ") if p]
    if not parts or len(parts) != len(kinds):
        raise ValueError(f"混词块与类型长度不匹配：{word} -> {blocks_str} ({kinds})")
    if weight <= 0:
        raise ValueError(f"混词权重非法：{word} -> {weight}")
    for part, kind in zip(parts, kinds):
        if kind == "p":
            if part not in all_syllables:
                raise ValueError(f"混词包含未知拼音音节：{word} -> {part}")
        elif kind == "l":
            if not part.isascii() or not part.isalpha() or part != part.lower():
                raise ValueError(f"混词拉丁段必须为小写纯字母：{word} -> {part}")
        else:
            raise ValueError(f"混词未知块类型：{word} -> {kind}")


def build_cn_en(
    source: Path | None,
    readings: dict[str, list[str]],
    all_syllables: set[str],
    from_existing: Path | None = None,
) -> tuple[list[tuple[str, str, str, int]], list[str]]:
    """生成混词的块、块类型与权重，并返回对不齐被跳过的词。"""
    by_word: dict[str, tuple[str, str, int]] = {}
    skipped: list[str] = []

    if from_existing is not None:
        for word, blocks_str, kinds, _ in read_existing_cn_en(from_existing):
            weight = UPSTREAM_CN_EN_BOOSTS.get(word, DEFAULT_CN_EN_WEIGHT)
            by_word[word] = (blocks_str, kinds, weight)
    else:
        for word, code in read_cn_en(fetch(CN_EN_TABLE, source)):
            if code != code.lower():
                continue
            if word in by_word:
                continue
            blocks = split_blocks(word)
            if not blocks:
                skipped.append(word)
                continue
            syllables = align(blocks, code, readings)
            if syllables is None:
                skipped.append(word)
                continue
            kinds = "".join("l" if kind == "l" else "p" for kind, _ in blocks)
            weight = UPSTREAM_CN_EN_BOOSTS.get(word, DEFAULT_CN_EN_WEIGHT)
            by_word[word] = (" ".join(syllables), kinds, weight)

    # 合并精选日常高频中英混输短语并校验每条读音
    for word, blocks_str, kinds, weight in CURATED_CN_EN:
        validate_cn_en_row(word, blocks_str, kinds, weight, all_syllables)
        prev = by_word.get(word)
        final_weight = max(prev[2], weight) if prev is not None else weight
        by_word[word] = (blocks_str, kinds, final_weight)

    rows = [(word, blocks, kinds, weight) for word, (blocks, kinds, weight) in by_word.items()]
    rows.sort(key=lambda row: row[0])
    return rows, skipped


def write_outputs(
    en_path: Path,
    cn_en_path: Path,
    english: list[tuple[str, int]],
    mixed: list[tuple[str, str, str, int]],
) -> None:
    en_path.parent.mkdir(parents=True, exist_ok=True)
    with en_path.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(EN_HEADER)
        for word, weight in english:
            handle.write(f"{word}\t{weight}\n")
    cn_en_path.parent.mkdir(parents=True, exist_ok=True)
    with cn_en_path.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(CN_EN_HEADER)
        for word, blocks, kinds, weight in mixed:
            handle.write(f"{word}\t{blocks}\t{kinds}\t{weight}\n")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--source", type=Path, help="本地 rime-ice 仓库目录"
    )
    parser.add_argument(
        "--from-existing",
        action="store_true",
        help="以当前仓库 mixed/{en,cn_en}.txt 为基础离线重建并应用现代词权重与混词扩展",
    )
    parser.add_argument(
        "--fetch",
        action="store_true",
        help="强制从上游 rime-ice 下载原始词表（缺省在无 --source 时自动离线复用仓库现有词表）",
    )
    parser.add_argument("--en-output", type=Path, default=EN_OUTPUT)
    parser.add_argument("--cn-en-output", type=Path, default=CN_EN_OUTPUT)
    parser.add_argument(
        "--no-sync-desktop",
        action="store_true",
        help="不自动同步写入 linux/src/rime/mixed/",
    )
    args = parser.parse_args()

    use_existing = (
        args.from_existing
        or (
            args.source is None
            and not args.fetch
            and EN_OUTPUT.is_file()
            and CN_EN_OUTPUT.is_file()
        )
    )

    freqs = read_freqs(FREQ_FILE)
    print(f"英文词频 {len(freqs)} 条")
    english, dropped = build_english(
        args.source, freqs, from_existing=EN_OUTPUT if use_existing else None
    )
    detail = "，".join(f"{reason} {count} 条" for reason, count in dropped.items())
    print(f"英文 {len(english)} 条（丢弃：{detail}）")

    readings, all_syllables = read_char_readings(PINYIN_DICT)
    print(f"单字读音 {len(readings)} 个，音节 {len(all_syllables)} 个")
    mixed, skipped = build_cn_en(
        args.source,
        readings,
        all_syllables,
        from_existing=CN_EN_OUTPUT if use_existing else None,
    )
    print(f"混词 {len(mixed)} 条（对不齐跳过 {len(skipped)} 条）")
    for word in skipped[:20]:
        print(f"  跳过：{word}")
    if len(skipped) > 20:
        print(f"  ……其余 {len(skipped) - 20} 条略")

    write_outputs(args.en_output, args.cn_en_output, english, mixed)
    print(
        f"写出 {len(english)} 行 / {args.en_output.stat().st_size} 字节：{args.en_output}"
    )
    print(
        f"写出 {len(mixed)} 行 / {args.cn_en_output.stat().st_size} 字节：{args.cn_en_output}"
    )

    sync_desktop = (
        not args.no_sync_desktop
        and args.en_output.resolve() == EN_OUTPUT.resolve()
        and args.cn_en_output.resolve() == CN_EN_OUTPUT.resolve()
    )
    if sync_desktop:
        write_outputs(DESKTOP_MIXED_DIR / "en.txt", DESKTOP_MIXED_DIR / "cn_en.txt", english, mixed)
        print(f"已同步桌面端：{DESKTOP_MIXED_DIR}")

    # 抽查关键英文、科技词与中英混词
    by_word = {word: weight for word, weight in english}
    missing: list[str] = []
    for word in (
        "iPhone", "Google", "hello", "API", "AI", "ChatGPT", "Claude", "Gemini",
        "GitHub", "TypeScript", "JavaScript", "Python", "Docker", "Kubernetes",
        "VSCode", "iOS", "macOS", "k8s", "MP4", "5G", "GPT4o", "C++", "Node.js", "RTX",
    ):
        weight = by_word.get(word)
        print(f"抽查英文 {word}：权重 {weight} 编码 {token_code(word)}")
        if weight is None or weight < 550:
            missing.append(f"{word}(weight={weight})")
    mixed_by_word = {word: (blocks, kinds, weight) for word, blocks, kinds, weight in mixed}
    for word in (
        "哆啦A梦", "卡拉OK", "B站", "T恤", "打开GitHub", "发个PDF", "连WiFi",
        "看PPT", "写Python", "提PR", "修bug", "用AI", "开VPN", "跑Docker",
        "看log", "刷LeetCode", "写SQL", "调API", "清Cache", "C++",
    ):
        row = mixed_by_word.get(word)
        print(f"抽查混词 {word}：{row}")
        if row is None:
            missing.append(word)
    if missing:
        raise SystemExit(f"缺少或权重异常的词条：{'、'.join(missing)}")


if __name__ == "__main__":
    main()
