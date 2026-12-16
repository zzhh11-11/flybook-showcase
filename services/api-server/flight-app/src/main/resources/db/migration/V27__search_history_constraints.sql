-- V27: Enforce data quality on search_history to prevent dirty routes.
-- This migration cleans invalid rows and adds NOT NULL / CHECK constraints
-- as a database-level guardrail matching SearchHistoryService validation.

-- 1. Normalize existing codes to uppercase.
UPDATE search_history
SET from_code = UPPER(from_code),
    to_code   = UPPER(to_code);

-- 2. Remove rows that violate the new quality rules (same airport / blank / null).
-- These records provide no useful route signal and were written before validation was added.
DELETE FROM search_history
WHERE from_code IS NULL
   OR to_code IS NULL
   OR from_code = ''
   OR to_code = ''
   OR from_code = to_code;

-- 3. Add NOT NULL constraints.
ALTER TABLE search_history MODIFY COLUMN from_code VARCHAR(10) NOT NULL;
ALTER TABLE search_history MODIFY COLUMN to_code   VARCHAR(10) NOT NULL;

-- 4. Add CHECK constraints to reject invalid routes at the database level.
ALTER TABLE search_history
    ADD CONSTRAINT chk_search_history_from_code_not_blank CHECK (from_code <> '');
ALTER TABLE search_history
    ADD CONSTRAINT chk_search_history_to_code_not_blank CHECK (to_code <> '');
ALTER TABLE search_history
    ADD CONSTRAINT chk_search_history_not_same_airport CHECK (from_code <> to_code);

-- 5. Add an index to speed up popular-route analytics and recent-search lookups.
CREATE INDEX idx_search_history_from_to ON search_history(from_code, to_code);
