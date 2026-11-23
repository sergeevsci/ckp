import { useEffect, useState } from 'react';
import { Api, ApiError, errorText, segment } from './api';
import { Alert, Badge, JsonEditor, Loading } from './components';
import { can } from './access';
import { confirmNavigation, useUnsavedChanges } from './navigation';
import { RevisionHistory } from './RevisionHistory';
import type { Product, Role } from './types';
import { productRevisionInput } from './revisions';

export function Catalog({ api, role, initialProductId }: { api: Api; role: Role; initialProductId?: string | null }) {
  const [items, setItems] = useState<Product[] | null>(null);
  const [selectedId, setSelectedId] = useState(initialProductId || '');
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    let active = true; setError(''); setItems(null);
    api.get<Product[]>('/products').then(value => { if (active) setItems(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, refresh]);
  const selected = items?.find(item => item.id === selectedId);
  return <div className="stack"><section className="card"><div className="section-heading"><h2>Товары организации</h2><button onClick={() => { if (confirmNavigation()) setRefresh(value => value + 1); }}>Обновить</button></div>
    {error ? <Alert>{error}</Alert> : !items ? <Loading /> : !items.length ? <div className="empty">Каталог пуст. Добавьте товары перед созданием поставки.</div> : <div className="table-scroll"><table><thead><tr><th>SKU / товар</th><th>GTIN</th><th>Группа / единица</th><th>Версия</th></tr></thead><tbody>{items.map(item => <tr key={item.id}><td><button className="link" onClick={() => { if (confirmNavigation()) setSelectedId(item.id); }}>{item.name}</button><small>{item.sku}</small></td><td className="mono">{item.gtin}</td><td>{item.productGroup}<small>{item.unit}</small></td><td><Badge>{item.currentRevision ?? 1}</Badge></td></tr>)}</tbody></table></div>}
    {!!selectedId && items && !selected && <Alert>Товар недоступен в текущем каталоге.</Alert>}
  </section>{selected && <ProductDetail key={`${selected.id}-${refresh}`} api={api} role={role} product={selected} onSaved={() => setRefresh(value => value + 1)} />}</div>;
}

export function ProductDetail({ api, role, product, onSaved }: { api: Api; role: Role; product: Product; onSaved: () => void }) {
  const [editing, setEditing] = useState(false);
  return <div className="stack"><section className="card"><div className="section-heading"><h2>{product.sku} · {product.name}</h2>{can(role, 'catalog') && !editing && <button onClick={() => setEditing(true)}>Исправить товар</button>}</div>
    <p>Версия {product.currentRevision ?? 1} · GTIN {product.gtin}</p>
    <details><summary>Все поля товара</summary><pre className="json-view">{JSON.stringify(product, null, 2)}</pre></details>
  </section>{editing && can(role, 'catalog') && <ProductEditor api={api} product={product} onSaved={onSaved} onCancel={() => setEditing(false)} />}
    <RevisionHistory<Product> api={api} path={`/products/${segment(product.id)}/revisions`} />
  </div>;
}

function ProductEditor({ api, product, onSaved, onCancel }: { api: Api; product: Product; onSaved: () => void; onCancel: () => void }) {
  const [reason, setReason] = useState('');
  const [gtinCorrection, setGtinCorrection] = useState(false);
  const [conflict, setConflict] = useState(false);
  useUnsavedChanges(!!reason || gtinCorrection);
  const { id: _id, currentRevision: _revision, ...data } = product;
  return <section className="card"><h2>Новая версия товара</h2><p className="hint">SKU неизменяем. Исправление GTIN требует отдельного подтверждения. Старые отчёты сохраняют исходные данные каталога.</p>
    <label>Причина исправления<textarea value={reason} maxLength={2000} onChange={event => setReason(event.target.value)} /></label>
    <label className="checkbox"><input type="checkbox" checked={gtinCorrection} onChange={event => setGtinCorrection(event.target.checked)} />Подтверждаю исправление GTIN этого товара</label>
    <fieldset disabled={conflict}><JsonEditor initialValue={data} title="Поля товара" description="Редактируйте name, gtin, unit, productGroup, veterinaryRequired и barcodes. SKU должен остаться прежним." submitLabel="Сохранить новую версию товара" onSubmit={async value => {
      if (conflict) throw new Error('Обновите товар после конфликта версий.');
      const input = productRevisionInput(product, value, reason, gtinCorrection);
      if (!window.confirm('Создать новую версию товара? Потребуется повторная проверка затронутых поставок.')) throw new Error('Сохранение отменено.');
      try { await api.post(`/products/${segment(product.id)}/revisions`, input); onSaved(); }
      catch (error) { if (error instanceof ApiError && error.status === 409) setConflict(true); throw error; }
    }} /></fieldset>
    {conflict && <Alert>Конфликт версий. Обновите товар перед новым исправлением.<button onClick={() => { if (window.confirm('Удалить несохранённое исправление и загрузить товар?')) onSaved(); }}>Обновить товар</button></Alert>}
    <button className="quiet" onClick={() => { if (confirmNavigation()) onCancel(); }}>Отменить исправление товара</button>
  </section>;
}
