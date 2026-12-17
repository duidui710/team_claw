import json
import time
from pathlib import Path
from urllib.request import urlopen

BASE = "https://ai-prod.ciic.com"

def read(url):
    error = None
    for attempt in range(6):
        try:
            with urlopen(url, timeout=15) as response:
                return response.headers.get("Content-Type", ""), response.read()
        except Exception as exc:
            error = exc
            if attempt < 5:
                print("Retrying " + url + " after " + type(exc).__name__, flush=True)
                time.sleep(2)
    raise SystemExit("STOP: " + url + " " + str(error))

_, data = read(BASE + "/portal/")
html = data.decode()
if "connect-src 'self' blob:" not in html:
    raise SystemExit("STOP: missing Excel preview policy")
paths = json.loads((Path(__file__).resolve().parent / "public-assets.json").read_text())
for path in paths:
    if not path.startswith("/portal/"):
        raise SystemExit("STOP: wrong portal asset prefix")
    content_type, body = read(BASE + path)
    if not body:
        raise SystemExit("STOP: empty asset " + path)
    if path.endswith(".js"):
        if "javascript" not in content_type:
            raise SystemExit("STOP: invalid JavaScript response " + path)
        if "/index-" in path and "/pdf-part" not in body.decode():
            raise SystemExit("STOP: missing PDF upload support")
        if "/zh-CN-" in path and "改为保留原文" not in body.decode():
            raise SystemExit("STOP: missing R11b recovery action")
        if "/ChatConsole-" in path and ("getChatCatalog" not in body.decode() or "visibilitychange" not in body.decode()):
            raise SystemExit("STOP: missing catalog refresh")
        if "/Management-" in path and "/identity/mdm/" not in body.decode():
            raise SystemExit("STOP: new MDM component missing")
        if "Dashboard-" in path:
            source = body.decode()
            if ".getChatCatalog()" not in source or ".listProviders()" in source:
                raise SystemExit("STOP: Dashboard does not contain the catalog fix")
        elif path not in html and "/index-" in path:
            raise SystemExit("STOP: public index is still from another release")
    if path.endswith(".css") and "text/css" not in content_type:
        raise SystemExit("STOP: invalid CSS response " + path)
    print("PASS resource " + path, flush=True)
print("PASS R11b frontend assets. Validate the model card using an ordinary account.")
