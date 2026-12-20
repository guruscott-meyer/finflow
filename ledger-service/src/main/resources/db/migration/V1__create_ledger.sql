-- One journal per money movement; its entries are signed amounts that must sum to zero (BR-2).
-- Negative amount = debit (money leaves the account), positive = credit (money arrives).
CREATE TABLE journals (
    id          UUID        PRIMARY KEY,
    transfer_id UUID        NOT NULL,
    kind        VARCHAR(20) NOT NULL CHECK (kind IN ('TRANSFER', 'REVERSAL')),
    currency    VARCHAR(3)  NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- Idempotency (BR-5): a transfer is posted at most once per kind.
    CONSTRAINT one_journal_per_transfer_and_kind UNIQUE (transfer_id, kind)
);

CREATE TABLE ledger_entries (
    id         BIGINT        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    journal_id UUID          NOT NULL REFERENCES journals (id),
    account_id UUID          NOT NULL,
    amount     NUMERIC(19,4) NOT NULL CHECK (amount <> 0),
    currency   VARCHAR(3)    NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE INDEX idx_entries_account ON ledger_entries (account_id, id);
CREATE INDEX idx_entries_journal ON ledger_entries (journal_id);

-- BR-4 / FR-L2: posted history is never altered or deleted. Corrections are new (reversing) journals.
CREATE FUNCTION prevent_ledger_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER journals_immutable
    BEFORE UPDATE OR DELETE ON journals
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_change();

CREATE TRIGGER ledger_entries_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_change();

-- BR-2 / FR-L1: checked when the transaction commits, i.e. after all of a journal's entries
-- are in. An unbalanced journal can never be committed, whatever code tries to write it.
CREATE FUNCTION check_journal_balanced() RETURNS trigger AS $$
DECLARE
    total NUMERIC;
BEGIN
    SELECT COALESCE(SUM(amount), 0) INTO total FROM ledger_entries WHERE journal_id = NEW.journal_id;
    IF total <> 0 THEN
        RAISE EXCEPTION 'Journal % is not balanced (sum = %)', NEW.journal_id, total;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER journal_must_balance
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_journal_balanced();

CREATE FUNCTION check_journal_has_entries() RETURNS trigger AS $$
BEGIN
    IF (SELECT count(*) FROM ledger_entries WHERE journal_id = NEW.id) < 2 THEN
        RAISE EXCEPTION 'Journal % has fewer than two entries', NEW.id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER journal_must_have_entries
    AFTER INSERT ON journals
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_journal_has_entries();
