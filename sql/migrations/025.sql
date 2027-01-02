UPDATE wallets SET name = (
                WITH RECURSIVE n(k) AS (SELECT 1 UNION ALL SELECT k + 1 FROM n WHERE k < 10000)
                SELECT 'Account ' || k FROM n WHERE NOT EXISTS (
                    SELECT 1 FROM wallets o WHERE o.id != wallets.id
                        AND (o.group_id = wallets.group_id
                            OR (wallets.group_id IS NULL AND o.group_id IS NULL AND o.phrase_id = wallets.phrase_id COLLATE NOCASE))
                        AND LOWER(TRIM(o.name)) = 'account ' || k)
                ORDER BY k LIMIT 1)
            WHERE account_index = 0
                AND (name IS NULL OR name = '' OR (name GLOB 'Wallet [0-9]*' AND SUBSTR(name, 8) NOT GLOB '*[^0-9]*'));
