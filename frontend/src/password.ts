export const passwordHint = 'Минимум 12 символов Unicode, максимум 72 байта UTF-8. Пробелы учитываются; пароль не нормализуется.';

export function passwordError(password: string, confirmation: string): string {
  if ([...password].length < 12) return 'Пароль должен содержать минимум 12 символов Unicode.';
  if (new TextEncoder().encode(password).length > 72) return 'Пароль превышает 72 байта UTF-8.';
  if (password !== confirmation) return 'Пароли не совпадают.';
  return '';
}
