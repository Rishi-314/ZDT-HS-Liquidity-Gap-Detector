# ZDT-HS (Zero Downtime Hot Swapping)

ZDT-HS is a Java service for running ONNX inference while loading and switching model versions at runtime. It includes a lifecycle manager that tracks in-flight requests, retires replaced models, records model and swap history, and exposes operational metrics through a live dashboard and Spring Boot Actuator.

## Features

- **Runtime model management:** Load ONNX models and switch the active version without restarting the service.
- **Tracked model lifecycle:** Monitor active inference requests and model states (`ACTIVE`, `DRAINING`, `TERMINATING`, `CLOSING`, `CLOSED`, and `QUARANTINED`).
- **Safe retirement:** A replaced model stops accepting new work. Requests already using it may be terminated; a model that does not drain before the configured deadline is quarantined rather than force-closed while still in use.
- **Persistent history:** Record model loads, closures, and swaps in a database. Unclosed entries from a previous process are marked abandoned at startup.
- **Operational visibility:** View request rates, latency, model states, memory, lifecycle counters, and recent history in the dashboard.
- **Request correlation:** Requests receive an `X-Request-Id` response header. Supply the same header to use your own correlation ID in logs and error responses.

## Technology

- Java 21
- Spring Boot 4.0.8
- ONNX Runtime 1.19.2
- Spring Boot Actuator and Micrometer
- Spring Data JPA with H2 by default; PostgreSQL is also supported

## Requirements

- JDK 21
- Maven (or use the Maven wrapper in the `ZDT-HS` project directory)
- On Windows, `jcmd` on `PATH` for Native Memory Tracking (NMT) data in the dashboard

## Build and run

The Maven project is in the `ZDT-HS` subdirectory:

```bash
cd ZDT-HS
mvn clean package
mvn spring-boot:run
```

The service listens on port `8081` by default. The application configuration loads the included `v1` and `v2` models at startup from `src/main/resources/models/`. Model paths are filesystem paths; when deploying from another working directory, configure paths that exist in that environment.

Run the tests with:

```bash
mvn test
```

## Model management API

All model-management endpoints use the `/admin/models` prefix.

| Method | Endpoint | Description |
| --- | --- | --- |
| `POST` | `/admin/models/load?versionId={id}&path={path}` | Load an ONNX model from a filesystem path into memory. |
| `POST` | `/admin/models/swap?versionId={id}` | Set a loaded, active version as current and begin retiring the previously active version. |
| `GET` | `/admin/models/current` | Return the current version ID. |
| `GET` | `/admin/models/history` | Return model load/close history, including timestamps and final states. |
| `GET` | `/admin/models/swaps` | Return the 50 most recent swaps and their correlation IDs. |

For example, from the `ZDT-HS` project directory:

```bash
curl -X POST "http://localhost:8081/admin/models/load?versionId=v1&path=src/main/resources/models/model-v1.onnx"
curl -X POST "http://localhost:8081/admin/models/swap?versionId=v1"
curl http://localhost:8081/admin/models/current
```

The target version must be loaded before swapping to it. When a swap retires a version, its in-flight inference may be interrupted. Such requests return `503 Service Unavailable` with `retry_safe: true`; clients can retry against the current version.

## Inference API

| Method | Endpoint | Description |
| --- | --- | --- |
| `POST` | `/infer` | Run inference using the current model. |
| `POST` | `/infer/slow?sleepMs={milliseconds}` | Run repeated inference for a controlled interval before returning a result; useful for observing a swap while a request is in flight. `sleepMs` defaults to `5000`. |

Both endpoints accept JSON containing the input tensor data and shape:

```json
{
  "data": [0.0, 0.0, 0.0],
  "shape": [1, 1, 28, 28]
}
```

The shape and number of values must match the selected model's input. A successful request returns the model output as a JSON float array.

## Dashboard and monitoring

- **Live dashboard:** [http://localhost:8081/dashboard.html](http://localhost:8081/dashboard.html)
- `GET /api/dashboard/state`: Current model, loaded-version states and active-request counts, JVM heap and non-heap usage, lifecycle counters, process working set, and NMT committed memory.
- `GET /api/dashboard/live`: Recent request rate, latency percentiles, in-flight count, and a ticker of recent requests.
- `GET /actuator/health`: Application and model health.
- `GET /actuator/health/liveness` and `GET /actuator/health/readiness`: Liveness and readiness probes.
- `GET /actuator/metrics` and `GET /actuator/prometheus`: Micrometer metrics and Prometheus output.

The dashboard refreshes live state and request data periodically. Its controls can generate demo inference traffic, load and switch between `v1`/`v2`, and run a pinning/chaos demonstration. Memory recording uses Windows process working-set data and JVM NMT data where available; NMT requires `jcmd` and the application to be started with native memory tracking enabled. The Spring Boot Maven plugin enables NMT summary tracking when using `mvn spring-boot:run`.

## Configuration and persistence

The default configuration is in `src/main/resources/application.yml`:

- Server port: `8081`
- H2 file database: `./data/zdt-hs`
- Model drain deadline: `5000` ms
- Lifecycle watchdog interval: `500` ms
- Maximum inference input: `1,000,000` floats
- Maximum request body: `20` MiB
- Inference request timeout: `30,000` ms

The H2 console is available at [http://localhost:8081/h2-console](http://localhost:8081/h2-console) when enabled by the default configuration.

To use PostgreSQL, activate the `postgres` profile. The connection settings can be provided with `DB_URL`, `DB_USER`, and `DB_PASSWORD`:

```bash
DB_URL=jdbc:postgresql://localhost:5432/zdths \
DB_USER=zdths \
DB_PASSWORD=change-me \
mvn spring-boot:run -Dspring-boot.run.profiles=postgres
```

On Windows PowerShell, set those environment variables using `$env:DB_URL`, `$env:DB_USER`, and `$env:DB_PASSWORD` before running Maven with `-Dspring-boot.run.profiles=postgres`.
