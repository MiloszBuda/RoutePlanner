export interface LatLng {
  lat: number;
  lng: number;
}

export interface BoundingBox {
  minLat: number;
  minLng: number;
  maxLat: number;
  maxLng: number;
}

export interface HealthResponse {
  status: string;
  region: string;
  osmFile: string;
  bbox: BoundingBox;
  profiles: string[];
  elevationEnabled: boolean;
}

export interface GeocodeResult {
  name: string;
  label: string;
  lat: number;
  lng: number;
  type: string;
}

export interface GeocodeResponse {
  results: GeocodeResult[];
}

export type RouteMode = 'ONE_WAY' | 'LOOP';
export type EffectiveLoopMode = 'VIA_TARGET' | 'DIRECTION_ONLY' | 'FREE_LOOP';
export type TolerancePct = 5 | 10;
export type ActivityType = 'ROAD' | 'GRAVEL' | 'MTB' | 'RUN' | 'WALK';
export type SurfacePreference = 'ALLOW' | 'PREFER' | 'AVOID';
export type SurfaceMode = 'PREFER' | 'STRICT';
export type ElevationPreference = 'ANY' | 'FLAT' | 'HILLY';

export type SurfaceKey =
  | 'asphalt'
  | 'paving'
  | 'compactedGravel'
  | 'looseGravel'
  | 'dirtForest';

export interface SurfacePreferences {
  asphalt: SurfacePreference;
  paving: SurfacePreference;
  compactedGravel: SurfacePreference;
  looseGravel: SurfacePreference;
  dirtForest: SurfacePreference;
}

export type SurfaceCategory =
  | 'ASPHALT'
  | 'PAVING'
  | 'COMPACTED_GRAVEL'
  | 'LOOSE_GRAVEL'
  | 'DIRT_FOREST'
  | 'UNKNOWN';

export interface RouteRequest {
  start: LatLng;
  target: LatLng | null;
  mode: RouteMode;
  lengthKm: number;
  tolerancePct: TolerancePct;
  activity: ActivityType;
  surfaces: SurfacePreferences;
  surfaceMode: SurfaceMode;
  avoidBusyRoads: boolean;
  elevationPreference: ElevationPreference;
  seed?: number;
}

export interface SurfaceBreakdown {
  asphalt: number;
  paving: number;
  compactedGravel: number;
  looseGravel: number;
  dirtForest: number;
  unknown: number;
  estimatedPct: number;
}

export type WarningCode =
  | 'SHORTEST_ROUTE_LONGER_THAN_REQUESTED'
  | 'OUT_OF_TOLERANCE'
  | 'HIGH_BACKTRACKING'
  | 'HIGH_UNKNOWN_SURFACE'
  | 'ELEVATION_UNAVAILABLE'
  | 'TARGET_USED_AS_DIRECTION'
  | 'HIGH_OVERLAP'
  | (string & {});

export interface WarningItem {
  code: WarningCode;
  message: string;
}

export interface RouteGeometry {
  type: 'LineString';
  /** Each tuple is [lng, lat, ele?] */
  coordinates: Array<[number, number, number?]>;
}

export interface RouteSegment {
  fromIdx: number;
  toIdx: number;
  surfaceCategory: SurfaceCategory;
  surfaceEstimated: boolean;
  roadClass: string;
  avgSlopePct: number;
  distanceM: number;
}

export interface RouteVariant {
  id: string;
  rank: number;
  score: number;
  distanceKm: number;
  distanceErrorPct: number;
  estimatedTimeMin: number;
  elevationGainM: number;
  elevationLossM: number;
  backtrackPct: number;
  overlapPct: number;
  turnaroundPoint: LatLng | null;
  withinTolerance: boolean;
  surfaceBreakdown: SurfaceBreakdown;
  warnings: WarningItem[];
  geometry: RouteGeometry;
  segments: RouteSegment[];
}

export interface RouteResponse {
  seed: number;
  mode: RouteMode;
  effectiveLoopMode: EffectiveLoopMode | null;
  shortestDirectKm: number | null;
  computeTimeMs: number;
  routes: RouteVariant[];
}

export interface ApiErrorBody {
  error?: string;
  message?: string;
}

export interface LocationPoint {
  lat: number;
  lng: number;
  label: string;
}

export type ActivePinMode = 'start' | 'target' | null;

export interface HoverRoutePoint {
  lng: number;
  lat: number;
  distanceKm: number;
  elevationM: number;
  slopePct: number;
  surfaceCategory: SurfaceCategory;
  surfaceEstimated: boolean;
}
