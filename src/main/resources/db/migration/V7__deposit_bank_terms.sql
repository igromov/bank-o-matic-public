-- Условия вклада и накопительного от банка (список счетов в выгрузке расширением). Перезаписываются
-- каждой выгрузкой; действует ручное > банк > вычисленное по операциям. Строка `deposit` теперь
-- заводится и импортом — ручные поля у неё тогда пустые.
ALTER TABLE deposit ADD COLUMN bank_rate DECIMAL(6, 3);
-- начало текущего срока (у Т-Банка — последнее переоформление)
ALTER TABLE deposit ADD COLUMN bank_opened_on DATE;
ALTER TABLE deposit ADD COLUMN bank_ends_on DATE;
-- проценты прибавляются к самому вкладу
ALTER TABLE deposit ADD COLUMN bank_capitalization BOOLEAN;
-- когда выплачиваются проценты: MONTHLY / END (в конце срока) / OTHER
ALTER TABLE deposit ADD COLUMN bank_payout VARCHAR(16);
-- куда выплачиваются проценты, если не на сам вклад
ALTER TABLE deposit ADD COLUMN bank_payout_account_id BIGINT REFERENCES account (id);
-- выплачено процентов за всё время, по данным банка
ALTER TABLE deposit ADD COLUMN bank_interest DECIMAL(19, 4);
ALTER TABLE deposit ADD COLUMN bank_updated_at TIMESTAMP;

-- Проценты по другому своему счёту: БСПБ выплачивает проценты срочного вклада на накопительный
-- («Перечисление процентов по договору №…»). Банковское поле — адаптер узнаёт вклад по номеру договора.
ALTER TABLE transaction ADD COLUMN interest_account_id BIGINT REFERENCES account (id);
