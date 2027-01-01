CREATE TABLE asset_sort (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                mode TEXT NOT NULL,
                custom_order TEXT,
                PRIMARY KEY (wallet_id, address)
            );
