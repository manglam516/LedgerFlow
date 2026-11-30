"""Run LedgerFlow verification against a PostgreSQL container owned by this process."""

import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from dataclasses import dataclass
import json
import math
import os
from pathlib import Path
import secrets
import socket
import subprocess
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "target/ledgerflow-0.0.1-SNAPSHOT.jar"
DB_USER = "ledgerflow_qa"
DB_NAME = "ledgerflow_browser"


def run(*args, **kwargs):
    return subprocess.check_output(args, text=True, **kwargs).strip()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def require(condition, description):
    if not condition:
        raise RuntimeError(description)


def until(check, description, timeout=40):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if check():
            return
        time.sleep(0.1)
    raise RuntimeError(description)


@dataclass(frozen=True)
class Reply:
    status: int
    body: bytes

    def data(self):
        return json.loads(self.body)

    def expect(self, status):
        require(self.status == status, f"Expected HTTP {status}, received {self.status}")
        return self


class Stack:
    def __init__(self):
        self.container = None
        self.app = None
        ports = set()
        while len(ports) < 3:
            ports.add(free_port())
        self.backend_port, self.browser_port, self.database_port = sorted(ports)
        self.password = secrets.token_urlsafe(24)
        self.signing_key = base64.b64encode(secrets.token_bytes(32)).decode()

    def db(self, statement):
        return run("docker", "exec", self.container, "psql", "-X", "-U", DB_USER,
                   "-d", DB_NAME, "-v", "ON_ERROR_STOP=1", "-Atc", statement)

    def audit(self):
        audit = (ROOT / "scripts/audit_reliability.sql").read_text()
        result = json.loads(run("docker", "exec", "-i", self.container, "psql", "-XqAt",
                                "-U", DB_USER, "-d", DB_NAME, "-v", "ON_ERROR_STOP=1", input=audit))
        print(f"Independent SQL audit: {json.dumps(result, sort_keys=True)}", flush=True)
        require(result["flyway"] == "1,2,3,4,5,6,7,8", "Expected successful Flyway V1–V8 history")
        for key in ("failed_migrations", "negative", "drift", "unbalanced", "duplicate_keys_or_reversals", "partial"):
            require(result[key] == 0, f"Independent SQL audit failed: {key}")

    def assert_receipt(self, key, reply):
        # Keys at these call sites are fixed or generated from bounded integer fixture inputs.
        saved = self.db(
            "SELECT encode(convert_to(response_body, 'UTF8'), 'hex') FROM idempotency_records "
            f"WHERE idempotency_key = '{key}'"
        )
        require(saved == reply.body.hex(), "HTTP receipt differs from saved idempotency bytes")

    def wait_db(self):
        until(lambda: subprocess.run(
            ["docker", "exec", self.container, "pg_isready", "-h", "127.0.0.1",
             "-U", DB_USER, "-d", DB_NAME],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        ).returncode == 0, "Disposable PostgreSQL failed to start")

    def start_app(self, browser=False, app_settings=None):
        env = {"PATH": os.environ["PATH"], "HOME": os.environ["HOME"],
               "SPRING_DATASOURCE_URL": f"jdbc:postgresql://127.0.0.1:{self.database_port}/{DB_NAME}",
               "SPRING_DATASOURCE_USERNAME": DB_USER, "SPRING_DATASOURCE_PASSWORD": self.password,
               "SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT": "2500",
               "SERVER_ADDRESS": "127.0.0.1", "SERVER_PORT": str(self.backend_port),
               "SPRING_JPA_SHOW_SQL": "false", "JWT_SECRET": self.signing_key,
               "JWT_TTL": "PT20S" if browser else "PT15M",
               "LEDGERFLOW_BROWSER_ORIGIN": f"http://127.0.0.1:{self.browser_port}"}
        if app_settings:
            env.update(app_settings)
        with (ROOT / "target/reliability-app.log").open("ab") as log:
            self.app = subprocess.Popen(["java", "-jar", str(JAR)], cwd=ROOT,
                                        env=env, stdout=log, stderr=subprocess.STDOUT)
        def ready():
            require(self.app.poll() is None, "Spring Boot exited. See target/reliability-app.log")
            return self.http("/users/me").status == 401
        until(ready, "Spring Boot failed to become ready")

    def stop_app(self):
        if self.app and self.app.poll() is None:
            self.app.terminate()
            try:
                self.app.wait(timeout=15)
            except subprocess.TimeoutExpired:
                self.app.kill()
                self.app.wait()
        self.app = None

    def http(self, path, payload=None, *, token=None, key=None, method=None):
        headers = {"Content-Type": "application/json", "X-LedgerFlow-Session": "1"}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if key:
            headers["Idempotency-Key"] = key
        request = Request(f"http://127.0.0.1:{self.backend_port}/api/v1{path}",
                          None if payload is None else json.dumps(payload).encode(),
                          headers, method=method)
        try:
            with urlopen(request, timeout=15) as response:
                return Reply(response.status, response.read())
        except HTTPError as error:
            with error:
                return Reply(error.code, error.read())
        except (URLError, TimeoutError, ConnectionError):
            return Reply(0, b"")

    def account(self, name, admin=False):
        email = f"{name}@example.test"
        password = "ledgerflow-local-fixture"
        profile = self.http("/auth/register", {"name": name, "email": email,
                                               "password": password}).expect(201).data()
        if admin:
            require(self.db(f"UPDATE users SET role='ADMIN' WHERE id='{profile['id']}'") == "UPDATE 1",
                    "Admin fixture was not promoted")
        token = self.http("/auth/login", {"email": email, "password": password}).expect(200).data()["accessToken"]
        wallet = self.http("/wallets/me", token=token).expect(200).data()
        require(wallet["balancePaise"] == 0, "Provisioned wallet must start at zero")
        return Client(profile["id"], wallet["id"], token)

    def assert_ledger(self, balances, postings):
        require(self.db("""
            SELECT count(*) FROM wallets w LEFT JOIN accounts a ON a.wallet_id = w.id
            LEFT JOIN (SELECT account_id,
                sum(CASE WHEN direction = 'CREDIT' THEN amount_paise ELSE -amount_paise END) AS balance
                FROM ledger_entries GROUP BY account_id) e ON e.account_id = a.id
            WHERE a.id IS NULL OR w.balance_paise < 0 OR w.balance_paise <> coalesce(e.balance, 0)
            """) == "0", "Negative, missing or unreconciled wallet")
        require(self.db("""
            SELECT count(*) FROM transactions t WHERE
            (SELECT count(*) FROM ledger_entries e WHERE e.transaction_id=t.id) <> 2
            OR (SELECT count(DISTINCT direction) FROM ledger_entries e
                WHERE e.transaction_id=t.id AND e.amount_paise=t.amount_paise
                AND e.currency=t.currency) <> 2
            OR (SELECT count(DISTINCT account_id) FROM ledger_entries e WHERE e.transaction_id=t.id) <> 2
            """) == "0", "Incomplete or unbalanced posting")
        require(self.db("SELECT count(*) FROM transactions") == str(postings), "Unexpected posting count")
        require(self.db("SELECT count(*) FROM idempotency_records WHERE transaction_id IS NOT NULL")
                == str(postings), "Unexpected number of completed idempotency keys")
        actual = dict(row.split("|") for row in self.db("SELECT id,balance_paise FROM wallets").splitlines())
        require(actual == {wallet: str(amount) for wallet, amount in balances.items()},
                "Wallet balances differ from the workload's exact expected effects")


@contextmanager
def isolated_stack(browser=False, app_settings=None):
    require(JAR.is_file(), "Build the executable JAR with ./mvnw -DskipTests package")
    stack = Stack()
    try:
        stack.container = run(
            "docker", "run", "-d", "--label", "com.ledgerflow.reliability=disposable",
            "-p", f"127.0.0.1:{stack.database_port}:5432", "-e", f"POSTGRES_USER={DB_USER}",
            "-e", f"POSTGRES_DB={DB_NAME}", "-e", f"POSTGRES_PASSWORD={stack.password}",
            "postgres:17", "-c", "shared_preload_libraries=pg_stat_statements",
        )
        stack.wait_db()
        stack.db("CREATE EXTENSION pg_stat_statements")
        stack.start_app(browser, app_settings)
        yield stack
    finally:
        stack.stop_app()
        if stack.container:
            # Only the container created in this invocation and its anonymous storage.
            run("docker", "rm", "-f", "-v", stack.container)


@dataclass(frozen=True)
class Client:
    user: str
    wallet: str
    token: str


def payment(stack, payer, amount, key, receiver=None):
    payload = {"amountPaise": amount, "currency": "INR"}
    if receiver:
        payload["receiverWalletId"] = receiver.wallet
    return stack.http("/transfers" if receiver else "/top-ups", payload, token=payer.token, key=key)


def concurrent(operations):
    barrier = threading.Barrier(len(operations))
    def timed(operation):
        barrier.wait(timeout=10)
        start = time.perf_counter()
        response = operation()
        return response, time.perf_counter() - start
    start = time.perf_counter()
    with ThreadPoolExecutor(max_workers=len(operations)) as pool:
        results = list(pool.map(timed, operations))
    return results, time.perf_counter() - start


def load(stack, levels, rounds):
    senders = [stack.account(f"sender-{i}") for i in range(max(levels))]
    recipient = stack.account("shared-recipient")
    limited = stack.account("limited-sender")
    balances = {c.wallet: 0 for c in [*senders, recipient, limited]}
    postings = 0

    def posted(payer, amount, receiver=None):
        nonlocal postings
        if receiver:
            balances[payer.wallet] -= amount
            balances[receiver.wallet] += amount
        else:
            balances[payer.wallet] += amount
        postings += 1

    for i, sender in enumerate(senders):
        payment(stack, sender, 10_000, f"seed-{i}").expect(201)
        posted(sender, 10_000)

    workload_start = time.perf_counter()
    for width in levels:
        for scenario in ("top-ups", "transfers", "shared-recipient", "competing-debits", "same-key", "mixed"):
            samples = []
            elapsed = 0
            business_rejections = 0
            unexpected = 0
            for repeat in range(rounds):
                key = f"{scenario}-{width}-{repeat}"
                budget = max(1, width // 2)
                if scenario == "competing-debits":
                    payment(stack, limited, budget, f"seed-{key}").expect(201)
                    posted(limited, budget)
                operations = []
                effects = []
                for i in range(width):
                    payer, receiver = senders[i], None
                    if scenario == "transfers":
                        receiver = senders[(i + 1) % len(senders)]
                    if scenario == "shared-recipient":
                        receiver = recipient
                    if scenario == "competing-debits":
                        payer, receiver = limited, recipient
                    if scenario == "same-key":
                        payer = senders[0]
                    if scenario == "mixed" and i % 2 == 0:
                        operations.append(lambda p=payer: stack.http("/transactions", token=p.token))
                        effects.append(None)
                        continue
                    request_key = key if scenario == "same-key" else f"{key}-{i}"
                    operations.append(lambda p=payer, r=receiver, k=request_key: payment(stack, p, 1, k, r))
                    effects.append((payer, receiver))
                results, duration = concurrent(operations)
                elapsed += duration
                replies = [reply for reply, _ in results]
                if scenario == "same-key":
                    successful = [r for r in replies if r.status == 201]
                    require(len({r.body for r in successful}) <= 1, "Replay body differed")
                    if successful:
                        stack.assert_receipt(key, successful[0])
                debits = 0
                for i, ((reply, latency), effect) in enumerate(zip(results, effects)):
                    samples.append(latency * 1000)
                    if reply.status == 201 and effect:
                        if scenario != "same-key" or i == 0:
                            posted(effect[0], 1, effect[1])
                        debits += 1
                    elif reply.status == 422 and scenario == "competing-debits" and "insufficient" in reply.body.decode().lower():
                        business_rejections += 1
                    elif not (reply.status == 200 and effect is None):
                        unexpected += 1
                if scenario == "competing-debits":
                    require(debits == budget or unexpected > 0, "Competing withdrawals did not exhaust the exact budget")
            samples.sort()
            percentiles = [samples[math.ceil(p * len(samples)) - 1] for p in (.50, .95, .99)]
            print(f"{scenario:17} workers={width:2} n={len(samples):3} "
                  f"duration={elapsed:.4f}s req/s={len(samples)/elapsed:7.1f} p50/p95/p99 ms="
                  f"{'/'.join(f'{p:.1f}' for p in percentiles)} "
                  f"business={business_rejections} ({business_rejections/len(samples):.1%}) "
                  f"unexpected={unexpected} ({unexpected/len(samples):.1%})", flush=True)
            stack.assert_ledger(balances, postings)
            require(unexpected == 0, f"Unexpected HTTP result in {scenario}")

    print(f"Workload phase wall time (including between-burst checks): "
          f"{time.perf_counter() - workload_start:.3f}s", flush=True)
    print("Resource snapshot after workloads (not a peak):", flush=True)
    print(run("ps", "-p", str(stack.app.pid), "-o", "%cpu,rss"), flush=True)
    try:
        print("PostgreSQL", run("docker", "stats", "--no-stream", "--format",
                                "{{.CPUPerc}} CPU, {{.MemUsage}} memory", stack.container), flush=True)
    except subprocess.CalledProcessError:
        print("PostgreSQL resource sample unavailable", flush=True)
    print(f"Financial checks passed for {postings} postings.", flush=True)


@contextmanager
def wallet_lock(stack, client):
    app_name = f"qa-lock-{uuid4().hex}"
    connection = subprocess.Popen(
        ["docker", "exec", "-i", "-e", f"PGAPPNAME={app_name}", stack.container,
         "psql", "-X", "-U", DB_USER, "-d", DB_NAME, "-At", "-v", "ON_ERROR_STOP=1"],
        stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True,
    )

    def execute(sql):
        connection.stdin.write(sql + "\n")
        connection.stdin.flush()

    try:
        execute(f"BEGIN; SET LOCAL deadlock_timeout = '10s'; "
                f"SELECT id FROM wallets WHERE id = '{client.wallet}' FOR NO KEY UPDATE;")
        until(lambda: stack.db(f"SELECT count(*) FROM pg_stat_activity WHERE application_name = '{app_name}' "
                               "AND state = 'idle in transaction' AND query LIKE '%FOR NO KEY UPDATE%'") == "1",
              "Wallet blocker did not acquire the row", timeout=8)
        yield execute
    finally:
        if connection.poll() is None:
            connection.stdin.close()  # EOF rolls back the lock holder's transaction.
            try:
                connection.wait(timeout=12)
            except subprocess.TimeoutExpired:
                stack.db(f"SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = '{app_name}'")
                connection.wait(timeout=5)
        connection.stderr.close()


def recovery(stack):
    payer, recipient = stack.account("recovery-payer"), stack.account("recovery-recipient")
    admin = stack.account("recovery-admin", admin=True)
    balances = {payer.wallet: 11, recipient.wallet: 0, admin.wallet: 0}
    seed = payment(stack, payer, 11, "recovery-seed").expect(201)
    stack.assert_ledger(balances, 1)

    payment(stack, payer, 12, "recovery-unfunded", recipient).expect(422)
    stack.assert_ledger(balances, 1)
    require(stack.db("SELECT count(*) FROM idempotency_records WHERE idempotency_key='recovery-unfunded'") == "0",
            "Rejected debit persisted a claim")

    with wallet_lock(stack, payer):
        timed_out = payment(stack, payer, 1, "recovery-timeout", recipient).expect(503)
        require(timed_out.data(), "Lock timeout did not return a structured response")
    stack.assert_ledger(balances, 1)
    payment(stack, payer, 1, "recovery-timeout", recipient).expect(201)
    balances.update({payer.wallet: 10, recipient.wallet: 1})
    stack.assert_ledger(balances, 2)
    print("Insufficient-funds rollback and exhausted lock timeout with same-key recovery passed.", flush=True)

    def deadlocks():
        return int(stack.db("SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()"))

    before = deadlocks()
    with ThreadPoolExecutor(max_workers=1) as pool:
        with wallet_lock(stack, payer) as sql:
            attempted = pool.submit(payment, stack, payer, 1, "recovery-deadlock", recipient)
            until(lambda: stack.db("""
                SELECT count(*) FROM pg_stat_activity
                WHERE wait_event_type='Lock' AND query LIKE '%FOR NO KEY UPDATE%'
                  AND pid <> pg_backend_pid()
                """) != "0", "Payment did not block on the wallet", timeout=4)
            sql(f"INSERT INTO idempotency_records(id,user_id,idempotency_key,request_hash) "
                f"VALUES (gen_random_uuid(), '{payer.user}', 'recovery-deadlock', repeat('a',64)) "
                "ON CONFLICT DO NOTHING; ROLLBACK;")
            until(lambda: deadlocks() > before, "PostgreSQL did not observe a deadlock", timeout=7)
        attempted.result(timeout=15).expect(201)
    balances.update({payer.wallet: 9, recipient.wallet: 2})
    stack.assert_ledger(balances, 3)
    print("PostgreSQL observed a real deadlock; the retried HTTP payment posted once.", flush=True)

    run("docker", "stop", "--time", "3", stack.container)
    try:
        failure = payment(stack, payer, 1, "recovery-db-down", recipient)
        require(500 <= failure.status < 600, f"DB outage returned HTTP {failure.status}")
    finally:
        run("docker", "start", stack.container)
    stack.wait_db()
    until(lambda: stack.http("/wallets/me", token=payer.token).status == 200,
          "Application connection pool did not recover", timeout=30)
    stack.assert_ledger(balances, 3)
    recovered = payment(stack, payer, 1, "recovery-db-down", recipient).expect(201)
    balances.update({payer.wallet: 8, recipient.wallet: 3})
    stack.assert_ledger(balances, 4)

    stack.stop_app()
    stack.start_app()
    replay = payment(stack, payer, 11, "recovery-seed").expect(201)
    require(replay.body == seed.body, "Restart replay changed the original response")
    stack.assert_receipt("recovery-seed", replay)
    recovered_replay = payment(stack, payer, 1, "recovery-db-down", recipient).expect(201)
    require(recovered_replay.body == recovered.body, "Recovered payment replay changed after restart")
    stack.assert_receipt("recovery-db-down", recovered_replay)
    reference = seed.data()["transactionReference"]
    stack.http(f"/transactions/{reference}", token=recipient.token).expect(404)
    stack.http(f"/transactions/{reference}", token=payer.token).expect(200)
    stack.http("/admin/reconciliation", token=payer.token).expect(403)
    stack.assert_ledger(balances, 4)
    print("Database outage, pool recovery, application restart, exact replay and history scope passed.", flush=True)

    original = payment(stack, recipient, 2, "reversal-original").expect(201).data()["transactionReference"]
    reverse_path = f"/transactions/{original}/reverse"
    keys = ["reversal-attempt-a", "reversal-attempt-b"]
    results, _ = concurrent([
        lambda key=key: stack.http(reverse_path, token=admin.token, key=key, method="POST") for key in keys
    ])
    replies = [reply for reply, _ in results]
    require(sorted(reply.status for reply in replies) == [201, 409],
            "Exactly one administrator reversal must win the race")
    winner = next(i for i, reply in enumerate(replies) if reply.status == 201)
    replay = stack.http(reverse_path, token=admin.token, key=keys[winner], method="POST").expect(201)
    require(replay.body == replies[winner].body, "Reversal replay changed the response")
    require(stack.db(f"SELECT count(*) FROM transactions WHERE original_transaction_id='{original}'") == "1",
            "Original has an incorrect number of reversals")
    history = stack.http(f"/transactions/{original}", token=recipient.token).expect(200).data()
    require(history["status"] == "REVERSED", "Owner history did not derive the reversal status")
    report = stack.http("/admin/reconciliation", token=admin.token).expect(200).data()
    require(report["discrepancyCount"] == 0, "Admin reconciliation reported drift after recovery")
    stack.assert_ledger(balances, 6)
    print("Concurrent admin reversal, exact replay, owner history and reconciliation passed.", flush=True)


def browser_suite(stack, channel):
    env = dict(os.environ, LEDGERFLOW_E2E_DB_CONTAINER=stack.container,
               LEDGERFLOW_E2E_BACKEND_PORT=str(stack.backend_port),
               LEDGERFLOW_E2E_BROWSER_PORT=str(stack.browser_port),
               LEDGERFLOW_E2E_COOKIE_SECURE="true")
    if channel:
        env["LEDGERFLOW_E2E_BROWSER_CHANNEL"] = channel
    subprocess.run(["npm", "run", "build"], cwd=ROOT / "frontend", check=True, env=env)
    subprocess.run(["npm", "run", "test:e2e"], cwd=ROOT / "frontend", check=True, env=env)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("load", "recovery", "browser"))
    parser.add_argument("--workers", nargs="+", type=int, default=[2, 4, 8, 16])
    parser.add_argument("--rounds", type=int, default=5)
    parser.add_argument("--browser-channel", help="For example, chrome for locally installed Google Chrome")
    args = parser.parse_args()
    if sorted(set(args.workers)) != args.workers or not all(2 <= w <= 32 for w in args.workers):
        parser.error("--workers must be increasing, unique and between 2 and 32")
    if not 1 <= args.rounds <= 20:
        parser.error("--rounds must be between 1 and 20")
    with isolated_stack(browser=args.mode == "browser") as stack:
        if args.mode == "load":
            load(stack, args.workers, args.rounds)
        elif args.mode == "recovery":
            recovery(stack)
        else:
            browser_suite(stack, args.browser_channel)
        stack.audit()


if __name__ == "__main__":
    main()
