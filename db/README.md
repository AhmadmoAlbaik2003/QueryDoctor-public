# Test database

PostgreSQL 18 with HypoPG 1.4.6. Needs Docker Desktop. From this folder:

```powershell
Copy-Item .env.example .env
docker compose up -d --build --wait
Get-Content check-hypopg.sql | docker exec -i querydoctor-db psql -U qd_reader -d qd_small
```

| Database | Orders | HypoPG |
|---|---|---|
| `qd_small` | 100,000 | yes |
| `qd_large` | 1,000,000 | yes |
| `qd_plain` | 100,000 | no, to test the fallback |

Connect on `localhost:5433` as `qd_reader`, which is read-only.

## Benchmark database

`qd_bench` (1,000,000 orders, HypoPG) is for real-index measurements (E3, FR-10). It is owned by
`qd_bench` (password `QD_BENCH_PASSWORD` from `.env`) and marked with the comment
`querydoctor-benchmark:local`, so the engine accepts it with `--benchmark local`. The engine refuses
any database without this mark, a user that does not own it, and a superuser.

On a volume created before the benchmark database existed, add it once (about a minute):

```powershell
docker compose up -d --wait
docker exec querydoctor-db bash /querydoctor/create-benchmark.sh
```
The seed runs only when the volume is empty. To start over: `docker compose down -v`.

## Tests

`mvn test` needs no database. The integration tests start their own throwaway
copy of this image, so build it once with `docker compose build`, then run from the project folder:

```powershell
mvn verify -Pintegration
```
