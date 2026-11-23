import { useCallback, useEffect, useState } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, Badge, JsonEditor, Loading } from './components';
import { Reports } from './Reports';
import { Scanner } from './Scanner';
import { Aggregation } from './Aggregation';
import { Upd } from './Upd';
import type { Issue, Role, Shipment, ShipmentState, VeterinaryDocument } from './types';
import { can } from './access';
import { ShipmentEditor } from './ShipmentEditor';
import { RevisionHistory } from './RevisionHistory';
import { Issues } from './Issues';
import { confirmNavigation } from './navigation';
import { issueDestination } from './revisions';

export function ShipmentDetail({ api, role, shipmentId, onBack, onCatalog }: { api: Api; role: Role; shipmentId: string; onBack: () => void; onCatalog: (id: string | null) => void }) {
  const [shipment, setShipment] = useState<Shipment | null>(null);
  const [state, setState] = useState<ShipmentState | null>(null);
  const [stateError, setStateError] = useState('');
  const [error, setError] = useState('');
  const [tab, setTab] = useState<'data' | 'checks' | 'hid' | 'vsd' | 'upd' | 'history' | 'issues'>('data');
  const [refresh, setRefresh] = useState(0);
  const [editing, setEditing] = useState(false);
  const [focus, setFocus] = useState<Issue | null>(null);
  const [reportRevision, setReportRevision] = useState<number | undefined>();
  const [archiving, setArchiving] = useState(false);
  const canWrite = can(role, 'shipment') && !shipment?.archivedAt && state?.lifecycle !== 'ARCHIVED';
  const changed = useCallback(() => { setState(null); setRefresh(value => value + 1); }, []);
  const saved = () => { setEditing(false); setFocus(null); changed(); };
  const path = `/shipments/${segment(shipmentId)}`;
  useEffect(() => {
    let active = true; setError('');
    api.get<Shipment>(path).then(value => { if (active) setShipment(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, path, refresh]);
  useEffect(() => {
    let active = true; setStateError('');
    api.get<ShipmentState>(`${path}/state`).then(value => { if (active) setState(value); }).catch(error => { if (active) { setState(null); setStateError(errorText(error)); } });
    return () => { active = false; };
  }, [api, path, refresh]);
  useEffect(() => {
    if (tab !== 'data' || editing || !focus?.lineId || !shipment || issueDestination(focus, shipment) === 'HISTORY') return;
    const element = document.getElementById(`shipment-line-${focus.lineId}`);
    element?.focus(); element?.scrollIntoView?.({ block: 'center' });
  }, [tab, editing, focus, shipment]);
  function target(issue: Issue) {
    if (!shipment || issueDestination(issue, shipment) === 'HISTORY') {
      if (!confirmNavigation()) return;
      setFocus(issue); setEditing(false); setTab('history'); return;
    }
    if (issue.target === 'CATALOG') { onCatalog(issue.productId || null); return; }
    if (!confirmNavigation()) return;
    if (issue.target === 'UPD') { setTab('upd'); return; }
    setFocus(issue); setTab('data');
    if (canWrite) setEditing(true);
  }
  async function archive() {
    if (!canWrite || archiving || !confirmNavigation() || !window.confirm('Архивировать поставку? История и отчёты сохранятся, дальнейшее редактирование будет недоступно.')) return;
    setArchiving(true); setError('');
    try { await api.postIdempotent(`${path}/archive`, { expectedRevision: shipment?.currentRevision ?? 1 }); setEditing(false); changed(); }
    catch (error) { setError(errorText(error)); } finally { setArchiving(false); }
  }

  return <>
    <button className="back-link" onClick={onBack}>← Все поставки</button>
    {error && <Alert>{error}<button className="quiet" onClick={() => setRefresh(value => value + 1)}>Повторить</button></Alert>}
    {!shipment ? !error && <Loading /> : <>
      <div className="page-heading"><div><p className="eyebrow">КАРТОЧКА ПОСТАВКИ</p><h1>{shipment.reference}</h1><p className="muted">{shipment.manufacturer} · Отгрузка {shipment.plannedShipDate}</p></div><Badge>{shipment.lines.length} товарных строк</Badge></div>
      <div className="section-heading"><p>Версия {state?.currentRevision ?? shipment.currentRevision ?? 1} · Входные данные {state?.inputVersion ?? shipment.inputVersion ?? '—'} · <Badge>{state?.lifecycle ?? (shipment.archivedAt ? 'ARCHIVED' : 'Состояние уточняется')}</Badge></p>
        <div className="actions"><button disabled={archiving} onClick={() => { if (confirmNavigation()) { setEditing(false); changed(); } }}>Обновить данные</button>{canWrite && <button disabled={archiving} onClick={archive}>Архивировать</button>}</div></div>
      <div className={`alert ${state?.freshness === 'CURRENT' ? '' : 'warning'}`} role="status">Актуальность последней проверки: <strong>{state?.freshness ?? 'UNKNOWN'}</strong> · Замечаний: {state?.issueCount ?? '—'}. {state?.freshness !== 'CURRENT' ? 'Текущая готовность не подтверждена актуальным отчётом. Запустите новую проверку.' : 'Решение и ограничения смотрите в отчёте.'}</div>
      {stateError && <Alert>Не удалось обновить состояние: {stateError}</Alert>}
      <nav className="tabs" aria-label="Разделы поставки">{([['data', 'Данные поставки'], ['issues', 'Ошибки'], ['history', 'История версий'], ['upd', 'УПД'], ['checks', 'Проверки и отчёты'], ['hid', 'HID-сканирование'], ['vsd', 'Ветеринарные документы']] as const).map(([value, label]) => <button key={value} className={tab === value ? 'active' : ''} onClick={() => { if (value === tab || !confirmNavigation()) return; setEditing(false); setTab(value); changed(); if (value === 'checks') setReportRevision(undefined); }}>{label}</button>)}</nav>
      {tab === 'data' && (editing && canWrite ? <ShipmentEditor key={shipment.currentRevision ?? 1} api={api} shipment={shipment} focus={focus} onSaved={saved} onCancel={() => { setEditing(false); setFocus(null); }} /> : <div><section className="card"><div className="section-heading"><h2>Состав поставки</h2>{canWrite && <button onClick={() => { if (confirmNavigation()) setEditing(true); }}>Исправить поставку</button>}</div><p className="muted">Исходные данные и коды, принятые сервером.</p>
        {focus && <p className="alert warning">Адрес ошибки: {focus.sku || 'поставка'} · партия {focus.batchNumber || '—'} · поле {focus.field || '—'}. {focus.explanation}</p>}
        {!shipment.lines.length && <div className="empty">В поставке нет строк.</div>}
        {shipment.lines.map((line, index) => <article className="shipment-line" key={line.id} id={`shipment-line-${line.id}`} tabIndex={-1}>
          <div className="section-heading"><h3><span className="line-number">{String(index + 1).padStart(2, '0')}</span>{line.sku}</h3><Badge>{line.quantity} {line.unit}</Badge></div>
          <dl className="detail-grid"><div><dt>Партия</dt><dd>{line.batchNumber}</dd></div><div><dt>Произведено</dt><dd>{line.productionDate}</dd></div><div><dt>Годен до</dt><dd>{line.expiryDate}</dd></div><div><dt>Кодов маркировки</dt><dd>{line.codes.length}</dd></div><div><dt>ШК единицы</dt><dd className="mono">{line.unitBarcode || '—'}</dd></div><div><dt>Групповой ШК</dt><dd className="mono">{line.groupBarcode || '—'}</dd></div></dl>
          <details><summary>Коды маркировки ({line.codes.length})</summary><div className="table-scroll"><table><thead><tr><th>Исходный код (raw)</th><th>Identity</th><th>GTIN</th></tr></thead><tbody>{line.codes.map(code => <tr key={code.id}><td><code className="raw-code">{code.raw}</code></td><td className="mono break">{code.identity}</td><td className="mono">{code.gtin}</td></tr>)}</tbody></table></div></details>
        </article>)}
      </section><Aggregation api={api} shipment={shipment} canWrite={canWrite} onChanged={changed} /></div>)}
      {tab === 'history' && <>{focus && <div className="alert warning">Версия источника ошибки: {focus.shipmentRevision ?? 'не указана'} · {focus.sku || 'поставка'} · {focus.field || '—'}. Откройте её снимок и связанные отчёты; текущие строки могут отличаться.</div>}<RevisionHistory<Shipment> api={api} path={`${path}/revisions`} render={entry => <button onClick={() => { setReportRevision(entry.revision); setTab('checks'); }}>Отчёты версии {entry.revision}</button>} /></>}
      {tab === 'issues' && <Issues api={api} shipmentId={shipmentId} onTarget={target} />}
      {tab === 'checks' && <Reports api={api} shipmentId={shipmentId} canWrite={canWrite} shipmentRevision={reportRevision} refreshToken={refresh} onChanged={changed} />}
      <div hidden={tab !== 'hid'}><Scanner api={api} shipment={shipment} visible={tab === 'hid'} canWrite={canWrite} onChanged={changed} /></div>
      {tab === 'vsd' && <Veterinary api={api} shipment={shipment} canWrite={canWrite} onChanged={changed} />}
      {tab === 'upd' && <Upd api={api} shipment={shipment} canWrite={canWrite} onChanged={changed} />}
    </>}
  </>;
}

function Veterinary({ api, shipment, canWrite, onChanged }: { api: Api; shipment: Shipment; canWrite: boolean; onChanged: () => void }) {
  const [documents, setDocuments] = useState<VeterinaryDocument[] | null>(null);
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  const path = `/shipments/${segment(shipment.id)}/veterinary-documents`;
  useEffect(() => {
    let active = true; setError(''); setDocuments(null);
    api.get<VeterinaryDocument[]>(path).then(value => { if (active) setDocuments(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, path, refresh]);
  const first = shipment.lines[0];
  const initialValue = { documents: [{ number: 'ВСД-001', batchNumber: first?.batchNumber || '', sku: first?.sku || '', quantity: first?.quantity || 1, unit: first?.unit || 'PCS', productionDate: first?.productionDate || '', expiryDate: first?.expiryDate || '', sender: shipment.manufacturer, recipient: '', senderSite: '', recipientSite: '', status: 'ACTIVE' }] };
  return <div className="stack"><section className="card"><div className="section-heading"><h2>Ветеринарные документы</h2><button onClick={() => setRefresh(value => value + 1)}>Обновить</button></div>
    <p className="muted">Добавление реквизитов ВСД само по себе не подтверждает подлинность документа. Доступность внешней проверки отражается в отчёте.</p>
    {error ? <Alert>{error}</Alert> : !documents ? <Loading /> : !documents.length ? <div className="empty">Документы ещё не добавлены.</div> : <div className="table-scroll"><table><thead><tr><th>Номер / статус</th><th>SKU / партия</th><th>Количество</th><th>Даты</th><th>Отправитель → получатель</th></tr></thead><tbody>{documents.map((document, index) => <tr key={document.id || index}><td>{document.number}<small>{document.status}</small></td><td>{document.sku}<small>{document.batchNumber}</small></td><td>{document.quantity} {document.unit}</td><td>{document.productionDate}<small>до {document.expiryDate}</small></td><td>{document.sender} → {document.recipient}<small>{document.senderSite} → {document.recipientSite}</small></td></tr>)}</tbody></table></div>}
  </section>{canWrite && <JsonEditor title="Добавить ВСД" description="Заполните реквизиты, отправителя, получателя и площадки. SKU и партия должны соответствовать строке поставки. Значения и допустимый статус проверяет сервер." initialValue={initialValue} submitLabel="Сохранить документы" onSubmit={async value => { setDocuments(await api.post<VeterinaryDocument[]>(path, value)); setError(''); onChanged(); }} />}</div>;
}
