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
      <div
        className="y2k-track-liquid grid grid-cols-2 gap-1 p-1"
        role="tablist"
        aria-label="Tryb trasy"
      >
        <button
          type="button"
          role="tab"
          aria-selected={mode === 'ONE_WAY'}
          onClick={() => onModeChange('ONE_WAY')}
          className={`rounded-[15px_11px_16px_12px/12px_15px_11px_16px] px-3 py-1.5 font-y2k text-[11px] font-bold tracking-wide transition ${
            mode === 'ONE_WAY'
              ? 'y2k-btn-silver text-[#0b2266]'
              : 'text-blue-200/85 hover:text-white'
          }`}
        >
          W jedną stronę
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={mode === 'LOOP'}
          onClick={() => onModeChange('LOOP')}
          className={`rounded-[12px_16px_11px_15px/15px_12px_16px_11px] px-3 py-1.5 font-y2k text-[11px] font-bold tracking-wide transition ${
            mode === 'LOOP'
              ? 'y2k-btn-silver text-[#0b2266]'
              : 'text-blue-200/85 hover:text-white'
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
          badgeColorClass="bg-gradient-to-b from-sky-200 via-blue-500 to-blue-900 text-white"
          placeholder="np. Kraków, Warszawa, Gdańsk..."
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
              className="y2k-btn-glass -my-1.5 inline-flex items-center gap-1 px-2.5 py-1 text-[11px] font-semibold text-blue-100 disabled:opacity-40"
            >
              <ArrowUpDown className="h-3 w-3 text-sky-300" />
              <span>Zamień A ↔ B</span>
            </button>
          </div>
        )}

        <div>
          <LocationInput
            id="route-target-input"
            label={isLoop ? 'Cel / Kierunek (opcjonalnie)' : 'Cel'}
            badgeText="B"
            badgeColorClass="bg-gradient-to-b from-white via-slate-200 to-indigo-400 text-[#0b2266]"
            placeholder={
              isLoop
                ? 'Opcjonalnie: np. Wieliczka, Sopot, Tyczyn...'
                : 'Wpisz miasto, ulicę lub miejsce...'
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
            <p className="mt-1.5 text-[11px] leading-snug text-blue-200/80">
              Opcjonalnie: zostaw puste, aby wygenerować pętle w różnych kierunkach, lub wskaż cel/kierunek.
            </p>
          )}
        </div>
      </div>

      {/* Activity presets — puffy organic liquid-chrome tiles */}
      <div>
        <div className="mb-1.5 font-y2k text-[10px] font-bold tracking-[0.14em] text-blue-100/90 uppercase">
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
                className={`y2k-tile-liquid flex flex-col items-center justify-center gap-1.5 px-1.5 py-2.5 text-center ${
                  isActive ? 'y2k-tile-active text-white' : 'text-blue-100 hover:text-white'
                }`}
              >
                <Icon className={`h-4 w-4 ${isActive ? 'drop-shadow-[0_1px_4px_rgba(255,255,255,0.65)]' : 'text-sky-200'}`} />
                <span className="text-[11px] font-bold leading-none tracking-tight">{preset.label}</span>
              </button>
            );
          })}
        </div>
      </div>

      {/* Target distance + Tolerance */}
      <div className="y2k-card-liquid p-3.5">
        <div className="flex items-center justify-between gap-2">
          <label
            htmlFor="route-length-input"
            className="font-y2k text-[10px] font-bold tracking-[0.12em] text-blue-100/90 uppercase"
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
                className="y2k-input w-20 px-2.5 py-1 pr-7 text-right text-sm font-bold text-white tabular-nums"
              />
              <span className="pointer-events-none absolute right-2 text-xs font-semibold text-blue-200/80">
                km
              </span>
            </div>

            <div className="y2k-track-liquid inline-flex p-0.5 text-xs font-bold">
              {([10, 5] as TolerancePct[]).map((tol) => (
                <button
                  key={tol}
                  type="button"
                  onClick={() => onTolerancePctChange(tol)}
                  className={`rounded-full px-2 py-1 transition tabular-nums ${
                    tolerancePct === tol
                      ? 'bg-gradient-to-b from-white to-blue-200 text-[#0b2266] shadow-xs'
                      : 'text-blue-200/80 hover:text-white'
                  }`}
                >
                  ±{tol}%
                </button>
              ))}
            </div>
          </div>
        </div>

        <div className="mt-3">
          <input
            type="range"
            min={2}
            max={150}
            step={1}
            value={Math.min(150, Math.max(2, lengthKm))}
            onChange={(e) => onLengthKmChange(Number(e.target.value))}
            aria-label="Suwak docelowego dystansu w kilometrach"
            className="y2k-range w-full cursor-pointer"
          />
          <div className="mt-1.5 flex justify-between text-[10px] font-medium text-blue-200/75 tabular-nums">
            <span>2 km</span>
            <span>50 km</span>
            <span>100 km</span>
            <span>150 km</span>
          </div>
        </div>
      </div>

      {/* Collapsible Surfaces & Roads accordion */}
      <div className="y2k-card-liquid y2k-card-liquid-alt overflow-hidden">
        <button
          type="button"
          onClick={() => setFiltersOpen((prev) => !prev)}
          className="flex w-full items-center justify-between px-4 py-3 text-left transition hover:bg-white/5"
          aria-expanded={filtersOpen}
        >
          <div className="flex items-center gap-2">
            <SlidersHorizontal className="h-4 w-4 text-sky-300" />
            <span className="font-y2k text-[11px] font-bold tracking-[0.11em] text-white uppercase">
              Nawierzchnie i drogi
            </span>
          </div>
          <div className="flex items-center gap-2">
            <span className="rounded-full border border-blue-200/40 bg-blue-950/60 px-2.5 py-0.5 text-[10px] font-bold text-blue-100">
              {surfaceMode === 'STRICT' ? 'Ścisły' : 'Preferuj'}
            </span>
            {filtersOpen ? (
              <ChevronUp className="h-4 w-4 text-blue-200" />
            ) : (
              <ChevronDown className="h-4 w-4 text-blue-200" />
            )}
          </div>
        </button>

        {filtersOpen && (
          <div className="space-y-3.5 border-t border-blue-200/20 px-4 py-3.5">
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
                        className="h-2.5 w-2.5 shrink-0 rounded-full ring-1 ring-white/80"
                        style={{ backgroundColor: row.color }}
                      />
                      <span className="truncate font-medium text-blue-50">{row.label}</span>
                    </div>

                    <div className="y2k-track-liquid inline-flex shrink-0 p-0.5">
                      {SURFACE_PILL_OPTIONS.map((opt) => {
                        const selected = current === opt.value;
                        const activeStyle =
                          opt.value === 'PREFER'
                            ? 'bg-gradient-to-b from-sky-300 via-blue-500 to-blue-700 text-white shadow-xs'
                            : opt.value === 'AVOID'
                              ? 'bg-gradient-to-b from-rose-400 to-rose-700 text-white shadow-xs'
                              : 'bg-gradient-to-b from-white to-blue-100 text-[#0b2266] shadow-xs';
                        return (
                          <button
                            key={opt.value}
                            type="button"
                            onClick={() => onSurfacePrefChange(row.key, opt.value)}
                            className={`rounded-full px-2 py-1 text-[11px] font-semibold transition ${
                              selected ? activeStyle : 'text-blue-200/80 hover:text-white'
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
            <div className="flex items-center justify-between gap-2 border-t border-blue-200/20 pt-3">
              <div>
                <div className="text-xs font-bold text-white">Tryb nawierzchni</div>
                <div className="text-[11px] text-blue-200/80">
                  {surfaceMode === 'STRICT'
                    ? 'Twarde wykluczenie niechcianych nawierzchni'
                    : 'Elastyczne dopasowanie do dystansu'}
                </div>
              </div>
              <div className="y2k-track-liquid inline-flex p-0.5 text-xs font-bold">
                <button
                  type="button"
                  onClick={() => onSurfaceModeChange('PREFER')}
                  className={`rounded-full px-2.5 py-1 transition ${
                    surfaceMode === 'PREFER'
                      ? 'bg-gradient-to-b from-white to-blue-100 text-[#0b2266] shadow-xs'
                      : 'text-blue-200/80 hover:text-white'
                  }`}
                >
                  Preferuj
                </button>
                <button
                  type="button"
                  onClick={() => onSurfaceModeChange('STRICT')}
                  className={`rounded-full px-2.5 py-1 transition ${
                    surfaceMode === 'STRICT'
                      ? 'bg-gradient-to-b from-sky-300 via-blue-600 to-blue-900 text-white shadow-xs'
                      : 'text-blue-200/80 hover:text-white'
                  }`}
                >
                  Ścisły
                </button>
              </div>
            </div>

            {/* Avoid busy roads switch */}
            <label className="flex cursor-pointer items-center justify-between gap-3 border-t border-blue-200/20 pt-3">
              <div>
                <div className="text-xs font-bold text-white">
                  Unikaj ruchliwych dróg (DK)
                </div>
                <div className="text-[11px] text-blue-200/80">
                  Autostrady i ekspresówki są zawsze wyłączone
                </div>
              </div>
              <input
                type="checkbox"
                checked={avoidBusyRoads}
                onChange={(e) => onAvoidBusyRoadsChange(e.target.checked)}
                className="h-4 w-4 rounded border-blue-200/50 accent-sky-400"
              />
            </label>

            {/* Elevation preference */}
            <div className="border-t border-blue-200/20 pt-3">
              <div className="mb-1.5 flex items-center gap-1.5 text-xs font-bold text-white">
                <Mountain className="h-3.5 w-3.5 text-sky-300" />
                <span>Profil wysokościowy</span>
              </div>
              <div className="y2k-track-liquid grid grid-cols-3 gap-1 p-0.5 text-xs font-semibold">
                {ELEVATION_OPTIONS.map((opt) => (
                  <button
                    key={opt.value}
                    type="button"
                    onClick={() => onElevationPreferenceChange(opt.value)}
                    className={`rounded-full py-1.5 transition ${
                      elevationPreference === opt.value
                        ? 'bg-gradient-to-b from-white to-blue-100 font-bold text-[#0b2266] shadow-xs'
                        : 'text-blue-200/80 hover:text-white'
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

      {/* Action buttons — glossy 3D liquid-chrome CTA + silver-chrome shuffle */}
      <div className="flex items-center gap-2">
        <button
          type="submit"
          disabled={!canSubmit}
          className="y2k-cta-chrome inline-flex flex-1 items-center justify-center gap-2 px-4 py-3 font-y2k text-xs font-extrabold tracking-wider text-white uppercase focus:outline-none focus:ring-2 focus:ring-white/60 disabled:cursor-not-allowed disabled:text-blue-200/60"
        >
          {isLoading ? (
            <>
              <Loader2 className="h-4 w-4 animate-spin" />
              <span>Wyznaczanie trasy...</span>
            </>
          ) : (
            <span className="relative z-10 drop-shadow-[0_1px_4px_rgba(6,19,61,0.5)]">
              Wyznacz trasę
            </span>
          )}
        </button>

        {(hasResults || (start && (isLoop || target))) && (
          <button
            type="button"
            onClick={onShuffleVariants}
            disabled={!canSubmit}
            title="Losuj inne warianty trasy (nowy seed)"
            className="y2k-btn-silver inline-flex items-center justify-center gap-1.5 px-3.5 py-3 text-xs font-bold disabled:cursor-not-allowed disabled:opacity-45"
          >
            <Shuffle className="h-4 w-4 text-blue-700" />
            <span className="hidden sm:inline">Inne warianty</span>
          </button>
        )}
      </div>
    </form>
  );
}
