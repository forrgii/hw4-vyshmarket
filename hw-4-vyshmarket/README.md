# ВышМаркет

ДЗ №4 по КПО: асинхронная оплата заказов с гарантией однократного списания за заказ. Java 21, Spring Boot, PostgreSQL и RabbitMQ. API Gateway маршрутизирует запросы, Orders владеет заказами, Payments — счетами и результатами оплаты.

## Запуск

Нужны Docker с Linux containers и Docker Compose v2.

```bash
docker compose up
```

При первом запуске образы собираются из исходников. После изменения кода: `docker compose up --build`. В фоне с ожиданием готовности: `docker compose up --build -d --wait`.

- API Gateway: **http://localhost:8080**.
- OpenAPI 3: **http://localhost:8080/openapi.json**.
- Проверка процесса: `GET /actuator/health/liveness`.
- RabbitMQ Management: **http://localhost:15672**, локальные учётные данные `market` / `market-local`.

Сценарии демонстрируются через Postman и API. Gateway передаёт запросы и ответы между клиентом и бизнес-сервисами.

Параметры портов и локальных учётных данных приведены в `.env.example`. При необходимости скопируйте его в `.env` и измените значения. Внешние порты привязаны к localhost; бизнес-сервисы, PostgreSQL и AMQP по умолчанию доступны внутри Compose-сети. Логи: `docker compose logs -f orders payments`. Остановка с сохранением данных: `docker compose down`. Опция `-v` удаляет данные выбранного проекта.

Фактически проверены локальная Java/Maven-сборка macOS arm64 и все сервисы в Docker Linux arm64. Docker images закреплены multiarch digest для amd64/arm64. Исходники и Wrapper переносимы на Linux и Windows; native Windows и Linux amd64 отдельно не запускались.

## Быстрая демонстрация

Импортируйте [коллекцию Postman](docs/api/VyshMarket.postman_collection.json). В ней есть создание счёта, пополнение, успешная оплата, нехватка денег, отсутствие счёта, список и статус заказов. OpenAPI можно импортировать в Postman или Swagger Editor.

В каждом бизнес-запросе укажите `X-User-Id: UUID`. Это принятый в проекте способ передать `user_id` из инфраструктуры по условию ТЗ; при проверке ID задаётся вручную или генерируется коллекцией. Авторизация и проверка личности пользователя в эту задачу не входят. Инфраструктурный health endpoint не требует user_id.

Пример ID: `11111111-1111-4111-8111-111111111111`.

```bash
curl -X POST http://localhost:8080/accounts -H "X-User-Id: 11111111-1111-4111-8111-111111111111"
curl -X POST http://localhost:8080/accounts/topups -H "X-User-Id: 11111111-1111-4111-8111-111111111111" -H "Content-Type: application/json" -d '{"amount":100.00}'
curl -X POST http://localhost:8080/orders -H "X-User-Id: 11111111-1111-4111-8111-111111111111" -H "Content-Type: application/json" -d '{"amount":30.00,"description":"HSE hoodie"}'
curl http://localhost:8080/orders -H "X-User-Id: 11111111-1111-4111-8111-111111111111"
curl http://localhost:8080/accounts/balance -H "X-User-Id: 11111111-1111-4111-8111-111111111111"
```

В Windows PowerShell используйте `curl.exe`; JSON-запросы удобнее отправлять из Postman. После `POST /orders` ответ **202 NEW** означает, что заказ и задача на оплату сохранены. Статус оплаты проверяйте повторным `GET /orders/{id}`. После завершения примера заказ — `FINISHED`, баланс — `70.00 RUB`.

Сценарии создания счёта, пополнения и чтения синхронные. Асинхронен только процесс оплаты после создания заказа.

## HTTP API

| Метод и путь | Владелец | Результат |
|---|---|---|
| `POST /accounts` | Payments | `201 AccountView`, начальный баланс 0; один счёт на user_id |
| `POST /accounts/topups` | Payments | `{ "amount": 100.00 }` → `200 AccountView` |
| `GET /accounts/balance` | Payments | текущий `AccountView` |
| `POST /orders` | Orders | `{ "amount": 30.00, "description": "HSE hoodie" }` → `202 OrderView`, `Location` |
| `GET /orders` | Orders | список заказов текущего user_id |
| `GET /orders/{id}` | Orders | статус и данные заказа текущего user_id |

Чужой заказ и неизвестный заказ дают 404. Ошибки имеют JSON `code`, `message`, `timestamp`: неверный ввод — 400, отсутствующий счёт — 404, повторное создание счёта или превышение максимального баланса — 409. При недоступной БД сервис возвращает 503. Gateway сохраняет бизнес-статусы и тела ответа; при недоступном HTTP-сервисе формирует 503/504, при некорректном ответе — 502.

`OrderView` содержит `id`, `userId`, `amount`, `description`, `status`, `paymentReason`, даты создания и изменения. Статусы соответствуют схеме задания:

| Статус | Значение | paymentReason |
|---|---|---|
| `NEW` | задача на оплату сохранена, окончательного результата ещё нет | `null` |
| `FINISHED` | оплата выполнена | `PAID` |
| `CANCELLED` | оплата отклонена | `ACCOUNT_NOT_FOUND` или `INSUFFICIENT_FUNDS` |

Отклонённая оплата окончательна для данного order_id. После создания/пополнения счёта нужно создать новый заказ; повтор старого события сохраняет прежний отказ.

## Деньги и конкуренция

В PostgreSQL суммы хранятся как `BIGINT` в копейках. HTTP API принимает и возвращает рубли через `BigDecimal`. Например, `80.05 RUB` — `8005` копеек. `double` и округление входной суммы не используются; дробь копейки, отрицательная или нулевая сумма отвергается.

Демонстрационная верхняя граница суммы и баланса — `999999999.99 RUB`. Она проверяется моделью и ограничением БД. Нулевой баланс допустим; сумма пополнения и заказа строго положительна. Описание заказа — 1–240 символов без управляющих символов.

Пополнение выполняется одной SQL-командой вида:

```sql
UPDATE accounts
SET balance_minor = balance_minor + :amount
WHERE user_id = :user_id AND balance_minor + :amount <= :max_balance;
```

Списание:

```sql
UPDATE accounts
SET balance_minor = balance_minor - :amount
WHERE user_id = :user_id AND balance_minor >= :amount;
```

PostgreSQL атомарно изменяет строку и сериализует конкурирующие операции над тем же счётом. Нет чтения баланса в Java с последующей записью устаревшего значения. CHECK не разрешает отрицательный баланс или превышение границы. Неуспешный условный debit не изменяет счёт.

Пополнение — обычная синхронная бизнес-операция: два отдельных HTTP-запроса пополнения являются двумя начислениями. Гарантия однократности относится к оплате одного заказа, как требует ТЗ; Gateway не делает автоматические повторы POST.

## Архитектура

```mermaid
flowchart LR
    C[Клиент / Postman] --> G[API Gateway]
    G --> O[Orders Service]
    G --> P[Payments Service]
    O --> OD[(Orders PostgreSQL)]
    P --> PD[(Payments PostgreSQL)]
    O -->|payment.requested| R[RabbitMQ]
    R -->|durable inbox| P
    P -->|payment.completed| R
    R -->|результат оплаты| O
```

В Docker шесть процессов: Gateway, Orders, Payments, два PostgreSQL и RabbitMQ. У сервисов нет общей БД. Заказ хранится только в Orders; счёт, inbox и запись платежа — только в Payments. Между бизнес-сервисами нет синхронного HTTP-вызова для оплаты.

```text
contracts/          HTTP/event records, статусы и проверка денежных сумм
messaging/          durable topology, подтверждённая отправка и общий механизм Outbox
orders-service/    REST, создание заказа, репозиторий и обработка результата
payments-service/ REST, счета, Inbox, worker и платежи
gateway/           HTTP routing без бизнес-состояния
docker/            Java liveness probe для JRE-образов
docs/api/          Postman-коллекция
scripts/           воспроизводимая HTTP/Compose-проверка
```

Общие Java-модули не создают общий storage: `messaging` работает с локальным DataSource того сервиса, в который импортирован. `contracts` не зависит от Spring или JDBC. Spring DI связывает зависимости через конструкторы; у классов разделены HTTP, SQL, приём сообщения, обработка inbox и публикация outbox. Интерфейсы и слои добавлены только там, где есть отдельная ответственность.

## Сценарий заказа и оплаты

```mermaid
sequenceDiagram
    participant C as Клиент
    participant G as Gateway
    participant O as Orders
    participant Q as RabbitMQ
    participant P as Payments
    C->>G: POST /orders + X-User-Id
    G->>O: тот же HTTP-запрос
    O->>O: TX: order NEW + outbox payment.requested
    O-->>G: 202 NEW
    G-->>C: 202 NEW
    O->>Q: persistent event, publisher confirm
    Q->>P: payment.requested (возможны повторы)
    P->>P: TX: сохранить Inbox
    P-->>Q: ACK после commit Inbox
    P->>P: Worker TX: order_id reservation + debit/отказ + payment + outbox + processed
    P->>Q: payment.completed, publisher confirm
    Q->>O: результат оплаты
    O->>O: TX: NEW → FINISHED/CANCELLED
    O-->>Q: ACK после commit
    C->>G: GET /orders/id
    G->>O: чтение заказа по user_id
    O-->>G: текущий статус
    G-->>C: текущий статус
```

### Transactional Outbox в Orders

`OrderService.create` в одной транзакции создаёт заказ и добавляет неизменное событие в `outbox_events`. При ошибке откатываются обе записи. Метод не публикует событие в брокер, поэтому создание заказа доступно при временно выключенном RabbitMQ.

Общий `OutboxPublisher` выбирает строку `FOR UPDATE SKIP LOCKED`, отправляет persistent JSON и ждёт correlated publisher confirm. Для отправки включены mandatory returns. `published_at` записывается только после положительного confirm и отсутствия возврата сообщения из-за недоступного маршрута. При ошибке строка остаётся для следующей попытки. Частичный индекс выбирает неопубликованные события без сканирования истории.

### Transactional Inbox + Outbox в Payments

1. Listener строго читает JSON, проверяет IDs и сумму, затем вызывает отдельный транзакционный `PaymentInbox.accept`.
2. Inbox имеет первичный ключ `event_id`. Такой же event_id и payload дают безопасный повтор; тот же ID с другим payload отклоняется в DLQ.
3. RabbitMQ AUTO ACK отправляется после возврата listener, то есть после commit сервиса Inbox. Ошибка БД сохраняет redelivery/requeue.
4. Отдельный `InboxWorker` выбирает необработанное событие с `FOR UPDATE SKIP LOCKED`.
5. В **одной транзакции** выполняются reservation платежа по order_id, условное списание, запись окончательного результата, добавление `payment.completed` в outbox и отметка `processed_at` у inbox.
6. Второй publisher доставляет результат в брокер с теми же правилами подтверждения.

Уникальный `payments.order_id` резервируется **до debit** через `INSERT ... ON CONFLICT DO NOTHING`. Поэтому новый event_id для того же заказа тоже не создаёт второе списание. Конкурирующая транзакция ждёт решение уникального индекса, видит сохранённый результат и завершает свой inbox без нового debit. Конфликт пользователя или суммы для уже известного заказа помечается в `payment_inbox.error`, исходный платёж сохраняется.

На стороне Orders результат применяется под блокировкой строки. Допускается только переход `NEW` в один из двух конечных статусов. Совпадающий дубль — no-op; противоречивый результат отправляется в DLQ. Отдельный Inbox в Orders не нужен: само изменение статуса идемпотентно, как допускает схема ТЗ.

## Почему списание effectively exactly once

RabbitMQ обеспечивает **at-least-once**: повтор сообщения допустим и ожидается. Однократный бизнес-эффект обеспечивают транзакции и ограничения Payments:

- `payment_inbox.event_id PRIMARY KEY` устраняет повтор одного сообщения;
- `payments.order_id PRIMARY KEY` устраняет вторую оплату даже при другом event_id;
- debit, результат платежа, payment outbox и processed inbox коммитятся вместе;
- результат уже обработанного заказа не меняется после пополнения счёта.

| Момент сбоя | Восстановление |
|---|---|
| Orders упал до commit | нет ни заказа, ни задачи |
| Заказ/outbox сохранены, брокер недоступен | заказ остаётся NEW, publisher повторяет доставку |
| Broker подтвердил событие, `published_at` не успел сохраниться | событие отправится снова с тем же messageId; дедупликация сохраняет один эффект |
| Inbox commit выполнен, ACK потерян | повтор сравнивается с сохранённым inbox |
| Inbox сохранён, worker ещё не работал | после запуска worker продолжает из PostgreSQL |
| Сбой внутри debit-транзакции | откатываются баланс, payment, outcome outbox и processed |
| Debit commit выполнен, результат ещё не отправлен | payment outbox доставляет сохранённый результат без нового debit |
| Результат применён в Orders, ACK потерян | повтор конечного статуса не меняет заказ |

`messageId` равен eventId и остаётся прежним при повторе outbox. Correlation ID уникален для каждой попытки отправки и используется только для publisher confirm. Durable exchange/queues, persistent messages и RabbitMQ volume сохраняют очередь при перезапуске брокера. Сохранность PostgreSQL/Rabbit volumes — граница этих гарантий; кластерная HA и потеря дисков не моделируются.

Некорректные JSON/события и противоречивые результаты попадают в отдельные durable DLQ: `market.payment-requests.dlq` и `market.payment-results.dlq`. Транзиентные ошибки БД не превращаются в успешный ACK. Root exchange — `market.events`, routing keys — `payment.requested`, `payment.completed`.

Поведение AUTO ACK и correlated confirms соответствует [документации Spring AMQP](https://docs.spring.io/spring-amqp/reference/amqp/containerAttributes.html); гарантия обработки возврата до завершения future описана в [CorrelationData](https://docs.spring.io/spring-amqp/api/org/springframework/amqp/rabbit/connection/CorrelationData.html).

## События

`payment.requested`:

```json
{
  "eventId": "8c52de34-fcaf-4570-851c-e20701f1e0e0",
  "orderId": "9daeb43d-3d5d-49be-8f72-2b12bedf5af6",
  "userId": "11111111-1111-4111-8111-111111111111",
  "amountMinor": 3000,
  "occurredAt": "2026-12-20T13:00:00Z"
}
```

`payment.completed` сохраняет orderId/userId/amountMinor, получает свой eventId и содержит `successful` и `reason`. Успех — `true/PAID`; отказ — `false/ACCOUNT_NOT_FOUND` или `false/INSUFFICIENT_FUNDS`. Время — UTC Instant. Listener использует явно заданный record, не доверяет внешним TypeId, отклоняет повторные/неизвестные/отсутствующие поля и дробный amountMinor.

## Сборка и IntelliJ IDEA OSS

Нужны JDK 21 и Docker для PostgreSQL-интеграционных тестов. Отдельный Maven не требуется: Wrapper скачивает закреплённый Maven 3.9.16 и проверяет SHA-256.

Linux/macOS:

```bash
./mvnw clean verify
```

Windows PowerShell:

```powershell
.\mvnw.cmd clean verify
```

Только unit-тесты без запуска PostgreSQL: `./mvnw test`. Сборка JAR без выполнения тестов: `./mvnw -DskipTests -DskipITs package`.

Откройте корневой `pom.xml` в IntelliJ IDEA OSS / Community, выберите Project SDK и Maven Runner JDK 21. Для запуска из IDE поднимите инфраструктуру:

```bash
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d --wait orders-db payments-db rabbitmq
```

Затем запустите `OrdersApplication`, `PaymentsApplication`, `GatewayApplication` с рабочей папкой в корне проекта. При переходе с полного Docker-стека сначала остановите контейнеры приложений, чтобы избежать одновременного запуска учебных экземпляров. Dev ports: PostgreSQL Orders 5433, Payments 5434, AMQP 5672. Локальные user/password совпадают с `.env.example`. Для изменённых портов/учётных данных задайте `APP_DATASOURCE_URL`, `APP_DATASOURCE_USER`, `APP_DATASOURCE_PASS`, `SPRING_RABBITMQ_*` в Run Configuration. Платные Spring-плагины не требуются.

Также можно запустить три готовых JAR после package:

```text
java -jar orders-service/target/app.jar
java -jar payments-service/target/app.jar
java -jar gateway/target/app.jar
```

IDE-настройки, локальные инструменты, Maven target, `.env` и архив сдачи исключены из Git через `.gitignore`.

## Проверки

`./mvnw clean verify` запускает **52 теста: 31 unit и 21 PostgreSQL Testcontainers IT**; последний полный прогон завершился без ошибок и пропусков. Проверяются точность денег, SQL-конкуренция пополнений/списаний, один эффект при дублировании eventId и orderId, стабильный отказ, rollback всей payment-транзакции, повтор outbox после потери checkpoint, условие confirm/mandatory return и HTTP user isolation. H2 не используется. PostgreSQL IT вынесены в `*IT.java` и исполняются Maven Failsafe.

Для работающего стека, Python 3 (только standard library):

```bash
python3 scripts/smoke_test.py
```

На Windows — `py -3 scripts/smoke_test.py`. Сценарий проверяет все бизнес-API, реальную асинхронную оплату, отказы и обязательный user_id.

Глубокая проверка **отдельного тестового проекта** выполняет остановки/пересоздание контейнеров и адресные изменения checkpoint в его БД:

```bash
GATEWAY_PORT=18084 RABBITMQ_MANAGEMENT_PORT=15684 docker compose -p vyshmarket-check up --build -d --wait
python3 scripts/smoke_test.py --base-url http://localhost:18084 --rabbit-url http://localhost:15684 --project vyshmarket-check --deep-checks
GATEWAY_PORT=18084 RABBITMQ_MANAGEMENT_PORT=15684 docker compose -p vyshmarket-check down -v
```

В PowerShell задайте `$env:GATEWAY_PORT="18084"`, `$env:RABBITMQ_MANAGEMENT_PORT="15684"`, затем выполните команды Docker и `py -3`. При изменённых MARKET_USER/PASSWORD передайте их скрипту через `--rabbit-user` и `--rabbit-password`.

Deep-сценарий публикует реальные дубли через RabbitMQ, проверяет однократный debit, параллельные начисления/заказы, работу без брокера, возобновление после SIGKILL Payments в двух транзакционных окнах, DLQ и сохранность после `down/up` без удаления volumes. Изменения checkpoint находятся только в проверочном скрипте; административных backdoor-endpoint в API нет.

Для отдельной проверки отказа БД Payments используйте тот же тестовый стек и флаги `--db-outage-only --project vyshmarket-check`. Скрипт проверит 503 на синхронных операциях, сохранение NEW в Orders и однократное списание после восстановления БД.

Фактические результаты и покрытие: [docs/VALIDATION.md](docs/VALIDATION.md).


## Роль ИИ

ИИ использовался для  хардкода, вся структура, соответствие приципам из ТЗ, тех. док. README задавалась ИИ,  задавлись мной, каждый файл в формате его смысла, расположения в проекте и необходимости его существования задавалась также мной, проерка за ИИ после создания каждого файла была проведена вручную и дополнительно при помощи сторонних несвязанных с основной моделей на предмет несоответствия приципам и структуре связанной с ТЗ, ошибки исправлялись мной вручную. VALIDATION.md создавалась автоматически моделью, тесты создавались под моим контролем. Postman  настраивался мной с советами ИИ.