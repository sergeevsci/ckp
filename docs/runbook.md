# Локальный запуск ЦКП

## Docker Compose

Требуются Docker Engine с Compose. Из корня репозитория:

1. Скопировать `.env.example` в `.env`.
2. Задать собственные `DATABASE_PASSWORD` и `CKP_ADMIN_PASSWORD` (не менее 12 символов).
3. Выполнить `docker compose up --build`.
4. Открыть `http://localhost:8081`, войти с `CKP_ADMIN_USER` / `CKP_ADMIN_PASSWORD`.

PostgreSQL сохраняется в именованном volume. `docker compose down` останавливает приложение без удаления данных. Порты опубликованы только на loopback. Для другого адреса нужно явно настроить Origin и HTTPS; данный контур не предназначен для публичного размещения.

Проверка состояния backend: `http://localhost:8080/api/health`. OpenAPI JSON: `http://localhost:8080/v3/api-docs`, Swagger UI: `/swagger-ui.html` (требуют HTTP Basic). Для изменяющих запросов нужен заголовок `X-CKP-Request: true`, в том числе в Swagger/curl. UI добавляет его автоматически.

## Без Docker

Требуются Java 21, Maven 3.9+, PostgreSQL 17, Node.js 22.18+ (или 24). Создать отдельную БД и роль PostgreSQL. Перед запуском backend задать:

```text
DATABASE_URL=jdbc:postgresql://localhost:5432/ckp
DATABASE_USER=ckp
DATABASE_PASSWORD=<пароль роли>
CKP_ADMIN_USER=admin
CKP_ADMIN_PASSWORD=<собственный пароль от 12 символов>
CKP_CHZ_MODE=MOCK
```

Backend: `mvn -f backend/pom.xml spring-boot:run`.

Frontend в другом терминале: перейти в `frontend`, выполнить `npm ci`, затем `npm run dev`. Открыть `http://localhost:5173`. Vite проксирует `/api` на backend. `.env` для Compose не загружается автоматически в оболочку или Spring: переменные для этого режима задаются отдельно.

Flyway применяет миграции при запуске. Hibernate только проверяет схему (`validate`), не создаёт её. Учётная запись создаётся только в пустой таблице пользователей. Изменение bootstrap-пароля не меняет пароль уже существующего пользователя.

## Демонстрация

1. На панели выбрать **корректный учебный сценарий** (`GOOD`). Сервер создаст эталонные товары и поставку с двумя КИ.
2. Открыть поставку и запустить проверку. Ожидается `PASS` учебного сценария, `mode=MOCK`, **`realReadiness=INCOMPLETE`**.
3. Выбрать `BAD_STATUS`, повторить: ожидается `HOLD` с адресным правилом `CHZ_STATUS`.
4. `UNAVAILABLE` даёт `INCOMPLETE`, а не успех.
5. Скачать сохранённый отчёт JSON/CSV; повторно открыть после перезапуска backend.
6. `MULTI_BATCH` содержит 25 единиц от 12.10.2026 в локальной упаковке `DEMO-KITU-25` и 40 отдельных единиц от 15.10.2026. Даты остаются у своих партий. Это не утверждение о существующем в ГИС МТ КИТУ. `INVALID_AGGREGATION` добавляет повтор вложения и даёт `HOLD`.
7. После цифровой проверки создать физическую выборку. Для GOOD последовательно ввести `DEMO-BOX-MILK`, `4601234567893`, `010460123456789321DEMO0001`. Повторить для второго экземпляра с `DEMO0002`. Результат относится только к отсканированной выборке.

После физической выборки снова запустить проверку, чтобы новый неизменяемый отчёт включил журнал выборки. `digitalStatus` и `sampleStatus` показываются раздельно; `status` объединяет обнаруженные проблемы.

CSV-форматы и ограничения — в [frontend/README.md](../frontend/README.md). Backend принимает структурированный JSON, frontend строго разбирает CSV и отправляет такой же DTO; сырой HID payload сохраняется до нормализации. Лимит HTTP body — 5 MiB, до 500 позиций и 10000 КМ в поставке. Агрегация — до 1000 упаковок/10000 вложений, create-only. [УПД](upd.md) импортируется через вкладку УПД: JSON ЦКП либо XML 5.03 до 3 MiB в Base64 JSON-конверте. ZIP/активное содержимое не импортируются. Без УПД новый запуск даёт INCOMPLETE; встроенные демосценарии создают синтетический УПД автоматически.

Импорт JSON выполняется в UI и через `/api/v1/catalog/import`, `/api/v1/shipments/import`. Эталонный справочник загружается отдельно. Неизвестный SKU сохраняется для анализа и даёт `INCOMPLETE`. Справочник create-only: повтор SKU/штрихкода даёт 409. Неверные бизнес-данные сохраняются и выявляются проверкой; структурно невалидный JSON отклоняется.

## Проверки

```text
mvn -f backend/pom.xml test
mvn -f backend/pom.xml verify
cd frontend
npm ci
npm run build
npm test
```

`verify` запускает `*IT` на PostgreSQL через Testcontainers и требует Docker. Альтернатива: отдельная **тестовая** БД и переменные `CKP_TEST_DATABASE_URL`, `CKP_TEST_DATABASE_USER`, `CKP_TEST_DATABASE_PASSWORD`; тесты пишут синтетические данные, использовать клиентскую БД нельзя. Unit-тесты не обращаются к государственным системам; контрактные тесты поднимают локальный HTTP stub.

## LIVE

`CKP_CHZ_MODE=LIVE` сам по себе не предоставляет доступ. Нужны разрешённый HTTPS `CKP_CHZ_BASE_URL` (`.../api/v3/true-api/`), серверный `TenantCredentialResolver`, реализация `ChzSigner` или tenant-aware `TokenProvider`, права УОТ и товарных групп, при необходимости МЧД. Без них сведения недоступны и результат `INCOMPLETE`. Секреты и ключи не принимаются через импорт, private key не хранится в БД. Реальный доступ в этой итерации не проверялся.

## Профили производителя

По умолчанию настроена только группа `milk`: даты обязательны, допустимый статус `INTRODUCED`. Неизвестная группа/статус — `INCOMPLETE`. Конфигурация `ckp.rules.groups` и `ckp.rules.organizations.<organization-uuid>.<group>` задаётся администратором через внешнюю Spring-конфигурацию или `SPRING_APPLICATION_JSON`, не из клиентского запроса. Поля профиля: `datesRequired`, `allowedStatuses`, `blockedStatuses`. Изменяя правила, нужно менять `ckp.rules.version`; эффективный профиль сохраняется в snapshot. Это техническая конфигурация, а не юридическое определение допустимости отгрузки.
