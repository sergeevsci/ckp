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

Требуются Java 21, Maven 3.9+, PostgreSQL 17, Node.js 22. Создать отдельную БД и роль PostgreSQL. Перед запуском backend задать:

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
6. `MULTI_BATCH` содержит 25 единиц от 12.10.2026 и 40 от 15.10.2026. Это проверка отдельных партий, не имитация существующего в ГИС МТ КИТУ.
7. После цифровой проверки создать физическую выборку. Для GOOD последовательно ввести `DEMO-BOX-MILK`, `4601234567893`, `010460123456789321DEMO0001`. Повторить для второго экземпляра с `DEMO0002`. Результат относится только к отсканированной выборке.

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
