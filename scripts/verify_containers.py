"""Run the existing browser and SQL checks through the exact local application images."""

import argparse
import base64
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
from urllib.parse import quote
from uuid import uuid4

from verify_monitoring import http
from verify_reliability import DB_NAME, DB_USER, ROOT, Stack, free_port, payment, require, run, until


def verify_monitoring(port, password):
    credentials = "Basic " + base64.b64encode(("admin:" + password).encode()).decode()
    base = f"http://127.0.0.1:{port}"
    query = quote('up{job="ledgerflow"}')
    url = f"{base}/api/datasources/proxy/uid/ledgerflow-prometheus/api/v1/query?query={query}"

    def scraped():
        status, _, body = http(url, credentials)
        return status == 200 and any(row["value"][1] == "1" for row in json.loads(body)["data"]["result"])

    until(scraped, "Grafana did not see a successful private scrape")
    require(http(base + "/api/dashboards/uid/ledgerflow-overview", credentials)[0] == 200,
            "Grafana dashboard was not provisioned")
    print("Grafana saw an authenticated Prometheus scrape over the private Docker network.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--browser-channel", help="For example, chrome for locally installed Google Chrome")
    parser.add_argument("--monitoring", action="store_true")
    parser.add_argument("--persistent-db", action="store_true",
                        help="Recreate PostgreSQL using a private disposable host data directory")
    args = parser.parse_args()

    stack = Stack()
    port = stack.browser_port
    stack.backend_port = port  # Exercise the API only through the published Nginx listener.
    origin = f"http://127.0.0.1:{port}"
    env = dict(os.environ, DB_NAME=DB_NAME, DB_USER=DB_USER, DB_PASSWORD=stack.password, JWT_SECRET=stack.signing_key,
               FRONTEND_PORT=str(port), LEDGERFLOW_BROWSER_ORIGIN=origin, REFRESH_COOKIE_SECURE="true",
               JWT_TTL="PT20S", LEDGERFLOW_E2E_BROWSER_PORT=str(port), LEDGERFLOW_E2E_CONTAINER_STACK="true")
    project = ["docker", "compose", "-p", f"ledgerflow-verify-{uuid4().hex[:12]}",
               "-f", "compose.stack.yaml", "-f", "compose.verify.yaml"]
    with tempfile.TemporaryDirectory(prefix="ledgerflow-stack-") as folder:
        if args.persistent_db:
            data_dir = Path(folder) / "postgres-data"
            data_dir.mkdir(mode=0o700)
            override = Path(folder) / "persistence.yaml"
            override.write_text(f"""services:
  postgres:
    user: "{os.getuid()}:{os.getgid()}"
    volumes: !override
      - type: bind
        source: {json.dumps(str(data_dir))}
        target: /var/lib/postgresql/data
""")
            project += ["-f", str(override)]
        if args.monitoring:
            project += ["-f", "monitoring/compose.stack.yaml"]
            grafana_port = stack.database_port
            grafana_password = secrets.token_urlsafe(32)
            for variable, value in (("METRICS_TOKEN_FILE", secrets.token_urlsafe(32)),
                                    ("GRAFANA_PASSWORD_FILE", grafana_password)):
                path = Path(folder) / variable.lower()
                path.write_text(value)
                path.chmod(0o444)  # Only the owner can traverse the private directory on the host.
                env[variable] = str(path)
            env["GRAFANA_PORT"] = str(grafana_port)

        def compose(*command):
            return run(*project, *command, cwd=ROOT, env=env)

        try:
            compose("pull", "postgres", *(("prometheus", "grafana") if args.monitoring else ()))
            compose("up", "-d", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "120")
            stack.container = compose("ps", "-q", "postgres")
            stack.db("CREATE EXTENSION pg_stat_statements")
            env["LEDGERFLOW_E2E_DB_CONTAINER"] = run("docker", "inspect", "--format", "{{.Id}}", stack.container)
            if args.browser_channel:
                env["LEDGERFLOW_E2E_BROWSER_CHANNEL"] = args.browser_channel
            env["LEDGERFLOW_E2E_COOKIE_SECURE"] = "true"

            status, headers, body = http(origin + "/transactions")
            require(status == 200 and b'<div id="root">' in body, "SPA deep link failed")
            require("frame-ancestors 'none'" in headers.get("Content-Security-Policy", ""), "HTML CSP missing")
            require(headers.get("X-Frame-Options") == "DENY", "HTML frame protection missing")
            require(http(origin + "/actuator/health/readiness")[0] == 404, "Nginx exposed Actuator")
            require(http(origin + "/api/v1/wallets/me")[0] == 401, "Nginx API did not preserve security")
            for service in ("backend", "frontend"):
                require(compose("exec", "-T", service, "id", "-u") not in ("", "0"), "Application runs as root")
                container = compose("ps", "-q", service)
                require(run("docker", "inspect", "--format", "{{.State.Health.Status}}", container) == "healthy",
                        "An application health probe did not pass")
                image_id = run("docker", "inspect", "--format", "{{.Image}}", container)
                image_env = run("docker", "image", "inspect", "--format", "{{json .Config.Env}}", image_id)
                history = run("docker", "history", "--no-trunc", "--format", "{{.CreatedBy}}", image_id)
                for secret in (stack.password, stack.signing_key):
                    require(secret not in image_env and secret not in history, "A runtime secret leaked into an image")
            frontend = compose("ps", "-q", "frontend")
            frontend_env = run("docker", "inspect", "--format", "{{json .Config.Env}}", frontend)
            require(all(name not in frontend_env for name in ("DB_PASSWORD=", "JWT_SECRET=", "METRICS_TOKEN=")),
                    "A backend credential was injected into Nginx")
            for service in ("backend", "postgres"):
                container = compose("ps", "-q", service)
                require(run("docker", "inspect", "--format", "{{json .HostConfig.PortBindings}}", container)
                        in ("{}", "null"), "A private service published a port")

            subprocess.run(["npm", "run", "test:e2e"], cwd=ROOT / "frontend", check=True, env=env)
            if args.monitoring:
                verify_monitoring(grafana_port, grafana_password)

            receipt_client = stack.account("container-restart-qa")
            key = "container-restart"
            initial = payment(stack, receipt_client, 7, key).expect(201)
            compose("stop", "backend")
            require("Graceful shutdown complete" in compose("logs", "--no-color", "backend"),
                    "Spring did not finish graceful shutdown")
            if args.persistent_db:
                previous_db = stack.container
                compose("up", "-d", "--no-deps", "--force-recreate", "--wait", "--wait-timeout", "120", "postgres")
                stack.container = compose("ps", "-q", "postgres")
                require(stack.container != previous_db, "PostgreSQL was not recreated")
                stack.assert_receipt(key, initial)
                print("Recreated PostgreSQL retained the receipt in its disposable data directory.", flush=True)
            compose("up", "-d", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "120", "backend")
            until(lambda: http(origin + "/api/v1/wallets/me")[0] == 401, "Nginx API did not recover")
            # The browser fixture deliberately uses a 20-second JWT. Log in again after the restart.
            login = stack.http("/auth/login", {"email": "container-restart-qa@example.test",
                                               "password": "ledgerflow-local-fixture"}).expect(200)
            auth = "Bearer " + login.data()["accessToken"]
            status, _, replay = http(origin + "/api/v1/top-ups", auth, b'{"amountPaise":7,"currency":"INR"}',
                                     {"Content-Type": "application/json", "Idempotency-Key": key})
            require(status == 201 and replay == initial.body, "Restart changed the persisted receipt")
            stack.assert_receipt(key, initial)
            stack.audit()
            print("Container checks passed through Nginx, including graceful restart and exact receipt replay.")
        except subprocess.CalledProcessError:
            print(compose("ps", "--all"), flush=True)
            for container in compose("ps", "-q", "--all").splitlines():
                print(run("docker", "inspect", "--format", "{{.Name}} {{json .State.Health}}", container), flush=True)
            raise
        finally:
            compose("down", "--remove-orphans")


if __name__ == "__main__":
    main()
