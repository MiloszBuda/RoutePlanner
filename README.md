# RoutePlanner

A progressive web application (PWA) for planning cycling, running, and walking routes in Poland with target distance control, surface and road-class preferences, busy-road avoidance, elevation profile filtering, and non-overlapping loop generation.

> **Project Status — Phase 1 (`ONE_WAY`) + Phase 2 (`LOOP`)**
> RoutePlanner supports both **one-way routes (`ONE_WAY`: A → B)** and **non-overlapping loops (`LOOP`)** using OpenStreetMap data for the **Podkarpackie** voivodeship (configurable to all of Poland). Key features include target distance control (±5% / ±10%), 5 activity presets, `PREFER / STRICT` surface filtering, busy-road avoidance, 3D SRTM elevation profiles (`ANY / FLAT / HILLY`), backtracking control, Top 3 diverse route variants, client-side GPX 1.1 export, `localStorage` route history, and shareable URLs. See [docs/PLAN.md](docs/PLAN.md) for the full architecture and algorithm design.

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

## 1. Download OSM Data (Podkarpackie)

Before the first run, download the Geofabrik OSM extract into `data/osm/` (the `data/` directory is gitignored):

**Windows (PowerShell):**
```powershell
.\infra\scripts\download-data.ps1
```

**Linux / macOS (Bash):**
```bash
./infra/scripts/download-data.sh
```

By default, this downloads `data/osm/podkarpackie-latest.osm.pbf` (~150 MB). Existing files are skipped unless `-Force` (PowerShell) or `--force` (Bash) is passed.

### Switching to All of Poland (or Another Voivodeship)
```powershell
# PowerShell
.\infra\scripts\download-data.ps1 -Region poland
```
```bash
# Bash
./infra/scripts/download-data.sh --region poland
```
Then point `OSM_PBF_PATH` to `data/osm/poland-latest.osm.pbf` (or set `OSM_REGION=poland` for Docker Compose) and clear `data/graph-cache` so GraphHopper rebuilds the graph for the new extract.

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
On first startup, GraphHopper imports the OSM extract and prepares Landmarks in `data/graph-cache` (~15–60 s for Podkarpackie); subsequent starts load the cache in a few seconds.

#### Backend Environment Variables
| Variable | Default | Description |
| --- | --- | --- |
| `PORT` | `8080` | HTTP server port |
| `REGION` | `podkarpackie` | Active OSM region identifier (used for `/api/health` and default paths) |
| `OSM_PBF_PATH` | `../data/osm/<region>-latest.osm.pbf` | Path to the `.osm.pbf` extract |
| `AUTO_DOWNLOAD_OSM` | `true` *(Docker)* | Automatically downloads the Geofabrik PBF on first container boot if missing |
| `GRAPH_CACHE_DIR` | `../data/graph-cache/<region>` | Per-region GraphHopper graph cache directory |
| `ELEVATION_CACHE_DIR` | `../data/elevation` | Local DEM elevation tile cache directory |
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

After downloading `data/osm/podkarpackie-latest.osm.pbf`:

```powershell
docker compose -f infra/docker-compose.yml up --build
```

- Web app (Caddy serving the built PWA + proxying `/api/*`): `http://localhost`
- Direct backend API health endpoint: `http://localhost:8080/api/health`

### Production VPS Deployment with Automatic HTTPS (Caddy)
Browser **Geolocation API** ("My GPS") requires HTTPS in production. Configure your domain in `.env` (or environment variables):

```env
SITE_ADDRESS=your-domain.example
OSM_REGION=poland
BACKEND_JAVA_OPTS=-Xms2g -Xmx6g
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
