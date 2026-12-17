# MateClaw release checklist

A release is allowed only when every required item below is checked on the exact commit being tagged.

## Automated gates

- [ ] GitHub Actions `CI` is green for the release commit.
- [ ] Frontend lint, Snowflake precision scan, unit tests, typecheck and production build pass.
- [ ] Full Maven reactor `verify` passes on Java 21 with an isolated in-memory H2 database.
- [ ] PostgreSQL smoke CI applies every Flyway migration and starts the application against PostgreSQL 16.
- [ ] WebChat and Desktop production builds pass.
- [ ] Docker image builds with frontend type checks and backend tests enabled.
- [ ] Trivy reports no unfixed high/critical dependency, configuration or committed-secret findings.
- [ ] CycloneDX SBOM artifact is attached to the CI run.
- [ ] Maven, UI, WebChat, Desktop and `vX.Y.Z` tag versions match.

## Data and deployment gates

- [ ] Back up the database and `/app/data`, then restore both into a clean environment.
- [ ] Existing MySQL data is exported and migrated before the PostgreSQL Compose stack is started.
- [ ] Run all Flyway migrations against a copy of the production database with checksum validation enabled.
- [ ] Exercise rollback by restoring the backup and starting the previous application version.
- [ ] Set unique strong values for all required database and application secrets in `.env`.
- [ ] Set `MATECLAW_ADMIN_PASSWORD`; verify the seed `admin / admin123` login is rejected.
- [ ] Set explicit CORS origins and the public base URL.
- [ ] Confirm PostgreSQL, SearXNG and MateClaw health checks become healthy after a cold start.

## Product regression gates

- [ ] A normal answer is persisted and rendered exactly once.
- [ ] Knowledge sources appear only after retrieved knowledge was actually used.
- [ ] Every displayed knowledge source opens the correct page or original file.
- [ ] Internet access is blocked unless both the system switch and composer switch authorize it.
- [ ] Canvas preserves the existing document across follow-up edits and page reloads.
- [ ] Canvas Markdown, Word and PDF exports open correctly with Chinese text, headings, lists and tables.
- [ ] Stop, retry, refresh and reconnect flows do not create duplicate or partial final messages.
- [ ] Concurrent users cannot access each other's conversations, knowledge bases or generated files.

## Desktop and operational gates

- [ ] Windows installers are signed and install, upgrade and uninstall successfully on clean x64 and arm64 hosts.
- [ ] macOS packages are signed, notarized and accepted by Gatekeeper on clean x64 and arm64 hosts.
- [ ] Logs contain no access tokens, provider keys, database passwords or document bodies.
- [ ] Alerts cover service health, error rate, database pool exhaustion, disk space and long-lived SSE connections.
- [ ] Release notes describe migrations, required environment variables, known issues and rollback steps.
