import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, Badge, dateTime, Loading } from './components';
import type { ScanSession, ScanStep, Shipment } from './types';

const stepLabels: Record<ScanStep, string> = { GROUP: 'Групповой штрихкод', UNIT: 'Штрихкод единицы', MARKING: 'Код маркировки' };
const accepted = (status: string) => ['ACCEPTED', 'SUCCESS', 'OK', 'MATCH'].includes(status.toUpperCase());
const nextStep: Record<ScanStep, ScanStep> = { GROUP: 'UNIT', UNIT: 'MARKING', MARKING: 'GROUP' };

export function Scanner({ api, shipment, visible }: { api: Api; shipment: Shipment; visible: boolean }) {
  const [session, setSession] = useState<ScanSession | null>(null);
  const [resumeId, setResumeId] = useState('');
  const [lineId, setLineId] = useState(shipment.lines[0]?.id || '');
  const [step, setStep] = useState<ScanStep>('GROUP');
  const [raw, setRaw] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const input = useRef<HTMLInputElement>(null);
  const pending = useRef(false);

  useEffect(() => { if (visible && session && !busy) input.current?.focus(); }, [visible, session, busy]);

  async function loadSession(id: string) {
    const value = await api.get<ScanSession>(`/scan-sessions/${segment(id)}`);
    if (value.shipmentId !== shipment.id) throw new Error('Эта сессия относится к другой поставке.');
    setSession(value);
    const latest = [...(value.events || [])].reverse().find(event => accepted(event.status));
    if (latest) { setLineId(latest.lineId); setStep(nextStep[latest.step]); }
    else setStep('GROUP');
  }

  async function start(create: boolean) {
    if (pending.current) return;
    pending.current = true; setBusy(true); setError('');
    try {
      if (create) {
        const value = await api.post<ScanSession>(`/shipments/${segment(shipment.id)}/scan-sessions`);
        setSession(value); setResumeId(value.id); setStep('GROUP'); setRaw('');
      } else await loadSession(resumeId);
    } catch (error) { setError(errorText(error)); }
    finally { pending.current = false; setBusy(false); }
  }

  async function scan(event: FormEvent) {
    event.preventDefault();
    if (!session || !lineId || !raw.length || pending.current) return;
    pending.current = true; setBusy(true); setError('');
    try {
      const previous = new Set((session.events || []).map(event => event.id));
      const result = await api.post<ScanSession>(`/scan-sessions/${segment(session.id)}/events`, { lineId, step, raw });
      setSession(result);
      const newEvent = (result.events || []).find(event => !previous.has(event.id));
      if (newEvent && accepted(newEvent.status)) { setStep(nextStep[step]); setRaw(''); }
      else if (newEvent) setError(newEvent.reason || `Сканирование отклонено: ${newEvent.status}`);
      else setError('Сервер не вернул новое событие. Обновите сессию перед повторным сканированием.');
    } catch (error) { setError(errorText(error)); }
    finally { pending.current = false; setBusy(false); }
  }

  const events = session?.events || [];
  const specimens = new Set(events.filter(event => event.step === 'MARKING' && accepted(event.status)).map(event => event.identity || event.raw)).size;
  return <div className="stack"><section className="card">
    <div className="section-heading"><div><h2>Проверка физического образца</h2><p className="muted">HID-сканер работает как клавиатура. Завершайте сканирование клавишей Enter.</p></div><button className="primary" disabled={busy || !shipment.lines.length} onClick={() => start(true)}>{session ? 'Новая сессия' : 'Начать сессию'}</button></div>
    <div className="alert warning">Сканы подтверждают только проверенные экземпляры. Количество сканов и успешная сессия не доказывают проверку всей партии или всей поставки.</div>
    <div className="resume-row"><label>Открыть существующую сессию<input placeholder="ID сессии" value={resumeId} disabled={busy} onChange={event => setResumeId(event.target.value)} /></label><button disabled={busy || !resumeId} onClick={() => start(false)}>Открыть / обновить</button></div>
    {error && <Alert>{error}</Alert>}
    {busy && <Loading>Сервер обрабатывает запрос…</Loading>}
    {session && <>
      <div className="session-heading"><span className="mono break">Сессия {session.id}</span><Badge>{session.status}</Badge></div>
      <div className="scan-steps">{(['GROUP', 'UNIT', 'MARKING'] as const).map((value, index) => <div className={step === value ? 'current' : ''} key={value}><span>{index + 1}</span>{stepLabels[value]}</div>)}</div>
      <form onSubmit={scan}>
        <div className="form-grid"><label>Строка / партия<select value={lineId} disabled={busy} onChange={event => { setLineId(event.target.value); setStep('GROUP'); setRaw(''); }}>{shipment.lines.map(line => <option key={line.id} value={line.id}>{line.sku} · {line.batchNumber}</option>)}</select></label>
          <label>Шаг сканирования<select value={step} disabled={busy} onChange={event => setStep(event.target.value as ScanStep)}>{Object.entries(stepLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select></label></div>
        <label>{stepLabels[step]} · исходное значение<input ref={input} className="scan-input mono" value={raw} disabled={busy} autoComplete="off" spellCheck={false} placeholder="Сканируйте код или вставьте значение" onChange={event => setRaw(event.target.value)} /></label>
        <p className="hint">Пробелы и разделители в raw передаются без обрезки. После принятого кода маркировки цикл начинается с группового ШК; можно проверить следующий экземпляр.</p>
        <button className="primary" disabled={busy || !lineId || !raw.length}>Отправить скан · Enter</button>
      </form>
    </>}
  </section>
  {session && <section className="card"><div className="section-heading"><h2>Журнал сканирования</h2><Badge>{specimens} уникальных принятых кодов маркировки</Badge></div><p className="hint">Показатель рассчитан по событиям текущей сессии и не является долей проверки поставки.</p>
    {!events.length ? <div className="empty">Сканов пока нет.</div> : <div className="table-scroll"><table><thead><tr><th>Время / оператор</th><th>Строка / шаг</th><th>Исходный код</th><th>Результат</th></tr></thead><tbody>{[...events].reverse().map(event => <tr key={event.id}><td>{dateTime(event.occurredAt)}<small>{event.operator}</small></td><td>{stepLabels[event.step]}<small className="mono break">{event.lineId}</small></td><td><code className="raw-code">{event.raw}</code><small className="mono break">{event.identity}</small></td><td><Badge>{event.status}</Badge><small>{event.reason}</small></td></tr>)}</tbody></table></div>}
  </section>}
  </div>;
}
