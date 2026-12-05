-- «Впереди»: то, что предстоит заплатить. Планы в статистику не входят и на неё не влияют — это
-- напоминания с суммой. Операции привязываются тегом (transaction.plan_id), без нетто и без
-- пересчёта категорий.
--   ONCE    — разовая трата месяца («ДР Юли», «путешествие»): оценка, закрывается руками;
--   MONTHLY — ежемесячный платёж («ЖКХ»): каждый месяц от месяца создания рождается неоплаченная
--             строка, закрывается руками (plan_payment);
--   PREPAID — предоплаченный сервис («HIP-HOSTING»): цена в месяц, пополнения узнаются по получателю,
--             «покрыто до» выводится из пополнений.
CREATE TABLE plan (
    id             BIGSERIAL      PRIMARY KEY,
    kind           VARCHAR(10)    NOT NULL,
    name           VARCHAR(100)   NOT NULL,
    -- ONCE: первый день месяца, в котором ждём трату
    planned_month  DATE,
    -- ONCE — оценка (правится); MONTHLY — ожидаемая сумма платежа; PREPAID — цена в месяц
    amount         NUMERIC(19, 2) NOT NULL,
    -- MONTHLY: подсказка «в этом месяце по получателю уже прошло»; PREPAID: по нему узнаются пополнения
    merchant_key   VARCHAR(300),
    -- ONCE: состоялась (закрыта руками)
    closed_at      TIMESTAMP,
    -- PREPAID: поправка вручную «покрыто до»; учитываются только пополнения после covered_set_at
    covered_until  DATE,
    covered_set_at TIMESTAMP,
    created_at     TIMESTAMP      NOT NULL
);

-- MONTHLY: месяц отмечен оплаченным. Нет строки — не оплачен.
CREATE TABLE plan_payment (
    plan_id    BIGINT    NOT NULL REFERENCES plan (id) ON DELETE CASCADE,
    paid_month DATE      NOT NULL,
    paid_at    TIMESTAMP NOT NULL,
    PRIMARY KEY (plan_id, paid_month)
);

-- Аннотация операции: входит в план (тег). Удаление плана снимает тег.
ALTER TABLE transaction ADD COLUMN plan_id BIGINT REFERENCES plan (id) ON DELETE SET NULL;

CREATE INDEX transaction_plan_idx ON transaction (plan_id);
