import { useState } from 'react';
import {
  AlertTriangle,
  Check,
  Clock,
  Compass,
  Download,
  Mountain,
  RefreshCw,
  Repeat,
  Share2,
  Undo2,
} from 'lucide-react';
import type {
  EffectiveLoopMode,
  RouteMode,
  RouteVariant,
  SurfaceMode,
} from '../types/api';
import { formatDuration, formatKm, formatSignedPct } from '../utils/geometry';
import { SurfaceBar } from './SurfaceBar';

interface VariantCardsProps {
  mode: RouteMode;
  effectiveLoopMode?: EffectiveLoopMode | null;
  routes: RouteVariant[];
  selectedRouteId: string | null;
  onSelectRoute: (routeId: string) => void;
  surfaceMode: SurfaceMode;
  isLoading?: boolean;
  onRetryWithPreferMode: () => void;
  onDownloadGpx: (route: RouteVariant) => void;
  onCopyShareLink: () => Promise<boolean>;
  computeTimeMs?: number;
  shortestDirectKm?: number | null;
}

function getOverlapBadgeClass(overlapPct: number): string {
  if (overlapPct <= 10) {
    return 'border-emerald-300/45 bg-emerald-500/20 text-emerald-100';
  }
  if (overlapPct <= 20) {
    return 'border-amber-300/50 bg-amber-500/22 text-amber-100';
  }
  return 'border-rose-300/50 bg-rose-500/25 text-rose-100';
}

export function VariantCards({
  mode,
  effectiveLoopMode,
  routes,
  selectedRouteId,
  onSelectRoute,
  surfaceMode,
  isLoading = false,
  onRetryWithPreferMode,
  onDownloadGpx,
  onCopyShareLink,
  computeTimeMs,
  shortestDirectKm,
}: VariantCardsProps) {
  const [copied, setCopied] = useState(false);

  if (routes.length === 0) return null;

  const isLoop = mode === 'LOOP';

  const handleCopy = async () => {
    const ok = await onCopyShareLink();
    if (ok) {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 2000);
    }
  };

  return (
    <div className="space-y-3">
      {/* Phase 2 Loop Mode summary banner */}
      {isLoop && effectiveLoopMode && (
        <div
          data-testid="loop-mode-banner"
          className={`flex items-start gap-2 rounded-[20px_14px_22px_16px/15px_20px_14px_21px] border px-3.5 py-2.5 text-xs shadow-sm ${
            effectiveLoopMode === 'DIRECTION_ONLY'
              ? 'border-amber-300/55 bg-amber-500/20 text-amber-50'
              : 'border-sky-200/45 bg-blue-500/25 text-blue-50'
          }`}
        >
          {effectiveLoopMode === 'DIRECTION_ONLY' ? (
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-300" />
          ) : (
            <Compass className="mt-0.5 h-4 w-4 shrink-0 text-sky-300" />
          )}
          <div className="leading-snug">
            {effectiveLoopMode === 'VIA_TARGET' && (
              <span className="font-bold">Pętla przez wyznaczony cel</span>
            )}
            {effectiveLoopMode === 'FREE_LOOP' && (
              <span className="font-bold">Pętla ze startu (różne kierunki)</span>
            )}
            {effectiveLoopMode === 'DIRECTION_ONLY' && (
              <div>
                <span className="font-bold">
                  Cel za daleko — trasa idzie w jego kierunku i zawraca wcześniej
                </span>
                {typeof shortestDirectKm === 'number' && shortestDirectKm > 0 && (
                  <span className="ml-1 text-amber-200">
                    (najkrótsza droga do celu: {formatKm(shortestDirectKm)})
                  </span>
                )}
              </div>
            )}
          </div>
        </div>
      )}

      <div className="flex items-center justify-between text-xs text-blue-200/85">
        <span className="font-y2k text-[10px] font-bold tracking-[0.14em] text-blue-100 uppercase">
          Proponowane warianty ({routes.length})
        </span>
        <span className="tabular-nums text-[11px]">
          {typeof shortestDirectKm === 'number' && shortestDirectKm > 0
            ? `Min: ${formatKm(shortestDirectKm)}`
            : null}
          {typeof computeTimeMs === 'number'
            ? `${typeof shortestDirectKm === 'number' && shortestDirectKm > 0 ? ' · ' : ''}${(computeTimeMs / 1000).toFixed(2).replace('.', ',')} s`
            : null}
        </span>
      </div>

      <div className="space-y-3">
        {routes.map((route, idx) => {
          const isSelected = route.id === selectedRouteId;
          const hasOutOfTolerance = route.warnings.some((w) => w.code === 'OUT_OF_TOLERANCE');
          const showPreferRetry = hasOutOfTolerance && surfaceMode === 'STRICT';
          const overlapPct = typeof route.overlapPct === 'number' ? route.overlapPct : 0;

          return (
            <div
              key={route.id}
              role="button"
              tabIndex={0}
              onClick={() => onSelectRoute(route.id)}
              onKeyDown={(e) => {
                if (e.target !== e.currentTarget) return;
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  onSelectRoute(route.id);
                }
              }}
              className={`group p-3.5 text-left transition ${
                isSelected
                  ? 'y2k-card-liquid y2k-card-selected'
                  : `y2k-card-liquid ${idx % 2 === 1 ? 'y2k-card-liquid-alt' : ''} hover:bg-blue-500/15`
              }`}
            >
              {/* Header row: Rank + Distance + Error badge */}
              <div className="flex items-start justify-between gap-2">
                <div className="flex items-center gap-2.5">
                  <span
                    className={`inline-flex h-7 w-7 items-center justify-center rounded-full text-xs font-bold tabular-nums ring-1 ${
                      isSelected
                        ? 'bg-gradient-to-b from-white via-sky-100 to-blue-200 text-[#0b2266] shadow-[0_0_12px_rgba(147,197,253,0.75)] ring-white'
                        : 'bg-blue-950/65 text-blue-100 ring-blue-200/40 group-hover:ring-white/60'
                    }`}
                  >
                    {route.rank}
                  </span>
                  <div>
                    <div className="flex items-baseline gap-2">
                      <span className="text-base font-extrabold tracking-tight text-white tabular-nums">
                        {formatKm(route.distanceKm)}
                      </span>
                      <span
                        className={`rounded-full border px-2 py-0.5 text-[11px] font-bold tabular-nums ${
                          route.withinTolerance
                            ? 'border-emerald-300/50 bg-emerald-500/25 text-emerald-100'
                            : 'border-amber-300/55 bg-amber-500/25 text-amber-100'
                        }`}
                      >
                        {formatSignedPct(route.distanceErrorPct)}
                      </span>
                    </div>
                  </div>
                </div>

                {route.rank === 1 && (
                  <span className="rounded-full border border-white/80 bg-gradient-to-b from-white via-blue-100 to-blue-200 px-2.5 py-0.5 font-y2k text-[9px] font-extrabold tracking-wider text-[#0b2266] uppercase shadow-xs">
                    Najlepszy
                  </span>
                )}
              </div>

              {/* Metrics row */}
              <div className="mt-2.5 flex flex-wrap items-center gap-x-3.5 gap-y-1.5 text-xs text-blue-100/90">
                <span className="inline-flex items-center gap-1 tabular-nums" title="Szacowany czas">
                  <Clock className="h-3.5 w-3.5 text-sky-300" />
                  <strong className="font-semibold text-white">
                    {formatDuration(route.estimatedTimeMin)}
                  </strong>
                </span>
                <span
                  className="inline-flex items-center gap-1 tabular-nums"
                  title="Suma podejść / podjazdów i zjazdów"
                >
                  <Mountain className="h-3.5 w-3.5 text-sky-300" />
                  <span className="font-semibold text-sky-200">+{route.elevationGainM} m</span>
                  <span className="text-blue-300/45">/</span>
                  <span className="text-blue-200/80">-{route.elevationLossM} m</span>
                </span>
                <span
                  className="inline-flex items-center gap-1 tabular-nums"
                  title="Udział nawrotów względem kierunku trasy"
                >
                  <Undo2 className="h-3.5 w-3.5 text-sky-300" />
                  <span>Nawroty: {route.backtrackPct.toFixed(0)}%</span>
                </span>
                {isLoop && (
                  <span
                    className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-bold tabular-nums ${getOverlapBadgeClass(overlapPct)}`}
                    title="Procent pętli powtarzający tę samą drogę w obie strony (korytarz 40 m)"
                  >
                    <Repeat className="h-3 w-3" />
                    <span>Powtórka: {Math.round(overlapPct)}%</span>
                  </span>
                )}
              </div>

              {/* Surface bar */}
              <div className="mt-3">
                <SurfaceBar breakdown={route.surfaceBreakdown} compact={!isSelected} />
              </div>

              {/* Warnings */}
              {route.warnings.length > 0 && (
                <div className="mt-2.5 space-y-1.5">
                  {route.warnings.map((w, wIdx) => (
                    <div
                      key={`${w.code}-${wIdx}`}
                      className="flex items-start gap-1.5 rounded-2xl border border-amber-300/45 bg-amber-500/20 px-2.5 py-1.5 text-xs text-amber-50"
                    >
                      <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-300" />
                      <span>{w.message}</span>
                    </div>
                  ))}

                  {showPreferRetry && (
                    <button
                      type="button"
                      disabled={isLoading}
                      onClick={(e) => {
                        e.stopPropagation();
                        onRetryWithPreferMode();
                      }}
                      className="inline-flex w-full items-center justify-center gap-1.5 rounded-full border border-amber-200/80 bg-gradient-to-b from-amber-300 via-amber-500 to-amber-700 px-3 py-2 text-xs font-bold text-white shadow-sm transition hover:brightness-105 disabled:cursor-not-allowed disabled:opacity-60"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      <span>Przelicz w trybie Preferuj</span>
                    </button>
                  )}
                </div>
              )}

              {/* Actions for selected card */}
              {isSelected && (
                <div className="mt-3 flex items-center gap-2 border-t border-blue-200/25 pt-2.5">
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      onDownloadGpx(route);
                    }}
                    className="y2k-btn-silver inline-flex flex-1 items-center justify-center gap-1.5 px-3 py-2 text-xs font-extrabold"
                  >
                    <Download className="h-3.5 w-3.5 text-blue-700" />
                    <span>Pobierz GPX</span>
                  </button>
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      void handleCopy();
                    }}
                    className="y2k-btn-glass inline-flex items-center justify-center gap-1.5 px-3 py-2 text-xs font-bold text-blue-50"
                  >
                    {copied ? (
                      <>
                        <Check className="h-3.5 w-3.5 text-emerald-300" />
                        <span className="text-emerald-200">Skopiowano!</span>
                      </>
                    ) : (
                      <>
                        <Share2 className="h-3.5 w-3.5 text-sky-300" />
                        <span>Kopiuj link</span>
                      </>
                    )}
                  </button>
                </div>
              )}
            </div>
          );
        })}
      </div>
    </div>
  );
}
