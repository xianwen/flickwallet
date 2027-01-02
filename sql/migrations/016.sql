UPDATE tx SET asset = 'USDT_ETH' WHERE asset = 'USDT';

UPDATE tx SET asset = 'USDC_ETH' WHERE asset = 'USDC';

UPDATE balance SET asset = 'USDT_ETH' WHERE asset = 'USDT';

UPDATE balance SET asset = 'USDC_ETH' WHERE asset = 'USDC';

UPDATE asset_sort SET custom_order = substr(
                replace(replace(',' || custom_order || ',', ',USDT,', ',USDT_ETH,'), ',USDC,', ',USDC_ETH,'),
                2, length(replace(replace(',' || custom_order || ',', ',USDT,', ',USDT_ETH,'), ',USDC,', ',USDC_ETH,')) - 2)
                WHERE custom_order IS NOT NULL AND custom_order <> '';

UPDATE OR IGNORE meta SET key = 'display_USDT_ETH' WHERE key = 'display_USDT';

UPDATE OR IGNORE meta SET key = 'display_USDC_ETH' WHERE key = 'display_USDC';

UPDATE OR IGNORE notified SET key = 'USDT_ETH' || substr(key, 5) WHERE key LIKE 'USDT:%';

UPDATE OR IGNORE notified SET key = 'USDC_ETH' || substr(key, 5) WHERE key LIKE 'USDC:%';
