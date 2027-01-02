CREATE TABLE address_book (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                group_id INTEGER NOT NULL,
                chain TEXT NOT NULL,
                network TEXT NOT NULL,
                address TEXT NOT NULL,
                identity TEXT NOT NULL,
                name TEXT NOT NULL,
                source TEXT NOT NULL,
                payment_key TEXT,
                proven INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );

CREATE UNIQUE INDEX address_book_identity ON address_book (group_id, chain, network, identity);
