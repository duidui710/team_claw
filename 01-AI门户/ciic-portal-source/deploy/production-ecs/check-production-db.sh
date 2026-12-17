#!/usr/bin/env bash
# No authentication, database writes, Secrets or JVM startup.
set -Eeuo pipefail
[[ $(hostnamectl --static) == mateclaw-prod-control ]] || { echo 'Run on 213 only.'; exit 1; }
NS="mateclaw-dbcheck-$(date +%Y%m%d%H%M%S)"
IMAGE='registry.example.com/mateclaw/mateclaw-server:1.8.0-polardbx-ciic-ai-20261023-isolation'
CODE='import socket,struct
host="pxc-unrrps8jf683n9.mysql.rds.ops.cloud.ciic.cn"
addresses=sorted({r[4][0] for r in socket.getaddrinfo(host,3306,socket.AF_INET,socket.SOCK_STREAM)})
print("DATABASE_DNS",host,addresses,flush=True)
assert addresses==["10.13.7.218"],"Unexpected production DNS address; stop and review."
def exact(s,n):
    data=b""
    while len(data)<n:
        part=s.recv(n-len(data))
        if not part: raise RuntimeError("Connection closed before greeting")
        data+=part
    return data
with socket.create_connection((host,3306),timeout=10) as s:
    header=exact(s,4)
    length=int.from_bytes(header[:3],"little")
    assert 0<length<=8192,"Unexpected greeting size"
    packet=exact(s,length)
    assert packet[0]!=255,"Database rejected the unauthenticated connection; check whitelist."
    assert packet[0]==10,"Not a recognized MySQL-compatible greeting"
    end=packet.index(0,1)
    version=packet[1:end].decode("ascii",errors="replace")
    cap_offset=end+1+4+8+1
    assert len(packet)>=cap_offset+2,"Incomplete capability greeting"
    ssl=bool(int.from_bytes(packet[cap_offset:cap_offset+2],"little") & 0x800)
    print("MYSQL_SERVER_VERSION",version,flush=True)
    print("MYSQL_SSL_ADVERTISED",str(ssl).lower(),flush=True)
print("PRODUCTION_DB_TCP_PASS",flush=True)
print("No authentication or SQL executed. TLS negotiation, login and schema are NOT verified.",flush=True)'
diagnose() {
  echo "DB_CHECK_FAILED. Diagnostic namespace retained: $NS" >&2
  kubectl -n "$NS" get pods -o wide || true
  kubectl -n "$NS" logs probe || true
  kubectl -n "$NS" get events --sort-by=.metadata.creationTimestamp | tail -15 || true
}
trap diagnose ERR
kubectl create namespace "$NS"
kubectl label namespace "$NS" app.kubernetes.io/managed-by=mateclaw-dbcheck pod-security.kubernetes.io/enforce=restricted
OVERRIDES='{"apiVersion":"v1","spec":{"nodeSelector":{"kubernetes.io/hostname":"mateclaw-prod-worker1"},"automountServiceAccountToken":false,"securityContext":{"runAsNonRoot":true,"runAsUser":10001,"runAsGroup":10001,"seccompProfile":{"type":"RuntimeDefault"}},"containers":[{"name":"probe","securityContext":{"allowPrivilegeEscalation":false,"readOnlyRootFilesystem":true,"capabilities":{"drop":["ALL"]}},"resources":{"requests":{"cpu":"10m","memory":"32Mi"},"limits":{"cpu":"200m","memory":"128Mi"}}}]}}'
kubectl -n "$NS" run probe --image="$IMAGE" --image-pull-policy=Never --restart=Never --override-type=strategic --overrides="$OVERRIDES" --command -- python3 -B -u -c "$CODE"
# Wait for completion (the short-lived probe need not become Ready).
for attempt in {1..60}; do
  phase=$(kubectl -n "$NS" get pod probe -o jsonpath='{.status.phase}')
  if [[ $phase == Succeeded ]]; then
    kubectl -n "$NS" logs probe
    [[ $(kubectl get namespace "$NS" -o jsonpath='{.metadata.labels.app\.kubernetes\.io/managed-by}') == mateclaw-dbcheck ]]
    kubectl delete namespace "$NS" --wait=false
    exit 0
  fi
  [[ $phase != Failed ]] || { diagnose; exit 1; }
  sleep 2
done
diagnose
exit 1
