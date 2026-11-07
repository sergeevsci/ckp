import { useState, type FormEvent, type ReactNode } from 'react';
import { errorText } from './api';

export function Alert({ children }: { children: ReactNode }) {
  return <div className="alert error" role="alert">{children}</div>;
}

export function Loading({ children = 'Загрузка с сервера…' }: { children?: ReactNode }) {
  return <div className="loading" role="status"><span className="spinner" />{children}</div>;
}

export function Badge({ children }: { children: ReactNode }) {
  return <span className="badge">{children || '—'}</span>;
}

export function dateTime(value: string) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('ru-RU');
}

export function JsonEditor({ title, description, initialValue, onSubmit, submitLabel = 'Отправить на сервер' }: {
  title: string;
  description: string;
  initialValue: unknown;
  onSubmit: (value: unknown) => Promise<void>;
  submitLabel?: string;
}) {
  const [text, setText] = useState(() => JSON.stringify(initialValue, null, 2));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [success, setSuccess] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setError('');
    setSuccess(false);
    setBusy(true);
    try {
      const value: unknown = JSON.parse(text);
      if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Ожидается JSON-объект.');
      await onSubmit(value);
      setSuccess(true);
    } catch (error) {
      setError(error instanceof SyntaxError ? 'Некорректный JSON. Проверьте кавычки, запятые и скобки.' : errorText(error));
    } finally {
      setBusy(false);
    }
  }

  return <section className="card">
    <h2>{title}</h2><p className="muted">{description}</p>
    <form onSubmit={submit}>
      <label className="file-input">Загрузить файл JSON
        <input type="file" accept=".json,application/json" disabled={busy} onChange={async event => {
          const file = event.target.files?.[0];
          if (!file) return;
          setError(''); setSuccess(false);
          try { setText(await file.text()); } catch { setError('Не удалось прочитать файл.'); }
          event.target.value = '';
        }} />
      </label>
      <label>Данные запроса · можно редактировать вручную
        <textarea className="json-editor" spellCheck={false} value={text} disabled={busy}
          onChange={event => { setText(event.target.value); setSuccess(false); }} />
      </label>
      <p className="hint">Обязательные поля и бизнес-правила проверяет сервер. Отправляются данные из редактора.</p>
      {error && <Alert>{error}</Alert>}
      {success && <div className="alert success" role="status">Сервер принял данные.</div>}
      <button className="primary" disabled={busy}>{busy ? 'Отправка…' : submitLabel}</button>
    </form>
  </section>;
}
