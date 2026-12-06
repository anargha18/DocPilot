#!/usr/bin/env bash
# Local Kubernetes for DocPilot (k8s/overlays/dev, ADR-0012): creates the kind cluster "docpilot" (once), installs
# Envoy Gateway (Gateway API), KEDA and metrics-server, builds the three images as :dev and loads them into the node,
# writes k8s/overlays/dev/secrets.env with random values (once) and applies the overlay.
# Needs: docker (about 4 GB of memory for Docker; stop the Compose stack first), kind, kubectl.
# Then: make k8s-dev-forward  ->  http://localhost:8088      Remove: make kind-down
# Usage: scripts/kind-up.sh [--skip-build]
set -euo pipefail

ENVOY_GATEWAY_VERSION=v1.10.0
KEDA_VERSION=2.21.1
METRICS_SERVER_VERSION=v0.9.1
CLUSTER=docpilot

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OVERLAY="$ROOT/k8s/overlays/dev"
SKIP_BUILD=false
[[ "${1:-}" == "--skip-build" ]] && SKIP_BUILD=true

for tool in docker kind kubectl; do
  command -v "$tool" > /dev/null || { echo "Missing $tool (kind: https://kind.sigs.k8s.io/docs/user/quick-start/#installation)" >&2; exit 1; }
done

step() { echo; echo "== $*"; }

step "Cluster"
if kind get clusters | grep -qx "$CLUSTER"; then
  echo "kind cluster '$CLUSTER' exists"
else
  kind create cluster --config "$ROOT/k8s/kind/cluster.yaml"
fi
kubectl config use-context "kind-$CLUSTER" > /dev/null
KUBECTL=(kubectl --context "kind-$CLUSTER")

step "Envoy Gateway $ENVOY_GATEWAY_VERSION (Gateway API CRDs included)"
"${KUBECTL[@]}" apply --server-side --force-conflicts \
  -f "https://github.com/envoyproxy/gateway/releases/download/$ENVOY_GATEWAY_VERSION/install.yaml" > /dev/null
"${KUBECTL[@]}" -n envoy-gateway-system wait --for=condition=Available deployment/envoy-gateway --timeout=300s
"${KUBECTL[@]}" apply -f "$ROOT/k8s/kind/gatewayclass.yaml"

step "KEDA $KEDA_VERSION"
"${KUBECTL[@]}" apply --server-side --force-conflicts \
  -f "https://github.com/kedacore/keda/releases/download/v$KEDA_VERSION/keda-$KEDA_VERSION.yaml" > /dev/null
"${KUBECTL[@]}" -n keda wait --for=condition=Available deployment --all --timeout=300s

step "metrics-server $METRICS_SERVER_VERSION (CPU metrics for the API / web HPAs)"
"${KUBECTL[@]}" apply \
  -f "https://github.com/kubernetes-sigs/metrics-server/releases/download/$METRICS_SERVER_VERSION/components.yaml" > /dev/null
# kind's kubelets serve self-signed certificates
if ! "${KUBECTL[@]}" -n kube-system get deployment metrics-server \
    -o jsonpath='{.spec.template.spec.containers[0].args}' | grep -q kubelet-insecure-tls; then
  "${KUBECTL[@]}" -n kube-system patch deployment metrics-server --type=json \
    -p '[{"op":"add","path":"/spec/template/spec/containers/0/args/-","value":"--kubelet-insecure-tls"}]'
fi

if [[ "$SKIP_BUILD" == false ]]; then
  step "Images (docpilot-*:dev)"
  docker build -t docpilot-api:dev --build-arg APP=api "$ROOT"
  docker build -t docpilot-worker:dev --build-arg APP=worker "$ROOT"
  docker build -t docpilot-web:dev "$ROOT/web"
fi
step "Loading images into the node"
kind load docker-image --name "$CLUSTER" docpilot-api:dev docpilot-worker:dev docpilot-web:dev

step "Secrets ($OVERLAY/secrets.env)"
if [[ -e "$OVERLAY/secrets.env" ]]; then
  echo "exists; left unchanged"
else
  rand() { openssl rand -base64 "$1" | tr -d '\n/+=' | cut -c1-"$2"; }
  umask 077
  sed -e "s|^SPRING_DATASOURCE_PASSWORD=.*|SPRING_DATASOURCE_PASSWORD=$(rand 32 32)|" \
      -e "s|^DOCPILOT_STORAGE_SECRET_KEY=.*|DOCPILOT_STORAGE_SECRET_KEY=$(rand 32 40)|" \
      -e "s|^DOCPILOT_JWT_SECRET=.*|DOCPILOT_JWT_SECRET=$(rand 64 64)|" \
      -e "s|^DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD=.*|DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD=$(rand 32 24)|" \
      "$OVERLAY/secrets.env.example" > "$OVERLAY/secrets.env"
  echo "created (mode 600)"
fi

step "DocPilot (k8s/overlays/dev)"
"${KUBECTL[@]}" apply -k "$OVERLAY"
echo "Waiting for the rollout (first start: Kafka, Postgres, then the API migrates the schema, then the workers)..."
for d in docpilot-api docpilot-web docpilot-worker-analysis docpilot-worker-generation docpilot-worker-delivery; do
  "${KUBECTL[@]}" -n docpilot rollout status "deployment/$d" --timeout=600s
done
"${KUBECTL[@]}" -n docpilot wait --for=condition=Programmed gateway/docpilot --timeout=180s

echo
echo "Ready. Open the app:    make k8s-dev-forward   ->  http://localhost:8088"
echo "Admin login:            $(grep '^DOCPILOT_BOOTSTRAP_ADMIN_EMAIL=' "$OVERLAY/secrets.env" | cut -d= -f2) / DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD in $OVERLAY/secrets.env"
echo "Autoscaling:            kubectl -n docpilot get scaledobjects,hpa"
