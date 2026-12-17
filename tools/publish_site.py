"""Выложить страницу сайта на https://mc-ru.org (docs/WEB-HOST.md): python -X utf8 tools/publish_site.py

Хостинг отдаёт css, js и картинки с кэшем на год, поэтому к css и js при выкладке дописывается метка содержимого (site.css?v=…).
Картинку менять под новым именем. Лаунчер, обновления и вход скрипт не трогает.
"""
import hashlib, pathlib, re, subprocess, tempfile

src = pathlib.Path(__file__).resolve().parent.parent / "site" / "cadance"
host, root = "honoka-web", "public_html"


def stamp(m):
    return f'"{m[1]}?v={hashlib.sha256((src / m[1]).read_bytes()).hexdigest()[:10]}"'


page = re.sub(r'"(site\.(?:css|js))"', stamp, (src / "index.html").read_text("utf8"))
files = [str(p.name) for p in src.iterdir() if p.is_file() and p.name != "index.html"]
subprocess.run(["scp", "-q", *files, f"{host}:{root}/"], cwd=src, check=True)
subprocess.run(["scp", "-q", "-r", "img", f"{host}:{root}/"], cwd=src, check=True)
with tempfile.TemporaryDirectory() as t:
    (pathlib.Path(t) / "index.new").write_text(page, "utf8", newline="\n")
    subprocess.run(["scp", "-q", "index.new", f"{host}:{root}/index.new"], cwd=t, check=True)
# страница — последней и одним движением: до неё всё остальное уже на месте
subprocess.run(["ssh", host, f"cd {root} && chmod 644 site.* img/* index.new && mv index.new index.html"], check=True)
print("выложено:", *re.findall(r"site\.\w+\?v=\w+", page))
