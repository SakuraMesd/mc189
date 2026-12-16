#!/usr/bin/env bash
# Модели предметов общие для всех серверов (docs/ITEMS-V1.md §12): папка items/ лобби → остальным, раз в секунду.
# Служба systemd mc189-items-sync на RU. Своё в items/ других серверов не класть — затрётся.
set -u
V=/var/lib/pterodactyl/volumes
FROM=$V/173411ac-e251-448b-903e-8b4b843a9b98/items
TO="$V/a078c817-62e2-4618-af8a-126fcdfc812a/items"
mkdir -p "$FROM" && chown pterodactyl:pterodactyl "$FROM"
# меню режимов (docs/MENU26.md): нарисованное для лобби — модулю menu на «Призоне» (26.3)
MENU=$V/173411ac-e251-448b-903e-8b4b843a9b98/module/canvas
P26=$V/811f1186-3c7e-45ee-8d7f-ff07beb2db52/plugins/HonokaModules
while sleep 1; do
  # меню меняют редко: сравнить время файлов дёшево, rsync — только когда изменилось
  if [ -f "$MENU/menus/modes.json" ] && [ -d "$P26/modules" ] && [ "$(stat -c %Y "$MENU/menus/modes.json")" != "$(stat -c %Y "$P26/data/menu/menus/modes.json" 2>/dev/null)" ]; then
    install -d -o pterodactyl -g pterodactyl "$P26/data" "$P26/data/menu" "$P26/data/menu/menus" "$P26/data/menu/images"
    # сначала картинки, потом меню: оно не должно сослаться на то, чего ещё нет
    rsync -rt --exclude='*.tmp' --chown=pterodactyl:pterodactyl "$MENU/images/" "$P26/data/menu/images/"
    rsync -t --chown=pterodactyl:pterodactyl "$MENU/menus/modes.json" "$P26/data/menu/menus/modes.json"
  fi
  for t in $TO; do
    # папки лобби нет (не смонтирована) — не стирать копии
    [ -d "$FROM" ] || continue
    rsync -rt --delete --delay-updates --exclude='*.tmp' --exclude=poses.json --chown=pterodactyl:pterodactyl "$FROM/" "$t/"
    # роли и права (docs/ROLES.md) правят на любом режиме: более новый файл — другому
    M=${FROM%/items}/module/roles/roles.json; N=${t%/items}/module/roles/roles.json
    [ -f "$N" ] && [ -d "${M%/*}" ] && rsync -tu --chown=pterodactyl:pterodactyl "$N" "$M"
    [ -f "$M" ] && [ -d "${N%/*}" ] && rsync -tu --chown=pterodactyl:pterodactyl "$M" "$N"
    # положение предметов (/hand) настраивают на любом сервере: более новое — другому
    [ -f "$t/poses.json" ] && rsync -tu --chown=pterodactyl:pterodactyl "$t/poses.json" "$FROM/"
    [ -f "$FROM/poses.json" ] && rsync -tu --chown=pterodactyl:pterodactyl "$FROM/poses.json" "$t/"
  done
done
