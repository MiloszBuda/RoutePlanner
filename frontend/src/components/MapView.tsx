import { useEffect, useRef, useState } from 'react';
import maplibregl from 'maplibre-gl';
import { Crosshair, Layers, Loader2, Maximize2 } from 'lucide-react';
import {
  DEFAULT_MAP_CENTER,
  DEFAULT_MAP_ZOOM,
  SURFACE_CATEGORY_ORDER,
  SURFACE_META,
} from '../constants/presets';
import type {
  ActivePinMode,
  BoundingBox,
  HoverRoutePoint,
  LatLng,
  LocationPoint,
  RouteMode,
  RouteVariant,
} from '../types/api';
import { buildSurfaceSegmentsGeoJson, haversineMeters } from '../utils/geometry';

const MAP_STYLE_URL = 'https://tiles.openfreemap.org/styles/liberty';

interface MapViewProps {
  mode: RouteMode;
  start: LocationPoint | null;
  target: LocationPoint | null;
  turnaroundPoint: LatLng | null;
  routes: RouteVariant[];
  selectedRouteId: string | null;
  hoverPoint: HoverRoutePoint | null;
  activePinMode: ActivePinMode;
  mobileSheetExpanded?: boolean;
  regionBbox?: BoundingBox;
  onMapClick: (coords: LatLng) => void;
  onStartDragEnd: (coords: LatLng) => void;
  onTargetDragEnd: (coords: LatLng) => void;
  onSelectRoute: (routeId: string) => void;
}

function createPinElement(letter: 'A' | 'B', bgHex: string, title: string): HTMLDivElement {
  const wrapper = document.createElement('div');
  wrapper.className = 'group cursor-grab active:cursor-grabbing';
  wrapper.title = title;
  wrapper.innerHTML = `
    <div style="
      width: 32px;
      height: 32px;
      border-radius: 9999px;
      background: ${bgHex};
      border: 3px solid #ffffff;
      box-shadow: 0 4px 12px rgba(15, 23, 42, 0.35);
      display: flex;
      align-items: center;
      justify-content: center;
      color: #ffffff;
      font-weight: 800;
      font-size: 13px;
      font-family: system-ui, -apple-system, sans-serif;
    ">${letter}</div>
  `;
  return wrapper;
}

function createTurnaroundElement(): HTMLDivElement {
  const wrapper = document.createElement('div');
  wrapper.setAttribute('data-testid', 'turnaround-marker');
  wrapper.title = 'Punkt nawrotu pętli';
  wrapper.innerHTML = `
    <div style="
      width: 26px;
      height: 26px;
      border-radius: 9999px;
      background: #4f46e5;
      border: 2.5px solid #ffffff;
      box-shadow: 0 3px 10px rgba(15, 23, 42, 0.35);
      display: flex;
      align-items: center;
      justify-content: center;
      color: #ffffff;
      font-weight: 800;
      font-size: 13px;
      line-height: 1;
      font-family: system-ui, -apple-system, sans-serif;
    ">↺</div>
  `;
  return wrapper;
}

const EMPTY_FC: GeoJSON.FeatureCollection = {
  type: 'FeatureCollection',
  features: [],
};

export function MapView({
  mode,
  start,
  target,
  turnaroundPoint,
  routes,
  selectedRouteId,
  hoverPoint,
  activePinMode,
  mobileSheetExpanded = false,
  regionBbox,
  onMapClick,
  onStartDragEnd,
  onTargetDragEnd,
  onSelectRoute,
}: MapViewProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const mapRef = useRef<maplibregl.Map | null>(null);
  const styleReadyRef = useRef(false);
  const startMarkerRef = useRef<maplibregl.Marker | null>(null);
  const targetMarkerRef = useRef<maplibregl.Marker | null>(null);
  const turnaroundMarkerRef = useRef<maplibregl.Marker | null>(null);
  const lastFittedRouteKeyRef = useRef<string>('');

  const [legendOpen, setLegendOpen] = useState<boolean>(() =>
    typeof window !== 'undefined' ? window.innerWidth >= 1024 : true,
  );
  const [locatingUser, setLocatingUser] = useState(false);
  const [gpsToast, setGpsToast] = useState<string | null>(null);

  // Latest callbacks & route state in refs to avoid recreating map instance or stale closure on style load
  const onMapClickRef = useRef(onMapClick);
  const onSelectRouteRef = useRef(onSelectRoute);
  const onStartDragEndRef = useRef(onStartDragEnd);
  const onTargetDragEndRef = useRef(onTargetDragEnd);
  const routesRef = useRef(routes);
  const selectedRouteIdRef = useRef(selectedRouteId);
  const hoverPointRef = useRef(hoverPoint);
  const activePinModeRef = useRef(activePinMode);
  const mobileSheetExpandedRef = useRef(mobileSheetExpanded);
  onMapClickRef.current = onMapClick;
  onSelectRouteRef.current = onSelectRoute;
  onStartDragEndRef.current = onStartDragEnd;
  onTargetDragEndRef.current = onTargetDragEnd;
  routesRef.current = routes;
  selectedRouteIdRef.current = selectedRouteId;
  hoverPointRef.current = hoverPoint;
  activePinModeRef.current = activePinMode;
  mobileSheetExpandedRef.current = mobileSheetExpanded;

  const syncRouteSources = (
    map: maplibregl.Map,
    allRoutes: RouteVariant[],
    selectedId: string | null,
  ) => {
    const unselectedSrc = map.getSource('unselected-routes') as maplibregl.GeoJSONSource | undefined;
    const selectedBaseSrc = map.getSource('selected-route-base') as
      | maplibregl.GeoJSONSource
      | undefined;
    const selectedSrc = map.getSource('selected-route-segments') as
      | maplibregl.GeoJSONSource
      | undefined;
    if (!unselectedSrc || !selectedBaseSrc || !selectedSrc) return;

    const unselectedFeatures: GeoJSON.Feature[] = allRoutes
      .filter((r) => r.id !== selectedId)
      .map((r) => ({
        type: 'Feature',
        properties: { id: r.id, rank: r.rank },
        geometry: {
          type: 'LineString',
          coordinates: r.geometry.coordinates.map(([lng, lat]) => [lng, lat]),
        },
      }));

    unselectedSrc.setData({
      type: 'FeatureCollection',
      features: unselectedFeatures,
    });

    const selected = allRoutes.find((r) => r.id === selectedId) ?? allRoutes[0];
    if (selected && selected.geometry.coordinates.length >= 2) {
      selectedBaseSrc.setData({
        type: 'FeatureCollection',
        features: [
          {
            type: 'Feature',
            properties: { id: selected.id },
            geometry: {
              type: 'LineString',
              coordinates: selected.geometry.coordinates.map(([lng, lat]) => [lng, lat]),
            },
          },
        ],
      });
      selectedSrc.setData(buildSurfaceSegmentsGeoJson(selected) as unknown as GeoJSON.FeatureCollection);
    } else {
      selectedBaseSrc.setData(EMPTY_FC);
      selectedSrc.setData(EMPTY_FC);
    }
  };

  // Initialize MapLibre GL map
  useEffect(() => {
    const container = containerRef.current;
    if (!container) return;

    const map = new maplibregl.Map({
      container,
      style: MAP_STYLE_URL,
      center: DEFAULT_MAP_CENTER,
      zoom: DEFAULT_MAP_ZOOM,
      attributionControl: false,
    });

    map.addControl(new maplibregl.NavigationControl({ showCompass: true }), 'top-right');
    map.addControl(new maplibregl.ScaleControl({ maxWidth: 120, unit: 'metric' }), 'bottom-right');

    const ensureRouteLayers = () => {
      styleReadyRef.current = true;

      if (!map.getSource('unselected-routes')) {
        // 1. Unselected route variants (clickable)
        map.addSource('unselected-routes', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addLayer({
          id: 'unselected-routes-casing',
          type: 'line',
          source: 'unselected-routes',
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: {
            'line-color': '#ffffff',
            'line-width': 8,
            'line-opacity': 0.55,
          },
        });

        map.addLayer({
          id: 'unselected-routes-line',
          type: 'line',
          source: 'unselected-routes',
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: {
            'line-color': '#475569',
            'line-width': 4.5,
            'line-opacity': 0.55,
          },
        });

        map.addLayer({
          id: 'unselected-routes-hover',
          type: 'line',
          source: 'unselected-routes',
          filter: ['==', ['get', 'id'], ''],
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: {
            'line-color': '#2563eb',
            'line-width': 6,
            'line-opacity': 0.85,
          },
        });

        map.addLayer({
          id: 'unselected-routes-hitbox',
          type: 'line',
          source: 'unselected-routes',
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: {
            'line-color': '#000000',
            'line-width': 22,
            'line-opacity': 0,
          },
        });

        // 2. Selected route: continuous full-geometry casing + surface-colored segments on top
        map.addSource('selected-route-base', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addSource('selected-route-segments', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addLayer({
          id: 'selected-route-casing',
          type: 'line',
          source: 'selected-route-base',
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: {
            'line-color': '#ffffff',
            'line-width': 9,
            'line-opacity': 0.94,
          },
        });

        map.addLayer({
          id: 'selected-route-solid',
          type: 'line',
          source: 'selected-route-segments',
          filter: ['!=', ['get', 'surfaceCategory'], 'UNKNOWN'],
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: {
            'line-color': [
              'match',
              ['get', 'surfaceCategory'],
              'ASPHALT',
              SURFACE_META.ASPHALT.color,
              'PAVING',
              SURFACE_META.PAVING.color,
              'COMPACTED_GRAVEL',
              SURFACE_META.COMPACTED_GRAVEL.color,
              'LOOSE_GRAVEL',
              SURFACE_META.LOOSE_GRAVEL.color,
              'DIRT_FOREST',
              SURFACE_META.DIRT_FOREST.color,
              SURFACE_META.UNKNOWN.color,
            ],
            'line-width': 5.5,
            'line-opacity': 0.96,
          },
        });

        map.addLayer({
          id: 'selected-route-dashed',
          type: 'line',
          source: 'selected-route-segments',
          filter: ['==', ['get', 'surfaceCategory'], 'UNKNOWN'],
          layout: { 'line-join': 'round', 'line-cap': 'butt' },
          paint: {
            'line-color': SURFACE_META.UNKNOWN.color,
            'line-width': 5,
            'line-opacity': 0.92,
            'line-dasharray': [2.2, 1.8],
          },
        });

        // 3. Elevation chart hover point marker
        map.addSource('hover-point', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addLayer({
          id: 'hover-point-halo',
          type: 'circle',
          source: 'hover-point',
          paint: {
            'circle-radius': 11,
            'circle-color': '#10b981',
            'circle-opacity': 0.25,
          },
        });

        map.addLayer({
          id: 'hover-point-dot',
          type: 'circle',
          source: 'hover-point',
          paint: {
            'circle-radius': 6,
            'circle-color': '#059669',
            'circle-stroke-color': '#ffffff',
            'circle-stroke-width': 2.5,
          },
        });

        // 4. User GPS dot
        map.addSource('user-gps', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addLayer({
          id: 'user-gps-halo',
          type: 'circle',
          source: 'user-gps',
          paint: {
            'circle-radius': 14,
            'circle-color': '#2563eb',
            'circle-opacity': 0.2,
          },
        });

        map.addLayer({
          id: 'user-gps-dot',
          type: 'circle',
          source: 'user-gps',
          paint: {
            'circle-radius': 6,
            'circle-color': '#2563eb',
            'circle-stroke-color': '#ffffff',
            'circle-stroke-width': 2.5,
          },
        });

        // Interactive pointer & highlight on wide unselected-route hitbox
        let hoveredRouteId: string | null = null;
        const setHoveredUnselectedRoute = (nextId: string | null) => {
          if (hoveredRouteId === nextId) return;
          hoveredRouteId = nextId;
          if (map.getLayer('unselected-routes-hover')) {
            map.setFilter('unselected-routes-hover', ['==', ['get', 'id'], nextId ?? '']);
          }
        };

        map.on('mouseenter', 'unselected-routes-hitbox', (e) => {
          if (activePinModeRef.current) return;
          map.getCanvas().style.cursor = 'pointer';
          const id = e.features?.[0]?.properties?.id;
          setHoveredUnselectedRoute(typeof id === 'string' ? id : null);
        });
        map.on('mousemove', 'unselected-routes-hitbox', (e) => {
          if (activePinModeRef.current) return;
          map.getCanvas().style.cursor = 'pointer';
          const id = e.features?.[0]?.properties?.id;
          setHoveredUnselectedRoute(typeof id === 'string' ? id : null);
        });
        map.on('mouseleave', 'unselected-routes-hitbox', () => {
          map.getCanvas().style.cursor = activePinModeRef.current ? 'crosshair' : '';
          setHoveredUnselectedRoute(null);
        });
      }

      // Sync any routes/hover state that arrived before style finished loading
      const latestRoutes = routesRef.current;
      const latestSelectedId = selectedRouteIdRef.current;
      syncRouteSources(map, latestRoutes, latestSelectedId);
      if (latestRoutes.length > 0) {
        const batchKey = latestRoutes.map((r) => `${r.id}:${r.distanceKm.toFixed(2)}`).join('|');
        if (batchKey !== lastFittedRouteKeyRef.current) {
          lastFittedRouteKeyRef.current = batchKey;
          fitRoutesInView(map, latestRoutes);
        }
      }

      const latestHover = hoverPointRef.current;
      if (latestHover) {
        const hoverSrc = map.getSource('hover-point') as maplibregl.GeoJSONSource | undefined;
        hoverSrc?.setData({
          type: 'FeatureCollection',
          features: [
            {
              type: 'Feature',
              properties: {},
              geometry: { type: 'Point', coordinates: [latestHover.lng, latestHover.lat] },
            },
          ],
        });
      }
    };

    map.on('style.load', ensureRouteLayers);
    map.on('load', ensureRouteLayers);

    map.on('click', (e) => {
      // Unified click handling: when NOT explicitly picking a pin via "Z mapy", check wide
      // hitbox first so clicking near an unselected variant switches routes instead of moving pins.
      if (!activePinModeRef.current && styleReadyRef.current && map.getLayer('unselected-routes-hitbox')) {
        const bbox: [maplibregl.PointLike, maplibregl.PointLike] = [
          [e.point.x - 10, e.point.y - 10],
          [e.point.x + 10, e.point.y + 10],
        ];
        const hit = map.queryRenderedFeatures(bbox, {
          layers: ['unselected-routes-hitbox'],
        });
        if (hit.length > 0 && typeof hit[0].properties?.id === 'string') {
          if (map.getLayer('unselected-routes-hover')) {
            map.setFilter('unselected-routes-hover', ['==', ['get', 'id'], '']);
          }
          map.getCanvas().style.cursor = '';
          onSelectRouteRef.current(hit[0].properties.id);
          return;
        }
      }
      onMapClickRef.current({ lat: e.lngLat.lat, lng: e.lngLat.lng });
    });

    mapRef.current = map;

    return () => {
      styleReadyRef.current = false;
      startMarkerRef.current?.remove();
      startMarkerRef.current = null;
      targetMarkerRef.current?.remove();
      targetMarkerRef.current = null;
      turnaroundMarkerRef.current?.remove();
      turnaroundMarkerRef.current = null;
      lastFittedRouteKeyRef.current = '';
      map.remove();
      mapRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Update cursor hint when user explicitly chose a pin mode
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;
    map.getCanvas().style.cursor = activePinMode ? 'crosshair' : '';
  }, [activePinMode]);

  // Center gently on regionBbox if provided and far from default (e.g. non-Podkarpackie graph)
  useEffect(() => {
    const map = mapRef.current;
    if (!map || !regionBbox || start || target) return;
    const midLng = (regionBbox.minLng + regionBbox.maxLng) / 2;
    const midLat = (regionBbox.minLat + regionBbox.maxLat) / 2;
    const isPodkarpackie =
      Math.abs(midLat - DEFAULT_MAP_CENTER[1]) < 1.2 &&
      Math.abs(midLng - DEFAULT_MAP_CENTER[0]) < 1.2;
    if (!isPodkarpackie) {
      map.jumpTo({ center: [midLng, midLat], zoom: 10 });
    }
  }, [regionBbox, start, target]);

  // Sync Start marker
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;

    if (!start) {
      startMarkerRef.current?.remove();
      startMarkerRef.current = null;
      return;
    }

    const startTitle =
      mode === 'LOOP'
        ? 'Start / Meta (przeciągnij, aby przesunąć)'
        : 'Start (przeciągnij, aby przesunąć)';

    if (!startMarkerRef.current) {
      const el = createPinElement('A', '#059669', startTitle);
      const marker = new maplibregl.Marker({ element: el, draggable: true })
        .setLngLat([start.lng, start.lat])
        .addTo(map);
      marker.on('dragend', () => {
        const pos = marker.getLngLat();
        onStartDragEndRef.current({ lat: pos.lat, lng: pos.lng });
      });
      startMarkerRef.current = marker;
    } else {
      startMarkerRef.current.getElement().title = startTitle;
      startMarkerRef.current.setLngLat([start.lng, start.lat]);
    }
  }, [start, mode]);

  // Sync Target marker
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;

    if (!target) {
      targetMarkerRef.current?.remove();
      targetMarkerRef.current = null;
      return;
    }

    if (!targetMarkerRef.current) {
      const el = createPinElement('B', '#f97316', 'Cel (przeciągnij, aby przesunąć)');
      const marker = new maplibregl.Marker({ element: el, draggable: true })
        .setLngLat([target.lng, target.lat])
        .addTo(map);
      marker.on('dragend', () => {
        const pos = marker.getLngLat();
        onTargetDragEndRef.current({ lat: pos.lat, lng: pos.lng });
      });
      targetMarkerRef.current = marker;
    } else {
      targetMarkerRef.current.setLngLat([target.lng, target.lat]);
    }
  }, [target]);

  // Sync Loop turnaround marker (↺)
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;

    if (mode !== 'LOOP' || !turnaroundPoint) {
      turnaroundMarkerRef.current?.remove();
      turnaroundMarkerRef.current = null;
      return;
    }

    const overlapsTarget =
      target !== null &&
      haversineMeters(turnaroundPoint.lat, turnaroundPoint.lng, target.lat, target.lng) <= 35;
    const offset: [number, number] = overlapsTarget ? [18, -14] : [0, 0];

    if (!turnaroundMarkerRef.current) {
      const el = createTurnaroundElement();
      turnaroundMarkerRef.current = new maplibregl.Marker({
        element: el,
        draggable: false,
        offset,
      })
        .setLngLat([turnaroundPoint.lng, turnaroundPoint.lat])
        .addTo(map);
    } else {
      turnaroundMarkerRef.current.setOffset(offset);
      turnaroundMarkerRef.current.setLngLat([turnaroundPoint.lng, turnaroundPoint.lat]);
    }
  }, [mode, turnaroundPoint, target]);

  // Sync routes GeoJSON & auto-fit bounds when a new route batch arrives
  useEffect(() => {
    const map = mapRef.current;
    if (!map || !styleReadyRef.current) return;

    syncRouteSources(map, routes, selectedRouteId);

    if (routes.length > 0) {
      const batchKey = routes.map((r) => `${r.id}:${r.distanceKm.toFixed(2)}`).join('|');
      if (batchKey !== lastFittedRouteKeyRef.current) {
        lastFittedRouteKeyRef.current = batchKey;
        fitRoutesInView(map, routes);
      }
    } else {
      lastFittedRouteKeyRef.current = '';
    }
  }, [routes, selectedRouteId]);

  // Sync elevation hover marker
  useEffect(() => {
    const map = mapRef.current;
    if (!map || !styleReadyRef.current) return;
    const src = map.getSource('hover-point') as maplibregl.GeoJSONSource | undefined;
    if (!src) return;

    if (!hoverPoint) {
      src.setData(EMPTY_FC);
      return;
    }

    src.setData({
      type: 'FeatureCollection',
      features: [
        {
          type: 'Feature',
          properties: {},
          geometry: {
            type: 'Point',
            coordinates: [hoverPoint.lng, hoverPoint.lat],
          },
        },
      ],
    });
  }, [hoverPoint]);

  const fitRoutesInView = (map: maplibregl.Map, currentRoutes: RouteVariant[]) => {
    const bounds = new maplibregl.LngLatBounds();
    let hasPoints = false;
    for (const r of currentRoutes) {
      for (const [lng, lat] of r.geometry.coordinates) {
        if (Number.isFinite(lng) && Number.isFinite(lat)) {
          bounds.extend([lng, lat]);
          hasPoints = true;
        }
      }
    }
    if (!hasPoints) return;

    const canvas = map.getCanvas();
    const width = canvas.clientWidth || window.innerWidth;
    const height = canvas.clientHeight || window.innerHeight;
    const isDesktop = width >= 1024;

    let top = isDesktop ? 56 : Math.min(48, Math.floor(height * 0.12));
    let bottom = isDesktop
      ? 56
      : mobileSheetExpandedRef.current
        ? Math.min(220, Math.floor(height * 0.38))
        : 84;
    let left = isDesktop ? Math.min(456, Math.floor(width * 0.45)) : Math.min(28, Math.floor(width * 0.08));
    let right = isDesktop ? 56 : Math.min(28, Math.floor(width * 0.08));

    // Strictly clamp total padding so MapLibre fitBounds never throws on tiny/landscape viewports
    const maxVertPad = Math.max(0, height - 80);
    if (top + bottom > maxVertPad) {
      const ratio = maxVertPad > 0 ? maxVertPad / (top + bottom) : 0;
      top = Math.floor(top * ratio);
      bottom = Math.floor(bottom * ratio);
    }
    const maxHorizPad = Math.max(0, width - 80);
    if (left + right > maxHorizPad) {
      const ratio = maxHorizPad > 0 ? maxHorizPad / (left + right) : 0;
      left = Math.floor(left * ratio);
      right = Math.floor(right * ratio);
    }

    map.fitBounds(bounds, {
      padding: { top, right, bottom, left },
      maxZoom: 15,
      duration: 600,
    });
  };

  const handleShowMyPosition = () => {
    setGpsToast(null);
    if (!('geolocation' in navigator)) {
      setGpsToast('Przeglądarka nie obsługuje GPS.');
      return;
    }
    setLocatingUser(true);
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        setLocatingUser(false);
        const { latitude, longitude } = pos.coords;
        const map = mapRef.current;
        if (!map) return;
        const src = map.getSource('user-gps') as maplibregl.GeoJSONSource | undefined;
        src?.setData({
          type: 'FeatureCollection',
          features: [
            {
              type: 'Feature',
              properties: {},
              geometry: { type: 'Point', coordinates: [longitude, latitude] },
            },
          ],
        });
        map.flyTo({ center: [longitude, latitude], zoom: Math.max(map.getZoom(), 13), duration: 700 });
      },
      () => {
        setLocatingUser(false);
        setGpsToast('Nie udało się odczytać pozycji GPS.');
        window.setTimeout(() => setGpsToast(null), 3500);
      },
      { enableHighAccuracy: true, timeout: 10000 },
    );
  };

  return (
    <div className="relative h-full w-full">
      <div ref={containerRef} className="h-full w-full" aria-label="Mapa interaktywna tras" />

      {/* Active pin mode helper banner */}
      {activePinMode && (
        <div className="pointer-events-none absolute top-4 left-1/2 z-10 -translate-x-1/2 lg:left-[calc(50%+210px)]">
          <div className="rounded-full bg-slate-900/90 px-4 py-1.5 text-xs font-semibold text-white shadow-lg backdrop-blur-xs">
            Kliknij na mapie, aby ustawić punkt{' '}
            <span className={activePinMode === 'start' ? 'text-emerald-400' : 'text-orange-400'}>
              {activePinMode === 'start'
                ? mode === 'LOOP'
                  ? 'Start / Meta (A)'
                  : 'Start (A)'
                : mode === 'LOOP'
                  ? 'Cel / Kierunek (B)'
                  : 'Cel (B)'}
            </span>
          </div>
        </div>
      )}

      {/* Map floating utility controls (top-right below MapLibre nav) */}
      <div className="absolute top-32 right-2.5 z-10 flex flex-col gap-1.5">
        <button
          type="button"
          onClick={handleShowMyPosition}
          disabled={locatingUser}
          title="Pokaż moją pozycję"
          aria-label="Pokaż moją pozycję"
          className="flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-700 shadow-md transition hover:bg-slate-50 hover:text-emerald-700 disabled:opacity-60"
        >
          {locatingUser ? (
            <Loader2 className="h-4 w-4 animate-spin" />
          ) : (
            <Crosshair className="h-4 w-4" />
          )}
        </button>

        {routes.length > 0 && (
          <button
            type="button"
            onClick={() => mapRef.current && fitRoutesInView(mapRef.current, routes)}
            title="Dopasuj widok do trasy"
            aria-label="Dopasuj widok do trasy"
            className="flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-700 shadow-md transition hover:bg-slate-50 hover:text-emerald-700"
          >
            <Maximize2 className="h-4 w-4" />
          </button>
        )}

        <button
          type="button"
          onClick={() => setLegendOpen((prev) => !prev)}
          title="Legenda nawierzchni"
          aria-label="Pokaż lub ukryj legendę nawierzchni"
          className={`flex h-8 w-8 items-center justify-center rounded-lg border shadow-md transition ${
            legendOpen
              ? 'border-emerald-500 bg-emerald-600 text-white'
              : 'border-slate-200 bg-white text-slate-700 hover:bg-slate-50'
          }`}
        >
          <Layers className="h-4 w-4" />
        </button>
      </div>

      {gpsToast && (
        <div className="absolute top-32 right-12 z-20 rounded-lg bg-slate-900/90 px-3 py-1.5 text-xs font-medium text-white shadow-lg">
          {gpsToast}
        </div>
      )}

      {/* Compact Surface Legend overlay (aligned with lg: desktop sidebar breakpoint) */}
      {legendOpen && (
        <div className="pointer-events-auto absolute top-32 right-12 z-10 rounded-xl border border-slate-200/90 bg-white/95 px-3 py-2.5 shadow-lg backdrop-blur-xs lg:top-auto lg:right-2.5 lg:bottom-16">
          <div className="mb-1.5 text-[10px] font-bold tracking-wider text-slate-500 uppercase">
            Nawierzchnia na mapie
          </div>
          <div className="grid grid-cols-2 gap-x-3 gap-y-1 text-[11px] text-slate-700">
            {SURFACE_CATEGORY_ORDER.map((cat) => {
              const meta = SURFACE_META[cat];
              return (
                <div key={cat} className="flex items-center gap-1.5">
                  {meta.dashed ? (
                    <span
                      className="inline-block h-0 w-4 border-t-2 border-dashed"
                      style={{ borderColor: meta.color }}
                    />
                  ) : (
                    <span
                      className="inline-block h-1.5 w-4 rounded-full"
                      style={{ backgroundColor: meta.color }}
                    />
                  )}
                  <span className="font-medium">{meta.shortLabel}</span>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {/* Guaranteed visible OpenStreetMap (ODbL) attribution pill (lifted above collapsed 68px sheet on <1024px) */}
      <div className="pointer-events-auto absolute right-2.5 bottom-[calc(68px+max(0.5rem,env(safe-area-inset-bottom)))] z-10 rounded-md bg-white/90 px-2 py-0.5 text-[10px] text-slate-600 shadow-xs backdrop-blur-xs lg:bottom-2">
        Dane mapy:{' '}
        <a
          href="https://www.openstreetmap.org/copyright"
          target="_blank"
          rel="noreferrer"
          className="font-medium text-slate-800 underline decoration-slate-400 hover:text-emerald-700"
        >
          © OpenStreetMap contributors
        </a>{' '}
        (ODbL) · OpenFreeMap
      </div>
    </div>
  );
}
