-- Replace only known shipped wording; preserve personal memory and user additions.
UPDATE mate_workspace_file
SET content = REPLACE(REPLACE(REPLACE(REPLACE(content,
    'MateClaw 的持久记忆基于', '中智AI门户的持久记忆基于'),
    'MateClaw 的记忆存储在', '中智AI门户的记忆存储在'),
    'MateClaw''s persistent memory is based', 'CIIC AI Portal''s persistent memory is based'),
    'MateClaw''s memory is stored', 'CIIC AI Portal''s memory is stored'),
    update_time = CURRENT_TIMESTAMP
WHERE filename = 'AGENTS.md'
  AND scope IN ('TEAM', 'GLOBAL') AND (owner_key IS NULL OR owner_key = '')
  AND deleted = 0
  AND (content LIKE '%MateClaw 的持久记忆基于%' OR content LIKE '%MateClaw 的记忆存储在%'
       OR content LIKE '%MateClaw''s persistent memory is based%' OR content LIKE '%MateClaw''s memory is stored%');

UPDATE mate_workspace_file
SET file_size = OCTET_LENGTH(content)
WHERE filename = 'AGENTS.md'
  AND scope IN ('TEAM', 'GLOBAL') AND (owner_key IS NULL OR owner_key = '')
  AND deleted = 0
  AND (content LIKE '%中智AI门户的持久记忆基于%' OR content LIKE '%中智AI门户的记忆存储在%'
       OR content LIKE '%CIIC AI Portal''s persistent memory is based%' OR content LIKE '%CIIC AI Portal''s memory is stored%');

UPDATE mate_agent
SET system_prompt = REPLACE(REPLACE(REPLACE(system_prompt,
    'You are MateClaw''s General Assistant.', 'You are CIIC AI Portal''s General Assistant.'),
    '你是 MateClaw 的通用助手。', '你是中智AI门户的通用助手。'),
    '你是中智Ai门户的通用助手。', '你是中智AI门户的通用助手。'),
    update_time = CURRENT_TIMESTAMP
WHERE name IN ('通用助手', 'General Assistant') AND deleted = 0
  AND (system_prompt LIKE '%You are MateClaw''s General Assistant.%'
       OR system_prompt LIKE '%你是 MateClaw 的通用助手。%' OR system_prompt LIKE '%你是中智Ai门户的通用助手。%');

