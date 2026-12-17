# Local Docker and Kubernetes smoke test

This overlay runs a disposable two-node Kubernetes 1.30 cluster with Kind. It
uses MySQL 8 as a protocol-compatible stand-in while the real PolarDB-X test
instance is unavailable.

It validates:

- both project images build for `linux/amd64`;
- the images can be loaded into a two-node Kubernetes cluster;
- MateClaw, SearXNG, Service discovery, health probes, and Flyway startup work;
- the application is reachable at `http://localhost:18080`.

It does not validate PolarDB-X-specific SQL, Alibaba Cloud Linux, Hygon CPU,
SLB, cloud EBS/NAS behavior, or the full Playwright browser runtime. The local
smoke build reuses the cached Ubuntu-based Maven/JDK image to avoid downloading
the multi-gigabyte browser image; production builds keep the pinned Playwright
base by default. The local
MySQL and application data are disposable and are deleted with the Kind cluster.

Run from the repository root inside WSL Ubuntu:

```bash
bash scripts/local-k8s-smoke.sh
```

When testing is finished, pause the two Kind nodes to release their CPU and
memory without deleting the cluster or rebuilt images:

```bash
bash scripts/local-k8s-pause.sh
```

Resume the same cluster later with:

```bash
bash scripts/local-k8s-resume.sh
```

To remove the cluster:

```bash
kind delete cluster --name mateclaw-local
bash scripts/local-k8s-keepalive.sh stop
```
