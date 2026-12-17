#!/usr/bin/env python3
"""Run on the production control node with Python 3.6+ and kubectl. No changes."""
import base64
import json
import re
import subprocess
import sys
from urllib.parse import unquote

NS = "mateclaw"
BASE = "https://ai-prod.ciic.com"
EXPECTED = {
    "mateclaw-server": {
        "PORTAL_PUBLIC_BASE_URL": "/portal", "MATECLAW_PUBLIC_BASE_URL": "/portal",
        "MATECLAW_CORS_ALLOWED_ORIGINS": "", "UC_ISSUER": "/ucenter"},
    "user-center-server": {
        "UC_ISSUER": "/ucenter",
        "UC_PORTAL_REDIRECT_URI": "/portal/login/oauth2/code/user-center",
        "UC_COMPANY_REDIRECT_URI": "/ucenter/login/upstream/company/callback",
        "UC_COMPANY_LOGOUT_CALLBACK": "/ucenter/logout/company/callback",
        "UC_PORTAL_LOGOUT_REDIRECT": "/portal/login"}}
MAPS = {"mateclaw-config": "mateclaw-server", "user-center-config": "user-center-server"}
PAT = r"(^|[^a-z0-9_.-])ai[.]ciic[.]com[.]?($|[^a-z0-9_.-])"
problems = gaps = 0

def warn(code, where):
    global problems, gaps
    if code == "SKIP":
        gaps += 1
    else:
        problems += 1
    print(code, where)

def read(*args):
    try:
        return subprocess.check_output(["kubectl", "-n", NS, "--request-timeout=15s"] + list(args),
                                       stderr=subprocess.PIPE, timeout=25).decode()
    except (OSError, subprocess.SubprocessError, UnicodeError):
        warn("SKIP", " ".join(args[:2]) + " 无法读取，请检查权限、命令或连接")
        return None

def items(kind):
    raw = read("get", kind, "-o", "json")
    if raw is None:
        return []
    try:
        result = json.loads(raw)["items"]
    except (ValueError, KeyError, TypeError):
        warn("SKIP", kind + " 数据格式不符")
        return []
    print("SCAN", kind, len(result))
    return result

def old(value):
    text = unquote(value).lower().replace(r"\.", ".")
    return re.search(PAT, text) is not None

def scan(value, path):
    if isinstance(value, dict):
        for key, child in value.items():
            # Last-applied configuration can describe obsolete settings.
            if key == "kubectl.kubernetes.io/last-applied-configuration" or key == "managedFields":
                continue
            scan(child, path + "." + (key if re.fullmatch(r"[a-zA-Z0-9./_-]{1,130}", key) else "*"))
    elif isinstance(value, list):
        for i, child in enumerate(value):
            scan(child, path + "[" + str(i) + "]")
    elif isinstance(value, str) and old(value):
        warn("OLD", path)

def live(pod, container):
    # Compare inside the container. Only variable names and result codes leave it.
    expected = EXPECTED[container]
    args = [k + "=" + BASE + suffix for k, suffix in expected.items()]
    code = r'''BEGIN {
      for (i=1; i<ARGC; i++) {
        pos=index(ARGV[i],"="); k=substr(ARGV[i],1,pos-1); val=substr(ARGV[i],pos+1)
        print (!(k in ENVIRON) ? "MISSING" : (ENVIRON[k]==val ? "OK" : "DIFF")), k
      }
      for (k in ENVIRON) {
        if (k !~ /^[A-Za-z_][A-Za-z0-9_.-]*$/) continue
        v=tolower(ENVIRON[k]); gsub(/%2e/,".",v); gsub(/%2f/,"/",v); gsub(/%3a/,":",v)
        gsub(/\\[.]/,".",v)
        if (v ~ pat) print "OLD", k
      }
      exit
    }'''
    out = read("exec", pod, "-c", container, "--", "awk", "-v", "pat="+PAT, code, *args)
    if out is None:
        return
    seen = set()
    for line in out.splitlines():
        m = re.fullmatch(r"(MISSING|DIFF|OK|OLD) ([A-Za-z_][A-Za-z0-9_.-]*)", line)
        if not m:
            continue
        status, key = m.groups()
        if status != "OLD":
            seen.add(key)
        if status != "OK":
            warn(status, pod + "/" + container + " " + key)
    if not set(expected).issubset(seen):
        warn("SKIP", pod + " 容器环境检查未完成")
    else:
        print("CHECK", pod, container, len(expected), "项关键地址及其余环境变量")

def main():
    context = read("config", "current-context")
    print("Context", (context or "?").strip(), "namespace", NS)
    found = set()
    for obj in items("configmaps"):
        name = obj["metadata"]["name"]
        data = obj.get("data", {})
        scan(data, "configmap/" + name)
        for key, encoded in obj.get("binaryData", {}).items():
            scan(base64.b64decode(encoded).decode("utf8", "ignore"), "configmap/" + name + "." + key)
        if name in MAPS:
            found.add(name)
            for key, suffix in EXPECTED[MAPS[name]].items():
                if key not in data:
                    warn("MISSING", name + " " + key)
                elif data[key] != BASE + suffix and not old(data[key]):
                    warn("DIFF", name + " " + key)
    for name in sorted(set(MAPS)-found):
        warn("SKIP", "未找到 " + name)
    kinds = ["deployments", "statefulsets", "daemonsets", "cronjobs", "services", "ingresses.networking.k8s.io", "pods"]
    apis = read("api-resources", "--namespaced=true", "-o", "name")
    if apis:
        kinds += sorted(set(apis.split()) & {
            "httproutes.gateway.networking.k8s.io", "gateways.gateway.networking.k8s.io",
            "virtualservices.networking.istio.io", "gateways.networking.istio.io",
            "ingressroutes.traefik.io", "routes.route.openshift.io"})
    running = set()
    for kind in kinds:
        for obj in items(kind):
            name = obj["metadata"]["name"]
            path = kind + "/" + name
            if kind == "pods" and obj.get("status", {}).get("phase") in ("Succeeded", "Failed"):
                continue
            scan(obj.get("spec", {}), path + ".spec")
            scan(obj["metadata"].get("annotations", {}), path + ".annotations")
            if kind != "pods":
                continue
            for c in obj["spec"].get("containers", []):
                container = c["name"]
                if container not in EXPECTED:
                    continue
                if obj.get("status", {}).get("phase") != "Running":
                    warn("SKIP", path + " 尚未运行")
                    continue
                running.add(container)
                print("POD", name, container, c.get("image","").split("/")[-1])
                live(name, container)
    for name in sorted(set(EXPECTED)-running):
        warn("SKIP", name + " 无运行中的容器")
    print("异常项", problems, "未覆盖项", gaps, "（同一配置可能在不同层重复出现）")
    if not (problems or gaps):
        print("PASS 已检查范围未见旧域名，关键环境变量符合预期")
    print("不含数据库、外部 SLB/IAM、未注入的 Secret、挂载文件及历史聊天记录。")
    return 2 if gaps else int(bool(problems))

if __name__ == "__main__":
    sys.exit(main())
