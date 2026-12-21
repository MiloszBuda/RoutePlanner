import { beforeEach, describe, expect, it } from 'vitest';
import {
  clearHistory,
  HISTORY_STORAGE_KEY,
  loadHistory,
  MAX_HISTORY_ITEMS,
  removeHistoryEntry,
  saveHistoryEntry,
} from './localHistory';
import { getDefaultSurfacesForActivity } from '../constants/presets';
import type { EffectiveLoopMode, RouteMode, RouteRequest, RouteResponse } from '../types/api';

function makeRequest(seed: number, lengthKm = 25, mode: RouteMode = 'ONE_WAY'): RouteRequest {
  return {
    start: { lat: 50.0375, lng: 22.0047 },
    target: mode === 'LOOP' ? null : { lat: 50.0686, lng: 22.2294 },
    mode,
    lengthKm,
    tolerancePct: 10,
    activity: 'GRAVEL',
    surfaces: getDefaultSurfacesForActivity('GRAVEL'),
    surfaceMode: 'PREFER',
    avoidBusyRoads: true,
    elevationPreference: 'ANY',
    seed,
  };
}

function makeResponse(
  seed: number,
  distanceKm = 25.3,
  mode: RouteMode = 'ONE_WAY',
  effectiveLoopMode: EffectiveLoopMode | null = null,
): RouteResponse {
  return {
    seed,
    mode,
    effectiveLoopMode,
    shortestDirectKm: mode === 'LOOP' ? null : 17.5,
    computeTimeMs: 420,
    routes: [
      {
        id: 'route-1',
        rank: 1,
        score: 95,
        distanceKm,
        distanceErrorPct: 1.2,
        estimatedTimeMin: 76,
        elevationGainM: 185,
        elevationLossM: 170,
        backtrackPct: 1.5,
        overlapPct: mode === 'LOOP' ? 4.2 : 0,
        turnaroundPoint: mode === 'LOOP' ? { lat: 50.11, lng: 22.05 } : null,
        withinTolerance: true,
        surfaceBreakdown: {
          asphalt: 50,
          paving: 0,
          compactedGravel: 40,
          looseGravel: 10,
          dirtForest: 0,
          unknown: 0,
          estimatedPct: 5,
        },
        warnings: [],
        geometry: { type: 'LineString', coordinates: [] },
        segments: [],
      },
    ],
  };
}

describe('localHistory', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('saves, deduplicates, and caps history at 15 entries', () => {
    for (let i = 1; i <= 20; i++) {
      saveHistoryEntry({
        startLabel: `Start ${i}`,
        targetLabel: `Cel ${i}`,
        request: makeRequest(i, 20 + i),
        response: makeResponse(i, 20 + i),
      });
    }

    const items = loadHistory();
    expect(items).toHaveLength(MAX_HISTORY_ITEMS);
    expect(items[0].startLabel).toBe('Start 20');
    expect(items[items.length - 1].startLabel).toBe('Start 6');

    // Saving duplicate request moves it to top without increasing length
    const afterDup = saveHistoryEntry({
      startLabel: 'Start 10 (ponownie)',
      targetLabel: 'Cel 10',
      request: makeRequest(10, 30),
      response: makeResponse(10, 30),
    });
    expect(afterDup).toHaveLength(MAX_HISTORY_ITEMS);
    expect(afterDup[0].startLabel).toBe('Start 10 (ponownie)');
  });

  it('persists Phase 2 FREE_LOOP entries with null target and effectiveLoopMode', () => {
    const saved = saveHistoryEntry({
      startLabel: 'Rzeszów Rynek',
      targetLabel: null,
      request: makeRequest(42, 20, 'LOOP'),
      response: makeResponse(42, 20.1, 'LOOP', 'FREE_LOOP'),
    });

    expect(saved).toHaveLength(1);
    const loaded = loadHistory();
    expect(loaded).toHaveLength(1);
    expect(loaded[0].request.mode).toBe('LOOP');
    expect(loaded[0].request.target).toBeNull();
    expect(loaded[0].targetLabel).toBeNull();
    expect(loaded[0].summary.effectiveLoopMode).toBe('FREE_LOOP');
    expect(loaded[0].summary.overlapPct).toBeCloseTo(4.2, 1);
  });

  it('remains backwards-compatible with Phase 1 history entries missing Phase 2 fields', () => {
    const legacyEntry = [
      {
        id: 'legacy-1',
        createdAt: '2026-05-01T10:00:00.000Z',
        startLabel: 'Rzeszów',
        targetLabel: 'Łańcut',
        request: {
          start: { lat: 50.0375, lng: 22.0047 },
          target: { lat: 50.0686, lng: 22.2294 },
          mode: 'ONE_WAY',
          lengthKm: 28,
          tolerancePct: 10,
          activity: 'ROAD',
          surfaces: getDefaultSurfacesForActivity('ROAD'),
          surfaceMode: 'PREFER',
          avoidBusyRoads: true,
          elevationPreference: 'ANY',
          seed: 123,
        },
        summary: {
          distanceKm: 27.6,
          estimatedTimeMin: 68,
          elevationGainM: 140,
          routeCount: 3,
        },
      },
    ];
    window.localStorage.setItem(HISTORY_STORAGE_KEY, JSON.stringify(legacyEntry));

    const loaded = loadHistory();
    expect(loaded).toHaveLength(1);
    expect(loaded[0].request.mode).toBe('ONE_WAY');
    expect(loaded[0].targetLabel).toBe('Łańcut');
    expect(loaded[0].summary.effectiveLoopMode).toBeUndefined();
  });

  it('supports removing individual items and clearing all', () => {
    const saved = saveHistoryEntry({
      startLabel: 'Rzeszów',
      targetLabel: 'Łańcut',
      request: makeRequest(1),
      response: makeResponse(1),
    });
    expect(saved).toHaveLength(1);

    const afterRemove = removeHistoryEntry(saved[0].id);
    expect(afterRemove).toHaveLength(0);

    saveHistoryEntry({
      startLabel: 'Rzeszów',
      targetLabel: 'Tyczyn',
      request: makeRequest(2),
      response: makeResponse(2),
    });
    expect(clearHistory()).toHaveLength(0);
    expect(loadHistory()).toEqual([]);
  });

  it('recovers cleanly from corrupted localStorage JSON and drops partial/malformed entries', () => {
    window.localStorage.setItem(HISTORY_STORAGE_KEY, '{invalid-json');
    expect(loadHistory()).toEqual([]);

    const mixedEntries = [
      // Missing numeric lat/lng -> must be rejected
      {
        id: 'bad-coords',
        createdAt: '2026-05-01T10:00:00.000Z',
        startLabel: 'Bad',
        targetLabel: 'Bad2',
        request: {
          start: { lat: 'not-a-number', lng: 22.0 },
          target: { lat: 50.1, lng: 22.1 },
          mode: 'ONE_WAY',
          lengthKm: 20,
          activity: 'ROAD',
        },
        summary: { distanceKm: 20, estimatedTimeMin: 60, elevationGainM: 100, routeCount: 1 },
      },
      // Missing summary.distanceKm -> must be rejected
      {
        id: 'bad-summary',
        createdAt: '2026-05-01T10:00:00.000Z',
        startLabel: 'BadSum',
        targetLabel: null,
        request: {
          start: { lat: 50.0, lng: 22.0 },
          target: null,
          mode: 'LOOP',
          lengthKm: 15,
          activity: 'RUN',
        },
        summary: { estimatedTimeMin: 60 },
      },
      // Valid entry missing surfaces -> must be sanitized with activity defaults
      {
        id: 'valid-sanitized',
        createdAt: '2026-05-01T10:00:00.000Z',
        startLabel: 'Rzeszów',
        targetLabel: null,
        request: {
          start: { lat: 50.0375, lng: 22.0047 },
          target: null,
          mode: 'LOOP',
          lengthKm: 12,
          activity: 'ROAD',
        },
        summary: { distanceKm: 12.1, estimatedTimeMin: 35, elevationGainM: 90, routeCount: 3 },
      },
    ];
    window.localStorage.setItem(HISTORY_STORAGE_KEY, JSON.stringify(mixedEntries));

    const loaded = loadHistory();
    expect(loaded).toHaveLength(1);
    expect(loaded[0].id).toBe('valid-sanitized');
    expect(loaded[0].request.surfaces).toEqual(getDefaultSurfacesForActivity('ROAD'));
    expect(loaded[0].request.tolerancePct).toBe(10);
    expect(loaded[0].request.surfaceMode).toBe('PREFER');
  });
});
