import type {
  HoverRoutePoint,
  RouteVariant,
  SurfaceBreakdown,
  SurfaceCategory,
} from '../types/api';

const EARTH_RADIUS_M = 6371000;

export function haversineMeters(
  lat1: number,
  lng1: number,
  lat2: number,
  lng2: number,
): number {
  const toRad = (deg: number) => (deg * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);
  const a =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  return EARTH_RADIUS_M * c;
}

export interface ProfilePoint {
  idx: number;
  lng: number;
  lat: number;
  distanceKm: number;
  elevationM: number;
  slopePct: number;
  surfaceCategory: SurfaceCategory;
  surfaceEstimated: boolean;
}

/**
 * Builds an array of distance/elevation/surface points along a RouteVariant
 * suitable for plotting the ElevationChart and synchronizing hover with MapView.
 */
export function buildProfilePoints(route: RouteVariant): ProfilePoint[] {
  const coords = route.geometry.coordinates;
  if (!coords || coords.length === 0) return [];

  const segments = [...(route.segments ?? [])].sort((a, b) => a.fromIdx - b.fromIdx);
  const points: ProfilePoint[] = [];
  let cumDistM = 0;
  let segCursor = 0;

  for (let i = 0; i < coords.length; i++) {
    const [lng, lat, eleRaw] = coords[i];
    if (i > 0) {
      const [prevLng, prevLat] = coords[i - 1];
      cumDistM += haversineMeters(prevLat, prevLng, lat, lng);
    }

    while (segCursor < segments.length - 1 && i > segments[segCursor].toIdx) {
      segCursor++;
    }
    const seg = segments[segCursor];
    const inSeg = seg && i >= seg.fromIdx && i <= seg.toIdx;

    const elevationM = typeof eleRaw === 'number' && Number.isFinite(eleRaw) ? eleRaw : 0;
    let slopePct = inSeg ? seg.avgSlopePct : 0;

    if (!inSeg && i > 0) {
      const [prevLng, prevLat, prevEleRaw] = coords[i - 1];
      const stepM = haversineMeters(prevLat, prevLng, lat, lng);
      const prevEle = typeof prevEleRaw === 'number' && Number.isFinite(prevEleRaw) ? prevEleRaw : elevationM;
      slopePct = stepM > 1 ? ((elevationM - prevEle) / stepM) * 100 : 0;
    }

    points.push({
      idx: i,
      lng,
      lat,
      distanceKm: cumDistM / 1000,
      elevationM,
      slopePct,
      surfaceCategory: inSeg ? seg.surfaceCategory : 'UNKNOWN',
      surfaceEstimated: inSeg ? seg.surfaceEstimated : true,
    });
  }

  return points;
}

/**
 * Finds the interpolated point along a profile at target distanceKm.
 */
export function sampleProfileAtDistance(
  points: ProfilePoint[],
  targetKm: number,
): HoverRoutePoint | null {
  if (points.length === 0) return null;
  if (targetKm <= points[0].distanceKm) {
    const p = points[0];
    return {
      lng: p.lng,
      lat: p.lat,
      distanceKm: p.distanceKm,
      elevationM: p.elevationM,
      slopePct: p.slopePct,
      surfaceCategory: p.surfaceCategory,
      surfaceEstimated: p.surfaceEstimated,
    };
  }
  const last = points[points.length - 1];
  if (targetKm >= last.distanceKm) {
    return {
      lng: last.lng,
      lat: last.lat,
      distanceKm: last.distanceKm,
      elevationM: last.elevationM,
      slopePct: last.slopePct,
      surfaceCategory: last.surfaceCategory,
      surfaceEstimated: last.surfaceEstimated,
    };
  }

  // Binary search for bracketing segment
  let lo = 0;
  let hi = points.length - 1;
  while (lo + 1 < hi) {
    const mid = (lo + hi) >> 1;
    if (points[mid].distanceKm <= targetKm) {
      lo = mid;
    } else {
      hi = mid;
    }
  }

  const a = points[lo];
  const b = points[hi];
  const span = b.distanceKm - a.distanceKm;
  const t = span > 1e-9 ? (targetKm - a.distanceKm) / span : 0;

  return {
    lng: a.lng + (b.lng - a.lng) * t,
    lat: a.lat + (b.lat - a.lat) * t,
    distanceKm: targetKm,
    elevationM: a.elevationM + (b.elevationM - a.elevationM) * t,
    slopePct: b.slopePct,
    surfaceCategory: b.surfaceCategory,
    surfaceEstimated: b.surfaceEstimated,
  };
}

export interface NormalizedSurfaceBreakdown {
  asphalt: number;
  paving: number;
  compactedGravel: number;
  looseGravel: number;
  dirtForest: number;
  unknown: number;
  estimatedPct: number;
}

/**
 * Normalizes breakdown values to 0..100 percentages regardless of whether
 * the backend returned fractions (0..1) or percentages (0..100).
 */
export function normalizeSurfaceBreakdown(raw: SurfaceBreakdown): NormalizedSurfaceBreakdown {
  const sum =
    (raw.asphalt || 0) +
    (raw.paving || 0) +
    (raw.compactedGravel || 0) +
    (raw.looseGravel || 0) +
    (raw.dirtForest || 0) +
    (raw.unknown || 0);

  const scale = sum > 0 && sum <= 1.05 ? 100 : 1;
  const estScale = raw.estimatedPct > 0 && raw.estimatedPct <= 1 && scale === 100 ? 100 : 1;

  return {
    asphalt: Math.max(0, (raw.asphalt || 0) * scale),
    paving: Math.max(0, (raw.paving || 0) * scale),
    compactedGravel: Math.max(0, (raw.compactedGravel || 0) * scale),
    looseGravel: Math.max(0, (raw.looseGravel || 0) * scale),
    dirtForest: Math.max(0, (raw.dirtForest || 0) * scale),
    unknown: Math.max(0, (raw.unknown || 0) * scale),
    estimatedPct: Math.min(100, Math.max(0, (raw.estimatedPct || 0) * estScale)),
  };
}

export interface SurfaceSegmentFeature {
  type: 'Feature';
  properties: {
    surfaceCategory: SurfaceCategory;
    surfaceEstimated: boolean;
    roadClass: string;
    avgSlopePct: number;
    distanceM: number;
    isDashed: boolean;
  };
  geometry: {
    type: 'LineString';
    coordinates: Array<[number, number]>;
  };
}

export interface SurfaceSegmentFeatureCollection {
  type: 'FeatureCollection';
  features: SurfaceSegmentFeature[];
}

/**
 * Splits a route into surface-colored GeoJSON LineString features for MapLibre.
 * Always guarantees 100% continuous coverage of 0..coords.length-1 without gaps,
 * filling any missing segment index ranges with UNKNOWN (dashed) fallback features.
 */
export function buildSurfaceSegmentsGeoJson(
  route: RouteVariant,
): SurfaceSegmentFeatureCollection {
  const coords = route.geometry.coordinates;
  if (!coords || coords.length < 2) {
    return { type: 'FeatureCollection', features: [] };
  }

  const lastIdx = coords.length - 1;
  const toLngLatSlice = (from: number, to: number): Array<[number, number]> =>
    coords.slice(from, to + 1).map<[number, number]>(([lng, lat]) => [lng, lat]);

  const makeFallbackFeature = (from: number, to: number): SurfaceSegmentFeature => ({
    type: 'Feature',
    properties: {
      surfaceCategory: 'UNKNOWN',
      surfaceEstimated: true,
      roadClass: 'OTHER',
      avgSlopePct: 0,
      distanceM: 0,
      isDashed: true,
    },
    geometry: {
      type: 'LineString',
      coordinates: toLngLatSlice(from, to),
    },
  });

  const normalizedSegments = (route.segments ?? [])
    .map((seg) => ({
      seg,
      startIdx: Math.max(0, Math.min(lastIdx, Math.trunc(seg.fromIdx))),
      endIdx: Math.max(0, Math.min(lastIdx, Math.trunc(seg.toIdx))),
    }))
    .filter((item) => item.endIdx > item.startIdx)
    .sort((a, b) => a.startIdx - b.startIdx || a.endIdx - b.endIdx);

  if (normalizedSegments.length === 0) {
    return {
      type: 'FeatureCollection',
      features: [
        {
          ...makeFallbackFeature(0, lastIdx),
          properties: {
            surfaceCategory: 'UNKNOWN',
            surfaceEstimated: true,
            roadClass: 'OTHER',
            avgSlopePct: 0,
            distanceM: route.distanceKm * 1000,
            isDashed: true,
          },
        },
      ],
    };
  }

  const features: SurfaceSegmentFeature[] = [];
  let coveredUntil = 0;

  for (const { seg, startIdx, endIdx } of normalizedSegments) {
    if (startIdx > coveredUntil) {
      features.push(makeFallbackFeature(coveredUntil, startIdx));
    }

    const slice = toLngLatSlice(startIdx, endIdx);
    if (slice.length >= 2) {
      features.push({
        type: 'Feature',
        properties: {
          surfaceCategory: seg.surfaceCategory,
          surfaceEstimated: seg.surfaceEstimated,
          roadClass: seg.roadClass,
          avgSlopePct: seg.avgSlopePct,
          distanceM: seg.distanceM,
          isDashed: seg.surfaceCategory === 'UNKNOWN',
        },
        geometry: {
          type: 'LineString',
          coordinates: slice,
        },
      });
    }

    coveredUntil = Math.max(coveredUntil, endIdx);
  }

  if (coveredUntil < lastIdx) {
    features.push(makeFallbackFeature(coveredUntil, lastIdx));
  }

  return { type: 'FeatureCollection', features };
}

/** Format numbers using Polish decimal comma */
export function formatKm(km: number): string {
  return `${km.toFixed(1).replace('.', ',')} km`;
}

export function formatSignedPct(pct: number): string {
  const sign = pct > 0 ? '+' : '';
  return `${sign}${pct.toFixed(1).replace('.', ',')}%`;
}

export function formatDuration(minutes: number): string {
  const rounded = Math.max(1, Math.round(minutes));
  const h = Math.floor(rounded / 60);
  const m = rounded % 60;
  if (h === 0) return `${m} min`;
  if (m === 0) return `${h} h`;
  return `${h} h ${m} min`;
}

export function formatCoords(lat: number, lng: number): string {
  return `${lat.toFixed(5)}, ${lng.toFixed(5)}`;
}
