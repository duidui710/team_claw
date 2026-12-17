#!/usr/bin/env bash
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
stage=${1:-}
case "$stage" in uc|portal|all|verify) ;; *) echo 'Usage: bash deploy.sh uc|portal|all|verify'; exit 2 ;; esac
sha256sum -c CONTROL_SHA256SUMS
if [[ "$stage" == verify ]]; then
    python3 verify.py
    exit 0
fi
kubectl get node mateclaw-prod-worker1 -o json | python3 -c 'import json,sys; n=json.load(sys.stdin); assert any(c["type"]=="Ready" and c["status"]=="True" for c in n["status"]["conditions"]), "worker1 is not Ready"'
umask 077
backup=$(mktemp -d "$PWD/backup-r3-XXXXXXXX")
kubectl -n mateclaw get deployment mateclaw-server -o json > "$backup/portal.json"
kubectl -n mateclaw get deployment user-center-server -o json > "$backup/uc.json"
kubectl -n mateclaw get configmap mateclaw-config -o json > "$backup/portal-config.json"
echo "Saved current deployment configuration to $backup"
apply_image() {
    local deployment=$1
    local image=$2
    local current="$backup/portal.json"
    [[ "$deployment" != user-center-server ]] || current="$backup/uc.json"
    python3 - "$current" "$deployment" "$image" > "$backup/$deployment-patch.json" <<'PY'
import json,sys
data=json.load(open(sys.argv[1]))
spec=data["spec"]["template"]["spec"]
container=next(c for c in spec["containers"] if c["name"]==sys.argv[2])
for mount in container.get("volumeMounts",[]):
    if mount["mountPath"] in ("/app","/app/app.jar","/app/service.jar"):
        raise SystemExit("STOP: application JAR is covered by a volume mount")
selector=dict(spec.get("nodeSelector",{}))
host=selector.get("kubernetes.io/hostname","mateclaw-prod-worker1")
if host!="mateclaw-prod-worker1":
    raise SystemExit("STOP: this release was imported only on worker1")
selector["kubernetes.io/hostname"]="mateclaw-prod-worker1"
print(json.dumps({"spec":{"template":{"spec":{"nodeSelector":selector,
    "containers":[{"name":sys.argv[2],"image":sys.argv[3],"imagePullPolicy":"Never"}]}}}}))
PY
    kubectl -n mateclaw patch deployment "$deployment" --type strategic --patch-file "$backup/$deployment-patch.json"
    kubectl -n mateclaw rollout status deployment/"$deployment" --timeout=8m
}
if [[ "$stage" == uc || "$stage" == all ]]; then
    apply_image user-center-server docker.io/mateclaw/user-center-server:1.8.0-prod-20261210-r3
    curl -fsS --connect-timeout 5 --max-time 15 http://10.13.7.214:30090/ucenter/actuator/health
fi
if [[ "$stage" == portal || "$stage" == all ]]; then
    apply_image mateclaw-server docker.io/mateclaw/mateclaw-server:1.8.0-prod-20261210-r3
    curl -fsS --connect-timeout 5 --max-time 15 http://10.13.7.214:30080/portal/actuator/health
fi
if [[ "$stage" == all ]]; then python3 verify.py; fi
echo 'PASS: requested rollout completed. Check the MDM sender endpoint before resuming pushes.'
