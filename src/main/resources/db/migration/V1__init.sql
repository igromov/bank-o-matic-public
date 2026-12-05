-- v2: схема с нуля. Данные v1 остаются в схеме public и сюда не переносятся —
-- v2 живёт в своей схеме (spring.flyway.default-schema), всё импортируется заново из JSON банков.
--
-- Принцип: банковские поля строки — это кэш источника (обновляются при повторном импорте),
-- наши поля (вид, категория, группа, заметка) — аннотации поверх, импорт их не трогает,
-- если пользователь задал их руками.

-- Счёт в банке. Появляется сам при импорте: адаптер знает id счёта из операций.
CREATE TABLE account (
    id           BIGSERIAL    PRIMARY KEY,
    bank_id      VARCHAR(32)  NOT NULL,
    external_id  VARCHAR(100) NOT NULL,
    name         VARCHAR(200) NOT NULL,
    currency     VARCHAR(3)   NOT NULL,
    -- CURRENT / DEPOSIT / SAVING / CREDIT — пока всегда CURRENT, тип правится на этапе вкладов
    type         VARCHAR(16)  NOT NULL,
    created_at   TIMESTAMP    NOT NULL
);

CREATE UNIQUE INDEX account_bank_external_uidx ON account (bank_id, external_id);

-- Сплит: общий счёт и возвраты от друзей складываются в одну операцию с нетто-суммой.
-- Категория и получатель группы перекрывают свои у участников (см. StatsRepository/Feed).
CREATE TABLE transaction_group (
    id            BIGSERIAL    PRIMARY KEY,
    category      VARCHAR(100),
    merchant      VARCHAR(300),
    merchant_key  VARCHAR(300),
    note          TEXT,
    created_at    TIMESTAMP    NOT NULL
);

CREATE TABLE transaction (
    id             BIGSERIAL      PRIMARY KEY,
    bank_id        VARCHAR(32)    NOT NULL,
    account_id     BIGINT         NOT NULL REFERENCES account (id),
    -- id операции в банке — ключ дедупликации
    external_id    VARCHAR(100)   NOT NULL,
    -- второй id той же операции (у Т-Банка — id авторизации): пока операция не проведена,
    -- банк может отдавать её под другим основным id
    auth_id        VARCHAR(100),
    date_time      TIMESTAMP      NOT NULL,
    direction      VARCHAR(6)     NOT NULL,
    -- сумма в валюте счёта, всегда положительная
    amount         DECIMAL(19, 4) NOT NULL,
    currency       VARCHAR(3)     NOT NULL,
    -- рублёвый эквивалент на дату операции; фиксируется при импорте и не пересчитывается
    amount_rub     DECIMAL(19, 4) NOT NULL,
    -- отображаемый получатель и его нормализованный ключ (группировка, запомненные получатели)
    merchant       VARCHAR(300),
    merchant_key   VARCHAR(300),
    description    VARCHAR(1000),
    mcc            VARCHAR(4),
    bank_category  VARCHAR(100),
    -- явный маркер перемещения своих денег от банка: SELF / DEPOSIT / INVEST; NULL — нет
    transfer_hint  VARCHAR(16),
    -- EXPENSE / INCOME / TRANSFER
    kind           VARCHAR(10)    NOT NULL,
    category       VARCHAR(100),
    -- откуда вид+категория: BANK (данные банка) / RULE (запомненный получатель) / MANUAL
    class_source   VARCHAR(10)    NOT NULL,
    group_id       BIGINT         REFERENCES transaction_group (id) ON DELETE SET NULL,
    note           TEXT,
    raw_data       JSON,
    imported_at    TIMESTAMP      NOT NULL,
    updated_at     TIMESTAMP      NOT NULL
);

CREATE UNIQUE INDEX transaction_bank_external_uidx ON transaction (bank_id, external_id);
CREATE INDEX transaction_bank_auth_idx ON transaction (bank_id, auth_id);
CREATE INDEX transaction_feed_idx ON transaction (date_time DESC, id DESC);
CREATE INDEX transaction_merchant_idx ON transaction (merchant_key);
CREATE INDEX transaction_group_idx ON transaction (group_id);

-- «Запомнить для получателя»: вид и категория для всех операций с этим ключом получателя.
CREATE TABLE merchant_rule (
    merchant_key  VARCHAR(300) PRIMARY KEY,
    kind          VARCHAR(10)  NOT NULL,
    category      VARCHAR(100),
    created_at    TIMESTAMP    NOT NULL
);

CREATE TABLE app_setting (
    setting_key    VARCHAR(100) PRIMARY KEY,
    setting_value  TEXT
);
