-- Счёт по списку счетов банка (выгрузка расширением): даты открытия и закрытия, текущий остаток.
-- Закрытие узнаётся по отсутствию счёта в полном списке банка (или по closeDate у АТБ); вернулся
-- в список — закрытие снимается.
ALTER TABLE account ADD COLUMN opened_on DATE;
ALTER TABLE account ADD COLUMN closed_on DATE;

-- Остаток — последний снимок, каждая выгрузка его перезаписывает: история остатков восстанавливается
-- из операций. balance — в валюте счёта (у кредитки долг со знаком минус), balance_rub — по курсу ЦБ
-- на дату снимка (NULL, если курс получить не удалось), balance_at — момент выгрузки.
ALTER TABLE account ADD COLUMN balance DECIMAL(19, 4);
ALTER TABLE account ADD COLUMN balance_rub DECIMAL(19, 4);
ALTER TABLE account ADD COLUMN credit_limit DECIMAL(19, 4);
ALTER TABLE account ADD COLUMN balance_at TIMESTAMP;
