#!/usr/bin/env bash
set -euo pipefail

# Container entrypoint for RoutePlanner backend.
# Optionally downloads the configured Geofabrik OSM extract on first boot
# (atomically via .part -> mv) before launching the JVM server.

REGION_KEY="$(echo "${REGION:-podkarpackie}" | tr '[:upper:]' '[:lower:]' | xargs)"
if [[ -z "$REGION_KEY" ]]; then
  REGION_KEY="podkarpackie"
fi

OSM_PATH="${OSM_PBF_PATH:-/app/data/osm/${REGION_KEY}-latest.osm.pbf}"
AUTO_DL="$(echo "${AUTO_DOWNLOAD_OSM:-true}" | tr '[:upper:]' '[:lower:]' | xargs)"

file_is_valid() {
  local path="$1"
  if [[ -f "$path" ]]; then
    local size
    size="$(wc -c < "$path" | tr -d '[:space:]')"
    if [[ "$size" -gt 1048576 ]]; then
      return 0
    fi
  fi
  return 1
}

if ! file_is_valid "$OSM_PATH"; then
  if [[ "$AUTO_DL" == "true" || "$AUTO_DL" == "1" || "$AUTO_DL" == "yes" ]]; then
    if [[ -n "${OSM_PBF_URL:-}" ]]; then
      URL="$OSM_PBF_URL"
    elif [[ "$REGION_KEY" == "poland" ]]; then
      URL="https://download.geofabrik.de/europe/poland-latest.osm.pbf"
    else
      URL="https://download.geofabrik.de/europe/poland/${REGION_KEY}-latest.osm.pbf"
    fi

    OSM_DIR="$(dirname "$OSM_PATH")"
    TEMP_FILE="${OSM_PATH}.part"
    mkdir -p "$OSM_DIR"
    rm -f "$TEMP_FILE"
    trap 'rm -f "$TEMP_FILE"' ERR EXIT

    echo "[entrypoint] OSM extract not found at $OSM_PATH"
    echo "[entrypoint] Downloading $URL -> $OSM_PATH ..."
    curl -fSL --retry 5 --retry-delay 3 -o "$TEMP_FILE" "$URL"

    DOWNLOADED_SIZE="$(wc -c < "$TEMP_FILE" | tr -d '[:space:]')"
    if [[ "$DOWNLOADED_SIZE" -le 1048576 ]]; then
      echo "[entrypoint] ERROR: downloaded file is unexpectedly small (${DOWNLOADED_SIZE} bytes)." >&2
      rm -f "$TEMP_FILE"
      exit 1
    fi

    mv -f "$TEMP_FILE" "$OSM_PATH"
    trap - ERR EXIT
    SIZE_MB="$(awk "BEGIN { printf \"%.2f\", $DOWNLOADED_SIZE / 1048576 }")"
    echo "[entrypoint] Downloaded $OSM_PATH (${SIZE_MB} MB)"
  else
    echo "[entrypoint] ERROR: OSM extract not found at $OSM_PATH and AUTO_DOWNLOAD_OSM=$AUTO_DL." >&2
    echo "[entrypoint] Mount an existing .osm.pbf file or set AUTO_DOWNLOAD_OSM=true." >&2
    exit 1
  fi
else
  EXISTING_SIZE="$(wc -c < "$OSM_PATH" | tr -d '[:space:]')"
  SIZE_MB="$(awk "BEGIN { printf \"%.2f\", $EXISTING_SIZE / 1048576 }")"
  echo "[entrypoint] Using existing OSM extract: $OSM_PATH (${SIZE_MB} MB)"
fi

exec /app/bin/routeplanner-backend "$@"
