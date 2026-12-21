import { describe, expect, it } from 'vitest';
import {
  buildGpxFilename,
  buildGpxTrackName,
  buildGpxXml,
  sanitizeFilename,
} from './gpxExport';
import type { RouteVariant } from '../types/api';

const sampleRoute: RouteVariant = {
  id: 'route-1',
  rank: 1,
  score: 92.5,
  distanceKm: 25.4,
  distanceErrorPct: 1.6,
  estimatedTimeMin: 78,
  elevationGainM: 215,
  elevationLossM: 190,
  backtrackPct: 2.1,
  overlapPct: 0,
  turnaroundPoint: null,
  withinTolerance: true,
  surfaceBreakdown: {
    asphalt: 60,
    paving: 5,
    compactedGravel: 25,
    looseGravel: 5,
    dirtForest: 5,
    unknown: 0,
    estimatedPct: 10,
  },
  warnings: [],
  geometry: {
    type: 'LineString',
    coordinates: [
      [22.0047, 50.0375, 205.4],
      [22.11, 50.052, 232.0],
      [22.2294, 50.0686, 218.2],
    ],
  },
  segments: [],
};

describe('gpxExport', () => {
  it('generates valid GPX 1.1 XML with coordinates, elevations, and XML-escaped names', () => {
    const xml = buildGpxXml(sampleRoute, {
      startLabel: 'Rzeszów <Rynek>',
      targetLabel: 'Łańcut & Zamek',
      activity: 'GRAVEL',
      generatedAt: new Date('2026-05-01T10:00:00.000Z'),
    });

    expect(xml).toContain('<?xml version="1.0" encoding="UTF-8"?>');
    expect(xml).toContain('<gpx version="1.1" creator="RoutePlanner"');
    expect(xml).toContain('Rzeszów &lt;Rynek&gt; -&gt; Łańcut &amp; Zamek');
    expect(xml).toContain('<trkpt lat="50.037500" lon="22.004700"><ele>205.4</ele></trkpt>');
    expect(xml).toContain('<trkpt lat="50.068600" lon="22.229400"><ele>218.2</ele></trkpt>');
    expect(xml).toContain('<time>2026-05-01T10:00:00.000Z</time>');
    expect(xml).toContain('<type>GRAVEL</type>');
  });

  it('formats loop GPX track name, filename, and overlap description', () => {
    const loopRoute: RouteVariant = {
      ...sampleRoute,
      distanceKm: 20.0,
      overlapPct: 6.4,
      turnaroundPoint: { lat: 50.1, lng: 22.05 },
    };

    const nameFree = buildGpxTrackName(loopRoute, {
      mode: 'LOOP',
      startLabel: 'Rzeszów Rynek',
      targetLabel: null,
      activity: 'ROAD',
    });
    expect(nameFree).toBe('Pętla (Szosa): Rzeszów Rynek (20.0 km, Wariant 1)');

    const nameVia = buildGpxTrackName(loopRoute, {
      mode: 'LOOP',
      startLabel: 'Rzeszów',
      targetLabel: 'Tyczyn',
      activity: 'GRAVEL',
    });
    expect(nameVia).toBe('Pętla (Gravel): Rzeszów ↺ Tyczyn (20.0 km, Wariant 1)');

    const filename = buildGpxFilename(loopRoute, {
      mode: 'LOOP',
      activity: 'ROAD',
    });
    expect(filename).toBe('routeplanner-petla-20-0km-road-w1.gpx');

    const xml = buildGpxXml(loopRoute, {
      mode: 'LOOP',
      startLabel: 'Rzeszów',
      targetLabel: null,
      activity: 'ROAD',
    });
    expect(xml).toContain('Powtórka: 6%');
  });

  it('handles coordinates without elevation cleanly', () => {
    const flatRoute: RouteVariant = {
      ...sampleRoute,
      geometry: {
        type: 'LineString',
        coordinates: [[22.0, 50.0]],
      },
    };
    const xml = buildGpxXml(flatRoute, { activity: 'ROAD' });
    expect(xml).toContain('<trkpt lat="50.000000" lon="22.000000" />');
    expect(xml).not.toContain('<ele>');
  });

  it('filters out NaN and out-of-range coordinates from exported GPX', () => {
    const dirtyRoute: RouteVariant = {
      ...sampleRoute,
      geometry: {
        type: 'LineString',
        coordinates: [
          [22.0047, 50.0375, 205.4],
          [Number.NaN, 50.04, 210],
          [22.1, 99.5, 215],
          [185, 50.05, 220],
          [22.2294, 50.0686, Number.NaN],
        ],
      },
    };
    const xml = buildGpxXml(dirtyRoute, { activity: 'ROAD' });
    expect(xml).toContain('<trkpt lat="50.037500" lon="22.004700"><ele>205.4</ele></trkpt>');
    expect(xml).toContain('<trkpt lat="50.068600" lon="22.229400" />');
    expect(xml).not.toContain('NaN');
    expect(xml).not.toContain('99.500000');
    expect(xml).not.toContain('185.000000');
  });

  it('builds readable Polish track names and ASCII-safe filenames', () => {
    const name = buildGpxTrackName(sampleRoute, {
      startLabel: 'Rzeszów',
      targetLabel: 'Łańcut',
      activity: 'ROAD',
    });
    expect(name).toBe('Szosa: Rzeszów -> Łańcut (25.4 km, Wariant 1)');
    expect(sanitizeFilename('Łańcut — Trasa Żółta 25.4 km')).toBe('lancut-trasa-zolta-25-4-km');
  });
});
