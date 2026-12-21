import type { ActivityType, EffectiveLoopMode, RouteMode, RouteVariant } from '../types/api';
import { ACTIVITY_PRESETS } from '../constants/presets';

export interface GpxExportMeta {
  mode?: RouteMode;
  effectiveLoopMode?: EffectiveLoopMode | null;
  startLabel?: string;
  targetLabel?: string | null;
  activity: ActivityType;
  generatedAt?: Date;
}

function escapeXml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

export function sanitizeFilename(name: string): string {
  return name
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[łŁ]/g, (ch) => (ch === 'ł' ? 'l' : 'L'))
    .replace(/[^a-zA-Z0-9_-]+/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-|-$/g, '')
    .toLowerCase();
}

export function buildGpxTrackName(route: RouteVariant, meta: GpxExportMeta): string {
  const actLabel = ACTIVITY_PRESETS[meta.activity]?.label ?? meta.activity;
  const dist = `${route.distanceKm.toFixed(1)} km`;

  if (meta.mode === 'LOOP') {
    if (meta.startLabel && meta.targetLabel) {
      return `Pętla (${actLabel}): ${meta.startLabel} ↺ ${meta.targetLabel} (${dist}, Wariant ${route.rank})`;
    }
    if (meta.startLabel) {
      return `Pętla (${actLabel}): ${meta.startLabel} (${dist}, Wariant ${route.rank})`;
    }
    return `RoutePlanner Pętla ${actLabel} (${dist}, Wariant ${route.rank})`;
  }

  if (meta.startLabel && meta.targetLabel) {
    return `${actLabel}: ${meta.startLabel} -> ${meta.targetLabel} (${dist}, Wariant ${route.rank})`;
  }
  return `RoutePlanner ${actLabel} (${dist}, Wariant ${route.rank})`;
}

export function buildGpxFilename(route: RouteVariant, meta: GpxExportMeta): string {
  const distStr = `${route.distanceKm.toFixed(1)}km`;
  const rawBase =
    meta.mode === 'LOOP'
      ? `routeplanner-petla-${distStr}-${meta.activity}-w${route.rank}`
      : `routeplanner-${meta.activity}-${distStr}-w${route.rank}`;
  const base = sanitizeFilename(rawBase);
  return `${base || 'trasa'}.gpx`;
}

export function buildGpxXml(route: RouteVariant, meta: GpxExportMeta): string {
  const name = buildGpxTrackName(route, meta);
  const isoTime = (meta.generatedAt ?? new Date()).toISOString();
  const overlapPart =
    meta.mode === 'LOOP' ? ` | Powtórka: ${Math.round(route.overlapPct ?? 0)}%` : '';
  const desc = `Dystans: ${route.distanceKm.toFixed(2)} km | Przewyższenie: +${route.elevationGainM} m / -${route.elevationLossM} m | Czas szac.: ${route.estimatedTimeMin} min${overlapPart}`;

  const trkpts = (route.geometry.coordinates ?? [])
    .filter(
      ([lng, lat]) =>
        typeof lng === 'number' &&
        typeof lat === 'number' &&
        Number.isFinite(lng) &&
        Number.isFinite(lat) &&
        Math.abs(lat) <= 90 &&
        Math.abs(lng) <= 180,
    )
    .map(([lng, lat, ele]) => {
      const latStr = lat.toFixed(6);
      const lonStr = lng.toFixed(6);
      if (typeof ele === 'number' && Number.isFinite(ele)) {
        return `      <trkpt lat="${latStr}" lon="${lonStr}"><ele>${ele.toFixed(1)}</ele></trkpt>`;
      }
      return `      <trkpt lat="${latStr}" lon="${lonStr}" />`;
    })
    .join('\n');

  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    '<gpx version="1.1" creator="RoutePlanner" xmlns="http://www.topografix.com/GPX/1/1" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd">',
    '  <metadata>',
    `    <name>${escapeXml(name)}</name>`,
    `    <desc>${escapeXml(desc)}</desc>`,
    `    <time>${isoTime}</time>`,
    '  </metadata>',
    '  <trk>',
    `    <name>${escapeXml(name)}</name>`,
    `    <desc>${escapeXml(desc)}</desc>`,
    `    <type>${escapeXml(meta.activity)}</type>`,
    '    <trkseg>',
    trkpts,
    '    </trkseg>',
    '  </trk>',
    '</gpx>',
    '',
  ].join('\n');
}

export function downloadRouteGpx(route: RouteVariant, meta: GpxExportMeta): string {
  const xml = buildGpxXml(route, meta);
  const filename = buildGpxFilename(route, meta);

  const blob = new Blob([xml], { type: 'application/gpx+xml;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = filename;
  document.body.appendChild(anchor);
  anchor.click();
  document.body.removeChild(anchor);
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  return filename;
}
