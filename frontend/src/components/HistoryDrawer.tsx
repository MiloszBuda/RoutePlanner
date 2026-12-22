import { ArrowRight, Clock, History, Mountain, Repeat, Trash2 } from 'lucide-react';
import { ACTIVITY_PRESETS } from '../constants/presets';
import type { RouteHistoryEntry } from '../utils/localHistory';
import { formatDuration, formatKm } from '../utils/geometry';

interface HistoryDrawerProps {
  entries: RouteHistoryEntry[];
  onLoadEntry: (entry: RouteHistoryEntry) => void;
  onRemoveEntry: (id: string) => void;
  onClearAll: () => void;
}

function formatDatePl(iso: string): string {
  try {
    return new Intl.DateTimeFormat('pl-PL', {
      day: '2-digit',
      month: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
    }).format(new Date(iso));
  } catch {
    return '';
  }
}

export function HistoryDrawer({
  entries,
  onLoadEntry,
  onRemoveEntry,
  onClearAll,
}: HistoryDrawerProps) {
  if (entries.length === 0) {
    return (
      <div className="y2k-card-liquid flex flex-col items-center justify-center px-6 py-10 text-center">
        <History className="mb-2.5 h-8 w-8 text-sky-300/70" />
        <p className="font-y2k text-sm font-bold text-white">Brak zapisanych tras</p>
        <p className="mt-1 text-xs text-blue-200/80">
          Ostatnie 15 wyznaczonych tras zapisze się tutaj automatycznie w pamięci przeglądarki.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-3">
      <div className="flex items-center justify-between">
        <span className="font-y2k text-[10px] font-bold tracking-[0.14em] text-blue-100 uppercase">
          Ostatnie trasy ({entries.length}/15)
        </span>
        <button
          type="button"
          onClick={onClearAll}
          className="inline-flex items-center gap-1 rounded-full border border-rose-300/35 bg-rose-500/15 px-2.5 py-1 text-xs font-semibold text-rose-200 transition hover:bg-rose-500/30"
        >
          <Trash2 className="h-3.5 w-3.5" />
          <span>Wyczyść wszystko</span>
        </button>
      </div>

      <div className="space-y-2.5">
        {entries.map((entry, idx) => {
          const act = ACTIVITY_PRESETS[entry.request.activity];
          const isLoop = entry.request.mode === 'LOOP';
          return (
            <div
              key={entry.id}
              className={`y2k-card-liquid ${idx % 2 === 1 ? 'y2k-card-liquid-alt' : ''} group relative p-3.5 hover:bg-blue-500/15`}
            >
              <button
                type="button"
                onClick={() => onLoadEntry(entry)}
                className="w-full pr-7 text-left"
              >
                <div className="flex items-center gap-1.5 text-xs font-bold text-white">
                  {isLoop ? (
                    <>
                      <Repeat className="h-3.5 w-3.5 shrink-0 text-sky-300" />
                      <span className="truncate">{entry.startLabel}</span>
                      {entry.targetLabel && (
                        <>
                          <ArrowRight className="h-3 w-3 shrink-0 text-blue-300/70" />
                          <span className="truncate">{entry.targetLabel}</span>
                        </>
                      )}
                    </>
                  ) : (
                    <>
                      <span className="truncate">{entry.startLabel}</span>
                      <ArrowRight className="h-3 w-3 shrink-0 text-blue-300/70" />
                      <span className="truncate">{entry.targetLabel ?? 'Cel'}</span>
                    </>
                  )}
                </div>

                <div className="mt-1.5 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[11px] text-blue-200/85">
                  {isLoop && (
                    <span className="rounded-full border border-sky-300/45 bg-sky-400/20 px-2 py-0.5 text-[10px] font-bold text-sky-100">
                      Pętla
                    </span>
                  )}
                  <span className="rounded-full border border-blue-200/30 bg-blue-950/55 px-2 py-0.5 text-[10px] font-semibold text-blue-100">
                    {act?.label ?? entry.request.activity}
                  </span>
                  <span className="font-bold text-white tabular-nums">
                    {formatKm(entry.summary.distanceKm)}
                  </span>
                  {entry.summary.estimatedTimeMin > 0 && (
                    <span className="inline-flex items-center gap-0.5 tabular-nums">
                      <Clock className="h-3 w-3 text-sky-300" />
                      {formatDuration(entry.summary.estimatedTimeMin)}
                    </span>
                  )}
                  <span className="inline-flex items-center gap-0.5 tabular-nums text-sky-200">
                    <Mountain className="h-3 w-3" />+{entry.summary.elevationGainM} m
                  </span>
                  <span className="ml-auto text-[10px] text-blue-200/65">
                    {formatDatePl(entry.createdAt)}
                  </span>
                </div>
              </button>

              <button
                type="button"
                onClick={() => onRemoveEntry(entry.id)}
                title="Usuń z historii"
                aria-label="Usuń trasę z historii"
                className="absolute top-3 right-2.5 rounded-full p-1 text-blue-200/55 transition hover:bg-rose-500/25 hover:text-rose-200"
              >
                <Trash2 className="h-3.5 w-3.5" />
              </button>
            </div>
          );
        })}
      </div>
    </div>
  );
}
