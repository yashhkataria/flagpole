"""Timing part of measure-server.sh. Standard library only."""

import http.client
import json
import sys
import threading
import time

PORT = int(sys.argv[1])
BASE = "/api/v1/projects/default"
SDK = "/sdk/v1/projects/default/environments/dev/flags"
SEED = json.load(open("flags/calc-multiply.json"))


class Client:
    """One keep-alive connection, as the dashboard or an SDK would hold."""

    def __init__(self):
        self.conn = http.client.HTTPConnection("127.0.0.1", PORT, timeout=60)

    def call(self, method, path, body=None, headers=None):
        """Returns (status, body bytes, headers, milliseconds)."""
        h = {"Content-Type": "application/json", **(headers or {})}
        data = None if body is None else json.dumps(body)
        start = time.perf_counter()
        self.conn.request(method, path, data, h)
        r = self.conn.getresponse()
        out = r.read()
        return r.status, out, r.headers, (time.perf_counter() - start) * 1000


def report(name, ms):
    ms = sorted(ms)
    at = lambda q: ms[min(len(ms) - 1, int(q * len(ms)))]
    print(f"{name:42} n={len(ms):5}  p50 {at(0.5):7.2f} ms  p99 {at(0.99):7.2f} ms  max {ms[-1]:7.2f} ms")


def write_loop(key, count, out):
    """Edits one flag's dev configuration `count` times, each a real change."""
    c = Client()
    config = SEED["environments"]["dev"]
    for i in range(count):
        config = {**config, "enabled": i % 2 == 1}
        status, body, _, ms = c.call(
            "PUT", f"{BASE}/flags/{key}/environments/dev", config, {"If-Match": f'"{i + 1}"'})
        assert status == 200, body
        out.append(ms)


client = Client()
flags = [{**SEED, "key": f"flag-{i:04}"} for i in range(1000)]
status, body, _, ms = client.call("POST", f"{BASE}/import", {"flags": flags})
assert status == 200, body
print(f"import of 1,000 flags in one transaction: {ms / 1000:.2f} s")

write_loop("flag-0000", 300, [])  # warm up the JVM
one = []
write_loop("flag-0001", 1000, one)
report("config update, 1 writer", one)

lists = [[] for _ in range(20)]
start = time.perf_counter()
threads = [threading.Thread(target=write_loop, args=(f"flag-{i + 10:04}", 100, lists[i])) for i in range(20)]
[t.start() for t in threads]
[t.join() for t in threads]
took = time.perf_counter() - start
many = [ms for l in lists for ms in l]
assert len(many) == 2000, "a writer failed"
report("config update, 20 writers, 1 environment", many)
print(f"  = {len(many) / took:.0f} writes/s")

client = Client()  # the server closed the idle one
time.sleep(2.5)  # let the snapshot catch up, then nothing changes any more
for _ in range(300):
    client.call("GET", SDK)
status, body, headers, _ = client.call("GET", SDK)
assert status == 200 and len(json.loads(body)["flags"]) == 1000
print(f"snapshot with 1,000 flags: {len(body) / 1024:.0f} KB")
report("snapshot, full (200)", [client.call("GET", SDK)[3] for _ in range(1000)])
unchanged = [client.call("GET", SDK, None, {"If-None-Match": headers["ETag"]}) for _ in range(1000)]
assert all(r[0] == 304 for r in unchanged)
report("snapshot, unchanged (304)", [r[3] for r in unchanged])
