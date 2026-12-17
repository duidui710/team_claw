-- 在门户和用户中心共用的生产库中执行。仅返回配置项名称和匹配数量，不输出配置原文。
SELECT 'oauth2_registered_client.redirect_uris' AS field_name, COUNT(*) AS old_domain_rows
  FROM oauth2_registered_client WHERE LOWER(redirect_uris) REGEXP '(^|[^a-z0-9_.-])ai[.]ciic[.]com[.]?($|[^a-z0-9_.-])'
UNION ALL
SELECT 'oauth2_registered_client.post_logout_redirect_uris', COUNT(*)
  FROM oauth2_registered_client WHERE LOWER(post_logout_redirect_uris) REGEXP '(^|[^a-z0-9_.-])ai[.]ciic[.]com[.]?($|[^a-z0-9_.-])'
UNION ALL
SELECT 'mate_model_provider.base_url', COUNT(*)
  FROM mate_model_provider WHERE LOWER(base_url) REGEXP '(^|[^a-z0-9_.-])ai[.]ciic[.]com[.]?($|[^a-z0-9_.-])'
UNION ALL
SELECT 'mate_mcp_server.url', COUNT(*)
  FROM mate_mcp_server WHERE LOWER(url) REGEXP '(^|[^a-z0-9_.-])ai[.]ciic[.]com[.]?($|[^a-z0-9_.-])'
UNION ALL
SELECT 'mate_datasource.host', COUNT(*)
  FROM mate_datasource WHERE LOWER(host) REGEXP '(^|[^a-z0-9_.-])ai[.]ciic[.]com[.]?($|[^a-z0-9_.-])';
