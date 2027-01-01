CREATE TABLE wallets (
                id INTEGER PRIMARY KEY,
                account_index INTEGER,
                address TEXT,
                created_block INTEGER,
                created_at INTEGER NOT NULL
            );

INSERT INTO wallets (id, account_index, address, created_block, created_at)
                SELECT w.id, w.account_index, a.address, w.created_block, w.created_at
                FROM wallet w LEFT JOIN account a ON a.idx = w.account_index;

CREATE TABLE tx_v2 (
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
                UNIQUE (wallet_id, address, hash, log_index, direction)
            );

INSERT INTO tx_v2 (id, wallet_id, address, hash, log_index, direction, asset, counterparty, amount, status, nonce, raw,
                max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at)
                SELECT id, 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), hash, log_index, direction, asset, counterparty,
                amount, status, nonce, raw, max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at
                FROM tx;

DROP TABLE tx;

ALTER TABLE tx_v2 RENAME TO tx;

CREATE INDEX tx_status ON tx (wallet_id, address, status);

CREATE INDEX tx_created ON tx (wallet_id, address, created_at DESC);

CREATE INDEX tx_block ON tx (block);

CREATE TABLE balance_v2 (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                asset TEXT NOT NULL,
                units TEXT NOT NULL,
                block INTEGER,
                read_at INTEGER NOT NULL,
                PRIMARY KEY (wallet_id, address, asset)
            );

INSERT INTO balance_v2 (wallet_id, address, asset, units, block, read_at)
                SELECT 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), asset, units, block, read_at FROM balance;

DROP TABLE balance;

ALTER TABLE balance_v2 RENAME TO balance;

CREATE TABLE wallet_meta (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                key TEXT NOT NULL,
                value TEXT NOT NULL,
                PRIMARY KEY (wallet_id, address, key)
            );

INSERT INTO wallet_meta (wallet_id, address, key, value)
                SELECT 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), key, value FROM meta
                WHERE key IN ('logs_scanned_to', 'last_checked_ms', 'rejected_settled_below') OR key LIKE 'hist!_%' ESCAPE '!';

DELETE FROM meta WHERE key IN ('logs_scanned_to', 'last_checked_ms', 'rejected_settled_below') OR key LIKE 'hist!_%' ESCAPE '!';

CREATE TABLE history_progress (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                source TEXT NOT NULL,
                stream TEXT NOT NULL,
                newest_block INTEGER,
                next_page TEXT,
                done INTEGER NOT NULL DEFAULT 0,
                oldest_time INTEGER,
                fetched INTEGER NOT NULL DEFAULT 0,
                top_block INTEGER,
                low_block INTEGER,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (wallet_id, address, source, stream)
            );

CREATE TABLE block_time (
                chain_id INTEGER NOT NULL,
                block INTEGER NOT NULL,
                time INTEGER NOT NULL,
                PRIMARY KEY (chain_id, block)
            );
