.PHONY: help env up up-infra up-build down restart logs ps build test build-images run-api run-worker web-install web-dev web-test web-build web-e2e openapi-update evals evals-live check-db kind-up kind-down k8s-dev-apply k8s-dev-forward k8s-validate clean

help:
	@echo "DocPilot Development Commands:"
	@echo "  make env          - Create .env with random local secrets (once; never overwrites)"
	@echo "  make up           - Start full stack (web app, API, worker and all infra)"
	@echo "  make up-build     - Rebuild images and start full stack"
	@echo "  make up-infra     - Start infrastructure only (without app containers)"
	@echo "  make down         - Stop all containers"
	@echo "  make restart      - Restart containers"
	@echo "  make logs         - Tail logs of all containers"
	@echo "  make ps           - View running container status"
	@echo "  make check-db     - Verify Postgres connection and pgvector extension"
	@echo "  make build        - Build all Gradle modules"
	@echo "  make build-images - Build Docker images for the API, worker and web app"
	@echo "  make test         - Run test suite"
	@echo "  make run-api      - Run DocPilot API service locally"
	@echo "  make run-worker   - Run DocPilot Worker service locally"
	@echo "  make web-install  - Install web app dependencies (npm ci)"
	@echo "  make web-dev      - Run the web app dev server on :5173 (needs the API on :8080)"
	@echo "  make web-test     - Lint, type-check and test the web app"
	@echo "  make web-build    - Production build of the web app"
	@echo "  make web-e2e      - Playwright end-to-end flow against the running Compose stack"
	@echo "  make openapi-update - Accept an API change: refresh web/openapi.json and the generated types"
	@echo "  make evals        - AI evaluation dataset with the offline mock model (report: libs/ai/build/reports/evals)"
	@echo "  make evals-live   - The same dataset against OpenAI (needs OPENAI_API_KEY; costs money)"
	@echo "  make kind-up      - Local Kubernetes: kind cluster + Envoy Gateway + KEDA, images, k8s/overlays/dev"
	@echo "  make kind-down    - Delete the kind cluster"
	@echo "  make k8s-dev-apply - Re-apply k8s/overlays/dev to the kind cluster (no image build)"
	@echo "  make k8s-dev-forward - Open the kind deployment on http://localhost:8088"
	@echo "  make k8s-validate - Render all Kubernetes overlays and validate them against the schemas"
	@echo "  make clean        - Clean Gradle build artifacts"

env: .env

.env:
	scripts/init-env.sh

up: .env
	docker compose up -d

up-build: .env
	docker compose up -d --build

up-infra: .env
	docker compose up -d postgres kafka kafka-ui redis object-storage jaeger mailpit prometheus grafana

down:
	docker compose down

restart: down up

logs:
	docker compose logs -f

ps:
	docker compose ps

check-db:
	@echo "Checking Postgres and pgvector extension..."
	@docker compose exec postgres psql -U docpilot -d docpilot -c "SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'uuid-ossp', 'pg_trgm');"

build:
	./gradlew build

build-images:
	docker build -t docpilot-api:latest --build-arg APP=api .
	docker build -t docpilot-worker:latest --build-arg APP=worker .
	docker build -t docpilot-web:latest web

test:
	./gradlew test

run-api: .env
	./gradlew :apps:api:bootRun --args='--spring.profiles.active=local'

run-worker: .env
	./gradlew :apps:worker:bootRun --args='--spring.profiles.active=local'

web-install:
	cd web && npm ci

web-dev:
	cd web && npm run dev

web-test:
	cd web && npm run lint && npm run typecheck && npm test

web-build:
	cd web && npm run build

web-e2e:
	cd web && npm run e2e

openapi-update:
	./gradlew :apps:api:test --tests '*OpenApiContractTest' -Ddocpilot.openapi.update=true
	cd web && npm run api:types

kind-up:
	scripts/kind-up.sh

kind-down:
	kind delete cluster --name docpilot

k8s-dev-apply:
	@test -f k8s/overlays/dev/secrets.env || { echo "Run make kind-up first (it writes k8s/overlays/dev/secrets.env)"; exit 1; }
	kubectl --context kind-docpilot apply -k k8s/overlays/dev

# The Gateway's Envoy service is created by Envoy Gateway in its own namespace, labelled with the owning Gateway
k8s-dev-forward:
	kubectl --context kind-docpilot -n envoy-gateway-system port-forward \
	  $$(kubectl --context kind-docpilot -n envoy-gateway-system get service -o name \
	    -l gateway.envoyproxy.io/owning-gateway-name=docpilot,gateway.envoyproxy.io/owning-gateway-namespace=docpilot) \
	  8088:80

k8s-validate:
	scripts/k8s-validate.sh

clean:
	./gradlew clean

evals:
	./gradlew :libs:ai:evals

evals-live:
	@test -n "$$OPENAI_API_KEY" || (echo "Set OPENAI_API_KEY (and optionally OPENAI_CHAT_MODEL)"; exit 1)
	./gradlew :libs:ai:evals -Pevals.live
