-- A reversing journal points at the journal it undoes (FR-L2); history itself is never edited.
ALTER TABLE journals ADD COLUMN reverses_journal_id UUID REFERENCES journals (id);

ALTER TABLE journals ADD CONSTRAINT reversal_links_original
    CHECK ((kind = 'REVERSAL') = (reverses_journal_id IS NOT NULL));
