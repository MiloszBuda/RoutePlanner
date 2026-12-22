import type {
  ActivityType,
  ElevationPreference,
  SurfaceCategory,
  SurfaceKey,
  SurfacePreferences,
} from '../types/api';

export const DEFAULT_MAP_CENTER: [number, number] = [19.145, 51.919]; // Polska
export const DEFAULT_MAP_ZOOM = 5.8;
export const MIN_ROUTE_LENGTH_KM = 1;
export const MAX_ROUTE_LENGTH_KM = 400;

const REGION_LABELS_PL: Record<string, string> = {
  poland: 'Polska',
  podkarpackie: 'Podkarpackie',
  dolnoslaskie: 'Dolnośląskie',
  'kujawsko-pomorskie': 'Kujawsko-pomorskie',
  lubelskie: 'Lubelskie',
  lubuskie: 'Lubuskie',
  lodzkie: 'Łódzkie',
  malopolskie: 'Małopolskie',
  mazowieckie: 'Mazowieckie',
  opolskie: 'Opolskie',
  podlaskie: 'Podlaskie',
  pomorskie: 'Pomorskie',
  slaskie: 'Śląskie',
  swietokrzyskie: 'Świętokrzyskie',
  'warminsko-mazurskie': 'Warmińsko-mazurskie',
  wielkopolskie: 'Wielkopolskie',
  zachodniopomorskie: 'Zachodniopomorskie',
};

export function formatRegionLabel(region?: string | null): string | null {
  if (!region) return null;
  const trimmed = region.trim();
  if (!trimmed) return null;
  const key = trimmed.toLowerCase();
  if (REGION_LABELS_PL[key]) return REGION_LABELS_PL[key];
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
}

export interface ActivityPreset {
  id: ActivityType;
  label: string;
  shortDesc: string;
  defaultLengthKm: number;
  surfaces: SurfacePreferences;
  avoidBusyRoads: boolean;
}

export const ACTIVITY_PRESETS: Record<ActivityType, ActivityPreset> = {
  ROAD: {
    id: 'ROAD',
    label: 'Szosa',
    shortDesc: 'Gładki asfalt, spokojne drogi',
    defaultLengthKm: 40,
    surfaces: {
      asphalt: 'PREFER',
      paving: 'ALLOW',
      compactedGravel: 'AVOID',
      looseGravel: 'AVOID',
      dirtForest: 'AVOID',
    },
    avoidBusyRoads: true,
  },
  GRAVEL: {
    id: 'GRAVEL',
    label: 'Gravel',
    shortDesc: 'Szutry i boczne asfalty',
    defaultLengthKm: 35,
    surfaces: {
      asphalt: 'ALLOW',
      paving: 'ALLOW',
      compactedGravel: 'PREFER',
      looseGravel: 'ALLOW',
      dirtForest: 'ALLOW',
    },
    avoidBusyRoads: true,
  },
  MTB: {
    id: 'MTB',
    label: 'MTB',
    shortDesc: 'Lasy, ścieżki i teren',
    defaultLengthKm: 25,
    surfaces: {
      asphalt: 'AVOID',
      paving: 'ALLOW',
      compactedGravel: 'PREFER',
      looseGravel: 'PREFER',
      dirtForest: 'PREFER',
    },
    avoidBusyRoads: true,
  },
  RUN: {
    id: 'RUN',
    label: 'Bieg',
    shortDesc: 'Parki, szutry i chodniki',
    defaultLengthKm: 10,
    surfaces: {
      asphalt: 'ALLOW',
      paving: 'ALLOW',
      compactedGravel: 'PREFER',
      looseGravel: 'ALLOW',
      dirtForest: 'PREFER',
    },
    avoidBusyRoads: true,
  },
  WALK: {
    id: 'WALK',
    label: 'Spacer',
    shortDesc: 'Spokojne ścieżki i alejki',
    defaultLengthKm: 6,
    surfaces: {
      asphalt: 'ALLOW',
      paving: 'PREFER',
      compactedGravel: 'PREFER',
      looseGravel: 'ALLOW',
      dirtForest: 'PREFER',
    },
    avoidBusyRoads: true,
  },
};

export const ACTIVITY_LIST: ActivityPreset[] = [
  ACTIVITY_PRESETS.ROAD,
  ACTIVITY_PRESETS.GRAVEL,
  ACTIVITY_PRESETS.MTB,
  ACTIVITY_PRESETS.RUN,
  ACTIVITY_PRESETS.WALK,
];

export interface SurfaceMeta {
  category: SurfaceCategory;
  key: SurfaceKey | 'unknown';
  label: string;
  shortLabel: string;
  color: string;
  bgClass: string;
  dashed?: boolean;
}

export const SURFACE_META: Record<SurfaceCategory, SurfaceMeta> = {
  ASPHALT: {
    category: 'ASPHALT',
    key: 'asphalt',
    label: 'Asfalt / beton',
    shortLabel: 'Asfalt',
    color: '#2563eb', // crisp cobalt/slate-blue
    bgClass: 'bg-blue-600',
  },
  PAVING: {
    category: 'PAVING',
    key: 'paving',
    label: 'Kostka / bruk',
    shortLabel: 'Kostka',
    color: '#9333ea', // purple
    bgClass: 'bg-purple-600',
  },
  COMPACTED_GRAVEL: {
    category: 'COMPACTED_GRAVEL',
    key: 'compactedGravel',
    label: 'Utwardzony szuter',
    shortLabel: 'Szuter utw.',
    color: '#d97706', // amber
    bgClass: 'bg-amber-600',
  },
  LOOSE_GRAVEL: {
    category: 'LOOSE_GRAVEL',
    key: 'looseGravel',
    label: 'Luźny szuter',
    shortLabel: 'Luźny szuter',
    color: '#ea580c', // orange
    bgClass: 'bg-orange-600',
  },
  DIRT_FOREST: {
    category: 'DIRT_FOREST',
    key: 'dirtForest',
    label: 'Grunt / las',
    shortLabel: 'Grunt/las',
    color: '#059669', // outdoor emerald
    bgClass: 'bg-emerald-600',
  },
  UNKNOWN: {
    category: 'UNKNOWN',
    key: 'unknown',
    label: 'Nieznana',
    shortLabel: 'Nieznana',
    color: '#64748b', // slate gray (dashed on map)
    bgClass: 'bg-slate-500',
    dashed: true,
  },
};

export const SURFACE_FILTER_ROWS: Array<{
  key: SurfaceKey;
  category: SurfaceCategory;
  label: string;
  color: string;
}> = [
  { key: 'asphalt', category: 'ASPHALT', label: 'Asfalt/beton', color: SURFACE_META.ASPHALT.color },
  { key: 'paving', category: 'PAVING', label: 'Kostka/bruk', color: SURFACE_META.PAVING.color },
  {
    key: 'compactedGravel',
    category: 'COMPACTED_GRAVEL',
    label: 'Utwardzony szuter',
    color: SURFACE_META.COMPACTED_GRAVEL.color,
  },
  {
    key: 'looseGravel',
    category: 'LOOSE_GRAVEL',
    label: 'Luźny szuter',
    color: SURFACE_META.LOOSE_GRAVEL.color,
  },
  {
    key: 'dirtForest',
    category: 'DIRT_FOREST',
    label: 'Grunt/las',
    color: SURFACE_META.DIRT_FOREST.color,
  },
];

export const SURFACE_CATEGORY_ORDER: SurfaceCategory[] = [
  'ASPHALT',
  'PAVING',
  'COMPACTED_GRAVEL',
  'LOOSE_GRAVEL',
  'DIRT_FOREST',
  'UNKNOWN',
];

export const ELEVATION_OPTIONS: Array<{ value: ElevationPreference; label: string }> = [
  { value: 'ANY', label: 'Dowolny' },
  { value: 'FLAT', label: 'Płasko' },
  { value: 'HILLY', label: 'Pagórkowato' },
];

export function cloneSurfacePreferences(surfaces: SurfacePreferences): SurfacePreferences {
  return { ...surfaces };
}

export function getDefaultSurfacesForActivity(activity: ActivityType): SurfacePreferences {
  return cloneSurfacePreferences(ACTIVITY_PRESETS[activity].surfaces);
}
