CREATE TABLE notify_chain (
                wallet_id INTEGER NOT NULL,
                chain TEXT NOT NULL,
                since_ms INTEGER NOT NULL,
                block INTEGER,
                PRIMARY KEY (wallet_id, chain)
            );

INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms, block) SELECT wallet_id, 'ETH', since_ms, eth_block FROM notify_baseline;

INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms, block) SELECT wallet_id, 'BTC', since_ms, NULL FROM notify_baseline;

INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms, block)
                SELECT n.wallet_id, 'TRON', n.since_ms, h.top FROM notify_baseline n
                JOIN (SELECT wallet_id, MAX(block) AS top FROM (
                    SELECT wallet_id, block FROM balance WHERE asset IN ('TRX', 'USDT_TRON') AND block IS NOT NULL
                    UNION ALL SELECT wallet_id, block FROM tx WHERE asset IN ('TRX', 'USDT_TRON') AND block IS NOT NULL
                ) GROUP BY wallet_id) h ON h.wallet_id = n.wallet_id;
