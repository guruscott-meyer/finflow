CREATE TABLE accounts (
    id          UUID          PRIMARY KEY,
    owner_id    VARCHAR(100)  NOT NULL,
    owner_name  VARCHAR(200)  NOT NULL,
    currency    VARCHAR(3)    NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    balance     NUMERIC(19,4) NOT NULL CONSTRAINT balance_non_negative CHECK (balance >= 0),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE INDEX idx_accounts_owner ON accounts (owner_id);

-- Every change to a balance is recorded here. operation_id is the idempotency key (BR-5).
CREATE TABLE account_movements (
    id            BIGINT        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operation_id  UUID          NOT NULL UNIQUE,
    account_id    UUID          NOT NULL REFERENCES accounts (id),
    type          VARCHAR(10)   NOT NULL CHECK (type IN ('OPENING', 'DEBIT', 'CREDIT')),
    amount        NUMERIC(19,4) NOT NULL,
    balance_after NUMERIC(19,4) NOT NULL CHECK (balance_after >= 0),
    reference     VARCHAR(100)  NOT NULL DEFAULT '',
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT movement_amount_sign CHECK (
        (type = 'OPENING' AND amount >= 0) OR (type <> 'OPENING' AND amount > 0)
    )
);

CREATE INDEX idx_movements_account ON account_movements (account_id, id);

-- BR-4: posted movements are never altered or deleted.
CREATE FUNCTION prevent_movement_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'account_movements is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER account_movements_immutable
    BEFORE UPDATE OR DELETE ON account_movements
    FOR EACH ROW EXECUTE FUNCTION prevent_movement_change();
