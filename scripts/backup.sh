#!/usr/bin/env bash
# Nightly backup: pg_dump of the database + a copy of the storage/ folder.
# Intended to run from cron/systemd-timer on the host, alongside `docker-compose up`.
# This machine has no replica — this script is the only safety net (spec Section 12).
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BACKUP_DEST="${BACKUP_DEST:-$PROJECT_ROOT/backups}"
TIMESTAMP="$(date +%Y%m%d_%H%M%S)"
DEST_DIR="$BACKUP_DEST/$TIMESTAMP"

DB_CONTAINER="${DB_CONTAINER:-documind_postgres_1}"
DB_NAME="${DB_NAME:-knowledgebase}"
DB_USER="${DB_USER:-kb_user}"

mkdir -p "$DEST_DIR"

echo "Backing up database ($DB_NAME) from container $DB_CONTAINER..."
docker exec "$DB_CONTAINER" pg_dump -U "$DB_USER" "$DB_NAME" > "$DEST_DIR/db.sql"

echo "Backing up storage/ folder..."
cp -r "$PROJECT_ROOT/storage" "$DEST_DIR/storage"

echo "Backup complete: $DEST_DIR"
du -sh "$DEST_DIR/db.sql" "$DEST_DIR/storage"
