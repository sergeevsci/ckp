import { useState, type FormEvent, type ReactNode } from 'react';
import { errorText } from './api';
import { csvHeaders, importCsv, MAX_IMPORT_BYTES, type CsvKind } from './csv';
import { useUnsavedChanges } from './navigation';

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

export function JsonEditor({ title, description, initialValue, onSubmit, csvKind, submitLabel = 'Отправить на сервер' }: {
  title: string;
  description: string;
  initialValue: unknown;
  onSubmit: (value: unknown) => Promise<void>;
  submitLabel?: string;
  csvKind?: CsvKind;
}) {
  const [text, setText] = useState(() => JSON.stringify(initialValue, null, 2));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [success, setSuccess] = useState(false);
  const [baseline, setBaseline] = useState(text);
  useUnsavedChanges(busy || text !== baseline, title);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setError('');
    setSuccess(false);
    setBusy(true);
    try {
      const value: unknown = JSON.parse(text);
      if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Ожидается JSON-объект.');
      await onSubmit(value);
      setBaseline(text);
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
      {csvKind && <details className="csv-format"><summary>Поддерживаемый формат CSV</summary>
        <p className="hint">UTF-8, разделитель — запятая, кавычки — двойные; заголовок и порядок колонок строго как ниже. До 5 МБ и 10 000 записей. Значения не обрезаются. CSV преобразуется в JSON для просмотра перед отправкой.</p>
        <code>{csvHeaders[csvKind].join(',')}</code>
        <p className="hint">{csvKind === 'catalog' ? 'Один SKU на запись. veterinaryRequired: только true/false. Штрихкоды имеют формат EXACT; для GS1 используйте JSON.' : 'Одна запись на код. Реквизиты поставки одинаковы во всех записях. Строки объединяются только при точном совпадении всех полей от sku до groupBarcode; quantity не суммируется, raw и дубликаты сохраняются.'}</p>
      </details>}
      <label className="file-input">Загрузить файл {csvKind ? 'JSON или CSV' : 'JSON'}
        <input type="file" accept={csvKind ? '.json,.csv,application/json,text/csv' : '.json,application/json'} disabled={busy} onChange={async event => {
          const element = event.currentTarget;
          const file = element.files?.[0];
          if (!file) return;
          setError(''); setSuccess(false); setBusy(true);
          try {
            if (file.size > MAX_IMPORT_BYTES) throw new Error('Файл превышает лимит 5 МБ.');
            const source = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer());
            if (csvKind && file.name.toLowerCase().endsWith('.csv')) setText(JSON.stringify(importCsv(source, csvKind), null, 2));
            else setText(source);
          } catch (error) { setError(errorText(error)); }
          finally { element.value = ''; setBusy(false); }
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

export function Pagination({ page, total, pageSize = 50, onChange }: { page: number; total: number; pageSize?: number; onChange: (page: number) => void }) {
  const pages = Math.ceil(total / pageSize);
  if (pages <= 1) return null;
  return <div className="pagination"><span>Всего {total} · Страница {page + 1} из {pages}</span><button disabled={page === 0} onClick={() => onChange(page - 1)}>← Назад</button><button disabled={page + 1 >= pages} onClick={() => onChange(page + 1)}>Далее →</button></div>;
}
