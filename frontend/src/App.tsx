import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertCircle,
  ChevronDown,
  ChevronUp,
  Compass,
  History,
  Map as MapIcon,
} from 'lucide-react';
import {
  ACTIVITY_PRESETS,
  DEFAULT_MAP_CENTER,
  getDefaultSurfacesForActivity,
} from './constants/presets';
import { ElevationChart } from './components/ElevationChart';
import { HistoryDrawer } from './components/HistoryDrawer';
import { MapView } from './components/MapView';
import { RouteForm } from './components/RouteForm';
import { VariantCards } from './components/VariantCards';
import { ApiError, computeRoutes, fetchHealth } from './services/api';
import type {
  ActivePinMode,
  ActivityType,
  ElevationPreference,
  HealthResponse,
  HoverRoutePoint,
  LatLng,
  LocationPoint,
  RouteMode,
  RouteRequest,
  RouteResponse,
  RouteVariant,
  SurfaceKey,
  SurfaceMode,
  SurfacePreference,
  SurfacePreferences,
  TolerancePct,
} from './types/api';
import { formatCoords } from './utils/geometry';
import { downloadRouteGpx } from './utils/gpxExport';
import {
  clearHistory,
  loadHistory,
  removeHistoryEntry,
  saveHistoryEntry,
  type RouteHistoryEntry,
} from './utils/localHistory';
import { parseRouteParams, serializeRouteParams } from './utils/urlState';

type SidebarTab = 'planner' | 'history';

interface ExecutedRouteMeta {
  mode: RouteMode;
  surfaceMode: SurfaceMode;
  activity: ActivityType;
  startLabel?: string;
  targetLabel?: string | null;
}

function randomSeed(): number {
  return Math.floor(Math.random() * 900_000_000) + 100_000;
}

export function App() {
  // Parse URL params once at mount
  const initialUrl = useMemo(() => parseRouteParams(window.location.search), []);

  const initialMode: RouteMode = initialUrl.state.mode ?? 'ONE_WAY';
  const initialActivity: ActivityType = initialUrl.state.activity ?? 'GRAVEL';

  const [health, setHealth] = useState<HealthResponse | null>(null);
  const [sidebarTab, setSidebarTab] = useState<SidebarTab>('planner');
  const [mobileSheetExpanded, setMobileSheetExpanded] = useState(true);

  const [mode, setMode] = useState<RouteMode>(initialMode);
  const [start, setStart] = useState<LocationPoint | null>(initialUrl.state.start ?? null);
  const [target, setTarget] = useState<LocationPoint | null>(initialUrl.state.target ?? null);
  const [activePinMode, setActivePinMode] = useState<ActivePinMode>(null);

  const [activity, setActivity] = useState<ActivityType>(initialActivity);
  const [lengthKm, setLengthKm] = useState<number>(
    initialUrl.state.lengthKm ?? ACTIVITY_PRESETS[initialActivity].defaultLengthKm,
  );
  const [tolerancePct, setTolerancePct] = useState<TolerancePct>(
    initialUrl.state.tolerancePct ?? 10,
  );
  const [surfaces, setSurfaces] = useState<SurfacePreferences>(
    initialUrl.state.surfaces ?? getDefaultSurfacesForActivity(initialActivity),
  );
  const [surfaceMode, setSurfaceMode] = useState<SurfaceMode>(
    initialUrl.state.surfaceMode ?? 'PREFER',
  );
  const [avoidBusyRoads, setAvoidBusyRoads] = useState<boolean>(
    initialUrl.state.avoidBusyRoads ?? ACTIVITY_PRESETS[initialActivity].avoidBusyRoads,
  );
  const [elevationPreference, setElevationPreference] = useState<ElevationPreference>(
    initialUrl.state.elevationPreference ?? 'ANY',
  );
  const [seed, setSeed] = useState<number | undefined>(initialUrl.state.seed);

  const [isLoading, setIsLoading] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [response, setResponse] = useState<RouteResponse | null>(null);
  const [executedMeta, setExecutedMeta] = useState<ExecutedRouteMeta | null>(null);
  const [selectedRouteId, setSelectedRouteId] = useState<string | null>(null);
  const [hoverPoint, setHoverPoint] = useState<HoverRoutePoint | null>(null);
  const [historyEntries, setHistoryEntries] = useState<RouteHistoryEntry[]>(() => loadHistory());

  const abortRef = useRef<AbortController | null>(null);
  const autoRanFromUrlRef = useRef(false);

  // Load backend health info (region, bbox, elevationEnabled)
  useEffect(() => {
    const controller = new AbortController();
    fetchHealth(controller.signal)
      .then((data) => setHealth(data))
      .catch(() => {
        // Backend may still be booting; UI remains usable
      });
    return () => controller.abort();
  }, []);

  const biasCenter: LatLng = useMemo(() => {
    if (start) return { lat: start.lat, lng: start.lng };
    if (health?.bbox) {
      return {
        lat: (health.bbox.minLat + health.bbox.maxLat) / 2,
        lng: (health.bbox.minLng + health.bbox.maxLng) / 2,
      };
    }
    return { lat: DEFAULT_MAP_CENTER[1], lng: DEFAULT_MAP_CENTER[0] };
  }, [start, health]);

  const syncUrl = useCallback(
    (overrides?: {
      mode?: RouteMode;
      start?: LocationPoint | null;
      target?: LocationPoint | null;
      lengthKm?: number;
      tolerancePct?: TolerancePct;
      activity?: ActivityType;
      surfaces?: SurfacePreferences;
      surfaceMode?: SurfaceMode;
      avoidBusyRoads?: boolean;
      elevationPreference?: ElevationPreference;
      seed?: number;
    }) => {
      const qs = serializeRouteParams({
        mode: overrides?.mode ?? mode,
        start: overrides?.start !== undefined ? overrides.start : start,
        target: overrides?.target !== undefined ? overrides.target : target,
        lengthKm: overrides?.lengthKm ?? lengthKm,
        tolerancePct: overrides?.tolerancePct ?? tolerancePct,
        activity: overrides?.activity ?? activity,
        surfaces: overrides?.surfaces ?? surfaces,
        surfaceMode: overrides?.surfaceMode ?? surfaceMode,
        avoidBusyRoads: overrides?.avoidBusyRoads ?? avoidBusyRoads,
        elevationPreference: overrides?.elevationPreference ?? elevationPreference,
        seed: overrides?.seed !== undefined ? overrides.seed : seed,
      });
      const nextUrl = qs ? `${window.location.pathname}?${qs}` : window.location.pathname;
      window.history.replaceState(null, '', nextUrl);
    },
    [
      mode,
      start,
      target,
      lengthKm,
      tolerancePct,
      activity,
      surfaces,
      surfaceMode,
      avoidBusyRoads,
      elevationPreference,
      seed,
    ],
  );

  const executeRouteQuery = useCallback(
    async (opts?: {
      mode?: RouteMode;
      start?: LocationPoint | null;
      target?: LocationPoint | null;
      lengthKm?: number;
      tolerancePct?: TolerancePct;
      activity?: ActivityType;
      surfaces?: SurfacePreferences;
      surfaceMode?: SurfaceMode;
      avoidBusyRoads?: boolean;
      elevationPreference?: ElevationPreference;
      seed?: number;
      saveToHistory?: boolean;
    }) => {
      const reqMode = opts?.mode ?? mode;
      const reqStart = opts?.start !== undefined ? opts.start : start;
      const reqTarget = opts?.target !== undefined ? opts.target : target;

      if (!reqStart || (reqMode === 'ONE_WAY' && !reqTarget)) {
        setErrorMsg(
          reqMode === 'LOOP'
            ? 'Wybierz punkt Start / Meta (A) na mapie lub w wyszukiwarce.'
            : 'Wybierz punkt Start (A) oraz Cel (B) na mapie lub w wyszukiwarce.',
        );
        return;
      }

      abortRef.current?.abort();
      const controller = new AbortController();
      abortRef.current = controller;

      const reqLength = opts?.lengthKm ?? lengthKm;
      const reqTol = opts?.tolerancePct ?? tolerancePct;
      const reqAct = opts?.activity ?? activity;
      const reqSurf = opts?.surfaces ?? surfaces;
      const reqSMode = opts?.surfaceMode ?? surfaceMode;
      const reqBusy = opts?.avoidBusyRoads ?? avoidBusyRoads;
      const reqElev = opts?.elevationPreference ?? elevationPreference;
      const reqSeed = opts?.seed !== undefined ? opts.seed : seed;

      const payload: RouteRequest = {
        start: { lat: reqStart.lat, lng: reqStart.lng },
        target: reqTarget ? { lat: reqTarget.lat, lng: reqTarget.lng } : null,
        mode: reqMode,
        lengthKm: reqLength,
        tolerancePct: reqTol,
        activity: reqAct,
        surfaces: reqSurf,
        surfaceMode: reqSMode,
        avoidBusyRoads: reqBusy,
        elevationPreference: reqElev,
        ...(typeof reqSeed === 'number' ? { seed: reqSeed } : {}),
      };

      setIsLoading(true);
      setErrorMsg(null);
      setHoverPoint(null);

      try {
        const res = await computeRoutes(payload, controller.signal);
        if (controller.signal.aborted || abortRef.current !== controller) return;

        setResponse(res);
        setExecutedMeta({
          mode: res.mode,
          surfaceMode: reqSMode,
          activity: reqAct,
          startLabel: reqStart.label,
          targetLabel: reqTarget ? reqTarget.label : null,
        });
        setSeed(res.seed);
        setSelectedRouteId(res.routes[0]?.id ?? null);

        syncUrl({
          mode: reqMode,
          start: reqStart,
          target: reqTarget,
          lengthKm: reqLength,
          tolerancePct: reqTol,
          activity: reqAct,
          surfaces: reqSurf,
          surfaceMode: reqSMode,
          avoidBusyRoads: reqBusy,
          elevationPreference: reqElev,
          seed: res.seed,
        });

        if (opts?.saveToHistory !== false && res.routes.length > 0) {
          const updated = saveHistoryEntry({
            startLabel: reqStart.label,
            targetLabel: reqTarget ? reqTarget.label : null,
            request: payload,
            response: res,
          });
          setHistoryEntries(updated);
        }
      } catch (err) {
        if (controller.signal.aborted || abortRef.current !== controller || (err as Error).name === 'AbortError') {
          return;
        }
        if (err instanceof ApiError) {
          setErrorMsg(err.message);
        } else if (typeof navigator !== 'undefined' && !navigator.onLine) {
          setErrorMsg('Brak połączenia z internetem. Sprawdź sieć i spróbuj ponownie.');
        } else {
          setErrorMsg(
            'Nie można połączyć z serwerem routingu. Sprawdź połączenie i spróbuj ponownie za chwilę.',
          );
        }
      } finally {
        if (abortRef.current === controller) {
          setIsLoading(false);
        }
      }
    },
    [
      mode,
      start,
      target,
      lengthKm,
      tolerancePct,
      activity,
      surfaces,
      surfaceMode,
      avoidBusyRoads,
      elevationPreference,
      seed,
      syncUrl,
    ],
  );

  // Auto-run route if shared URL contained valid Start (+ Target for ONE_WAY)
  useEffect(() => {
    if (autoRanFromUrlRef.current) return;
    if (
      initialUrl.hasRouteParams &&
      initialUrl.state.start &&
      (initialMode === 'LOOP' || initialUrl.state.target)
    ) {
      autoRanFromUrlRef.current = true;
      void executeRouteQuery({ saveToHistory: false });
    }
  }, [initialUrl, initialMode, executeRouteQuery]);

  const handleModeChange = (nextMode: RouteMode) => {
    if (nextMode === mode) return;
    abortRef.current?.abort();
    abortRef.current = null;
    setIsLoading(false);
    setMode(nextMode);
    setResponse(null);
    setExecutedMeta(null);
    setSelectedRouteId(null);
    setHoverPoint(null);
    setErrorMsg(null);
    setActivePinMode(null);
  };

  const handleActivePinModeChange = (nextPinMode: ActivePinMode) => {
    setActivePinMode(nextPinMode);
    // Auto-collapse mobile bottom sheet so user can see and tap the map cleanly
    if (nextPinMode !== null && typeof window !== 'undefined' && window.innerWidth < 1024) {
      setMobileSheetExpanded(false);
    }
  };

  const handleActivityChange = (nextAct: ActivityType) => {
    setActivity(nextAct);
    setSurfaces(getDefaultSurfacesForActivity(nextAct));
    setAvoidBusyRoads(ACTIVITY_PRESETS[nextAct].avoidBusyRoads);
  };

  const handleSurfacePrefChange = (key: SurfaceKey, pref: SurfacePreference) => {
    setSurfaces((prev) => ({ ...prev, [key]: pref }));
  };

  const handleMapClick = useCallback(
    (coords: LatLng) => {
      const point: LocationPoint = {
        lat: coords.lat,
        lng: coords.lng,
        label: formatCoords(coords.lat, coords.lng),
      };

      if (activePinMode === 'start') {
        setStart(point);
        const nextPin = mode === 'ONE_WAY' && !target ? 'target' : null;
        setActivePinMode(nextPin);
        if (nextPin === null && typeof window !== 'undefined' && window.innerWidth < 1024) {
          setMobileSheetExpanded(true);
        }
        return;
      }
      if (activePinMode === 'target') {
        setTarget(point);
        setActivePinMode(null);
        if (typeof window !== 'undefined' && window.innerWidth < 1024) {
          setMobileSheetExpanded(true);
        }
        return;
      }

      if (mode === 'LOOP') {
        // In LOOP mode, first click sets Start; when Start is already set, require
        // dragging A or clicking "Z mapy" to avoid accidental Target/Start overwrites.
        if (!start) {
          setStart(point);
        }
        return;
      }

      // Default ONE_WAY sequential click behavior: Start (A) -> Target (B) -> update Target
      if (!start) {
        setStart(point);
      } else {
        setTarget(point);
      }
    },
    [activePinMode, mode, start, target],
  );

  const handleStartDragEnd = useCallback((coords: LatLng) => {
    setStart({
      lat: coords.lat,
      lng: coords.lng,
      label: formatCoords(coords.lat, coords.lng),
    });
  }, []);

  const handleTargetDragEnd = useCallback((coords: LatLng) => {
    setTarget({
      lat: coords.lat,
      lng: coords.lng,
      label: formatCoords(coords.lat, coords.lng),
    });
  }, []);

  const handleSwapLocations = () => {
    setStart(target);
    setTarget(start);
  };

  const handleSubmit = (lengthKmOverride?: number) => {
    void executeRouteQuery(
      lengthKmOverride !== undefined ? { lengthKm: lengthKmOverride } : undefined,
    );
  };

  const handleShuffleVariants = () => {
    const nextSeed = randomSeed();
    setSeed(nextSeed);
    void executeRouteQuery({ seed: nextSeed });
  };

  const handleRetryWithPreferMode = () => {
    setSurfaceMode('PREFER');
    void executeRouteQuery({ surfaceMode: 'PREFER' });
  };

  const handleDownloadGpx = (route: RouteVariant) => {
    downloadRouteGpx(route, {
      mode: executedMeta?.mode ?? response?.mode ?? mode,
      effectiveLoopMode: response?.effectiveLoopMode ?? null,
      startLabel: executedMeta?.startLabel ?? start?.label,
      targetLabel: executedMeta ? executedMeta.targetLabel : (target?.label ?? null),
      activity: executedMeta?.activity ?? activity,
    });
  };

  const handleCopyShareLink = async (): Promise<boolean> => {
    syncUrl();
    const url = window.location.href;
    try {
      if (navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(url);
        return true;
      }
    } catch {
      // Fallback below
    }
    try {
      const el = document.createElement('textarea');
      el.value = url;
      el.style.position = 'fixed';
      el.style.opacity = '0';
      document.body.appendChild(el);
      el.select();
      document.execCommand('copy');
      document.body.removeChild(el);
      return true;
    } catch {
      return false;
    }
  };

  const handleLoadHistoryEntry = (entry: RouteHistoryEntry) => {
    const nextMode: RouteMode = entry.request.mode ?? 'ONE_WAY';
    const nextStart: LocationPoint = {
      lat: entry.request.start.lat,
      lng: entry.request.start.lng,
      label: entry.startLabel,
    };
    const nextTarget: LocationPoint | null = entry.request.target
      ? {
          lat: entry.request.target.lat,
          lng: entry.request.target.lng,
          label:
            entry.targetLabel ?? formatCoords(entry.request.target.lat, entry.request.target.lng),
        }
      : null;

    setActivePinMode(null);
    setHoverPoint(null);
    setResponse(null);
    setExecutedMeta(null);
    setSelectedRouteId(null);
    setMode(nextMode);
    setStart(nextStart);
    setTarget(nextTarget);
    setLengthKm(entry.request.lengthKm);
    setTolerancePct(entry.request.tolerancePct);
    setActivity(entry.request.activity);
    setSurfaces(entry.request.surfaces);
    setSurfaceMode(entry.request.surfaceMode);
    setAvoidBusyRoads(entry.request.avoidBusyRoads);
    setElevationPreference(entry.request.elevationPreference);
    setSeed(entry.request.seed);
    setSidebarTab('planner');

    void executeRouteQuery({
      mode: nextMode,
      start: nextStart,
      target: nextTarget,
      lengthKm: entry.request.lengthKm,
      tolerancePct: entry.request.tolerancePct,
      activity: entry.request.activity,
      surfaces: entry.request.surfaces,
      surfaceMode: entry.request.surfaceMode,
      avoidBusyRoads: entry.request.avoidBusyRoads,
      elevationPreference: entry.request.elevationPreference,
      seed: entry.request.seed,
      saveToHistory: false,
    });
  };

  const selectedRoute = useMemo(
    () =>
      response?.routes.find((r) => r.id === selectedRouteId) ?? response?.routes[0] ?? null,
    [response, selectedRouteId],
  );

  return (
    <div className="relative h-dvh w-screen overflow-hidden bg-slate-100">
      {/* Full-screen MapLibre canvas */}
      <div className="absolute inset-0">
        <MapView
          mode={mode}
          start={start}
          target={target}
          turnaroundPoint={selectedRoute?.turnaroundPoint ?? null}
          routes={response?.routes ?? []}
          selectedRouteId={selectedRoute?.id ?? null}
          hoverPoint={hoverPoint}
          activePinMode={activePinMode}
          mobileSheetExpanded={mobileSheetExpanded}
          regionBbox={health?.bbox}
          onMapClick={handleMapClick}
          onStartDragEnd={handleStartDragEnd}
          onTargetDragEnd={handleTargetDragEnd}
          onSelectRoute={(id) => {
            setSelectedRouteId(id);
            setHoverPoint(null);
          }}
        />
      </div>

      {/* Desktop Left Sidebar / Mobile Bottom Sheet */}
      <aside
        className={`fixed inset-x-0 bottom-0 z-20 flex flex-col rounded-t-2xl border-t border-slate-200/90 bg-slate-50/96 pb-[env(safe-area-inset-bottom)] shadow-2xl backdrop-blur-md transition-[height] duration-300 lg:inset-y-3 lg:right-auto lg:left-3 lg:h-[calc(100dvh-1.5rem)] lg:w-[420px] lg:rounded-2xl lg:border lg:pb-0 ${
          mobileSheetExpanded ? 'h-[72dvh]' : 'h-[68px]'
        }`}
      >
        {/* Mobile grab handle + toggle */}
        <button
          type="button"
          onClick={() => setMobileSheetExpanded((prev) => !prev)}
          className="flex w-full items-center justify-between px-4 py-2.5 lg:hidden"
          aria-label={mobileSheetExpanded ? 'Zwiń panel' : 'Rozwiń panel'}
        >
          <div className="flex items-center gap-2">
            <div className="flex h-8 w-8 items-center justify-center rounded-xl bg-slate-900 text-emerald-400">
              <Compass className="h-4 w-4" />
            </div>
            <div className="text-left">
              <div className="text-sm font-bold text-slate-900">RoutePlanner</div>
              <div className="text-[11px] text-slate-500">
                {selectedRoute
                  ? `Wybrana trasa: ${selectedRoute.distanceKm.toFixed(1).replace('.', ',')} km`
                  : 'Dotknij mapy lub zaplanuj trasę'}
              </div>
            </div>
          </div>
          <span className="rounded-lg bg-slate-200/80 p-1.5 text-slate-700">
            {mobileSheetExpanded ? (
              <ChevronDown className="h-4 w-4" />
            ) : (
              <ChevronUp className="h-4 w-4" />
            )}
          </span>
        </button>

        {/* Desktop Header */}
        <header className="hidden items-center justify-between border-b border-slate-200/80 bg-white/80 px-4 py-3 lg:flex lg:rounded-t-2xl">
          <div className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-slate-900 text-emerald-400 shadow-xs">
              <Compass className="h-5 w-5" />
            </div>
            <div>
              <h1 className="text-base font-extrabold tracking-tight text-slate-900 leading-tight">
                RoutePlanner
              </h1>
              <p className="text-[11px] font-medium text-slate-500">
                {health?.region
                  ? `Region: ${health.region.charAt(0).toUpperCase()}${health.region.slice(1)}`
                  : 'Planer tras rowerowych i biegowych'}
              </p>
            </div>
          </div>

          {/* Planner / History tab switcher */}
          <div className="inline-flex rounded-xl bg-slate-100 p-1 text-xs font-semibold">
            <button
              type="button"
              onClick={() => setSidebarTab('planner')}
              className={`inline-flex items-center gap-1 rounded-lg px-2.5 py-1 transition ${
                sidebarTab === 'planner'
                  ? 'bg-white text-slate-900 shadow-2xs'
                  : 'text-slate-500 hover:text-slate-800'
              }`}
            >
              <MapIcon className="h-3.5 w-3.5" />
              <span>Planer</span>
            </button>
            <button
              type="button"
              onClick={() => setSidebarTab('history')}
              className={`inline-flex items-center gap-1 rounded-lg px-2.5 py-1 transition ${
                sidebarTab === 'history'
                  ? 'bg-white text-slate-900 shadow-2xs'
                  : 'text-slate-500 hover:text-slate-800'
              }`}
            >
              <History className="h-3.5 w-3.5" />
              <span>Historia</span>
              {historyEntries.length > 0 && (
                <span className="rounded-full bg-emerald-100 px-1.5 text-[10px] font-bold text-emerald-800">
                  {historyEntries.length}
                </span>
              )}
            </button>
          </div>
        </header>

        {/* Mobile sub-tabs when expanded */}
        {mobileSheetExpanded && (
          <div className="flex items-center gap-1 border-b border-slate-200/80 px-4 pb-2 lg:hidden">
            <button
              type="button"
              onClick={() => setSidebarTab('planner')}
              className={`flex-1 rounded-lg py-1.5 text-xs font-semibold transition ${
                sidebarTab === 'planner'
                  ? 'bg-slate-900 text-white'
                  : 'bg-slate-100 text-slate-600'
              }`}
            >
              Planer trasy
            </button>
            <button
              type="button"
              onClick={() => setSidebarTab('history')}
              className={`flex-1 rounded-lg py-1.5 text-xs font-semibold transition ${
                sidebarTab === 'history'
                  ? 'bg-slate-900 text-white'
                  : 'bg-slate-100 text-slate-600'
              }`}
            >
              Ostatnie trasy ({historyEntries.length})
            </button>
          </div>
        )}

        {/* Scrollable Content */}
        <div
          className={`custom-scrollbar flex-1 space-y-4 overflow-y-auto px-4 py-4 ${
            mobileSheetExpanded ? 'block' : 'hidden lg:block'
          }`}
        >
          {sidebarTab === 'history' ? (
            <HistoryDrawer
              entries={historyEntries}
              onLoadEntry={handleLoadHistoryEntry}
              onRemoveEntry={(id) => setHistoryEntries(removeHistoryEntry(id))}
              onClearAll={() => setHistoryEntries(clearHistory())}
            />
          ) : (
            <>
              <RouteForm
                mode={mode}
                onModeChange={handleModeChange}
                start={start}
                target={target}
                onStartChange={setStart}
                onTargetChange={setTarget}
                onSwapLocations={handleSwapLocations}
                activePinMode={activePinMode}
                onActivePinModeChange={handleActivePinModeChange}
                lengthKm={lengthKm}
                onLengthKmChange={setLengthKm}
                tolerancePct={tolerancePct}
                onTolerancePctChange={setTolerancePct}
                activity={activity}
                onActivityChange={handleActivityChange}
                surfaces={surfaces}
                onSurfacePrefChange={handleSurfacePrefChange}
                surfaceMode={surfaceMode}
                onSurfaceModeChange={setSurfaceMode}
                avoidBusyRoads={avoidBusyRoads}
                onAvoidBusyRoadsChange={setAvoidBusyRoads}
                elevationPreference={elevationPreference}
                onElevationPreferenceChange={setElevationPreference}
                isLoading={isLoading}
                hasResults={Boolean(response?.routes.length)}
                onSubmit={handleSubmit}
                onShuffleVariants={handleShuffleVariants}
                biasCenter={biasCenter}
              />

              {errorMsg && (
                <div
                  role="alert"
                  className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs font-medium text-rose-800"
                >
                  <AlertCircle className="mt-0.5 h-4 w-4 shrink-0 text-rose-600" />
                  <span>{errorMsg}</span>
                </div>
              )}

              {selectedRoute && (
                <ElevationChart
                  route={selectedRoute}
                  elevationEnabled={health?.elevationEnabled ?? true}
                  onHoverPoint={setHoverPoint}
                />
              )}

              {response && response.routes.length > 0 && (
                <VariantCards
                  mode={response.mode}
                  effectiveLoopMode={response.effectiveLoopMode}
                  routes={response.routes}
                  selectedRouteId={selectedRoute?.id ?? null}
                  onSelectRoute={(id) => {
                    setSelectedRouteId(id);
                    setHoverPoint(null);
                  }}
                  surfaceMode={executedMeta?.surfaceMode ?? surfaceMode}
                  isLoading={isLoading}
                  onRetryWithPreferMode={handleRetryWithPreferMode}
                  onDownloadGpx={handleDownloadGpx}
                  onCopyShareLink={handleCopyShareLink}
                  computeTimeMs={response.computeTimeMs}
                  shortestDirectKm={response.shortestDirectKm}
                />
              )}
            </>
          )}
        </div>
      </aside>
    </div>
  );
}

export default App;
