# MateClaw PolarDB-X / Kubernetes pre-adaptation

This directory is a pre-adaptation baseline for:

- Alibaba Cloud Linux nodes
- Hygon / `amd64` CPU architecture
- Kubernetes 1.30
- an external PolarDB-X endpoint in MySQL 8.0 compatibility mode

It is not a production acceptance result. A real PolarDB-X instance and the
target Kubernetes cluster are still required for migration, SQL, network,
storage, security, and performance verification.

## Before deployment

1. Replace both registry placeholders in `kustomization.yaml`.
2. Replace the PolarDB-X host and public URL placeholders in `configmap.yaml`.
3. Confirm the cluster's default StorageClass. The baseline requests one
   `ReadWriteOnce` 50 Gi volume and deliberately runs one application replica.
4. Create the required secret without committing credentials. For example:

   ```sh
   kubectl create namespace mateclaw
   kubectl -n mateclaw create secret generic mateclaw-secrets \
     --from-literal=DB_USERNAME='<polardbx-user>' \
     --from-literal=DB_PASSWORD='<polardbx-password>' \
     --from-literal=JWT_SECRET='<random-32+-character-value>' \
     --from-literal=MATECLAW_SETTING_KEY='<different-random-value>' \
     --from-literal=MATECLAW_ADMIN_PASSWORD='<initial-admin-password>' \
     --from-literal=MATECLAW_MDM_API_KEY='<random-32+-character-value>' \
     --from-literal=SEARXNG_SECRET='<third-random-value>'
   ```

   `secret.example.yaml` documents the required keys but must not be applied
   with placeholder values.

   To enable direct MDM ingestion, set `MATECLAW_MDM_ENABLED` to `"true"` in
   `configmap.yaml`. Keep `MATECLAW_MDM_REQUIRE_VERSION` set to `"true"` in
   production. The sender must provide the same API key in `X-MDM-API-Key`.

5. If the vendor supplies a complete JDBC URL, add `DB_JDBC_URL` to the secret
   and expose that key to the application. Otherwise the profile builds the URL
   from `DB_HOST`, `DB_PORT`, and `DB_NAME`.
6. Confirm whether the target platform uses Nginx Ingress, Alibaba Cloud SLB,
   or a corporate gateway. `ingress.example.yaml` is intentionally not part of
   the default kustomization.

## Apply

Render the resources first, then apply them:

```sh
kubectl kustomize deploy/k8s
kubectl apply -k deploy/k8s
kubectl -n mateclaw rollout status deployment/mateclaw-searxng
kubectl -n mateclaw rollout status deployment/mateclaw-server
```

## PolarDB-X validation gate

The `polardbx` Spring profile reuses the project's MySQL migration set. Before
production acceptance, validate all Flyway migrations against the assigned
PolarDB-X version, with special attention to:

- generated columns;
- `INFORMATION_SCHEMA` reads;
- prepared DDL statements;
- indexes and unique constraints;
- JSON and large text columns;
- transaction isolation and concurrent updates;
- pagination and batch writes.

`DB_FLYWAY_ENABLED=false` is a diagnostic escape hatch only. Do not use it to
skip schema governance in production.

## Current topology

The Kubernetes baseline runs two images: MateClaw and SearXNG. PostgreSQL is no
longer deployed because the application connects to the managed PolarDB-X
endpoint. Application files remain on the `mateclaw-data` PVC.

## Integrated test images — 2026-12-01

Portal and UC use `1.8.0-prod-20261201` images built from the current workspace.
The tag is shared with the production candidate. Test environment addresses,
credentials and database settings continue to come from the test configuration.
The portal image includes the Origin:null logout fix and rebuilt frontend.

Kustomize renders these full images without the temporary patch resources.
Existing test deployments need the dedicated portal-integrated-image-patch.json
when adopting the image, so that the image change and removal of the old patch
initContainer, its two volumes and /app/app.jar mount happen together.
The patch preserves the data volume and existing environment configuration.

The shared-center stage.sh installs UC only. Rebuild its embedded installer with
package.py whenever changing its source files. It preserves existing keys.

The generic stack includes template database/Secret/PVC inputs. Use the dedicated
image patches for an existing test cluster. Back up live deployment configuration
and the database before upgrading, then import both images on eligible workers.
The local test delivery package contains the patches and upgrade instructions.
Production IAM and test IAM acceptance are performed against their own settings.
