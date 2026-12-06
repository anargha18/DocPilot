#!/usr/bin/env bash
# Renders every overlay with kustomize and validates the result against the Kubernetes and CRD schemas (KEDA,
# Gateway API, External Secrets) with kubeconform in strict mode (unknown fields fail). Used by CI and make.
# Needs: kubectl (built-in kustomize) and docker.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KUBECONFORM_IMAGE=ghcr.io/yannh/kubeconform:v0.8.0
OUT="$(mktemp -d)"
cleanup() {
  rm -rf -- "${OUT:?}"
  if [[ -n "${TEMP_SECRETS:-}" ]]; then rm -f -- "$TEMP_SECRETS"; fi
}
trap cleanup EXIT

# overlays/dev reads the git-ignored secrets.env; render with the template when there is none
if [[ ! -e "$ROOT/k8s/overlays/dev/secrets.env" ]]; then
  TEMP_SECRETS="$ROOT/k8s/overlays/dev/secrets.env"
  cp "$ROOT/k8s/overlays/dev/secrets.env.example" "$TEMP_SECRETS"
fi

for overlay in "$ROOT"/k8s/overlays/*/; do
  name="$(basename "$overlay")"
  kubectl kustomize "$overlay" > "$OUT/$name.yaml"
  echo "rendered $name: $(grep -c '^kind:' "$OUT/$name.yaml") objects"
  # No mutable image tags in what gets deployed
  if grep -nE '^\s+image: [^ ]+:latest\s*$|^\s+image: [^ :@]+\s*$' "$OUT/$name.yaml"; then
    echo "$name: images without a fixed tag" >&2
    exit 1
  fi
done

docker run --rm -v "$OUT:/manifests:ro" "$KUBECONFORM_IMAGE" -strict -summary -output text \
  -schema-location default \
  -schema-location 'https://raw.githubusercontent.com/datreeio/CRDs-catalog/main/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json' \
  /manifests
