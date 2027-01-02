CREATE TABLE notify_baseline (
                wallet_id INTEGER PRIMARY KEY,
                since_ms INTEGER NOT NULL,
                eth_block INTEGER
            );

CREATE TABLE notified (
                wallet_id INTEGER NOT NULL,
                key TEXT NOT NULL,
                block INTEGER,
                at INTEGER NOT NULL,
                PRIMARY KEY (wallet_id, key)
            );
