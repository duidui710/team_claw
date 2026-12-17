-- Enterprise-office default: remove high-risk/developer/media capabilities
-- from the built-in general assistant. Renderers and read-only office tools
-- are intentionally left unchanged as on-demand capabilities.
UPDATE mate_agent_tool
SET enabled = FALSE
WHERE agent_id IN (
    SELECT id FROM mate_agent
    WHERE name IN ('通用助手', 'General Assistant')
)
AND tool_name IN (
    'BrowserUseTool',
    'CodeExecuteTool',
    'CronJobTool',
    'EditFileTool',
    'ImageGenerateTool',
    'LocalFileTools',
    'LocalShellTool',
    'MateClawDocTool',
    'ScreenshotTool',
    'SessionListTool',
    'SessionSendTool',
    'ShellExecuteTool',
    'SkillFileTool',
    'SkillScriptTool',
    'VideoGenerateTool',
    'WriteFileTool'
);

UPDATE mate_agent_skill
SET enabled = FALSE
WHERE agent_id IN (
    SELECT id FROM mate_agent
    WHERE name IN ('通用助手', 'General Assistant')
)
AND skill_id IN (
    SELECT id FROM mate_skill
    WHERE name IN (
        'architecture-diagram',
        'arxiv',
        'ascii-art',
        'baoyu-comic',
        'baoyu-infographic',
        'browser_cdp',
        'browser_visible',
        'channel_message',
        'chat_with_agent',
        'ckjia-shopping',
        'claude-design',
        'cron',
        'design-md',
        'dspy',
        'guidance',
        'gzh_article',
        'himalaya',
        'research-paper-writing'
    )
);
