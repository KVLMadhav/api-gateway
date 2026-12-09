# API Gateway

**A small Java 17 API gateway that enforces one shared per-client quota across any number of gateway instances, using PostgreSQL row locks instead of Redis.**

![Java 17](https://img.shields.io/badge/Java-17-orange) ![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-blue) ![Docker Compose](https://img.shields.io/badge/Docker-Compose-2496ED)

The gateway authenticates an API key, atomically admits the request against a five-per-minute quota, and only then forwards it to a demo product backend. Two gateways share one quota: 40 concurrent requests from one client produce exactly 5 admissions and 35 `429`s.

## Highlights

- **No overspending under concurrency.** Each admission is one transaction: `SELECT ... FOR UPDATE` on the client row, database time, bucket roll-over, increment, commit. The backend is called only after the commit.
- **Fails closed.** If PostgreSQL is down or a lock times out, the gateway returns `503`; it never bypasses the quota.
- **No plaintext keys.** Only SHA-256 key hashes are stored, protected by format and range check constraints.
- **Zero framework.** Plain `com.sun.net.httpserver`, JDBC and a bounded worker pool; the whole gateway is 8 Java files.
- **Self-checking.** `demo.Verify` is an executable integration check for validation, proxying, quota headers, concurrency, client isolation, constraints and lock timeouts.

This is a learning project, not a general-purpose production reverse proxy. The running services use only Java and PostgreSQL; Docker Compose connects them.

### Verification status

On 2026-12-09 the code on `main` was built with Maven (Java 21 runtime) and run against PostgreSQL 17; `demo.Verify` printed its final `PASS` line. That run started the jars directly rather than through `docker compose`, so the Compose file itself was not re-run then. There is no CI workflow yet.

## Architecture

```mermaid
flowchart LR
    C[API client] --> G[Java gateway]
    G -->|Admission transaction| DB[(PostgreSQL)]
    G -->|Only after committed admission| B[Java product backend]
    B -->|Product JSON| G
```

For each valid product request, the gateway:

1. Hashes the supplied API key and locks its client row with `SELECT ... FOR UPDATE`.
2. Reads database time after acquiring the lock.
3. Starts a new bucket if a later minute has begun.
4. Increments the counter if allowance remains, then commits.
5. Calls the backend only after that admission commits.

An exhausted quota returns `429` without calling the backend. Database failures return `503` rather than bypassing the quota. Backend failures consume an already committed admission.

The limit uses fixed minute buckets, not a rolling 60-second window. Calls on opposite sides of a minute boundary can therefore form a short burst.

## Run

Install Docker with Docker Compose, then run:

```sh
git clone https://github.com/KVLMadhav/api-gateway.git
cd api-gateway
docker compose up --build -d
docker compose ps
```

The first build downloads images and Maven dependencies. PostgreSQL initializes two demonstration clients:

| Client | API key | Limit |
|---|---|---|
| Alice | `demo-key-a` | 5 admissions per minute |
| Bob | `demo-key-b` | 5 admissions per minute |

These keys and the `learning-only` database password are public local-development fixtures.

```sh
curl -i http://localhost:8080/health
curl -i -H "X-API-Key: demo-key-a" http://localhost:8080/api/products
```

In Windows PowerShell, use `curl.exe` in place of `curl`.

After the first admission in a fresh bucket, expect `200`, `X-RateLimit-Limit: 5`, `X-RateLimit-Remaining: 4`, and:

```json
{"products":[{"id":1,"name":"Notebook","priceCents":500}]}
```

After five admissions in the same bucket, expect `429`, remaining quota zero, a `Retry-After` delay in seconds, and:

```json
{"error":"rate_limited","message":"Minute quota exhausted"}
```

If the first request returns `502`, wait for the backend to finish starting and check `docker compose logs backend`.

## API

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/products` | Read products after key validation and quota admission |
| GET | `/health` | Gateway process liveness; no key or quota required |
| GET | `/products` | Internal backend endpoint; no host port is published |

The product API accepts exactly one `X-API-Key` header and no query parameters or request body. Keys must contain 8-128 letters, digits, underscores, or hyphens.

Errors include `400` for malformed requests, `401` for missing/unknown keys, `404` for unknown paths, `405` for unsupported methods, `429` for quota exhaustion, `502` for backend failures, `503` for quota-database failures, and `504` for backend request timeouts.

`/health` is liveness, not dependency readiness: it can return `200` while PostgreSQL is unavailable. Quota headers are snapshots of individual admission decisions and may arrive out of order during concurrent requests.

## Verify concurrency and failure handling

With the services running and no other traffic, run:

```sh
docker compose exec gateway java -cp "app.jar:lib/*" demo.Verify
```

The verifier deliberately resets the demonstration quota rows. It checks validation, forwarding, remaining quota, 40 concurrent requests producing exactly 5 admissions and 35 rejections within one minute bucket, independent client quotas, database constraints, and lock-timeout behavior. It accounts for minute rollover during the concurrent check.

Expected final output:

```text
PASS: validation, proxying, quota headers, concurrency, client isolation, constraint and lock timeout
```

To exercise the same shared quota through two gateways:

```sh
docker compose run --rm -d --name gateway-demo-2 -p 127.0.0.1:8081:8080 gateway
docker compose exec gateway java -cp "app.jar:lib/*" demo.Verify http://gateway:8080 http://gateway-demo-2:8080
docker stop gateway-demo-2
```

The expected total remains five admissions, not five per gateway.

## Inspect data

```sh
docker compose exec db psql -U gateway -d gateway -c "SELECT client_id, request_limit, window_start, admitted FROM api_client ORDER BY client_id;"
```

There is one `api_client` row per client. A primary key identifies the client, a unique key-hash index supports authentication lookup, and check constraints protect limits, counts, hash format, and minute alignment. No request-history table or scheduled quota-reset job is needed.

## Project files

| File | Responsibility |
|---|---|
| `Main.java` | Start gateway/backend mode and configure bounded workers |
| `Config.java` | Environment configuration and JDBC timeouts |
| `GatewayHandler.java` | Public routes, validation, and quota headers |
| `GatewayService.java` | Admission coordination and backend HTTP calls |
| `RateLimitRepository.java` | Key hashing and atomic quota transactions |
| `BackendHandler.java` | Fixed demonstration product catalog |
| `Web.java` | Shared HTTP validation, response writing, and error mapping |
| `Verify.java` | Executable integration checks |
| `db/init.sql` | Schema, constraints, and demonstration clients |
| `pom.xml` | Java build and JDBC dependency |
| `Dockerfile` | Maven build stage and non-root Java runtime |
| `compose.yaml` | Database, backend, gateway, and persistent database volume |

All Java files are under `src/main/java/demo`.

## Build without Docker

With Java 17+ and Maven installed:

```sh
mvn -B -ntp package
```

This creates `target/app.jar` and `target/lib/`. It compiles but does not run `demo.Verify`; that executable requires a running database and gateway.

## Stop and reset

```sh
docker compose down
```

The database volume is retained. To deliberately erase the learning database:

```sh
docker compose down -v
```

Initialization SQL runs only on an empty database volume. Editing it does not migrate an existing database.

## Trade-offs and future improvements

Every valid admission depends on PostgreSQL. Same-client decisions serialize, and the current code opens one JDBC connection per decision. Database timeouts bound individual dependency waits; there is no single end-to-end deadline. A failed or uncertain admission commit may consume quota without producing a successful product response.

The backend returns a tiny trusted response, which the gateway buffers. General HTTP forwarding, streaming, HTTPS, key rotation, detailed request auditing, database high availability, and backend pools are not implemented. A practical next step is a bounded JDBC connection pool with measured latency comparisons while keeping the same correctness checks.
