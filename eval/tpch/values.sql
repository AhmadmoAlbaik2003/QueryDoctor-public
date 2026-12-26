-- Picks the constants of T01 to T36 from the data, by one rule: the key with the fewest, the median and the most
-- matching rows; the lowest key when several have the same number.
CREATE TEMP TABLE picks (what text, few text, average text, many text);
CREATE FUNCTION pg_temp.pick(what text, counts text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  EXECUTE format('CREATE TEMP TABLE c AS %s', counts);
  INSERT INTO picks SELECT pick.what,
    (SELECT k || ' (' || n || ')' FROM c ORDER BY n, k LIMIT 1),
    (SELECT k || ' (' || n || ')' FROM c
      WHERE n = (SELECT percentile_disc(0.5) WITHIN GROUP (ORDER BY n) FROM c) ORDER BY k LIMIT 1),
    (SELECT k || ' (' || n || ')' FROM c ORDER BY n DESC, k LIMIT 1);
  DROP TABLE c;
END $$;
SELECT pg_temp.pick('customer', 'SELECT o_custkey AS k, count(*) AS n FROM orders GROUP BY 1');
SELECT pg_temp.pick('priority and status', 'SELECT o_orderpriority || o_orderstatus AS k, count(*) AS n FROM orders GROUP BY 1');
SELECT pg_temp.pick('part', 'SELECT l_partkey AS k, count(*) AS n FROM lineitem GROUP BY 1');
SELECT * FROM picks;
