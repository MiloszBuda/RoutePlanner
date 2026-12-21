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
    return 'border-emerald-200 bg-emerald-50 text-emerald-700';
  }
  if (overlapPct <= 20) {
    return 'border-amber-200 bg-amber-50 text-amber-800';
  }
  return 'border-rose-200 bg-rose-50 text-rose-700';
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
    <div className="space-y-2.5">
      {/* Phase 2 Loop Mode summary banner */}
      {isLoop && effectiveLoopMode && (
        <div
          data-testid="loop-mode-banner"
          className={`flex items-start gap-2 rounded-xl border px-3 py-2 text-xs ${
            effectiveLoopMode === 'DIRECTION_ONLY'
              ? 'border-amber-300 bg-amber-50 text-amber-950'
              : 'border-emerald-200 bg-emerald-50/70 text-emerald-950'
          }`}
        >
          {effectiveLoopMode === 'DIRECTION_ONLY' ? (
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
          ) : (
            <Compass className="mt-0.5 h-4 w-4 shrink-0 text-emerald-600" />
          )}
          <div className="leading-snug">
            {effectiveLoopMode === 'VIA_TARGET' && (
              <span className="font-semibold">Pętla przez wyznaczony cel</span>
            )}
            {effectiveLoopMode === 'FREE_LOOP' && (
              <span className="font-semibold">Pętla ze startu (różne kierunki)</span>
            )}
            {effectiveLoopMode === 'DIRECTION_ONLY' && (
              <div>
                <span className="font-semibold">
                  Cel za daleko — trasa idzie w jego kierunku i zawraca wcześniej
                </span>
                {typeof shortestDirectKm === 'number' && shortestDirectKm > 0 && (
                  <span className="ml-1 text-amber-800">
                    (najkrótsza droga do celu: {formatKm(shortestDirectKm)})
                  </span>
                )}
              </div>
            )}
          </div>
        </div>
      )}

      <div className="flex items-center justify-between text-xs text-slate-500">
        <span className="font-semibold tracking-wide text-slate-700 uppercase">
          Proponowane warianty ({routes.length})
        </span>
        <span className="tabular-nums">
          {typeof shortestDirectKm === 'number' && shortestDirectKm > 0
            ? `Min: ${formatKm(shortestDirectKm)}`
            : null}
          {typeof computeTimeMs === 'number'
            ? `${typeof shortestDirectKm === 'number' && shortestDirectKm > 0 ? ' · ' : ''}${(computeTimeMs / 1000).toFixed(2).replace('.', ',')} s`
            : null}
        </span>
      </div>

      <div className="space-y-2.5">
        {routes.map((route) => {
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
              className={`group rounded-xl border p-3.5 text-left transition ${
                isSelected
                  ? 'border-emerald-500 bg-emerald-50/40 shadow-sm ring-2 ring-emerald-500/20'
                  : 'border-slate-200 bg-white hover:border-slate-300 hover:bg-slate-50/70'
              }`}
            >
              {/* Header row: Rank + Distance + Error badge */}
              <div className="flex items-start justify-between gap-2">
                <div className="flex items-center gap-2">
                  <span
                    className={`inline-flex h-6 w-6 items-center justify-center rounded-full text-xs font-bold ${
                      isSelected
                        ? 'bg-emerald-600 text-white'
                        : 'bg-slate-100 text-slate-700 group-hover:bg-slate-200'
                    }`}
                  >
                    {route.rank}
                  </span>
                  <div>
                    <div className="flex items-baseline gap-2">
                      <span className="text-base font-bold tracking-tight text-slate-900 tabular-nums">
                        {formatKm(route.distanceKm)}
                      </span>
                      <span
                        className={`rounded-full px-2 py-0.5 text-[11px] font-semibold tabular-nums ${
                          route.withinTolerance
                            ? 'bg-emerald-100 text-emerald-800'
                            : 'bg-amber-100 text-amber-800'
                        }`}
                      >
                        {formatSignedPct(route.distanceErrorPct)}
                      </span>
                    </div>
                  </div>
                </div>

                {route.rank === 1 && (
                  <span className="rounded-md bg-slate-900 px-2 py-0.5 text-[10px] font-semibold tracking-wide text-white uppercase">
                    Najlepszy
                  </span>
                )}
              </div>

              {/* Metrics row */}
              <div className="mt-2.5 flex flex-wrap items-center gap-x-3.5 gap-y-1.5 text-xs text-slate-600">
                <span className="inline-flex items-center gap-1 tabular-nums" title="Szacowany czas">
                  <Clock className="h-3.5 w-3.5 text-slate-400" />
                  <strong className="font-medium text-slate-800">
                    {formatDuration(route.estimatedTimeMin)}
                  </strong>
                </span>
                <span
                  className="inline-flex items-center gap-1 tabular-nums"
                  title="Suma podejść / podjazdów i zjazdów"
                >
                  <Mountain className="h-3.5 w-3.5 text-slate-400" />
                  <span className="font-medium text-emerald-700">+{route.elevationGainM} m</span>
                  <span className="text-slate-300">/</span>
                  <span className="text-slate-600">-{route.elevationLossM} m</span>
                </span>
                <span
                  className="inline-flex items-center gap-1 tabular-nums"
                  title="Udział nawrotów względem kierunku trasy"
                >
                  <Undo2 className="h-3.5 w-3.5 text-slate-400" />
                  <span>Nawroty: {route.backtrackPct.toFixed(0)}%</span>
                </span>
                {isLoop && (
                  <span
                    className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-semibold tabular-nums ${getOverlapBadgeClass(overlapPct)}`}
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
                  {route.warnings.map((w, idx) => (
                    <div
                      key={`${w.code}-${idx}`}
                      className="flex items-start gap-1.5 rounded-lg border border-amber-200 bg-amber-50 px-2.5 py-1.5 text-xs text-amber-900"
                    >
                      <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-600" />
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
                      className="inline-flex w-full items-center justify-center gap-1.5 rounded-lg bg-amber-600 px-3 py-2 text-xs font-semibold text-white shadow-xs transition hover:bg-amber-700 disabled:cursor-not-allowed disabled:opacity-60"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      <span>Przelicz w trybie Preferuj</span>
                    </button>
                  )}
                </div>
              )}

              {/* Actions for selected card */}
              {isSelected && (
                <div className="mt-3 flex items-center gap-2 border-t border-emerald-200/70 pt-2.5">
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      onDownloadGpx(route);
                    }}
                    className="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-3 py-2 text-xs font-semibold text-white transition hover:bg-slate-800"
                  >
                    <Download className="h-3.5 w-3.5" />
                    <span>Pobierz GPX</span>
                  </button>
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      void handleCopy();
                    }}
                    className="inline-flex items-center justify-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs font-semibold text-slate-700 transition hover:bg-slate-50"
                  >
                    {copied ? (
                      <>
                        <Check className="h-3.5 w-3.5 text-emerald-600" />
                        <span className="text-emerald-700">Skopiowano!</span>
                      </>
                    ) : (
                      <>
                        <Share2 className="h-3.5 w-3.5" />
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
