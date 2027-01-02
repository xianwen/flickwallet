ALTER TABLE wallets ADD COLUMN name TEXT;

ALTER TABLE wallets ADD COLUMN phrase_id TEXT;

ALTER TABLE wallets ADD COLUMN position INTEGER;

UPDATE wallets SET name = 'Wallet ' || id, position = id;

UPDATE wallets SET phrase_id = address WHERE account_index = 0;

CREATE UNIQUE INDEX wallets_address ON wallets (address);

CREATE TABLE phrase_scan (
                phrase_id TEXT NOT NULL,
                idx INTEGER NOT NULL,
                PRIMARY KEY (phrase_id, idx)
            );

INSERT INTO wallet_meta (wallet_id, address, key, value)
                SELECT 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), key, value FROM meta WHERE key = 'key_invalidated';

DELETE FROM meta WHERE key = 'key_invalidated';
