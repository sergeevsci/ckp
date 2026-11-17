import { useEffect, useState } from 'react';
import { Api, errorText, saveJson, segment } from './api';
import { Alert, Badge, dateTime, Loading, Pagination } from './components';
import type { ScanSession, Verification } from './types';
import { reportState } from './reportState';

export function Reports({ api, shipmentId, canWrite }: { api: Api; shipmentId: string; canWrite: boolean }) {
  const [reports, setReports] = useState<Verification[] | null>(null);
  const [selected, setSelected] = useState<Verification | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const [page, setPage] = useState(0);
  useEffect(() => setPage(0), [selected?.id]);
  useEffect(() => {
    let active = true; setError(''); setReports(null);
    api.get<Verification[]>(`/shipments/${segment(shipmentId)}/verifications`).then(value => {
      if (active) {
        const sorted = [...value].sort((a, b) => Date.parse(b.checkedAt) - Date.parse(a.checkedAt));
        setReports(sorted); setSelected(sorted[0] ?? null);
      }
    }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, shipmentId, refresh]);

  async function verify() {
    if (!canWrite) return;
    setBusy(true); setError('');
    try {
      const result = await api.post<Verification>(`/shipments/${segment(shipmentId)}/verifications`);
      setReports(previous => [result, ...(previous || []).filter(item => item.id !== result.id)]);
      setSelected(result);
    } catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }

  async function download(format: 'json' | 'csv') {
    if (!selected) return;
    setExporting(true); setError('');
    try {
      const path = `/verifications/${segment(selected.id)}/report`;
      if (format === 'csv') await api.download(`${path}.csv`, `report-${selected.id}.csv`);
      else saveJson(await api.get<Verification>(path), `report-${selected.id}.json`);
    } catch (error) { setError(errorText(error)); }
    finally { setExporting(false); }
  }

  const state = selected ? reportState(selected) : 'UNCONFIRMED';
  const mock = state === 'MOCK';
  const objectLabels = new Map<string, string>();
  for (const line of selected?.snapshot?.shipment?.lines ?? []) {
    const label = `${line.sku} · партия ${line.batchNumber}`;
    objectLabels.set(line.id, label);
    line.codes.forEach((code, index) => objectLabels.set(code.id, `${label} · КИ: ${code.identity || `нераспознанный код №${index + 1}`}`));
  }
  const incomplete = state === 'UNCONFIRMED';
  for (const document of selected?.snapshot?.updDocuments ?? []) {
    for (const line of document.document.lines) objectLabels.set(`upd:${document.id}:line:${line.number}`,
      `УПД ${document.document.number} · строка ${line.number} · ${line.sku || line.gtin || 'товар не сопоставлен'}`);
  }
  return <div className="stack">
    <section className="card"><div className="section-heading"><div><h2>Проверка поставки</h2><p className="muted">Правила и внешние источники определяет backend.</p></div><div className="actions"><button disabled={busy || exporting || !reports} onClick={() => setRefresh(value => value + 1)}>Обновить историю</button>{canWrite && <button className="primary" disabled={busy || !reports} onClick={verify}>{busy ? 'Проверяем…' : 'Запустить проверку'}</button>}</div></div>
      {busy && <Loading>Сервер выполняет проверку. Ожидаем фактический результат…</Loading>}
      {error && <Alert>{error}<button className="quiet" disabled={busy} onClick={() => setRefresh(value => value + 1)}>Повторить загрузку истории</button></Alert>}
      {!reports && !error && <Loading />}
      {reports?.length === 0 && <div className="empty">Проверок ещё нет. Готовность поставки не установлена.</div>}
      {!!reports?.length && <label>История проверок<select value={selected?.id || ''} disabled={busy || exporting} onChange={event => setSelected(reports.find(item => item.id === event.target.value) || null)}>{reports.map(report => <option key={report.id} value={report.id}>{dateTime(report.checkedAt)} · {report.mode} · {report.status} · {report.id.slice(0, 8)}</option>)}</select></label>}
    </section>
    {selected && <section className="card">
      <div className={`report-verdict ${mock || incomplete ? 'warning' : ''}`}>
        <span className="eyebrow">{mock ? 'MOCK · СИМУЛЯЦИЯ' : `${selected.mode} · РЕАЛЬНАЯ ГОТОВНОСТЬ: ${selected.realReadiness}`}</span>
        <h2>{mock ? 'Демо-результат не подтверждает готовность' : incomplete ? 'Готовность к отгрузке не подтверждена' : 'Проверка завершена — изучите результат сервера'}</h2>
        <p>Результат правил: <strong>{selected.status}</strong> · Выполнение: <strong>{selected.executionState}</strong></p>
        <p>Реальная готовность: <strong>{selected.realReadiness}</strong></p>
      </div>
      <div className="section-heading report-meta"><span className="muted">{dateTime(selected.checkedAt)} · Правила {selected.ruleVersion}</span><div className="actions"><button disabled={exporting} onClick={() => download('json')}>↓ JSON</button><button disabled={exporting} onClick={() => download('csv')}>↓ CSV</button></div></div>
      {exporting && <Loading>Скачиваем отчёт с сервера…</Loading>}
      {selected.limitations.length > 0 && <div className="alert warning"><strong>Ограничения проверки</strong><ul>{selected.limitations.map((limitation, index) => <li key={index}>{limitation}</li>)}</ul></div>}
      <PhysicalSamples key={selected.id} samples={selected.snapshot?.physicalSamples} />
      {selected.snapshot?.updDocuments && <details><summary>УПД в снимке отчёта · локальные данные ({selected.snapshot.updDocuments.length})</summary><pre className="json-view">{JSON.stringify(selected.snapshot.updDocuments, null, 2)}</pre></details>}
      {selected.snapshot?.aggregation != null && <details><summary>Агрегация в снимке отчёта · локальные данные</summary><pre className="json-view">{JSON.stringify(selected.snapshot.aggregation, null, 2)}</pre><p className="hint">Этот снимок не подтверждает регистрацию агрегации в Честном знаке.</p></details>}
      <h3>Результаты правил <Badge>{selected.results.length}</Badge></h3>
      {!selected.results.length ? <p className="muted">Сервер не вернул результатов правил.</p> : <div className="rule-list">{selected.results.slice(page * 50, (page + 1) * 50).map((result, index) => <article className="rule" key={`${result.ruleId}-${result.objectId}-${index}`}>
        <div className="section-heading"><strong className="mono">{result.ruleId}</strong><div className="actions"><Badge>{result.severity}</Badge><Badge>{result.status}</Badge></div></div>
        {objectLabels.has(result.objectId) && <p className="mono break">{objectLabels.get(result.objectId)}</p>}
        <p>{result.explanation}</p>{result.recommendation && <p className="recommendation">Что сделать: {result.recommendation}</p>}
        <small className="muted break">Объект: {result.objectId || 'поставка'} · Источник: {result.source} · {dateTime(result.checkedAt)}</small>
      </article>)}</div>}
      <Pagination page={page} total={selected.results.length} onChange={setPage} />
    </section>}
  </div>;
}

function PhysicalSamples({ samples }: { samples?: ScanSession[] }) {
  const [page, setPage] = useState(0);
  const sessions = Array.isArray(samples) ? samples : [];
  const events = sessions.flatMap(session => session.events || []);
  const codes = new Set(events.filter(event => event.step === 'MARKING' && event.status === 'PASS').map(event => event.identity || event.raw));
  return <section className="physical-summary">
    <h3>Физическая выборка в снимке отчёта</h3>
    <p className="hint">Для включения новых сканов запустите новую проверку, прошлые отчёты неизменяемы. SAMPLE_ONLY: проверенные образцы не доказывают готовность всей поставки.</p>
    {!sessions.length ? <p className="muted">{samples === undefined ? 'В этом отчёте нет снимка физических сессий.' : 'На момент проверки физические сессии отсутствовали.'}</p> : <>
      <p>Сессий: <strong>{sessions.length}</strong> · Событий: <strong>{events.length}</strong> · Уникальных принятых кодов маркировки: <strong>{codes.size}</strong></p>
      <div className="table-scroll"><table><thead><tr><th>Сессия</th><th>Выборка / цифровая проверка</th><th>Событий</th><th>Область</th></tr></thead><tbody>{sessions.slice(page * 50, (page + 1) * 50).map(session => <tr key={session.id}><td className="mono break">{session.id}</td><td><Badge>{session.status}</Badge><small>{session.digitalStatus}</small></td><td>{session.events?.length || 0}</td><td>{session.scope}</td></tr>)}</tbody></table></div>
      <Pagination page={page} total={sessions.length} onChange={setPage} />
    </>}
  </section>;
}
