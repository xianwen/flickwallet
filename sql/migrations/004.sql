INSERT OR REPLACE INTO meta (key, value)
                SELECT 'next_wallet_id', CAST(COALESCE(MAX(id), 0) + 1 AS TEXT) FROM wallets;

DELETE FROM tx WHERE wallet_id NOT IN (SELECT id FROM wallets);

DELETE FROM balance WHERE wallet_id NOT IN (SELECT id FROM wallets);

DELETE FROM history_progress WHERE wallet_id NOT IN (SELECT id FROM wallets);

DELETE FROM wallet_meta WHERE wallet_id NOT IN (SELECT id FROM wallets);
