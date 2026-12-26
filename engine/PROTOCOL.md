# Protocol between the extension and the engine

JSON-RPC 2.0 over standard input and output, version 1. The extension starts
`java -jar querydoctor.jar --stdio`. Each message has a `Content-Length` header, as in the
Language Server Protocol, so the npm package `vscode-jsonrpc` can be used as it is.

To end the engine, close its standard input. It then cancels what is running, closes its database
sessions and exits with code 0. Exit code 1 means that a message header was unreadable.

## Requests

**`initialize`** must come first.

```json
{ "protocolVersion": 1 }
```

Result: `protocolVersion` and `engineVersion`.

**`connection/test`** opens a profile once.

```json
{ "profile": { "id": "shop", "host": "localhost", "port": 5432, "database": "shop",
               "user": "reader", "password": "...", "schema": "public" } }
```

`port`, `password`, `schema` and `rootCertificate` are optional. The last one is the path of a file
with the certificate authority of a remote server, needed only for a private authority. Result: `serverVersion`, and `hypoPgVersion` when
HypoPG is installed.

**`analysis/run`** analyzes one statement.

| Field | Meaning |
|---|---|
| `requestId` | Any text. Progress messages and the report repeat it |
| `sql` | The selected text |
| `documentVersion` | The report repeats it, so a late reply can be recognized |
| `profile` | As above |
| `parameters` | Optional, sample values for `$1`, `$2`, ...: `[{ "type": "bigint", "value": "128" }]` |
| `savedPlan` | Optional, the text of `EXPLAIN (ANALYZE, FORMAT JSON)` |
| `options` | Optional: `beamWidth` 1-16, `maxKeyColumns` 1-8, `plannerCallBudget` 0-50, `deadlineSeconds` 1-600 |

The result is the report; [ReportJson.java](src/main/java/com/querydoctor/rpc/ReportJson.java)
lists its fields. A field without a value is left out. `source` ranges are offsets into `sql`,
with the end not included.

`status` is `COMPLETED`, `PARTIAL`, `UNSUPPORTED`, `FAILED` or `CANCELLED`. All five are results
and not errors. The reason is in `problem`, in `limitations`, or in the `warnings` of a suggestion
(when only the test of that index failed).

**`benchmark/run`** builds recommended indexes as real indexes on a benchmark database and times
the statement without and with each (E3, FR-10). The fields are those of `analysis/run`, where
`profile` is the benchmark database, and:

| Field | Meaning |
|---|---|
| `benchmarkId` | Must match the database comment `querydoctor-benchmark:ID` |
| `candidates` | Optional, indexes to measure, such as `["orders (customer_id, status, created_at DESC)"]`; the table may be left out; default all recommendations. The extension sends the one that the user picked |
| `runs` | Optional, timed runs in each state, 1-200, default 30 |
| `warmups` | Optional, untimed runs in each state first, 0-20, default 3 |
| `benchmarkSeconds` | Optional, time for the whole request, 10-3600, default 600 |

Before any change the engine refuses a database without the matching mark, a user that does not
own it, a superuser and a standby; one benchmark at a time may use a database. It then analyzes
the statement there, measures each index with alternating order and drops it, also after a
failure or cancel. The result has `status`, `problem`, `analysis` (the full report from the
benchmark database), `runs`, `limitations`, `elapsedMillis` and `results`: per index the
`recommendation` at level `E3_BENCHMARKED`, `without` and `with` (`medianMillis`,
`lowerQuartileMillis`, `upperQuartileMillis`), `measuredReduction`, `costWithout`, `costWith`,
`indexUsed`, `sizeBytes`, `rows`, and `directionAgrees` when HypoPG gave a prediction.

## Notifications

- `analysis/progress` from the engine: `requestId` and `stage`, at the start of each stage: `VALIDATE`,
  `CHECK_SQL_RULES`, `CONNECT`, `READ_CATALOG`, `READ_PLAN`, `DIAGNOSE`, `GENERATE_CANDIDATES`,
  `PRUNE_CANDIDATES`, `TEST_CANDIDATES`, `RANK`, `REPORT`.
- `benchmark/progress` from the engine: `requestId`, `done` and `total` timed runs.
- `$/cancelRequest` from the extension: `id` of the JSON-RPC request. The request still gets its
  reply, normally with the status `CANCELLED`. While the engine is connecting, this can take up to
  10 seconds.

## Errors

| Code | Meaning |
|---|---|
| -32700 | The message is not valid JSON, or its header is wrong |
| -32600 | Not a JSON-RPC request, larger than 8 MiB, or its id is still in use |
| -32601 | Unknown method |
| -32602 | A field is missing or wrong; the message names it |
| -32603 | Fault in the engine |
| -32001 | `initialize` is missing |
| -32002 | The engine uses another protocol version |
| -32003 | Four requests are already running |
| -32004 | `connection/test` failed; the message tells why |

The reply to an oversized message has the id `null`, because the engine skips the message unread.
The extension must therefore check the size before sending.

Standard error is the log. It contains methods, states and times, but never SQL, names or passwords.
