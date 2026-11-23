import { useState } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, JsonEditor, Loading } from './components';
import type { Shipment } from './types';

export function Aggregation({ api, shipment, canWrite, onChanged }: { api: Api; shipment: Shipment; canWrite: boolean; onChanged?: () => void }) {
  const [view, setView] = useState<unknown>(undefined);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const path = `/shipments/${segment(shipment.id)}/aggregation`;
  const initialValue = {
    packages: [{
      code: 'DEMO-KITU-25', type: 'KITU',
      children: shipment.lines.flatMap(line => line.codes).slice(0, 25)
        .map(code => ({ kind: 'CODE', value: code.identity })),
    }],
  };

  async function load() {
    setLoading(true); setError('');
    try { setView(await api.get<unknown>(path)); }
    catch (error) { setError(errorText(error)); }
    finally { setLoading(false); }
  }

  return <section className="card aggregation-panel">
    <div className="section-heading"><h2>Агрегация · необязательно</h2><button disabled={loading} onClick={load}>Загрузить агрегацию с сервера</button></div>
    <p className="muted">Локальная структура КИТУ/КИГУ. Она не подтверждает регистрацию упаковок или агрегации в Честном знаке и реальную готовность поставки.</p>
    {loading && <Loading />}
    {error && <Alert>{error} Модуль агрегации необязателен; данные поставки и другие вкладки доступны.</Alert>}
    {view !== undefined && <details open><summary>Данные сервера: источник, время получения и упаковки</summary><pre className="json-view">{JSON.stringify(view, null, 2)}</pre></details>}
    {canWrite && <details><summary>Импортировать структуру JSON</summary>
      <p className="hint">Формат: packages → code, type (KITU или KIGU), children → kind (CODE или PACKAGE), value. Для CODE используйте нормализованный CIS (identity из строки поставки), для PACKAGE — код вложенной упаковки. Шаблон содержит до первых 25 кодов поставки; проверьте и отредактируйте его перед отправкой. Правила проверяет сервер.</p>
      <JsonEditor title="Структура агрегации" description="Импорт только JSON. Синтетический код DEMO-KITU-25 — пример локальной упаковки, не зарегистрированный реальный КИТУ." initialValue={initialValue} submitLabel="Сохранить агрегацию" onSubmit={async value => {
        setView(await api.post<unknown>(path, value)); setError(''); onChanged?.();
      }} />
    </details>}
    <p className="hint">После изменения структуры запустите новую проверку: уже созданные отчёты неизменяемы.</p>
  </section>;
}
