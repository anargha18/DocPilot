# Observability

How to see what DocPilot is doing: logs, metrics, traces and dashboards. Decisions: [ADR-0008](../adr/0008-async-generation-sse-modules-observation.md) (Micrometer Observation), [ADR-0011](../adr/0011-ai-pipeline-structured-grounded-measured.md) (AI cost and latency), [ADR-0012](../adr/0012-delivery-ci-kustomize-gateway-keda.md) (Kubernetes scraping, lag-based scaling). Code: `libs/observability`.

## Where to look

| Signal | Compose | Kubernetes (kind, `overlays/dev`) |
|---|---|---|
| Traces | Jaeger http://localhost:16686 | `kubectl -n docpilot port-forward svc/jaeger 16686` |
| Metrics | Prometheus http://localhost:9090 | `kubectl -n docpilot port-forward svc/prometheus 9090` |
| Dashboards | Grafana http://localhost:3000 (dashboard **DocPilot Observability**) | not deployed (use Prometheus, or point a cluster Grafana at it) |
| Logs | `docker compose logs -f docpilot-api docpilot-worker` | `kubectl -n docpilot logs -f deploy/docpilot-worker-analysis` |
| AI usage | web app → **AI usage** (admin), `GET /api/v1/admin/ai-usage` | same, through the Gateway |
| Kafka | Kafka UI http://localhost:8085 | `docpilot_kafka_consumer_lag`, `kubectl -n docpilot get scaledobjects` |

Actuator (`/actuator/health`, `/actuator/prometheus`) is on the management port: 8090 for the API, 8081 for the worker in Compose, 8090 for both in Kubernetes. It is never routed publicly (ADR-0009).

## Traces
Micrometer Observation creates the spans; OpenTelemetry exports them over OTLP/HTTP to `OTEL_EXPORTER_OTLP_ENDPOINT` (base URL, `/v1/traces` is appended). Sampling is 100 % (`management.tracing.sampling.probability`); lower it in production if trace volume costs too much.

One upload or one approval is **one trace** across both processes:

```mermaid
flowchart LR
    http["HTTP POST /api/v1/documents (API)"] --> stage1["docpilot.stage upload"]
    stage1 --> outbox["outbox row stores traceparent"]
    outbox -.->|relay, 1 s later, new thread| relay["relay span continues the stored trace"]
    relay --> produce["Kafka producer span (traceparent header)"]
    produce --> consume["Kafka consumer span (worker)"]
    consume --> stage2["docpilot.stage analysis"]
    stage2 --> ai["spring.ai chat client / gen_ai / db.vector"]
```

- The outbox would normally break the trace (the relay runs later, on another thread). `TraceContext` stores the current `traceparent` in the outbox row, and the relay opens its span as a child of it. Spring Kafka's producer/consumer observations carry it on to the worker.
- Stages (`docpilot.stage.duration`, tag `stage`): `upload`, `analysis`, `generation`, `approval`, `delivery`.
- Provider calls (`docpilot.external.call.duration`, tags `client`, `operation`): `smtp/send_email`, `x_api/post_tweet`, `x_simulator/post_tweet`. Model calls appear as Spring AI spans (`spring.ai.chat.client`, `spring.ai.advisor`, and `gen_ai` client spans when a real provider is configured), vector search as `db.vector.client.operation`.
- Find a trace: copy `traceId` from a log line, or search Jaeger by service `docpilot-api` / `docpilot-worker` and operation.

## Logs
- JSON on stdout (Logstash encoder): `timestamp`, `level`, `logger`, `thread`, `message`, `service`, plus MDC `correlationId`, `traceId`, `spanId`. In the `docker` profile (Compose, Kubernetes) stdout is the only target. Local runs also write `logs/<service>.log` (rolling, 7 days).
- `X-Correlation-Id`: the API takes it from the request or generates one, returns it, stores it on the document and every outbox row. It travels as a Kafka header and is restored in the worker's MDC, so `correlationId` finds every log line of one business flow, retries included. `traceId` covers one trace.
- No log aggregation is deployed (no Loki/ELK): the platform's log collector reads stdout.

## Metrics
Scraped from `/actuator/prometheus`. Compose: static targets (`docker/prometheus/prometheus.yml`). Kubernetes: Prometheus discovers pods annotated `prometheus.io/scrape: "true"` (port 8090), so every replica KEDA or the HPA adds is scraped and labelled with `component` and `pod`.

### DocPilot metrics (names as Prometheus shows them)
| Metric | Labels | Meaning |
|---|---|---|
| `docpilot_stage_duration_seconds_{count,sum,max}` | `stage`, `error` | Pipeline stage latency and failures |
| `docpilot_external_call_duration_seconds_{count,sum,max}` | `client`, `operation`, `error` | SMTP / X calls (circuit breaker and time limiter around them) |
| `docpilot_kafka_consumer_lag` | `group`, `topic` | Records waiting per consumer group: the lag KEDA scales on (`KafkaLagMonitor`, every 5 s) |
| `docpilot_retries_total` | `component`, `operation` | Kafka error-handler retries |
| `docpilot_dlq_messages_total` | `topic`, `dlq_topic` | Records dead-lettered after the retries |
| `docpilot_ai_calls_total` | `task`, `model`, `outcome` | Model calls (`analysis`, `analysis_section`, `analysis_merge`, `email_generation`, `social_generation`) |
| `docpilot_ai_tokens_total` | `task`, `model`, `direction` | Input / output tokens |
| `docpilot_ai_cost_usd_total` | `task`, `model` | Cost from `docpilot.ai.pricing` (only models with a price) |
| `docpilot_auth_logins_total`, `docpilot_auth_refreshes_total`, `docpilot_auth_registrations_total` | `outcome` | Sign-ins (success/failure), refreshes (`reused` = possible token theft) |
| `docpilot_ratelimit_rejected_total`, `docpilot_ratelimit_errors_total` | `rule` | 429 answers per rule; Redis errors (the limiter then fails open) |

Plus the framework's: `http_server_requests_seconds` (per endpoint and status), `spring_kafka_listener_seconds` / `spring_kafka_template_seconds`, `spring_ai_chat_client_seconds`, `db_vector_client_operation_seconds`, `gen_ai_client_*` (real provider only), JVM, Hikari, Tomcat. Counters appear after their first increment.

### Questions and queries
| Question | PromQL |
|---|---|
| Is work piling up? | `max by (group, topic) (docpilot_kafka_consumer_lag)` |
| How long does an analysis take? | `rate(docpilot_stage_duration_seconds_sum{stage="analysis"}[5m]) / rate(docpilot_stage_duration_seconds_count{stage="analysis"}[5m])` |
| Which stage fails? | `sum by (stage) (rate(docpilot_stage_duration_seconds_count{error!="none"}[5m]))` |
| Is a provider failing? | `sum by (client) (rate(docpilot_external_call_duration_seconds_count{error!="none"}[5m]))` |
| Is anything being dead-lettered? | `sum by (topic) (increase(docpilot_dlq_messages_total[1h]))` |
| What does AI cost today? | `sum by (model) (increase(docpilot_ai_cost_usd_total[1d]))` |
| API error rate | `sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m])) / sum(rate(http_server_requests_seconds_count[5m]))` |
| Stolen refresh tokens? | `increase(docpilot_auth_refreshes_total{outcome="reused"}[1h])` |

### Grafana
`docker/grafana/dashboards/docpilot-observability.json` (provisioned in Compose): pipeline totals, latency per stage (avg/max), consumer lag per topic and group, retries and DLQ counts, external call latency and errors. The AI usage view lives in the web app (from `ai_invocations`, including failed calls and cost per operation), not in Grafana.

## Health
- `/actuator/health/liveness` and `/readiness` back the Kubernetes probes. They are Spring Boot's default availability states: an instance becomes ready once it has started (the API after its Flyway migrations) and is not taken out of rotation when a dependency fails. Errors then surface as failed requests, retries and DLQ entries rather than restarts.
- `/actuator/health` (used by the Compose healthchecks: API on 8090, worker on 8081) aggregates the indicators: database, disk, object storage, Redis (API) and mail (worker). Admins see the details.

## Not covered yet
- **No alert rules.** Prometheus records but nothing pages. Good first alerts: consumer lag above threshold for 10 min with the role at max replicas, any DLQ increase, 5xx ratio > 2 %, `docpilot_auth_refreshes_total{outcome="reused"}` increasing, Redis errors (rate limiting off).
- No histograms or percentiles (only count/sum/max). Enable `management.metrics.distribution.percentiles-histogram` for the stage and HTTP timers if p95/p99 are needed.
- Grafana and the dashboard are not part of the Kubernetes overlays.
