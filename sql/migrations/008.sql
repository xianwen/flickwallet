ALTER TABLE tx ADD COLUMN pending_fee_estimate TEXT;

UPDATE tx SET error = 'own speed-up pair' WHERE status = 'REPLACED' AND hash IN (SELECT replaced_by FROM tx WHERE replaced_by IS NOT NULL);
