Production portal initial start - 2026-10-26

Upload all files inside this folder to /data on 10.13.7.213.
Run: bash /data/start-portal.sh
Enter company-search APP_ID, API_KEY and API_SECRET when prompted; input is hidden.
Uses the application default company-search endpoint:
https://cbm-search-api.cn-huabei-1.xf-yun.com/biz/search
Keep company-only mode enabled. Correct credentials and outbound access must be tested in the UI.

Requires successful existing database preflight and the existing production ConfigMaps/Secrets.
Keeps database credentials, JWT/settings keys, admin password and scoped CA configuration.
First application start executes Flyway migrations in mateclaw_prod.
Does not repair/remove migration history or copy test data/configuration.
Uses one replica and Retain local PV on worker1:/data/mateclaw-prod.
PV capacity is declared for binding; it is not a filesystem quota or replicated storage.
Worker1 loss interrupts the portal; worker2 does not automatically contain its files.
Creates directories home/python/tmp/skills as UID10001; no recursive ownership changes.
Creates NodePort 30080 only after the application becomes Ready.
Does not change DNS, public gateway, security groups, or the /pantheon Git route.
The portal's /portal prefix must be preserved when configuring the company gateway later.

After PORTAL_POD_READY:
curl -i --max-time 15 http://10.13.7.214:30080/portal/actuator/health
Then verify login, model configuration, chat, upload, search and two-account data isolation.
The admin password is the one chosen during the initial production credential setup.
MDM remains disabled; production model keys are configured separately in the portal.
Cluster CIDR nonoverlap with all corporate networks remains unconfirmed.
No claim is made that public production acceptance or disaster recovery is complete.

On startup failure keep database/PV/Secrets. Inspect application logs; do not rerun bootstrap,
disable Flyway, enable auto-repair, or delete schema history to hide an error.
Do not upload credentials or diagnostic logs containing personal content to Git.
