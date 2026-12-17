#!/usr/bin/env bash
# Temporary, isolated probes only. No portal JVM, database, host mounts or Secrets.
set -Eeuo pipefail
[[ $(hostnamectl --static) == mateclaw-prod-control ]] || { echo 'Run on 213 control only.'; exit 1; }
NS="mateclaw-netcheck-$(date +%Y%m%d%H%M%S)"
IMAGE='registry.example.com/mateclaw/mateclaw-server:1.8.0-polardbx-ciic-ai-20261023-isolation'
NODES=(mateclaw-prod-control mateclaw-prod-worker1 mateclaw-prod-worker2)
PODS=(probe-control probe-worker1 probe-worker2)
diagnose() {
  echo "NETWORK_TEST_FAILED. Test resources retained in namespace: $NS" >&2
  kubectl -n "$NS" get pods -o wide || true
  kubectl -n "$NS" get events --sort-by=.metadata.creationTimestamp | tail -25 || true
  echo "Do not reset the cluster. Send this diagnostic output, not credentials." >&2
}
trap diagnose ERR

SERVER_CODE='from http.server import BaseHTTPRequestHandler,HTTPServer
class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        body=b"MATECLAW_NETWORK_TEST_OK\n"
        self.send_response(200)
        self.send_header("Content-Type","text/plain")
        self.send_header("Content-Length",str(len(body)))
        self.end_headers()
        self.wfile.write(body)
HTTPServer(("0.0.0.0",18088),Handler).serve_forever()'
CLIENT_CODE='import sys,urllib.request
reply=urllib.request.build_opener(urllib.request.ProxyHandler({})).open(sys.argv[1],timeout=10).read()
assert reply==b"MATECLAW_NETWORK_TEST_OK\n",repr(reply)
print("PASS",sys.argv[1])'
DNS_CODE='import socket,sys
actual=socket.gethostbyname("kubernetes.default.svc.cluster.local")
assert actual==sys.argv[1],(actual,sys.argv[1])
print("DNS_PASS",actual)'

# A new namespace per run prevents touching existing resources on retries.
kubectl create namespace "$NS"
kubectl label namespace "$NS" app.kubernetes.io/managed-by=mateclaw-netcheck pod-security.kubernetes.io/enforce=restricted
echo "Test namespace: $NS"
for i in 0 1 2; do
  node=${NODES[$i]}
  pod=${PODS[$i]}
  [[ $(kubectl get node "$node" -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}') == True ]]
  overrides=$(printf '{"apiVersion":"v1","spec":{"nodeSelector":{"kubernetes.io/hostname":"%s"},"automountServiceAccountToken":false,"terminationGracePeriodSeconds":3,"tolerations":[{"key":"node-role.kubernetes.io/control-plane","operator":"Exists","effect":"NoSchedule"}],"securityContext":{"runAsNonRoot":true,"runAsUser":10001,"runAsGroup":10001,"seccompProfile":{"type":"RuntimeDefault"}},"containers":[{"name":"%s","securityContext":{"allowPrivilegeEscalation":false,"readOnlyRootFilesystem":true,"capabilities":{"drop":["ALL"]}},"resources":{"requests":{"cpu":"10m","memory":"32Mi"},"limits":{"cpu":"200m","memory":"128Mi"}},"readinessProbe":{"httpGet":{"path":"/","port":18088},"periodSeconds":2,"timeoutSeconds":2}}]}}' "$node" "$pod")
  kubectl -n "$NS" run "$pod" --image="$IMAGE" --image-pull-policy=Never --restart=Never --override-type=strategic --overrides="$overrides" --command -- python3 -B -u -c "$SERVER_CODE"
  kubectl -n "$NS" expose pod "$pod" --name="$pod" --port=18088 --target-port=18088
done
kubectl -n "$NS" wait --for=condition=Ready pod --all --timeout=180s
API_IP=$(kubectl -n default get service kubernetes -o jsonpath='{.spec.clusterIP}')
for i in 0 1 2; do
  source=${PODS[$i]}
  kubectl -n "$NS" exec "$source" -- python3 -B -c "$DNS_CODE" "$API_IP"
  for j in 0 1 2; do
    [[ $i != "$j" ]] || continue
    target=${PODS[$j]}
    target_ip=$(kubectl -n "$NS" get pod "$target" -o jsonpath='{.status.podIP}')
    echo "Checking ${NODES[$i]} -> ${NODES[$j]}"
    kubectl -n "$NS" exec "$source" -- python3 -B -c "$CLIENT_CODE" "http://$target_ip:18088/"
    kubectl -n "$NS" exec "$source" -- python3 -B -c "$CLIENT_CODE" "http://$target.$NS.svc.cluster.local:18088/"
  done
done
echo 'CLUSTER_NETWORK_TEST_PASS: 6 directed cross-node Pod paths, 6 Service/DNS paths, 3 API Service DNS checks.'
[[ $(kubectl get namespace "$NS" -o jsonpath='{.metadata.labels.app\.kubernetes\.io/managed-by}') == mateclaw-netcheck ]]
kubectl delete namespace "$NS" --wait=false
echo 'Cleanup requested for test namespace only. No production database or portal was started.'
