import { useEffect, useState } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, Badge, Loading } from './components';
import type { Issue } from './types';

export function Issues({ api, shipmentId, onTarget }: { api: Api; shipmentId: string; onTarget: (issue: Issue) => void }) {
  const [filters, setFilters] = useState({ status: '', sku: '', batch: '', rule: '' });
  const [page, setPage] = useState(0);
  const [issues, setIssues] = useState<Issue[] | null>(null);
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  const query = new URLSearchParams({ ...filters, page: String(page), size: '50' }).toString();
  useEffect(() => {
    let active = true; setIssues(null); setError('');
    api.get<Issue[]>(`/shipments/${segment(shipmentId)}/issues?${query}`).then(value => { if (active) setIssues(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, shipmentId, query, refresh]);
  return <section className="card"><div className="section-heading"><h2>Адресные ошибки</h2><button onClick={() => setRefresh(value => value + 1)}>Обновить ошибки</button></div>
    <div className="form-grid"><label>Статус<select value={filters.status} onChange={event => { setFilters({ ...filters, status: event.target.value }); setPage(0); }}><option value="">Все статусы</option>{['HOLD', 'INCOMPLETE'].map(status => <option key={status}>{status}</option>)}</select></label>
      {([['sku', 'SKU'], ['batch', 'Партия'], ['rule', 'Правило']] as const).map(([key, label]) => <label key={key}>{label}<input value={filters[key]} onChange={event => { setFilters({ ...filters, [key]: event.target.value }); setPage(0); }} /></label>)}</div>
    {error && <Alert>{error}</Alert>}{!issues && !error && <Loading />}
    {issues?.length === 0 && <p className="muted">Нет результатов по фильтрам. Это не подтверждает готовность поставки — смотрите актуальность отчёта.</p>}
    <div className="rule-list">{issues?.map((issue, index) => <article className="rule" key={`${issue.ruleId}-${issue.objectId}-${index}`}>
      <div className="section-heading"><strong>{issue.ruleId}</strong><Badge>{issue.status}</Badge></div>
      <p>Версия {issue.shipmentRevision ?? 'не указана'} · {issue.sku || 'Поставка'} · партия {issue.batchNumber || '—'} · поле {issue.field || '—'}</p>
      <p>{issue.explanation}</p><p className="recommendation">{issue.recommendation}</p>
      {(issue.expected != null || issue.actual != null) && <p>Ожидается: <code>{JSON.stringify(issue.expected) ?? '—'}</code><br />Фактически: <code>{JSON.stringify(issue.actual) ?? '—'}</code></p>}
      <p className="hint">Источник: {issue.source} · объект {issue.objectId}</p>
      {['SHIPMENT', 'CATALOG', 'UPD'].includes(issue.target) && <button onClick={() => onTarget(issue)}>{issue.target === 'SHIPMENT' ? 'Перейти к полю поставки' : issue.target === 'CATALOG' ? 'Открыть товар каталога' : 'Открыть УПД'}</button>}
    </article>)}</div>
    <div className="pagination"><span>Страница {page + 1}</span><button disabled={!issues || page === 0} onClick={() => setPage(value => value - 1)}>← Назад</button><button disabled={!issues || issues.length < 50} onClick={() => setPage(value => value + 1)}>Далее →</button></div>
  </section>;
}
