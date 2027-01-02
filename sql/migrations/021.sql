-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')
CREATE TABLE tx_v3 (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                hash TEXT NOT NULL,
                log_index INTEGER NOT NULL DEFAULT -1,
                direction TEXT NOT NULL,
                asset TEXT NOT NULL,
                counterparty TEXT,
                amount TEXT NOT NULL,
                status TEXT NOT NULL,
                nonce INTEGER,
                raw BLOB,
                max_fee TEXT,
                max_priority TEXT,
                gas_limit INTEGER,
                block INTEGER,
                block_hash TEXT,
                fee TEXT,
                error TEXT,
                replaced_by TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                block_time INTEGER,
                unknown_checks INTEGER NOT NULL DEFAULT 0,
                unknown_ms INTEGER NOT NULL DEFAULT 0,
                unknown_at INTEGER,
                pending_fee_estimate TEXT,
                staged_below INTEGER,
                tx_sender TEXT,
                UNIQUE (wallet_id, address, hash, log_index, direction, asset)
            );

-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')
INSERT INTO tx_v3 (id, wallet_id, address, hash, log_index, direction, asset, counterparty, amount, status, nonce, raw,
                    max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at, block_time,
                    unknown_checks, unknown_ms, unknown_at, pending_fee_estimate, staged_below, tx_sender)
                SELECT id, wallet_id, address, hash, log_index, direction, asset, counterparty, amount, status, nonce, raw,
                    max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at, block_time,
                    unknown_checks, unknown_ms, unknown_at, pending_fee_estimate, staged_below, tx_sender FROM tx;

-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')
INSERT INTO sqlite_sequence (name, seq) SELECT 'tx_v3', 0
                WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'tx_v3');

-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')
UPDATE sqlite_sequence SET seq = MAX(seq, COALESCE((SELECT seq FROM sqlite_sequence WHERE name = 'tx'), 0))
                WHERE name = 'tx_v3';

-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')
DROP TABLE tx;

-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')
ALTER TABLE tx_v3 RENAME TO tx;

CREATE INDEX tx_status ON tx (wallet_id, address, status);

CREATE INDEX tx_created ON tx (wallet_id, address, created_at DESC);

CREATE INDEX tx_block ON tx (block);

CREATE INDEX tx_open ON tx (status, wallet_id, log_index);
