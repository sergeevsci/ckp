import { useEffect, useState } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, Badge, dateTime, JsonEditor, Loading } from './components';
import { MAX_UPD_XML_BYTES, xmlEnvelope } from './updImport';
import type { Shipment, UpdDocument } from './types';

export function Upd({ api, shipment, canWrite }: { api: Api; shipment: Shipment; canWrite: boolean }) {
  const [documents, setDocuments] = useState<UpdDocument[] | null>(null);
  const [error, setError] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const path = `/shipments/${segment(shipment.id)}/upd`;
  useEffect(() => {
    let active = true; setError(''); setDocuments(null);
    api.get<UpdDocument[]>(path).then(value => { if (active) setDocuments(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, path, refresh]);

  async function upload() {
    if (!canWrite || !file) return;
    setBusy(true); setError('');
    try {
      if (file.size > MAX_UPD_XML_BYTES) throw new Error('XML превышает лимит 3 MiB.');
      const document = await api.post<UpdDocument>(`${path}/xml`, xmlEnvelope(await file.arrayBuffer()));
      setDocuments([document]); setFile(null);
    } catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }
  const initialValue = {
    number: '', date: shipment.plannedShipDate,
    lines: shipment.lines.map((line, index) => ({ number: String(index + 1), sku: line.sku, gtin: null,
      quantity: line.quantity, unit: line.unit,
      groups: [{ transportPackage: null, batchNumber: line.batchNumber, quantityOnly: false, identifiers: [] }],
    })),
  };
  return <div className="stack">
    <section className="card"><div className="section-heading"><h2>УПД · поэкземплярная сверка ЧЗ</h2><button disabled={busy} onClick={() => setRefresh(value => value + 1)}>Обновить УПД</button></div>
      <p className="muted">Сравниваем экземпляры УПД с поставкой: GTIN, количество, пропуски, лишние КИ, дубли и локальный состав агрегатов. Подпись, бухгалтерские реквизиты и статус ЭДО не проверяются.</p>
      <p className="hint">Один полный УПД на поставку, без замены после импорта. Для включения документа в отчёт запустите новую проверку. Старые отчёты сохраняют прежний снимок.</p>
      {error && <Alert>{error}</Alert>}
      {!documents && !error && <Loading />}
      {documents?.length === 0 && <div className="empty">УПД не загружен. Поэкземплярная сверка документа — INCOMPLETE.</div>}
      {documents?.map(document => <article key={document.id}>
        <h3>УПД {document.document.number} · {document.document.date}</h3>
        <p><Badge>{document.format}</Badge> <Badge>{document.source}</Badge> · {dateTime(document.receivedAt)}</p>
        {document.sha256 && <p className="mono break">SHA-256 исходного XML: {document.sha256}</p>}
        <div className="table-scroll"><table><thead><tr><th>Строка</th><th>SKU / GTIN</th><th>Количество</th><th>Групп маркировки</th></tr></thead><tbody>
          {document.document.lines.map(line => <tr key={line.number}><td>{line.number}</td><td>{line.sku || 'SKU не указан'}<small>{line.gtin || 'GTIN — по каталогу SKU, если найден'}</small></td><td>{line.quantity ?? '—'} {line.unit || '—'}</td><td>{line.groups.length}</td></tr>)}
        </tbody></table></div>
        <details><summary>Сохранённые данные УПД и исходные идентификаторы</summary><pre className="json-view">{JSON.stringify(document.document, null, 2)}</pre></details>
      </article>)}
    </section>
    {canWrite && documents?.length === 0 && <>
      <section className="card"><h2>Загрузить XML УПД 5.03</h2>
        <p className="muted">Титул продавца, функция СЧФДОП или ДОП. UTF-8 / Windows-1251, до 3 MiB. Исходные байты сохраняются. КИЗ — экземпляры; НомУпак и ИдентТрансУпак раскрываются по локальной агрегации.</p>
        <p className="hint">КодТов сопоставляется со SKU каталога; ГТИН — с товаром. Если сопоставление отсутствует, результат будет INCOMPLETE. КолВедМарк не заменяет список экземпляров. Полная проверка по XSD не выполняется.</p>
        <label className="file-input">Выбрать XML УПД<input type="file" accept=".xml,application/xml,text/xml" disabled={busy} onChange={event => { setFile(event.currentTarget.files?.[0] ?? null); setError(''); }} /></label>
        {file && <p>{file.name} · {file.size} байт</p>}
        <button className="primary" disabled={busy || !file} onClick={upload}>{busy ? 'Импортируем…' : 'Сохранить XML УПД'}</button>
      </section>
      {!busy && <JsonEditor title="Либо импортировать структурированный УПД JSON" description="Перенесите реквизиты и идентификаторы из документа. Шаблон содержит строки поставки, но не подставляет КИ: их нужно взять из УПД. kind: CODE или PACKAGE; raw: исходный идентификатор. Это формат ЦКП, не официальный XML ФНС." initialValue={initialValue} submitLabel="Сохранить УПД JSON" onSubmit={async value => {
        setDocuments([await api.post<UpdDocument>(path, value)]); setError('');
      }} />}
    </>}
  </div>;
}
