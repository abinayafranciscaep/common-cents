// k6 load test for Common Cents.
// Run with Docker (no install needed):   docker compose --profile loadtest run --rm k6
//
// Each iteration does the full happy path a real integration would do:
//   create customer -> create payment intent -> confirm -> capture
// using a fresh customer each time (so the velocity risk rule does not block us)
// and a unique Idempotency-Key per write.
//
// Copy the numbers from the summary into the README ("Load test results").

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const API_KEY = __ENV.API_KEY || 'cc_test_write_demo_key_do_not_use_in_prod';

const createIntentDuration = new Trend('create_intent_duration', true);
const captureDuration = new Trend('capture_duration', true);

export const options = {
  scenarios: {
    payments: {
      executor: 'ramping-vus',
      startVUs: 1,
      stages: [
        { duration: '15s', target: 20 },
        { duration: '45s', target: 20 },
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(99)<500'],
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function headers(idempotencyKey) {
  const h = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${API_KEY}`,
  };
  if (idempotencyKey) h['Idempotency-Key'] = idempotencyKey;
  return { headers: h };
}

function uid() {
  return `${__VU}-${__ITER}-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

// Wait for the API to be up before starting (useful right after `docker compose up`).
export function setup() {
  for (let i = 0; i < 60; i++) {
    const res = http.get(`${BASE_URL}/actuator/health`);
    if (res.status === 200) return;
    sleep(2);
  }
  throw new Error('Common Cents did not become healthy');
}

export default function () {
  const customer = http.post(`${BASE_URL}/v1/customers`,
    JSON.stringify({ display_name: 'Load Test', email: 'load@example.com' }), headers(uid()));
  check(customer, { 'customer created': (r) => r.status === 201 });
  if (customer.status !== 201) return;
  const customerId = customer.json('id');

  const intent = http.post(`${BASE_URL}/v1/payment_intents`,
    JSON.stringify({ customer_id: customerId, amount: 1999, currency: 'usd' }), headers(uid()));
  createIntentDuration.add(intent.timings.duration);
  check(intent, { 'intent created': (r) => r.status === 201 });
  if (intent.status !== 201) return;
  const intentId = intent.json('id');

  const confirm = http.post(`${BASE_URL}/v1/payment_intents/${intentId}/confirm`, null, headers(uid()));
  check(confirm, { 'confirmed': (r) => r.status === 200 && r.json('status') === 'confirmed' });

  const capture = http.post(`${BASE_URL}/v1/payment_intents/${intentId}/capture`, null, headers(uid()));
  captureDuration.add(capture.timings.duration);
  check(capture, { 'captured': (r) => r.status === 200 && r.json('status') === 'captured' });
}
