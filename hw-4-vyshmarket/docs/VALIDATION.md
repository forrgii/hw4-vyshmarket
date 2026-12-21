# Фактические результаты проверки


## Среда

Хост macOS arm64; локальный Zulu OpenJDK 21.0.13.1 LTS, Apache Maven 3.9.16 через официальный Maven Wrapper 3.3.4. Дистрибутивы JDK/Maven сверены с контрольными суммами поставщиков. Spring Boot 3.5.16, Java release 21.

Docker Engine 29.10.1, Linux arm64. Официальные multiarch Maven/Temurin, PostgreSQL 17 и RabbitMQ 4 образы закреплены digest. PostgreSQL интеграционные тесты используют настоящие версии 16/17 через Testcontainers 1.21.4; H2 нет. В Failsafe зафиксирован Docker API 1.44 для совместимости тестового клиента с использованным daemon.

Native Windows и Linux amd64 отдельно не запускались. Репозиторий использует переносимые Java/Maven и Linux Docker images с amd64/arm64 manifest.

## Maven

Итоговый `./mvnw clean verify` всего reactor завершился **BUILD SUCCESS**. **52 теста: 31 unit и 21 PostgreSQL IT. Ошибок, падений и пропусков — 0.**

| Модуль | Unit | PostgreSQL IT | Покрытие строк | Покрытие ветвей |
|---|---:|---:|---:|---:|
| contracts | 4 | 0 | 12/19 (63.16%) | 15/16 (93.75%) |
| messaging | 4 | 3 | 35/73 (47.95%) | 6/10 (60.00%) |
| orders-service | 13 | 7 | 124/139 (89.21%) | 52/72 (72.22%) |
| payments-service | 7 | 11 | 118/136 (86.76%) | 42/50 (84.00%) |
| gateway | 3 | 0 | 28/33 (84.85%) | 17/22 (77.27%) |

Покрытие относится к JUnit/Surefire/Failsafe. Docker и Postman ниже не включены в JaCoCo. Общая конфигурация messaging дополнительно проверяется в настоящем Compose-сценарии. Отчёты воспроизводятся той же командой: `target/site/jacoco/index.html`, `target/surefire-reports`, `target/failsafe-reports` каждого модуля.

Тесты включают:

- точность копеек, границы сумм и отказ на экстремальных десятичных порядках;
- подтверждение/отказ/timeout/mandatory return publisher;
- восстановление outbox после потери checkpoint и параллельных dispatcher;
- atomic create order + outbox с rollback при ошибке;
- конкурентные дубли результата и изоляцию заказов по user_id;
- конкурентные пополнения, 100 конкурирующих debit, смешанные topup/debit;
- повтор eventId и другой eventId одного orderId, стабильность FAILED после пополнения;
- rollback debit/payment/outbox/processed и повтор новым worker;
- HTTP-ошибки, включая невозможность открытия/завершения Payments-транзакции.

## Docker и сквозной сценарий

Все три Java-приложения собраны из исходников через Dockerfile. Поднят отдельный Compose-проект `vyshmarket-hw4-check`: 6 healthy сервисов, три независимых volumes, UID 10001 у приложений, localhost Gateway 18084 и Rabbit Management 15684. Чужие контейнеры не затрагивались.

Базовый HTTP-сценарий прошёл: счёт, пополнение, точные суммы, создание заказа/список/статус, нехватка денег, отсутствие счёта, 404 чужого заказа, 400 без user_id и на долю копейки.

Реальный deep-прогон `scripts/smoke_test.py --deep-checks` завершился **ALL DEEP CHECKS PASSED**:

1. Повтор одного события и десять новых eventId того же orderId не изменили баланс после первого debit; в Payments остался один платёж и один outcome outbox.
2. Сброшен checkpoint обоих outbox для уже оплаченного заказа: фактическая повторная публикация не вызвала второго списания и не изменила terminal order.
3. После создания/пополнения счёта повтор ранее отклонённого платежа сохранил старый отказ и деньги.
4. Параллельные начисления и заказы: всего 7000 копеек начислено, 23 платежа по 300 выполнены; финальный баланс ровно 100 копеек, отрицательного остатка нет.
5. При остановленном RabbitMQ новые заказы возвращали NEW, синхронный счёт работал; outbox сохранил задачи и обработал их после запуска брокера.
6. Inbox worker временно отключён: событие сохранено, деньги ещё не списаны. Payments убит SIGKILL и пересоздан с включённым worker; задача завершилась с одним debit.
7. Publisher Payments временно отключён: debit и outcome outbox сохранены, Orders ещё NEW. После SIGKILL и запуска publisher доставил исходный результат, баланс второй раз не изменился.
8. Противоречивый terminal result и malformed request попали в DLQ; итог заказа и баланс сохранились.
9. После `down/up` без удаления volumes новые контейнеры восстановили данные PostgreSQL и RabbitMQ. Отдельно прочитаны обе DLQ: в каждой сохранилось сообщение, опубликованное до пересоздания брокера.

Отдельный прогон `--db-outage-only` после исправления PaymentsErrorHandler тоже прошёл: GET balance, POST account и POST topup получили 503 DATABASE_UNAVAILABLE при остановленной БД. Orders сохранил новый заказ. После старта PostgreSQL событие доставлено повторно, заказ FINISHED, баланс 10.00−3.00=7.00 RUB. Неуспешный topup денег не добавил.

## API-документы и реальный Postman Runner

Postman v2.1 JSON Schema и SwaggerParser OpenAPI 3.0.3 validation прошли. Проверены 83 ссылки, 37 JavaScript-скриптов, поля трёх HTTP DTO и ограничение polling (жёсткий cap 60).

**Newman 6.2.3: 23 HTTP-запроса, 53 assertions, 0 failures, exit 0.** Коллекция реально выполнила:

- успешную цепочку 100.00 → заказ 30.00 → баланс 70.00;
- недостаточный баланс 5.00 → заказ 10.00 → CANCELLED без debit;
- отсутствие счёта → CANCELLED;
- duplicate account 409, foreign order 404, invalid amount 400;
- настоящий повтор GET при NEW, без повторного POST.

