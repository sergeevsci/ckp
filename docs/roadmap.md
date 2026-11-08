# Дорожная карта MVP

Дата: 08.11.2026. Фактические команды и результаты проверки — в [verification.md](verification.md).

## Приоритеты и состояние

- **P0 реализован:** каталог, поставки/партии/коды, PostgreSQL/Flyway, локальные правила, MOCK ЧЗ, сохранённые отчёты и React. P0 прошёл сквозные PostgreSQL-проверки до расширения агрегации.
- **P1 реализован локально:** HID, CSV/JSON, импорт ВСД, Mercury MOCK, контрактный клиент True API. LIVE ещё не подключён.
- **P2 частично:** после работающего P0 добавлена локальная агрегация PackageUnit/Content. УПД, внешняя сверка состава и validator остаются backlog.
- **Реальные интеграции:** заблокированы доступами УОТ, УКЭП/полномочиями и разрешённым подключением ВетИС. MOCK не закрывает эти этапы.

Это явное расширение исходной [предметной дорожной карты](<architecture/Предметная область.txt>) по запросу пользователя. OCR, оценка этикеток и всеобщая проверка сертификатов в MVP не включены.

## 14 приёмочных сценариев

Нумерация соответствует запросу пользователя. `HOLD` имеет приоритет над `INCOMPLETE`. Любой `PASS` здесь относится к учебному сценарию; `realReadiness` остаётся `INCOMPLETE`. `UNKNOWN` — исход адаптера, который в отчёте превращается в `INCOMPLETE`.

| № | Сценарий | Ожидаемый результат | Автотест |
|---|---|---|---|
| 1 | `GOOD` | `PASS / MOCK`, реальная готовность `INCOMPLETE` | VerificationEngineTest, CoreFlowIT |
| 2 | `BAD_STATUS`: КМ EMITTED | `HOLD`, CHZ_STATUS | VerificationEngineTest, CoreFlowIT |
| 3 | `GTIN_MISMATCH` | `HOLD`, CHZ_GTIN | VerificationEngineTest |
| 4 | `DUPLICATE` | `HOLD`, DUPLICATE/QUANTITY | VerificationEngineTest, Gs1Test |
| 5 | `BARCODE_MISMATCH` | `HOLD`, BARCODE_GROUP | VerificationEngineTest |
| 6 | `BAD_DATES` | `HOLD`, BATCH_DATES | VerificationEngineTest |
| 7 | `BAD_QUANTITY` | `HOLD`, QUANTITY | VerificationEngineTest |
| 8 | `MISSING_VSD` | `HOLD`, отсутствует обязательный ВСД | VeterinaryRulesTest, CoreFlowIT |
| 9 | `VSD_BATCH_MISMATCH` | `HOLD`, партия ВСД не совпадает | VeterinaryRulesTest, CoreFlowIT |
| 10 | `INVALID_AGGREGATION`: повтор КИ в КИТУ | `HOLD`, AGGREGATION_DUPLICATE_CODE | AggregationRulesTest, AggregationIT, CoreFlowIT |
| 11 | GOOD, GROUP → UNIT → MARKING для двух экземпляров | Выборка `PASS`, scope SAMPLE_ONLY | ScanRulesTest, CoreFlowIT |
| 12 | Неверный короб/КМ или порядок сканирования | Выборка `HOLD`, причина в журнале; цифровой результат отдельный | ScanRulesTest, CoreFlowIT |
| 13 | `UNAVAILABLE` | `INCOMPLETE`, без скрытого fallback | VerificationEngineTest, TrueApiChzGatewayTest |
| 14 | `MULTI_BATCH`: 25 от 12.10 + 40 от 15.10; первые 25 в локальном КИТУ | `PASS / MOCK`, обе даты сохранены, внешний состав не подтверждён | VerificationEngineTest, AggregationRulesTest, CoreFlowIT |

Сценарии 1–10, 13–14 создаются кнопками UI или `POST /api/v1/demo/{scenario}`. 11–12 выполняются через HID-раздел после цифровой проверки. Дополнительные тесты покрывают циклы, чужой tenant, неизвестные коды, неполные ответы API, лимиты и несовместимые единицы ВСД.

## Следующая итерация

1. Получить реальные обезличенные товарные справочники, форматы производителя, УПД и примеры ВСД; согласовать профиль обязательных проверок.
2. Добавить версионированное исправление данных, управление пользователями/организациями и производственную аутентификацию.
3. Подключить тестовый True API через разрешённый tenant-контекст и УКЭП; проверить свежесть, владельца/полномочия и криптографическую часть.
4. Реализовать импорт УПД и сверку КИ/агрегатов, затем внешнюю проверку validator с получением конечного результата.
5. Зафиксировать полный WSDL/XSD ВетИС, получить pilot-доступ, реализовать чтение ВСД и правила пересчёта единиц по согласованному справочнику.
6. До интенсивного использования добавить идемпотентность доставки сканов, лимиты истории и восстановление прерванных проверок.

Обоснования и источники: [решения](architecture/decisions.md), [интеграции](architecture/integrations.md). Положительная реальная готовность допускается только после выполнения полного утверждённого профиля авторитетных проверок.
