\# Security Release Checklist



Перед production release:



\- \[ ] Authentication проверена

\- \[ ] Authorization проверена

\- \[ ] Tenant isolation проверена

\- \[ ] Нет известных IDOR

\- \[ ] Input validation настроена

\- \[ ] Secrets отсутствуют в Git

\- \[ ] Logs не содержат чувствительные данные

\- \[ ] Dependencies просканированы

\- \[ ] Security tests проходят

\- \[ ] File upload защищён, если используется

\- \[ ] CORS проверен

\- \[ ] Rate limits определены для чувствительных endpoint

\- \[ ] Admin endpoint защищены

\- \[ ] Audit logging настроен

\- \[ ] Backup / restore проверены

\- \[ ] Threat model актуализирован

\- \[ ] Compliance checklist актуализирован

