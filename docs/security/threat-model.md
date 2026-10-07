\# Threat Model



Документ обновляется по мере появления функциональности.



\## Assets



\- аккаунты пользователей;

\- данные поставщиков;

\- данные товарных партий;

\- коды маркировки;

\- GTIN;

\- УПД;

\- документы;

\- credentials внешних интеграций;

\- audit logs.



\## Trust boundaries



\- пользователь → backend;

\- backend → database;

\- backend → внешние API;

\- backend → file storage;

\- один tenant → другой tenant.



\## Primary threats



\### Broken access control



Пользователь получает доступ к объектам другого tenant.



\### Credential compromise



Утечка паролей, токенов или API keys.



\### Injection



SQL, command, template и другие injection-атаки.



\### Malicious files



Опасные или специально сформированные загружаемые документы.



\### SSRF



Внешние данные заставляют backend обращаться к запрещённым адресам.



\### Data leakage



Чувствительные данные попадают в API responses, logs, exports или ошибки.



\### Dependency compromise



Уязвимые или вредоносные сторонние зависимости.



\## Review rule



Каждая существенная новая фича должна либо:

\- обновлять этот threat model;

\- либо явно не создавать новых trust boundaries или значимых угроз.

