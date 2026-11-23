import { useEffect, useState } from 'react';
import { Api, ApiError, errorText, segment } from './api';
import { Alert, Badge, dateTime, JsonEditor, Loading } from './components';
import { MAX_UPD_XML_BYTES, xmlEnvelope } from './updImport';
import { confirmNavigation, useUnsavedChanges } from './navigation';
import type { Shipment, UpdDocument } from './types';

type HistoryPage = { items: UpdDocument[]; page: number; size: number; total: number };

export function Upd({ api, shipment, canWrite, onChanged }: { api: Api; shipment: Shipment; canWrite: boolean; onChanged?: () => void }) {
  const [documents, setDocuments] = useState<UpdDocument[] | null>(null);
  const [error, setError] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const [replacing, setReplacing] = useState(false);
  const [reason, setReason] = useState('');
  const [conflict, setConflict] = useState(false);
  const path = `/shipments/${segment(shipment.id)}/upd`;
  useUnsavedChanges(!!file || !!reason || busy, 'УПД');
  useEffect(() => {
    let active = true; setError(''); setDocuments(null);
    api.get<UpdDocument[]>(path).then(value => { if (active) setDocuments(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, path, refresh]);

  function reload() {
    if (!confirmNavigation()) return;
    setReplacing(false); setFile(null); setReason(''); setConflict(false); setRefresh(value => value + 1); onChanged?.();
  }
  async function save(content: { document: unknown } | { base64: string }) {
    if (!canWrite || busy || conflict) throw new Error('Сохранение сейчас недоступно.');
    if (documents?.length && !reason.trim()) throw new Error('Укажите причину замены УПД.');
    if (!window.confirm('Сохранить новую локальную версию УПД? Это не официальное исправление документа в ЭДО. Потребуется повторная проверка.')) throw new Error('Сохранение отменено.');
    setBusy(true); setError('');
    try {
      const result = await api.postIdempotent<UpdDocument>(`${path}/revisions`, {
        expectedRevision: documents?.[0]?.revision ?? (documents?.length ? 1 : 0),
        expectedShipmentRevision: shipment.currentRevision ?? 1, reason: reason.trim() || 'Первичный импорт', ...content,
      });
      setDocuments([result]); setFile(null); setReason(''); setReplacing(false); setRefresh(value => value + 1); onChanged?.();
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) setConflict(true);
      throw error;
    } finally { setBusy(false); }
  }
  async function upload() {
    if (!file || busy) return;
    try {
      if (file.size > MAX_UPD_XML_BYTES) throw new Error('XML превышает лимит 3 MiB.');
      const content = xmlEnvelope(await file.arrayBuffer());
      await save(content);
    } catch (error) { setError(errorText(error)); }
  }
  const initialValue = documents?.[0]?.document ?? {
    number: '', date: shipment.plannedShipDate,
    lines: shipment.lines.map((line, index) => ({ number: String(index + 1), sku: line.sku, gtin: null, quantity: line.quantity, unit: line.unit,
      groups: [{ transportPackage: null, batchNumber: line.batchNumber, quantityOnly: false, identifiers: [] }] })),
  };
  return <div className="stack">
    <section className="card"><div className="section-heading"><h2>УПД · поэкземплярная сверка ЧЗ</h2><button disabled={busy} onClick={reload}>Обновить УПД</button></div>
      <p className="muted">Сравниваем экземпляры УПД с поставкой: GTIN, количество, пропуски, лишние КИ, дубли и локальный состав агрегатов. Подпись, бухгалтерские реквизиты и статус ЭДО не проверяются.</p>
      <p className="alert warning">Замена создаёт локальную версию данных, а не официальное исправление УПД в ЭДО. Исходные файлы и старые отчёты сохраняются. После замены запустите новую проверку.</p>
      {error && <Alert>{error}</Alert>}
      {!documents && !error && <Loading />}
      {documents?.length === 0 && <p className="muted">УПД не загружен. Поэкземплярная сверка документа — INCOMPLETE.</p>}
      {documents?.map(document => <DocumentView key={document.id} document={document} />)}
      {canWrite && !!documents?.length && !replacing && <button onClick={() => setReplacing(true)}>Заменить УПД новой версией</button>}
    </section>
    {conflict && <Alert>Конфликт версий УПД или поставки. Обновите данные и повторите замену.<button onClick={reload}>Обновить после конфликта</button></Alert>}
    {canWrite && documents && (documents.length === 0 || replacing) && <div className="stack">
      <section className="card"><h2>{documents.length ? 'Замена УПД' : 'Импорт УПД'}</h2>
        <label>Причина {documents.length ? 'замены' : 'импорта'}<textarea value={reason} maxLength={1000} disabled={busy || conflict} onChange={event => setReason(event.target.value)} /></label>
        <fieldset disabled={busy || conflict}><h3>Загрузить XML УПД 5.03</h3>
          <p className="hint">Титул продавца, СЧФДОП или ДОП. UTF-8 / Windows-1251, до 3 MiB. Исходные байты сохраняются без перекодирования.</p>
          <label className="file-input">Выбрать XML УПД<input type="file" accept=".xml,application/xml,text/xml" onChange={event => { setFile(event.currentTarget.files?.[0] ?? null); setError(''); }} /></label>
          {file && <p>{file.name} · {file.size} байт</p>}
          <button className="primary" disabled={!file} onClick={upload}>Сохранить XML УПД новой версией</button>
        </fieldset>
      </section>
      <fieldset disabled={busy || conflict}><JsonEditor key={`${documents[0]?.id || 'initial'}-${refresh}`} title="Либо структурированный УПД JSON" description="Реквизиты и исходные идентификаторы из документа. kind: CODE или PACKAGE; raw сохраняется без нормализации. Формат ЦКП, не официальный XML ФНС." initialValue={initialValue} submitLabel="Сохранить УПД JSON новой версией" onSubmit={async value => save({ document: value })} /></fieldset>
      {replacing && <button disabled={busy} onClick={() => { if (confirmNavigation()) { setReplacing(false); setFile(null); setReason(''); } }}>Отменить замену УПД</button>}
    </div>}
    <UpdHistory key={refresh} api={api} path={path} />
  </div>;
}

function DocumentView({ document }: { document: UpdDocument }) {
  return <article><h3>УПД {document.document.number} · {document.document.date} · версия {document.revision ?? 1}</h3>
    <p><Badge>{document.format}</Badge> <Badge>{document.source}</Badge> · {dateTime(document.receivedAt)}</p>
    <p className="hint">Версия поставки {document.shipmentRevision ?? '—'} · {document.createdBy || '—'} · {document.reason || 'Первичный импорт'}</p>
    {document.sha256 && <p className="mono break">SHA-256 исходного XML: {document.sha256}</p>}
    <div className="table-scroll"><table><thead><tr><th>Строка</th><th>SKU / GTIN</th><th>Количество</th><th>Групп маркировки</th></tr></thead><tbody>
      {document.document.lines.map(line => <tr key={line.number}><td>{line.number}</td><td>{line.sku || 'SKU не указан'}<small>{line.gtin || 'GTIN — по каталогу SKU'}</small></td><td>{line.quantity ?? '—'} {line.unit || '—'}</td><td>{line.groups.length}</td></tr>)}
    </tbody></table></div>
    <details><summary>Сохранённые данные УПД и исходные идентификаторы</summary><pre className="json-view">{JSON.stringify(document.document, null, 2)}</pre></details>
  </article>;
}

function UpdHistory({ api, path }: { api: Api; path: string }) {
  const [page, setPage] = useState(0);
  const [history, setHistory] = useState<HistoryPage | null>(null);
  const [error, setError] = useState('');
  const [downloading, setDownloading] = useState(false);
  useEffect(() => {
    let active = true; setHistory(null); setError('');
    api.get<HistoryPage>(`${path}/revisions?page=${page}&size=50`).then(value => { if (active) setHistory(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, path, page]);
  return <section className="card"><h2>История УПД · сохранённые оригиналы</h2>
    {error && <Alert>{error}</Alert>}{!history && !error && <Loading />}
    {history?.items.map(document => <details key={document.id}><summary>Версия {document.revision} · {dateTime(document.receivedAt)} · {document.reason || 'Первичный импорт'}</summary>
      <DocumentView document={document} />
      <button disabled={downloading} onClick={async () => {
        setDownloading(true); setError('');
        try { await api.download(`${path}/revisions/${document.revision}/original`, `upd-${document.revision}.${document.format === 'FNS_5_03' ? 'xml' : 'json'}`); }
        catch (error) { setError(errorText(error)); } finally { setDownloading(false); }
      }}>Скачать исходный файл версии {document.revision}</button>
    </details>)}
    {history?.total === 0 && <p className="muted">История УПД пуста.</p>}
    <div className="pagination"><span>Страница {page + 1} · Всего {history?.total ?? '—'}</span><button disabled={!history || page === 0} onClick={() => setPage(value => value - 1)}>← Назад</button><button disabled={!history || (page + 1) * history.size >= history.total} onClick={() => setPage(value => value + 1)}>Далее →</button></div>
  </section>;
}
