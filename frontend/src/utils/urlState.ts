import type {
  ActivityType,
  ElevationPreference,
  LocationPoint,
  RouteMode,
  SurfaceMode,
  SurfacePreference,
  SurfacePreferences,
  TolerancePct,
} from '../types/api';
import {
  getDefaultSurfacesForActivity,
  MAX_ROUTE_LENGTH_KM,
  MIN_ROUTE_LENGTH_KM,
} from '../constants/presets';

export interface ShareableRouteState {
  mode: RouteMode;
  start: LocationPoint | null;
  target: LocationPoint | null;
  lengthKm: number;
  tolerancePct: TolerancePct;
  activity: ActivityType;
  surfaces: SurfacePreferences;
  surfaceMode: SurfaceMode;
  avoidBusyRoads: boolean;
  elevationPreference: ElevationPreference;
  seed?: number;
}

const VALID_MODES: RouteMode[] = ['ONE_WAY', 'LOOP'];
const VALID_ACTIVITIES: ActivityType[] = ['ROAD', 'GRAVEL', 'MTB', 'RUN', 'WALK'];
const VALID_SURFACE_MODES: SurfaceMode[] = ['PREFER', 'STRICT'];
const VALID_ELEVATION: ElevationPreference[] = ['ANY', 'FLAT', 'HILLY'];

const PREF_TO_CODE: Record<SurfacePreference, string> = {
  ALLOW: 'a',
  PREFER: 'p',
  AVOID: 'x',
};

const CODE_TO_PREF: Record<string, SurfacePreference> = {
  a: 'ALLOW',
  p: 'PREFER',
  x: 'AVOID',
};

const SURFACE_KEYS: Array<keyof SurfacePreferences> = [
  'asphalt',
  'paving',
  'compactedGravel',
  'looseGravel',
  'dirtForest',
];

export function encodeSurfaces(surfaces: SurfacePreferences): string {
  return SURFACE_KEYS.map((key) => PREF_TO_CODE[surfaces[key]] ?? 'a').join('');
}

export function decodeSurfaces(
  code: string | null,
  fallback: SurfacePreferences,
): SurfacePreferences {
  if (!code || code.length !== SURFACE_KEYS.length) {
    return { ...fallback };
  }
  const result = { ...fallback };
  for (let i = 0; i < SURFACE_KEYS.length; i++) {
    const mapped = CODE_TO_PREF[code[i]];
    if (!mapped) return { ...fallback };
    result[SURFACE_KEYS[i]] = mapped;
  }
  return result;
}

export function serializeRouteParams(state: ShareableRouteState): string {
  const params = new URLSearchParams();

  params.set('mode', state.mode);

  if (state.start) {
    params.set('slat', state.start.lat.toFixed(5));
    params.set('slng', state.start.lng.toFixed(5));
    if (state.start.label) params.set('sname', state.start.label);
  }
  if (state.target) {
    params.set('tlat', state.target.lat.toFixed(5));
    params.set('tlng', state.target.lng.toFixed(5));
    if (state.target.label) params.set('tname', state.target.label);
  }

  params.set('len', String(state.lengthKm));
  params.set('tol', String(state.tolerancePct));
  params.set('act', state.activity);
  params.set('surf', encodeSurfaces(state.surfaces));
  params.set('smode', state.surfaceMode);
  params.set('busy', state.avoidBusyRoads ? '1' : '0');
  params.set('elev', state.elevationPreference);

  if (typeof state.seed === 'number' && Number.isSafeInteger(Math.trunc(state.seed))) {
    params.set('seed', String(Math.trunc(state.seed)));
  }

  return params.toString();
}

function parseFiniteNumber(value: string | null): number | null {
  if (value === null || value.trim() === '') return null;
  const n = Number(value);
  return Number.isFinite(n) ? n : null;
}

export interface ParsedUrlState {
  hasRouteParams: boolean;
  state: Partial<ShareableRouteState>;
}

export function parseRouteParams(search: string): ParsedUrlState {
  const params = new URLSearchParams(search);
  const state: Partial<ShareableRouteState> = {};

  const modeRaw = params.get('mode')?.toUpperCase() as RouteMode | undefined;
  const mode: RouteMode = modeRaw && VALID_MODES.includes(modeRaw) ? modeRaw : 'ONE_WAY';
  if (modeRaw && VALID_MODES.includes(modeRaw)) {
    state.mode = mode;
  }

  const actRaw = params.get('act')?.toUpperCase() as ActivityType | undefined;
  const activity: ActivityType =
    actRaw && VALID_ACTIVITIES.includes(actRaw) ? actRaw : 'GRAVEL';
  if (actRaw && VALID_ACTIVITIES.includes(actRaw)) {
    state.activity = activity;
  }

  const slat = parseFiniteNumber(params.get('slat'));
  const slng = parseFiniteNumber(params.get('slng'));
  if (slat !== null && slng !== null && Math.abs(slat) <= 90 && Math.abs(slng) <= 180) {
    state.start = {
      lat: slat,
      lng: slng,
      label: params.get('sname') || `${slat.toFixed(5)}, ${slng.toFixed(5)}`,
    };
  }

  const tlat = parseFiniteNumber(params.get('tlat'));
  const tlng = parseFiniteNumber(params.get('tlng'));
  if (tlat !== null && tlng !== null && Math.abs(tlat) <= 90 && Math.abs(tlng) <= 180) {
    state.target = {
      lat: tlat,
      lng: tlng,
      label: params.get('tname') || `${tlat.toFixed(5)}, ${tlng.toFixed(5)}`,
    };
  }

  const len = parseFiniteNumber(params.get('len'));
  if (len !== null && len >= MIN_ROUTE_LENGTH_KM && len <= MAX_ROUTE_LENGTH_KM) {
    state.lengthKm = len;
  }

  const tol = parseFiniteNumber(params.get('tol'));
  if (tol === 5 || tol === 10) {
    state.tolerancePct = tol;
  }

  const surfCode = params.get('surf');
  if (surfCode) {
    state.surfaces = decodeSurfaces(surfCode, getDefaultSurfacesForActivity(activity));
  } else if (state.activity) {
    state.surfaces = getDefaultSurfacesForActivity(state.activity);
  }

  const smodeRaw = params.get('smode')?.toUpperCase() as SurfaceMode | undefined;
  if (smodeRaw && VALID_SURFACE_MODES.includes(smodeRaw)) {
    state.surfaceMode = smodeRaw;
  }

  const busyRaw = params.get('busy');
  if (busyRaw === '1' || busyRaw === 'true') {
    state.avoidBusyRoads = true;
  } else if (busyRaw === '0' || busyRaw === 'false') {
    state.avoidBusyRoads = false;
  }

  const elevRaw = params.get('elev')?.toUpperCase() as ElevationPreference | undefined;
  if (elevRaw && VALID_ELEVATION.includes(elevRaw)) {
    state.elevationPreference = elevRaw;
  }

  const seed = parseFiniteNumber(params.get('seed'));
  if (seed !== null && Number.isSafeInteger(Math.trunc(seed))) {
    state.seed = Math.trunc(seed);
  }

  const hasRouteParams = Boolean(state.start && (mode === 'LOOP' || state.target));
  return { hasRouteParams, state };
}
