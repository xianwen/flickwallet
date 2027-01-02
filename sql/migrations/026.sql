UPDATE wallet_group SET position = (
                WITH a AS (
                    SELECT g.id, COALESCE((SELECT MIN(COALESCE(w.position, w.id)) FROM wallets w WHERE w.group_id = g.id AND w.address IS NOT NULL), g.position) AS at
                    FROM wallet_group g
                )
                SELECT r.n FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY at, id) AS n FROM a) r WHERE r.id = wallet_group.id);
