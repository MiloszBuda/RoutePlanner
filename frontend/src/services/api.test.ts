import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, fetchHealth } from './api';

describe('api client error handling', () => {
  afterEach(() => {
    vi.restoreAllMocks();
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
