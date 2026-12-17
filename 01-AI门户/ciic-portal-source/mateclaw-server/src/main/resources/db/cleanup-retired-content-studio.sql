-- Enterprise-only distribution: remove the retired public-content studio.
DELETE FROM mate_agent_tool
WHERE tool_name IN (
    'wechat_article_extract',
    'gzh_publish',
    'xhs_publish',
    'gzh_package',
    'xhs_package',
    'content_item',
    'compliance_scan'
);

UPDATE mate_tool
SET enabled = FALSE, deleted = 1, update_time = CURRENT_TIMESTAMP
WHERE id IN (
    1000000630,
    1000000631,
    1000000632,
    1000000633,
    1000000635,
    1000000636,
    1000000637
);

UPDATE mate_cron_job
SET enabled = FALSE, deleted = 1, update_time = CURRENT_TIMESTAMP
WHERE id IN (1000100020, 1000100021);

UPDATE mate_agent
SET enabled = FALSE, deleted = 1, update_time = CURRENT_TIMESTAMP
WHERE id = 1000000640;

DELETE FROM mate_system_setting
WHERE setting_key LIKE 'weixinoa.%';

DROP TABLE IF EXISTS mate_content_item;
