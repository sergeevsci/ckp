export class ApiError extends Error {
  constructor(message: string, public readonly code: string, public readonly status: number) {
    super(message);
  }
}

export class Api {
  private readonly authorization: string;

  constructor(username: string, password: string) {
    const bytes = new TextEncoder().encode(`${username}:${password}`);
    this.authorization = `Basic ${btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join(''))}`;
  }

  private async response(path: string, method = 'GET', body?: unknown): Promise<Response> {
    let response: Response;
    try {
      response = await fetch(`/api/v1${path}`, {
        method,
        headers: {
          Authorization: this.authorization,
          'X-CKP-Request': 'true',
          'Content-Type': 'application/json',
        },
        body: body === undefined ? undefined : JSON.stringify(body),
        credentials: 'omit',
        cache: 'no-store',
        redirect: 'error',
      });
    } catch {
      throw new ApiError('Нет связи с сервером. Проверьте соединение и доступность backend.', 'NETWORK', 0);
    }
    if (!response.ok) {
      const error = await response.json().catch(() => null) as { code?: string; message?: string } | null;
      throw new ApiError(error?.message || `Сервер отклонил запрос (HTTP ${response.status}).`, error?.code || 'HTTP_ERROR', response.status);
    }
    return response;
  }

  async get<T>(path: string): Promise<T> {
    return (await this.response(path)).json() as Promise<T>;
  }

  async post<T>(path: string, body?: unknown): Promise<T> {
    const response = await this.response(path, 'POST', body);
    return response.status === 204 ? undefined as T : response.json() as Promise<T>;
  }

  async download(path: string, filename: string): Promise<void> {
    saveBlob(await (await this.response(path)).blob(), filename);
  }
}

export const segment = (value: string) => encodeURIComponent(value);
export function saveBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = filename;
  anchor.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export function saveJson(value: unknown, filename: string) {
  saveBlob(new Blob([JSON.stringify(value, null, 2)], { type: 'application/json;charset=utf-8' }), filename);
}

export function errorText(error: unknown) {
  return error instanceof ApiError ? `${error.message} · ${error.code}` : error instanceof Error ? error.message : 'Не удалось выполнить запрос.';
}
