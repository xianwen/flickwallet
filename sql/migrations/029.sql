ALTER TABLE btc_scan ADD COLUMN receive_cursor INTEGER NOT NULL DEFAULT 0;

ALTER TABLE btc_scan ADD COLUMN receive_address TEXT;

ALTER TABLE btc_scan ADD COLUMN shown_receive TEXT NOT NULL DEFAULT '';

CREATE TABLE btc_address (
                wallet_id INTEGER NOT NULL,
                branch INTEGER NOT NULL,
                idx INTEGER NOT NULL,
                address TEXT NOT NULL,
                PRIMARY KEY (wallet_id, branch, idx)
            );

CREATE INDEX btc_address_by_address ON btc_address (address);

CREATE VIEW IF NOT EXISTS btc_own AS SELECT wallet_id, address FROM btc_address UNION SELECT id, btc_address FROM wallets WHERE btc_address IS NOT NULL;
