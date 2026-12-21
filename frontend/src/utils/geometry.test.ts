import { describe, expect, it } from 'vitest';
import {
  buildProfilePoints,
  buildSurfaceSegmentsGeoJson,
  formatDuration,
  formatKm,
  formatSignedPct,
  normalizeSurfaceBreakdown,
  sampleProfileAtDistance,
} from './geometry';
import type { RouteVariant } from '../types/api';

const mockRoute: RouteVariant = {
  id: 'route-1',
  rank: 1,
  score: 90,
  distanceKm: 10.5,
  distanceErrorPct: 2.3,
  estimatedTimeMin: 95,
  elevationGainM: 120,
  elevationLossM: 100,
  backtrackPct: 1.0,
  overlapPct: 0,
  turnaroundPoint: null,
  withinTolerance: true,
  surfaceBreakdown: {
    asphalt: 0.6,
    paving: 0.1,
    compactedGravel: 0.2,
    looseGravel: 0,
    dirtForest: 0.05,
    unknown: 0.05,
    estimatedPct: 0.15,
  },
  warnings: [],
  geometry: {
    type: 'LineString',
    coordinates: [
      [22.0, 50.0, 200],
      [22.01, 50.0, 220],
      [22.02, 50.0, 210],
    ],
  },
  segments: [
    {
      fromIdx: 0,
      toIdx: 1,
      surfaceCategory: 'ASPHALT',
      surfaceEstimated: false,
      roadClass: 'TERTIARY',
      avgSlopePct: 2.8,
      distanceM: 715,
    },
    {
      fromIdx: 1,
      toIdx: 2,
      surfaceCategory: 'UNKNOWN',
      surfaceEstimated: true,
      roadClass: 'TRACK',
      avgSlopePct: -1.4,
      distanceM: 715,
    },
  ],
};

describe('geometry utilities', () => {
  it('normalizes both 0..1 fractions and 0..100 percentages cleanly', () => {
    const fromFractions = normalizeSurfaceBreakdown(mockRoute.surfaceBreakdown);
    expect(fromFractions.asphalt).toBeCloseTo(60, 5);
    expect(fromFractions.estimatedPct).toBeCloseTo(15, 5);

    const fromPct = normalizeSurfaceBreakdown({
      asphalt: 75,
      paving: 0,
      compactedGravel: 25,
      looseGravel: 0,
      dirtForest: 0,
      unknown: 0,
      estimatedPct: 12,
    });
    expect(fromPct.asphalt).toBe(75);
    expect(fromPct.estimatedPct).toBe(12);
  });

  it('builds profile points and interpolates hover sample accurately', () => {
    const profile = buildProfilePoints(mockRoute);
    expect(profile).toHaveLength(3);
    expect(profile[0].distanceKm).toBe(0);
    expect(profile[2].distanceKm).toBeGreaterThan(1.2);

    const midKm = profile[1].distanceKm / 2;
    const sample = sampleProfileAtDistance(profile, midKm);
    expect(sample).not.toBeNull();
    expect(sample!.elevationM).toBeCloseTo(210, 1);
    expect(sample!.surfaceCategory).toBe('ASPHALT');
  });

  it('splits route into surface-colored GeoJSON features with dashed flag on UNKNOWN', () => {
    const fc = buildSurfaceSegmentsGeoJson(mockRoute);
    expect(fc.features).toHaveLength(2);
    expect(fc.features[0].properties.surfaceCategory).toBe('ASPHALT');
    expect(fc.features[0].properties.isDashed).toBe(false);
    expect(fc.features[1].properties.surfaceCategory).toBe('UNKNOWN');
    expect(fc.features[1].properties.isDashed).toBe(true);
  });

  it('builds continuous GeoJSON features for all 6 surface categories without losing any span', () => {
    const allCatsRoute: RouteVariant = {
      ...mockRoute,
      geometry: {
        type: 'LineString',
        coordinates: [
          [21.85, 50.12, 210],
          [21.86, 50.12, 212],
          [21.87, 50.12, 214],
          [21.88, 50.12, 216],
          [21.89, 50.12, 218],
          [21.9, 50.12, 220],
          [21.91, 50.12, 222],
        ],
      },
      segments: [
        { fromIdx: 0, toIdx: 1, surfaceCategory: 'ASPHALT', surfaceEstimated: false, roadClass: 'TERTIARY', avgSlopePct: 0, distanceM: 100 },
        { fromIdx: 1, toIdx: 2, surfaceCategory: 'PAVING', surfaceEstimated: false, roadClass: 'FOOTWAY', avgSlopePct: 0, distanceM: 100 },
        { fromIdx: 2, toIdx: 3, surfaceCategory: 'COMPACTED_GRAVEL', surfaceEstimated: false, roadClass: 'TRACK', avgSlopePct: 0, distanceM: 100 },
        { fromIdx: 3, toIdx: 4, surfaceCategory: 'LOOSE_GRAVEL', surfaceEstimated: false, roadClass: 'TRACK', avgSlopePct: 0, distanceM: 100 },
        { fromIdx: 4, toIdx: 5, surfaceCategory: 'DIRT_FOREST', surfaceEstimated: false, roadClass: 'PATH', avgSlopePct: 0, distanceM: 100 },
        { fromIdx: 5, toIdx: 6, surfaceCategory: 'UNKNOWN', surfaceEstimated: true, roadClass: 'OTHER', avgSlopePct: 0, distanceM: 100 },
      ],
    };

    const fc = buildSurfaceSegmentsGeoJson(allCatsRoute);
    expect(fc.features).toHaveLength(6);
    expect(fc.features.map((f) => f.properties.surfaceCategory)).toEqual([
      'ASPHALT',
      'PAVING',
      'COMPACTED_GRAVEL',
      'LOOSE_GRAVEL',
      'DIRT_FOREST',
      'UNKNOWN',
    ]);
    expect(fc.features.map((f) => f.properties.isDashed)).toEqual([
      false,
      false,
      false,
      false,
      false,
      true,
    ]);
    // Verify contiguous endpoint chaining across all 6 features
    for (let i = 1; i < fc.features.length; i++) {
      const prevCoords = fc.features[i - 1].geometry.coordinates;
      const curCoords = fc.features[i].geometry.coordinates;
      expect(curCoords[0]).toEqual(prevCoords[prevCoords.length - 1]);
    }
  });

  it('automatically fills leading, middle, and trailing segment gaps so map lines never break', () => {
    const gappyRoute: RouteVariant = {
      ...mockRoute,
      geometry: {
        type: 'LineString',
        coordinates: [
          [21.850, 50.128, 210],
          [21.852, 50.129, 211],
          [21.854, 50.130, 212],
          [21.856, 50.131, 213],
          [21.858, 50.132, 214],
          [21.860, 50.133, 215],
        ],
      },
      segments: [
        // Deliberately unsorted and missing [0..1], [2..4], [5..5]
        { fromIdx: 4, toIdx: 5, surfaceCategory: 'DIRT_FOREST', surfaceEstimated: false, roadClass: 'PATH', avgSlopePct: 0, distanceM: 200 },
        { fromIdx: 1, toIdx: 2, surfaceCategory: 'ASPHALT', surfaceEstimated: false, roadClass: 'RESIDENTIAL', avgSlopePct: 0, distanceM: 200 },
      ],
    };

    const fc = buildSurfaceSegmentsGeoJson(gappyRoute);
    expect(fc.features.map((f) => f.properties.surfaceCategory)).toEqual([
      'UNKNOWN',
      'ASPHALT',
      'UNKNOWN',
      'DIRT_FOREST',
    ]);
    expect(fc.features[0].geometry.coordinates[0]).toEqual([21.85, 50.128]);
    expect(
      fc.features[fc.features.length - 1].geometry.coordinates[
        fc.features[fc.features.length - 1].geometry.coordinates.length - 1
      ],
    ).toEqual([21.86, 50.133]);
    for (let i = 1; i < fc.features.length; i++) {
      const prevCoords = fc.features[i - 1].geometry.coordinates;
      const curCoords = fc.features[i].geometry.coordinates;
      expect(curCoords[0]).toEqual(prevCoords[prevCoords.length - 1]);
    }
  });

  it('formats Polish distance, signed percentage, and duration strings', () => {
    expect(formatKm(25.4)).toBe('25,4 km');
    expect(formatSignedPct(1.6)).toBe('+1,6%');
    expect(formatSignedPct(-2.0)).toBe('-2,0%');
    expect(formatDuration(45)).toBe('45 min');
    expect(formatDuration(95)).toBe('1 h 35 min');
    expect(formatDuration(120)).toBe('2 h');
  });
});
