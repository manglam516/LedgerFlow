"""Verify the optional monitoring stack against a disposable LedgerFlow instance."""

import base64
from http.client import HTTPConnection
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import quote
from urllib.request import Request, urlopen
from uuid import UUID, uuid4

from verify_reliability import ROOT, concurrent, free_port, isolated_stack, payment, require, run, until


def http(url, authorization=None, body=None, headers=None):
    request_headers = dict(headers or {})
    if authorization:
        request_headers["Authorization"] = authorization
    req = Request(url, data=body, headers=request_headers)
    try:
        with urlopen(req, timeout=10) as res:
            return res.status, res.headers, res.read()
    except HTTPError as error:
        with error:
            return error.code, error.headers, error.read()
    except (OSError, URLError):
        return 0, {}, b""


def check_metrics(prometheus, grafana, basic, expected):
    def samples(base, query, auth=None):
        status, _, body = http(f"{base}/api/v1/query?query={quote(query)}", auth)
        return json.loads(body)["data"]["result"] if status == 200 else []

    def matches(base, query, value, auth=None):
        rows = samples(base, query, auth)
        return bool(rows) and (value is None or float(rows[0]["value"][1]) == value)

    grafana_proxy = grafana + "/api/datasources/proxy/uid/ledgerflow-prometheus"
    for query, value in expected.items():
        until(lambda: matches(prometheus, query, value), f"Prometheus sample missing or incorrect: {query}", timeout=25)
        require(matches(grafana_proxy, query, value, basic), f"Grafana returned incorrect samples for {query}")
    status, _, body = http(grafana + "/api/dashboards/uid/ledgerflow-overview", basic)
    require(status == 200 and len(json.loads(body)["dashboard"]["panels"]) == 9, "Provisioned dashboard is missing")
    print("Prometheus and Grafana returned the expected HTTP, JVM, pool and business samples.", flush=True)


def verify_dashboard(url, password):
    # Verify the real dashboard as a logged-in viewer. Keep credentials out of command arguments.
    code = """
const { chromium } = require('@playwright/test');
(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    await page.goto(process.env.MONITORING_GRAFANA + '/login');
    await page.locator('input[name="user"]').fill('admin');
    await page.locator('input[name="password"]').fill(process.env.MONITORING_PASSWORD);
    await page.getByRole('button', { name: 'Log in' }).click();
    await page.waitForURL(url => !url.pathname.startsWith('/login'));
    await page.goto(process.env.MONITORING_GRAFANA + '/d/ledgerflow-overview/ledgerflow-overview');
    await page.getByText('Committed payments', { exact: true }).first().waitFor();
    await page.getByText('Scrape status', { exact: true }).first().waitFor();
    await page.locator('canvas').first().waitFor();
    await page.screenshot({ path: '../target/monitoring-dashboard.png', fullPage: true });
  } finally {
    await browser.close();
  }
})().catch(() => { process.exitCode = 1; console.error('Grafana browser rendering failed'); });
"""
    env = dict(os.environ, MONITORING_GRAFANA=url, MONITORING_PASSWORD=password)
    subprocess.run(["node", "-"], cwd=ROOT / "frontend", input=code, text=True, env=env, check=True)
    print("Chromium logged into Grafana and rendered the provisioned dashboard.", flush=True)


def verify_application(stack, app, token):
    require(http(app + "/actuator/prometheus")[0] == 403, "Unauthenticated scrape was allowed")
    require(http(app + "/actuator/prometheus", "Bearer wrong-fixture-token")[0] == 403, "Invalid scrape was allowed")
    for path in ("env", "metrics", "health", "beans"):
        require(http(app + f"/actuator/{path}", "Bearer " + token)[0] == 403, "Unexpected exposed Actuator path")
    require(http(app + "/api/v1/users/me", "Bearer " + token)[0] == 401,
            "Scrape credential accessed the wallet API")
    for group in ("liveness", "readiness"):
        code, _, body = http(app + f"/actuator/health/{group}")
        require(code == 200 and json.loads(body) == {"status": "UP"}, "Probe was not status-only")
    run("docker", "stop", "--time", "3", stack.container)
    try:
        require(http(app + "/actuator/health/liveness")[0] == 200, "Liveness depended on PostgreSQL")
        require(http(app + "/actuator/health/readiness")[0] == 503, "Readiness ignored PostgreSQL outage")
    finally:
        run("docker", "start", stack.container)
    stack.wait_db()
    until(lambda: http(app + "/actuator/health/readiness")[0] == 200, "Readiness failed to recover")

    connection = HTTPConnection("127.0.0.1", stack.backend_port, timeout=10)
    try:
        connection.request("POST", "/api/v1/auth/register", iter([b"x" * 4096, b"x" * 4097]),
                           headers={"Content-Type": "application/json"}, encode_chunked=True)
        response = connection.getresponse()
        require(response.status == 413, "Oversized chunked request was not rejected")
        response.read()
    finally:
        connection.close()
    require(stack.db("SELECT count(*) FROM users") == "0", "Oversized request created a user")

    payer = stack.account("monitoring-payer")
    admin = stack.account("monitoring-admin", admin=True)
    key = "monitoring-" + uuid4().hex
    payload = b'{"amountPaise":7,"currency":"INR"}'

    def submit():
        return http(app + "/api/v1/top-ups", "Bearer " + payer.token, payload,
                    {"Content-Type": "application/json", "Idempotency-Key": key})
    calls, _ = concurrent([submit] * 8)
    responses = [response for response, _ in calls]
    allowed = [body for status, _, body in responses if status == 201]
    rejected = [headers for status, headers, _ in responses if status == 429]
    require(len(allowed) == 2 and allowed[0] == allowed[1] and len(rejected) == 6,
            "Concurrent payment budget or byte-identical response was wrong")
    retry_after = max(int(headers["Retry-After"]) for headers in rejected)
    require(1 <= retry_after <= 3, "Invalid Retry-After")
    time.sleep(retry_after)
    status, _, body = submit()
    require(status == 201 and body == allowed[0], "Retry did not replay the original receipt after expiry")
    payment(stack, payer, 8, key).expect(409)
    reference = json.loads(body)["transactionReference"]
    stack.http(f"/transactions/{reference}/reverse", token=admin.token,
               key="monitoring-reverse", method="POST").expect(201)
    headers = {"X-Request-Id": "UNTRUSTED_REQUEST_ID", "Content-Type": "application/json"}
    status, resp, _ = http(app + "/api/v1/admin/reconciliation", "Bearer " + admin.token, headers=headers)
    require(status == 200, "Admin reconciliation failed")
    request_id = str(UUID(resp["X-Request-Id"]))
    status, resp, _ = http(app + "/api/v1/auth/login", body=b'{"email":"unknown@example.test","password":"audit-password-marker"}',
                           headers={**headers, "X-LedgerFlow-Session": "1"})
    require(status == 401, "Invalid login was not rejected")
    denied_id = str(UUID(resp["X-Request-Id"]))
    require(request_id != denied_id, "Correlation ID was reused")
    payment(stack, admin, 5, "monitoring-admin-funding").expect(201)
    time.sleep(3)  # The administrator has used the two allowed operations in its current window.
    payment(stack, admin, 2, "monitoring-transfer", payer).expect(201)
    stack.assert_ledger({payer.wallet: 2, admin.wallet: 3}, 4)
    stack.audit()
    return payer, admin, key, request_id, denied_id


def main():
    token, password = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
    log_path = ROOT / "target/reliability-app.log"
    offset = log_path.stat().st_size if log_path.exists() else 0
    with tempfile.TemporaryDirectory(prefix="ledgerflow-monitoring-") as temp, isolated_stack(
            app_settings={"METRICS_TOKEN": token, "RATE_PAYMENT": "2", "RATE_WINDOW": "PT3S"}) as stack:
        app = f"http://127.0.0.1:{stack.backend_port}"
        payer, admin, key, request_id, denied_id = verify_application(stack, app, token)
        folder = Path(temp)
        for filename, value in {"token": token, "password": password}.items():
            (folder / filename).write_text(value)
            # The private temporary directory protects the files on the host. Mounts use nonroot service users.
            (folder / filename).chmod(0o444)
        config = (ROOT / "monitoring/prometheus.yml").read_text().replace(":8080", f":{stack.backend_port}")
        (folder / "prometheus.yml").write_text(config)
        prom_port, graf_port = free_port(), free_port()
        while graf_port == prom_port:
            graf_port = free_port()
        prometheus, grafana = f"http://127.0.0.1:{prom_port}", f"http://127.0.0.1:{graf_port}"
        env = dict(os.environ, METRICS_TOKEN_FILE=str(folder / "token"), GRAFANA_PASSWORD_FILE=str(folder / "password"),
                   PROMETHEUS_CONFIG=str(folder / "prometheus.yml"), PROMETHEUS_PORT=str(prom_port),
                   GRAFANA_PORT=str(graf_port))
        compose = ["docker", "compose", "-p", "ledgerflow-monitoring-" + uuid4().hex[:12],
                   "-f", str(ROOT / "monitoring/compose.yaml")]
        try:
            subprocess.run([*compose, "up", "-d"], env=env, check=True)
            basic = "Basic " + base64.b64encode(("admin:" + password).encode()).decode()
            until(lambda: http(grafana + "/api/health")[0] == 200, "Grafana did not start")
            check_metrics(prometheus, grafana, basic, {
                'up{job="ledgerflow"}': 1,
                'sum(jvm_memory_used_bytes{area="heap"})': None,
                'hikaricp_connections_active': None,
                'hikaricp_connections_max': 10,
                'sum(http_server_requests_seconds_count{uri="/api/v1/top-ups",status="201"})': 4,
                'ledgerflow_payment_committed_total{type="TOP_UP"}': 2,
                'ledgerflow_payment_committed_total{type="TRANSFER"}': 1,
                'ledgerflow_payment_committed_total{type="REVERSAL"}': 1,
                'ledgerflow_idempotency_requests_total{outcome="replay"}': 2,
                'ledgerflow_idempotency_requests_total{outcome="conflict"}': 1,
                'ledgerflow_reconciliation_discrepancies_count': 1,
                'ledgerflow_reconciliation_discrepancies_sum': 0,
                'ledgerflow_security_rate_limited_total{scope="payment"}': 6,
            })
            code, _, metrics = http(app + "/actuator/prometheus", "Bearer " + token)
            require(code == 200, "Authenticated metric route was not available")
            for value in (payer.user, admin.user, payer.wallet, admin.wallet, request_id, key, token, payer.token):
                require(value.encode() not in metrics, "Sensitive or high-cardinality value leaked into metrics")
            require(not re.search(rb'\b(?:actor_id|request_id|wallet_id|idempotency_key)=', metrics), "Dynamic metric label detected")
            verify_dashboard(grafana, password)
        finally:
            subprocess.run([*compose, "down", "-v"], env=env, check=True)

        raw = log_path.read_bytes()[offset:].decode()
        for value in (token, password, stack.password, stack.signing_key, payer.token, admin.token, key,
                      "audit-password-marker", "unknown@example.test", "UNTRUSTED_REQUEST_ID",
                      "ledgerflow-local-fixture"):
            require(value not in raw, "Sensitive fixture value found in application logs")
        entries = [json.loads(line) for line in raw.splitlines() if line.startswith("{")]
        for request_id, action, code in ((request_id, "admin_read", 200), (denied_id, "login", 401)):
            matched = [entry for entry in entries if entry.get("request_id") == request_id
                       and entry.get("event") == "security_audit" and entry.get("action") == action
                       and entry.get("http_status") == code]
            require(len(matched) == 1, f"Missing correlated audit event for {action}")
            if action == "admin_read":
                require(matched[0].get("actor_id") == admin.user, "Admin audit actor mismatch")
        require(any(entry.get("action") == "admin_reverse" and entry.get("http_status") == 201
                    and entry.get("actor_id") == admin.user for entry in entries), "Missing reversal audit event")
        print("Concurrent throttling, exact recovery, health transitions, correlated audit and secret checks passed.")


if __name__ == "__main__":
    main()
