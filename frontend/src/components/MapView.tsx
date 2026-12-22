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
  region?: string;
  regionBbox?: BoundingBox;
  onMapClick: (coords: LatLng) => void;
  onStartDragEnd: (coords: LatLng) => void;
  onTargetDragEnd: (coords: LatLng) => void;
  onSelectRoute: (routeId: string) => void;
}

/**
 * Inflated 3D Y2K liquid-chrome balloon teardrop pin SVG.
 * Pin A = Electric Cobalt + Mirror Chrome horizon reflection.
 * Pin B = Liquid Silver-Chrome + Iridescent Cyan/Sapphire reflection.
 * Hover animation lives strictly on the inner <svg> so MapLibre's marker transform is never disturbed.
 */
function createBalloonPinElement(letter: 'A' | 'B', title: string): HTMLDivElement {
  const wrapper = document.createElement('div');
  wrapper.className = 'group cursor-grab active:cursor-grabbing select-none';
  wrapper.title = title;

  if (letter === 'A') {
    wrapper.innerHTML = `
      <svg viewBox="0 0 48 60" width="42" height="52" aria-hidden="true"
        class="block transition-transform duration-200 group-hover:scale-110 group-hover:-translate-y-0.5"
        style="filter: drop-shadow(0 6px 10px rgba(7, 22, 72, 0.42)); overflow: visible;">
        <defs>
          <clipPath id="y2k-pin-a-clip">
            <path d="M24 3 C37.2 3 44.5 12.2 44.5 23.4 C44.5 35.2 30.8 44.6 24 54.5 C17.2 44.6 3.5 35.2 3.5 23.4 C3.5 12.2 10.8 3 24 3 Z"/>
          </clipPath>
          <linearGradient id="y2k-pin-a-body" x1="0.2" y1="0" x2="0.85" y2="1">
            <stop offset="0%" stop-color="#f4f9ff"/>
            <stop offset="22%" stop-color="#60a5fa"/>
            <stop offset="50%" stop-color="#1d4ed8"/>
            <stop offset="72%" stop-color="#091b56"/>
            <stop offset="88%" stop-color="#2563eb"/>
            <stop offset="100%" stop-color="#cfe5ff"/>
          </linearGradient>
          <radialGradient id="y2k-pin-a-puff" cx="0.34" cy="0.26" r="0.62">
            <stop offset="0%" stop-color="#ffffff" stop-opacity="0.92"/>
            <stop offset="35%" stop-color="#bfdbfe" stop-opacity="0.4"/>
            <stop offset="100%" stop-color="#1d4ed8" stop-opacity="0"/>
          </radialGradient>
          <linearGradient id="y2k-pin-a-horizon" x1="0" y1="0" x2="1" y2="0.4">
            <stop offset="0%" stop-color="#06123a" stop-opacity="0.72"/>
            <stop offset="50%" stop-color="#1e40af" stop-opacity="0.35"/>
            <stop offset="100%" stop-color="#93c5fd" stop-opacity="0.6"/>
          </linearGradient>
          <linearGradient id="y2k-pin-a-rim" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="#ffffff"/>
            <stop offset="55%" stop-color="#93c5fd"/>
            <stop offset="100%" stop-color="#e0f2fe"/>
          </linearGradient>
        </defs>
        <ellipse cx="24" cy="56" rx="10" ry="3.2" fill="rgba(7, 22, 72, 0.32)"/>
        <g clip-path="url(#y2k-pin-a-clip)">
          <path d="M24 3 C37.2 3 44.5 12.2 44.5 23.4 C44.5 35.2 30.8 44.6 24 54.5 C17.2 44.6 3.5 35.2 3.5 23.4 C3.5 12.2 10.8 3 24 3 Z" fill="url(#y2k-pin-a-body)"/>
          <path d="M2 27 C12 20 20 34 31 27 C39 22 43 24 47 28 L47 56 L2 56 Z" fill="url(#y2k-pin-a-horizon)"/>
          <path d="M4 37 C14 43 32 42 44 33 L44 56 L4 56 Z" fill="#93c5fd" fill-opacity="0.36"/>
          <ellipse cx="18.5" cy="15.5" rx="12" ry="9.5" fill="url(#y2k-pin-a-puff)"/>
          <path d="M11.5 19 C11.5 11.5 17 7 24.5 7 C20 9.8 16.5 14 15.5 20.5 C14.5 22.8 11.5 22 11.5 19 Z" fill="#ffffff" fill-opacity="0.88"/>
          <circle cx="35.5" cy="14" r="2.2" fill="#ffffff" fill-opacity="0.72"/>
        </g>
        <path d="M24 3 C37.2 3 44.5 12.2 44.5 23.4 C44.5 35.2 30.8 44.6 24 54.5 C17.2 44.6 3.5 35.2 3.5 23.4 C3.5 12.2 10.8 3 24 3 Z"
          fill="none" stroke="url(#y2k-pin-a-rim)" stroke-width="1.8"/>
        <text x="24" y="29" text-anchor="middle" fill="#ffffff"
          font-family="'Space Grotesk', system-ui, sans-serif"
          font-size="16.5" font-weight="800"
          style="paint-order: stroke; stroke: rgba(7, 22, 72, 0.72); stroke-width: 2.6px; stroke-linejoin: round;">A</text>
      </svg>
    `;
  } else {
    wrapper.innerHTML = `
      <svg viewBox="0 0 48 60" width="42" height="52" aria-hidden="true"
        class="block transition-transform duration-200 group-hover:scale-110 group-hover:-translate-y-0.5"
        style="filter: drop-shadow(0 6px 10px rgba(15, 23, 66, 0.4)); overflow: visible;">
        <defs>
          <clipPath id="y2k-pin-b-clip">
            <path d="M24 3 C37.2 3 44.5 12.2 44.5 23.4 C44.5 35.2 30.8 44.6 24 54.5 C17.2 44.6 3.5 35.2 3.5 23.4 C3.5 12.2 10.8 3 24 3 Z"/>
          </clipPath>
          <linearGradient id="y2k-pin-b-body" x1="0.15" y1="0" x2="0.88" y2="1">
            <stop offset="0%" stop-color="#ffffff"/>
            <stop offset="28%" stop-color="#e2eeff"/>
            <stop offset="52%" stop-color="#8da6d4"/>
            <stop offset="72%" stop-color="#1e2b5c"/>
            <stop offset="88%" stop-color="#a5f3fc"/>
            <stop offset="100%" stop-color="#ffffff"/>
          </linearGradient>
          <radialGradient id="y2k-pin-b-puff" cx="0.34" cy="0.25" r="0.62">
            <stop offset="0%" stop-color="#ffffff" stop-opacity="0.98"/>
            <stop offset="45%" stop-color="#e0f2fe" stop-opacity="0.45"/>
            <stop offset="100%" stop-color="#6366f1" stop-opacity="0"/>
          </radialGradient>
          <linearGradient id="y2k-pin-b-horizon" x1="0" y1="0" x2="1" y2="0.35">
            <stop offset="0%" stop-color="#1e1b4b" stop-opacity="0.62"/>
            <stop offset="52%" stop-color="#312e81" stop-opacity="0.36"/>
            <stop offset="100%" stop-color="#38bdf8" stop-opacity="0.48"/>
          </linearGradient>
          <linearGradient id="y2k-pin-b-rim" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="#ffffff"/>
            <stop offset="50%" stop-color="#a5f3fc"/>
            <stop offset="100%" stop-color="#4338ca"/>
          </linearGradient>
        </defs>
        <ellipse cx="24" cy="56" rx="10" ry="3.2" fill="rgba(15, 23, 66, 0.3)"/>
        <g clip-path="url(#y2k-pin-b-clip)">
          <path d="M24 3 C37.2 3 44.5 12.2 44.5 23.4 C44.5 35.2 30.8 44.6 24 54.5 C17.2 44.6 3.5 35.2 3.5 23.4 C3.5 12.2 10.8 3 24 3 Z" fill="url(#y2k-pin-b-body)"/>
          <path d="M2 28 C14 21 21 35 32 28 C39 23 43 25 47 29 L47 56 L2 56 Z" fill="url(#y2k-pin-b-horizon)"/>
          <path d="M4 38 C16 44 33 43 44 34 L44 56 L4 56 Z" fill="#e0f2fe" fill-opacity="0.52"/>
          <ellipse cx="18.5" cy="15.5" rx="12" ry="9.5" fill="url(#y2k-pin-b-puff)"/>
          <path d="M11.5 19 C11.5 11.5 17 7 24.5 7 C20 9.8 16.5 14 15.5 20.5 C14.5 22.8 11.5 22 11.5 19 Z" fill="#ffffff" fill-opacity="0.95"/>
          <circle cx="35.5" cy="14" r="2.2" fill="#ffffff" fill-opacity="0.88"/>
        </g>
        <path d="M24 3 C37.2 3 44.5 12.2 44.5 23.4 C44.5 35.2 30.8 44.6 24 54.5 C17.2 44.6 3.5 35.2 3.5 23.4 C3.5 12.2 10.8 3 24 3 Z"
          fill="none" stroke="url(#y2k-pin-b-rim)" stroke-width="1.8"/>
        <text x="24" y="29" text-anchor="middle" fill="#0b2266"
          font-family="'Space Grotesk', system-ui, sans-serif"
          font-size="16.5" font-weight="800"
          style="paint-order: stroke; stroke: rgba(255, 255, 255, 0.94); stroke-width: 2.8px; stroke-linejoin: round;">B</text>
      </svg>
    `;
  }

  return wrapper;
}

/** Mini inflated 3D glossy chrome-cobalt metallic orb for loop turnaround point (↺) */
function createTurnaroundElement(): HTMLDivElement {
  const wrapper = document.createElement('div');
  wrapper.setAttribute('data-testid', 'turnaround-marker');
  wrapper.className = 'group select-none';
  wrapper.title = 'Punkt nawrotu pętli';
  wrapper.innerHTML = `
    <svg viewBox="0 0 34 34" width="30" height="30" aria-hidden="true"
      class="block transition-transform duration-200 group-hover:scale-110"
      style="filter: drop-shadow(0 4px 8px rgba(7, 22, 72, 0.42));">
      <defs>
        <radialGradient id="y2k-pin-t-orb" cx="0.34" cy="0.28" r="0.72">
          <stop offset="0%" stop-color="#ffffff"/>
          <stop offset="28%" stop-color="#93c5fd"/>
          <stop offset="62%" stop-color="#2563eb"/>
          <stop offset="88%" stop-color="#0b2266"/>
          <stop offset="100%" stop-color="#bae6fd"/>
        </radialGradient>
      </defs>
      <circle cx="17" cy="17" r="14" fill="url(#y2k-pin-t-orb)" stroke="#ffffff" stroke-width="2"/>
      <path d="M9.5 14.5 C10 9.5 14 7 18.8 7.5 C15.2 9.5 12.8 11.8 11.8 15.8 C11 17 9.4 16.2 9.5 14.5 Z"
        fill="#ffffff" fill-opacity="0.88"/>
      <text x="17" y="22" text-anchor="middle" fill="#ffffff"
        font-family="'Space Grotesk', system-ui, sans-serif"
        font-size="14" font-weight="800"
        style="paint-order: stroke; stroke: rgba(7, 22, 72, 0.65); stroke-width: 2px;">↺</text>
    </svg>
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
  region,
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
  const didApplyInitialRegionRef = useRef(false);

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
      selectedSrc.setData(
        buildSurfaceSegmentsGeoJson(selected) as unknown as GeoJSON.FeatureCollection,
      );
    } else {
      selectedBaseSrc.setData(EMPTY_FC);
      selectedSrc.setData(EMPTY_FC);
    }
  };

  // Initialize MapLibre GL map (OpenFreeMap Liberty tiles & route segment colors 100% untouched)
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
        // 1. Unselected route variants (clickable with wide hitbox)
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

        // 3. Elevation chart hover point marker (glossy cobalt-chrome orb)
        map.addSource('hover-point', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addLayer({
          id: 'hover-point-halo',
          type: 'circle',
          source: 'hover-point',
          paint: {
            'circle-radius': 13,
            'circle-color': '#60a5fa',
            'circle-opacity': 0.32,
          },
        });

        map.addLayer({
          id: 'hover-point-dot',
          type: 'circle',
          source: 'hover-point',
          paint: {
            'circle-radius': 6.5,
            'circle-color': '#2563eb',
            'circle-stroke-color': '#ffffff',
            'circle-stroke-width': 2.5,
          },
        });

        // 4. User GPS dot (chrome-cobalt glow)
        map.addSource('user-gps', {
          type: 'geojson',
          data: EMPTY_FC,
        });

        map.addLayer({
          id: 'user-gps-halo',
          type: 'circle',
          source: 'user-gps',
          paint: {
            'circle-radius': 15,
            'circle-color': '#3b82f6',
            'circle-opacity': 0.28,
          },
        });

        map.addLayer({
          id: 'user-gps-dot',
          type: 'circle',
          source: 'user-gps',
          paint: {
            'circle-radius': 6.5,
            'circle-color': '#1d4ed8',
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
      if (
        !activePinModeRef.current &&
        styleReadyRef.current &&
        map.getLayer('unselected-routes-hitbox')
      ) {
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
      didApplyInitialRegionRef.current = false;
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

  // Frame initial map view for active backend region (full Poland or regional bbox) once on startup
  useEffect(() => {
    const map = mapRef.current;
    if (!map || didApplyInitialRegionRef.current || start || target || routes.length > 0) return;
    if (!region && !regionBbox) return;

    didApplyInitialRegionRef.current = true;
    const canvas = map.getCanvas();
    const width = canvas.clientWidth || window.innerWidth;
    const height = canvas.clientHeight || window.innerHeight;
    const isDesktop = width >= 1024;
    const regionKey = region?.trim().toLowerCase();

    if (regionBbox) {
      let top = isDesktop ? 36 : 32;
      let bottom = isDesktop ? 36 : 92;
      let left = isDesktop ? Math.min(452, Math.floor(width * 0.45)) : 16;
      let right = isDesktop ? 36 : 16;

      const maxVert = Math.max(0, height - 80);
      if (top + bottom > maxVert) {
        const ratio = maxVert > 0 ? maxVert / (top + bottom) : 0;
        top = Math.floor(top * ratio);
        bottom = Math.floor(bottom * ratio);
      }
      const maxHoriz = Math.max(0, width - 80);
      if (left + right > maxHoriz) {
        const ratio = maxHoriz > 0 ? maxHoriz / (left + right) : 0;
        left = Math.floor(left * ratio);
        right = Math.floor(right * ratio);
      }

      const bounds = new maplibregl.LngLatBounds(
        [regionBbox.minLng, regionBbox.minLat],
        [regionBbox.maxLng, regionBbox.maxLat],
      );
      map.fitBounds(bounds, {
        padding: { top, right, bottom, left },
        maxZoom: regionKey === 'poland' ? 6.2 : 11,
        duration: 0,
      });
      return;
    }

    map.jumpTo({
      center: DEFAULT_MAP_CENTER,
      zoom: DEFAULT_MAP_ZOOM,
    });
  }, [region, regionBbox, start, target, routes.length]);

  // Sync Start inflated 3D chrome balloon teardrop marker (anchored at bottom tip)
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
      const el = createBalloonPinElement('A', startTitle);
      const marker = new maplibregl.Marker({
        element: el,
        draggable: true,
        anchor: 'bottom',
      })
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

  // Sync Target inflated 3D silver-chrome balloon teardrop marker (anchored at bottom tip)
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;

    if (!target) {
      targetMarkerRef.current?.remove();
      targetMarkerRef.current = null;
      return;
    }

    if (!targetMarkerRef.current) {
      const el = createBalloonPinElement('B', 'Cel (przeciągnij, aby przesunąć)');
      const marker = new maplibregl.Marker({
        element: el,
        draggable: true,
        anchor: 'bottom',
      })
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

  // Sync Loop turnaround inflated metallic orb marker (↺)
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
    const offset: [number, number] = overlapsTarget ? [22, -34] : [0, 0];

    if (!turnaroundMarkerRef.current) {
      const el = createTurnaroundElement();
      turnaroundMarkerRef.current = new maplibregl.Marker({
        element: el,
        draggable: false,
        anchor: 'center',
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
    let left = isDesktop
      ? Math.min(460, Math.floor(width * 0.45))
      : Math.min(28, Math.floor(width * 0.08));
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
        map.flyTo({
          center: [longitude, latitude],
          zoom: Math.max(map.getZoom(), 13),
          duration: 700,
        });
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
        <div className="pointer-events-none absolute top-4 left-1/2 z-10 -translate-x-1/2 lg:left-[calc(50%+212px)]">
          <div className="y2k-map-glass rounded-full px-4 py-1.5 text-xs font-semibold text-blue-50">
            Kliknij na mapie, aby ustawić punkt{' '}
            <span className={activePinMode === 'start' ? 'text-sky-300' : 'text-cyan-200'}>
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
          className="y2k-map-glass flex h-8 w-8 items-center justify-center rounded-[13px_10px_14px_11px/11px_13px_10px_14px] text-blue-50 transition hover:brightness-115 disabled:opacity-60"
        >
          {locatingUser ? (
            <Loader2 className="h-4 w-4 animate-spin text-sky-300" />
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
            className="y2k-map-glass flex h-8 w-8 items-center justify-center rounded-[11px_14px_10px_13px/13px_11px_14px_10px] text-blue-50 transition hover:brightness-115"
          >
            <Maximize2 className="h-4 w-4" />
          </button>
        )}

        <button
          type="button"
          onClick={() => setLegendOpen((prev) => !prev)}
          title="Legenda nawierzchni"
          aria-label="Pokaż lub ukryj legendę nawierzchni"
          className={`flex h-8 w-8 items-center justify-center rounded-[14px_11px_13px_10px/10px_14px_11px_13px] transition ${
            legendOpen
              ? 'y2k-btn-silver text-[#0b2266]'
              : 'y2k-map-glass text-blue-50 hover:brightness-115'
          }`}
        >
          <Layers className="h-4 w-4" />
        </button>
      </div>

      {gpsToast && (
        <div className="y2k-map-glass absolute top-32 right-12 z-20 rounded-full px-3 py-1.5 text-xs font-semibold text-white">
          {gpsToast}
        </div>
      )}

      {/* Compact Surface Legend overlay (aligned with lg: desktop sidebar breakpoint) */}
      {legendOpen && (
        <div className="y2k-map-glass pointer-events-auto absolute top-32 right-12 z-10 rounded-[22px_15px_24px_17px/16px_22px_15px_23px] px-3.5 py-2.5 lg:top-auto lg:right-2.5 lg:bottom-16">
          <div className="mb-1.5 font-y2k text-[9px] font-bold tracking-[0.14em] text-blue-200 uppercase">
            Nawierzchnia na mapie
          </div>
          <div className="grid grid-cols-2 gap-x-3.5 gap-y-1 text-[11px] text-blue-50">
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
                      className="inline-block h-1.5 w-4 rounded-full ring-1 ring-white/50"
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
      <div className="y2k-map-glass pointer-events-auto absolute right-2.5 bottom-[calc(68px+max(0.5rem,env(safe-area-inset-bottom)))] z-10 rounded-full px-2.5 py-0.5 text-[10px] text-blue-100 lg:bottom-2">
        Dane mapy:{' '}
        <a
          href="https://www.openstreetmap.org/copyright"
          target="_blank"
          rel="noreferrer"
          className="font-semibold text-white underline decoration-blue-300/70 hover:text-sky-200"
        >
          © OpenStreetMap contributors
        </a>{' '}
        (ODbL) · OpenFreeMap
      </div>
    </div>
  );
}
