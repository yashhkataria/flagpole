"""Memory per open stream: opens 2,000 idle ones to a server of measure-server.sh.

Standard library only. Arguments: the server's port and pid."""

import json
import re
import resource
import socket
import subprocess
import sys
import time
import urllib.request

PORT, PID = int(sys.argv[1]), sys.argv[2]
STREAMS = 2000
ROOT = f"http://127.0.0.1:{PORT}/api/v1/projects"

soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
resource.setrlimit(resource.RLIMIT_NOFILE, (max(soft, STREAMS + 200), hard))


def post(url, body):
    request = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    urllib.request.urlopen(request, timeout=10).read()


def heap_kb():
    """Used heap after a full garbage collection."""
    for _ in range(2):
        subprocess.run([sys.argv[3], PID, "GC.run"], capture_output=True, check=True)
    info = subprocess.run([sys.argv[3], PID, "GC.heap_info"], capture_output=True, text=True, check=True).stdout
    return int(re.search(r"used (\d+)K", info)[1])


def rss_kb():
    return int(subprocess.run(["ps", "-o", "rss=", "-p", PID], capture_output=True, text=True).stdout)


post(ROOT, {"key": "idle", "name": "One small flag"})
post(f"{ROOT}/idle/flags", {"key": "one", "type": "boolean", "variations": [
    {"key": "off", "value": False}, {"key": "on", "value": True}]})


def open_streams(n):
    out = []
    for _ in range(n):
        s = socket.create_connection(("127.0.0.1", PORT), timeout=10)
        s.sendall(b"GET /sdk/v1/projects/idle/environments/dev/stream HTTP/1.1\r\nHost: x\r\n\r\n")
        while b"event: put" not in s.recv(65536):
            pass
        out.append(s)
    return out


for s in open_streams(200):  # what the first ones cost once isn't per stream
    s.close()
time.sleep(1)
heap, rss = heap_kb(), rss_kb()
streams = open_streams(STREAMS)
time.sleep(1)
print(f"{STREAMS:,} open streams: {(heap_kb() - heap) / STREAMS:.0f} KB of heap each,"
      f" process {(rss_kb() - rss) / STREAMS:.0f} KB each")
