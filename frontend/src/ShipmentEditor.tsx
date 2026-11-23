import { useEffect, useState, type FormEvent } from 'react';
import { Api, ApiError, errorText, segment } from './api';
import { Alert } from './components';
import { useUnsavedChanges } from './navigation';
import { rawCodes, replacementInput, shipmentInput, type ShipmentInput } from './revisions';
import type { Issue, Shipment } from './types';
import { MAX_IMPORT_BYTES } from './csv';

export function ShipmentEditor({ api, shipment, focus, onSaved, onCancel }: {
  api: Api; shipment: Shipment; focus?: Issue | null; onSaved: () => void; onCancel: () => void;
}) {
  const [data, setData] = useState(() => shipmentInput(shipment));
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [conflict, setConflict] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const changed = JSON.stringify(data) !== JSON.stringify(shipmentInput(shipment));
  const markSaved = useUnsavedChanges(changed || !!reason || busy, 'исправление поставки');
  useEffect(() => {
    const index = shipment.lines.findIndex(line => focus?.lineId ? line.id === focus.lineId : (!!focus?.sku && line.sku === focus.sku && (!focus.batchNumber || line.batchNumber === focus.batchNumber)));
    const field = focus?.field?.split('.').pop() || 'sku';
    const id = index >= 0 ? `edit-line-${index}-${field === 'raw' || field === 'identity' ? 'codes' : field}` : `edit-${field}`;
    const element = document.getElementById(id) || document.getElementById('edit-reference');
    element?.focus(); element?.scrollIntoView?.({ block: 'center' });
  }, [focus, shipment]);
  function lineChange(index: number, value: Partial<ShipmentInput['lines'][number]>) {
    setData(previous => ({ ...previous, lines: previous.lines.map((line, i) => i === index ? { ...line, ...value } : line) }));
    setConfirm(false);
  }
  function cancel() {
    if ((!changed && !reason) || window.confirm('Отменить исправление и удалить несохранённые изменения?')) onCancel();
  }
  async function save(event: FormEvent) {
    event.preventDefault();
    if (busy || conflict || !reason.trim() || !changed) return;
    if (!confirm) { setConfirm(true); return; }
    setBusy(true); setError('');
    try {
      await api.postIdempotent(`/shipments/${segment(shipment.id)}/revisions`, { expectedRevision: shipment.currentRevision ?? 1, reason: reason.trim(), data });
      // The parent unmounts this editor immediately. Clear the global guard
      // synchronously so the next tab click cannot observe the saved form.
      markSaved();
      onSaved();
    } catch (error) { setError(errorText(error)); setConflict(error instanceof ApiError && error.status === 409); }
    finally { setBusy(false); }
  }
  return <section className="card"><h2>Исправление поставки · версия {shipment.currentRevision ?? 1}</h2>
    <p className="muted">Сохранение создаёт новую неизменяемую версию. Предыдущие данные и отчёты останутся в истории; потребуется новая проверка.</p>
    <form onSubmit={save}><fieldset disabled={busy || conflict}>
      <div className="form-grid">{([['reference', 'Номер поставки'], ['manufacturer', 'Производитель'], ['plannedShipDate', 'Дата отгрузки']] as const).map(([field, label]) =>
        <label key={field}>{label}<input id={`edit-${field}`} type={field === 'plannedShipDate' ? 'date' : 'text'} required value={data[field]} onChange={event => { setData({ ...data, [field]: event.target.value }); setConfirm(false); }} /></label>)}</div>
      <label className="file-input">Заменить данные из JSON<input type="file" accept=".json,application/json" onChange={async event => {
        const element = event.currentTarget; const file = element.files?.[0]; if (!file) return;
        setBusy(true); setError('');
        try {
          if (file.size > MAX_IMPORT_BYTES) throw new Error('Файл превышает лимит 5 МБ.');
          setData(replacementInput(JSON.parse(await file.text()))); setConfirm(false);
        } catch (error) { setError(errorText(error)); } finally { setBusy(false); element.value = ''; }
      }} /></label>
      {data.lines.map((line, index) => <article className="shipment-line" key={index}>
        <div className="section-heading"><h3>Строка {index + 1}</h3><button type="button" onClick={() => { setData({ ...data, lines: data.lines.filter((_, i) => i !== index) }); setConfirm(false); }}>Удалить строку</button></div>
        <div className="form-grid">{([
          ['sku', 'SKU', 'text'], ['batchNumber', 'Партия', 'text'], ['productionDate', 'Дата производства', 'date'], ['expiryDate', 'Срок годности', 'date'],
          ['quantity', 'Количество', 'number'], ['unit', 'Единица', 'text'], ['unitBarcode', 'Штрихкод единицы', 'text'], ['groupBarcode', 'Групповой штрихкод', 'text'],
        ] as const).map(([field, label, type]) => <label key={field}>{label}<input id={`edit-line-${index}-${field}`} type={type} step={type === 'number' ? 'any' : undefined} required={field !== 'unitBarcode' && field !== 'groupBarcode'} value={line[field] ?? ''} onChange={event => lineChange(index, { [field]: type === 'number' ? Number(event.target.value) : event.target.value })} /></label>)}</div>
        <label>Исходные коды маркировки · один raw на строку<textarea id={`edit-line-${index}-codes`} className="mono" rows={5} spellCheck={false} value={line.codes.map(code => code.raw).join('\n')} onChange={event => lineChange(index, { codes: rawCodes(event.target.value) })} /></label>
        <p className="hint">Разделитель GS, пробелы и повторы сохраняются без нормализации. Строки разделяют коды; не вставляйте печатное «GS» вместо управляющего символа.</p>
      </article>)}
      <button type="button" onClick={() => { setData({ ...data, lines: [...data.lines, { sku: '', batchNumber: '', productionDate: '', expiryDate: '', quantity: 1, unit: 'PCS', unitBarcode: '', groupBarcode: '', codes: [] }] }); setConfirm(false); }}>+ Добавить строку</button>
      <label>Причина исправления<textarea required value={reason} maxLength={1000} onChange={event => { setReason(event.target.value); setConfirm(false); }} /></label>
      {confirm && <div className="alert warning" role="status">Подтвердите создание новой версии поставки. Текущий отчёт перестанет подтверждать актуальные данные.</div>}
      <div className="actions"><button className="primary" disabled={!changed || !reason.trim()}>{confirm ? 'Подтвердить и сохранить новую версию' : 'Сохранить новую версию'}</button></div>
    </fieldset></form>
    {error && <Alert>{error}</Alert>}
    {conflict && <button onClick={() => { if (window.confirm('Загрузить актуальные данные? Несохранённое исправление будет удалено.')) onSaved(); }}>Обновить данные с сервера</button>}
    <button className="quiet" disabled={busy} onClick={cancel}>Отменить исправление</button>
  </section>;
}
