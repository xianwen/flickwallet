INSERT OR IGNORE INTO wallet_meta (wallet_id, address, key, value)
                SELECT wallet_id, address, 'hist_first_ok_' || stream, '1' FROM history_progress
                WHERE source = 'blockscout' AND newest_block IS NOT NULL;
