#!/usr/bin/env bash
set -euo pipefail

# Pobiera wyciąg OSM (.osm.pbf) z Geofabrik do katalogu data/osm/.
# Użycie:
#   ./infra/scripts/download-data.sh [--region podkarpackie|poland|<województwo>] [--force]
#   ./infra/scripts/download-data.sh [podkarpackie|poland] [--force]

REGION="podkarpackie"
FORCE=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --force|-f)
      FORCE=true
      shift
      ;;
    --region|-r)
      if [[ $# -lt 2 ]]; then
        echo "[download-data] Błąd: brak wartości dla $1" >&2
        exit 1
      fi
      REGION="$2"
      shift 2
      ;;
    --help|-h)
      echo "Użycie: $0 [--region podkarpackie|poland|<województwo>] [--force]"
      exit 0
      ;;
    -*)
      echo "[download-data] Nieznana opcja: $1" >&2
      exit 1
      ;;
    *)
      REGION="$1"
      shift
      ;;
  esac
done

REGION_KEY="$(echo "$REGION" | tr '[:upper:]' '[:lower:]' | xargs)"
if [[ -z "$REGION_KEY" ]]; then
  echo "[download-data] Błąd: nazwa regionu nie może być pusta." >&2
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
OSM_DIR="$REPO_ROOT/data/osm"
FILE_NAME="${REGION_KEY}-latest.osm.pbf"
TARGET_FILE="$OSM_DIR/$FILE_NAME"
TEMP_FILE="${TARGET_FILE}.part"

if [[ "$REGION_KEY" == "poland" ]]; then
  URL="https://download.geofabrik.de/europe/poland-latest.osm.pbf"
else
  URL="https://download.geofabrik.de/europe/poland/${REGION_KEY}-latest.osm.pbf"
fi

mkdir -p "$OSM_DIR"

if [[ -f "$TARGET_FILE" && "$FORCE" == false ]]; then
  EXISTING_SIZE="$(wc -c < "$TARGET_FILE" | tr -d '[:space:]')"
  if [[ "$EXISTING_SIZE" -gt 1048576 ]]; then
    SIZE_MB="$(awk "BEGIN { printf \"%.2f\", $EXISTING_SIZE / 1048576 }")"
    echo "[download-data] Plik już istnieje: $TARGET_FILE (${SIZE_MB} MB). Użyj --force, aby pobrać ponownie."
    exit 0
  else
    echo "[download-data] Ostrzeżenie: istniejący plik jest zbyt mały (${EXISTING_SIZE} B) — ponawiam pobieranie."
  fi
fi

rm -f "$TEMP_FILE"
trap 'rm -f "$TEMP_FILE"' ERR

echo "[download-data] Pobieranie $URL -> $TARGET_FILE ..."
if command -v curl >/dev/null 2>&1; then
  curl -fSL --retry 3 --retry-delay 2 --progress-bar -o "$TEMP_FILE" "$URL"
elif command -v wget >/dev/null 2>&1; then
  wget -O "$TEMP_FILE" "$URL"
else
  echo "[download-data] Błąd: wymagany jest curl lub wget." >&2
  exit 1
fi

DOWNLOADED_SIZE="$(wc -c < "$TEMP_FILE" | tr -d '[:space:]')"
if [[ "$DOWNLOADED_SIZE" -lt 1048576 ]]; then
  rm -f "$TEMP_FILE"
  echo "[download-data] Błąd: pobrany plik jest podejrzanie mały (${DOWNLOADED_SIZE} B)." >&2
  exit 1
fi

mv -f "$TEMP_FILE" "$TARGET_FILE"
FINAL_SIZE_MB="$(awk "BEGIN { printf \"%.2f\", $DOWNLOADED_SIZE / 1048576 }")"
echo "[download-data] Gotowe: $TARGET_FILE (${FINAL_SIZE_MB} MB)"
