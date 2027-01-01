INSERT OR REPLACE INTO wallet_meta (wallet_id, address, key, value)
                SELECT id, COALESCE(address, ''), 'hist_recheck', '1' FROM wallets;

DELETE FROM wallet_meta WHERE key = 'hist_resolved_to';
