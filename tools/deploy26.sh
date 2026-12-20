#!/usr/bin/env bash
# Выкладка сервера 26.4.1 (server26) на RU — с любой машины с ssh honoka-ru.
#   tools/deploy26.sh test   sao|cham — проба на копии живого мира (порт 127.0.0.1:25697), живой сервер не трогается
#   tools/deploy26.sh switch sao|cham — замена 1.8.9 → 26 в том же слоте панели (снимок тома в /root/rollback)
#   tools/deploy26.sh update sao|cham — новый server26, мир не трогается
#   tools/deploy26.sh rollback sao|cham — назад на 1.8.9 (мир 1.8.9 не менялся)
#   tools/deploy26.sh ports26  — порты игроков 25591/25592 → nginx stream → серверы 26 (прокси 1.8.9 остаётся для аккаунтов)
#   tools/deploy26.sh proxy189 — откат портов: 25591/25592 снова у прокси 1.8.9
# Выкладывается закоммиченное и запушенное в git на RU; только из main (осознанно ветку — MC189_DEPLOY_BRANCH=1).
set -euo pipefail
cd "$(dirname "$0")/.."
MODE=${1:?test|switch|update|rollback|ports26|proxy189}; TARGET=${2:-sao}
if [ "$MODE" = ports26 ] || [ "$MODE" = proxy189 ]; then
  ssh honoka-ru "bash -s $MODE" < tools/ports26-remote.sh; exit
fi
[ -z "$(git status --porcelain -- port26/server26 port26/auth26 module-api modules tools/deploy26-remote.sh)" ] \
  || { echo "Есть незакоммиченные правки server26/модулей — закоммить, потом выкладывай"; exit 1; }
BR=$(git rev-parse --abbrev-ref HEAD); REV=$(git rev-parse HEAD)
git fetch -q origin main
MAIN=$(git rev-parse origin/main)
if [ "$BR" != "main" ] && [ "$REV" != "$MAIN" ] && [ "${MC189_DEPLOY_BRANCH:-}" != "1" ]; then
  echo "Выкладка только из main (сейчас $BR). Осознанно ветку: MC189_DEPLOY_BRANCH=1 tools/deploy26.sh $MODE $TARGET"; exit 1
fi
git merge-base --is-ancestor "$MAIN" HEAD || { echo "В main на RU есть коммиты, которых нет здесь — git pull --rebase origin main"; exit 1; }
[ "$BR" = HEAD ] || git push -q origin "HEAD:refs/heads/$BR"
echo "server26 $BR $(git log -1 --format='%h %s') → $MODE $TARGET"
ssh honoka-ru "set -e; [ -d /opt/mc189/build26/.git ] || git clone -q /srv/git/mc189.git /opt/mc189/build26; \
  git -C /opt/mc189/build26 fetch -q origin '+refs/heads/*:refs/remotes/origin/*'; \
  git -C /opt/mc189/build26 show $REV:tools/deploy26-remote.sh > /tmp/mc189-deploy26-remote.sh; \
  bash /tmp/mc189-deploy26-remote.sh $REV $MODE $TARGET"
