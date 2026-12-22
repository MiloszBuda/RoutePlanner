import { useEffect, useMemo, useRef, useState } from 'react';
import { Mountain } from 'lucide-react';
import { SURFACE_META } from '../constants/presets';
import type { HoverRoutePoint, RouteVariant } from '../types/api';
import { buildProfilePoints, formatKm, sampleProfileAtDistance } from '../utils/geometry';

interface ElevationChartProps {
  route: RouteVariant;
  elevationEnabled?: boolean;
  onHoverPoint: (point: HoverRoutePoint | null) => void;
}

const CHART_WIDTH = 380;
const CHART_HEIGHT = 136;
const PAD_LEFT = 36;
const PAD_RIGHT = 10;
const PAD_TOP = 12;
const PAD_BOTTOM = 28; // includes surface ribbon + x-axis labels

export function ElevationChart({
  route,
  elevationEnabled = true,
  onHoverPoint,
}: ElevationChartProps) {
  const svgRef = useRef<SVGSVGElement>(null);
  const [hover, setHover] = useState<HoverRoutePoint | null>(null);

  // Clear stale hover crosshair whenever route object changes (including new route batches sharing id "route-1")
  useEffect(() => {
    setHover(null);
  }, [route]);

  const profile = useMemo(() => buildProfilePoints(route), [route]);

  const stats = useMemo(() => {
    if (profile.length < 2) {
      return {
        totalKm: route.distanceKm || 1,
        minEle: 0,
        maxEle: 100,
        hasRealElevation: false,
      };
    }
    let minEle = Infinity;
    let maxEle = -Infinity;
    for (const p of profile) {
      if (p.elevationM < minEle) minEle = p.elevationM;
      if (p.elevationM > maxEle) maxEle = p.elevationM;
    }
    const hasRealElevation =
      elevationEnabled && (maxEle !== minEle || maxEle > 0 || route.elevationGainM > 0);
    const range = Math.max(20, maxEle - minEle);
    const paddedMin = Math.floor((minEle - range * 0.1) / 5) * 5;
    const paddedMax = Math.ceil((maxEle + range * 0.12) / 5) * 5;

    return {
      totalKm: Math.max(0.1, profile[profile.length - 1].distanceKm),
      minEle: paddedMin,
      maxEle: paddedMax > paddedMin ? paddedMax : paddedMin + 20,
      hasRealElevation,
    };
  }, [profile, route.distanceKm, route.elevationGainM, elevationEnabled]);

  const plotWidth = CHART_WIDTH - PAD_LEFT - PAD_RIGHT;
  const plotHeight = CHART_HEIGHT - PAD_TOP - PAD_BOTTOM;

  const toX = (km: number) => PAD_LEFT + (km / stats.totalKm) * plotWidth;
  const toY = (ele: number) => {
    const ratio = (ele - stats.minEle) / (stats.maxEle - stats.minEle);
    return PAD_TOP + plotHeight - Math.max(0, Math.min(1, ratio)) * plotHeight;
  };

  // Downsample path slightly for ultra-smooth SVG rendering on long routes
  const { linePath, areaPath, surfaceBlocks } = useMemo(() => {
    if (profile.length < 2) {
      return {
        linePath: '',
        areaPath: '',
        surfaceBlocks: [] as Array<{ x1: number; x2: number; color: string; dashed?: boolean }>,
      };
    }
    const maxSamples = 240;
    const step = Math.max(1, Math.floor(profile.length / maxSamples));
    const sampled = [];
    for (let i = 0; i < profile.length; i += step) {
      sampled.push(profile[i]);
    }
    if (sampled[sampled.length - 1] !== profile[profile.length - 1]) {
      sampled.push(profile[profile.length - 1]);
    }

    const pts = sampled.map(
      (p) => `${toX(p.distanceKm).toFixed(1)},${toY(p.elevationM).toFixed(1)}`,
    );
    const line = `M ${pts.join(' L ')}`;
    const baseY = (PAD_TOP + plotHeight).toFixed(1);
    const firstX = toX(sampled[0].distanceKm).toFixed(1);
    const lastX = toX(sampled[sampled.length - 1].distanceKm).toFixed(1);
    const area = `${line} L ${lastX},${baseY} L ${firstX},${baseY} Z`;

    // Build contiguous surface color ribbon blocks along X axis (faithful to map surface colors)
    const blocks: Array<{ x1: number; x2: number; color: string; dashed?: boolean }> = [];
    let curStart = profile[0].distanceKm;
    let curCat = profile[0].surfaceCategory;
    for (let i = 1; i < profile.length; i++) {
      if (profile[i].surfaceCategory !== curCat || i === profile.length - 1) {
        const endKm = profile[i].distanceKm;
        const meta = SURFACE_META[curCat] ?? SURFACE_META.UNKNOWN;
        blocks.push({
          x1: toX(curStart),
          x2: toX(endKm),
          color: meta.color,
          dashed: meta.dashed,
        });
        curStart = endKm;
        curCat = profile[i].surfaceCategory;
      }
    }

    return { linePath: line, areaPath: area, surfaceBlocks: blocks };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [profile, stats.minEle, stats.maxEle, stats.totalKm]);

  const handlePointerMove = (clientX: number) => {
    const svg = svgRef.current;
    if (!svg || profile.length < 2) return;
    const rect = svg.getBoundingClientRect();
    if (rect.width <= 0) return;
    const relX = ((clientX - rect.left) / rect.width) * CHART_WIDTH;
    const clampedX = Math.max(PAD_LEFT, Math.min(PAD_LEFT + plotWidth, relX));
    const km = ((clampedX - PAD_LEFT) / plotWidth) * stats.totalKm;
    const pt = sampleProfileAtDistance(profile, km);
    setHover(pt);
    onHoverPoint(pt);
  };

  const handleLeave = () => {
    setHover(null);
    onHoverPoint(null);
  };

  const midEle = Math.round((stats.minEle + stats.maxEle) / 2);
  const xTicks = [0, 0.25, 0.5, 0.75, 1].map((f) => ({
    x: PAD_LEFT + f * plotWidth,
    label: (stats.totalKm * f).toFixed(stats.totalKm < 10 ? 1 : 0).replace('.', ','),
  }));

  if (profile.length < 2) {
    return null;
  }

  const hoverX = hover ? toX(hover.distanceKm) : 0;
  const hoverY = hover ? toY(hover.elevationM) : 0;
  const hoverSurfaceMeta = hover
    ? SURFACE_META[hover.surfaceCategory] ?? SURFACE_META.UNKNOWN
    : null;

  return (
    <div className="y2k-card-liquid y2k-card-liquid-alt p-3.5">
      <div className="mb-1.5 flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5 text-xs font-bold tracking-wide text-blue-100 uppercase">
          <Mountain className="h-3.5 w-3.5 text-sky-300" />
          <span className="font-y2k text-[11px] tracking-wider">Profil wysokości</span>
        </div>
        <div className="flex items-center gap-2 text-[11px] tabular-nums">
          <span className="font-semibold text-sky-200">+{route.elevationGainM} m</span>
          <span className="text-blue-300/45">/</span>
          <span className="font-semibold text-blue-200/80">-{route.elevationLossM} m</span>
        </div>
      </div>

      {!stats.hasRealElevation && (
        <p className="mb-1.5 rounded-xl border border-amber-300/40 bg-amber-500/20 px-2.5 py-1 text-[11px] text-amber-100">
          Dane wysokościowe są niedostępne dla tej trasy — pokazano profil płaski.
        </p>
      )}

      <div className="relative select-none">
        {hover && hoverSurfaceMeta && (
          <div
            className="pointer-events-none absolute -top-1 z-10 rounded-2xl border border-blue-200/55 bg-[#071645]/95 px-2.5 py-1.5 text-[11px] text-white shadow-[0_8px_22px_rgba(3,12,42,0.65)] backdrop-blur-md"
            style={{
              left: `${Math.min(60, Math.max(4, ((hoverX - PAD_LEFT) / plotWidth) * 100 - 16))}%`,
            }}
          >
            <div className="flex items-center gap-2 font-semibold tabular-nums">
              <span>{formatKm(hover.distanceKm)}</span>
              <span className="text-sky-300">{Math.round(hover.elevationM)} m n.p.m.</span>
              <span
                className={
                  hover.slopePct >= 4
                    ? 'text-amber-300'
                    : hover.slopePct <= -4
                      ? 'text-cyan-300'
                      : 'text-blue-200'
                }
              >
                {hover.slopePct > 0 ? '+' : ''}
                {hover.slopePct.toFixed(1).replace('.', ',')}%
              </span>
            </div>
            <div className="mt-0.5 flex items-center gap-1.5 text-[10px] text-blue-100/90">
              <span
                className="inline-block h-2 w-2 rounded-full ring-1 ring-white/70"
                style={{ backgroundColor: hoverSurfaceMeta.color }}
              />
              <span>
                {hoverSurfaceMeta.label}
                {hover.surfaceEstimated ? ' (szac.)' : ''}
              </span>
            </div>
          </div>
        )}

        <svg
          ref={svgRef}
          viewBox={`0 0 ${CHART_WIDTH} ${CHART_HEIGHT}`}
          className="h-36 w-full cursor-crosshair touch-none"
          onPointerDown={(e) => handlePointerMove(e.clientX)}
          onPointerMove={(e) => handlePointerMove(e.clientX)}
          onPointerUp={handleLeave}
          onPointerLeave={handleLeave}
          onPointerCancel={handleLeave}
          role="img"
          aria-label="Wykres profilu wysokościowego trasy"
        >
          <defs>
            <linearGradient id="y2kElevFill" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#93c5fd" stopOpacity="0.58" />
              <stop offset="48%" stopColor="#3b82f6" stopOpacity="0.28" />
              <stop offset="100%" stopColor="#1338a8" stopOpacity="0.04" />
            </linearGradient>
            <linearGradient id="y2kElevStroke" x1="0" y1="0" x2="1" y2="0">
              <stop offset="0%" stopColor="#e0f2fe" />
              <stop offset="50%" stopColor="#ffffff" />
              <stop offset="100%" stopColor="#93c5fd" />
            </linearGradient>
          </defs>

          {/* Horizontal silver grid lines */}
          {[stats.maxEle, midEle, stats.minEle].map((eleVal) => {
            const y = toY(eleVal);
            return (
              <g key={eleVal}>
                <line
                  x1={PAD_LEFT}
                  y1={y}
                  x2={PAD_LEFT + plotWidth}
                  y2={y}
                  stroke="rgba(191, 219, 254, 0.24)"
                  strokeDasharray="3 3"
                  strokeWidth="1"
                />
                <text
                  x={PAD_LEFT - 5}
                  y={y + 3}
                  textAnchor="end"
                  fontSize="9.5"
                  fill="#bfdbfe"
                  fontFamily="'Space Grotesk', system-ui, sans-serif"
                >
                  {eleVal}m
                </text>
              </g>
            );
          })}

          {/* Area and chrome elevation line */}
          <path d={areaPath} fill="url(#y2kElevFill)" />
          <path
            d={linePath}
            fill="none"
            stroke="url(#y2kElevStroke)"
            strokeWidth="2.2"
            strokeLinejoin="round"
            strokeLinecap="round"
          />

          {/* Surface color ribbon right below plot (exact map colors) */}
          <g transform={`translate(0, ${PAD_TOP + plotHeight + 3})`}>
            {surfaceBlocks.map((b, i) => (
              <rect
                key={i}
                x={b.x1}
                y={0}
                width={Math.max(1, b.x2 - b.x1)}
                height={5}
                fill={b.color}
                opacity={b.dashed ? 0.68 : 0.96}
              />
            ))}
          </g>

          {/* X-axis distance ticks */}
          {xTicks.map((tick, idx) => (
            <text
              key={idx}
              x={tick.x}
              y={CHART_HEIGHT - 5}
              textAnchor={idx === 0 ? 'start' : idx === xTicks.length - 1 ? 'end' : 'middle'}
              fontSize="9.5"
              fill="#bfdbfe"
              fontFamily="'Space Grotesk', system-ui, sans-serif"
            >
              {tick.label} km
            </text>
          ))}

          {/* Interactive glowing chrome hover crosshair */}
          {hover && (
            <g>
              <line
                x1={hoverX}
                y1={PAD_TOP}
                x2={hoverX}
                y2={PAD_TOP + plotHeight + 8}
                stroke="rgba(224, 242, 254, 0.85)"
                strokeWidth="1.3"
                strokeDasharray="3 2"
              />
              <circle cx={hoverX} cy={hoverY} r="8" fill="rgba(147, 197, 253, 0.35)" />
              <circle
                cx={hoverX}
                cy={hoverY}
                r="4.5"
                fill="#3b82f6"
                stroke="#ffffff"
                strokeWidth="2"
              />
            </g>
          )}
        </svg>
      </div>
    </div>
  );
}
