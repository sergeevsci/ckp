import { useEffect, useState, type FormEvent } from 'react';
import { Api, errorText, segment } from './api';
import { Alert, Badge, dateTime, Loading } from './components';
import type { PasswordSetup, Role, UserPage, UserView } from './types';

const roles: Role[] = ['ADMIN', 'OPERATOR', 'VIEWER'];
const sorts = { username: 'Логин', displayName: 'Имя', role: 'Роль', enabled: 'Доступ', createdAt: 'Дата создания' } as const;
type Sort = keyof typeof sorts;

export function Employees({ api, currentUserId, onProfile, onAccessChanged }: {
  api: Api; currentUserId: string; onProfile: () => void; onAccessChanged: () => void;
}) {
  const [result, setResult] = useState<UserPage | null>(null);
  const [page, setPage] = useState(0);
  const [sort, setSort] = useState<Sort>('username');
  const [direction, setDirection] = useState<'asc' | 'desc'>('asc');
  const [revision, setRevision] = useState(0);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [creating, setCreating] = useState(false);
  const [selected, setSelected] = useState<UserView | null>(null);
  const [setup, setSetup] = useState<PasswordSetup | null>(null);
  useEffect(() => {
    let active = true; setResult(null); setError('');
    api.get<UserPage>(`/users?page=${page}&size=20&sort=${sort}&direction=${direction}`)
      .then(value => {
        if (!active) return;
        if (page > 0 && !value.items.length) { setPage(Math.max(0, Math.ceil(value.total / 20) - 1)); return; }
        setResult(value);
      }).catch(error => { if (active) setError(errorText(error)); });
    return () => { active = false; };
  }, [api, page, sort, direction, revision]);

  async function open(id: string) {
    setBusy(true); setError(''); setSelected(null); setCreating(false);
    try { setSelected(await api.get<UserView>(`/users/${segment(id)}`)); }
    catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }
  function changed(user: UserView) {
    if (user.id === currentUserId && (!user.enabled || user.role !== 'ADMIN')) {
      api.clear(); onAccessChanged(); return;
    }
    setSelected(user); setRevision(value => value + 1);
  }
  return <div className="stack">
    {setup ? <section className="card narrow" role="region" aria-label="Одноразовый токен установки пароля">
      <h2>Передайте токен сотруднику</h2>
      <p>Показан только сейчас. После закрытия восстановить его нельзя. Токен действует 30 минут, до указанного срока.</p>
      <dl><dt>Логин</dt><dd>{setup.user.username}</dd><dt>Токен установки</dt><dd className="mono break">{setup.setupToken}</dd><dt>Действует до</dt><dd>{dateTime(setup.expiresAt)}</dd></dl>
      <p className="hint">Сотрудник выбирает «Установить пароль по токену» на экране входа, затем входит с новым паролем.</p>
      <button className="primary" onClick={() => setSetup(null)}>Закрыть и очистить токен</button>
    </section> : <>
      <section className="card">
        <div className="section-heading"><h2>Сотрудники организации</h2><div className="actions">
          <button disabled={busy} onClick={() => { setCreating(false); setSelected(null); setRevision(value => value + 1); }}>Обновить</button>
          <button className="primary" disabled={busy} onClick={() => { setSelected(null); setCreating(true); }}>+ Добавить сотрудника</button>
        </div></div>
        <div className="form-grid">
          <label>Сортировать по<select value={sort} disabled={busy} onChange={event => { setSort(event.target.value as Sort); setPage(0); }}>{Object.entries(sorts).map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select></label>
          <label>Порядок<select value={direction} disabled={busy} onChange={event => { setDirection(event.target.value as 'asc' | 'desc'); setPage(0); }}><option value="asc">По возрастанию</option><option value="desc">По убыванию</option></select></label>
        </div>
        {error && <Alert>{error}</Alert>}
        {!result && !error && <Loading />}
        {result && <><div className="table-scroll"><table><thead><tr><th>Логин / имя</th><th>Роль</th><th>Доступ</th><th>Пароль</th><th>Создан</th></tr></thead><tbody>
          {result.items.map(user => <tr key={user.id}><td><button className="link" disabled={busy} onClick={() => open(user.id)}>{user.username}</button><small>{user.displayName}</small></td><td>{user.role}</td><td><Badge>{user.enabled ? 'Включён' : 'Отключён'}</Badge></td><td>{user.passwordConfigured ? 'Установлен' : 'Ожидает установки'}</td><td>{dateTime(user.createdAt)}</td></tr>)}
        </tbody></table></div>
          {!result.items.length && <p className="empty">Сотрудников пока нет.</p>}
          <div className="pagination"><span>Страница {result.page + 1} · Всего {result.total}</span><button disabled={busy || page === 0} onClick={() => { setSelected(null); setPage(value => value - 1); }}>← Назад</button><button disabled={busy || (result.page + 1) * result.size >= result.total} onClick={() => { setSelected(null); setPage(value => value + 1); }}>Далее →</button></div>
        </>}
      </section>
      {creating && <CreateEmployee api={api} onCancel={() => setCreating(false)} onCreated={value => { setCreating(false); setSetup(value); setRevision(revision => revision + 1); }} />}
      {selected && <EditEmployee key={`${selected.id}:${selected.updatedAt}`} api={api} user={selected} self={selected.id === currentUserId} onProfile={onProfile} onClose={() => setSelected(null)} onChanged={changed} onReset={value => { setSelected(null); setSetup(value); setRevision(revision => revision + 1); }} />}
    </>}
  </div>;
}

function RoleSelect({ value, onChange, busy }: { value: Role; onChange: (role: Role) => void; busy: boolean }) {
  return <label>Роль<select value={value} disabled={busy} onChange={event => onChange(event.target.value as Role)}>{roles.map(role => <option key={role}>{role}</option>)}</select></label>;
}

function CreateEmployee({ api, onCancel, onCreated }: { api: Api; onCancel: () => void; onCreated: (value: PasswordSetup) => void }) {
  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [role, setRole] = useState<Role>('VIEWER');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (username.includes(':')) { setError('Логин HTTP Basic не может содержать двоеточие.'); return; }
    setBusy(true); setError('');
    try { onCreated(await api.post<PasswordSetup>('/users', { username, displayName, role })); }
    catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }
  return <form className="card narrow" onSubmit={submit}><h2>Новый сотрудник</h2>
    <label>Логин<input required autoComplete="off" disabled={busy} value={username} onChange={event => setUsername(event.target.value)} /></label>
    <label>Имя<input required disabled={busy} value={displayName} onChange={event => setDisplayName(event.target.value)} /></label>
    <RoleSelect value={role} onChange={setRole} busy={busy} />
    <p className="hint">Пароль задаёт сам сотрудник по одноразовому токену. До этого вход недоступен.</p>
    {error && <Alert>{error}</Alert>}
    <div className="actions"><button className="primary" disabled={busy}>Создать и получить токен</button><button type="button" disabled={busy} onClick={onCancel}>Отмена</button></div>
  </form>;
}

function EditEmployee({ api, user, self, onProfile, onClose, onChanged, onReset }: {
  api: Api; user: UserView; self: boolean; onProfile: () => void; onClose: () => void; onChanged: (user: UserView) => void; onReset: (value: PasswordSetup) => void;
}) {
  const [displayName, setDisplayName] = useState(user.displayName);
  const [role, setRole] = useState(user.role);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const path = `/users/${segment(user.id)}`;
  async function perform(action: () => Promise<void>, confirmation?: string) {
    if (confirmation && !window.confirm(confirmation)) return;
    setBusy(true); setError('');
    try { await action(); }
    catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }
  return <section className="card narrow"><div className="section-heading"><h2>{user.username}</h2><button disabled={busy} onClick={onClose}>Закрыть</button></div>
    <p className="hint">Обновлён: {dateTime(user.updatedAt)} · Пароль изменён: {user.passwordChangedAt ? dateTime(user.passwordChangedAt) : '—'}</p>
    <form onSubmit={event => { event.preventDefault(); void perform(async () => onChanged(await api.patch<UserView>(path, { displayName }))); }}>
      <label>Имя<input required disabled={busy} value={displayName} onChange={event => setDisplayName(event.target.value)} /></label>
      <button disabled={busy || displayName === user.displayName}>Сохранить имя</button>
    </form>
    <RoleSelect value={role} onChange={setRole} busy={busy} />
    <button disabled={busy || role === user.role} onClick={() => perform(async () => onChanged(await api.patch<UserView>(`${path}/role`, { role })), `Изменить роль ${user.username}: ${user.role} → ${role}? Права доступа изменятся сразу на сервере.`)}>Изменить роль</button>
    <div className="actions">
      <button disabled={busy} onClick={() => perform(async () => onChanged(await api.post<UserView>(`${path}/${user.enabled ? 'disable' : 'enable'}`)), `${user.enabled ? 'Отключить' : 'Включить'} доступ сотрудника ${user.username}?`)}>{user.enabled ? 'Отключить доступ' : 'Включить доступ'}</button>
      {!self && <button disabled={busy} onClick={() => perform(async () => onReset(await api.post<PasswordSetup>(`${path}/reset-password`)), `Сбросить пароль ${user.username}? Текущий пароль и прежний токен перестанут действовать. Для входа потребуется установить новый пароль по новому токену.`)}>Сбросить пароль</button>}
    </div>
    {self && <p className="hint">Собственный пароль изменяется в профиле. Отключение себя или снижение своей роли завершит сеанс. <button className="link" disabled={busy} onClick={onProfile}>Перейти в профиль</button></p>}
    {error && <Alert>{error}</Alert>}
  </section>;
}
