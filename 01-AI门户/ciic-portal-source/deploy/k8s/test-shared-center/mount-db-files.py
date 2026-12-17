"""Read a portal Pod from stdin; print workload.json with only the named JDBC files mounted."""
import json
import os
import re
import sys


PORTAL_CA_PATH = "/app/data/tls/ApsaraDB-CA-Chain.jks"


def named(entries, name):
    found = [e for e in entries if e.get("name") == name]
    if len(found) != 1:
        raise ValueError("Expected exactly one " + name)
    return found[0]


def contains(directory, path):
    return path == directory or path.startswith(directory.rstrip("/") + "/")


def select_key(source, path, mode, projected):
    for kind in ("configMap", "secret"):
        if kind not in source:
            continue
        ref = source[kind]
        name = ref.get("name" if projected or kind == "configMap" else "secretName")
        items = ref.get("items", [])
        if not items and path not in (".", "..") and re.fullmatch(r"[a-zA-Z0-9._-]+", path):
            items = [{"key": path, "path": path}]
        return [(kind, name, item["key"], item.get("mode", mode))
                for item in items if item["path"] == path]
    # A different projection could supply the same filename. Never copy its contents.
    for value in source.values():
        if isinstance(value, dict) and (value.get("path") == path or any(
                item["path"] == path for item in value.get("items", []))):
            raise ValueError("The requested file uses a non-certificate Kubernetes projection")
    return []


def file_volume(pod, portal, path, name):
    # The portal may store this file on its data PVC or another pod-local volume.
    # The launcher checked the running portal's truststore before copying its bytes.
    ca = os.environ.get("UC_CA_CONFIGMAP")
    if path == PORTAL_CA_PATH and ca:
        key = os.environ.get("UC_CA_CONFIGMAP_KEY") or "certificate"
        if (len(ca) > 253 or any(not re.fullmatch(r"[a-z0-9](?:[-a-z0-9]*[a-z0-9])?", part)
                                 for part in ca.split("."))
                or not re.fullmatch(r"[a-zA-Z0-9._-]+", key)):
            raise ValueError("Invalid database CA ConfigMap name or key")
        return {"name": name, "configMap": {"name": ca, "items": [
            {"key": key, "path": "certificate", "mode": 0o444}
        ]}}
    mounts = [m for m in portal.get("volumeMounts", []) if contains(m["mountPath"], path)]
    if not mounts:
        raise ValueError("No portal volume supplies " + path + ". Check for an image-installed CA file.")
    mount = max(mounts, key=lambda m: len(m["mountPath"]))
    if mount.get("subPathExpr"):
        raise ValueError("Resolve the portal's dynamic subPathExpr for " + path)
    suffix = os.path.relpath(path, mount["mountPath"])
    relative = os.path.normpath(os.path.join(mount.get("subPath", ""), suffix))
    volume = named(pod["spec"]["volumes"], mount["name"])
    projected = "projected" in volume
    if projected:
        sources = volume["projected"]["sources"]
        mode = volume["projected"].get("defaultMode", 0o644)
    elif "secret" in volume or "configMap" in volume:
        sources = [volume]
        mode = volume.get("secret", volume.get("configMap", {})).get("defaultMode", 0o644)
    else:
        raise ValueError("Portal certificate is on an unsupported volume at " + path)
    candidates = [candidate for src in sources for candidate in select_key(src, relative, mode, projected)]
    if len(candidates) != 1:
        raise ValueError("Cannot identify a single Secret or ConfigMap key for " + path)
    kind, owner, key, mode = candidates[0]
    if not owner or key.lower() == "token" or owner.startswith("kube-api-access-"):
        raise ValueError("Invalid certificate source for " + path)
    if not 0 <= mode <= 0o777 or mode & 0o444 == 0:
        raise ValueError("Check read permissions for " + path)
    ref = {"name" if kind == "configMap" else "secretName": owner,
           "items": [{"key": key, "path": "certificate", "mode": mode}]}
    return {"name": name, kind: ref}


def main():
    if len(sys.argv) < 2:
        raise ValueError("Expected a workload JSON file followed by certificate paths")
    pod = json.load(sys.stdin)
    with open(sys.argv[1]) as stream:
        workload = json.load(stream)
    objects = workload["items"] if workload.get("kind") == "List" else [workload]
    deployments = [o for o in objects if o["kind"] == "Deployment"
                   and o["metadata"]["name"] == "user-center-server"]
    if len(deployments) != 1 or pod.get("kind") != "Pod":
        raise ValueError("Expected the portal Pod and one user-center-server Deployment")
    deployment = deployments[0]
    if pod["metadata"].get("namespace") != "mateclaw" or deployment["metadata"].get("namespace") != "mateclaw":
        raise ValueError("Expected both resources in the mateclaw namespace")
    portal = named(pod["spec"]["containers"], "mateclaw-server")
    spec = deployment["spec"]["template"]["spec"]
    center = named(spec["containers"], "user-center-server")
    for index, path in enumerate(sorted(set(sys.argv[2:]))):
        if (not path.startswith("/") or path.startswith("//") or path == "/" or
                os.path.normpath(path) != path or not path.isprintable() or
                contains("/var/run/secrets/kubernetes.io/serviceaccount", path)):
            raise ValueError("Expected an absolute normalized JDBC certificate file path")
        name = "uc-jdbc-file-" + str(index)
        if any(v["name"] == name for v in spec.get("volumes", [])) or any(
                contains(m["mountPath"], path) or contains(path, m["mountPath"])
                for m in center.get("volumeMounts", [])):
            raise ValueError("An existing center volume overlaps " + path)
        spec.setdefault("volumes", []).append(file_volume(pod, portal, path, name))
        center.setdefault("volumeMounts", []).append(
            {"name": name, "mountPath": path, "subPath": "certificate", "readOnly": True})
    json.dump(workload, sys.stdout)
    print()


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError) as exc:
        sys.exit("STOP: JDBC certificate mounts: " + str(exc))
