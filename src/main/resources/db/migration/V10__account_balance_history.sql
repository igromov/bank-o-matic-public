CREATE TABLE account_balance_history (
    account_id BIGINT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
    balance_at TIMESTAMP NOT NULL,
    balance DECIMAL(19, 4) NOT NULL,
    PRIMARY KEY (account_id, balance_at)
);

-- [jooq ignore start]
INSERT INTO account_balance_history (account_id, balance_at, balance)
SELECT id, balance_at, balance FROM account WHERE balance_at IS NOT NULL AND balance IS NOT NULL;
-- [jooq ignore stop]
