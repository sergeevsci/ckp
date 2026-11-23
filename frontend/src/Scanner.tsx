import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Api, ApiError, errorText, segment } from './api';
import { Alert, Badge, dateTime, Loading, Pagination } from './components';
import type { ScanSession, ScanStep, Shipment } from './types';
import { newScanAttempt, type ScanAttempt } from './scanAttempt';
import { useUnsavedChanges } from './navigation';

const stepLabels: Record<ScanStep, string> = { GROUP: 'Групповой штрихкод', UNIT: 'Штрихкод единицы', MARKING: 'Код маркировки' };
const accepted = (status: string) => status === 'PASS';
const nextStep: Record<ScanStep, ScanStep> = { GROUP: 'UNIT', UNIT: 'MARKING', MARKING: 'GROUP' };

export function Scanner({ api, shipment, visible, canWrite, onChanged }: { api: Api; shipment: Shipment; visible: boolean; canWrite: boolean; onChanged?: () => void }) {
  const [session, setSession] = useState<ScanSession | null>(null);
  const [resumeId, setResumeId] = useState('');
  const [lineId, setLineId] = useState(shipment.lines[0]?.id || '');
  const [step, setStep] = useState<ScanStep>('GROUP');
  const [raw, setRaw] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [page, setPage] = useState(0);
  const [sessions, setSessions] = useState<ScanSession[]>([]);
  const [listLoading, setListLoading] = useState(false);
  const [listError, setListError] = useState('');
  const [listRevision, setListRevision] = useState(0);
  const input = useRef<HTMLTextAreaElement>(null);
  const pending = useRef(false);
  const [retry, setRetry] = useState<ScanAttempt | null>(null);
  const [sessionConflict, setSessionConflict] = useState(false);
  const [createRetry, setCreateRetry] = useState(false);
  const staleSession = sessionConflict || (session?.shipmentRevision !== undefined && session.shipmentRevision !== (shipment.currentRevision ?? 1));
  useUnsavedChanges(!!retry || createRetry || busy || !!raw, 'HID-сканирование');

  useEffect(() => { if (visible && session && !busy) input.current?.focus(); }, [visible, session, busy]);

  useEffect(() => {
    if (!visible) return;
    let active = true;
    setListLoading(true); setListError('');
    api.get<ScanSession[]>(`/shipments/${segment(shipment.id)}/scan-sessions`).then(value => {
      if (active) setSessions(value);
    }).catch(error => { if (active) setListError(errorText(error)); })
      .finally(() => { if (active) setListLoading(false); });
    return () => { active = false; };
  }, [api, shipment.id, visible, listRevision]);

  async function loadSession(id: string) {
    const value = await api.get<ScanSession>(`/scan-sessions/${segment(id)}`);
    if (value.shipmentId !== shipment.id) throw new Error('Эта сессия относится к другой поставке.');
    setSession(value);
    setSessionConflict(false);
    setResumeId(value.id); setRaw('');
    setPage(0);
    const latest = [...(value.events || [])].reverse().find(event => accepted(event.status));
    if (latest) { setLineId(latest.lineId); setStep(nextStep[latest.step]); }
    else setStep('GROUP');
  }

  async function start(create: boolean) {
    if (pending.current || retry || (!create && createRetry) || (create && !canWrite)) return;
    pending.current = true; setBusy(true); setError('');
    try {
      if (create) {
        const value = await api.postIdempotent<ScanSession>(`/shipments/${segment(shipment.id)}/scan-sessions`);
        setSession(value); setResumeId(value.id); setStep('GROUP'); setRaw(''); setPage(0);
        setLineId(shipment.lines[0]?.id || '');
        setCreateRetry(false); setSessionConflict(false); onChanged?.();
        setSessions(previous => [value, ...previous.filter(item => item.id !== value.id)]);
      } else await loadSession(resumeId);
    } catch (error) {
      setError(errorText(error));
      if (create) setCreateRetry(error instanceof ApiError && error.code === 'NETWORK');
      if (error instanceof ApiError && error.code === 'NETWORK') onChanged?.();
    }
    finally { pending.current = false; setBusy(false); }
  }

  async function scan(event: FormEvent) {
    event.preventDefault();
    if (!canWrite || !session || !lineId || !raw.length || pending.current || retry || createRetry || staleSession) return;
    await sendScan(newScanAttempt(session.id, lineId, step, raw));
  }

  async function sendScan(attempt: ScanAttempt) {
    if (!canWrite || pending.current || !session) return;
    pending.current = true; setBusy(true); setError('');
    try {
      const previous = new Set((session.events || []).map(event => event.id));
      const result = await api.post<ScanSession>(`/scan-sessions/${segment(attempt.sessionId)}/events`, attempt.body, attempt.key);
      setRetry(null);
      setSession(result);
      setSessions(previous => previous.map(item => item.id === result.id ? result : item));
      setPage(0);
      const newEvent = (result.events || []).find(event => !previous.has(event.id));
      if (newEvent && accepted(newEvent.status)) { setStep(nextStep[attempt.body.step]); setRaw(''); }
      else if (newEvent) setError(newEvent.reason || `Сканирование отклонено: ${newEvent.status}`);
      else setError('Сервер не вернул новое событие. Обновите сессию перед повторным сканированием.');
      onChanged?.();
    } catch (error) {
      setError(errorText(error));
      setRetry(error instanceof ApiError && error.code === 'NETWORK' ? attempt : null);
      if (error instanceof ApiError && error.code === 'NETWORK') onChanged?.();
      if (error instanceof ApiError && error.status === 409) setSessionConflict(true);
    }
    finally { pending.current = false; setBusy(false); }
  }

  const events = session?.events || [];
  const specimens = new Set(events.filter(event => event.step === 'MARKING' && accepted(event.status)).map(event => event.identity || event.raw)).size;
  return <div className="stack"><section className="card">
    <div className="section-heading"><div><h2>Проверка физического образца</h2><p className="muted">HID-сканер работает как клавиатура. Завершайте сканирование клавишей Enter.</p></div>{canWrite && <button className="primary" disabled={busy || !!retry || !shipment.lines.length} onClick={() => start(true)}>{createRetry ? 'Повторить создание сессии' : session ? 'Новая сессия' : 'Начать сессию'}</button>}</div>
    <div className="alert warning">Сначала выполните цифровую проверку во вкладке «Проверки и отчёты». Сканы подтверждают только проверенные экземпляры. PASS сессии не означает готовность всей партии или поставки.</div>
    <div className="section-heading"><h3>Сохранённые сессии поставки</h3><button disabled={listLoading || busy} onClick={() => setListRevision(value => value + 1)}>Обновить список сессий</button></div>
    {listLoading && <Loading>Загружаем сохранённые сессии…</Loading>}
    {listError && <Alert>{listError} Можно открыть сессию по ID ниже.</Alert>}
    {!listLoading && !listError && !sessions.length && <p className="hint">Сохранённых сессий пока нет.</p>}
    {!!sessions.length && <label>Выбрать сохранённую сессию<select value={sessions.some(item => item.id === resumeId) ? resumeId : ''} disabled={busy || !!retry} onChange={event => setResumeId(event.target.value)}><option value="">Выберите сессию и нажмите «Открыть / обновить»</option>{sessions.map(item => <option key={item.id} value={item.id}>{item.id} · версия {item.shipmentRevision ?? '—'} · {item.status} · {item.events?.length || 0} событий</option>)}</select></label>}
    <div className="resume-row"><label>Открыть существующую сессию<input placeholder="ID сессии" value={resumeId} disabled={busy || !!retry} onChange={event => setResumeId(event.target.value)} /></label><button disabled={busy || !!retry || !resumeId} onClick={() => start(false)}>Открыть / обновить</button></div>
    {error && <Alert>{error}</Alert>}
    {busy && <Loading>Сервер обрабатывает запрос…</Loading>}
    {retry && <div className="alert warning"><p>Ответ на скан потерян. Повтор отправит тот же raw, строку и шаг с прежним ключом — второе событие не создаётся.</p><button disabled={busy} onClick={() => sendScan(retry)}>Повторить неподтверждённый скан</button></div>}
    {createRetry && <div className="alert warning">Ответ на создание сессии потерян. Нажмите «Повторить создание сессии»: прежний ключ запроса восстановит созданную сессию без дубликата.</div>}
    {staleSession && <div className="alert warning">Сессия относится к прежней версии поставки или больше недоступна для записи. Обновите поставку и начните новую сессию. История доступна для чтения.</div>}
    {session && <>
      <div className="session-heading"><span className="mono break">Сессия {session.id}</span><Badge>{session.status}</Badge></div>
      <p className="hint">Область: <strong>{session.scope}</strong> — только образцы. Статус цифровой проверки: <strong>{session.digitalStatus}</strong>; её режим и ограничения смотрите в отчёте.</p>
      {canWrite && !staleSession && <><div className="scan-steps">{(['GROUP', 'UNIT', 'MARKING'] as const).map((value, index) => <div className={step === value ? 'current' : ''} key={value}><span>{index + 1}</span>{stepLabels[value]}</div>)}</div>
      <form onSubmit={scan}><fieldset disabled={!!retry || createRetry}>
        <div className="form-grid"><label>Строка / партия<select value={lineId} disabled={busy || events.filter(event => accepted(event.status)).length % 3 !== 0} onChange={event => { setLineId(event.target.value); setStep('GROUP'); setRaw(''); }}>{shipment.lines.map(line => <option key={line.id} value={line.id}>{line.sku} · {line.batchNumber}</option>)}</select></label>
          <label>Шаг сканирования<select value={step} disabled={busy} onChange={event => setStep(event.target.value as ScanStep)}>{Object.entries(stepLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select></label></div>
        <label>{stepLabels[step]} · исходное значение<textarea ref={input} rows={2} className="scan-input mono" value={raw} disabled={busy} autoComplete="off" spellCheck={false} placeholder="Сканируйте код или вставьте значение" onChange={event => setRaw(event.target.value)} onKeyDown={event => {
          if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
            event.preventDefault(); event.currentTarget.form?.requestSubmit();
          }
        }} /></label>
        <p className="hint">Пробелы и разделители в raw передаются без обрезки. После принятого кода маркировки цикл начинается с группового ШК; можно проверить следующий экземпляр.</p>
        <button className="primary" disabled={busy || !lineId || !raw.length}>Отправить скан · Enter</button>
      </fieldset></form></>}
    </>}
  </section>
  {session && <section className="card"><div className="section-heading"><h2>Журнал сканирования</h2><Badge>{specimens} уникальных принятых кодов маркировки</Badge></div><p className="hint">Показатель рассчитан по событиям текущей сессии и не является долей проверки поставки.</p>
    {!events.length ? <div className="empty">Сканов пока нет.</div> : <div className="table-scroll"><table><thead><tr><th>Время / оператор</th><th>Строка / шаг</th><th>Исходный код</th><th>Результат</th></tr></thead><tbody>{[...events].reverse().slice(page * 50, (page + 1) * 50).map(event => <tr key={event.id}><td>{dateTime(event.occurredAt)}<small>{event.operator}</small></td><td>{stepLabels[event.step]}<small className="mono break">{event.lineId}</small></td><td><code className="raw-code">{event.raw}</code><small className="mono break">{event.identity}</small></td><td><Badge>{event.status}</Badge><small>{event.reason}</small></td></tr>)}</tbody></table></div>}
    <Pagination page={page} total={events.length} onChange={setPage} />
  </section>}
  </div>;
}
