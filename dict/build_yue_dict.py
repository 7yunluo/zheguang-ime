#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把 rime-cantonese 的五份词库表合并成一份随包粤拼词库。

上游把粵拼词條拆得很细：单字、词组、短语、含数字英文的杂项、街道地名各一张表。
晢珖只用一张运行词库，所以这里按 chars → words → phrase → lettered → maps 的顺序拼起来，
每行「词<TAB>粤拼码<TAB>可选权重」原样保留（权重不重算、词条不过滤），只丢掉各表的
yaml front matter 与注释行。

产物（默认落在 `engine-rime/src/main/assets/rime-yue/`）：

- `zheguang_jyutping.dict.yaml` —— 合并后的词库
- `essay-cantonese.txt` —— 上游语料，给没有权重列的词条排先后
- `LICENSE-CC-BY` / `LICENSE-ODbL` —— 上游两份许可原文
- `NOTICE.md` —— 来源、取用文件清单与合并口径

用法：
    python3 dict/build_yue_dict.py
    python3 dict/build_yue_dict.py --source-dir /tmp/rime-cantonese
"""

from __future__ import annotations

import argparse
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSET_DIR = ROOT / "engine-rime/src/main/assets/rime-yue"
UPSTREAM_REPO = "https://github.com/rime/rime-cantonese"

# 上游只给 movable 的 latest 标签，这里钉 commit 保证可复跑
PINNED_COMMIT = "259f0e48bba840c3a2e0d117539e96937f3d89bc"

# 词库数据版本，取自上游 chars / words 两张表的 version 字段
DATA_VERSION = "2026.08.10"

RAW_URL = "https://raw.githubusercontent.com/rime/rime-cantonese/{ref}/{name}"

# 合并顺序：单字 → 词组 → 短语 → 杂项 → 地名
SOURCES = (
    ("jyut6ping3.chars.dict.yaml", "单字表"),
    ("jyut6ping3.words.dict.yaml", "词组表"),
    ("jyut6ping3.phrase.dict.yaml", "短语表"),
    ("jyut6ping3.lettered.dict.yaml", "含数字与英文的杂项表"),
    ("jyut6ping3.maps.dict.yaml", "街道地名表，OpenStreetMap 派生，ODbL"),
)

CORPUS = "essay-cantonese.txt"

LICENSES = (
    ("LICENSE-CC-BY", "CC-BY-4.0", "词条数据"),
    ("LICENSE-ODbL", "ODbL-1.0", "maps 表与其中的 OpenStreetMap 数据"),
)

MERGED_NAME = "zheguang_jyutping"


def fetch(name: str, ref: str, source_dir: Path | None) -> str:
    """读一份上游文件：本地目录优先，否则按钉住的 commit 下载。"""
    if source_dir is not None:
        path = source_dir / name
        if not path.is_file():
            raise SystemExit(f"本地目录里没有 {name}：{path}")
        return path.read_text(encoding="utf-8")

    url = RAW_URL.format(ref=ref, name=name)
    try:
        with urllib.request.urlopen(url, timeout=120) as response:
            return response.read().decode("utf-8")
    except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError) as error:
        raise SystemExit(
            f"下载失败：{url}\n{error}\n"
            "可以用 --source-dir 指向本地 clone 的 rime-cantonese 目录，"
            "或确认这台机器能访问 raw.githubusercontent.com。"
        ) from error


def entries_of(text: str) -> list[str]:
    """取一份 dict.yaml 的词条行：跳过 front matter、注释行与空行。"""
    rows: list[str] = []
    in_body = False
    for line in text.splitlines():
        if not in_body:
            if line.strip() == "...":
                in_body = True
            continue
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        rows.append(line.rstrip())
    return rows


def render(blocks: list[tuple[str, str, list[str]]]) -> str:
    """拼出合并后的整份词库文本。"""
    header = [
        "# 晢珖粤拼词库：由 rime-cantonese 的五份子表合并而成，不重算权重、不过滤词条",
        f"# 上游：{UPSTREAM_REPO}（commit {PINNED_COMMIT}）",
        "# 许可：词条 CC-BY-4.0；maps 表 ODbL-1.0，见同目录 NOTICE.md 与两份 LICENSE",
        "# 生成脚本：dict/build_yue_dict.py",
        "",
        "---",
        f"name: {MERGED_NAME}",
        f'version: "{DATA_VERSION}"',
        "sort: by_weight",
        "use_preset_vocabulary: true",
        # 上游五张表大多没有权重列，缺了这份语料全部词条权重归零、候选顺序会乱
        "vocabulary: essay-cantonese",
        "...",
        "",
    ]
    body: list[str] = []
    for index, (name, label, rows) in enumerate(blocks):
        if index:
            body.append("")
        body.append(f"# ===== {name}（{label}）=====")
        body.extend(rows)
    return "\n".join(header + body) + "\n"


def notice(blocks: list[tuple[str, str, list[str]]], merged: Path) -> str:
    """写 NOTICE.md：来源、许可、取用文件清单与合并口径。"""
    lines = [
        "# 粤拼词库来源与许可",
        "",
        f"本目录的 `{merged.name}` 由 [rime-cantonese]({UPSTREAM_REPO}) 的五份词库表合并而成。",
        "",
        f"- 上游仓库：{UPSTREAM_REPO}",
        f"- 取用 commit：`{PINNED_COMMIT}`（上游tag `latest`，数据版本 `{DATA_VERSION}`）",
        "- 许可：词条数据 CC-BY-4.0（`LICENSE-CC-BY`）；"
        "`jyut6ping3.maps` 部分含 OpenStreetMap 派生数据，ODbL-1.0（`LICENSE-ODbL`）",
        "",
        "## 取用的文件",
        "",
        "| 文件 | 内容 | 词条行数 |",
        "|---|---|---|",
    ]
    for name, label, rows in blocks:
        lines.append(f"| `{name}` | {label} | {len(rows)} |")
    lines.extend(
        [
            "",
            "## 合并口径",
            "",
            f"- 顺序：{' → '.join(name for name, _, _ in blocks)}",
            "- 每行 `词<TAB>粤拼码<TAB>可选权重` 原样保留，权重不重算、词条不过滤也不去重。",
            "- 各表的 yaml front matter 与注释行不进产物，段与段之间加一行注释标出来源文件。",
            "- `vocabulary: essay-cantonese` 是必须的：上游五张表大多没有权重列，"
            "缺了这份语料所有词条权重归零，候选顺序会乱。",
            "- 音节表只取 chars / words 两段的码列：lettered 里是英文借词的粤化转写（`feel` / `iks` / `plen`），"
            "不是粤拼音节。",
            "",
            "## 重新生成",
            "",
            "```bash",
            "python3 dict/build_yue_dict.py                  # 按钉住的 commit 下载",
            "python3 dict/build_yue_dict.py --source-dir /path/to/rime-cantonese",
            "```",
            "",
            "音节表 `core/src/main/resources/yue_syllables.txt` 由 `dict/build_yue_syllables.py` "
            f"从本目录的 `{merged.name}` 的码列抽取。",
            "",
        ]
    )
    return "\n".join(lines)


def shown(path: Path) -> str:
    """相对仓库根打印路径，仓库外就去掉仓库前缀。"""
    try:
        return str(path.relative_to(ROOT))
    except ValueError:
        return str(path)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--source-dir",
        type=Path,
        default=None,
        help="本地 rime-cantonese 目录，给了就不下载",
    )
    parser.add_argument(
        "--ref",
        default=PINNED_COMMIT,
        help="下载用的 tag 或 commit，默认用钉住的 commit",
    )
    parser.add_argument("--out-dir", type=Path, default=ASSET_DIR, help="产物目录")
    args = parser.parse_args()

    source_dir: Path | None = args.source_dir
    if source_dir is not None and not source_dir.is_dir():
        raise SystemExit(f"--source-dir 不是目录：{source_dir}")

    blocks: list[tuple[str, str, list[str]]] = []
    for name, label in SOURCES:
        rows = entries_of(fetch(name, args.ref, source_dir))
        if not rows:
            raise SystemExit(f"{name} 里一条词条都没读到，检查文件是否完整")
        blocks.append((name, label, rows))
        print(f"{name:<32} {len(rows):>8} 条")

    args.out_dir.mkdir(parents=True, exist_ok=True)
    merged = args.out_dir / f"{MERGED_NAME}.dict.yaml"
    merged.write_text(render(blocks), encoding="utf-8")

    for name, _, _ in LICENSES:
        text = fetch(name, args.ref, source_dir)
        (args.out_dir / name).write_text(text, encoding="utf-8")

    # 语料按原样落盘，rime 部署时拿它给没写权重的词条排先后
    corpus = fetch(CORPUS, args.ref, source_dir)
    (args.out_dir / CORPUS).write_text(corpus, encoding="utf-8")

    (args.out_dir / "NOTICE.md").write_text(notice(blocks, merged), encoding="utf-8")

    total = sum(len(rows) for _, _, rows in blocks)
    size = merged.stat().st_size
    lines = len(merged.read_text(encoding="utf-8").splitlines())
    print(f"\n{shown(merged)}: {total} 条 / {lines} 行 / {size / 1024 / 1024:.1f} MB")
    print(f"许可文件与 NOTICE.md 在 {shown(args.out_dir)}")


if __name__ == "__main__":
    main()
