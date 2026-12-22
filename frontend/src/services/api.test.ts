import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  buildApiUrl,
  computeRoutes,
  fetchHealth,
  geocodeSearch,
  getApiBaseUrl,
} from './api';
import { getDefaultSurfacesForActivity } from '../constants/presets';

describe('api client URL configuration & error handling', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllEnvs();
  });

  it('uses relative /api URLs when VITE_API_BASE_URL is unset or blank', async () => {
    vi.stubEnv('VITE_API_BASE_URL', '');
    expect(getApiBaseUrl()).toBe('');
    expect(buildApiUrl('/api/health')).toBe('/api/health');

    const fetchSpy = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValue(new Response(JSON.stringify({ results: [] }), { status: 200 }));

    await geocodeSearch('Rzeszów', { lat: 50.0375, lng: 22.0047 });
    expect(fetchSpy).toHaveBeenCalledWith(
      '/api/geocode?q=Rzesz%C3%B3w&lat=50.03750&lng=22.00470',
      { signal: undefined },
    );
  });

  it('prefixes absolute API origin and strips trailing slashes when VITE_API_BASE_URL is set', async () => {
    vi.stubEnv('VITE_API_BASE_URL', '  https://api.example.com///  ');
    expect(getApiBaseUrl()).toBe('https://api.example.com');
    expect(buildApiUrl('/api/health')).toBe('https://api.example.com/api/health');
    expect(getApiBaseUrl('https://oracle.example.org/')).toBe('https://oracle.example.org');

    const fetchSpy = vi
      .spyOn(globalThis, 'fetch')
      .mockImplementation(async () => new Response(JSON.stringify({ routes: [] }), { status: 200 }));

    await fetchHealth();
    expect(fetchSpy).toHaveBeenNthCalledWith(1, 'https://api.example.com/api/health', {
      signal: undefined,
    });

    await geocodeSearch('Łańcut');
    expect(fetchSpy).toHaveBeenNthCalledWith(2, 'https://api.example.com/api/geocode?q=%C5%81a%C5%84cut', {
      signal: undefined,
    });

    await computeRoutes({
      start: { lat: 50.0375, lng: 22.0047 },
      target: null,
      mode: 'LOOP',
      lengthKm: 20,
      tolerancePct: 10,
      activity: 'ROAD',
      surfaces: getDefaultSurfacesForActivity('ROAD'),
      surfaceMode: 'PREFER',
      avoidBusyRoads: true,
      elevationPreference: 'ANY',
    });
    expect(fetchSpy).toHaveBeenNthCalledWith(
      3,
      'https://api.example.com/api/routes',
      expect.objectContaining({ method: 'POST' }),
    );
  });

  it('returns friendly Polish startup/overload message on 502/503/504 without JSON body', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response('<html>503 Service Unavailable</html>', {
        status: 503,
        headers: { 'Content-Type': 'text/html' },
      }),
    );

    await expect(fetchHealth()).rejects.toMatchObject({
      name: 'ApiError',
      status: 503,
      code: 'HTTP_503',
      message: expect.stringContaining('uruchamia się lub jest chwilowo przeciążony'),
    });
  });

  it('throws ApiError INVALID_JSON when a 200 OK response contains non-JSON body', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response('<html>Unexpected proxy page</html>', {
        status: 200,
        headers: { 'Content-Type': 'text/html' },
      }),
    );

    await expect(fetchHealth()).rejects.toBeInstanceOf(ApiError);
    await expect(fetchHealth()).rejects.toMatchObject({
      code: 'INVALID_JSON',
      message: expect.stringContaining('nieprawidłową odpowiedź'),
    });
  });
});
