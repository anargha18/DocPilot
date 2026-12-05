#!/usr/bin/env bash
# End-to-end smoke test against a running stack (docker compose up -d --build).
# Walks the main flow: login -> upload -> async analysis -> request email + social drafts (async generation) ->
# one edit -> approve -> delivery -> audit trail, while a Server-Sent Events stream records the status changes.
# Documents (UPLOADED -> PROCESSING -> READY) and communications
# (REQUESTED -> GENERATING -> DRAFT -> APPROVED -> SENDING -> SENT | FAILED) have separate lifecycles.
# Requires: curl, python3. Usage: scripts/smoke-test.sh [API_BASE_URL]
set -euo pipefail

API="${1:-http://localhost:8080}"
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
STATUS=$(curl -s "$API/actuator/health" | json status)
[[ "$STATUS" == "UP" ]] && ok "API health is UP" || bad "API health is $STATUS"

step "Login"
TOKEN=$(curl -s -X POST "$API/api/v1/auth/login" -H "Content-Type: application/json" \
  -d '{"username":"user","password":"password"}' | json token)
[[ -n "$TOKEN" && "$TOKEN" != "null" ]] && ok "JWT issued" || { bad "login failed"; exit 1; }

step "Upload"
TMP=$(mktemp -d)
cat > "$TMP/product-launch.txt" <<'EOF'
DocPilot 1.0 has officially launched across enterprise environments.
Key capabilities include multi-channel AI generation, Kafka-driven reliability,
pgvector semantic grounding, and full OpenTelemetry distributed tracing.
Key fact: adoption grew 42% in the pilot quarter.
EOF
DOC_ID=$(curl -s -X POST "$API/api/v1/documents" -H "Authorization: Bearer $TOKEN" \
  -F "file=@$TMP/product-launch.txt" | json id)
[[ -n "$DOC_ID" && "$DOC_ID" != "null" ]] && ok "document uploaded ($DOC_ID)" || { bad "upload failed"; exit 1; }

step "Asynchronous analysis (outbox -> Kafka -> worker)"
if S=$(wait_for "$API/api/v1/documents/$DOC_ID" status READY 90); then ok "document READY"; else bad "document status $S"; exit 1; fi
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents/00000000-0000-0000-0000-000000000000")
[[ "$CODE" == "404" ]] && ok "unknown document returns 404" || bad "unknown document returned $CODE"

COUNT=$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/documents?page=0&size=1" \
  | python3 -c 'import sys, json; print(len(json.load(sys.stdin)["items"]))')
[[ "$COUNT" == "1" ]] && ok "document list is paginated" || bad "document list returned $COUNT items for size=1"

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
[[ "$(curl -s -H "Authorization: Bearer $TOKEN" "$API/api/v1/communications/$EMAIL_ID" | json subject)" != "null" ]] \
  && ok "email subject stored separately" || bad "email has no subject"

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

step "Approve both"
for C in "$EMAIL_ID" "$SOCIAL_ID"; do
  S=$(curl -s -X POST "$API/api/v1/communications/$C/approve" -H "Authorization: Bearer $TOKEN" | json status)
  [[ "$S" == "APPROVED" ]] && ok "communication $C APPROVED" || bad "approve $C returned $S"
done

step "Delivery (worker)"
if S=$(wait_for "$API/api/v1/communications/$SOCIAL_ID" status SENT 60); then ok "social post SENT"; else bad "social status $S"; fi
EMAIL_STATUS=$(wait_for "$API/api/v1/communications/$EMAIL_ID" status SENT 30 || true)
if [[ "$EMAIL_STATUS" == "SENT" ]]; then
  ok "email SENT"
else
  echo "  [INFO] email status is $EMAIL_STATUS (expected while Compose has no SMTP server, finding F-20)"
fi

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
[[ "$ACTIONS" == *DOCUMENT_UPLOADED\(user\)*DOCUMENT_ANALYZED\(system\)*COMMUNICATION_REQUESTED\(user\)*COMMUNICATION_GENERATED\(system\)*COMMUNICATION_EDITED\(user\)*COMMUNICATION_APPROVED\(user\)* ]] \
  && ok "audit trail contains the full lifecycle with actors" || bad "audit trail incomplete"

rm -rf "$TMP"
echo
echo "Smoke test finished: $PASS passed, $FAIL failed"
[[ "$FAIL" -eq 0 ]]
