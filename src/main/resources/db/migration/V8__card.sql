-- Карты — свои и второго владельца совместного счёта. Заводятся импортом: из списка карт банка и из
-- операций своих счетов (перевыпущенных карт банк в списке уже не показывает); карту другого банка,
-- которой банк не знает, пользователь отмечает «своей» руками. Полный номер не храним — только маску
-- «первые 6 + последние 4», как её показывают банки.
CREATE TABLE card (
    id              BIGSERIAL    PRIMARY KEY,
    mask            VARCHAR(16)  NOT NULL,
    -- банк-эмитент: id из справочника (raiffeisen…) или название
    bank_id         VARCHAR(100) NOT NULL,
    -- счёт карты; NULL — счёт в банке, который не загружен (карта Райффайзена, привязанная в Т-Банке)
    account_id      BIGINT       REFERENCES account (id),
    -- имя держателя у банка («Пример А.» у совместного счёта)
    holder          VARCHAR(100),
    -- false — карта второго владельца совместного счёта: перевод с неё — не перевод себе
    mine            BOOLEAN      NOT NULL,
    payment_system  VARCHAR(32),
    expires_on      DATE,
    -- карта есть в последнем списке карт банка; false — старая, видна только по операциям
    listed          BOOLEAN      NOT NULL,
    -- BANK — из выгрузки, MANUAL — отмечена своей руками
    source          VARCHAR(10)  NOT NULL,
    created_at      TIMESTAMP    NOT NULL
);

CREATE UNIQUE INDEX card_mask_uidx ON card (mask);

-- Банковские поля операции: своя карта, которой она сделана; карта на той стороне перевода (маска или
-- только последние 4 цифры, как у Яндекса «С карты •••• 8106»); счёт на той стороне в этом же банке
-- (внешний id, у Т-Банка — у переводов между счетами).
ALTER TABLE transaction ADD COLUMN card VARCHAR(16);
ALTER TABLE transaction ADD COLUMN counterparty_card VARCHAR(16);
ALTER TABLE transaction ADD COLUMN counterparty_account VARCHAR(100);

-- Аннотация: своя карта на той стороне — перевод себе, банк той стороны — банк карты. Пересчитывается
-- целиком после импорта и правок карт (как pair_id).
ALTER TABLE transaction ADD COLUMN counterparty_card_id BIGINT REFERENCES card (id) ON DELETE SET NULL;
