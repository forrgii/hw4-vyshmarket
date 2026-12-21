#!/usr/bin/env python3
"""Сквозная проверка API; --deep-checks использует только явно выбранный тестовый Compose-проект."""
import argparse
import base64
import concurrent.futures
from decimal import Decimal
import json
import os
from pathlib import Path
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--rabbit-url", default="http://localhost:15672")
    parser.add_argument("--project", help="Имя отдельного тестового Compose-проекта")
    parser.add_argument("--db-outage-only", action="store_true", help="Проверить отказ payments-db и повтор доставки после восстановления")
    parser.add_argument("--deep-checks", action="store_true", help="Проверить дубли, конкуренцию, остановку брокера и crash windows")
    parser.add_argument("--rabbit-user", default="market")
    parser.add_argument("--rabbit-password", default="market-local")
    args = parser.parse_args()
    if (args.deep_checks or args.db_outage_only) and not args.project:
        parser.error("Проверки отказов требуют явный --project своего тестового стека")
    base = args.base_url.rstrip("/")
    auth = "Basic " + base64.b64encode((args.rabbit_user + ":" + args.rabbit_password).encode()).decode()

    def http(path, user=None, method="GET", body=None):
        headers = {}
        if user: headers["X-User-Id"] = str(user)
        data = None
        if body is not None:
            data = json.dumps(body).encode(); headers["Content-Type"] = "application/json"
        req = urllib.request.Request(base + path, data=data, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=12) as res:
                return res.status, json.loads(res.read(), parse_float=Decimal)
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read(), parse_float=Decimal)

    def wait(action, label, timeout=90):
        until = time.monotonic() + timeout
        last = None
        while time.monotonic() < until:
            try:
                value = action()
                if value: return value
            except (OSError, ValueError, AssertionError) as error:
                last = error
            time.sleep(0.3)
        raise AssertionError(f"Не дождались {label}; {last}")

    def account(user):
        status, data = http("/accounts", user, "POST")
        assert status == 201 and data["balance"] == 0, (status, data)

    def topup(user, amount):
        status, data = http("/accounts/topups", user, "POST", {"amount": amount})
        assert status == 200, (status, data)
        return data

    def balance(user):
        status, data = http("/accounts/balance", user)
        assert status == 200 and data["currency"] == "RUB", (status, data)
        return int(data["balance"] * 100)

    def order(user, amount=1, description="Проверка ВышМаркет"):
        status, data = http("/orders", user, "POST", {"amount": amount, "description": description})
        assert status == 202 and data["status"] == "NEW", (status, data)
        return data

    def terminal(user, order_id):
        def load():
            status, data = http("/orders/" + str(order_id), user)
            return data if status == 200 and data["status"] in ("FINISHED", "CANCELLED") else None
        return wait(load, "terminal order " + str(order_id))

    def compose(*command, override=None):
        env = os.environ.copy()
        env["GATEWAY_PORT"] = str(urllib.parse.urlparse(base).port or 80)
        env["RABBITMQ_MANAGEMENT_PORT"] = str(urllib.parse.urlparse(args.rabbit_url).port or 80)
        cmd = ["docker", "compose", "-p", args.project, "-f", str(ROOT / "docker-compose.yml")]
        if override: cmd += ["-f", str(override)]
        result = subprocess.run(cmd + list(command), cwd=ROOT, env=env, capture_output=True, text=True, timeout=240)
        if result.returncode: raise AssertionError(result.stdout + result.stderr)
        return result.stdout.strip()

    def sql(service, database, statement):
        return compose("exec", "-T", service, "psql", "-U", args.rabbit_user, "-d", database,
                       "-v", "ON_ERROR_STOP=1", "-Atc", statement)

    def rabbit(path, method="GET", body=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(args.rabbit_url.rstrip("/") + path, data=data, method=method,
                                     headers={"Authorization": auth, "Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=10) as res:
            raw = res.read()
            return json.loads(raw) if raw else None

    def publish(key, payload):
        result = rabbit("/api/exchanges/%2F/market.events/publish", "POST", {
            "routing_key": key, "payload": json.dumps(payload), "payload_encoding": "string",
            "properties": {"delivery_mode": 2, "content_type": "application/json", "message_id": payload.get("eventId", str(uuid.uuid4()))}})
        assert result["routed"], result

    wait(lambda: http("/actuator/health/liveness")[0] == 200, "Gateway")
    if args.db_outage_only:
        user = uuid.uuid4(); account(user); topup(user, 10)
        try:
            compose("stop", "payments-db")
            for path, target_user, method, body in [
                    ("/accounts/balance", user, "GET", None),
                    ("/accounts/topups", user, "POST", {"amount": 1}),
                    ("/accounts", uuid.uuid4(), "POST", None)]:
                status, error = http(path, target_user, method, body)
                assert status == 503 and error["code"] == "DATABASE_UNAVAILABLE", (status, error)
            pending = order(user, 3)
        finally:
            compose("start", "payments-db")
        wait(lambda: http("/accounts/balance", user)[0] == 200, "payments-db после запуска")
        assert terminal(user, pending["id"])["status"] == "FINISHED"
        assert balance(user) == 700
        print("PASS payments database outage: GET/create/topup return503; order NEW retained; redelivery recovers and debits once", flush=True)
        return
    user = uuid.uuid4(); account(user)
    assert http("/accounts", user, "POST")[0] == 409
    topup(user, 100.10)
    paid = order(user, 80.05)
    assert terminal(user, paid["id"])["status"] == "FINISHED"
    assert balance(user) == 2005
    declined = order(user, 25)
    failed = terminal(user, declined["id"])
    assert failed["status"] == "CANCELLED" and failed["paymentReason"] == "INSUFFICIENT_FUNDS", failed
    assert balance(user) == 2005
    no_account = uuid.uuid4()
    missing = order(no_account, 3)
    failed = terminal(no_account, missing["id"])
    assert failed["status"] == "CANCELLED" and failed["paymentReason"] == "ACCOUNT_NOT_FOUND", failed
    assert http("/orders/" + paid["id"], no_account)[0] == 404
    status, orders = http("/orders", user)
    assert status == 200 and {paid["id"], declined["id"]}.issubset({o["id"] for o in orders})
    assert http("/accounts/balance")[0] == 400
    assert http("/orders")[0] == 400
    assert http("/orders", user, "POST", {"amount": 0.001, "description": "Bad"})[0] == 400
    print("PASS API: accounts/topups/balance/orders/list/status/isolation/missing-header/invalid-money", flush=True)

    if not args.deep_checks:
        print("ALL BASIC CHECKS PASSED", flush=True); return

    wait(lambda: rabbit("/api/health/checks/alarms")["status"] == "ok", "Rabbit management")
    paid_id = paid["id"]
    original = json.loads(sql("orders-db", "orders", f"SELECT payload FROM outbox_events WHERE payload::jsonb->>'orderId'='{paid_id}'"))
    for _ in range(10): publish("payment.requested", original)
    for _ in range(10):
        duplicate = dict(original); duplicate["eventId"] = str(uuid.uuid4()); publish("payment.requested", duplicate)
    wait(lambda: int(sql("payments-db", "payments", f"SELECT count(*) FROM payment_inbox WHERE order_id='{paid_id}' AND processed_at IS NOT NULL")) == 11,
         "обработки разных eventId одного заказа")
    assert balance(user) == 2005
    assert int(sql("payments-db", "payments", f"SELECT count(*) FROM payments WHERE order_id='{paid_id}'")) == 1
    assert int(sql("payments-db", "payments", f"SELECT count(*) FROM outbox_events WHERE payload::jsonb->>'orderId'='{paid_id}'")) == 1
    sql("orders-db", "orders", f"UPDATE outbox_events SET published_at=NULL WHERE payload::jsonb->>'orderId'='{paid_id}'")
    sql("payments-db", "payments", f"UPDATE outbox_events SET published_at=NULL WHERE payload::jsonb->>'orderId'='{paid_id}'")
    wait(lambda: sql("orders-db", "orders", f"SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND payload::jsonb->>'orderId'='{paid_id}'") == "0", "повторной публикации order outbox")
    wait(lambda: sql("payments-db", "payments", f"SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND payload::jsonb->>'orderId'='{paid_id}'") == "0", "повторной публикации payment outbox")
    assert balance(user) == 2005 and terminal(user, paid_id)["status"] == "FINISHED"
    account(no_account); topup(no_account, 10)
    old_failed = json.loads(sql("orders-db", "orders", f"SELECT payload FROM outbox_events WHERE payload::jsonb->>'orderId'='{missing['id']}'"))
    old_failed["eventId"] = str(uuid.uuid4()); publish("payment.requested", old_failed)
    wait(lambda: sql("payments-db", "payments", f"SELECT count(*) FROM payment_inbox WHERE event_id='{old_failed['eventId']}' AND processed_at IS NOT NULL") == "1", "дубля ранее отклонённого платежа")
    assert balance(no_account) == 1000
    print("PASS duplicates: same eventId, distinct eventId/same order, lost outbox checkpoint, failed payment remains final", flush=True)

    parallel_user = uuid.uuid4(); account(parallel_user); topup(parallel_user, 50)
    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
        credits = [pool.submit(topup, parallel_user, 1) for _ in range(20)]
        new_orders = [pool.submit(order, parallel_user, 3) for _ in range(30)]
        for future in credits: future.result()
        created = [future.result() for future in new_orders]
    outcomes = [terminal(parallel_user, row["id"]) for row in created]
    successful = sum(row["status"] == "FINISHED" for row in outcomes)
    assert balance(parallel_user) == 7000 - successful * 300 >= 0
    assert int(sql("payments-db", "payments", f"SELECT count(*) FROM payments WHERE user_id='{parallel_user}'")) == 30
    print(f"PASS concurrent credits/debits: 7000 cents credited, {successful}*300 spent, exact nonnegative balance", flush=True)

    fault_user = uuid.uuid4(); account(fault_user); topup(fault_user, 100)
    try:
        compose("stop", "rabbitmq")
        backlog = [order(fault_user, 2) for _ in range(3)]
        assert balance(fault_user) == 10000
        assert int(sql("orders-db", "orders", f"SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND payload::jsonb->>'userId'='{fault_user}'")) == 3
        topup(fault_user, 1)
    finally:
        compose("start", "rabbitmq")
    for row in backlog: assert terminal(fault_user, row["id"])["status"] == "FINISHED"
    assert balance(fault_user) == 9500
    print("PASS broker down: create returns NEW, synchronous account API works, durable outbox drains after restart", flush=True)

    scratch = ROOT / ".verification"; scratch.mkdir(exist_ok=True)
    override = scratch / "payment-worker-off.yml"
    override.write_text('services:\n  payments:\n    environment:\n      APP_INBOX_ENABLED: "false"\n', encoding="utf-8")
    try:
        compose("up", "-d", "--no-deps", "--wait", "payments", override=override)
        held = order(fault_user, 7)
        held_id = held["id"]
        wait(lambda: sql("payments-db", "payments", f"SELECT count(*) FROM payment_inbox WHERE order_id='{held_id}' AND processed_at IS NULL") == "1", "durable inbox перед обработкой")
        assert balance(fault_user) == 9500
        assert http("/orders/" + held_id, fault_user)[1]["status"] == "NEW"
        compose("kill", "-s", "SIGKILL", "payments")
    finally:
        compose("up", "-d", "--no-deps", "--wait", "payments")
    assert terminal(fault_user, held_id)["status"] == "FINISHED" and balance(fault_user) == 8800
    print("PASS crash after inbox commit: restarted worker resumes saved event and debits once", flush=True)

    override.write_text('services:\n  payments:\n    environment:\n      APP_OUTBOX_ENABLED: "false"\n', encoding="utf-8")
    try:
        compose("up", "-d", "--no-deps", "--wait", "payments", override=override)
        held = order(fault_user, 3); held_id = held["id"]
        wait(lambda: sql("payments-db", "payments", f"SELECT count(*) FROM payments WHERE order_id='{held_id}' AND successful=true") == "1", "commit списания")
        assert balance(fault_user) == 8500
        assert http("/orders/" + held_id, fault_user)[1]["status"] == "NEW"
        assert sql("payments-db", "payments", f"SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND payload::jsonb->>'orderId'='{held_id}'") == "1"
        compose("kill", "-s", "SIGKILL", "payments")
    finally:
        compose("up", "-d", "--no-deps", "--wait", "payments")
    assert terminal(fault_user, held_id)["status"] == "FINISHED" and balance(fault_user) == 8500
    print("PASS crash after debit commit: payment outbox publishes saved result without second debit", flush=True)

    outcome = json.loads(sql("payments-db", "payments", f"SELECT payload FROM outbox_events WHERE payload::jsonb->>'orderId'='{paid_id}'"))
    outcome["eventId"] = str(uuid.uuid4()); outcome["successful"] = False; outcome["reason"] = "INSUFFICIENT_FUNDS"
    queue_path = "/api/queues/%2F/market.payment-results.dlq"
    before = rabbit(queue_path)["messages"]
    publish("payment.completed", outcome)
    wait(lambda: rabbit(queue_path)["messages"] > before, "конфликтующего результата в DLQ")
    assert terminal(user, paid_id)["status"] == "FINISHED" and balance(user) == 2005
    publish("payment.requested", {"broken": True})
    wait(lambda: rabbit("/api/queues/%2F/market.payment-requests.dlq")["messages"] >= 1, "malformed в DLQ")
    print("PASS poison/conflicting events: DLQ, terminal order and balance unchanged", flush=True)

    compose("down")
    compose("up", "-d", "--wait", "--wait-timeout", "180")
    assert balance(fault_user) == 8500 and terminal(user, paid_id)["status"] == "FINISHED"
    wait(lambda: rabbit(queue_path)["messages"] > before, "DLQ результата после пересоздания RabbitMQ")
    wait(lambda: rabbit("/api/queues/%2F/market.payment-requests.dlq")["messages"] >= 1, "DLQ запроса после пересоздания RabbitMQ")
    print("PASS recreated stack: independent PostgreSQL/Rabbit volumes preserve balances, orders and messages", flush=True)
    print("ALL DEEP CHECKS PASSED", flush=True)


if __name__ == "__main__":
    main()
