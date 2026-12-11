#!/usr/bin/env bash
# Модели предметов общие для всех серверов (docs/ITEMS-V1.md §12): папка items/ лобби → остальным, раз в секунду.
# Служба systemd mc189-items-sync на RU. Своё в items/ других серверов не класть — затрётся.
set -u
V=/var/lib/pterodactyl/volumes
FROM=$V/173411ac-e251-448b-903e-8b4b843a9b98/items
TO="$V/a078c817-62e2-4618-af8a-126fcdfc812a/items"
mkdir -p "$FROM" && chown pterodactyl:pterodactyl "$FROM"
while sleep 1; do
  for t in $TO; do
    # папки лобби нет (не смонтирована) — не стирать копии
    [ -d "$FROM" ] && rsync -rt --delete --delay-updates --exclude='*.tmp' --chown=pterodactyl:pterodactyl "$FROM/" "$t/"
  done
done
