"""Check the fresh local installation without printing credentials or tokens."""
import json
from pathlib import Path
from urllib.request import Request, urlopen

BASE = "http://127.0.0.1:18080/portal"

def request(path, body=None, token=None, method=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = Request(BASE + path, data=None if body is None else json.dumps(body).encode(),
                  headers=headers, method=method)
    with urlopen(req, timeout=30) as response:
        return json.load(response)

health = request("/actuator/health")
assert health["status"] == "UP", "Health check failed"
print("Health: UP")
with urlopen(BASE + "/", timeout=30) as response:
    assert "中智AI门户" in response.read().decode(), "Portal title missing"
print("Portal: OK")
env = dict(line.split("=", 1) for line in Path(__file__).with_name(".env").read_text().splitlines() if "=" in line)
login = request("/api/v1/auth/login", {"username": "admin", "password": env["MATECLAW_ADMIN_PASSWORD"]})
data = login.get("data", login)
token = data["token"]
print("Admin login: OK")
settings = request("/api/v1/settings", token=token)
settings = settings.get("data", settings)
settings.update(searchEnabled=False, searchFallbackEnabled=False, searchProvider="ciic")
request("/api/v1/settings", settings, token, "PUT")
verified = request("/api/v1/settings", token=token)
verified = verified.get("data", verified)
assert verified["searchEnabled"] is False
assert verified["searchFallbackEnabled"] is False
print("Local demo: web search and fallback disabled")
