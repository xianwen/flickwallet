ALTER TABLE wallets ADD COLUMN btc_xpub TEXT;

ALTER TABLE wallets ADD COLUMN btc_address TEXT;

CREATE TABLE btc_scan (
                wallet_id INTEGER PRIMARY KEY,
                version INTEGER NOT NULL,
                used_receive TEXT NOT NULL DEFAULT '',
                used_change TEXT NOT NULL,
                next_change INTEGER NOT NULL,
                full_scan_at INTEGER
            );
