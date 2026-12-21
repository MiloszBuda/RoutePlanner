import { useEffect, useState } from 'react';
import {
  ArrowUpDown,
  Bike,
  ChevronDown,
  ChevronUp,
  Compass,
  Footprints,
  Loader2,
  Mountain,
  Route,
  Shuffle,
  SlidersHorizontal,
  TreePine,
} from 'lucide-react';
import {
  ACTIVITY_LIST,
  ELEVATION_OPTIONS,
  MAX_ROUTE_LENGTH_KM,
  MIN_ROUTE_LENGTH_KM,
  SURFACE_FILTER_ROWS,
} from '../constants/presets';
import type {
  ActivePinMode,
  ActivityType,
  ElevationPreference,
  LatLng,
  LocationPoint,
  RouteMode,
  SurfaceKey,
  SurfaceMode,
  SurfacePreference,
  SurfacePreferences,
  TolerancePct,
} from '../types/api';
import { LocationInput } from './LocationInput';

interface RouteFormProps {
  mode: RouteMode;
  onModeChange: (mode: RouteMode) => void;
  start: LocationPoint | null;
  target: LocationPoint | null;
  onStartChange: (point: LocationPoint | null) => void;
  onTargetChange: (point: LocationPoint | null) => void;
  onSwapLocations: () => void;
  activePinMode: ActivePinMode;
  onActivePinModeChange: (mode: ActivePinMode) => void;
  lengthKm: number;
  onLengthKmChange: (km: number) => void;
  tolerancePct: TolerancePct;
  onTolerancePctChange: (tol: TolerancePct) => void;
  activity: ActivityType;
  onActivityChange: (act: ActivityType) => void;
  surfaces: SurfacePreferences;
  onSurfacePrefChange: (key: SurfaceKey, pref: SurfacePreference) => void;
  surfaceMode: SurfaceMode;
  onSurfaceModeChange: (mode: SurfaceMode) => void;
  avoidBusyRoads: boolean;
  onAvoidBusyRoadsChange: (avoid: boolean) => void;
  elevationPreference: ElevationPreference;
  onElevationPreferenceChange: (pref: ElevationPreference) => void;
  isLoading: boolean;
  hasResults: boolean;
  onSubmit: (lengthKmOverride?: number) => void;
  onShuffleVariants: () => void;
  biasCenter?: LatLng;
}

const ACTIVITY_ICONS: Record<ActivityType, typeof Bike> = {
  ROAD: Bike,
  GRAVEL: Compass,
  MTB: TreePine,
  RUN: Footprints,
  WALK: Route,
};

const SURFACE_PILL_OPTIONS: Array<{ value: SurfacePreference; label: string }> = [
  { value: 'PREFER', label: 'Preferuj' },
  { value: 'ALLOW', label: 'Dozwól' },
  { value: 'AVOID', label: 'Unikaj' },
];

export function RouteForm({
  mode,
  onModeChange,
  start,
  target,
  onStartChange,
  onTargetChange,
  onSwapLocations,
  activePinMode,
  onActivePinModeChange,
  lengthKm,
  onLengthKmChange,
  tolerancePct,
  onTolerancePctChange,
  activity,
  onActivityChange,
  surfaces,
  onSurfacePrefChange,
  surfaceMode,
  onSurfaceModeChange,
  avoidBusyRoads,
  onAvoidBusyRoadsChange,
  elevationPreference,
  onElevationPreferenceChange,
  isLoading,
  hasResults,
  onSubmit,
  onShuffleVariants,
  biasCenter,
}: RouteFormProps) {
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [lengthDraft, setLengthDraft] = useState<string>(String(lengthKm));

  const parseDraftNumber = (raw: string): number | null => {
    const trimmed = raw.trim();
    if (trimmed === '') return null;
    const normalized = trimmed.replace(',', '.');
    if (!/^\d*\.?\d*$/.test(normalized) || normalized === '.') return null;
    const parsed = Number(normalized);
    return Number.isFinite(parsed) ? parsed : null;
  };

  // Sync external prop changes (slider, URL load, history load) without clobbering active decimal edits like "12,"
  useEffect(() => {
    setLengthDraft((prev) => {
      const parsed = parseDraftNumber(prev);
      return parsed === lengthKm ? prev : String(lengthKm);
    });
  }, [lengthKm]);

  const isLoop = mode === 'LOOP';
  const canSubmit = Boolean(start && (isLoop || target)) && !isLoading;

  const handleLengthInput = (raw: string) => {
    setLengthDraft(raw);
    const parsed = parseDraftNumber(raw);
    if (parsed !== null && parsed >= MIN_ROUTE_LENGTH_KM && parsed <= MAX_ROUTE_LENGTH_KM) {
      onLengthKmChange(parsed);
    }
  };

  const commitLengthDraft = (): number => {
    const parsed = parseDraftNumber(lengthDraft);
    if (parsed === null) {
      setLengthDraft(String(lengthKm));
      return lengthKm;
    }
    const clamped = Math.max(MIN_ROUTE_LENGTH_KM, Math.min(MAX_ROUTE_LENGTH_KM, parsed));
    onLengthKmChange(clamped);
    setLengthDraft(String(clamped));
    return clamped;
  };

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        const committedLength = commitLengthDraft();
        if (canSubmit) onSubmit(committedLength);
      }}
      className="space-y-4"
    >
      {/* Mode tabs: One-way & Loop */}
      <div className="grid grid-cols-2 gap-1 rounded-xl bg-slate-100 p-1" role="tablist" aria-label="Tryb trasy">
        <button
          type="button"
          role="tab"
          aria-selected={mode === 'ONE_WAY'}
          onClick={() => onModeChange('ONE_WAY')}
          className={`rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
            mode === 'ONE_WAY'
              ? 'bg-white text-slate-900 shadow-xs'
              : 'text-slate-600 hover:text-slate-900'
          }`}
        >
          W jedną stronę
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={mode === 'LOOP'}
          onClick={() => onModeChange('LOOP')}
          className={`rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
            mode === 'LOOP'
              ? 'bg-white text-slate-900 shadow-xs'
              : 'text-slate-600 hover:text-slate-900'
          }`}
        >
          Pętla
        </button>
      </div>

      {/* Start & Target with Swap */}
      <div className="relative space-y-2.5">
        <LocationInput
          id="route-start-input"
          label={isLoop ? 'Start / Meta' : 'Start'}
          badgeText="A"
          badgeColorClass="bg-emerald-600"
          placeholder="Wpisz miejsce lub kliknij mapę..."
          value={start}
          onChange={onStartChange}
          isActivePin={activePinMode === 'start'}
          onSelectPinMode={() =>
            onActivePinModeChange(activePinMode === 'start' ? null : 'start')
          }
          biasCenter={biasCenter}
        />

        {(!isLoop || target) && (
          <div className="flex justify-end">
            <button
              type="button"
              onClick={onSwapLocations}
              disabled={!start && !target}
              title="Zamień Start i Cel"
              className="-my-1.5 inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-[11px] font-medium text-slate-600 shadow-2xs transition hover:border-slate-300 hover:bg-slate-50 hover:text-slate-900 disabled:opacity-40"
            >
              <ArrowUpDown className="h-3 w-3" />
              <span>Zamień A ↔ B</span>
            </button>
          </div>
        )}

        <div>
          <LocationInput
            id="route-target-input"
            label={isLoop ? 'Cel / Kierunek (opcjonalnie)' : 'Cel'}
            badgeText="B"
            badgeColorClass="bg-orange-500"
            placeholder={
              isLoop
                ? 'Opcjonalnie: wpisz cel lub kierunek pętli...'
                : 'Wpisz miejsce docelowe...'
            }
            value={target}
            onChange={onTargetChange}
            isActivePin={activePinMode === 'target'}
            onSelectPinMode={() =>
              onActivePinModeChange(activePinMode === 'target' ? null : 'target')
            }
            biasCenter={biasCenter}
          />
          {isLoop && (
            <p className="mt-1 text-[11px] text-slate-500">
              Opcjonalnie: zostaw puste, aby wygenerować pętle w różnych kierunkach, lub wskaż cel/kierunek.
            </p>
          )}
        </div>
      </div>

      {/* Activity presets */}
      <div>
        <div className="mb-1.5 text-xs font-semibold tracking-wide text-slate-600 uppercase">
          Aktywność
        </div>
        <div className="grid grid-cols-5 gap-1.5">
          {ACTIVITY_LIST.map((preset) => {
            const Icon = ACTIVITY_ICONS[preset.id];
            const isActive = activity === preset.id;
            return (
              <button
                key={preset.id}
                type="button"
                onClick={() => onActivityChange(preset.id)}
                title={preset.shortDesc}
                className={`flex flex-col items-center justify-center gap-1 rounded-xl border px-1.5 py-2 text-center transition ${
                  isActive
                    ? 'border-emerald-600 bg-emerald-600 text-white shadow-sm'
                    : 'border-slate-200 bg-white text-slate-700 hover:border-slate-300 hover:bg-slate-50'
                }`}
              >
                <Icon className="h-4 w-4" />
                <span className="text-[11px] font-semibold leading-none">{preset.label}</span>
              </button>
            );
          })}
        </div>
      </div>

      {/* Target distance + Tolerance */}
      <div className="rounded-xl border border-slate-200 bg-white p-3">
        <div className="flex items-center justify-between gap-2">
          <label
            htmlFor="route-length-input"
            className="text-xs font-semibold tracking-wide text-slate-600 uppercase"
          >
            Docelowy dystans
          </label>
          <div className="flex items-center gap-1.5">
            <div className="relative flex items-center">
              <input
                id="route-length-input"
                type="text"
                inputMode="decimal"
                aria-label="Docelowy dystans w kilometrach"
                value={lengthDraft}
                onChange={(e) => handleLengthInput(e.target.value)}
                onBlur={commitLengthDraft}
                className="w-20 rounded-lg border border-slate-200 bg-slate-50 px-2.5 py-1 pr-7 text-right text-sm font-bold text-slate-900 tabular-nums focus:border-emerald-500 focus:bg-white focus:outline-none"
              />
              <span className="pointer-events-none absolute right-2 text-xs font-medium text-slate-500">
                km
              </span>
            </div>

            <div className="inline-flex rounded-lg bg-slate-100 p-0.5 text-xs font-semibold">
              {([10, 5] as TolerancePct[]).map((tol) => (
                <button
                  key={tol}
                  type="button"
                  onClick={() => onTolerancePctChange(tol)}
                  className={`rounded-md px-2 py-1 transition tabular-nums ${
                    tolerancePct === tol
                      ? 'bg-white text-emerald-700 shadow-2xs'
                      : 'text-slate-500 hover:text-slate-800'
                  }`}
                >
                  ±{tol}%
                </button>
              ))}
            </div>
          </div>
        </div>

        <div className="mt-2.5">
          <input
            type="range"
            min={2}
            max={150}
            step={1}
            value={Math.min(150, Math.max(2, lengthKm))}
            onChange={(e) => onLengthKmChange(Number(e.target.value))}
            aria-label="Suwak docelowego dystansu w kilometrach"
            className="h-2 w-full cursor-pointer appearance-none rounded-lg bg-slate-200 accent-emerald-600"
          />
          <div className="mt-1 flex justify-between text-[10px] text-slate-400 tabular-nums">
            <span>2 km</span>
            <span>50 km</span>
            <span>100 km</span>
            <span>150 km</span>
          </div>
        </div>
      </div>

      {/* Collapsible Surfaces & Roads accordion */}
      <div className="overflow-hidden rounded-xl border border-slate-200 bg-white">
        <button
          type="button"
          onClick={() => setFiltersOpen((prev) => !prev)}
          className="flex w-full items-center justify-between px-3.5 py-2.5 text-left transition hover:bg-slate-50"
          aria-expanded={filtersOpen}
        >
          <div className="flex items-center gap-2">
            <SlidersHorizontal className="h-4 w-4 text-emerald-600" />
            <span className="text-xs font-semibold tracking-wide text-slate-800 uppercase">
              Nawierzchnie i drogi
            </span>
          </div>
          <div className="flex items-center gap-2">
            <span className="rounded-full bg-slate-100 px-2 py-0.5 text-[10px] font-semibold text-slate-600">
              {surfaceMode === 'STRICT' ? 'Ścisły' : 'Preferuj'}
            </span>
            {filtersOpen ? (
              <ChevronUp className="h-4 w-4 text-slate-400" />
            ) : (
              <ChevronDown className="h-4 w-4 text-slate-400" />
            )}
          </div>
        </button>

        {filtersOpen && (
          <div className="space-y-3.5 border-t border-slate-100 px-3.5 py-3">
            {/* 5 Surface rows */}
            <div className="space-y-2">
              {SURFACE_FILTER_ROWS.map((row) => {
                const current = surfaces[row.key];
                return (
                  <div
                    key={row.key}
                    className="flex items-center justify-between gap-2 text-xs"
                  >
                    <div className="flex min-w-0 items-center gap-2">
                      <span
                        className="h-2.5 w-2.5 shrink-0 rounded-full"
                        style={{ backgroundColor: row.color }}
                      />
                      <span className="truncate font-medium text-slate-700">{row.label}</span>
                    </div>

                    <div className="inline-flex shrink-0 rounded-lg bg-slate-100 p-0.5">
                      {SURFACE_PILL_OPTIONS.map((opt) => {
                        const selected = current === opt.value;
                        const activeStyle =
                          opt.value === 'PREFER'
                            ? 'bg-emerald-600 text-white'
                            : opt.value === 'AVOID'
                              ? 'bg-rose-600 text-white'
                              : 'bg-white text-slate-800 shadow-2xs';
                        return (
                          <button
                            key={opt.value}
                            type="button"
                            onClick={() => onSurfacePrefChange(row.key, opt.value)}
                            className={`rounded-md px-2 py-1 text-[11px] font-medium transition ${
                              selected ? activeStyle : 'text-slate-500 hover:text-slate-800'
                            }`}
                          >
                            {opt.label}
                          </button>
                        );
                      })}
                    </div>
                  </div>
                );
              })}
            </div>

            {/* Surface mode toggle */}
            <div className="flex items-center justify-between gap-2 border-t border-slate-100 pt-3">
              <div>
                <div className="text-xs font-semibold text-slate-800">Tryb nawierzchni</div>
                <div className="text-[11px] text-slate-500">
                  {surfaceMode === 'STRICT'
                    ? 'Twarde wykluczenie niechcianych nawierzchni'
                    : 'Elastyczne dopasowanie do dystansu'}
                </div>
              </div>
              <div className="inline-flex rounded-lg bg-slate-100 p-0.5 text-xs font-semibold">
                <button
                  type="button"
                  onClick={() => onSurfaceModeChange('PREFER')}
                  className={`rounded-md px-2.5 py-1 transition ${
                    surfaceMode === 'PREFER'
                      ? 'bg-white text-slate-900 shadow-2xs'
                      : 'text-slate-500 hover:text-slate-800'
                  }`}
                >
                  Preferuj
                </button>
                <button
                  type="button"
                  onClick={() => onSurfaceModeChange('STRICT')}
                  className={`rounded-md px-2.5 py-1 transition ${
                    surfaceMode === 'STRICT'
                      ? 'bg-slate-900 text-white shadow-2xs'
                      : 'text-slate-500 hover:text-slate-800'
                  }`}
                >
                  Ścisły
                </button>
              </div>
            </div>

            {/* Avoid busy roads switch */}
            <label className="flex cursor-pointer items-center justify-between gap-3 border-t border-slate-100 pt-3">
              <div>
                <div className="text-xs font-semibold text-slate-800">
                  Unikaj ruchliwych dróg (DK)
                </div>
                <div className="text-[11px] text-slate-500">
                  Autostrady i ekspresówki są zawsze wyłączone
                </div>
              </div>
              <input
                type="checkbox"
                checked={avoidBusyRoads}
                onChange={(e) => onAvoidBusyRoadsChange(e.target.checked)}
                className="h-4 w-4 rounded border-slate-300 accent-emerald-600"
              />
            </label>

            {/* Elevation preference */}
            <div className="border-t border-slate-100 pt-3">
              <div className="mb-1.5 flex items-center gap-1.5 text-xs font-semibold text-slate-800">
                <Mountain className="h-3.5 w-3.5 text-emerald-600" />
                <span>Profil wysokościowy</span>
              </div>
              <div className="grid grid-cols-3 gap-1 rounded-lg bg-slate-100 p-0.5 text-xs font-medium">
                {ELEVATION_OPTIONS.map((opt) => (
                  <button
                    key={opt.value}
                    type="button"
                    onClick={() => onElevationPreferenceChange(opt.value)}
                    className={`rounded-md py-1.5 transition ${
                      elevationPreference === opt.value
                        ? 'bg-white font-semibold text-emerald-700 shadow-2xs'
                        : 'text-slate-600 hover:text-slate-900'
                    }`}
                  >
                    {opt.label}
                  </button>
                ))}
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Action buttons */}
      <div className="flex items-center gap-2">
        <button
          type="submit"
          disabled={!canSubmit}
          className="inline-flex flex-1 items-center justify-center gap-2 rounded-xl bg-emerald-600 px-4 py-3 text-sm font-bold text-white shadow-sm transition hover:bg-emerald-700 focus:outline-none focus:ring-2 focus:ring-emerald-500/40 disabled:cursor-not-allowed disabled:bg-slate-300 disabled:text-slate-500"
        >
          {isLoading ? (
            <>
              <Loader2 className="h-4 w-4 animate-spin" />
              <span>Wyznaczanie trasy...</span>
            </>
          ) : (
            <span>Wyznacz trasę</span>
          )}
        </button>

        {(hasResults || (start && (isLoop || target))) && (
          <button
            type="button"
            onClick={onShuffleVariants}
            disabled={!canSubmit}
            title="Losuj inne warianty trasy (nowy seed)"
            className="inline-flex items-center justify-center gap-1.5 rounded-xl border border-slate-200 bg-white px-3.5 py-3 text-xs font-semibold text-slate-700 shadow-xs transition hover:border-slate-300 hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <Shuffle className="h-4 w-4 text-emerald-600" />
            <span className="hidden sm:inline">Inne warianty</span>
          </button>
        )}
      </div>
    </form>
  );
}
