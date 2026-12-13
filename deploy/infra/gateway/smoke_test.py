#!/usr/bin/env python3
"""End-to-end test of Consul + gateway, with two fake workers in this process (DP-06).

    deploy/infra/gateway/smoke_test.py            # needs only Docker and Python 3

It builds the gateway image, starts Consul and the gateway in their own containers and checks what
the statement asks: join, readiness, failure and recovery of a backend. WORKERS_HOST is how the
containers reach this machine.
"""
import json
import os
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).parent
WORKERS_HOST = os.environ.get("WORKERS_HOST", "host.docker.internal")
CONSUL, GATEWAY = "http://localhost:18500", "http://localhost:18080"


def docker(*args, check=True):
    return subprocess.run(["docker", *args], check=check, capture_output=True, text=True).stdout.strip()


def http(method, url, body=None, headers=None):
    request = urllib.request.Request(url, method=method, data=body.encode() if body else None, headers=headers or {})
    try:
        with urllib.request.urlopen(request, timeout=12) as r:
            return r.status, r.read().decode(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(), e.headers


class Worker:
    """Answers like a worker: /health/ready says self.ready, the rest says who it is."""

    def __init__(self, name):
        self.name, self.ready, self.port, self.server = name, True, 0, None
        self.connections = []
        self.start()

    def start(self):
        worker = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def setup(self):
                super().setup()
                worker.connections.append(self.connection)

            def do_GET(self):
                health = self.path.startswith("/health")
                body = json.dumps({"path": self.path}).encode()
                self.send_response(200 if not health or worker.ready else 503)
                self.send_header("X-Served-By", worker.name)
                self.send_header("X-Request-Id", self.headers.get("X-Request-Id", ""))
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("0.0.0.0", self.port), Handler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def die(self):
        self.server.shutdown()
        self.server.server_close()
        for connection in self.connections:       # nginx keeps some open: a dead process has none
            try:
                connection.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        self.connections.clear()

    def register(self):
        status, body, _ = http("PUT", CONSUL + "/v1/agent/service/register", json.dumps({
            "ID": f"search-{self.name}", "Name": "search", "Address": WORKERS_HOST, "Port": self.port,
            "Check": {"HTTP": f"http://{WORKERS_HOST}:{self.port}/health/ready", "Interval": "1s", "Timeout": "1s"}}))
        assert status == 200, body

    def maintenance(self, on):
        http("PUT", f"{CONSUL}/v1/agent/service/maintenance/search-{self.name}?enable={str(on).lower()}")


def pool():
    return {s["id"] for s in json.loads(http("GET", GATEWAY + "/gateway/pool")[1])["pool"]}


def until(what, condition, seconds=15):
    start = time.monotonic()
    while time.monotonic() - start < seconds:
        try:
            if condition():
                print(f"PASS  {what}  ({time.monotonic() - start:.1f} s)")
                return
        except (OSError, ValueError):
            pass
        time.sleep(0.1)
    raise AssertionError(what)


def check(what, ok, detail=""):
    if not ok:
        raise AssertionError(f"{what} {detail}")
    print(f"PASS  {what}")


def served_by(n=20):
    answers = [http("GET", GATEWAY + "/api/search?q=river") for _ in range(n)]
    assert all(a[0] == 200 for a in answers), [a[0] for a in answers]
    return {a[2]["X-Served-By"] for a in answers}


def main():
    hosts = ["--add-host=host.docker.internal:host-gateway"] if sys.platform == "linux" else []
    docker("build", "-q", "-t", "stage3-gateway", str(HERE))
    docker("network", "create", "gw-smoke", check=False)
    docker("run", "-d", "--name", "gw-consul", "--network", "gw-smoke", "-p", "18500:8500", *hosts,
           "hashicorp/consul:1.20", "agent", "-dev", "-client=0.0.0.0")
    docker("run", "-d", "--name", "gw-nginx", "--network", "gw-smoke", "-p", "18080:8080", *hosts,
           "-e", "CONSUL_HTTP_ADDR=gw-consul:8500", "stage3-gateway")

    until("gateway is up", lambda: pool() == set(), 30)
    status, body, headers = http("GET", GATEWAY + "/api/search?q=x")
    check("empty pool: 503 NO_BACKEND", status == 503 and json.loads(body)["error"]["code"] == "NO_BACKEND", body)

    a, b = Worker("a"), Worker("b")
    a.register()
    b.register()
    until("both workers join the pool", lambda: pool() == {"search-a", "search-b"})
    until("both answer", lambda: served_by() == {"a", "b"})

    _, body, headers = http("GET", GATEWAY + "/api/books/84?x=a%20b", headers={"X-Request-Id": "run-1"})
    check("nginx strips /api and keeps the query", json.loads(body)["path"] == "/books/84?x=a%20b", body)
    check("X-Request-Id and X-Served-By reach the client",
          headers["X-Request-Id"] == "run-1" and headers["X-Served-By"] in "ab")
    check("an invalid X-Request-Id is replaced",
          http("GET", GATEWAY + "/api/search?q=x", headers={"X-Request-Id": "bad id"})[2]["X-Request-Id"] != "bad id")
    for path in ("/health/ready", "/ops/node", "/search", "/api/ops/node", "/api/health/ready"):
        check(f"{path} is not public", http("GET", GATEWAY + path)[0] == 404)
    check("only GET", http("POST", GATEWAY + "/api/search", "x")[0] == 403)

    b.ready = False
    until("a worker that is not ready leaves the pool", lambda: pool() == {"search-a"})
    b.ready = True
    until("and comes back when it is", lambda: pool() == {"search-a", "search-b"})
    b.maintenance(True)
    until("maintenance takes it out", lambda: pool() == {"search-a"})
    b.maintenance(False)
    until("and puts it back", lambda: pool() == {"search-a", "search-b"})

    b.die()
    check("no request fails at the moment a worker dies", served_by(30) == {"a"})
    until("the dead worker leaves the pool", lambda: pool() == {"search-a"})
    b.start()
    until("the recovered worker comes back", lambda: pool() == {"search-a", "search-b"})

    docker("stop", "-t", "1", "gw-consul")
    time.sleep(3)
    answered = served_by()
    check("with Consul down, the last pool goes on", answered == {"a", "b"}, f"answered {answered}, pool {pool()}")
    a.die()
    b.die()
    status, body, _ = http("GET", GATEWAY + "/api/search?q=x")
    check("every worker dead: 502 NO_BACKEND", status == 502 and "NO_BACKEND" in body, f"{status} {body}")
    print("\nall passed")


if __name__ == "__main__":
    docker("rm", "-f", "gw-consul", "gw-nginx", check=False)
    try:
        main()
    except (AssertionError, subprocess.CalledProcessError) as e:
        print("FAIL ", e, getattr(e, "stderr", "") or "")
        print(docker("logs", "--tail", "20", "gw-nginx", check=False))
        sys.exit(1)
    finally:
        docker("rm", "-f", "gw-consul", "gw-nginx", check=False)
        docker("network", "rm", "gw-smoke", check=False)
