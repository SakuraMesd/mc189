"""Модели предметов с этого ПК — сразу в игру (docs/ITEMS-V1.md §12).

Следит за папкой: сохранил .bbmodel в Blockbench — файл уезжает на сервер лобби, через пару секунд предмет у всех.
Запуск: «Модели предметов.bat» или  python tools/item_models.py [папка]
"""
import base64
import os
import subprocess
import sys
import time

FOLDER = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "Модели предметов")
HOST = "honoka-ru"
REMOTE = "/var/lib/pterodactyl/volumes/173411ac-e251-448b-903e-8b4b843a9b98/items"


def look():
    out = {}
    for n in os.listdir(FOLDER):
        p = os.path.join(FOLDER, n)
        if n.lower().endswith(".bbmodel") and os.path.isfile(p):
            s = os.stat(p)
            out[n] = (s.st_size, s.st_mtime)
    return out


def push(name):
    """Содержимое — через ssh (имена бывают русские), сначала во временный файл: сервер не прочтёт половину."""
    b64 = base64.b64encode(name.encode("utf-8")).decode()  # русское имя в командной строке Windows портится
    cmd = ("umask 022; f=" + REMOTE + "/\"$(echo " + b64 + " | base64 -d)\"; mkdir -p " + REMOTE +
           ' && cat > "$f.tmp" && chown pterodactyl:pterodactyl "$f.tmp" && mv -f "$f.tmp" "$f"')
    with open(os.path.join(FOLDER, name), "rb") as f:
        return subprocess.run(["ssh", HOST, cmd], stdin=f).returncode == 0


def main():
    os.makedirs(FOLDER, exist_ok=True)
    print("Папка моделей:", os.path.abspath(FOLDER))
    print("Сохраняй сюда .bbmodel из Blockbench — предмет сам появится в игре. Закрыть окно — остановить.")
    sent = look()  # то, что уже лежит, не отправляем — только новое и изменённое
    last = dict(sent)
    while True:
        time.sleep(1)
        now = look()
        for n, v in now.items():
            if sent.get(n) == v or last.get(n) != v:  # не менялся или ещё пишется
                continue
            print(time.strftime("%H:%M:%S"), n, "→", "отправлено" if push(n) else "НЕ отправлено (нет связи с сервером)")
            sent[n] = v
        last = now


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
