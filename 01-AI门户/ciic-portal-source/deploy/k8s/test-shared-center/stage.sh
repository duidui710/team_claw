#!/usr/bin/env bash
set -Eeuo pipefail
set +x
umask 077
mode=${1:-check}
case "$mode" in check|start|verify) ;; *) echo "Usage: bash stage.sh check|start|verify" >&2; exit 2;; esac
cd "$(dirname "$0")"
die() { echo "STOP: $*" >&2; exit 1; }
[[ $(hostname -s) == mateclaw-test-control ]] || die "Run on mateclaw-test-control (10.15.0.58)."
for cmd in kubectl flock openssl curl sha256sum base64; do command -v "$cmd" >/dev/null || die "Missing command: $cmd"; done
exec 9>/run/lock/user-center-test-stage.lock
flock -n 9 || die "Another test-stage command is running."
export KUBECONFIG=/etc/kubernetes/admin.conf
k() { kubectl -n mateclaw "$@"; }
check_owned() {
    local resource=$1 owner existing
    existing=$(k get "$resource" --ignore-not-found -o name)
    if [[ -n $existing ]]; then
        owner=$(k get "$resource" -o go-template='{{index .metadata.labels "app.kubernetes.io/managed-by"}}')
        [[ $owner == uc-test-stage ]] || die "Existing $resource belongs to another deployment."
    fi
}

portal_ready() {
    [[ $(k get deploy mateclaw-server -o jsonpath='{.status.readyReplicas}') =~ ^[1-9][0-9]*$ ]] || die "Portal has no Ready replica."
}
echo "Checking test worker, portal and database settings..."
portal_ready
[[ $(kubectl get node mateclaw-test-worker -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}') == True ]] || die "Test worker is not Ready."

portal_pod=$(k exec deployment/mateclaw-server -c mateclaw-server -- hostname)
k get pod "$portal_pod" -o name >/dev/null
stage_tmp=$(mktemp -d)
trap 'rm -rf -- "$stage_tmp"' EXIT

# The database schema can be read through the driver and JDK already present in the portal pod.
# Only a short-lived private /tmp directory is used in that pod.
schema() {
    k exec -i "$portal_pod" -c mateclaw-server -- sh -ec '
        work=$(mktemp -d /tmp/uc-schema.XXXXXX)
        trap '\''rm -rf "$work"'\'' EXIT
        cd "$work"
        connector=$(jar tf /app/app.jar 2>/dev/null | grep "^BOOT-INF/lib/mysql-connector-j-.*\.jar$" | head -1)
        test -n "$connector"
        jar xf /app/app.jar "$connector" 2>/dev/null
        cat > CheckCenterSchema.java
        if ! java -cp "$connector" CheckCenterSchema.java "$@" 2>probe.log; then
            sed -n "/^Exception in thread .*java.lang.IllegalStateException:/p; /^Database check failed/p" probe.log >&2
            echo "STOP: database connection preflight failed." >&2
            exit 1
        fi
    ' sh "$1" <CheckCenterSchema.java
}
verify_running() {
    if ! k rollout status deployment/user-center-server --timeout=5m; then
        k get pods -l app.kubernetes.io/name=user-center-server -o wide
        pod=$(k get pods -l app.kubernetes.io/name=user-center-server -o jsonpath='{.items[0].metadata.name}' 2>/dev/null || true)
        if [[ -n $pod ]]; then
            k get events --field-selector "involvedObject.name=$pod,type=Warning" -o custom-columns='REASON:.reason' || true
            # Classify common failures without sending application logs or connection strings to the terminal.
            errors=$( { k logs "$pod" --previous --tail=120 2>/dev/null || true; k logs "$pod" --tail=120 2>/dev/null || true; } |
                grep -Eio 'access denied|command denied|permission denied|communications link failure|connection refused|SQL State *: *[A-Z0-9]+|Error Code *: *[0-9]+|OutOfMemoryError|Unsupported Database' | sort -u || true)
            [[ -z $errors ]] || printf 'Startup diagnostics:\n%s\n' "$errors"
        fi
        die "Rollout did not become Ready. Inspect the center pod events and logs on the control node."
    fi
    schema verify | grep -Fx SCHEMA_READY
    health=$(curl --noproxy '*' -fsS --connect-timeout 5 --max-time 15 http://10.15.0.58:30090/ucenter/actuator/health)
    [[ $health =~ \"status\"[[:space:]]*:[[:space:]]*\"UP\" ]] || die "NodePort did not report UP."
    portal_ready
    k get deployment user-center-server mateclaw-server
    echo "USER_CENTER_READY"
}
deployment=$(k get deployment/user-center-server --ignore-not-found -o name)
if [[ -n $deployment ]]; then
    echo "Existing user center: verifying the running service."
    verify_running
    [[ $mode != check ]] || echo CHECK_OK
    exit 0
fi
[[ $mode != verify ]] || die "Cannot verify: user-center-server is not installed."

settings=secret/user-center-test-settings
for obj in "$settings" configmap/user-center-config service/user-center-server deployment/user-center-server; do
    check_owned "$obj"
done
key_refs=$(k get secret mateclaw-secrets -o go-template='{{if and (index .data "DB_USERNAME") (index .data "DB_PASSWORD")}}present{{end}}')
[[ $key_refs == present ]] || die "Database key references unavailable in mateclaw-secrets."
# Compare the two credential sources without displaying their contents.
for key in DB_USERNAME DB_PASSWORD; do
    expected=$(k get secret mateclaw-secrets -o "jsonpath={.data.$key}" | base64 -d | sha256sum)
    effective=$(k exec "$portal_pod" -c mateclaw-server -- sh -ec 'case "$1" in DB_USERNAME) printf %s "$DB_USERNAME";; DB_PASSWORD) printf %s "$DB_PASSWORD";; esac | sha256sum' sh "$key")
    [[ ${effective%% *} == "${expected%% *}" ]] || die "The current portal and its Kubernetes Secret disagree on $key."
done
# Capture sensitive JDBC options privately. Use exactly this pod for metadata checks.
schema plan >"$stage_tmp/plan"
IFS= read -r db_url <"$stage_tmp/plan"
[[ $db_url == jdbc:mysql://* ]] || die "Portal JDBC settings could not be resolved."
db_files=()
while IFS= read -r file; do db_files+=("$file"); done < <(tail -n +2 "$stage_tmp/plan")
# UC_CA_CONFIGMAP is an operator-owned reference. Read exactly its selected key.
# When absent, install a content-addressed copy of the portal's verified public CA.
ca_path=/app/data/tls/ApsaraDB-CA-Chain.jks
ca_create=
prepare_ca() {
    local existing expected actual kind key requested=${UC_CA_CONFIGMAP_KEY:-}
    schema export-ca | base64 -d >"$stage_tmp/certificate"
    [[ -s $stage_tmp/certificate ]] || die "Portal database CA was empty."
    expected=$(sha256sum "$stage_tmp/certificate"); expected=${expected%% *}
    if [[ -z ${UC_CA_CONFIGMAP:-} ]]; then
        UC_CA_CONFIGMAP=uc-test-db-ca-${expected:0:20}
        requested=certificate
        ca_create="$stage_tmp/ca.json"
    fi
    [[ $UC_CA_CONFIGMAP =~ ^[a-z0-9]([-a-z0-9.]*[a-z0-9])?$ ]] || die "Invalid UC_CA_CONFIGMAP name."
    [[ -z $requested || $requested =~ ^[a-zA-Z0-9._-]+$ ]] || die "Invalid UC_CA_CONFIGMAP_KEY."
    existing=$(k get "configmap/$UC_CA_CONFIGMAP" --ignore-not-found -o name)
    if [[ -n $existing ]]; then
        ca_create=
        k get "$existing" -o go-template='{{range $k,$v := .binaryData}}{{printf "binaryData %s\n" $k}}{{end}}{{range $k,$v := .data}}{{printf "data %s\n" $k}}{{end}}' >"$stage_tmp/ca-keys"
        if [[ -z $requested ]]; then
            for key in "${ca_path##*/}" certificate; do
                if grep -Fqx "binaryData $key" "$stage_tmp/ca-keys" || grep -Fqx "data $key" "$stage_tmp/ca-keys"; then
                    requested=$key
                    break
                fi
            done
            if [[ -z $requested && $(wc -l <"$stage_tmp/ca-keys") -eq 1 ]]; then
                read -r kind requested <"$stage_tmp/ca-keys"
            fi
        fi
        [[ -n $requested ]] || die "Set UC_CA_CONFIGMAP_KEY to the database CA key in $UC_CA_CONFIGMAP."
        if grep -Fqx "binaryData $requested" "$stage_tmp/ca-keys"; then
            actual=$(k get "$existing" -o "go-template={{index .binaryData "$requested"}}" | base64 -d | sha256sum)
        elif grep -Fqx "data $requested" "$stage_tmp/ca-keys"; then
            actual=$(k get "$existing" -o "go-template={{index .data "$requested"}}" | sha256sum)
        else
            die "Selected CA key missing in $UC_CA_CONFIGMAP."
        fi
        [[ ${actual%% *} == "$expected" ]] || die "Selected CA in $UC_CA_CONFIGMAP differs from the running portal's truststore."
    elif [[ -z $ca_create ]]; then
        die "The specified UC_CA_CONFIGMAP does not exist in mateclaw."
    else
        k create configmap "$UC_CA_CONFIGMAP" --from-file="certificate=$stage_tmp/certificate" --dry-run=client -o json |
            python3 -c 'import json,sys; m=json.load(sys.stdin); m["immutable"]=True; json.dump(m,sys.stdout)' >"$ca_create"
        k create -f "$ca_create" --dry-run=server >/dev/null
    fi
    export UC_CA_CONFIGMAP
    export UC_CA_CONFIGMAP_KEY="$requested"
}
workloads=(-f workload.yaml)
if (( ${#db_files[@]} )); then
    command -v python3 >/dev/null || die "python3 is needed to reuse the portal database certificate mount."
    for file in "${db_files[@]}"; do
        if [[ $file == "$ca_path" ]]; then prepare_ca; fi
    done
    sed '/^apiVersion: apps\/v1/,$d' workload.yaml >"$stage_tmp/network.yaml"
    sed -n '/^apiVersion: apps\/v1/,$p' workload.yaml >"$stage_tmp/deployment.yaml"
    k create --dry-run=client -f "$stage_tmp/deployment.yaml" -o json >"$stage_tmp/base.json"
    k get pod "$portal_pod" -o json | python3 mount-db-files.py "$stage_tmp/base.json" "${db_files[@]}" >"$stage_tmp/deployment.json"
    workloads=(-f "$stage_tmp/network.yaml" -f "$stage_tmp/deployment.json")
fi
echo "Test database endpoint verified from the running portal configuration."
has_settings=$(k get "$settings" --ignore-not-found -o name)
deployment=$(k get deploy/user-center-server --ignore-not-found -o name)
if [[ -n $has_settings ]]; then
    saved=$(k get "$settings" -o jsonpath='{.data.UC_DB_URL}' | base64 -d)
    [[ $saved == "$db_url" ]] || die "Existing center settings refer to a different database configuration."
elif [[ -n $deployment ]]; then
    die "Center deployment exists without its original encryption keys."
fi
state=$(schema "$([[ $mode == verify ]] && echo verify || echo check)")
echo "$state"
case "$state" in
    SCHEMA_EMPTY) ;;
    SCHEMA_READY) [[ -n $has_settings ]] || die "Center tables exist without this installation's keys. Check their origin.";;
    *) die "Unexpected database check result.";;
esac

manager=uc-test-stage
apply_args=(apply --server-side --field-manager="$manager" "${workloads[@]}")
if [[ $mode != verify ]]; then
    k "${apply_args[@]}" --dry-run=server >/dev/null
fi
if [[ $mode == check ]]; then
    echo "CHECK_OK"
    exit
fi

if [[ $mode == start ]]; then
    if [[ -n $ca_create ]]; then k create -f "$ca_create"; fi
    if [[ -z $has_settings ]]; then
        echo "Creating persistent center keys in the test namespace..."
        # Never place a key value in process arguments, terminal output, or an uploaded file.
        {
            printf 'UC_DB_URL=%s\nUC_ADMIN_USERNAME=ucadmin\n' "$db_url"
            printf 'UC_ENCRYPTION_KEY='; openssl rand -base64 32
            for key in UC_ADMIN_PASSWORD UC_PORTAL_CLIENT_SECRET UC_PORTAL_DIRECTORY_SECRET UC_SAMPLE_CLIENT_SECRET UC_SAMPLE_DIRECTORY_SECRET UC_MDM_API_KEY; do
                printf '%s=' "$key"; openssl rand -hex 32
            done
        } | k create secret generic user-center-test-settings --from-env-file=/dev/stdin --dry-run=client -o json |
            kubectl label --local -f - app.kubernetes.io/managed-by="$manager" -o json |
            k create -f - >/dev/null
    fi
    # Reconcile existing test installations too. Persistent keys are reused;
    # server-side ownership conflicts still stop rather than being forced.
    k "${apply_args[@]}"
fi

verify_running
