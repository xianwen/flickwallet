CREATE TABLE wallet_group (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL DEFAULT 'phrase',
                name TEXT NOT NULL,
                phrase_id TEXT,
                position INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            );

CREATE UNIQUE INDEX wallet_group_phrase ON wallet_group (phrase_id COLLATE NOCASE);

ALTER TABLE wallets ADD COLUMN group_id INTEGER;

ALTER TABLE wallets ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0;

ALTER TABLE wallets ADD COLUMN key_mismatch INTEGER NOT NULL DEFAULT 0;

CREATE TABLE account_key (
                group_id INTEGER NOT NULL,
                account_index INTEGER NOT NULL,
                chain TEXT NOT NULL,
                pub TEXT,
                address TEXT NOT NULL,
                PRIMARY KEY (group_id, account_index, chain)
            );

CREATE TABLE vault (
                id INTEGER PRIMARY KEY,
                group_id INTEGER NOT NULL
            );

ALTER TABLE btc_scan ADD COLUMN probe_first INTEGER NOT NULL DEFAULT 0;
