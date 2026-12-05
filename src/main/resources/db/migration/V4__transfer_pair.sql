-- Встречная операция перемещения: «Себе → Яндекс» в Т-Банке ↔ входящий в Яндексе, списание с
-- карты ↔ пополнение вклада. Аннотация, а не поле банка: пересчитывается целиком после импорта
-- и правок вида (TransferPairing). Удаление одной стороны снимает пару у другой.
ALTER TABLE transaction ADD COLUMN pair_id BIGINT;
ALTER TABLE transaction ADD CONSTRAINT fk_transaction_pair FOREIGN KEY (pair_id) REFERENCES transaction (id) ON DELETE SET NULL;
