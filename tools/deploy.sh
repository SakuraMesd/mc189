#!/usr/bin/env bash
# Выкладка сервера MC189 с любой машины (Windows Git Bash, macOS, Linux): нужен ssh-доступ honoka-ru (см. DEV.md).
#   ./tools/deploy.sh            — ядро + модули из текущего коммита, перезапуск сервера
#   ./tools/deploy.sh modules    — только модули, без перезапуска
#   MC189_TARGET=sao ./tools/deploy.sh …  — на сервер режима «SAO: Bullet Ascension» (по умолчанию space — космос, id 13;
#                                         цели и их uuid/порты — в tools/deploy-remote.sh, docs/SAO-MODE.md §9)
# Выкладывается ЗАКОММИЧЕННОЕ: ветка сначала пушится в git на RU, сервер собирает ровно этот коммит.
# Только из main и только если в коммите есть весь main с RU (см. проверки ниже).
set -euo pipefail
cd "$(dirname "$0")/.."
MODE=${1:-all}
TARGET=${MC189_TARGET:-space}
case "$TARGET" in space|sao|cham|proxy) ;; *) echo "Неизвестная цель MC189_TARGET=$TARGET (можно: space, sao, cham, proxy)"; exit 1 ;; esac
if [ -n "$(git status --porcelain -- server module-api modules proxy Cargo.toml Cargo.lock tools)" ]; then
  echo "Есть незакоммиченные правки сервера/модулей — закоммить, потом выкладывай:"; git status --short -- server module-api modules tools; exit 1
fi
BR=$(git rev-parse --abbrev-ref HEAD); REV=$(git rev-parse HEAD)
# Защита от «выложил не то»: сервер собирается ровно из этого коммита, поэтому
#  1) выкладываем только main (ветку — лишь осознанно: MC189_DEPLOY_BRANCH=1 ./tools/deploy.sh …);
#  2) в коммите должно быть всё, что уже есть в main на RU, — иначе чужая работа пропадёт с сервера
#     (так 7 дек после выкладки main без ветки оружия исчезли команды /gun).
git fetch -q origin main
MAIN=$(git rev-parse origin/main)
# «это main»: ветка main или ровно тот коммит, что сейчас в main на RU (рабочая копия без ветки main — git worktree)
if [ "$BR" != "main" ] && [ "$REV" != "$MAIN" ] && [ "${MC189_DEPLOY_BRANCH:-}" != "1" ]; then
  echo "Выкладка только из main (сейчас ветка $BR). Влей работу в main и выкладывай оттуда."
  echo "Осознанно выложить ветку: MC189_DEPLOY_BRANCH=1 ./tools/deploy.sh $MODE"; exit 1
fi
if ! git merge-base --is-ancestor "$MAIN" HEAD; then
  echo "В main на RU есть коммиты, которых нет в $BR — их работа пропала бы с сервера. Сначала: git pull --rebase origin main"; exit 1
fi
if [ "$BR" = "HEAD" ]; then
  # без ветки: выкладывать можно только то, что уже лежит в main на RU
  [ "$REV" = "$MAIN" ] || { echo "Нет ветки (detached HEAD) и коммит не равен main на RU — сначала: git push origin HEAD:main"; exit 1; }
else
  git push -q origin "HEAD:refs/heads/$BR"
fi
# зеркало на GitHub (агенты веб-версии Claude) — если настроено, ошибки не мешают выкладке
if [ "$BR" != "HEAD" ] && git remote | grep -qx github; then git push -q github "HEAD:refs/heads/$BR" || echo "!! GitHub: не отправилось (выкладка идёт дальше)"; fi
echo "Выкладываю $BR $(git log -1 --format='%h %s') → $TARGET"
ssh honoka-ru "set -e; [ -d /opt/mc189/build/.git ] || git clone -q /srv/git/mc189.git /opt/mc189/build; \
  git -C /opt/mc189/build fetch -q origin '+refs/heads/*:refs/remotes/origin/*'; \
  git -C /opt/mc189/build show $REV:tools/deploy-remote.sh > /tmp/mc189-deploy-remote.sh; \
  bash /tmp/mc189-deploy-remote.sh $REV $MODE $TARGET"
