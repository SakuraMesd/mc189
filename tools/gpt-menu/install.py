#!/usr/bin/env python3
"""Подключить плагин «Меню Honoka» к Codex: python install.py (убрать — python install.py remove).

Кладёт honoka_menu.py в ~/.honoka-menu и дописывает раздел [mcp_servers.honoka_menu] в ~/.codex/config.toml. Остальные
настройки не трогает; прежний config.toml сохраняет рядом как config.toml.honoka-bak.
"""
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
HOME = os.path.join(os.path.expanduser("~"), ".honoka-menu")
CODEX = os.environ.get("CODEX_HOME") or os.path.join(os.path.expanduser("~"), ".codex")
CONF = os.path.join(CODEX, "config.toml")
# раздел целиком: от заголовка до следующего чужого раздела
OURS = re.compile(r"(?ms)^\[mcp_servers\.honoka_menu(?:\.[^\]]*)?\].*?(?=^\[|\Z)")


def main():
    off = sys.argv[1:] == ["remove"]
    if not os.path.isdir(CODEX):
        sys.exit("Codex на этом компьютере не найден: нет папки " + CODEX)
    s = ""
    if os.path.isfile(CONF):
        with open(CONF, encoding="utf-8", newline="") as f:
            s = f.read()
    new = OURS.sub("", s)
    if not off:
        os.makedirs(HOME, exist_ok=True)
        dst = os.path.join(HOME, "honoka_menu.py")
        shutil.copyfile(os.path.join(HERE, "honoka_menu.py"), dst)
        py = sys.executable
        if "'" in py + dst:
            sys.exit("в пути есть апостроф — допишите раздел в config.toml вручную")
        nl = "\r\n" if "\r\n" in s else "\n"
        new = new.rstrip() + nl * 2 + nl.join(["[mcp_servers.honoka_menu]", f"command = '{py}'", f"args = ['{dst}']", "startup_timeout_sec = 20", "tool_timeout_sec = 90", ""])
    if new != s:
        if s:
            shutil.copyfile(CONF, CONF + ".honoka-bak")
        with open(CONF + ".honoka-tmp", "w", encoding="utf-8", newline="") as f:
            f.write(new)
        os.replace(CONF + ".honoka-tmp", CONF)
    print("Плагин отключён от Codex." if off else "Готово. Полностью закройте и снова откройте Codex — в нём появится «honoka_menu».")


if __name__ == "__main__":
    main()
