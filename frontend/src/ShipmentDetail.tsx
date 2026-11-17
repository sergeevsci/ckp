import { useEffect, useState } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, Badge, JsonEditor, Loading } from './components';
import { Reports } from './Reports';
import { Scanner } from './Scanner';
import { Aggregation } from './Aggregation';
import { Upd } from './Upd';
import type { Role, Shipment, VeterinaryDocument } from './types';
import { can } from './access';

export function ShipmentDetail({ api, role, shipmentId, onBack }: { api: Api; role: Role; shipmentId: string; onBack: () => void }) {
  const canWrite = can(role, 'shipment');
  const [shipment, setShipment] = useState<Shipment | null>(null);
  const [error, setError] = useState('');
  const [tab, setTab] = useState<'data' | 'checks' | 'hid' | 'vsd' | 'upd'>('data');
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    let active = true; setError('');
    api.get<Shipment>(`/shipments/${segment(shipmentId)}`).then(value => { if (active) setShipment(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, shipmentId, refresh]);

  return <>
    <button className="back-link" onClick={onBack}>← Все поставки</button>
    {error && <Alert>{error}<button className="quiet" onClick={() => setRefresh(value => value + 1)}>Повторить</button></Alert>}
    {!shipment ? !error && <Loading /> : <>
      <div className="page-heading"><div><p className="eyebrow">КАРТОЧКА ПОСТАВКИ</p><h1>{shipment.reference}</h1><p className="muted">{shipment.manufacturer} · Отгрузка {shipment.plannedShipDate}</p></div><Badge>{shipment.lines.length} товарных строк</Badge></div>
      <nav className="tabs" aria-label="Разделы поставки">{([['data', 'Данные поставки'], ['upd', 'УПД'], ['checks', 'Проверки и отчёты'], ['hid', 'HID-сканирование'], ['vsd', 'Ветеринарные документы']] as const).map(([value, label]) => <button key={value} className={tab === value ? 'active' : ''} onClick={() => setTab(value)}>{label}</button>)}</nav>
      <div hidden={tab !== 'data'}><section className="card"><h2>Состав поставки</h2><p className="muted">Исходные данные и коды, принятые сервером.</p>
        {!shipment.lines.length && <div className="empty">В поставке нет строк.</div>}
        {shipment.lines.map((line, index) => <article className="shipment-line" key={line.id}>
          <div className="section-heading"><h3><span className="line-number">{String(index + 1).padStart(2, '0')}</span>{line.sku}</h3><Badge>{line.quantity} {line.unit}</Badge></div>
          <dl className="detail-grid"><div><dt>Партия</dt><dd>{line.batchNumber}</dd></div><div><dt>Произведено</dt><dd>{line.productionDate}</dd></div><div><dt>Годен до</dt><dd>{line.expiryDate}</dd></div><div><dt>Кодов маркировки</dt><dd>{line.codes.length}</dd></div><div><dt>ШК единицы</dt><dd className="mono">{line.unitBarcode || '—'}</dd></div><div><dt>Групповой ШК</dt><dd className="mono">{line.groupBarcode || '—'}</dd></div></dl>
          <details><summary>Коды маркировки ({line.codes.length})</summary><div className="table-scroll"><table><thead><tr><th>Исходный код (raw)</th><th>Identity</th><th>GTIN</th></tr></thead><tbody>{line.codes.map(code => <tr key={code.id}><td><code className="raw-code">{code.raw}</code></td><td className="mono break">{code.identity}</td><td className="mono">{code.gtin}</td></tr>)}</tbody></table></div></details>
        </article>)}
      </section><Aggregation api={api} shipment={shipment} canWrite={canWrite} /></div>
      {tab === 'checks' && <Reports api={api} shipmentId={shipmentId} canWrite={canWrite} />}
      <div hidden={tab !== 'hid'}><Scanner api={api} shipment={shipment} visible={tab === 'hid'} canWrite={canWrite} /></div>
      {tab === 'vsd' && <Veterinary api={api} shipment={shipment} canWrite={canWrite} />}
      {tab === 'upd' && <Upd api={api} shipment={shipment} canWrite={canWrite} />}
    </>}
  </>;
}

function Veterinary({ api, shipment, canWrite }: { api: Api; shipment: Shipment; canWrite: boolean }) {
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
  </section>{canWrite && <JsonEditor title="Добавить ВСД" description="Заполните реквизиты, отправителя, получателя и площадки. SKU и партия должны соответствовать строке поставки. Значения и допустимый статус проверяет сервер." initialValue={initialValue} submitLabel="Сохранить документы" onSubmit={async value => { setDocuments(await api.post<VeterinaryDocument[]>(path, value)); setError(''); }} />}</div>;
}
