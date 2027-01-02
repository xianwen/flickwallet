ALTER TABLE wallets ADD COLUMN watch INTEGER NOT NULL DEFAULT 0;

CREATE TABLE watch_target (
                group_id INTEGER NOT NULL,
                chain TEXT NOT NULL,
                kind TEXT NOT NULL,
                value TEXT NOT NULL,
                PRIMARY KEY (group_id, chain)
            );

CREATE UNIQUE INDEX watch_target_value ON watch_target (chain, value);
