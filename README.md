# RoutePlanner

A progressive web application (PWA) for planning cycling, running, and walking routes in Poland with target distance control, surface and road-class preferences, busy-road avoidance, elevation profile filtering, and non-overlapping loop generation.

> **Project Status — Nationwide Poland (`poland`) | Phase 1 (`ONE_WAY`) + Phase 2 (`LOOP`)**
> RoutePlanner supports both **one-way routes (`ONE_WAY`: A → B)** and **non-overlapping loops (`LOOP`)** across **all of Poland (`poland-latest.osm.pbf`)** by default, backed by memory-mapped GraphHopper storage (`DATA_ACCESS=MMAP`) for lean RAM usage. A lightweight regional extract (`REGION=podkarpackie`, ~150 MB) remains supported for fast local development and integration tests. Key features include target distance control (±5% / ±10%), 5 activity presets, `PREFER / STRICT` surface filtering, busy-road avoidance, 3D SRTM elevation profiles (`ANY / FLAT / HILLY`), backtracking control, Top 3 diverse route variants, client-side GPX 1.1 export, `localStorage` route history, and shareable URLs. See [docs/PLAN.md](docs/PLAN.md) for the full architecture and algorithm design.

---

## Route Modes & Core Capabilities

- **One-Way (`ONE_WAY`):** Routes from Start (A) to Target (B) using a monotonic arc corridor (preventing detours behind A or past B) with iterative lateral offset tuning to match the target distance.
- **Loop (`LOOP`) — 3 Automatic Sub-Modes (`effectiveLoopMode`):**
  - **`VIA_TARGET`** — Target is provided and fits within the requested loop distance (`2 × D_min ≤ L × (1 + tol)`): routes out to the target and returns via a distinct corridor.
  - **`DIRECTION_ONLY`** — Target is provided but too far for a full round-trip (`2 × D_min > L × (1 + tol)`): uses the target as a compass direction, places a virtual turnaround anchor (`turnaroundPoint`), and emits a `TARGET_USED_AS_DIRECTION` warning.
  - **`FREE_LOOP`** — No target provided (`target: null`): generates up to 3 diverse loops in different compass directions from the start point.
- **Overlap Avoidance (`CorridorPenaltyWeighting`):**
  - Outbound leg edges plus all neighboring graph edges within a **~40 m corridor** are marked in a `BitSet` (**O(1)** lookup) and weighted by a configurable penalty multiplier (`penaltyMultiplier ≥ 1.0`, default `5.0`). Because weights are never reduced, GraphHopper Landmarks (LM) remain 100% admissible, while single bridges or unavoidable access roads stay routable.
  - **Adaptive exemption radius** around start and turnaround points: `min(500 m, max(100 m, 0.08 × L))` — works accurately for both short 4 km runs and long 100 km road rides.
  - Every variant reports **`overlapPct`** (0–100% scale, where 0% = completely disjoint loop and 100% = full out-and-back; values above 15% emit `HIGH_OVERLAP`) and **`turnaroundPoint`** (`{ lat, lng } | null`).

---

## Prerequisites

### Local Development
- **Java 21+** (tested on JDK 21 and JDK 25) and **Gradle 9+** (or `./gradlew`)
- **Node.js 24+** and `npm`
- **curl** (for downloading OSM extracts)

### Docker Deployment
- **Docker** and **Docker Compose** (v2)

---

## 1. Download OSM Data (Poland — Default)

Before the first run, download the Geofabrik OSM extract into `data/osm/` (the `data/` directory is gitignored):

**Windows (PowerShell):**
```powershell
.\infra\scripts\download-data.ps1
```

**Linux / macOS (Bash):**
```bash
./infra/scripts/download-data.sh
```

By default, this downloads **all of Poland**: `data/osm/poland-latest.osm.pbf` (~1.9–2.1 GB). Existing files are skipped unless `-Force` (PowerShell) or `--force` (Bash) is passed.

### Lightweight Regional Extract (Podkarpackie — Fast Dev & Tests)
For rapid local iteration or running the fast backend integration test suite, download the smaller Podkarpackie extract (~150 MB, ~1 min graph import):
```powershell
# PowerShell
.\infra\scripts\download-data.ps1 -Region podkarpackie
```
```bash
# Bash
./infra/scripts/download-data.sh --region podkarpackie
```
Then run the backend with `REGION=podkarpackie` (or set `OSM_REGION=podkarpackie` for Docker Compose). Each region maintains its own graph cache under `data/graph-cache/<region>`.

---

## 2. Running Locally (Development Mode)

### Backend (Kotlin + Javalin 6 + Embedded GraphHopper)
In the first terminal:
```powershell
cd backend
$env:GRADLE_OPTS = "-Djava.net.preferIPv4Stack=true"
gradle --no-daemon run
```
*(On Linux/macOS, or when using the Gradle wrapper: `./gradlew run`. Setting `GRADLE_OPTS` avoids IPv6 socket issues in Gradle on Windows with Java 25.)*

The backend listens on `http://localhost:8080`.
On first startup, GraphHopper imports the OSM extract and prepares Landmarks in `data/graph-cache/<region>` (~10–15 min for full Poland, or ~15–60 s for `REGION=podkarpackie`); subsequent starts map the cache directly from SSD via `MMAP` in seconds.

#### Backend Environment Variables
| Variable | Default | Description |
| --- | --- | --- |
| `PORT` | `8080` | HTTP server port |
| `REGION` | `poland` | Active OSM region identifier (`poland` or any Polish voivodeship such as `podkarpackie`) |
| `OSM_PBF_PATH` | `../data/osm/<region>-latest.osm.pbf` | Path to the `.osm.pbf` extract |
| `AUTO_DOWNLOAD_OSM` | `true` *(Docker)* | Automatically downloads the Geofabrik PBF on first container boot if missing |
| `GRAPH_CACHE_DIR` | `../data/graph-cache/<region>` | Per-region GraphHopper graph cache directory |
| `ELEVATION_CACHE_DIR` | `../data/elevation` | Local DEM elevation tile cache directory |
| `DATA_ACCESS` | `MMAP` | GraphHopper storage engine (`MMAP` memory-mapped SSD via OS page cache, or `RAM_STORE`) |
| `LM_PREP_THREADS` | `min(4, CPUs)` | Threads used for Landmarks preparation (capped to prevent peak RAM spikes during import) |
| `CORS_ALLOWED_ORIGINS` | `*` | Comma-separated allowed CORS origins (e.g. `https://routeplanner.vercel.app`) |

#### API Examples

Health check:
```powershell
curl.exe http://localhost:8080/api/health
```

Example `POST /api/routes` request in loop mode (`mode: "LOOP"` — pass `"target": null` for `FREE_LOOP`, or `{ "lat": ..., "lng": ... }` for `VIA_TARGET` / `DIRECTION_ONLY`):

**PowerShell:**
```powershell
$body = @'
{
  "start": { "lat": 50.0375, "lng": 22.0047 },
  "target": null,
  "mode": "LOOP",
  "lengthKm": 20,
  "tolerancePct": 10,
  "activity": "ROAD",
  "surfaceMode": "PREFER",
  "avoidBusyRoads": true,
  "elevationPreference": "ANY"
}
'@
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/routes -ContentType "application/json" -Body $body
```

**Bash (`curl`):**
```bash
curl -sS -X POST http://localhost:8080/api/routes \
  -H "Content-Type: application/json" \
  -d '{
    "start": { "lat": 50.0375, "lng": 22.0047 },
    "target": null,
    "mode": "LOOP",
    "lengthKm": 20,
    "tolerancePct": 10,
    "activity": "ROAD",
    "surfaceMode": "PREFER",
    "avoidBusyRoads": true,
    "elevationPreference": "ANY"
  }'
```

The response includes `seed`, `mode`, `effectiveLoopMode` (`"FREE_LOOP"` | `"VIA_TARGET"` | `"DIRECTION_ONLY"` | `null`), `shortestDirectKm` (`null` for `FREE_LOOP`), `computeTimeMs`, and up to 3 variants in `routes[]` with `distanceKm`, `distanceErrorPct`, `elevationGainM`, `elevationLossM`, `overlapPct`, `backtrackPct`, `turnaroundPoint` (`{ lat, lng } | null`), `withinTolerance`, `surfaceBreakdown`, `warnings`, `geometry` (3D GeoJSON `LineString`), and contiguous `segments`.

### Frontend (React + TypeScript + Vite + MapLibre GL JS)
In a second terminal:
```powershell
cd frontend
npm install
npm run dev
```

Open `http://localhost:5173` (Vite proxies `/api/*` requests to `http://localhost:8080`). Note that the end-user web interface is in Polish.

---

## 3. Running with Docker Compose

Start the full stack (defaults to `OSM_REGION=poland`, `DATA_ACCESS=MMAP`, and `BACKEND_JAVA_OPTS="-Xms1g -Xmx6g"`; the backend container automatically downloads `poland-latest.osm.pbf` if not already present in `data/osm/`):

```powershell
docker compose -f infra/docker-compose.yml up --build
```

*(For a quick regional test instead, set `OSM_REGION=podkarpackie` and `BACKEND_JAVA_OPTS="-Xms512m -Xmx2g"`.)*

- Web app (Caddy serving the built PWA + proxying `/api/*`): `http://localhost`
- Direct backend API health endpoint: `http://localhost:8080/api/health`

### Production VPS Deployment with Automatic HTTPS (Caddy)
Browser **Geolocation API** ("My GPS") requires HTTPS in production. Configure your domain in `.env` (or environment variables):

```env
SITE_ADDRESS=your-domain.example
OSM_REGION=poland
DATA_ACCESS=MMAP
BACKEND_JAVA_OPTS=-Xms2g -Xmx8g
```

Then start the stack:
```bash
docker compose -f infra/docker-compose.yml up -d --build
```

### Free Cloud Deployment: Oracle Cloud Always Free (ARM64) + Vercel
To host the API on an **Oracle Cloud Always Free Ampere A1 (ARM64)** VM with automatic Let's Encrypt HTTPS (`infra/docker-compose.oracle.yml` + `infra/Caddyfile.api`) and the static PWA frontend on **Vercel**, follow the step-by-step guide in [docs/DEPLOY_ORACLE_VERCEL.md](docs/DEPLOY_ORACLE_VERCEL.md).

---

## 4. Running Tests

### Backend
```powershell
cd backend
$env:GRADLE_OPTS = "-Djava.net.preferIPv4Stack=true"
gradle --no-daemon test
```

### Frontend
```powershell
cd frontend
npm test
npx tsc --noEmit
npm run build
```

---

## Repository Structure

```text
RoutePlanner/
├── backend/       # Kotlin + Javalin 6 + embedded graphhopper-core
├── frontend/      # React + TypeScript + Vite + Tailwind CSS + MapLibre GL JS + PWA
├── infra/         # Dockerfile.backend, Dockerfile.frontend, docker-compose.yml, Caddyfile, data scripts
├── docs/          # Architecture & implementation plan (PLAN.md)
└── data/          # Downloaded OSM PBF extracts, graph cache, and DEM tiles (gitignored)
```

---

## Map Data & Attribution

Map data and vector tiles are provided by **OpenStreetMap** (`© OpenStreetMap contributors`, ODbL license) and **OpenFreeMap**. Geocoding is powered by **Photon (Komoot)**.
