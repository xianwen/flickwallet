ALTER TABLE wallets ADD COLUMN name_auto INTEGER NOT NULL DEFAULT 0;

UPDATE wallets SET name_auto = 1 WHERE name_n IS NULL AND name IS NOT NULL AND account_index IS NOT NULL
    AND EXISTS (SELECT 1 FROM wallet_group g WHERE g.id = wallets.group_id AND g.name_n IS NULL
        AND wallets.name = g.name || ' ' || (wallets.account_index + 1));
