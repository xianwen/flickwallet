CREATE TABLE asset_pref (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                mode TEXT NOT NULL,
                custom_order TEXT,
                hidden TEXT
            );
