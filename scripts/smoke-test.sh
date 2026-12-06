#!/usr/bin/env bash
# End-to-end smoke test against a running stack (docker compose up -d --build).
# Walks the main flow: register + login -> upload -> async analysis -> request email + social drafts (async
# generation) -> one edit -> approve -> delivery -> audit trail, while a Server-Sent Events stream records the status
# changes. Security checks (Phase 5): 401 without a token, refresh rotation + reuse detection, another user gets 404,
# disguised uploads are rejected, admin-only endpoints, logout.
# Documents (UPLOADED -> PROCESSING -> READY) and communications
# (REQUESTED -> GENERATING -> DRAFT -> APPROVED -> SENDING -> SENT | FAILED) have separate lifecycles.
# Requires: curl, python3. Usage: scripts/smoke-test.sh [API_BASE_URL] [MANAGEMENT_BASE_URL]
# Admin checks use DOCPILOT_BOOTSTRAP_ADMIN_EMAIL/_PASSWORD from the environment or the repository's .env.
set -euo pipefail

API="${1:-http://localhost:8080}"
MAILPIT="${MAILPIT_URL:-http://localhost:8025}"
MGMT="${2:-http://localhost:8090}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PASS=0
FAIL=0

ok()   { echo "  [PASS] $*"; PASS=$((PASS + 1)); }
bad()  { echo "  [FAIL] $*"; FAIL=$((FAIL + 1)); }
step() { echo; echo "== $*"; }

# Reads a field from JSON on stdin: json <field>   (prints "null" if missing or not JSON)
json() {
  python3 -c 'import sys, json
try:
    v = json.load(sys.stdin).get(sys.argv[1])
    print("null" if v is None else v)
except Exception:
    print("null")' "$1"
}

# Reads a dotted path from JSON on stdin: jpath a.b.0.c   (prints "null" if missing)
jpath() {
  python3 -c 'import sys, json
try:
    v = json.load(sys.stdin)
    for part in sys.argv[1].split("."):
        v = v[int(part)] if isinstance(v, list) else v.get(part)
    print("null" if v is None else v)
except Exception:
    print("null")' "$1"
}

# Polls a URL until the given JSON field has the expected value (or times out).
wait_for() {
  local url="$1" field="$2" expected="$3" timeout="${4:-60}" value=""
  for _ in $(seq 1 "$timeout"); do
    value=$(curl -s -H "Authorization: Bearer $TOKEN" "$url" | json "$field")
    if [[ "$value" == "$expected" ]]; then echo "$value"; return 0; fi
    sleep 1
  done
  echo "$value"
  return 1
}

step "Health"
STATUS=$(curl -s "$MGMT/actuator/health" | json status)
[[ "$STATUS" == "UP" ]] && ok "API health is UP (management port)" || bad "API health is $STATUS"
CODE=$(curl -s -o /dev/null -w '%{http_code}' "$API/actuator/prometheus")
[[ "$CODE" == "401" ]] && ok "metrics are not public on the application port" || bad "public /actuator/prometheus returned $CODE"

TMP=$(mktemp -d)
RUN=$(date +%s)-$RANDOM
EMAIL_A="smoke-a-$RUN@docpilot.test"
EMAIL_B="smoke-b-$RUN@docpilot.test"
PASSWORD="smoke-password-$RUN"

# login <email> <password> <cookie-jar>: prints the access token
login() {
  curl -s -c "$3" -X POST "$API/api/v1/auth/login" -H "Content-Type: application/json" \
    -d "{\"email\":\"$1\",\"password\":\"$2\"}" | json accessToken
}

step "Authentication"
CODE=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/v1/documents")
[[ "$CODE" == "401" ]] && ok "no token -> 401" || bad "unauthenticated request returned $CODE"
for E in "$EMAIL_A" "$EMAIL_B"; do
  CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/v1/auth/register" -H "Content-Type: application/json" \
    -d "{\"email\":\"$E\",\"password\":\"$PASSWORD\"}")
  [[ "$CODE" == "201" ]] && ok "registered $E" || { bad "register $E returned $CODE"; exit 1; }
done
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/v1/auth/login" -H "Content-Type: application/json" \
  -d "{\"email\":\"$EMAIL_A\",\"password\":\"wrong-password-123\"}")
[[ "$CODE" == "401" ]] && ok "wrong password -> 401" || bad "wrong password returned $CODE"

TOKEN=$(login "$EMAIL_A" "$PASSWORD" "$TMP/jar-a")
[[ -n "$TOKEN" && "$TOKEN" != "null" ]] && ok "access token issued" || { bad "login failed"; exit 1; }
grep -q "#HttpOnly_.*docpilot_refresh" "$TMP/jar-a" && ok "refresh token set as HttpOnly cookie" || bad "no HttpOnly refresh cookie"
TOKEN_B=$(login "$EMAIL_B" "$PASSWORD" "$TMP/jar-b")
ME=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/auth/me" | json email)
[[ "$ME" == "$EMAIL_A" ]] && ok "/auth/me returns the caller" || bad "/auth/me returned $ME"

step "Refresh rotation (separate session)"
login "$EMAIL_A" "$PASSWORD" "$TMP/jar-r1" > /dev/null
cp "$TMP/jar-r1" "$TMP/jar-r1-stolen"
NEW=$(curl -s -b "$TMP/jar-r1" -c "$TMP/jar-r1" -X POST "$API/api/v1/auth/refresh" | json accessToken)
[[ -n "$NEW" && "$NEW" != "null" ]] && ok "refresh issues a new access token" || bad "refresh failed"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -b "$TMP/jar-r1-stolen" -X POST "$API/api/v1/auth/refresh")
[[ "$CODE" == "401" ]] && ok "reusing a rotated refresh token -> 401" || bad "reused refresh token returned $CODE"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -b "$TMP/jar-r1" -X POST "$API/api/v1/auth/refresh")
[[ "$CODE" == "401" ]] && ok "reuse revoked the whole session" || bad "session still valid after reuse ($CODE)"

step "Upload"
cat > "$TMP/product-launch.txt" <<'EOF'
DocPilot 1.0 has officially launched across enterprise environments.
Key capabilities include multi-channel AI generation, Kafka-driven reliability,
pgvector semantic grounding, and full OpenTelemetry distributed tracing.
Key fact: adoption grew 42% in the pilot quarter.
EOF
DOC_ID=$(curl -s -X POST "$API/api/v1/documents" -H "Authorization: Bearer $TOKEN" \
  -F "file=@$TMP/product-launch.txt" | json id)
[[ -n "$DOC_ID" && "$DOC_ID" != "null" ]] && ok "document uploaded ($DOC_ID)" || { bad "upload failed"; exit 1; }
printf 'MZ\x90\x00\x03\x00\x00\x00\x04\x00\x00\x00\xff\xff\x00\x00' > "$TMP/invoice.pdf"
head -c 512 /dev/zero >> "$TMP/invoice.pdf"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/v1/documents" -H "Authorization: Bearer $TOKEN" \
  -F "file=@$TMP/invoice.pdf;type=application/pdf")
[[ "$CODE" == "415" ]] && ok "executable disguised as PDF -> 415" || bad "disguised upload returned $CODE"

step "Asynchronous analysis (outbox -> Kafka -> worker)"
if S=$(wait_for "$API/api/v1/documents/$DOC_ID" status READY 90); then ok "document READY"; else bad "document status $S"; exit 1; fi
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents/00000000-0000-0000-0000-000000000000")
[[ "$CODE" == "404" ]] && ok "unknown document returns 404" || bad "unknown document returned $CODE"

ANALYSIS=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents/$DOC_ID/analysis")
PV=$(echo "$ANALYSIS" | jpath provenance.promptVersion)
[[ "$PV" == analysis.v1@* && "$(echo "$ANALYSIS" | jpath provenance.strategy)" == "SINGLE_PASS" ]] \
  && ok "analysis provenance recorded ($PV, $(echo "$ANALYSIS" | jpath provenance.model))" || bad "analysis provenance missing: $PV"

COUNT=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents?page=0&size=1" \
  | python3 -c 'import sys, json; print(len(json.load(sys.stdin)["items"]))')
[[ "$COUNT" == "1" ]] && ok "document list is paginated" || bad "document list returned $COUNT items for size=1"

step "Ownership (user B)"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN_B" "$API/api/v1/documents/$DOC_ID")
[[ "$CODE" == "404" ]] && ok "another user's document -> 404" || bad "user B got $CODE for user A's document"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $TOKEN_B" -H "Content-Type: application/json" \
  -d '{"type":"EMAIL"}' "$API/api/v1/documents/$DOC_ID/communications")
[[ "$CODE" == "404" ]] && ok "another user cannot request drafts -> 404" || bad "user B request returned $CODE"
TOTAL_B=$(curl -s -H "Authorization: Bearer $TOKEN_B" "$API/api/v1/documents" | json totalElements)
[[ "$TOTAL_B" == "0" ]] && ok "user B's list is empty" || bad "user B sees $TOTAL_B documents"

step "Live events (Server-Sent Events)"
curl -sN -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents/$DOC_ID/events" > "$TMP/events.txt" &
SSE_PID=$!
disown "$SSE_PID"
sleep 1
grep -q "event:snapshot" "$TMP/events.txt" && ok "SSE stream opened with a snapshot" || bad "no SSE snapshot"

step "Request drafts (asynchronous generation in the worker)"
EMAIL_JSON=$(curl -s -X POST "$API/api/v1/documents/$DOC_ID/communications" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"type":"EMAIL"}')
EMAIL_ID=$(echo "$EMAIL_JSON" | json id)
[[ "$(echo "$EMAIL_JSON" | json status)" == "REQUESTED" ]] && ok "email requested ($EMAIL_ID), 202" || bad "email request returned $EMAIL_JSON"
SOCIAL_ID=$(curl -s -X POST "$API/api/v1/documents/$DOC_ID/communications" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"type":"SOCIAL"}' | json id)
[[ "$SOCIAL_ID" != "null" ]] && ok "social requested ($SOCIAL_ID)" || bad "social request failed"
if S=$(wait_for "$API/api/v1/communications/$EMAIL_ID" status DRAFT 60); then ok "email draft generated"; else bad "email status $S"; fi
if S=$(wait_for "$API/api/v1/communications/$SOCIAL_ID" status DRAFT 60); then ok "social draft generated"; else bad "social status $S"; fi
EMAIL_DRAFT=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/communications/$EMAIL_ID")
[[ "$(echo "$EMAIL_DRAFT" | json subject)" != "null" ]] && ok "email subject stored separately" || bad "email has no subject"
[[ "$(echo "$EMAIL_DRAFT" | jpath citations.0.verified)" == "True" ]] \
  && ok "email draft cites a source ($(echo "$EMAIL_DRAFT" | jpath citations.0.sourceId), quote verified)" \
  || bad "email draft has no verified citation"
[[ "$(echo "$EMAIL_DRAFT" | json promptVersion)" == email.v1@* ]] && ok "email prompt version recorded" \
  || bad "email prompt version missing"

step "Single edit"
S=$(curl -s -X PATCH "$API/api/v1/communications/$EMAIL_ID" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"subject":"Smoke test subject","body":"Edited by the smoke test."}' | json editCount)
[[ "$S" == "1" ]] && ok "first edit accepted" || bad "first edit returned editCount=$S"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X PATCH "$API/api/v1/communications/$EMAIL_ID" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"body":"second edit"}')
[[ "$CODE" == "409" ]] && ok "second edit rejected (409)" || bad "second edit returned $CODE"
REVS=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/communications/$EMAIL_ID/revisions" \
  | python3 -c 'import sys, json; print(",".join(r["source"] for r in json.load(sys.stdin)))')
[[ "$REVS" == "GENERATED,USER_EDIT" ]] && ok "revisions GENERATED,USER_EDIT" || bad "revisions are $REVS"

CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $TOKEN_B" "$API/api/v1/communications/$SOCIAL_ID/approve")
[[ "$CODE" == "404" ]] && ok "another user cannot approve -> 404" || bad "user B approve returned $CODE"

step "Approve both"
for C in "$EMAIL_ID" "$SOCIAL_ID"; do
  S=$(curl -s -X POST "$API/api/v1/communications/$C/approve" -H "Authorization: Bearer $TOKEN" | json status)
  [[ "$S" == "APPROVED" ]] && ok "communication $C APPROVED" || bad "approve $C returned $S"
done

step "Delivery (worker)"
if S=$(wait_for "$API/api/v1/communications/$SOCIAL_ID" status SENT 60); then ok "social post SENT"; else bad "social status $S"; fi
SOCIAL_SENT=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/communications/$SOCIAL_ID")
[[ "$(echo "$SOCIAL_SENT" | json deliverySimulated)" == "True" && "$(echo "$SOCIAL_SENT" | json externalId)" == simulated-* ]] \
  && ok "social post labelled as simulated (X simulator, F-20)" || bad "social post not labelled: $SOCIAL_SENT"
if S=$(wait_for "$API/api/v1/communications/$EMAIL_ID" status SENT 30); then ok "email SENT (SMTP to Mailpit)"; else bad "email status $S"; fi
FOUND=0
for _ in $(seq 1 10); do
  FOUND=$(curl -s "$MAILPIT/api/v1/search?query=subject:%22Smoke%20test%20subject%22" | json messages_count)
  [[ "$FOUND" =~ ^[1-9] ]] && break
  sleep 1
done
[[ "$FOUND" =~ ^[1-9] ]] && ok "email arrived in Mailpit ($MAILPIT)" || bad "email not found in Mailpit (count: $FOUND)"

S=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents/$DOC_ID" | json status)
[[ "$S" == "READY" ]] && ok "document still READY (separate lifecycle)" || bad "document status changed to $S"

kill "$SSE_PID" 2>/dev/null || true
EVENTS=$(grep -o "^event:[a-z.-]*" "$TMP/events.txt" | sort -u | tr '\n' ' ')
echo "  SSE events: $EVENTS"
[[ "$EVENTS" == *communication.generated*communication.requested* && "$EVENTS" == *communication.approved* ]] \
  && ok "SSE streamed requested/generated/approved events" || bad "SSE events incomplete"
[[ "$EVENTS" == *communication.delivered* ]] && ok "SSE streamed the delivery" || bad "SSE missed communication.delivered"

step "Audit trail"
ACTIONS=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents/$DOC_ID/activities" \
  | python3 -c 'import sys, json; print(" -> ".join(a["action"] + "(" + a["actor"] + ")" for a in json.load(sys.stdin)))')
echo "  $ACTIONS"
[[ "$ACTIONS" == *"DOCUMENT_UPLOADED($EMAIL_A)"*"DOCUMENT_ANALYZED(system)"*"COMMUNICATION_REQUESTED($EMAIL_A)"*"COMMUNICATION_GENERATED(system)"*"COMMUNICATION_EDITED($EMAIL_A)"*"COMMUNICATION_APPROVED($EMAIL_A)"* ]] \
  && ok "audit trail contains the full lifecycle with actors" || bad "audit trail incomplete"

step "Roles"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" \
  "$API/api/v1/admin/dlq/messages?topic=document.uploaded.dlq")
[[ "$CODE" == "403" ]] && ok "USER on admin endpoint -> 403" || bad "USER on admin endpoint got $CODE"
ADMIN_EMAIL="${DOCPILOT_BOOTSTRAP_ADMIN_EMAIL:-$(grep -s '^DOCPILOT_BOOTSTRAP_ADMIN_EMAIL=' "$ROOT/.env" | cut -d= -f2- || true)}"
ADMIN_PASSWORD="${DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD:-$(grep -s '^DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD=' "$ROOT/.env" | cut -d= -f2- || true)}"
if [[ -n "$ADMIN_EMAIL" && -n "$ADMIN_PASSWORD" ]]; then
  ADMIN_TOKEN=$(login "$ADMIN_EMAIL" "$ADMIN_PASSWORD" "$TMP/jar-admin")
  CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $ADMIN_TOKEN" \
    "$API/api/v1/admin/dlq/messages?topic=document.uploaded.dlq")
  [[ "$CODE" == "200" ]] && ok "bootstrap ADMIN on admin endpoint -> 200" || bad "ADMIN on admin endpoint got $CODE"
  CALLS=$(curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "$API/api/v1/admin/ai-usage?days=1" | json totalCalls)
  [[ "$CALLS" =~ ^[1-9] ]] && ok "AI usage visible to ADMIN ($CALLS calls today)" || bad "AI usage returned $CALLS calls"
else
  echo "  [INFO] no bootstrap admin credentials found; admin check skipped"
fi

step "Logout"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -b "$TMP/jar-a" -c "$TMP/jar-a" -X POST "$API/api/v1/auth/logout")
[[ "$CODE" == "204" ]] && ok "logout -> 204" || bad "logout returned $CODE"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -b "$TMP/jar-a" -X POST "$API/api/v1/auth/refresh")
[[ "$CODE" == "401" ]] && ok "refresh after logout -> 401" || bad "refresh after logout returned $CODE"

rm -rf "$TMP"
echo
echo "Smoke test finished: $PASS passed, $FAIL failed"
[[ "$FAIL" -eq 0 ]]
