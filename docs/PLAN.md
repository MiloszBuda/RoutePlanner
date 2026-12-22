# RoutePlanner — Architecture, Algorithms & Implementation Plan

> [!NOTE]
> **Implementation Status — Phase 1 (`ONE_WAY`), Phase 2 (`LOOP`), and Nationwide Poland (`poland`) Expansion:**
> - **Phase 1 (`ONE_WAY`: A → B)** — Complete (target distance ±5% / ±10%, 5 activity presets, `PREFER / STRICT` surface and busy-road filters, 3D SRTM elevation profiles with `ANY / FLAT / HILLY`, backtracking control, Top 3 diverse variants, GPX 1.1 export, MapLibre surface-colored map + synchronized elevation chart, `localStorage` history, and shareable URLs).
> - **Phase 2 (`LOOP`: non-overlapping loops)** — Complete (all 3 loop sub-modes `VIA_TARGET`, `DIRECTION_ONLY`, `FREE_LOOP`, O(1) `BitSet`-backed `CorridorPenaltyWeighting` with adaptive exemption radius `min(500 m, max(100 m, 0.08 × L))`, `overlapPct`, `turnaroundPoint`, and `TARGET_USED_AS_DIRECTION` / `HIGH_OVERLAP` warnings).
> - **Phase 3 (Nationwide Poland + Cloud Deployment)** — Default dataset switched to full **Poland (`poland-latest.osm.pbf`)** using memory-mapped GraphHopper storage (`DATA_ACCESS=MMAP`) and bounded `LM_PREP_THREADS` for lean RAM usage, alongside Oracle Cloud ARM64 + Vercel deployment configs. `REGION=podkarpackie` remains supported for fast local development and automated JUnit integration tests.

Finalized architectural specification following design review.

---

## 1. Key Design Refinements

| Area | Initial Idea | Finalized Design | Rationale |
| --- | --- | --- | --- |
| **Geocoding (Search)** | Self-hosted Photon | **Public Photon (`photon.komoot.io`) via backend proxy + LRU cache** (behind a `GeocodingProvider` interface) | Self-hosted Photon requires OpenSearch and consumes **2–4 GB RAM** for Poland alone. Proxying with 350 ms client debounce and server-side caching saves RAM on a budget VPS while keeping provider replacement trivial. |
| **GraphHopper Profiles** | 5 separate graph profiles (road, gravel, MTB, run, walk) | **3 base graph profiles (`bike`, `mtb`, `foot`) + Landmarks (LM)**; 5 user presets built via dynamic `custom_model` | Each LM-prepared profile requires dedicated memory. Using 3 base profiles with penalty-only rules (`multiply_by <= 1.0`) cuts RAM by ~40–50% while preserving **100% LM heuristic admissibility**. |
| **Waypoint Sampling** | Sampling via-points on an ellipse with foci A and B | **Monotonic arc corridor** with A→B axis projection constrained to `t ∈ [0.15, 0.85]` | When target length `L >> D`, a classical ellipse extends *behind A* and *past B*, causing immediate backtracking. A monotonic arc enforces steady forward progress toward the destination. |
| **Loop Exemption Zone** | Fixed ~500 m radius around start and target | **Adaptive radius:** `min(500 m, max(100 m, 0.08 × L))` | For a short 4 km run/walk, a fixed 500 m zone at both ends would exempt 2 km (50% of the loop). The adaptive formula scales cleanly from 3 km walks to 100 km road rides. |
| **Polish OSM Data Realities** | Exclude `MOTORWAY` and `TRUNK` + warn on missing `surface` | Additionally add **"Avoid busy main roads"** (`PRIMARY` / fast `SECONDARY` without cycleways) + **`surface=MISSING` inference** from `road_class` and `tracktype` | Many Polish streets and forest tracks omit the `surface` tag (hard-banning `MISSING` breaks routing), and excluding only motorways/expressways still routes runners and gravel cyclists onto busy national highways (`DK`). |
| **Elevation (DEM)** | Basic SRTM 90m | **Copernicus DEM 30m / SRTM 1"** + `average_slope`/`max_slope` + **`ANY / FLAT / HILLY`** preference | Higher accuracy in Poland than legacy CGIAR 90m SRTM, protects against extreme climbs, and supports flat vs. hilly route shaping while staying LM-admissible. |
| **Free Loops & Sharing** | Target-only loops, no persistence in MVP | **Optional target in loop mode** (no target = 3 loops in different directions) + **`localStorage` history & shareable URL with parameters/`seed`** | Delivers full usability without needing a database in MVP — easy re-runs and deterministic link sharing. |

---

## 2. Technology Stack

| Layer | Technology | Role & Justification |
| --- | --- | --- |
| **Backend + Routing** | **Kotlin (JVM 21 target) + Javalin 6 (Gradle)** with embedded **`graphhopper-core`** (single JVM process) | Zero HTTP serialization overhead between generator and routing engine, lower RAM footprint (1 JVM instead of 2 runtimes), direct access to `Graph` and `EdgeIteratorState` for O(1) `BitSet` corridor penalties. |
| **Frontend** | **React + TypeScript + Vite + Tailwind CSS + Vite PWA** | Fast responsive UI (desktop left sidebar / mobile bottom sheet), installable PWA; end-user UI copy is in Polish. |
| **Map & Charts** | **MapLibre GL JS + OpenFreeMap** (free vector tiles, no API key) + lightweight custom SVG elevation chart | Free vector tiles, straightforward per-segment surface coloring, smooth hover synchronization between elevation chart and map cursor. |
| **Map Data** | **Geofabrik OSM `.osm.pbf`** (default: **Poland**, lightweight dev/test: **Podkarpackie**) + **SRTM / Copernicus DEM 30m** | Rich road/surface tagging (`surface`, `tracktype`, `road_class`, `cycleway`, `max_speed`) plus accurate 3D elevation profiles; `DATA_ACCESS=MMAP` keeps JVM heap lean. |
| **Geocoding** | **Public Photon (`photon.komoot.io`)** via backend proxy + LRU cache | Polish place autocomplete behind `GeocodingProvider` with 0 MB extra search-index RAM. |
| **Database** | **None in MVP** (`localStorage` + URL state); optional PostgreSQL + PostGIS in v2 | Keeps initial deployment and operations minimal. |
| **Infra & Deploy** | **Docker Compose** (local dev + VPS prod) + **Caddy** (automatic HTTPS) | Browser Geolocation API requires HTTPS in production. |

### Resource Estimates (RAM / Disk)
- **Full Poland (Default, ~1.9–2.1 GB `.osm.pbf`, 3 profiles + LM + DEM + `DATA_ACCESS=MMAP`):** initial import ~10–15 min (one-time per map refresh, `LM_PREP_THREADS` capped at `min(4, CPUs)` to limit peak memory), steady runtime with `MMAP` keeps JVM heap lean (`-Xms1g -Xmx6g` locally or `-Xms2g -Xmx8g` on Oracle ARM64) while the OS page cache serves graph pages from SSD → fits comfortably on an 8–16 GB RAM machine or Oracle Cloud Always Free A1.Flex (12–24 GB RAM).
- **Regional Dev/Test (`REGION=podkarpackie`, ~150 MB `.osm.pbf`):** initial import ~15–60 s, JVM runtime ~**1–1.5 GB RAM** — ideal for rapid local iteration and fast CI/integration tests.

---

## 3. System Architecture

```mermaid
flowchart TD
    UI["PWA Frontend (React + MapLibre GL JS + Tailwind)"]
    Proxy["Caddy (HTTPS + PWA static assets + reverse proxy)"]
    API["Kotlin + Javalin API"]
    Geo["GeocodingProvider (Proxy + Cache -> Photon)"]
    Gen["RouteGeneratorService (Validation, Candidates, Iterations, Scoring)"]
    GH["Embedded graphhopper-core (LM + CustomWeighting + CorridorPenaltyWeighting)"]
    Graph["Graph Cache (OSM + DEM Elevation)"]

    UI <--> Proxy
    Proxy <--> API
    API --> Geo
    API --> Gen
    Gen --> GH
    GH --> Graph
```

### API Contract (MVP)

1. **`POST /api/routes`**
   - **Request:**
     - `start`: `{ lat, lng }`
     - `target`: `{ lat, lng } | null` (required for `ONE_WAY`, optional for `LOOP`)
     - `mode`: `"ONE_WAY" | "LOOP"`
     - `lengthKm`: `Double` (e.g., `1.0 .. 300.0`)
     - `tolerancePct`: `5 | 10` (default `10`)
     - `activity`: `"ROAD" | "GRAVEL" | "MTB" | "RUN" | "WALK"`
     - `surfaces`: `{ asphalt, paving, compactedGravel, looseGravel, dirtForest }` (optional; each `"ALLOW" | "PREFER" | "AVOID"`)
     - `surfaceMode`: `"PREFER" | "STRICT"`
     - `avoidBusyRoads`: `Boolean`
     - `elevationPreference`: `"ANY" | "FLAT" | "HILLY"`
     - `seed`: `Long` (optional; generated within JS-safe integer range if omitted and returned for deterministic replay/URL sharing)
   - **Response (`200 OK`):**
     - `seed`: `Long` (JS-safe integer `<= Number.MAX_SAFE_INTEGER`)
     - `mode`: `"ONE_WAY" | "LOOP"`
     - `effectiveLoopMode`: `"VIA_TARGET" | "DIRECTION_ONLY" | "FREE_LOOP" | null` (`null` for `ONE_WAY`)
     - `shortestDirectKm`: `Double | null` (`null` for `FREE_LOOP`)
     - `computeTimeMs`: `Long`
     - `routes`: 1–3 ranked variants, each containing:
       - `id`, `rank`, `score`
       - `distanceKm`, `distanceErrorPct`, `estimatedTimeMin`
       - `elevationGainM`, `elevationLossM`
       - `overlapPct` (0–100%; `0.0` for `ONE_WAY`, for `LOOP` percentage of loop overlapping the opposite leg within ~40 m), `backtrackPct`
       - `turnaroundPoint`: `{ lat, lng } | null` (`null` for `ONE_WAY`; target or virtual turnaround `T'` for `LOOP`)
       - `withinTolerance`: `Boolean`
       - `surfaceBreakdown`: `{ asphalt, paving, compactedGravel, looseGravel, dirtForest, unknown, estimatedPct }` (percentages summing to 100%, with explicit estimated-surface share)
       - `warnings`: structured list of `{ code, message }` (`OUT_OF_TOLERANCE`, `TARGET_USED_AS_DIRECTION`, `HIGH_OVERLAP`, `HIGH_BACKTRACKING`, `HIGH_UNKNOWN_SURFACE`, `SHORTEST_ROUTE_LONGER_THAN_REQUESTED`, `ELEVATION_UNAVAILABLE`)
       - `geometry`: GeoJSON `LineString` with 3D coordinates `[lng, lat, ele]`
       - `segments`: strictly contiguous point index intervals `{ fromIdx, toIdx, surfaceCategory, surfaceEstimated, roadClass, avgSlopePct, distanceM }` — directly driving map surface coloring and the synchronized elevation chart.
       - **GPX 1.1 export** is generated client-side from `[lng, lat, ele]` (zero server-side session state).
2. **`GET /api/geocode?q=...&lat=...&lng=...`** — Photon proxy with active-region/Poland `bbox` bias, LRU+TTL cache, and rate limiting.
3. **`GET /api/health`** — Graph status, active region, OSM filename, bounding box, loaded profiles, and elevation availability.

---

## 4. GraphHopper Configuration & Polish OSM Handling

### Encoded Values (Configured Before Graph Import)
Must be declared in `graph.encoded_values` prior to import because changing them later requires re-importing the `.osm.pbf` file:
- Road & access: `road_class`, `road_environment`, `road_access`, `max_speed`, `toll`, `get_off_bike`
- Surface: `surface`, `track_type`, `smoothness`
- Cycling/foot infrastructure: `bike_network`, `foot_network`
- Elevation slope: `average_slope`, `max_slope`
- Base profile access/speed/priority: `bike_access`, `bike_average_speed`, `bike_priority`, `mtb_access`, `mtb_average_speed`, `mtb_priority`, `foot_access`, `foot_average_speed`, `foot_priority`

### 3 Base Profiles with Landmarks (LM)
1. **`bike`** — base profile for `ROAD` and `GRAVEL` (hard exclusion of `MOTORWAY`, `TRUNK`, and non-cycling roads).
2. **`mtb`** — base profile for `MTB` (broader access to forest trails and singletrack; still excludes `MOTORWAY` and `TRUNK`).
3. **`foot`** — base profile for `RUN` and `WALK` (hard exclusion of `MOTORWAY` and `TRUNK`).

> [!IMPORTANT]
> **Landmarks (LM) Admissibility Rule:** All dynamic `custom_model` rules (surfaces, busy roads, flat/hilly preferences) and loop penalties in `CorridorPenaltyWeighting` may **only increase edge costs** (`priority` with `multiply_by <= 1.0`, i.e., `weight >= baseWeight`). This guarantees Landmarks lower bounds remain mathematically admissible and queries stay in the single-digit millisecond range.

### Road Rules & `surface=MISSING` Inference
- **Hard exclusions (always `priority: 0`):** `road_class == MOTORWAY || road_class == TRUNK` (excludes Polish `A*` motorways, `S*` expressways, and `motorroad=yes` arterials; separate parallel cycleways remain routable as their own ways).
- **"Avoid busy main roads" (`avoidBusyRoads`):**
  - Strong penalty (`multiply_by: 0.1–0.2`) on `road_class == PRIMARY` (national highways `DK`) and `road_class == SECONDARY && max_speed >= 70` when not part of a designated cycle network (`bike_network == MISSING`).
  - Default **ON** for `WALK`, `RUN`, `GRAVEL`, `MTB`; lighter or **OFF** by default for `ROAD`.
- **Surface mapping & `MISSING` inference:**
  - `asphalt / concrete / paved` → **ASPHALT**
  - `paving_stones / cobblestone / sett` → **PAVING**
  - `compacted / fine_gravel` → **COMPACTED_GRAVEL**
  - `gravel / pebblestone` → **LOOSE_GRAVEL**
  - `unpaved / dirt / earth / grass / ground / sand / mud / wood` → **DIRT_FOREST**
  - When `surface == MISSING`:
    - `road_class in [PRIMARY, SECONDARY, TERTIARY, RESIDENTIAL, LIVING_STREET, SERVICE, CYCLEWAY]` or `track_type == GRADE1` → inferred as **ASPHALT** (mild uncertainty penalty, flagged `surfaceEstimated = true` in `segments`).
    - `track_type == GRADE2` → inferred as **COMPACTED_GRAVEL**.
    - `track_type in [GRADE3, GRADE4, GRADE5]` or `road_class in [TRACK, PATH]` without `track_type` → inferred as **DIRT_FOREST**.
- **`PREFER` vs. `STRICT` mode:**
  - `PREFER`: unwanted surfaces receive `multiply_by: 0.15–0.3`.
  - `STRICT`: unwanted surfaces receive `multiply_by: 0.01` (practical ban with tiny margin for short connectors) PLUS a hard candidate filter (max ~5% unwanted surface). If no candidate satisfies both `STRICT` and length tolerance, the closest valid routes are returned with `withinTolerance = false`, an `OUT_OF_TOLERANCE` warning, and a one-click UI retry button to recalculate in `PREFER` mode.
- **Elevation preference (`elevationPreference`):**
  - `FLAT`: penalizes steep gradients (`average_slope > 4` or `< -6`, stronger above `8`) + penalizes elevation gain per km in scoring.
  - `HILLY`: mildly penalizes completely flat segments (`average_slope in [-1.5, 1.5]`, still `<= 1.0`!) + rewards elevation gain per km in scoring.

---

## 5. Route Generation & Scoring Algorithms

### 5.1. One-Way Routes (`ONE_WAY`: A → B of length `L`)
1. **Feasibility check:** compute shortest valid route `D_min` under active filters.
   - If `L < D_min × (1 - tol)`: immediately return `D_min` with `SHORTEST_ROUTE_LONGER_THAN_REQUESTED` (no wasted iterations).
2. **Monotonic arc corridor (no backtracking behind endpoints):**
   - Sample 1 or 2 via-points on the **same side** of the A→B axis, with projection `t ∈ [0.15, 0.85]` (for 2 via-points: `t1 ∈ [0.22, 0.44]`, `t2 ∈ [0.56, 0.78]`) and initial lateral offset `h` derived from `L / k` (`k ≈ 1.3`).
   - Run up to **5–6 safeguarded bisection/secant iterations** adjusting `h` based on actual GraphHopper route length.
   - Evaluate 12–18 candidates in parallel across both sides of A→B and varied `t` values using deterministic RNG seeded by `seed`.

### 5.2. Loop Routes (`LOOP`: 3 Sub-Modes)
1. **`VIA_TARGET` (target set and `2 × D_min <= L × (1 + tol)`):**
   - **Outbound (A → B):** generate ~6–8 diverse outbound legs targeting ~`0.45–0.55 × L` via monotonic arc waypoints on one side of A→B.
   - **Return (B → A):** for each outbound leg, build a `BitSet` of all graph edges within a **~40 m corridor** around non-exempt outbound points (excluding the adaptive exemption radius `r = min(500 m, max(100 m, 0.08 × L))` around A and B), wrap `CustomWeighting` in `CorridorPenaltyWeighting` (`weight × 5.0` for penalized edges), and route back on the **opposite side** of A→B with iterative offset tuning to match `L - L_outbound`.
2. **`DIRECTION_ONLY` (target set, but `2 × D_min > L × (1 + tol)`):**
   - Compute the A → B bearing, place candidate virtual turnaround anchors `T'` at straight-line radius `R ≈ L / (2 × k)` along that bearing (with slight angular spread ±10°–20°), snap to routable edges via `LocationIndex.findClosest`, and run the outbound + corridor-penalized return scheme for `T'`. Emit `TARGET_USED_AS_DIRECTION`.
3. **`FREE_LOOP` (`target == null`):**
   - Distribute 8 compass bearings (`0°, 45°, ..., 315°` + deterministic offset from `seed`) around A at radius `R ≈ L / (2 × k)`, snap to routable edges, and build corridor-penalized loops so Top 3 variants head in genuinely different directions.

### 5.3. Geometry Cleanup, Backtracking & Top 3 Scoring
- **Spur trimming (`SpurTrimmer`):** detects immediate dead-end out-and-back edge sequences (`e, ..., reverse(e)`) outside endpoints, removes the spur, and recomputes distance and metrics. In `LOOP` mode, runs independently on outbound and return legs prior to merging so the legitimate turnaround at `Target`/`T'` is never trimmed.
- **Backtracking metric (`BacktrackAnalyzer`):**
  - Sums meters moving negatively along the progress axis (A→B for `ONE_WAY`; separately on A→T and T→A for `LOOP`, weighted by leg length).
  - Free budget: up to **6%** of route length; above that increases score penalty, and >15% emits `HIGH_BACKTRACKING`.
- **Scoring function (lower score = better route):**
  - Length error (steeply penalized outside `±tol`)
  - Loop overlap percentage (`overlapPct`, heavily penalized above 5%)
  - Backtracking above the free budget
  - Unwanted and unknown surface share (plus strict <=5% enforcement in `STRICT` mode)
  - Busy-road share (when `avoidBusyRoads = true`)
  - Alignment with `elevationPreference` (`FLAT` / `HILLY`)
  - Bonus for designated bike/foot networks and low sharp-turn density
- **Top 3 diversification:** greedy selection from lowest score upward, rejecting candidates sharing **>65%** of edges with an already selected variant.

---

## 6. Repository Structure (Monorepo)

```text
RoutePlanner/
├── backend/                  # Kotlin + Gradle + Javalin 6 + graphhopper-core
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── src/
│       ├── main/kotlin/pl/routeplanner/
│       │   ├── Main.kt
│       │   ├── api/          # HTTP controllers, DTOs, validation
│       │   ├── routing/      # GraphHopperEngine, CustomModelBuilder, CorridorPenaltyWeighting, OneWayGenerator, LoopGenerator, SpurTrimmer, BacktrackAnalyzer, SegmentExtractor, RouteScorer
│       │   └── geocoding/    # GeocodingProvider, PhotonGeocodingProvider + LRU cache
│       └── test/kotlin/      # Unit tests + Podkarpackie OSM/SRTM integration suite
├── frontend/                 # React + TS + Vite + Tailwind + MapLibre GL JS + PWA
│   ├── src/
│   │   ├── components/       # MapView, RouteForm, LocationInput, VariantCards, ElevationChart, SurfaceBar, HistoryDrawer
│   │   ├── services/         # API client
│   │   ├── types/            # Shared TypeScript API types
│   │   └── utils/            # gpxExport, urlState, localHistory, presets, geometry
│   └── package.json
├── infra/
│   ├── Dockerfile.backend
│   ├── Dockerfile.frontend
│   ├── docker-compose.yml    # Local & VPS prod (backend + Caddy frontend/proxy)
│   ├── Caddyfile
│   └── scripts/              # download-data.ps1 / download-data.sh (Podkarpackie / Poland)
└── docs/
    └── PLAN.md
```

---

## 7. Phased Implementation Roadmap

### Phase 0 — Monorepo Foundation & Podkarpackie Testbed *(Complete)*
- Initialize monorepo (`backend/` Gradle+Kotlin+Javalin, `frontend/` Vite+React+TS+Tailwind, `infra/` Docker Compose + Caddy).
- Automated scripts downloading `podkarpackie-latest.osm.pbf` from Geofabrik and GraphHopper setup (3 profiles + encoded values + LM + SRTM DEM).
- **Verification:** Podkarpackie graph import completes in < 1 min, runtime < 1.5 GB RAM, `/api/health` reports valid `bbox`.

### Phase 1 — End-to-End One-Way Routes (`ONE_WAY`) *(Complete)*
- Backend: `POST /api/routes` (`ONE_WAY`), `GET /api/geocode` Photon proxy + cache, `CustomModelBuilder` (5 presets, surface inference, `PREFER`/`STRICT`, `avoidBusyRoads`, `FLAT`/`ANY`/`HILLY`), monotonic arc `OneWayGenerator`, `SpurTrimmer`, `BacktrackAnalyzer`, contiguous `SegmentExtractor`, `RouteScorer` with Top 3 diversification.
- Frontend: Full-screen MapLibre map (OpenFreeMap + ODbL attribution), click/search/GPS Start & Target selection, surface-colored route segments, clickable Top 3 variant cards, interactive synchronized SVG elevation chart, GPX 1.1 export, `localStorage` history, shareable URLs, and PWA manifest.
- **Verification:** Full unit test suites + real Podkarpackie integration & browser E2E QA (zero `MOTORWAY`/`TRUNK`, < 1 s routing latency, 3D elevation profiles, deterministic URL reloads).

### Phase 2 — Non-Overlapping Loops (`LOOP`) *(Complete)*
- Backend: `CorridorPenaltyWeighting` (`BitSet` O(1) ~40 m corridor + adaptive exemption radius), `LoopGenerator` supporting `VIA_TARGET`, `DIRECTION_ONLY`, and `FREE_LOOP`, independent leg spur trimming, synthetic turnaround-tail peeling, strictly contiguous merged segments, honest `overlapPct` (0–100%), `turnaroundPoint`, and `TARGET_USED_AS_DIRECTION` / `HIGH_OVERLAP` warnings.
- Frontend: Enabled Loop mode tab, optional Target/Direction input, loop mode summary banner, color-coded overlap % badge, turnaround pin on map, loop-aware URL/history/GPX export, plus Y2K Liquid Chrome UI restyle with 3D balloon markers.
- **Verification:** Full unit + Podkarpackie loop integration suites and live browser E2E QA across all loop modes.

### Phase 3 — Nationwide Poland (`poland`) & Cloud Rollout *(Active)*
- Default dataset switched to `poland-latest.osm.pbf` across backend, frontend (`Region: Polska`, Poland-centered initial map view), download scripts, and Docker Compose, with `DATA_ACCESS=MMAP` and capped `LM_PREP_THREADS` for memory-efficient imports and fast SSD-backed restarts.
- `REGION=podkarpackie` retained for fast local dev and JUnit regression tests.
- Oracle Cloud Always Free (ARM64 Ampere A1 + Caddy automatic HTTPS + `CORS_ALLOWED_ORIGINS`) and Vercel PWA (`VITE_API_BASE_URL` + `vercel.json`) production deployment setup documented in [DEPLOY_ORACLE_VERCEL.md](DEPLOY_ORACLE_VERCEL.md).
