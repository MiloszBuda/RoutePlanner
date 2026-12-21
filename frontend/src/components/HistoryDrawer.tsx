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
      <div className="flex flex-col items-center justify-center rounded-xl border border-dashed border-slate-200 bg-white px-6 py-10 text-center">
        <History className="mb-2.5 h-8 w-8 text-slate-300" />
        <p className="text-sm font-semibold text-slate-700">Brak zapisanych tras</p>
        <p className="mt-1 text-xs text-slate-500">
          Ostatnie 15 wyznaczonych tras zapisze się tutaj automatycznie w pamięci przeglądarki.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-3">
      <div className="flex items-center justify-between">
        <span className="text-xs font-semibold tracking-wide text-slate-600 uppercase">
          Ostatnie trasy ({entries.length}/15)
        </span>
        <button
          type="button"
          onClick={onClearAll}
          className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-xs font-medium text-rose-600 transition hover:bg-rose-50"
        >
          <Trash2 className="h-3.5 w-3.5" />
          <span>Wyczyść wszystko</span>
        </button>
      </div>

      <div className="space-y-2">
        {entries.map((entry) => {
          const act = ACTIVITY_PRESETS[entry.request.activity];
          const isLoop = entry.request.mode === 'LOOP';
          return (
            <div
              key={entry.id}
              className="group relative rounded-xl border border-slate-200 bg-white p-3 transition hover:border-emerald-400 hover:shadow-xs"
            >
              <button
                type="button"
                onClick={() => onLoadEntry(entry)}
                className="w-full pr-7 text-left"
              >
                <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-900">
                  {isLoop ? (
                    <>
                      <Repeat className="h-3.5 w-3.5 shrink-0 text-emerald-600" />
                      <span className="truncate">{entry.startLabel}</span>
                      {entry.targetLabel && (
                        <>
                          <ArrowRight className="h-3 w-3 shrink-0 text-slate-400" />
                          <span className="truncate">{entry.targetLabel}</span>
                        </>
                      )}
                    </>
                  ) : (
                    <>
                      <span className="truncate">{entry.startLabel}</span>
                      <ArrowRight className="h-3 w-3 shrink-0 text-slate-400" />
                      <span className="truncate">{entry.targetLabel ?? 'Cel'}</span>
                    </>
                  )}
                </div>

                <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-slate-500">
                  {isLoop && (
                    <span className="rounded bg-emerald-50 px-1.5 py-0.5 font-semibold text-emerald-700">
                      Pętla
                    </span>
                  )}
                  <span className="rounded bg-slate-100 px-1.5 py-0.5 font-medium text-slate-700">
                    {act?.label ?? entry.request.activity}
                  </span>
                  <span className="font-semibold text-slate-800 tabular-nums">
                    {formatKm(entry.summary.distanceKm)}
                  </span>
                  {entry.summary.estimatedTimeMin > 0 && (
                    <span className="inline-flex items-center gap-0.5 tabular-nums">
                      <Clock className="h-3 w-3" />
                      {formatDuration(entry.summary.estimatedTimeMin)}
                    </span>
                  )}
                  <span className="inline-flex items-center gap-0.5 tabular-nums text-emerald-700">
                    <Mountain className="h-3 w-3" />+{entry.summary.elevationGainM} m
                  </span>
                  <span className="ml-auto text-[10px] text-slate-400">
                    {formatDatePl(entry.createdAt)}
                  </span>
                </div>
              </button>

              <button
                type="button"
                onClick={() => onRemoveEntry(entry.id)}
                title="Usuń z historii"
                aria-label="Usuń trasę z historii"
                className="absolute top-2.5 right-2 rounded-md p-1 text-slate-300 transition hover:bg-rose-50 hover:text-rose-600"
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
