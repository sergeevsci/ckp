import { useEffect, useState, type ReactNode } from 'react';
import { Api, errorText } from './api';
import { Alert, dateTime, Loading } from './components';
import type { Revision } from './types';

export function RevisionHistory<T>({ api, path, render }: { api: Api; path: string; render?: (entry: Revision<T>) => ReactNode }) {
  const [page, setPage] = useState(0);
  const [items, setItems] = useState<Revision<T>[] | null>(null);
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    let active = true; setItems(null); setError('');
    api.get<Revision<T>[]>(`${path}?page=${page}&size=50`).then(value => { if (active) setItems(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, path, page, refresh]);
  return <section className="card"><div className="section-heading"><h2>История версий</h2><button onClick={() => setRefresh(value => value + 1)}>Обновить историю версий</button></div>
    {error && <Alert>{error}</Alert>}{!items && !error && <Loading />}
    {items?.length === 0 && <p className="muted">Версий на этой странице нет.</p>}
    {items?.map(entry => <details key={entry.revision}><summary>Версия {entry.revision} · {dateTime(entry.createdAt)} · {entry.createdBy} · {entry.reason || 'Исходные данные'}</summary>
      <p className="hint">Сохранённая версия доступна только для чтения.</p>
      {render?.(entry)}<RevisionData api={api} path={`${path}/${entry.revision}`} data={entry.data} />
    </details>)}
    <div className="pagination"><span>Страница {page + 1}</span><button disabled={!items || page === 0} onClick={() => setPage(value => value - 1)}>← Назад</button><button disabled={!items || items.length < 50} onClick={() => setPage(value => value + 1)}>Далее →</button></div>
  </section>;
}

function RevisionData<T>({ api, path, data }: { api: Api; path: string; data?: T }) {
  const [value, setValue] = useState<T | undefined>(data);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  return <>{value === undefined && <button disabled={busy} onClick={async () => {
    setBusy(true); setError('');
    try { setValue(await api.get<T>(path)); } catch (error) { setError(errorText(error)); } finally { setBusy(false); }
  }}>Открыть данные версии</button>}{error && <Alert>{error}</Alert>}{value !== undefined && <pre className="json-view">{JSON.stringify(value, null, 2)}</pre>}</>;
}
