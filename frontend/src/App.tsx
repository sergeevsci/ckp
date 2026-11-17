import { useEffect, useState, type FormEvent } from 'react';
import { Api, errorText } from './api';
import { Alert, Badge, JsonEditor, Loading } from './components';
import { ShipmentDetail } from './ShipmentDetail';
import { catalogTemplate, demoScenarios, shipmentTemplate } from './templates';
import type { Product, Shipment, ShipmentSummary, User } from './types';
import { can } from './access';
import { PasswordSetupForm, Profile } from './Account';
import { Employees } from './Employees';

export function App() {
  const [session, setSession] = useState<{ api: Api; user: User } | null>(null);
  const [notice, setNotice] = useState('');
  function logout(message = '') { session?.api.clear(); setSession(null); setNotice(message); }
  return session
    ? <Workspace api={session.api} user={session.user} onLogout={logout} />
    : <Login notice={notice} onLogin={(api, user) => { setNotice(''); setSession({ api, user }); }} />;
}

function Login({ onLogin, notice }: { onLogin: (api: Api, user: User) => void; notice: string }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [setup, setSetup] = useState(false);
  const [message, setMessage] = useState(notice);

  async function submit(event: FormEvent) {
    event.preventDefault(); setBusy(true); setError('');
    let api: Api | undefined;
    try {
      if (username.includes(':')) throw new Error('Логин HTTP Basic не может содержать двоеточие.');
      api = new Api(username, password);
      const user = await api.get<User>('/me');
      setPassword('');
      onLogin(api, user);
    } catch (error) { api?.clear(); setPassword(''); setError(errorText(error)); }
    finally { setBusy(false); }
  }

  return <main className="login-layout">
    <section className="login-story">
      <div className="brand"><span className="brand-mark">К</span> ЦКП<span className="brand-sub">контроль поставок</span></div>
      <div><p className="eyebrow">ДО ОТГРУЗКИ, А НЕ ПОСЛЕ</p>
        <h1>Уверенность<br />в каждой<br /><em>поставке.</em></h1>
        <p className="story-text">Товары, партии и коды маркировки — в едином рабочем пространстве. Ошибки видны до отправки.</p>
      </div>
      <div className="story-footer"><span>01 / Данные</span><span>02 / Проверка</span><span>03 / Решение</span></div>
    </section>
    <section className="login-form-wrap">{setup
      ? <PasswordSetupForm onCancel={() => setSetup(false)} onDone={() => { setSetup(false); setMessage('Пароль установлен. Войдите с вашим логином и новым паролем.'); }} />
      : <form className="login-form" onSubmit={submit}>
      <p className="eyebrow">РАБОЧЕЕ ПРОСТРАНСТВО</p><h2>Вход в систему</h2>
      {message && <p className="alert" role="status">{message}</p>}
      <p className="muted">Используйте учётную запись вашей организации.</p>
      <label>Логин<input autoComplete="username" required value={username} disabled={busy} onChange={event => setUsername(event.target.value)} /></label>
      <label>Пароль<input type="password" autoComplete="current-password" required value={password} disabled={busy} onChange={event => setPassword(event.target.value)} /></label>
      {error && <Alert>{error}</Alert>}
      <button className="primary wide" disabled={busy}>{busy ? 'Проверяем учётную запись…' : 'Войти в рабочее пространство →'}</button>
      <button type="button" className="quiet" disabled={busy} onClick={() => { setPassword(''); setUsername(''); setError(''); setMessage(''); setSetup(true); }}>Установить пароль по токену</button>
      <p className="hint">Авторизация HTTP Basic. Данные входа хранятся только в памяти вкладки. После обновления страницы потребуется повторный вход.</p>
    </form>}</section>
  </main>;
}

type Page = 'shipments' | 'catalog' | 'new-shipment' | 'import-catalog' | 'demo' | 'users' | 'profile';

function Workspace({ api, user, onLogout }: { api: Api; user: User; onLogout: (message?: string) => void }) {
  const [page, setPage] = useState<Page>('shipments');
  const [shipmentId, setShipmentId] = useState<string | null>(null);
  const [revision, setRevision] = useState(0);
  function navigate(next: Page) { setShipmentId(null); setPage(next); }
  function openShipment(shipment: Shipment) { setShipmentId(shipment.id); setPage('shipments'); setRevision(value => value + 1); }
  const labels: Record<Page, string> = { shipments: 'Поставки', catalog: 'Каталог товаров', 'new-shipment': 'Новая поставка', 'import-catalog': 'Импорт каталога', demo: 'Демонстрационные сценарии', users: 'Сотрудники', profile: 'Профиль' };

  return <div className="workspace">
    <aside className="sidebar">
      <div className="brand"><span className="brand-mark">К</span><span>ЦКП<small>контроль поставок</small></span></div>
      <div className="sidebar-label">РАБОЧЕЕ ПРОСТРАНСТВО</div>
      <nav aria-label="Главное меню">
        <button className={page === 'shipments' || page === 'new-shipment' ? 'active' : ''} onClick={() => navigate('shipments')}><span>▤</span> Поставки</button>
        <button className={page === 'catalog' || page === 'import-catalog' ? 'active' : ''} onClick={() => navigate('catalog')}><span>▦</span> Каталог товаров</button>
        {can(user.role, 'demo') && <button className={page === 'demo' ? 'active' : ''} onClick={() => navigate('demo')}><span>◇</span> Демо-сценарии</button>}
        {can(user.role, 'users') && <button className={page === 'users' ? 'active' : ''} onClick={() => navigate('users')}><span>♙</span> Сотрудники</button>}
        <button className={page === 'profile' ? 'active' : ''} onClick={() => navigate('profile')}><span>○</span> Профиль</button>
      </nav>
      <div className="sidebar-bottom"><div className="connection-dot" /> API / v1<p>Данные и результаты поступают с backend.</p></div>
    </aside>
    <div className="main-shell">
      <header className="topbar"><span>{user.organizationName || user.organizationId}</span><div className="account"><span>{user.username}<small>{user.role}</small></span><button className="quiet" onClick={() => onLogout()}>Выйти</button></div></header>
      <main className="content">
        <div className="breadcrumb">Рабочее пространство <span>/</span> {labels[page]}</div>
        {shipmentId ? <ShipmentDetail key={shipmentId} api={api} role={user.role} shipmentId={shipmentId} onBack={() => { setShipmentId(null); setRevision(value => value + 1); }} /> : <>
          <div className="page-heading"><div><p className="eyebrow">КОНТРОЛЬ ПЕРЕД ОТГРУЗКОЙ</p><h1>{labels[page]}</h1></div>
            {page === 'shipments' && can(user.role, 'shipment') && <button className="primary" onClick={() => navigate('new-shipment')}>+ Создать поставку</button>}
            {page === 'catalog' && can(user.role, 'catalog') && <button className="primary" onClick={() => navigate('import-catalog')}>+ Добавить товары</button>}
          </div>
          {page === 'shipments' && <Shipments key={revision} api={api} onOpen={setShipmentId} />}
          {page === 'catalog' && <Catalog key={revision} api={api} />}
          {page === 'new-shipment' && can(user.role, 'shipment') && <JsonEditor csvKind="shipment" title="Данные новой поставки" description="Заполните номер, производителя и дату отгрузки. Для каждой строки укажите SKU из каталога, партию, даты, количество и полные коды маркировки. Шаблон нужно заменить вашими данными." initialValue={shipmentTemplate} submitLabel="Создать поставку" onSubmit={async value => openShipment(await api.post<Shipment>('/shipments/import', value))} />}
          {page === 'import-catalog' && can(user.role, 'catalog') && <JsonEditor csvKind="catalog" title="Добавление товаров в каталог" description="Укажите SKU, название, GTIN и штрихкоды. unit: PCS; kind: UNIT или GROUP; format: GS1 или EXACT. Файл и ручное редактирование используют один JSON-запрос." initialValue={catalogTemplate} submitLabel="Импортировать каталог" onSubmit={async value => { await api.post('/catalog/import', value); setRevision(value => value + 1); }} />}
          {page === 'demo' && can(user.role, 'demo') && <Demo api={api} onCreated={openShipment} />}
          {page === 'users' && can(user.role, 'users') && <Employees api={api} currentUserId={user.id} onProfile={() => navigate('profile')} onAccessChanged={() => onLogout('Ваш доступ изменён. Сеанс завершён; при наличии доступа войдите заново.')} />}
          {page === 'profile' && <Profile api={api} user={user} onPasswordChanged={() => onLogout('Пароль изменён. Сеанс завершён; войдите заново с новым паролем.')} />}
        </>}
        <footer className="scope-note">Контроль маркировки и согласованности данных поставки. HID-сканирование и ВСД — дополнительные проверки; выборочная проверка не подтверждает всю поставку. Режим и ограничения смотрите в отчёте.</footer>
      </main>
    </div>
  </div>;
}

function Shipments({ api, onOpen }: { api: Api; onOpen: (id: string) => void }) {
  const [items, setItems] = useState<ShipmentSummary[] | null>(null);
  const [error, setError] = useState('');
  const [filter, setFilter] = useState('');
  const [refresh, setRefresh] = useState(0);
  const [page, setPage] = useState(0);
  useEffect(() => {
    let active = true; setError(''); setItems(null);
    api.get<ShipmentSummary[]>(`/shipments?page=${page}`).then(value => { if (active) setItems(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, refresh, page]);
  const filtered = items?.filter(item => `${item.reference} ${item.manufacturer}`.toLocaleLowerCase('ru').includes(filter.toLocaleLowerCase('ru')));
  return <>
    <div className="stats-grid"><div className="stat"><span>Поставок на странице</span><strong>{items?.length ?? '—'}</strong><small>страница {page + 1} · до 100 записей</small></div><div className="stat"><span>Товарных строк на странице</span><strong>{items?.reduce((sum, item) => sum + item.lineCount, 0) ?? '—'}</strong><small>по данным сервера</small></div><div className="stat stat-note"><span>Решение по поставке</span><h3>Начинается с проверки</h3><small>Откройте поставку и запустите проверку. Статус списка не заменяет отчёт.</small></div></div>
    <section className="card"><div className="section-heading"><h2>Реестр поставок</h2><button onClick={() => setRefresh(value => value + 1)}>Обновить</button></div>
      <input className="search" aria-label="Поиск поставок на текущей странице" placeholder="Поиск на странице по номеру или производителю…" value={filter} onChange={event => setFilter(event.target.value)} />
      {error ? <Alert>{error}</Alert> : !items ? <Loading /> : !filtered?.length ? <div className="empty">{items.length ? 'По вашему запросу ничего не найдено.' : 'Поставок пока нет. Создайте первую поставку или загрузите JSON.'}</div> : <div className="table-scroll"><table><thead><tr><th>Поставка</th><th>Производитель</th><th>Отгрузка</th><th>Строк</th><th>Статус сервера</th><th /></tr></thead><tbody>{filtered.map(item => <tr key={item.id}><td><button className="link" onClick={() => onOpen(item.id)}>{item.reference}</button></td><td>{item.manufacturer}</td><td>{item.plannedShipDate}</td><td>{item.lineCount}</td><td><Badge>{item.status}</Badge></td><td><button className="quiet" aria-label={`Открыть ${item.reference}`} onClick={() => onOpen(item.id)}>→</button></td></tr>)}</tbody></table></div>}
      <div className="pagination"><span>Страница {page + 1}</span><button disabled={!items || page === 0} onClick={() => setPage(value => value - 1)}>← Назад</button><button disabled={!items || items.length < 100} onClick={() => setPage(value => value + 1)}>Далее →</button></div>
    </section>
  </>;
}

function Catalog({ api }: { api: Api }) {
  const [items, setItems] = useState<Product[] | null>(null);
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    let active = true; setError(''); setItems(null);
    api.get<Product[]>('/products').then(value => { if (active) setItems(value); }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, refresh]);
  return <section className="card"><div className="section-heading"><h2>Товары организации</h2><button onClick={() => setRefresh(value => value + 1)}>Обновить</button></div>
    {error ? <Alert>{error}</Alert> : !items ? <Loading /> : !items.length ? <div className="empty">Каталог пуст. Добавьте товары перед созданием поставки.</div> : <div className="table-scroll"><table><thead><tr><th>SKU / товар</th><th>GTIN</th><th>Группа / единица</th><th>Штрихкоды</th><th>ВСД</th></tr></thead><tbody>{items.map(item => <tr key={item.id}><td><strong>{item.name}</strong><small>{item.sku}</small></td><td className="mono">{item.gtin}</td><td>{item.productGroup}<small>{item.unit}</small></td><td>{item.barcodes.map((barcode, index) => <small key={index} className="mono">{barcode.kind}: {barcode.value} ({barcode.format})</small>)}</td><td>{item.veterinaryRequired ? 'Требуется' : 'Не требуется'}</td></tr>)}</tbody></table></div>}
  </section>;
}

function Demo({ api, onCreated }: { api: Api; onCreated: (shipment: Shipment) => void }) {
  const [scenario, setScenario] = useState('GOOD');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  return <section className="card narrow"><div className="alert warning"><strong>ДЕМО / MOCK</strong><p>Сценарий создаёт демонстрационную поставку на сервере. Успешный результат симуляции не подтверждает реальную готовность к отгрузке.</p></div><h2>Проверить поведение системы</h2>
    <label>Сценарий<select value={scenario} disabled={busy} onChange={event => setScenario(event.target.value)}>{demoScenarios.map(([value, label]) => <option value={value} key={value}>{label}</option>)}</select></label>
    {error && <Alert>{error}</Alert>}
    <button className="primary" disabled={busy} onClick={async () => {
      setBusy(true); setError('');
      try { onCreated(await api.post<Shipment>(`/demo/${scenario}`)); }
      catch (error) { setError(errorText(error)); }
      finally { setBusy(false); }
    }}>{busy ? 'Создаём на сервере…' : 'Создать демо-поставку'}</button>
  </section>;
}
