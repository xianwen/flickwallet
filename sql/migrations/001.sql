CREATE TABLE wallet (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                account_index INTEGER,
                created_block INTEGER,
                created_at INTEGER NOT NULL
            );

CREATE TABLE account (
                idx INTEGER PRIMARY KEY,
                address TEXT NOT NULL
            );

CREATE TABLE balance (
                asset TEXT PRIMARY KEY,
                units TEXT NOT NULL,
                block INTEGER,
                read_at INTEGER NOT NULL
            );

CREATE TABLE price (
                pair TEXT PRIMARY KEY,
                answer TEXT NOT NULL,
                decimals INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                read_at INTEGER NOT NULL
            );

CREATE TABLE tx (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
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
                UNIQUE (hash, log_index, direction)
            );

CREATE INDEX tx_status ON tx (status);

CREATE INDEX tx_created ON tx (created_at DESC);

CREATE TABLE endpoint (
                id TEXT PRIMARY KEY,
                http_url TEXT NOT NULL,
                ws_url TEXT,
                kind TEXT NOT NULL,
                max_batch INTEGER NOT NULL,
                logs_range INTEGER NOT NULL,
                rate REAL NOT NULL,
                burst INTEGER NOT NULL,
                position INTEGER NOT NULL
            );

CREATE TABLE endpoint_health (
                endpoint_id TEXT PRIMARY KEY,
                latency_ms REAL,
                success_rate REAL,
                head_lag INTEGER,
                last_error TEXT,
                last_error_at INTEGER,
                last_ok_at INTEGER
            );

CREATE TABLE live_cursor (
                number INTEGER PRIMARY KEY,
                hash TEXT NOT NULL
            );

CREATE TABLE meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
