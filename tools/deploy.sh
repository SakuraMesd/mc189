#!/usr/bin/env bash
# Выкладка сервера MC189 с любой машины (Windows Git Bash, macOS, Linux): нужен ssh-доступ honoka-ru (см. DEV.md).
#   ./tools/deploy.sh            — ядро + модули из текущего коммита, перезапуск сервера
#   ./tools/deploy.sh modules    — только модули, без перезапуска
# Выкладывается ЗАКОММИЧЕННОЕ: ветка сначала пушится в git на RU, сервер собирает ровно этот коммит.
set -euo pipefail
cd "$(dirname "$0")/.."
MODE=${1:-all}
if [ -n "$(git status --porcelain -- server module-api modules Cargo.toml Cargo.lock tools)" ]; then
  echo "Есть незакоммиченные правки сервера/модулей — закоммить, потом выкладывай:"; git status --short -- server module-api modules tools; exit 1
fi
BR=$(git rev-parse --abbrev-ref HEAD); REV=$(git rev-parse HEAD)
git push -q origin "HEAD:refs/heads/$BR"
# зеркало на GitHub (агенты веб-версии Claude) — если настроено, ошибки не мешают выкладке
if git remote | grep -qx github; then git push -q github "HEAD:refs/heads/$BR" || echo "!! GitHub: не отправилось (выкладка идёт дальше)"; fi
echo "Выкладываю $BR $(git log -1 --format='%h %s')"
ssh honoka-ru "set -e; [ -d /opt/mc189/build/.git ] || git clone -q /srv/git/mc189.git /opt/mc189/build; \
  git -C /opt/mc189/build fetch -q origin '+refs/heads/*:refs/remotes/origin/*'; \
  git -C /opt/mc189/build show $REV:tools/deploy-remote.sh > /tmp/mc189-deploy-remote.sh; \
  bash /tmp/mc189-deploy-remote.sh $REV $MODE"
