\# Security Baseline



Минимальные требования безопасности проекта ЦКП.



\## Access control



\- Все закрытые API требуют authentication.

\- Authorization проверяется на backend.

\- Нельзя доверять tenant ID, user ID или role, пришедшим от клиента.

\- Каждый запрос к tenant-данным должен учитывать tenant владельца.



\## Secrets



\- Секреты не хранятся в Git.

\- Используются environment variables или secret storage.

\- Секреты не выводятся в logs.



\## Input validation



\- Все внешние данные считаются недоверенными.

\- Входные DTO валидируются.

\- SQL строится через безопасные механизмы ORM / parameterized queries.

\- Имена файлов и пути нельзя использовать без нормализации и проверки.



\## Logging



Нельзя логировать:

\- пароли;

\- access tokens;

\- private keys;

\- полные секреты;

\- чувствительные персональные данные без необходимости.



Security-relevant actions должны быть пригодны для аудита.



\## Dependencies



\- Не добавлять зависимости без необходимости.

\- Регулярно проверять зависимости на известные уязвимости.



\## Files



При загрузке файлов проверять:

\- размер;

\- тип;

\- расширение;

\- имя;

\- место хранения;

\- права доступа.



\## Network



\- Production только через HTTPS.

\- Внешние URL и redirect контролируются.

\- Защищаться от SSRF при серверных HTTP-запросах.



\## Database



\- Principle of least privilege.

\- Production credentials не используются локально.

\- Destructive operations требуют явного контроля.

