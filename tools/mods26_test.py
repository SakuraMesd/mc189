"""Проверка mods26_sync.py: python tools/mods26_test.py [папка с настоящими модами 26.3]"""
import io
import json
import os
import sys
import tempfile
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mods26_sync as m


def jar(i, v="1.0", dep=None, jars=None, **k):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        z.writestr("fabric.mod.json", json.dumps({"schemaVersion": 1, "id": i, "version": v, "depends": dep or {}, "jars": [{"file": f"in/{n}"} for n in (jars or {})], **k}))
        for n, x in (jars or {}).items():
            z.writestr(f"in/{n}", x)
    return b.getvalue()


def other(*names):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        for n in names:
            z.writestr(n, "x")
    return b.getvalue()


# версии
for have, rule, want in [("26.3", ">=26.2 <26.4", True), ("26.3", "~26.3", True), ("26.3", "~26.2", False), ("26.3", "^26.1", True), ("26.3", "26.3.x", True), ("26.3", "26.2.x", False),
                         ("26.3", ["1.21", "26.3"], True), ("26.3", ">26.2 <26.4", True), ("1.2.0-beta.2", ">=1.2.0", False), ("1.2.0-beta.2", ">=1.2.0-beta.1", True), ("1.2.0-beta.2", ">=1.2-", True),
                         ("1.2.3+mc26.3", ">= 1.2.3", True), ("0.168.0+26.3", ">=0.100", True), ("странная", ">=1", True), ("26.3", "*", True), ("1.10", ">1.9", True), ("2", "<2.0.1", True)]:
    assert m.fits(have, rule) == want, (have, rule)

# состав
good, bad, _ = m.check({
    "api.jar": jar("fabric-api", "1.0", jars={"net.jar": jar("fabric-networking", "3.1")}),
    "a-1.jar": jar("a", "1.0"), "a-2.jar": jar("a", "1.10", {"fabric-networking": ">=3"}),
    "b.jar": jar("b", dep={"c": "*"}), "c.jar": jar("c", dep={"minecraft": "1.21.x"}), "d.jar": jar("d", dep={"b": "*"}),
    "e.jar": jar("e", provides=["old-e"]), "f.jar": jar("f", dep={"old-e": "*", "java": ">=21", "fabricloader": ">=0.16"}), "g.jar": jar("g", breaks={"e": "<2"}),
    "plug.jar": other("plugin.yml"), "forge.jar": other("META-INF/neoforge.mods.toml"), "half.jar": b"PK\3\4", "honoka.jar": jar("honoka_dual"), "srv.jar": jar("s", environment="server"),
    "honoka-dual.jar": jar("x"),
})
assert good == ["a-2.jar", "api.jar", "e.jar", "f.jar"], good
assert set(bad) == {"a-1.jar", "b.jar", "c.jar", "d.jar", "g.jar", "plug.jar", "forge.jar", "half.jar", "honoka.jar", "srv.jar", "honoka-dual.jar"}, bad
assert "1.21.x" in bad["c.jar"] and "новее" in bad["a-1.jar"] and "плагин" in bad["plug.jar"]

# папка → список: загрузка на ходу, порча, возврат
with tempfile.TemporaryDirectory() as t:
    src, out, files = (os.path.join(t, x) for x in ("client-mods", "site/modes/paper.txt", "files"))
    os.makedirs(src)
    m.modrinth = lambda s: {x: "" for x in s}
    s = m.Sync(src, out, files, "https://h/f")
    w = lambda n, b: open(os.path.join(src, n), "wb").write(b)
    w("api.jar", jar("fabric-api"))
    assert not s.tick() and s.tick() and not s.tick()
    l = open(out, encoding="utf-8").read().split("\n")
    assert l[0] == "honoka-mods 1" and l[1].endswith(" api.jar") and l[1].split()[2] == "https://h/f/" + l[1].split()[0] and len(os.listdir(files)) == 1
    w("мод с пробелом.jar", jar("z")[:50])
    s.tick()
    w("мод с пробелом.jar", jar("z"))
    assert not s.tick() and s.tick(), "недокачанное не публикуется"
    assert open(out, encoding="utf-8").read().count("\n") == 3 and "мод с пробелом.jar" in open(os.path.join(src, m.STATUS), encoding="utf-8").read()
    keep = open(out, encoding="utf-8").read()
    os.remove(os.path.join(src, "api.jar"))
    s.tick()
    s.tick()
    assert open(out, encoding="utf-8").read() == keep and "НЕ РАЗДАЁТСЯ" in open(os.path.join(src, m.STATUS), encoding="utf-8").read(), "без fabric-api остаётся прежнее"

if len(sys.argv) > 1:
    d = sys.argv[1]
    good, bad, _ = m.check({n: open(os.path.join(d, n), "rb").read() for n in os.listdir(d) if n.endswith(".jar")})
    print(f"настоящие моды: годных {len(good)}, отклонено {bad}")
print("ВСЁ ОК")
