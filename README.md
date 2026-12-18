# HandkerSkinsProject

Учебный проект на Java и Spring Boot для мониторинга цен скинов CS2 на торговой площадке [market.csgo.com](https://market.csgo.com/), поиска аномалий стоимости и отправки уведомлений в Telegram. Приложение сохраняет историю цен в PostgreSQL и передаёт данные в ClickHouse для аналитической обработки.

В проекте предусмотрен механизм автоматической покупки лотов через API площадки. По умолчанию включён режим **dry-run**: реальные запросы на покупку не отправляются.

## Возможности

- Получение событий о новых и изменённых лотах в реальном времени через WebSocket (Centrifugo).
- Получение цен, лучших заявок на покупку и баланса через REST API площадки.
- Разрешение идентификаторов предметов в названия с помощью локального справочника.
- Поиск ценовых аномалий с учётом ценовых диапазонов, спреда и доступного баланса.
- Управление списком отслеживаемых скинов через REST API приложения.
- Периодическое сохранение истории цен в PostgreSQL.
- Регистрация сформированных уведомлений и статуса их отправки в Telegram.
- Автоматическая передача и преобразование данных из PostgreSQL в ClickHouse каждые 10 минут.
- Анализ динамики цен и построение ежедневной агрегированной статистики.
- Запуск приложения и баз данных с помощью Docker Compose.
- Автоматизированная сборка и тестирование через GitHub Actions.

## Технологии

| Технология | Назначение |
| --- | --- |
| Java 21 | Основной язык разработки; виртуальные потоки для обработки запросов |
| Spring Boot | Web, Data JPA, Scheduling, Actuator |
| PostgreSQL | Основная реляционная база данных приложения |
| Hibernate / Spring Data JPA | Работа с сущностями и сохранение данных |
| Flyway | Версионирование структуры PostgreSQL и применение миграций |
| ClickHouse | Хранение и обработка аналитических данных |
| Java-WebSocket, Jackson | WebSocket-клиент и обработка JSON |
| TelegramBots | Отправка уведомлений через Telegram Bot API |
| Lombok | Сокращение шаблонного Java-кода |
| Maven | Управление зависимостями, сборка и запуск тестов |
| JUnit 5, Mockito, MockWebServer | Автоматизированное тестирование |
| Docker, Docker Compose | Контейнеризация и запуск сервисов |
| GitHub Actions | Автоматизация сборки и тестирования (CI) |

## Архитектура

```mermaid
flowchart TD
    M["market.csgo.com"] -->|"WebSocket и REST API"| A["Spring Boot"]
    A -->|"JPA / Hibernate"| P[("PostgreSQL")]
    A -->|"Bot API"| T["Telegram"]
    P --> V["skin_price_export"]
    V -->|"Обновление каждые 10 минут"| I["import_prices_mv"]
    I -->|"Фильтрация и вычисление спреда"| C[("ClickHouse: skin_price_analytics")]
    C --> D["daily_skin_statistics"]
```

Java-приложение подключается к PostgreSQL. ClickHouse самостоятельно получает данные из PostgreSQL через табличную функцию `postgresql()`. Прямое подключение Java-приложения к ClickHouse для этой передачи не требуется.

## Как работает приложение

1. WebSocket-клиент подключается к каналу `public:items:730:rub` и получает события площадки.
2. Идентификатор предмета `name_id` сопоставляется с его названием.
3. Цена лота сравнивается с закэшированными минимальной ценой продажи и лучшей заявкой на покупку (top order).
4. На основе ценовых порогов, спреда и баланса определяется, соответствует ли лот условиям кандидата.
5. В режиме dry-run реальная покупка не выполняется. При отключении этого режима предусмотрено обращение к API покупки.
6. Сформированное уведомление регистрируется в PostgreSQL и помещается в очередь отправки Telegram. После успешного ответа Telegram API приложение пытается обновить статус записи.
7. Планировщик отдельно сохраняет историю цен отслеживаемых предметов. Из неё ClickHouse формирует аналитические данные.

Цены обрабатываются в рублях. REST API приложения позволяет управлять отслеживаемыми скинами, синхронизировать цены и проверять предусмотренные проектом сценарии.

## PostgreSQL

Основная база данных — `handlerskins_db`.

### Основные таблицы

| Таблица | Назначение |
| --- | --- |
| `skins` | Справочник отслеживаемых скинов |
| `skin_price_history` | История цен, заявок на покупку и объёмов |
| `skin_alerts` | Сформированные уведомления и статус их отправки |

```mermaid
erDiagram
    skins ||--o{ skin_price_history : "история цен"
    skins ||--o{ skin_alerts : "уведомления"
    skins {
        bigint id PK
        varchar market_hash_name
    }
    skin_price_history {
        bigint id PK
        bigint skin_id FK
        decimal min_price
        decimal top_order
        int volume
        timestamp created_at
    }
    skin_alerts {
        bigint id PK
        bigint skin_id FK
        decimal offer_price
        decimal top_order
        timestamptz created_at
        boolean sent_to_telegram
    }
```

Связи между таблицами реализованы с помощью внешних ключей `skin_id`, которые ссылаются на `skins.id`. В таблице уведомлений предусмотрены ограничения `NOT NULL`, `CHECK` для положительных цен и значение по умолчанию `false` для статуса отправки.

Для ускорения поиска уведомлений по скину используется неуникальный индекс B-tree:

```sql
CREATE INDEX idx_skin_alerts_skin_id
ON skin_alerts(skin_id);
```

Изменения структуры PostgreSQL выполняются через миграции Flyway в каталоге `src/main/resources/db/migration/`. Миграция V4 создаёт таблицу `skin_alerts`. Таблица `flyway_schema_history` хранит историю применённых миграций.

Пример получения истории уведомлений:

```sql
SELECT a.id, s.market_hash_name, a.offer_price,
       a.top_order, a.created_at, a.sent_to_telegram
FROM skin_alerts a
JOIN skins s ON a.skin_id = s.id
ORDER BY a.created_at DESC;
```

Значение `sent_to_telegram = true` означает, что успешная отправка зарегистрирована в БД. Значение `false` может означать, что уведомление ещё ожидает отправки, отправка завершилась ошибкой либо статус не удалось обновить.

## ClickHouse

Аналитическая база данных — `skins_analytics`.

| Объект | Назначение |
| --- | --- |
| `skin_price_analytics` | Таблица истории цен и вычисленных показателей на движке MergeTree |
| `import_prices_mv` | Обновляемое материализованное представление для импорта из PostgreSQL |
| `daily_skin_statistics` | Представление с ежедневной агрегированной статистикой |

Источник данных — представление PostgreSQL `public.skin_price_export`, объединяющее историю цен с названиями скинов.

Перед сохранением в ClickHouse выполняются преобразования:

- исключение записей с неположительными ценами и отсутствующим временем наблюдения;
- расчёт абсолютной разницы цен: `spread = min_price - top_order`;
- расчёт разницы в процентах: `spread_percent = (min_price - top_order) / top_order * 100`.

Импорт выполняется каждые 10 минут. При успешном обновлении целевая таблица заменяется новым результатом запроса (режим без `APPEND`).

Ежедневная витрина рассчитывает количество наблюдений, первую и последнюю цены, среднюю, минимальную и максимальную цены, а также их абсолютное и процентное изменение. Витрина представляет собой обычный `VIEW`, поэтому её результат рассчитывается при обращении.

Пример аналитического запроса — 20 скинов с наибольшим процентным изменением цены среди наблюдений в диапазоне 500–15 000 рублей:

```sql
SELECT
    market_hash_name,
    argMin(min_price, created_at) AS first_price,
    argMax(min_price, created_at) AS last_price,
    round(avg(min_price), 2) AS avg_price,
    last_price - first_price AS price_change,
    round(
        (toFloat64(last_price) - toFloat64(first_price))
        / toFloat64(first_price) * 100, 2
    ) AS change_percent,
    count(*) AS observations
FROM skins_analytics.skin_price_analytics
WHERE min_price BETWEEN 500 AND 15000
GROUP BY market_hash_name
HAVING count(*) >= 10
   AND min(created_at) < max(created_at)
ORDER BY change_percent DESC
LIMIT 20;
```

Первая и последняя цены учитывают только наблюдения, прошедшие фильтр `WHERE`. Число наблюдений означает число записей истории, а не число продаж.

## Запуск через Docker Compose

### 1. Подготовка

Установите Docker и Docker Compose (например, Docker Desktop). Для контейнерного запуска устанавливать Java, Maven и базы данных на компьютер отдельно не требуется.

В корне проекта создайте локальный файл `.env`:

```dotenv
POSTGRES_DB=handlerskins_db
POSTGRES_USER=postgres
POSTGRES_PASSWORD=your_postgres_password

CLICKHOUSE_USER=analytics
CLICKHOUSE_PASSWORD=your_clickhouse_password
PG_READER_PASSWORD=your_reader_password

TELEGRAM_BOT_TOKEN=your_telegram_bot_token
MARKET_CSGO_API_KEY=your_market_api_key
```

Замените примеры собственными значениями. Для Telegram также задайте свой идентификатор чата через свойство `telegram.bot.chat-id` в конфигурации приложения (либо переменную окружения, если она подключена в конфигурации запуска).

Файл `.env` должен оставаться локальным и быть исключён из Git. Настоящие пароли, токены и API-ключи нельзя публиковать в репозитории.

### 2. Запуск сервисов

В каталоге проекта выполните:

```bash
docker compose up -d --build
docker compose ps
```

Docker Compose соберёт образ приложения и запустит необходимые сервисы. Flyway создаст или обновит таблицы PostgreSQL при запуске приложения.

| Сервис | Адрес с компьютера | Адрес внутри сети Docker |
| --- | --- | --- |
| PostgreSQL | `localhost:5433` | `postgres:5432` |
| ClickHouse HTTP | `localhost:8124` | `clickhouse:8123` |
| ClickHouse Native TCP | `localhost:9001` | `clickhouse:9000` |
| Spring Boot | `localhost:8080` | `app:8080` |

Внешние порты PostgreSQL и ClickHouse изменены, чтобы не конфликтовать с локальными экземплярами баз данных. Внутри сети Docker используются имена сервисов и стандартные внутренние порты.

Именованные volumes сохраняют данные PostgreSQL и ClickHouse при остановке и пересоздании контейнеров. Healthcheck проверяет доступность основных компонентов. Для приложения используется эндпоинт Spring Boot Actuator:

```text
http://localhost:8080/actuator/health
```

Статус `UP` или `healthy` означает, что настроенная проверка прошла успешно; он не подтверждает доступность всех внешних API или доставку уведомлений.

### 3. Первичная настройка аналитики на чистой базе

При первом запуске с новыми volumes после применения миграций нужно подготовить источник и объекты аналитики. Если они уже существуют в сохранённых volumes, повторно создавать их не требуется.

Откройте PostgreSQL:

```bash
docker compose exec postgres psql -U postgres -d handlerskins_db
```

Создайте представление и отдельного пользователя для чтения (команду создания роли выполняйте только при её отсутствии):

```sql
CREATE OR REPLACE VIEW public.skin_price_export AS
SELECT h.id AS history_id,
       h.skin_id,
       s.market_hash_name,
       h.min_price,
       h.top_order,
       h.volume,
       h.created_at
FROM public.skin_price_history h
JOIN public.skins s ON h.skin_id = s.id;

CREATE ROLE clickhouse_reader LOGIN;
GRANT CONNECT ON DATABASE handlerskins_db TO clickhouse_reader;
GRANT USAGE ON SCHEMA public TO clickhouse_reader;
GRANT SELECT ON public.skin_price_export TO clickhouse_reader;
```

В интерактивном psql задайте пароль командой `\password clickhouse_reader`. Он должен совпадать со значением `PG_READER_PASSWORD` в файле `.env`. Выйдите командой `\q`.

Параметры подключения ClickHouse к PostgreSQL определены в `docker/clickhouse/postgres.xml` (именованная коллекция `pg_skins`), а настройки пользователя аналитики — в `docker/clickhouse/analytics-user.xml`. Если право использования коллекции отсутствует, администратор ClickHouse должен выдать пользователю `analytics` право `NAMED COLLECTION` на `pg_skins`.

В DBeaver или веб-интерфейсе ClickHouse (http://localhost:8124/play) выполните следующий SQL под пользователем с необходимыми правами:

```sql
CREATE DATABASE IF NOT EXISTS skins_analytics;

CREATE TABLE IF NOT EXISTS skins_analytics.skin_price_analytics
(
    history_id Int64,
    skin_id Int64,
    market_hash_name String,
    min_price Decimal(10, 2),
    top_order Decimal(10, 2),
    volume Nullable(Int32),
    spread Decimal(12, 2),
    spread_percent Float64,
    created_at DateTime64(6)
)
ENGINE = MergeTree()
ORDER BY (market_hash_name, created_at, history_id);

CREATE MATERIALIZED VIEW IF NOT EXISTS skins_analytics.import_prices_mv
REFRESH EVERY 10 MINUTE
TO skins_analytics.skin_price_analytics
AS
SELECT
    history_id, skin_id, market_hash_name,
    min_price, top_order, volume,
    min_price - top_order AS spread,
    round(
        (toFloat64(min_price) - toFloat64(top_order))
        / toFloat64(top_order) * 100, 2
    ) AS spread_percent,
    created_at
FROM postgresql(pg_skins, table = 'skin_price_export')
WHERE min_price > 0
  AND top_order > 0
  AND created_at IS NOT NULL;

CREATE VIEW IF NOT EXISTS skins_analytics.daily_skin_statistics AS
SELECT
    toDate(created_at) AS day,
    market_hash_name,
    count(*) AS observations,
    argMin(min_price, created_at) AS first_price,
    argMax(min_price, created_at) AS last_price,
    round(avg(min_price), 2) AS avg_price,
    min(min_price) AS lowest_price,
    max(min_price) AS highest_price,
    last_price - first_price AS price_change,
    round(
        (toFloat64(last_price) - toFloat64(first_price))
        / toFloat64(first_price) * 100, 2
    ) AS change_percent
FROM skins_analytics.skin_price_analytics
WHERE min_price BETWEEN 500 AND 15000
GROUP BY day, market_hash_name;
```

Принудительный первый импорт (выполняется отдельно по командам):

```sql
SYSTEM REFRESH VIEW skins_analytics.import_prices_mv;
SYSTEM WAIT VIEW skins_analytics.import_prices_mv;
```

После этого обновление происходит автоматически. На чистой базе данные аналитики появятся по мере накопления истории отслеживаемых скинов.

Проверка состояния импорта:

```sql
SELECT view, status, last_success_time,
       next_refresh_time, written_rows, exception
FROM system.view_refreshes
WHERE database = 'skins_analytics';
```

Просмотр ежедневной статистики:

```sql
SELECT *
FROM skins_analytics.daily_skin_statistics
ORDER BY day DESC, change_percent DESC
LIMIT 20;
```

## Управление контейнерами

| Команда | Назначение |
| --- | --- |
| `docker compose up -d --build` | Собрать и запустить проект |
| `docker compose up -d --build app` | Пересобрать и запустить Java-приложение |
| `docker compose ps -a` | Посмотреть состояние всех сервисов проекта |
| `docker compose logs -f app` | Просматривать логи приложения |
| `docker compose stop app` | Остановить только приложение |
| `docker compose start app` | Запустить ранее остановленное приложение |
| `docker compose stop` | Остановить сервисы проекта |
| `docker compose down` | Удалить контейнеры и сеть проекта, сохранив именованные volumes |

**Важно:** команда `docker compose down -v` удаляет также volumes проекта и содержащиеся в них данные. Не используйте её для локальной остановки, если необходимо сохранить историю цен и уведомлений.

## Автоматизированное тестирование и CI

Конфигурация GitHub Actions расположена в `.github/workflows/ci.yml`.

Workflow запускается при push, pull request или вручную. Он выполняет:

1. Получение исходного кода из репозитория.
2. Настройку Java 21 и загрузку Maven-зависимостей.
3. Запуск тестовой инфраструктуры PostgreSQL и ClickHouse через Docker Compose.
4. Выполнение автоматизированных тестов командой `mvn -B test`.
5. Сборку Docker-образа приложения.
6. Остановку и удаление временной тестовой инфраструктуры, включая её volumes.

В CI используются тестовые значения переменных окружения, а не реальные ключи и токены. В тестах применяются JUnit, Mockito и MockWebServer для проверки сервисной логики и имитации ответов внешних HTTP API.

Локально тесты можно запустить с помощью Maven при наличии настроенной тестовой среды:

```bash
mvn test
```

Текущий workflow автоматизирует проверку изменений и сборку образа. Публикация образа в реестр и автоматическое развёртывание на удалённом сервере не настроены.

## Ограничения

- Проект предназначен для обучения, а не для высокочастотной торговли. Скорость обработки зависит от сети и ответа внешнего API.
- После переподключения WebSocket предусмотрено защитное окно, в течение которого события могут игнорироваться; некоторые изменения могут быть пропущены.
- Кэшированные цены и баланс обновляются периодически и могут отставать от состояния площадки.
- Таймаут запроса на покупку не гарантирует, что площадка не выполнила операцию. Фактический результат необходимо сверять с историей операций аккаунта.
- Для реальных покупок не предусмотрен общий дневной или часовой лимит расходов.
- История уведомлений сохраняется в PostgreSQL, но очередь отправки остаётся в памяти приложения. Несостоявшаяся отправка не гарантирует повторную доставку после перезапуска.
- Импорт в ClickHouse выполняется полным обновлением, а не инкрементально; при росте истории объём передаваемых данных увеличивается.
- Первичное создание объектов аналитики и пользователя чтения на чистой базе выполняется отдельно от миграций приложения.

## Безопасность

Проект взаимодействует с внешней торговой площадкой и Telegram. По умолчанию `market-csgo.buy.dry-run=true`. Отключение этого режима связано с возможностью реальных расходов. Для демонстрации учебного проекта рекомендуется сохранять dry-run и использовать собственные учётные данные без публикации секретов.
