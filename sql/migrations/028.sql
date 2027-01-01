ALTER TABLE notified ADD COLUMN pending INTEGER NOT NULL DEFAULT 0;

INSERT OR IGNORE INTO notified (wallet_id, key, block, at)
                SELECT n.wallet_id, t.asset || ':' || t.hash || ':' || t.direction, n.block, n.at
                FROM notified n JOIN tx t ON t.wallet_id = n.wallet_id AND n.key = t.asset || ':' || t.hash || ':' || t.log_index;

DELETE FROM notified WHERE key NOT LIKE '%:IN' AND key NOT LIKE '%:OUT';

INSERT OR IGNORE INTO notified (wallet_id, key, block, at)
                SELECT wallet_id, asset || ':' || hash || ':OUT', block, updated_at FROM tx
                WHERE direction = 'OUT' AND status IN ('CONFIRMED', 'FINAL', 'FAILED');
