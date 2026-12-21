import { describe, expect, it } from 'vitest';
import {
  decodeSurfaces,
  encodeSurfaces,
  parseRouteParams,
  serializeRouteParams,
  type ShareableRouteState,
} from './urlState';
import { getDefaultSurfacesForActivity } from '../constants/presets';

describe('urlState', () => {
  it('round-trips full ONE_WAY route parameters including surfaces and seed', () => {
    const original: ShareableRouteState = {
      mode: 'ONE_WAY',
      start: { lat: 50.0375, lng: 22.0047, label: 'Rzeszów Rynek' },
      target: { lat: 50.0686, lng: 22.2294, label: 'Łańcut' },
      lengthKm: 28,
      tolerancePct: 5,
      activity: 'MTB',
      surfaces: {
        asphalt: 'AVOID',
        paving: 'ALLOW',
        compactedGravel: 'PREFER',
        looseGravel: 'PREFER',
        dirtForest: 'PREFER',
      },
      surfaceMode: 'STRICT',
      avoidBusyRoads: true,
      elevationPreference: 'HILLY',
      seed: 421337,
    };

    const query = serializeRouteParams(original);
    const parsed = parseRouteParams(`?${query}`);

    expect(parsed.hasRouteParams).toBe(true);
    expect(parsed.state.mode).toBe('ONE_WAY');
    expect(parsed.state.start?.lat).toBeCloseTo(50.0375, 5);
    expect(parsed.state.start?.lng).toBeCloseTo(22.0047, 5);
    expect(parsed.state.start?.label).toBe('Rzeszów Rynek');
    expect(parsed.state.target?.label).toBe('Łańcut');
    expect(parsed.state.lengthKm).toBe(28);
    expect(parsed.state.tolerancePct).toBe(5);
    expect(parsed.state.activity).toBe('MTB');
    expect(parsed.state.surfaces).toEqual(original.surfaces);
    expect(parsed.state.surfaceMode).toBe('STRICT');
    expect(parsed.state.avoidBusyRoads).toBe(true);
    expect(parsed.state.elevationPreference).toBe('HILLY');
    expect(parsed.state.seed).toBe(421337);
  });

  it('round-trips FREE_LOOP URL without target (target=null) and marks hasRouteParams=true', () => {
    const original: ShareableRouteState = {
      mode: 'LOOP',
      start: { lat: 50.0375, lng: 22.0047, label: 'Rzeszów' },
      target: null,
      lengthKm: 20,
      tolerancePct: 10,
      activity: 'ROAD',
      surfaces: getDefaultSurfacesForActivity('ROAD'),
      surfaceMode: 'PREFER',
      avoidBusyRoads: true,
      elevationPreference: 'ANY',
      seed: 987654,
    };

    const query = serializeRouteParams(original);
    expect(query).toContain('mode=LOOP');
    expect(query).not.toContain('tlat=');
    expect(query).not.toContain('tlng=');

    const parsed = parseRouteParams(`?${query}`);
    expect(parsed.hasRouteParams).toBe(true);
    expect(parsed.state.mode).toBe('LOOP');
    expect(parsed.state.start?.label).toBe('Rzeszów');
    expect(parsed.state.target).toBeUndefined();
    expect(parsed.state.lengthKm).toBe(20);
    expect(parsed.state.seed).toBe(987654);
  });

  it('stays backwards-compatible with Phase 1 URLs that omit mode', () => {
    const parsed = parseRouteParams(
      '?slat=50.0375&slng=22.0047&tlat=50.0686&tlng=22.2294&len=28&act=GRAVEL&seed=555',
    );
    expect(parsed.hasRouteParams).toBe(true);
    expect(parsed.state.mode).toBeUndefined();
    expect(parsed.state.start?.lat).toBeCloseTo(50.0375, 5);
    expect(parsed.state.target?.lat).toBeCloseTo(50.0686, 5);
  });

  it('ignores invalid, out-of-bounds length, and unsafe integer seeds like 1e30', () => {
    const parsed = parseRouteParams(
      '?mode=INVALID&slat=abc&len=450&tol=99&act=FLYING&surf=zzz&seed=1e30',
    );
    expect(parsed.hasRouteParams).toBe(false);
    expect(parsed.state.mode).toBeUndefined();
    expect(parsed.state.start).toBeUndefined();
    expect(parsed.state.lengthKm).toBeUndefined();
    expect(parsed.state.tolerancePct).toBeUndefined();
    expect(parsed.state.activity).toBeUndefined();
    expect(parsed.state.seed).toBeUndefined();

    const maxValid = parseRouteParams('?len=400&seed=9007199254740991');
    expect(maxValid.state.lengthKm).toBe(400);
    expect(maxValid.state.seed).toBe(9007199254740991);
  });

  it('encodes and decodes 5-character surface codes reliably', () => {
    const roadSurfaces = getDefaultSurfacesForActivity('ROAD');
    const encoded = encodeSurfaces(roadSurfaces);
    expect(encoded).toBe('paxxx');
    expect(decodeSurfaces(encoded, getDefaultSurfacesForActivity('GRAVEL'))).toEqual(roadSurfaces);
    expect(decodeSurfaces('bad', roadSurfaces)).toEqual(roadSurfaces);
  });
});
