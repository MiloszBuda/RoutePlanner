import { useEffect, useRef, useState } from 'react';
import { Crosshair, Loader2, MapPin, Navigation, X } from 'lucide-react';
import { geocodeSearch } from '../services/api';
import type { GeocodeResult, LatLng, LocationPoint } from '../types/api';
import { formatCoords } from '../utils/geometry';

interface LocationInputProps {
  id: string;
  label: string;
  badgeText: 'A' | 'B';
  badgeColorClass: string;
  placeholder: string;
  value: LocationPoint | null;
  onChange: (point: LocationPoint | null) => void;
  isActivePin: boolean;
  onSelectPinMode: () => void;
  biasCenter?: LatLng;
}

export function LocationInput({
  id,
  label,
  badgeText,
  badgeColorClass,
  placeholder,
  value,
  onChange,
  isActivePin,
  onSelectPinMode,
  biasCenter,
}: LocationInputProps) {
  const [query, setQuery] = useState(value?.label ?? '');
  const [suggestions, setSuggestions] = useState<GeocodeResult[]>([]);
  const [isOpen, setIsOpen] = useState(false);
  const [isSearching, setIsSearching] = useState(false);
  const [isLocating, setIsLocating] = useState(false);
  const [geoError, setGeoError] = useState<string | null>(null);
  const [activeIdx, setActiveIdx] = useState(-1);

  const containerRef = useRef<HTMLDivElement>(null);
  const skipNextFetchRef = useRef(false);
  const queryRef = useRef(query);
  queryRef.current = query;
  const lastEmittedValueRef = useRef<LocationPoint | null>(value);
  const biasCenterRef = useRef<LatLng | undefined>(biasCenter);
  biasCenterRef.current = biasCenter;

  const setQuerySkippingFetch = (nextLabel: string) => {
    if (nextLabel !== queryRef.current) {
      skipNextFetchRef.current = true;
      setQuery(nextLabel);
    }
  };

  // Sync external changes (map click, swap, URL load, history load) without clobbering user edits
  useEffect(() => {
    if (value === lastEmittedValueRef.current) {
      return;
    }
    lastEmittedValueRef.current = value;
    const nextLabel = value?.label ?? '';
    setQuerySkippingFetch(nextLabel);
    setSuggestions([]);
    setIsOpen(false);
    setGeoError(null);
  }, [value]);

  // Close dropdown on outside click
  useEffect(() => {
    function handleOutsideClick(e: MouseEvent) {
      if (containerRef.current && !containerRef.current.contains(e.target as Node)) {
        setIsOpen(false);
      }
    }
    document.addEventListener('mousedown', handleOutsideClick);
    return () => document.removeEventListener('mousedown', handleOutsideClick);
  }, []);

  // Debounced Photon autocomplete (350 ms) — biasCenter read from ref so map moves never trigger re-fetch
  useEffect(() => {
    if (skipNextFetchRef.current) {
      skipNextFetchRef.current = false;
      return;
    }

    const trimmed = query.trim();
    if (trimmed.length < 2) {
      setSuggestions([]);
      setIsOpen(false);
      setIsSearching(false);
      return;
    }

    const controller = new AbortController();
    const timer = window.setTimeout(async () => {
      setIsSearching(true);
      try {
        const res = await geocodeSearch(trimmed, biasCenterRef.current, controller.signal);
        if (controller.signal.aborted) return;
        setSuggestions(res.results ?? []);
        setActiveIdx(-1);
        setIsOpen(true);
      } catch (err) {
        if (controller.signal.aborted || (err as Error).name === 'AbortError') return;
        setSuggestions([]);
      } finally {
        if (!controller.signal.aborted) {
          setIsSearching(false);
        }
      }
    }, 350);

    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [query]);

  const emitPoint = (point: LocationPoint | null) => {
    lastEmittedValueRef.current = point;
    onChange(point);
  };

  const handleSelectSuggestion = (item: GeocodeResult) => {
    const displayLabel = item.label || item.name;
    setQuerySkippingFetch(displayLabel);
    setSuggestions([]);
    setIsOpen(false);
    setGeoError(null);
    emitPoint({
      lat: item.lat,
      lng: item.lng,
      label: displayLabel,
    });
  };

  const handleUseGps = () => {
    setGeoError(null);
    if (!('geolocation' in navigator)) {
      setGeoError('Twoja przeglądarka nie obsługuje lokalizacji GPS.');
      return;
    }

    setIsLocating(true);
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        const { latitude, longitude } = pos.coords;
        const gpsLabel = `Moja lokalizacja (${formatCoords(latitude, longitude)})`;
        setQuerySkippingFetch(gpsLabel);
        setSuggestions([]);
        setIsOpen(false);
        setIsLocating(false);
        emitPoint({
          lat: latitude,
          lng: longitude,
          label: gpsLabel,
        });
      },
      (err) => {
        setIsLocating(false);
        if (err.code === err.PERMISSION_DENIED) {
          setGeoError('Brak zgody na lokalizację GPS. Zezwól w ustawieniach przeglądarki.');
        } else if (err.code === err.POSITION_UNAVAILABLE) {
          setGeoError('Nie udało się ustalić pozycji GPS. Sprawdź sygnał lokalizacji.');
        } else if (err.code === err.TIMEOUT) {
          setGeoError('Przekroczono czas oczekiwania na sygnał GPS. Spróbuj ponownie.');
        } else {
          setGeoError('Nie udało się pobrać lokalizacji GPS.');
        }
      },
      { enableHighAccuracy: true, timeout: 10000, maximumAge: 30000 },
    );
  };

  const handleKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (!isOpen || suggestions.length === 0) return;
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActiveIdx((prev) => (prev + 1) % suggestions.length);
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActiveIdx((prev) => (prev <= 0 ? suggestions.length - 1 : prev - 1));
    } else if (e.key === 'Enter') {
      e.preventDefault();
      handleSelectSuggestion(suggestions[activeIdx >= 0 ? activeIdx : 0]);
    } else if (e.key === 'Escape') {
      setIsOpen(false);
    }
  };

  return (
    <div ref={containerRef} className="relative">
      <div className="mb-1 flex items-center justify-between gap-2">
        <label htmlFor={id} className="text-xs font-semibold tracking-wide text-slate-600 uppercase">
          {label}
        </label>
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={onSelectPinMode}
            title="Kliknij na mapie, aby ustawić ten punkt"
            className={`inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-medium transition ${
              isActivePin
                ? 'bg-emerald-100 text-emerald-800 ring-1 ring-emerald-400'
                : 'text-slate-500 hover:bg-slate-100 hover:text-slate-800'
            }`}
          >
            <MapPin className="h-3 w-3" />
            <span>{isActivePin ? 'Kliknij mapę' : 'Z mapy'}</span>
          </button>
          <button
            type="button"
            onClick={handleUseGps}
            disabled={isLocating}
            title="Użyj bieżącej lokalizacji GPS"
            className="inline-flex items-center gap-1 rounded-md bg-slate-100 px-2 py-0.5 text-[11px] font-medium text-slate-700 transition hover:bg-emerald-50 hover:text-emerald-700 disabled:opacity-60"
          >
            {isLocating ? (
              <Loader2 className="h-3 w-3 animate-spin" />
            ) : (
              <Crosshair className="h-3 w-3" />
            )}
            <span>Mój GPS</span>
          </button>
        </div>
      </div>

      <div className="relative flex items-center">
        <span
          className={`pointer-events-none absolute left-2.5 flex h-6 w-6 items-center justify-center rounded-full text-xs font-bold text-white shadow-sm ${badgeColorClass}`}
        >
          {badgeText}
        </span>
        <input
          id={id}
          type="text"
          value={query}
          onChange={(e) => {
            const nextQuery = e.target.value;
            setQuery(nextQuery);
            setGeoError(null);
            // Clear stale coordinates as soon as user edits text away from selected point
            if (value !== null && nextQuery !== value.label) {
              emitPoint(null);
            }
          }}
          onFocus={() => {
            if (suggestions.length > 0) setIsOpen(true);
          }}
          onKeyDown={handleKeyDown}
          placeholder={placeholder}
          autoComplete="off"
          className={`w-full rounded-xl border bg-white py-2.5 pr-9 pl-10 text-sm text-slate-900 shadow-xs transition placeholder:text-slate-400 focus:outline-none ${
            isActivePin
              ? 'border-emerald-500 ring-2 ring-emerald-500/20'
              : 'border-slate-200 focus:border-emerald-500 focus:ring-2 focus:ring-emerald-500/20'
          }`}
        />
        <div className="absolute right-2.5 flex items-center">
          {isSearching ? (
            <Loader2 className="h-4 w-4 animate-spin text-slate-400" />
          ) : query ? (
            <button
              type="button"
              onClick={() => {
                setQuerySkippingFetch('');
                setSuggestions([]);
                setIsOpen(false);
                setGeoError(null);
                emitPoint(null);
              }}
              aria-label={`Wyczyść pole ${label}`}
              className="rounded-full p-0.5 text-slate-400 transition hover:bg-slate-100 hover:text-slate-700"
            >
              <X className="h-4 w-4" />
            </button>
          ) : null}
        </div>
      </div>

      {geoError && (
        <p className="mt-1 text-xs font-medium text-rose-600" role="alert">
          {geoError}
        </p>
      )}

      {isOpen && (
        <div className="absolute right-0 left-0 z-30 mt-1 max-h-60 overflow-y-auto rounded-xl border border-slate-200 bg-white py-1 shadow-xl">
          {suggestions.length === 0 ? (
            <div className="px-3 py-2 text-xs text-slate-500">
              Brak wyników dla „{query.trim()}”. Wskaż punkt bezpośrednio na mapie.
            </div>
          ) : (
            suggestions.map((item, idx) => (
              <button
                key={`${item.lat}-${item.lng}-${idx}`}
                type="button"
                onMouseDown={(e) => {
                  e.preventDefault();
                  handleSelectSuggestion(item);
                }}
                className={`flex w-full items-start gap-2.5 px-3 py-2 text-left transition ${
                  idx === activeIdx ? 'bg-emerald-50 text-emerald-950' : 'hover:bg-slate-50'
                }`}
              >
                <Navigation className="mt-0.5 h-3.5 w-3.5 shrink-0 text-slate-400" />
                <div className="min-w-0 flex-1">
                  <div className="truncate text-sm font-medium text-slate-800">{item.name}</div>
                  {item.label && item.label !== item.name && (
                    <div className="truncate text-xs text-slate-500">{item.label}</div>
                  )}
                </div>
              </button>
            ))
          )}
        </div>
      )}
    </div>
  );
}
