import type {
  ApiErrorBody,
  GeocodeResponse,
  HealthResponse,
  RouteRequest,
  RouteResponse,
} from '../types/api';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

async function parseError(res: Response): Promise<ApiError> {
  let body: ApiErrorBody = {};
  try {
    body = (await res.json()) as ApiErrorBody;
  } catch {
    // non-JSON response
  }
  const code = body.error ?? `HTTP_${res.status}`;
  const defaultMsg =
    res.status >= 500
      ? 'Błąd serwera routingu. Spróbuj ponownie za chwilę.'
      : res.status === 404
        ? 'Nie znaleziono punktu lub trasy w obsługiwanym regionie.'
        : 'Nie udało się wyznaczyć trasy dla podanych parametrów.';
  return new ApiError(res.status, code, body.message || defaultMsg);
}

export async function fetchHealth(signal?: AbortSignal): Promise<HealthResponse> {
  const res = await fetch('/api/health', { signal });
  if (!res.ok) {
    throw await parseError(res);
  }
  return (await res.json()) as HealthResponse;
}

export async function geocodeSearch(
  query: string,
  bias?: { lat: number; lng: number },
  signal?: AbortSignal,
): Promise<GeocodeResponse> {
  const params = new URLSearchParams({ q: query });
  if (bias) {
    params.set('lat', bias.lat.toFixed(5));
    params.set('lng', bias.lng.toFixed(5));
  }
  const res = await fetch(`/api/geocode?${params.toString()}`, { signal });
  if (!res.ok) {
    throw await parseError(res);
  }
  return (await res.json()) as GeocodeResponse;
}

export async function computeRoutes(
  request: RouteRequest,
  signal?: AbortSignal,
): Promise<RouteResponse> {
  const res = await fetch('/api/routes', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(request),
    signal,
  });
  if (!res.ok) {
    throw await parseError(res);
  }
  return (await res.json()) as RouteResponse;
}
