#!/usr/bin/env bash
# Online backup of the Notes SQLite database (consistent while the server runs).
# Usage: scripts/backup.sh [source.db] target.db   (images: $NOTES_IMAGE_PATH, default images/ next to source.db)
set -euo pipefail
if [[ $# -eq 1 ]]; then src=/data/notes.db; dst=$1; else src=$1; dst=$2; fi
sqlite3 "$src" "VACUUM INTO '$dst'"
echo "Backup written to $dst"
# Uploaded images (next to the database by default, like the server's Notes__ImagePath): never change, so a plain
# copy is consistent with the backup. Target: backup.db -> backup-images/ (as `Notes.Server --backup`).
images=${NOTES_IMAGE_PATH:-${Notes__ImagePath:-$(dirname "$src")/images}}
base=$(basename "$dst"); target="$(dirname "$dst")/${base%.*}-images"
if [[ -d $images ]]; then
  shopt -s nullglob
  dirs=("$images"/??)
  mkdir -p "$target"
  if ((${#dirs[@]})); then cp -a "${dirs[@]}" "$target"/; fi
  echo "Images copied to $target"
else
  echo "No images folder at $images: no images copied."
fi
