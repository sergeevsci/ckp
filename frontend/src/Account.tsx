import { useState, type FormEvent } from 'react';
import { Api, errorText, setupPassword } from './api';
import { Alert, dateTime } from './components';
import { passwordError, passwordHint } from './password';
import type { User } from './types';

function NewPassword({ password, confirmation, onPassword, onConfirmation, busy }: {
  password: string; confirmation: string; onPassword: (value: string) => void; onConfirmation: (value: string) => void; busy: boolean;
}) {
  return <>
    <label>Новый пароль<input type="password" autoComplete="new-password" required disabled={busy} value={password} onChange={event => onPassword(event.target.value)} /></label>
    <label>Повторите новый пароль<input type="password" autoComplete="new-password" required disabled={busy} value={confirmation} onChange={event => onConfirmation(event.target.value)} /></label>
    <p className="hint">{passwordHint}</p>
  </>;
}

export function PasswordSetupForm({ onDone, onCancel }: { onDone: () => void; onCancel: () => void }) {
  const [token, setToken] = useState('');
  const [password, setPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  function clear() { setToken(''); setPassword(''); setConfirmation(''); }
  async function submit(event: FormEvent) {
    event.preventDefault();
    const validation = passwordError(password, confirmation);
    if (validation) { setError(validation); return; }
    setBusy(true); setError('');
    try {
      await setupPassword(token, password);
      clear(); onDone();
    } catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }
  return <form className="login-form" onSubmit={submit}>
    <p className="eyebrow">УЧЁТНАЯ ЗАПИСЬ</p><h2>Установить пароль</h2>
    <p className="muted">Введите одноразовый токен, полученный от администратора. Он действует 30 минут. До установки пароля новая учётная запись недоступна для входа.</p>
    <label>Токен установки<input type="password" autoComplete="off" spellCheck={false} required disabled={busy} value={token} onChange={event => setToken(event.target.value)} /></label>
    <NewPassword password={password} confirmation={confirmation} onPassword={setPassword} onConfirmation={setConfirmation} busy={busy} />
    {error && <Alert>{error}</Alert>}
    <button className="primary wide" disabled={busy}>{busy ? 'Сохраняем…' : 'Установить пароль'}</button>
    <button type="button" className="quiet" disabled={busy} onClick={() => { clear(); onCancel(); }}>Назад ко входу</button>
  </form>;
}

export function Profile({ api, user, onPasswordChanged }: { api: Api; user: User; onPasswordChanged: () => void }) {
  const [current, setCurrent] = useState('');
  const [password, setPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  async function submit(event: FormEvent) {
    event.preventDefault();
    const validation = passwordError(password, confirmation);
    if (validation) { setError(validation); return; }
    setBusy(true); setError('');
    try {
      await api.post('/me/change-password', { currentPassword: current, newPassword: password });
      setCurrent(''); setPassword(''); setConfirmation('');
      api.clear();
      onPasswordChanged();
    } catch (error) { setError(errorText(error)); }
    finally { setBusy(false); }
  }
  return <div className="stack">
    <section className="card"><h2>Мой профиль</h2>
      <dl className="detail-grid">
        <div><dt>Логин</dt><dd>{user.username}</dd></div>
        <div><dt>Имя</dt><dd>{user.displayName || '—'}</dd></div>
        <div><dt>Организация</dt><dd>{user.organizationName || user.organizationId}</dd></div>
        <div><dt>Роль</dt><dd>{user.role}</dd></div>
        <div><dt>Пароль изменён</dt><dd>{user.passwordChangedAt ? dateTime(user.passwordChangedAt) : '—'}</dd></div>
      </dl>
    </section>
    <form className="card narrow" onSubmit={submit}><h2>Изменить пароль</h2>
      <label>Текущий пароль<input type="password" autoComplete="current-password" required disabled={busy} value={current} onChange={event => setCurrent(event.target.value)} /></label>
      <NewPassword password={password} confirmation={confirmation} onPassword={setPassword} onConfirmation={setConfirmation} busy={busy} />
      <p className="hint">После изменения пароля сеанс завершится. Войдите заново с новым паролем.</p>
      {error && <Alert>{error}</Alert>}
      <button className="primary" disabled={busy}>{busy ? 'Меняем пароль…' : 'Изменить пароль и выйти'}</button>
    </form>
  </div>;
}
