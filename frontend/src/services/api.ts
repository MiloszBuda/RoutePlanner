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

export function getApiBaseUrl(override?: string): string {
  const raw = override !== undefined ? override : (import.meta.env.VITE_API_BASE_URL ?? '');
  return raw.trim().replace(/\/+$/, '');
}

export function buildApiUrl(path: string, baseOverride?: string): string {
  const base = getApiBaseUrl(baseOverride);
  const normalizedPath = path.startsWith('/') ? path : `/${path}`;
  return `${base}${normalizedPath}`;
}

async function parseError(res: Response): Promise<ApiError> {
  let body: ApiErrorBody = {};
  try {
    body = (await res.json()) as ApiErrorBody;
  } catch {
    // non-JSON response (e.g. reverse proxy HTML error page)
  }
  const code = body.error ?? `HTTP_${res.status}`;
  let defaultMsg: string;
  if (res.status === 502 || res.status === 503 || res.status === 504) {
    defaultMsg =
      'Serwer routingu uruchamia się lub jest chwilowo przeciążony. Spróbuj ponownie za chwilę.';
  } else if (res.status >= 500) {
    defaultMsg = 'Błąd serwera routingu. Spróbuj ponownie za chwilę.';
  } else if (res.status === 404) {
    defaultMsg = 'Nie znaleziono punktu lub trasy w obsługiwanym regionie.';
  } else {
    defaultMsg = 'Nie udało się wyznaczyć trasy dla podanych parametrów.';
  }
  return new ApiError(res.status, code, body.message || defaultMsg);
}

async function parseJsonSafe<T>(res: Response): Promise<T> {
  try {
    return (await res.json()) as T;
  } catch {
    throw new ApiError(
      res.status,
      'INVALID_JSON',
      'Serwer zwrócił nieprawidłową odpowiedź. Spróbuj ponownie za chwilę.',
    );
  }
}

export async function fetchHealth(signal?: AbortSignal): Promise<HealthResponse> {
  const res = await fetch(buildApiUrl('/api/health'), { signal });
  if (!res.ok) {
    throw await parseError(res);
  }
  return parseJsonSafe<HealthResponse>(res);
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
  const res = await fetch(buildApiUrl(`/api/geocode?${params.toString()}`), { signal });
  if (!res.ok) {
    throw await parseError(res);
  }
  return parseJsonSafe<GeocodeResponse>(res);
}

export async function computeRoutes(
  request: RouteRequest,
  signal?: AbortSignal,
): Promise<RouteResponse> {
  const res = await fetch(buildApiUrl('/api/routes'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(request),
    signal,
  });
  if (!res.ok) {
    throw await parseError(res);
  }
  return parseJsonSafe<RouteResponse>(res);
}
