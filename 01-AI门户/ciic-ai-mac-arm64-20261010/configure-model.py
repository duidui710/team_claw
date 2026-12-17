"""Configure the user-authorized OpenAI-compatible provider from private input."""
import json
import sys
from pathlib import Path
from urllib.request import Request, urlopen

BASE = "http://127.0.0.1:18080/portal/api/v1"
env = dict(line.split("=", 1) for line in Path(__file__).with_name(".env").read_text().splitlines() if "=" in line)
token = None

def api(path, body=None, method=None, timeout=90):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = Request(BASE + path, data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    with urlopen(req, timeout=timeout) as response:
        result = json.load(response)
    if isinstance(result, dict) and result.get("code") not in (None, 0, 200):
        raise RuntimeError("Local API returned failure code " + str(result.get("code")))
    return result.get("data", result) if isinstance(result, dict) else result

token = api("/auth/login", {"username": "admin", "password": env["MATECLAW_ADMIN_PASSWORD"]})["token"]
secret_path = Path(sys.argv[1])
config = json.loads(secret_path.read_text())
provider_id = "chinasoft-aicc"
catalog = api("/models/catalog")
if not any(p["id"] == provider_id for p in catalog):
    api("/models/custom-providers", {"id": provider_id, "name": "AICC DeepSeek", "defaultBaseUrl": config["baseUrl"], "apiKeyPrefix": "sk-", "protocol": "openai-compatible", "chatModel": "OpenAIChatModel", "requireApiKey": True, "models": []})
api("/models/" + provider_id + "/config", {"apiKey": config["apiKey"], "baseUrl": config["baseUrl"], "protocol": "openai-compatible", "chatModel": "OpenAIChatModel", "requireApiKey": True}, "PUT")
api("/models/" + provider_id + "/enable", {}, "POST")
api("/models/" + provider_id + "/models", {"id": config["model"], "name": config["model"]})
api("/models/active", {"providerId": provider_id, "model": config["model"]}, "PUT")
secret_path.unlink()
print("Provider configured; private temporary input removed.")
print("Active model:", config["model"])
test = api("/models/" + provider_id + "/models/test?modelId=" + config["model"], {}, "POST", timeout=180)
print("Model test:", json.dumps(test, ensure_ascii=False))
