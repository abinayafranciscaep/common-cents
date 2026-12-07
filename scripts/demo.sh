#!/usr/bin/env bash
# Walks through the main Common Cents features against a running server.
# Start the server first:  docker compose up --build
# Then, in a second terminal:  bash scripts/demo.sh
#
# Needs only bash and curl (both come with macOS, Linux and Git Bash on Windows).

set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
KEY="${API_KEY:-cc_test_write_demo_key_do_not_use_in_prod}"
READ_KEY="${READ_KEY:-cc_test_read_demo_key_do_not_use_in_prod}"

step() { printf '\n\033[1;34m== %s\033[0m\n' "$1"; }
id_of() { sed -n 's/^{"id":"\([^"]*\)".*/\1/p'; }
post() { curl -s -X POST "$BASE_URL$1" -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" "${@:2}"; }
get()  { curl -s "$BASE_URL$1" -H "Authorization: Bearer $KEY"; }

step "0. Is the server up?"
curl -s "$BASE_URL/actuator/health"; echo

step "1. Create a customer"
CUSTOMER_JSON=$(post /v1/customers -d '{"display_name":"Ada Lovelace","email":"ada@example.com"}')
echo "$CUSTOMER_JSON"
CUSTOMER_ID=$(echo "$CUSTOMER_JSON" | id_of)

step "2. Create a payment intent for 19.99 USD (amounts are in cents: 1999)"
KEY1="demo-$(date +%s)-$RANDOM"
PI_JSON=$(post /v1/payment_intents -H "Idempotency-Key: $KEY1" \
  -d "{\"customer_id\":\"$CUSTOMER_ID\",\"amount\":1999,\"currency\":\"usd\"}")
echo "$PI_JSON"
PI_ID=$(echo "$PI_JSON" | id_of)

step "3. Send the SAME request again with the SAME Idempotency-Key (a network retry)"
echo "Look for 'Idempotent-Replayed: true' and the same id ($PI_ID):"
post /v1/payment_intents -H "Idempotency-Key: $KEY1" -i \
  -d "{\"customer_id\":\"$CUSTOMER_ID\",\"amount\":1999,\"currency\":\"usd\"}" | grep -iE '^(HTTP|idempotent-replayed)|"id"'

step "4. Same key, DIFFERENT amount -> rejected with 422"
post /v1/payment_intents -H "Idempotency-Key: $KEY1" \
  -d "{\"customer_id\":\"$CUSTOMER_ID\",\"amount\":5000,\"currency\":\"usd\"}"; echo

step "5. Try to capture before confirming -> 409 (the state machine says no)"
post "/v1/payment_intents/$PI_ID/capture"; echo

step "6. Confirm, then capture"
post "/v1/payment_intents/$PI_ID/confirm"; echo
post "/v1/payment_intents/$PI_ID/capture"; echo

step "7. The ledger entries for this payment (one debit, one credit, same amount)"
get "/v1/payment_intents/$PI_ID/ledger_entries"; echo

step "8. Refund it (posts the reversing entries)"
post "/v1/payment_intents/$PI_ID/refund"; echo

step "9. Reconciliation: does the whole ledger still balance?"
get /v1/ledger/reconciliation; echo

step "10. Risk rules: a 60,000.00 payment is blocked on confirm"
BIG=$(post /v1/payment_intents -d "{\"customer_id\":\"$CUSTOMER_ID\",\"amount\":6000000,\"currency\":\"usd\"}" | id_of)
post "/v1/payment_intents/$BIG/confirm"; echo

step "11. A read-only key cannot write -> 403"
curl -s -X POST "$BASE_URL/v1/customers" -H "Authorization: Bearer $READ_KEY" \
  -H "Content-Type: application/json" -d '{"display_name":"x"}'; echo

step "12. No key at all -> 401"
curl -s "$BASE_URL/v1/ledger/balances"; echo

step "13. Webhook deliveries (the sample consumer verified each signature)"
sleep 2
get "/v1/webhook_deliveries?limit=5"; echo

printf '\n\033[1;32mDone.\033[0m See the consumer logs with:  docker compose logs webhook-consumer\n'
