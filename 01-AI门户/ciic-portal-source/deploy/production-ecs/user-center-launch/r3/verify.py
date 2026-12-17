import json
from html.parser import HTMLParser
from urllib.request import urlopen

BASE = "https://ai-prod.ciic.com"


class ResourceLinks(HTMLParser):
    def __init__(self):
        super().__init__()
        self.paths = []

    def handle_starttag(self, tag, attrs):
        for key, value in attrs:
            if key in ("src", "href") and value and ("/assets/" in value or "/logo/" in value):
                self.paths.append(value)


for path in ("/ucenter/actuator/health", "/portal/actuator/health"):
    with urlopen(BASE + path, timeout=15) as response:
        if response.status != 200 or json.load(response).get("status") != "UP":
            raise SystemExit("STOP: health check failed for " + path)
    print("PASS health " + path)
with urlopen(BASE + "/portal/", timeout=15) as response:
    html = response.read().decode()
links = ResourceLinks()
links.feed(html)
if not any(path.endswith(".js") for path in links.paths):
    raise SystemExit("STOP: no portal JavaScript resource found")
for path in links.paths:
    if not path.startswith("/portal/"):
        raise SystemExit("STOP: missing /portal prefix in " + path)
    with urlopen(BASE + path, timeout=15) as response:
        content_type = response.headers.get("Content-Type", "")
        if path.endswith(".js") and "javascript" not in content_type:
            raise SystemExit("STOP: unexpected JavaScript content type for " + path)
        if path.endswith(".css") and "text/css" not in content_type:
            raise SystemExit("STOP: unexpected CSS content type for " + path)
        if not response.read():
            raise SystemExit("STOP: empty resource " + path)
    print("PASS resource " + path)
print("PASS public health and portal resources. Real IAM login and logout require user acceptance.")
