export class ApiError extends Error {
  readonly code: string;
  readonly status: number;
  constructor(message: string, code: string, status: number) {
    super(message);
    this.code = code;
    this.status = status;
  }
}

async function request(path: string, method: string, body?: unknown, authorization?: string, signal?: AbortSignal, idempotencyKey?: string): Promise<Response> {
  let response: Response;
  try {
    response = await fetch(`/api/v1${path}`, {
      method,
      headers: {
        ...(authorization ? { Authorization: authorization } : {}),
        'X-CKP-Request': 'true',
        'Content-Type': 'application/json',
        ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      credentials: 'omit',
      cache: 'no-store',
      redirect: 'error',
      signal,
    });
  } catch {
    throw new ApiError('Нет связи с сервером. Проверьте соединение и доступность backend.', 'NETWORK', 0);
  }
  if (!response.ok) {
    // Credential endpoints must never render server echoes of passwords or tokens.
    if (path === '/auth/password-setup' || path === '/me/change-password' || path.startsWith('/users')) {
      const message = response.status === 409 ? 'Конфликт данных: проверьте уникальность логина. В организации должен остаться хотя бы один включённый администратор с установленным паролем.'
        : response.status === 429 ? 'Слишком много попыток. Повторите позже.'
        : path === '/auth/password-setup' ? 'Не удалось установить пароль. Проверьте пароль и токен: он мог истечь или уже быть использован.'
        : path === '/me/change-password' ? 'Не удалось изменить пароль. Проверьте текущий пароль и требования к новому.'
        : 'Не удалось изменить или загрузить сотрудников. Проверьте данные и права доступа.';
      throw new ApiError(message, path === '/auth/password-setup' ? 'SETUP_REJECTED' : 'REQUEST_REJECTED', response.status);
    }
    const error = await response.json().catch(() => null) as { code?: string; message?: string } | null;
    throw new ApiError(error?.message || `Сервер отклонил запрос (HTTP ${response.status}).`, error?.code || 'HTTP_ERROR', response.status);
  }
  return response;
}

export async function setupPassword(token: string, newPassword: string): Promise<void> {
  await request('/auth/password-setup', 'POST', { token, newPassword });
}

export class Api {
  #authorization: string | null;
  #controller = new AbortController();
  #mutations = new Map<string, { payload: string; key: string }>();

  constructor(username: string, password: string) {
    const bytes = new TextEncoder().encode(`${username}:${password}`);
    this.#authorization = `Basic ${btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join(''))}`;
  }

  clear(): void {
    this.#authorization = null;
    this.#controller.abort();
    this.#mutations.clear();
  }

  private response(path: string, method = 'GET', body?: unknown, idempotencyKey?: string): Promise<Response> {
    if (!this.#authorization) return Promise.reject(new ApiError('Сеанс завершён. Войдите снова.', 'SESSION_CLOSED', 401));
    return request(path, method, body, this.#authorization, this.#controller.signal, idempotencyKey);
  }

  async get<T>(path: string): Promise<T> {
    return (await this.response(path)).json() as Promise<T>;
  }

  async post<T>(path: string, body?: unknown, idempotencyKey?: string): Promise<T> {
    const response = await this.response(path, 'POST', body, idempotencyKey);
    if (response.status === 204) return undefined as T;
    try { return await response.json() as T; }
    catch { throw new ApiError('Ответ сервера потерян. Повторите запрос с теми же данными.', 'NETWORK', 0); }
  }

  /** A form retry retains its key only while the payload is identical and the outcome unknown. */
  async postIdempotent<T>(path: string, body?: unknown): Promise<T> {
    const payload = JSON.stringify(body) ?? '';
    const previous = this.#mutations.get(path);
    const attempt = previous?.payload === payload ? previous : { payload, key: crypto.randomUUID() };
    this.#mutations.set(path, attempt);
    try {
      const result = await this.post<T>(path, body, attempt.key);
      if (this.#mutations.get(path) === attempt) this.#mutations.delete(path);
      return result;
    } catch (error) {
      if (!(error instanceof ApiError && error.code === 'NETWORK') && this.#mutations.get(path) === attempt) this.#mutations.delete(path);
      throw error;
    }
  }

  async patch<T>(path: string, body: unknown): Promise<T> {
    return (await this.response(path, 'PATCH', body)).json() as Promise<T>;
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
  if (error instanceof ApiError && error.status === 409 && error.code !== 'REQUEST_REJECTED') return 'Конфликт версий. Данные изменены другим пользователем или запрос больше не применим. Обновите данные с сервера и повторите исправление.';
  if (error instanceof ApiError && error.code !== 'SETUP_REJECTED' && (error.status === 401 || error.status === 403)) {
    return 'Доступ отклонён. Проверьте учётные данные; права могли измениться. Выйдите и войдите снова.';
  }
  return error instanceof ApiError ? `${error.message} · ${error.code}` : error instanceof Error ? error.message : 'Не удалось выполнить запрос.';
}
