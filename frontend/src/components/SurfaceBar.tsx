import { SURFACE_CATEGORY_ORDER, SURFACE_META } from '../constants/presets';
import type { SurfaceBreakdown, SurfaceCategory } from '../types/api';
import { normalizeSurfaceBreakdown } from '../utils/geometry';

interface SurfaceBarProps {
  breakdown: SurfaceBreakdown;
  compact?: boolean;
}

export function SurfaceBar({ breakdown, compact = false }: SurfaceBarProps) {
  const norm = normalizeSurfaceBreakdown(breakdown);

  const items: Array<{ category: SurfaceCategory; pct: number }> = SURFACE_CATEGORY_ORDER.map(
    (category) => {
      const meta = SURFACE_META[category];
      const pct = norm[meta.key];
      return { category, pct };
    },
  ).filter((item) => item.pct >= 0.5);

  const totalPct = items.reduce((acc, item) => acc + item.pct, 0) || 100;

  return (
    <div className="space-y-1.5">
      <div
        className="flex h-2.5 w-full overflow-hidden rounded-full bg-blue-950/60 shadow-inner ring-1 ring-blue-200/45"
        role="img"
        aria-label="Podział nawierzchni na trasie"
      >
        {items.map(({ category, pct }) => {
          const meta = SURFACE_META[category];
          const widthPct = (pct / totalPct) * 100;
          const isUnknown = category === 'UNKNOWN';
          return (
            <div
              key={category}
              style={{
                width: `${widthPct}%`,
                backgroundColor: meta.color,
              }}
              title={`${meta.label}: ${Math.round(pct)}%${isUnknown ? ' (brak danych OSM)' : ''}`}
              className={`h-full transition-all ${isUnknown ? 'surface-striped opacity-90' : ''}`}
            />
          );
        })}
      </div>

      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 text-[11px] text-blue-100/90">
        <div className="flex flex-wrap items-center gap-x-2.5 gap-y-0.5">
          {items.slice(0, compact ? 4 : 6).map(({ category, pct }) => {
            const meta = SURFACE_META[category];
            return (
              <span key={category} className="inline-flex items-center gap-1">
                <span
                  className="inline-block h-2 w-2 rounded-full ring-1 ring-white/70"
                  style={{ backgroundColor: meta.color }}
                />
                <span className="font-medium text-white">{meta.shortLabel}</span>
                <span className="tabular-nums text-blue-200/85">{Math.round(pct)}%</span>
              </span>
            );
          })}
        </div>

        {norm.estimatedPct >= 1 && (
          <span
            className="rounded-full border border-blue-200/30 bg-blue-950/55 px-1.5 py-0.5 text-[10px] font-medium text-blue-200"
            title="Część nawierzchni została oszacowana na podstawie klasy drogi lub typu traktu w OSM"
          >
            szac.: {Math.round(norm.estimatedPct)}%
          </span>
        )}
      </div>
    </div>
  );
}
