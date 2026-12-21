import type { EffectiveLoopMode, RouteRequest, RouteResponse } from '../types/api';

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
    return parsed
      .filter((item): item is RouteHistoryEntry => {
        if (!item || typeof item.id !== 'string' || typeof item.createdAt !== 'string') {
          return false;
        }
        if (!item.request?.start) return false;
        const mode = item.request.mode ?? 'ONE_WAY';
        return mode === 'LOOP' || Boolean(item.request.target);
      })
      .map((item) => ({
        ...item,
        targetLabel: item.targetLabel ?? null,
        request: {
          ...item.request,
          mode: item.request.mode ?? 'ONE_WAY',
          target: item.request.target ?? null,
        },
      }))
      .slice(0, MAX_HISTORY_ITEMS);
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
    // Ignore storage quota errors cleanly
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
