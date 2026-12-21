import {
  getDefaultSurfacesForActivity,
  MAX_ROUTE_LENGTH_KM,
  MIN_ROUTE_LENGTH_KM,
} from '../constants/presets';
import type {
  ActivityType,
  EffectiveLoopMode,
  ElevationPreference,
  LatLng,
  RouteMode,
  RouteRequest,
  RouteResponse,
  SurfaceMode,
  SurfacePreference,
  SurfacePreferences,
  TolerancePct,
} from '../types/api';
import { formatCoords } from './geometry';

export const HISTORY_STORAGE_KEY = 'routeplanner.history.v1';
export const MAX_HISTORY_ITEMS = 15;

export interface RouteHistoryEntry {
  id: string;
  createdAt: string;
  startLabel: string;
  targetLabel: string | null;
  request: RouteRequest;
  summary: {
    distanceKm: number;
    estimatedTimeMin: number;
    elevationGainM: number;
    routeCount: number;
    effectiveLoopMode?: EffectiveLoopMode | null;
    overlapPct?: number;
  };
}

const VALID_MODES: RouteMode[] = ['ONE_WAY', 'LOOP'];
const VALID_ACTIVITIES: ActivityType[] = ['ROAD', 'GRAVEL', 'MTB', 'RUN', 'WALK'];
const VALID_SURFACE_PREFS: SurfacePreference[] = ['ALLOW', 'PREFER', 'AVOID'];
const VALID_SURFACE_MODES: SurfaceMode[] = ['PREFER', 'STRICT'];
const VALID_ELEVATIONS: ElevationPreference[] = ['ANY', 'FLAT', 'HILLY'];
const VALID_LOOP_MODES: EffectiveLoopMode[] = ['VIA_TARGET', 'DIRECTION_ONLY', 'FREE_LOOP'];

function isValidLatLng(value: unknown): value is LatLng {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Record<string, unknown>;
  return (
    typeof candidate.lat === 'number' &&
    typeof candidate.lng === 'number' &&
    Number.isFinite(candidate.lat) &&
    Number.isFinite(candidate.lng) &&
    Math.abs(candidate.lat) <= 90 &&
    Math.abs(candidate.lng) <= 180
  );
}

function sanitizeSurfaces(raw: unknown, activity: ActivityType): SurfacePreferences {
  const defaults = getDefaultSurfacesForActivity(activity);
  if (!raw || typeof raw !== 'object') return defaults;
  const obj = raw as Record<string, unknown>;
  const pick = (key: keyof SurfacePreferences): SurfacePreference => {
    const val = obj[key];
    return typeof val === 'string' && VALID_SURFACE_PREFS.includes(val as SurfacePreference)
      ? (val as SurfacePreference)
      : defaults[key];
  };
  return {
    asphalt: pick('asphalt'),
    paving: pick('paving'),
    compactedGravel: pick('compactedGravel'),
    looseGravel: pick('looseGravel'),
    dirtForest: pick('dirtForest'),
  };
}

function sanitizeEntry(raw: unknown): RouteHistoryEntry | null {
  if (!raw || typeof raw !== 'object') return null;
  const item = raw as Record<string, unknown>;
  if (typeof item.id !== 'string' || !item.id.trim()) return null;
  if (typeof item.createdAt !== 'string' || !item.createdAt.trim()) return null;
  if (!item.request || typeof item.request !== 'object') return null;

  const req = item.request as Record<string, unknown>;
  if (!isValidLatLng(req.start)) return null;

  const modeRaw = req.mode === undefined ? 'ONE_WAY' : req.mode;
  if (typeof modeRaw !== 'string' || !VALID_MODES.includes(modeRaw as RouteMode)) return null;
  const mode = modeRaw as RouteMode;

  let target: LatLng | null = null;
  if (req.target !== null && req.target !== undefined) {
    if (!isValidLatLng(req.target)) return null;
    target = { lat: req.target.lat, lng: req.target.lng };
  }
  if (mode === 'ONE_WAY' && !target) return null;

  if (
    typeof req.activity !== 'string' ||
    !VALID_ACTIVITIES.includes(req.activity as ActivityType)
  ) {
    return null;
  }
  const activity = req.activity as ActivityType;

  if (
    typeof req.lengthKm !== 'number' ||
    !Number.isFinite(req.lengthKm) ||
    req.lengthKm < MIN_ROUTE_LENGTH_KM ||
    req.lengthKm > MAX_ROUTE_LENGTH_KM
  ) {
    return null;
  }

  const tolerancePct: TolerancePct = req.tolerancePct === 5 ? 5 : 10;
  const surfaceMode: SurfaceMode =
    typeof req.surfaceMode === 'string' && VALID_SURFACE_MODES.includes(req.surfaceMode as SurfaceMode)
      ? (req.surfaceMode as SurfaceMode)
      : 'PREFER';
  const avoidBusyRoads = typeof req.avoidBusyRoads === 'boolean' ? req.avoidBusyRoads : true;
  const elevationPreference: ElevationPreference =
    typeof req.elevationPreference === 'string' &&
    VALID_ELEVATIONS.includes(req.elevationPreference as ElevationPreference)
      ? (req.elevationPreference as ElevationPreference)
      : 'ANY';

  const seed =
    typeof req.seed === 'number' && Number.isSafeInteger(Math.trunc(req.seed))
      ? Math.trunc(req.seed)
      : undefined;

  if (!item.summary || typeof item.summary !== 'object') return null;
  const sum = item.summary as Record<string, unknown>;
  if (typeof sum.distanceKm !== 'number' || !Number.isFinite(sum.distanceKm)) return null;

  const estimatedTimeMin =
    typeof sum.estimatedTimeMin === 'number' && Number.isFinite(sum.estimatedTimeMin)
      ? sum.estimatedTimeMin
      : 0;
  const elevationGainM =
    typeof sum.elevationGainM === 'number' && Number.isFinite(sum.elevationGainM)
      ? sum.elevationGainM
      : 0;
  const routeCount =
    typeof sum.routeCount === 'number' && Number.isFinite(sum.routeCount) ? sum.routeCount : 1;

  const summary: RouteHistoryEntry['summary'] = {
    distanceKm: sum.distanceKm,
    estimatedTimeMin,
    elevationGainM,
    routeCount,
  };
  if (
    sum.effectiveLoopMode === null ||
    (typeof sum.effectiveLoopMode === 'string' &&
      VALID_LOOP_MODES.includes(sum.effectiveLoopMode as EffectiveLoopMode))
  ) {
    summary.effectiveLoopMode = sum.effectiveLoopMode as EffectiveLoopMode | null;
  }
  if (typeof sum.overlapPct === 'number' && Number.isFinite(sum.overlapPct)) {
    summary.overlapPct = sum.overlapPct;
  }

  const startLabel =
    typeof item.startLabel === 'string' && item.startLabel.trim()
      ? item.startLabel
      : formatCoords(req.start.lat, req.start.lng);
  const targetLabel =
    typeof item.targetLabel === 'string' && item.targetLabel.trim()
      ? item.targetLabel
      : target
        ? formatCoords(target.lat, target.lng)
        : null;

  return {
    id: item.id,
    createdAt: item.createdAt,
    startLabel,
    targetLabel,
    request: {
      start: { lat: req.start.lat, lng: req.start.lng },
      target,
      mode,
      lengthKm: req.lengthKm,
      tolerancePct,
      activity,
      surfaces: sanitizeSurfaces(req.surfaces, activity),
      surfaceMode,
      avoidBusyRoads,
      elevationPreference,
      ...(seed !== undefined ? { seed } : {}),
    },
    summary,
  };
}

function getStorage(storage?: Storage): Storage | null {
  if (storage) return storage;
  try {
    if (typeof window !== 'undefined' && window.localStorage) {
      return window.localStorage;
    }
  } catch {
    return null;
  }
  return null;
}

export function loadHistory(storage?: Storage): RouteHistoryEntry[] {
  const store = getStorage(storage);
  if (!store) return [];
  try {
    const raw = store.getItem(HISTORY_STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    const valid: RouteHistoryEntry[] = [];
    for (const item of parsed) {
      const sanitized = sanitizeEntry(item);
      if (sanitized) valid.push(sanitized);
      if (valid.length >= MAX_HISTORY_ITEMS) break;
    }
    return valid;
  } catch {
    return [];
  }
}

function persistHistory(entries: RouteHistoryEntry[], storage?: Storage): void {
  const store = getStorage(storage);
  if (!store) return;
  try {
    store.setItem(HISTORY_STORAGE_KEY, JSON.stringify(entries.slice(0, MAX_HISTORY_ITEMS)));
  } catch {
    // Ignore storage quota / private browsing errors cleanly
  }
}

function makeFingerprint(req: RouteRequest): string {
  return [
    req.mode ?? 'ONE_WAY',
    req.start.lat.toFixed(4),
    req.start.lng.toFixed(4),
    req.target ? req.target.lat.toFixed(4) : 'null',
    req.target ? req.target.lng.toFixed(4) : 'null',
    req.lengthKm,
    req.tolerancePct,
    req.activity,
    req.surfaceMode,
    req.avoidBusyRoads,
    req.elevationPreference,
    req.seed ?? '',
  ].join('|');
}

export function saveHistoryEntry(
  params: {
    startLabel: string;
    targetLabel: string | null;
    request: RouteRequest;
    response: RouteResponse;
  },
  storage?: Storage,
): RouteHistoryEntry[] {
  const top = params.response.routes[0];
  const entry: RouteHistoryEntry = {
    id: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
    createdAt: new Date().toISOString(),
    startLabel: params.startLabel,
    targetLabel: params.targetLabel,
    request: {
      ...params.request,
      seed: params.response.seed,
    },
    summary: {
      distanceKm: top ? top.distanceKm : params.request.lengthKm,
      estimatedTimeMin: top ? top.estimatedTimeMin : 0,
      elevationGainM: top ? top.elevationGainM : 0,
      routeCount: params.response.routes.length,
      effectiveLoopMode: params.response.effectiveLoopMode ?? null,
      overlapPct: top?.overlapPct,
    },
  };

  const existing = loadHistory(storage);
  const fp = makeFingerprint(entry.request);
  const deduped = existing.filter((item) => makeFingerprint(item.request) !== fp);
  const updated = [entry, ...deduped].slice(0, MAX_HISTORY_ITEMS);
  persistHistory(updated, storage);
  return updated;
}

export function removeHistoryEntry(id: string, storage?: Storage): RouteHistoryEntry[] {
  const updated = loadHistory(storage).filter((entry) => entry.id !== id);
  persistHistory(updated, storage);
  return updated;
}

export function clearHistory(storage?: Storage): RouteHistoryEntry[] {
  persistHistory([], storage);
  return [];
}
