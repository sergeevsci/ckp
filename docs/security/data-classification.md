\# Data Classification



\## Public



Данные, которые можно раскрывать публично.



\## Internal



Внутренняя техническая информация проекта.



\## Confidential



Примеры:

\- данные клиентов;

\- товарные партии;

\- УПД;

\- внутренние отчёты;

\- коммерческая информация.



\## Restricted



Примеры:

\- passwords;

\- access tokens;

\- API keys;

\- private keys;

\- credentials;

\- особо чувствительные персональные данные.



\## Rules



\- Restricted data никогда не хранится в Git.

\- Confidential и Restricted data не должны попадать в logs без необходимости.

\- Доступ должен выдаваться по принципу least privilege.

