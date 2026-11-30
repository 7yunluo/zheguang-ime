#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把 fcitx5 全局的 Shift 单击切换清掉，Shift 单击留给晢珖切中英。

fcitx5 的 AltTriggerKeys 默认是 Shift_L，单击 Shift 会被它先一步吃掉，
插件的 keyEvent 根本收不到这个键。脚本只动 AltTriggerKeys 里的 Shift_L /
Shift_R，别的触发键保留；改之前先备份成 config.bak-alt-trigger。

    python3 relax_alt_trigger.py [配置路径]
"""

import pathlib
import shutil
import sys

DROPPED = {"Shift_L", "Shift_R"}
SECTION = "[Hotkey/AltTriggerKeys]"
HOTKEY = "[Hotkey]"


def is_dropped(value: str) -> bool:
    return value.strip() in DROPPED


def rewrite(text: str) -> str:
    lines = text.splitlines()
    out: list[str] = []
    hotkey_at = -1          # [Hotkey] 段头在 out 里的位置
    in_hotkey = False
    in_alt = False
    alt_items: list[str] = []   # [Hotkey/AltTriggerKeys] 段里留下的键
    seen_alt = False        # 配置里有没有明写过 AltTriggerKeys
    changed = False

    for line in lines:
        stripped = line.strip()
        if stripped.startswith("[") and stripped.endswith("]"):
            in_alt = stripped == SECTION
            in_hotkey = stripped == HOTKEY
            if in_alt:
                seen_alt = True
                changed = True      # 这个段整段由脚本接管
                continue
            out.append(line)
            if in_hotkey:
                hotkey_at = len(out) - 1
            continue
        if in_alt:
            if not stripped:
                continue
            if is_dropped(stripped.split("=", 1)[-1]):
                changed = True
                continue
            alt_items.append(stripped)
            continue
        if in_hotkey and stripped.split("=", 1)[0] == "AltTriggerKeys":
            seen_alt = True
            changed = True
            continue        # 段内联写法，稍后统一补一条空的
        out.append(line)

    # 完全没写过时 fcitx5 用的是默认值（Shift_L），同样要补一条空的
    if not seen_alt:
        changed = True
    if not changed:
        return text

    # AltTriggerKeys 段里还留着别的键就原样写回去，空了就不写这一段
    if alt_items:
        out.append("")
        out.append(SECTION)
        out.extend(alt_items)
    # [Hotkey] 段里补一条空的 AltTriggerKeys，后面的 fcitx5 读到的就是「没有」
    if hotkey_at >= 0:
        insert_at = len(out)
        for index in range(hotkey_at + 1, len(out)):
            if out[index].strip().startswith("["):
                insert_at = index
                break
        if insert_at > 0 and out[insert_at - 1].strip():
            out.insert(insert_at, "")
            insert_at += 1
        out.insert(insert_at, "AltTriggerKeys=")
    else:
        out.append("")
        out.append(HOTKEY)
        out.append("AltTriggerKeys=")

    return "\n".join(out) + "\n"


def main() -> int:
    if len(sys.argv) > 1:
        path = pathlib.Path(sys.argv[1]).expanduser()
    else:
        path = pathlib.Path.home() / ".config" / "fcitx5" / "config"
    if not path.exists():
        print("    没有 fcitx5 配置文件，跳过")
        return 0
    text = path.read_text(encoding="utf-8")
    updated = rewrite(text)
    if updated == text:
        print("    Shift 单击已经不在切换键里，没动")
        return 0
    backup = path.with_name(path.name + ".bak-alt-trigger")
    if not backup.exists():
        shutil.copy2(path, backup)
    path.write_text(updated, encoding="utf-8")
    print(f"    已清掉 Shift 单击切换（备份 {backup}），重启 fcitx5 后生效")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
