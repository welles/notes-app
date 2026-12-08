#!/usr/bin/env bash
# Online backup of the Notes SQLite database (consistent while the server runs).
# Usage: scripts/backup.sh [source.db] target.db   (images: $NOTES_IMAGE_PATH, default images/ next to source.db)
set -euo pipefail
if [[ $# -eq 1 ]]; then src=/data/notes.db; dst=$1; else src=$1; dst=$2; fi
sqlite3 "$src" "VACUUM INTO '$dst'"
echo "Backup written to $dst"
# Uploaded images (next to the database by default): never change, so a plain copy is consistent with the backup.
images=${NOTES_IMAGE_PATH:-$(dirname "$src")/images}
if [[ -d $images ]]; then
  mkdir -p "${dst%.db}-images"
  cp -a "$images"/?? "${dst%.db}-images"/ 2>/dev/null || true
  echo "Images copied to ${dst%.db}-images"
else
  echo "No images folder at $images: no images copied."
fi
