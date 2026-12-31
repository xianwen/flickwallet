package app.flickwallet.data.store

internal object Schema {
    private const val TX_REBUILD_OWED =
        "-- skip if: SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx' " +
            "AND sql LIKE '%UNIQUE (wallet_id, address, hash, log_index, direction)%') " +
            "AND NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'tx_v3')\n"

    val MIGRATIONS: List<List<String>> = listOf(
        listOf(
            """CREATE TABLE wallet (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                account_index INTEGER,
                created_block INTEGER,
                created_at INTEGER NOT NULL
            )""",
            """CREATE TABLE account (
                idx INTEGER PRIMARY KEY,
                address TEXT NOT NULL
            )""",
            """CREATE TABLE balance (
                asset TEXT PRIMARY KEY,
                units TEXT NOT NULL,
                block INTEGER,
                read_at INTEGER NOT NULL
            )""",
            """CREATE TABLE price (
                pair TEXT PRIMARY KEY,
                answer TEXT NOT NULL,
                decimals INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                read_at INTEGER NOT NULL
            )""",
            """CREATE TABLE tx (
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
            )""",
            "CREATE INDEX tx_status ON tx (status)",
            "CREATE INDEX tx_created ON tx (created_at DESC)",
            """CREATE TABLE endpoint (
                id TEXT PRIMARY KEY,
                http_url TEXT NOT NULL,
                ws_url TEXT,
                kind TEXT NOT NULL,
                max_batch INTEGER NOT NULL,
                logs_range INTEGER NOT NULL,
                rate REAL NOT NULL,
                burst INTEGER NOT NULL,
                position INTEGER NOT NULL
            )""",
            """CREATE TABLE endpoint_health (
                endpoint_id TEXT PRIMARY KEY,
                latency_ms REAL,
                success_rate REAL,
                head_lag INTEGER,
                last_error TEXT,
                last_error_at INTEGER,
                last_ok_at INTEGER
            )""",
            """CREATE TABLE live_cursor (
                number INTEGER PRIMARY KEY,
                hash TEXT NOT NULL
            )""",
            """CREATE TABLE meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )""",
        ),
        listOf(
            """CREATE TABLE wallets (
                id INTEGER PRIMARY KEY,
                account_index INTEGER,
                address TEXT,
                created_block INTEGER,
                created_at INTEGER NOT NULL
            )""",
            """INSERT INTO wallets (id, account_index, address, created_block, created_at)
                SELECT w.id, w.account_index, a.address, w.created_block, w.created_at
                FROM wallet w LEFT JOIN account a ON a.idx = w.account_index""",
            """CREATE TABLE tx_v2 (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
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
                block_time INTEGER,
                UNIQUE (wallet_id, address, hash, log_index, direction)
            )""",
            """INSERT INTO tx_v2 (id, wallet_id, address, hash, log_index, direction, asset, counterparty, amount, status, nonce, raw,
                max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at)
                SELECT id, 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), hash, log_index, direction, asset, counterparty,
                amount, status, nonce, raw, max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at
                FROM tx""",
            "DROP TABLE tx",
            "ALTER TABLE tx_v2 RENAME TO tx",
            "CREATE INDEX tx_status ON tx (wallet_id, address, status)",
            "CREATE INDEX tx_created ON tx (wallet_id, address, created_at DESC)",
            "CREATE INDEX tx_block ON tx (block)",
            """CREATE TABLE balance_v2 (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                asset TEXT NOT NULL,
                units TEXT NOT NULL,
                block INTEGER,
                read_at INTEGER NOT NULL,
                PRIMARY KEY (wallet_id, address, asset)
            )""",
            """INSERT INTO balance_v2 (wallet_id, address, asset, units, block, read_at)
                SELECT 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), asset, units, block, read_at FROM balance""",
            "DROP TABLE balance",
            "ALTER TABLE balance_v2 RENAME TO balance",
            """CREATE TABLE wallet_meta (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                key TEXT NOT NULL,
                value TEXT NOT NULL,
                PRIMARY KEY (wallet_id, address, key)
            )""",
            """INSERT INTO wallet_meta (wallet_id, address, key, value)
                SELECT 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), key, value FROM meta
                WHERE key IN ('logs_scanned_to', 'last_checked_ms', 'rejected_settled_below') OR key LIKE 'hist!_%' ESCAPE '!'""",
            """DELETE FROM meta WHERE key IN ('logs_scanned_to', 'last_checked_ms', 'rejected_settled_below') OR key LIKE 'hist!_%' ESCAPE '!'""",
            """CREATE TABLE history_progress (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                source TEXT NOT NULL,
                stream TEXT NOT NULL,
                newest_block INTEGER,
                next_page TEXT,
                done INTEGER NOT NULL DEFAULT 0,
                oldest_time INTEGER,
                fetched INTEGER NOT NULL DEFAULT 0,
                top_block INTEGER,
                low_block INTEGER,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (wallet_id, address, source, stream)
            )""",
            """CREATE TABLE block_time (
                chain_id INTEGER NOT NULL,
                block INTEGER NOT NULL,
                time INTEGER NOT NULL,
                PRIMARY KEY (chain_id, block)
            )""",
        ),
        listOf(
            "ALTER TABLE wallets ADD COLUMN name TEXT",
            "ALTER TABLE wallets ADD COLUMN phrase_id TEXT",
            "ALTER TABLE wallets ADD COLUMN position INTEGER",
            "UPDATE wallets SET name = 'Wallet ' || id, position = id",
            "UPDATE wallets SET phrase_id = address WHERE account_index = 0",
            "CREATE UNIQUE INDEX wallets_address ON wallets (address)",
            """CREATE TABLE phrase_scan (
                phrase_id TEXT NOT NULL,
                idx INTEGER NOT NULL,
                PRIMARY KEY (phrase_id, idx)
            )""",
            """INSERT INTO wallet_meta (wallet_id, address, key, value)
                SELECT 1, COALESCE((SELECT address FROM wallets WHERE id = 1), ''), key, value FROM meta WHERE key = 'key_invalidated'""",
            "DELETE FROM meta WHERE key = 'key_invalidated'",
        ),
        listOf(
            """INSERT OR REPLACE INTO meta (key, value)
                SELECT 'next_wallet_id', CAST(COALESCE(MAX(id), 0) + 1 AS TEXT) FROM wallets""",
            "DELETE FROM tx WHERE wallet_id NOT IN (SELECT id FROM wallets)",
            "DELETE FROM balance WHERE wallet_id NOT IN (SELECT id FROM wallets)",
            "DELETE FROM history_progress WHERE wallet_id NOT IN (SELECT id FROM wallets)",
            "DELETE FROM wallet_meta WHERE wallet_id NOT IN (SELECT id FROM wallets)",
        ),
        listOf(
            """CREATE TABLE asset_sort (
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
                mode TEXT NOT NULL,
                custom_order TEXT,
                PRIMARY KEY (wallet_id, address)
            )""",
        ),
        listOf(
            "ALTER TABLE tx ADD COLUMN unknown_checks INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE tx ADD COLUMN unknown_ms INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE tx ADD COLUMN unknown_at INTEGER",
        ),
        listOf(
            """INSERT OR IGNORE INTO wallet_meta (wallet_id, address, key, value)
                SELECT wallet_id, address, 'hist_first_ok_' || stream, '1' FROM history_progress
                WHERE source = 'blockscout' AND newest_block IS NOT NULL""",
        ),
        listOf(
            "ALTER TABLE tx ADD COLUMN pending_fee_estimate TEXT",
            "UPDATE tx SET error = 'own speed-up pair' WHERE status = 'REPLACED' AND hash IN (SELECT replaced_by FROM tx WHERE replaced_by IS NOT NULL)",
        ),
        listOf(
            """INSERT OR REPLACE INTO wallet_meta (wallet_id, address, key, value)
                SELECT id, COALESCE(address, ''), 'hist_recheck', '1' FROM wallets""",
            "DELETE FROM wallet_meta WHERE key = 'hist_resolved_to'",
        ),
        listOf("ALTER TABLE tx ADD COLUMN staged_below INTEGER"),
        listOf("ALTER TABLE tx ADD COLUMN tx_sender TEXT"),
        listOf("CREATE INDEX tx_open ON tx (status, wallet_id, log_index)"),
        listOf(
            "ALTER TABLE wallets ADD COLUMN btc_xpub TEXT",
            "ALTER TABLE wallets ADD COLUMN btc_address TEXT",
            """CREATE TABLE btc_scan (
                wallet_id INTEGER PRIMARY KEY,
                version INTEGER NOT NULL,
                used_receive TEXT NOT NULL DEFAULT '',
                used_change TEXT NOT NULL,
                next_change INTEGER NOT NULL,
                full_scan_at INTEGER
            )""",
        ),
        listOf(
            """CREATE TABLE notify_baseline (
                wallet_id INTEGER PRIMARY KEY,
                since_ms INTEGER NOT NULL,
                eth_block INTEGER
            )""",
            """CREATE TABLE notified (
                wallet_id INTEGER NOT NULL,
                key TEXT NOT NULL,
                block INTEGER,
                at INTEGER NOT NULL,
                PRIMARY KEY (wallet_id, key)
            )""",
        ),
        listOf(
            """CREATE TABLE wallet_group (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL DEFAULT 'phrase',
                name TEXT NOT NULL,
                phrase_id TEXT,
                position INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            )""",
            "CREATE UNIQUE INDEX wallet_group_phrase ON wallet_group (phrase_id COLLATE NOCASE)",
            "ALTER TABLE wallets ADD COLUMN group_id INTEGER",
            "ALTER TABLE wallets ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE wallets ADD COLUMN key_mismatch INTEGER NOT NULL DEFAULT 0",
            """CREATE TABLE account_key (
                group_id INTEGER NOT NULL,
                account_index INTEGER NOT NULL,
                chain TEXT NOT NULL,
                pub TEXT,
                address TEXT NOT NULL,
                PRIMARY KEY (group_id, account_index, chain)
            )""",
            """CREATE TABLE vault (
                id INTEGER PRIMARY KEY,
                group_id INTEGER NOT NULL
            )""",
            "ALTER TABLE btc_scan ADD COLUMN probe_first INTEGER NOT NULL DEFAULT 0",
        ),
        listOf(
            "UPDATE tx SET asset = 'USDT_ETH' WHERE asset = 'USDT'",
            "UPDATE tx SET asset = 'USDC_ETH' WHERE asset = 'USDC'",
            "UPDATE balance SET asset = 'USDT_ETH' WHERE asset = 'USDT'",
            "UPDATE balance SET asset = 'USDC_ETH' WHERE asset = 'USDC'",
            """UPDATE asset_sort SET custom_order = substr(
                replace(replace(',' || custom_order || ',', ',USDT,', ',USDT_ETH,'), ',USDC,', ',USDC_ETH,'),
                2, length(replace(replace(',' || custom_order || ',', ',USDT,', ',USDT_ETH,'), ',USDC,', ',USDC_ETH,')) - 2)
                WHERE custom_order IS NOT NULL AND custom_order <> ''""",
            "UPDATE OR IGNORE meta SET key = 'display_USDT_ETH' WHERE key = 'display_USDT'",
            "UPDATE OR IGNORE meta SET key = 'display_USDC_ETH' WHERE key = 'display_USDC'",
            "UPDATE OR IGNORE notified SET key = 'USDT_ETH' || substr(key, 5) WHERE key LIKE 'USDT:%'",
            "UPDATE OR IGNORE notified SET key = 'USDC_ETH' || substr(key, 5) WHERE key LIKE 'USDC:%'",
        ),
        listOf(
            "ALTER TABLE asset_sort ADD COLUMN hidden TEXT",
            "UPDATE asset_sort SET mode = 'DEFAULT' WHERE mode = 'NAME'",
            "UPDATE asset_sort SET mode = 'BALANCE' WHERE mode = 'VALUE'",
        ),
        listOf(
            """CREATE TABLE asset_pref (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                mode TEXT NOT NULL,
                custom_order TEXT,
                hidden TEXT
            )""",
        ),
        listOf(
            "ALTER TABLE asset_pref ADD COLUMN shown TEXT",
            "ALTER TABLE asset_pref ADD COLUMN hide_small INTEGER NOT NULL DEFAULT 0",
        ),
        listOf(
            """CREATE TABLE notify_chain (
                wallet_id INTEGER NOT NULL,
                chain TEXT NOT NULL,
                since_ms INTEGER NOT NULL,
                block INTEGER,
                PRIMARY KEY (wallet_id, chain)
            )""",
            "INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms, block) SELECT wallet_id, 'ETH', since_ms, eth_block FROM notify_baseline",
            "INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms, block) SELECT wallet_id, 'BTC', since_ms, NULL FROM notify_baseline",
            """INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms, block)
                SELECT n.wallet_id, 'TRON', n.since_ms, h.top FROM notify_baseline n
                JOIN (SELECT wallet_id, MAX(block) AS top FROM (
                    SELECT wallet_id, block FROM balance WHERE asset IN ('TRX', 'USDT_TRON') AND block IS NOT NULL
                    UNION ALL SELECT wallet_id, block FROM tx WHERE asset IN ('TRX', 'USDT_TRON') AND block IS NOT NULL
                ) GROUP BY wallet_id) h ON h.wallet_id = n.wallet_id""",
        ),
        listOf(
            """${TX_REBUILD_OWED}CREATE TABLE tx_v3 (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                wallet_id INTEGER NOT NULL,
                address TEXT NOT NULL,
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
                block_time INTEGER,
                unknown_checks INTEGER NOT NULL DEFAULT 0,
                unknown_ms INTEGER NOT NULL DEFAULT 0,
                unknown_at INTEGER,
                pending_fee_estimate TEXT,
                staged_below INTEGER,
                tx_sender TEXT,
                UNIQUE (wallet_id, address, hash, log_index, direction, asset)
            )""",
            """${TX_REBUILD_OWED}INSERT INTO tx_v3 (id, wallet_id, address, hash, log_index, direction, asset, counterparty, amount, status, nonce, raw,
                    max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at, block_time,
                    unknown_checks, unknown_ms, unknown_at, pending_fee_estimate, staged_below, tx_sender)
                SELECT id, wallet_id, address, hash, log_index, direction, asset, counterparty, amount, status, nonce, raw,
                    max_fee, max_priority, gas_limit, block, block_hash, fee, error, replaced_by, created_at, updated_at, block_time,
                    unknown_checks, unknown_ms, unknown_at, pending_fee_estimate, staged_below, tx_sender FROM tx""",
            """${TX_REBUILD_OWED}INSERT INTO sqlite_sequence (name, seq) SELECT 'tx_v3', 0
                WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'tx_v3')""",
            """${TX_REBUILD_OWED}UPDATE sqlite_sequence SET seq = MAX(seq, COALESCE((SELECT seq FROM sqlite_sequence WHERE name = 'tx'), 0))
                WHERE name = 'tx_v3'""",
            "${TX_REBUILD_OWED}DROP TABLE tx",
            "${TX_REBUILD_OWED}ALTER TABLE tx_v3 RENAME TO tx",
            "CREATE INDEX tx_status ON tx (wallet_id, address, status)",
            "CREATE INDEX tx_created ON tx (wallet_id, address, created_at DESC)",
            "CREATE INDEX tx_block ON tx (block)",
            "CREATE INDEX tx_open ON tx (status, wallet_id, log_index)",
        ),
        listOf(
            "ALTER TABLE endpoint ADD COLUMN chain TEXT NOT NULL DEFAULT 'ETH'",
        ),
        listOf(
            "DELETE FROM tx WHERE asset = 'ETH' AND log_index <= -10",
            """INSERT OR REPLACE INTO wallet_meta (wallet_id, address, key, value)
                SELECT id, COALESCE(address, ''), 'hist_recheck', '1' FROM wallets""",
            "DELETE FROM wallet_meta WHERE key = 'hist_resolved_to'",
        ),
        listOf(
            "ALTER TABLE wallet_group ADD COLUMN backup_owed INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE wallet_group ADD COLUMN backup_reminded INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE wallet_group ADD COLUMN scan_owed INTEGER NOT NULL DEFAULT 0",
        ),
        listOf(
            """UPDATE wallets SET name = (
                WITH RECURSIVE n(k) AS (SELECT 1 UNION ALL SELECT k + 1 FROM n WHERE k < 10000)
                SELECT 'Account ' || k FROM n WHERE NOT EXISTS (
                    SELECT 1 FROM wallets o WHERE o.id != wallets.id
                        AND (o.group_id = wallets.group_id
                            OR (wallets.group_id IS NULL AND o.group_id IS NULL AND o.phrase_id = wallets.phrase_id COLLATE NOCASE))
                        AND LOWER(TRIM(o.name)) = 'account ' || k)
                ORDER BY k LIMIT 1)
            WHERE account_index = 0
                AND (name IS NULL OR name = '' OR (name GLOB 'Wallet [0-9]*' AND SUBSTR(name, 8) NOT GLOB '*[^0-9]*'))""",
        ),
        listOf(
            """UPDATE wallet_group SET position = (
                WITH a AS (
                    SELECT g.id, COALESCE((SELECT MIN(COALESCE(w.position, w.id)) FROM wallets w WHERE w.group_id = g.id AND w.address IS NOT NULL), g.position) AS at
                    FROM wallet_group g
                )
                SELECT r.n FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY at, id) AS n FROM a) r WHERE r.id = wallet_group.id)""",
        ),
        listOf(
            "ALTER TABLE asset_pref ADD COLUMN show_zero INTEGER NOT NULL DEFAULT 0",
        ),
        listOf(
            "ALTER TABLE notified ADD COLUMN pending INTEGER NOT NULL DEFAULT 0",
            """INSERT OR IGNORE INTO notified (wallet_id, key, block, at)
                SELECT n.wallet_id, t.asset || ':' || t.hash || ':' || t.direction, n.block, n.at
                FROM notified n JOIN tx t ON t.wallet_id = n.wallet_id AND n.key = t.asset || ':' || t.hash || ':' || t.log_index""",
            "DELETE FROM notified WHERE key NOT LIKE '%:IN' AND key NOT LIKE '%:OUT'",
            """INSERT OR IGNORE INTO notified (wallet_id, key, block, at)
                SELECT wallet_id, asset || ':' || hash || ':OUT', block, updated_at FROM tx
                WHERE direction = 'OUT' AND status IN ('CONFIRMED', 'FINAL', 'FAILED')""",
        ),
        listOf(
            "ALTER TABLE btc_scan ADD COLUMN receive_cursor INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE btc_scan ADD COLUMN receive_address TEXT",
            "ALTER TABLE btc_scan ADD COLUMN shown_receive TEXT NOT NULL DEFAULT ''",
            """CREATE TABLE btc_address (
                wallet_id INTEGER NOT NULL,
                branch INTEGER NOT NULL,
                idx INTEGER NOT NULL,
                address TEXT NOT NULL,
                PRIMARY KEY (wallet_id, branch, idx)
            )""",
            "CREATE INDEX btc_address_by_address ON btc_address (address)",
            "CREATE VIEW IF NOT EXISTS btc_own AS SELECT wallet_id, address FROM btc_address UNION SELECT id, btc_address FROM wallets WHERE btc_address IS NOT NULL",
        ),
        listOf(
            "ALTER TABLE wallets ADD COLUMN name_n INTEGER",
            "ALTER TABLE wallet_group ADD COLUMN name_n INTEGER",
        ),
        listOf(
            """CREATE TABLE address_book (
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
            )""",
            "CREATE UNIQUE INDEX address_book_identity ON address_book (group_id, chain, network, identity)",
        ),
    )

    val VERSION: Int get() = MIGRATIONS.size
}

enum class Table { WALLET, ACCOUNT, BALANCE, PRICE, TX, ENDPOINT, LIVE_CURSOR, META, HISTORY_PROGRESS, BLOCK_TIME, WALLET_META, PHRASE_SCAN, ASSET_SORT, BTC_SCAN, NOTIFY, WALLET_GROUP, ACCOUNT_KEY, ADDRESS_BOOK }
