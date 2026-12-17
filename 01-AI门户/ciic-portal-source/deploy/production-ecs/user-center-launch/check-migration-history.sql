-- Read-only. Expect zero rows. Do not update or repair migration history.
SELECT h.installed_rank,h.version,h.script,h.checksum,h.success,
       e.checksum AS expected_checksum
FROM mateclaw_prod.flyway_schema_history h
LEFT JOIN (
SELECT '1' AS version, 'V1__baseline_schema.sql' AS script, 1560794641 AS checksum
UNION ALL
SELECT '2' AS version, 'V2__workspace_base_path.sql' AS script, 118114164 AS checksum
UNION ALL
SELECT '3' AS version, 'V3__register_cron_job_tool.sql' AS script, 1165648428 AS checksum
UNION ALL
SELECT '4' AS version, 'V4__agent_thinking_level.sql' AS script, 777741573 AS checksum
UNION ALL
SELECT '5' AS version, 'V5__conversation_parent.sql' AS script, 352579355 AS checksum
UNION ALL
SELECT '6' AS version, 'V6__plugin_table.sql' AS script, 2006409985 AS checksum
UNION ALL
SELECT '7' AS version, 'V7__wiki_last_processed_hash.sql' AS script, -1971489246 AS checksum
UNION ALL
SELECT '8' AS version, 'V8__wiki_raw_progress.sql' AS script, 1867397328 AS checksum
UNION ALL
SELECT '9' AS version, 'V9__usage_cache_tokens.sql' AS script, -1709589281 AS checksum
UNION ALL
SELECT '10' AS version, 'V10__hook_system.sql' AS script, 110034786 AS checksum
UNION ALL
SELECT '11' AS version, 'V11__skill_synthesis.sql' AS script, 1606782686 AS checksum
UNION ALL
SELECT '12' AS version, 'V12__wiki_chunk_table.sql' AS script, -1565200628 AS checksum
UNION ALL
SELECT '13' AS version, 'V13__wiki_chunk_embedding.sql' AS script, -825813577 AS checksum
UNION ALL
SELECT '14' AS version, 'V14__embedding_model_config.sql' AS script, 986604184 AS checksum
UNION ALL
SELECT '15' AS version, 'V15__purge_unavailable_dashscope_models.sql' AS script, -1761375020 AS checksum
UNION ALL
SELECT '16' AS version, 'V16__purge_dot_version_dashscope_models.sql' AS script, 1222256548 AS checksum
UNION ALL
SELECT '20' AS version, 'V20__purge_soft_deleted_rows.sql' AS script, -1418131047 AS checksum
UNION ALL
SELECT '21' AS version, 'V21__provider_fallback_priority.sql' AS script, 1218404972 AS checksum
UNION ALL
SELECT '23' AS version, 'V23__wiki_relation_model.sql' AS script, 1352898095 AS checksum
UNION ALL
SELECT '24' AS version, 'V24__wiki_processing_job.sql' AS script, -948623306 AS checksum
UNION ALL
SELECT '25' AS version, 'V25__agent_provider_preference.sql' AS script, -1203242239 AS checksum
UNION ALL
SELECT '26' AS version, 'V26__dream_report.sql' AS script, -1885602384 AS checksum
UNION ALL
SELECT '27' AS version, 'V27__memory_recall_review_fields.sql' AS script, -647669257 AS checksum
UNION ALL
SELECT '28' AS version, 'V28__morning_card_seen.sql' AS script, 1978546359 AS checksum
UNION ALL
SELECT '29' AS version, 'V29__memory_fact_projection.sql' AS script, -422573888 AS checksum
UNION ALL
SELECT '30' AS version, 'V30__register_collab_skills.sql' AS script, 1973527319 AS checksum
UNION ALL
SELECT '31' AS version, 'V31__register_docx_render_tool.sql' AS script, -1301692013 AS checksum
UNION ALL
SELECT '32' AS version, 'V32__bailian_team_provider.sql' AS script, -1437720558 AS checksum
UNION ALL
SELECT '33' AS version, 'V33__expand_api_key_column.sql' AS script, 1510952867 AS checksum
UNION ALL
SELECT '34' AS version, 'V34__siliconflow_opencode_providers.sql' AS script, 969045605 AS checksum
UNION ALL
SELECT '35' AS version, 'V35__skill_security_scan_result.sql' AS script, 2049137934 AS checksum
UNION ALL
SELECT '36' AS version, 'V36__skill_i18n_name.sql' AS script, 669544068 AS checksum
UNION ALL
SELECT '37' AS version, 'V37__wiki_page_source_entries.sql' AS script, -755941330 AS checksum
UNION ALL
SELECT '38' AS version, 'V38__wiki_chunk_content_mediumtext.sql' AS script, 1051029084 AS checksum
UNION ALL
SELECT '39' AS version, 'V39__rfc051_chunk_metadata.sql' AS script, 955164577 AS checksum
UNION ALL
SELECT '40' AS version, 'V40__rfc051_page_locked.sql' AS script, -254863293 AS checksum
UNION ALL
SELECT '41' AS version, 'V41__rfc051_page_archived.sql' AS script, 471123741 AS checksum
UNION ALL
SELECT '42' AS version, 'V42__claude_47_gpt_55_models.sql' AS script, 539933559 AS checksum
UNION ALL
SELECT '43' AS version, 'V43__rfc062_claude_code_oauth_provider.sql' AS script, 379344080 AS checksum
UNION ALL
SELECT '44' AS version, 'V44__fix_claude_sonnet_47_does_not_exist.sql' AS script, -1047453514 AS checksum
UNION ALL
SELECT '45' AS version, 'V45__deepseek_v4_models.sql' AS script, 982606135 AS checksum
UNION ALL
SELECT '46' AS version, 'V46__stt_default_enabled.sql' AS script, -494707877 AS checksum
UNION ALL
SELECT '47' AS version, 'V47__agent_max_iterations_100.sql' AS script, 1245753487 AS checksum
UNION ALL
SELECT '48' AS version, 'V48__agent_max_iterations_and_agents_md_tools.sql' AS script, 486373057 AS checksum
UNION ALL
SELECT '49' AS version, 'V49__reenable_write_edit_file_tools.sql' AS script, -727441461 AS checksum
UNION ALL
SELECT '50' AS version, 'V50__fix_agents_md_tool_guidance_concat.sql' AS script, 657507401 AS checksum
UNION ALL
SELECT '51' AS version, 'V51__remove_write_edit_file_from_toolguard.sql' AS script, 517497399 AS checksum
UNION ALL
SELECT '52' AS version, 'V52__feishu_default_connection_mode.sql' AS script, -1845923630 AS checksum
UNION ALL
SELECT '53' AS version, 'V53__feishu_connection_mode_recover.sql' AS script, 1033579612 AS checksum
UNION ALL
SELECT '54' AS version, 'V54__channel_names_to_chinese_for_zh_locale.sql' AS script, 1432181863 AS checksum
UNION ALL
SELECT '55' AS version, 'V55__provider_enabled.sql' AS script, -854229292 AS checksum
UNION ALL
SELECT '56' AS version, 'V56__volcengine_plan_provider.sql' AS script, 713186600 AS checksum
UNION ALL
SELECT '57' AS version, 'V57__cron_run_delivery_status.sql' AS script, 793252659 AS checksum
UNION ALL
SELECT '58' AS version, 'V58__cron_channel_binding.sql' AS script, 1124628989 AS checksum
UNION ALL
SELECT '59' AS version, 'V59__approval_chat_origin_snapshot.sql' AS script, -1243848842 AS checksum
UNION ALL
SELECT '60' AS version, 'V60__fix_invalid_workspace_member_roles.sql' AS script, 1901223860 AS checksum
UNION ALL
SELECT '61' AS version, 'V61__agent_creator_user_id.sql' AS script, 1453119995 AS checksum
UNION ALL
SELECT '62' AS version, 'V62__cron_job_workspace_id.sql' AS script, -1167705527 AS checksum
UNION ALL
SELECT '63' AS version, 'V63__channel_identity_json.sql' AS script, 2002766812 AS checksum
UNION ALL
SELECT '64' AS version, 'V64__cleanup_unused_channel_seeds.sql' AS script, 700167456 AS checksum
UNION ALL
SELECT '65' AS version, 'V65__seed_tasks_conversation_per_workspace.sql' AS script, 2079760157 AS checksum
UNION ALL
SELECT '66' AS version, 'V66__add_model_capabilities.sql' AS script, -819805004 AS checksum
UNION ALL
SELECT '67' AS version, 'V67__add_skill_manifest.sql' AS script, -1549522725 AS checksum
UNION ALL
SELECT '68' AS version, 'V68__add_acp_endpoints.sql' AS script, -595053909 AS checksum
UNION ALL
SELECT '69' AS version, 'V69__cron_job_dedup_unique.sql' AS script, -1340367945 AS checksum
UNION ALL
SELECT '70' AS version, 'V70__cron_job_dedup_safety.sql' AS script, -1237756924 AS checksum
UNION ALL
SELECT '71' AS version, 'V71__hunyuan_3d_provider.sql' AS script, 1311034758 AS checksum
UNION ALL
SELECT '72' AS version, 'V72__hunyuan_3d_model_config.sql' AS script, 1621048640 AS checksum
UNION ALL
SELECT '73' AS version, 'V73__add_skill_secret.sql' AS script, -741673862 AS checksum
UNION ALL
SELECT '74' AS version, 'V74__shedlock_table.sql' AS script, 86875020 AS checksum
UNION ALL
SELECT '75' AS version, 'V75__model_config_request_timeout.sql' AS script, 917877089 AS checksum
UNION ALL
SELECT '76' AS version, 'V76__personal_access_token.sql' AS script, -2038453464 AS checksum
UNION ALL
SELECT '77' AS version, 'V77__wiki_relation_table.sql' AS script, 1931114906 AS checksum
UNION ALL
SELECT '78' AS version, 'V78__feature_flag.sql' AS script, -1299247620 AS checksum
UNION ALL
SELECT '79' AS version, 'V79__wiki_image_caption_cache.sql' AS script, -1594441509 AS checksum
UNION ALL
SELECT '80' AS version, 'V80__wiki_raw_material_mime_type.sql' AS script, -1216615650 AS checksum
UNION ALL
SELECT '81' AS version, 'V81__refresh_bailian_qwen_catalog.sql' AS script, 1767421529 AS checksum
UNION ALL
SELECT '82' AS version, 'V82__wiki_hot_cache.sql' AS script, -1581888404 AS checksum
UNION ALL
SELECT '84' AS version, 'V84__widen_raw_material_mime_type.sql' AS script, 1753651479 AS checksum
UNION ALL
SELECT '85' AS version, 'V85__ckjia_mcp_seed.sql' AS script, 971687823 AS checksum
UNION ALL
SELECT '87' AS version, 'V87__skill_usage_stat.sql' AS script, -118618640 AS checksum
UNION ALL
SELECT '88' AS version, 'V88__convert_default_agent_icons_to_pixelart.sql' AS script, -925814792 AS checksum
UNION ALL
SELECT '89' AS version, 'V89__chatgpt_oauth_model_discovery.sql' AS script, 496570316 AS checksum
UNION ALL
SELECT '90' AS version, 'V90__zhipu_coding_plan_provider.sql' AS script, 1571402755 AS checksum
UNION ALL
SELECT '91' AS version, 'V91__widen_message_and_skill_content.sql' AS script, -2049890096 AS checksum
UNION ALL
SELECT '92' AS version, 'V92__mcp_server_tools_cache.sql' AS script, -2053169893 AS checksum
UNION ALL
SELECT '93' AS version, 'V93__xiaomi_mimo_provider.sql' AS script, -2002434560 AS checksum
UNION ALL
SELECT '94' AS version, 'V94__register_office_render_tools.sql' AS script, 1795209746 AS checksum
UNION ALL
SELECT '95' AS version, 'V95__wiki_raw_material_cancel.sql' AS script, 2029383999 AS checksum
UNION ALL
SELECT '96' AS version, 'V96__workflow_foundations.sql' AS script, -712228563 AS checksum
UNION ALL
SELECT '97' AS version, 'V97__workflow_purge_tombstones.sql' AS script, 686366471 AS checksum
UNION ALL
SELECT '98' AS version, 'V98__trigger_last_error.sql' AS script, 199115888 AS checksum
UNION ALL
SELECT '99' AS version, 'V99__dashscope_compat_provider.sql' AS script, -527099620 AS checksum
UNION ALL
SELECT '100' AS version, 'V100__multimodal_default_models.sql' AS script, 2145503775 AS checksum
UNION ALL
SELECT '101' AS version, 'V101__cleanup_blank_tool_guard_rule_id.sql' AS script, -203224979 AS checksum
UNION ALL
SELECT '102' AS version, 'V102__agent_unique_name_per_workspace.sql' AS script, 1344085208 AS checksum
UNION ALL
SELECT '103' AS version, 'V103__drop_fact_entity_ref.sql' AS script, 1784767257 AS checksum
UNION ALL
SELECT '104' AS version, 'V104__wiki_chunk_embedding_text_version.sql' AS script, -378635402 AS checksum
UNION ALL
SELECT '105' AS version, 'V105__wiki_transformation.sql' AS script, -811976868 AS checksum
UNION ALL
SELECT '106' AS version, 'V106__wiki_transformation_output_target.sql' AS script, -354607524 AS checksum
UNION ALL
SELECT '107' AS version, 'V107__wiki_page_embedding.sql' AS script, 1938068301 AS checksum
UNION ALL
SELECT '108' AS version, 'V108__wiki_transformation_starter_pack.sql' AS script, 2020760841 AS checksum
UNION ALL
SELECT '109' AS version, 'V109__wiki_transformation_output_format.sql' AS script, 177060912 AS checksum
UNION ALL
SELECT '110' AS version, 'V110__wiki_transformation_run_tokens.sql' AS script, -353238180 AS checksum
UNION ALL
SELECT '111' AS version, 'V111__wiki_transformation_output_schema.sql' AS script, -1819538938 AS checksum
UNION ALL
SELECT '112' AS version, 'V112__skill_file.sql' AS script, -1600444601 AS checksum
UNION ALL
SELECT '113' AS version, 'V113__workspace_memory_search_and_async_indexes.sql' AS script, 1664464059 AS checksum
UNION ALL
SELECT '114' AS version, 'V114__conversation_pinned.sql' AS script, 2144658111 AS checksum
UNION ALL
SELECT '115' AS version, 'V115__xai_grok_provider.sql' AS script, 2107958517 AS checksum
UNION ALL
SELECT '116' AS version, 'V116__conversation_model.sql' AS script, 641178864 AS checksum
UNION ALL
SELECT '117' AS version, 'V117__skill_lifecycle.sql' AS script, 2112717977 AS checksum
UNION ALL
SELECT '118' AS version, 'V118__purge_model_config_tombstones.sql' AS script, -1419274313 AS checksum
UNION ALL
SELECT '119' AS version, 'V119__channel_tool_support.sql' AS script, -252507426 AS checksum
UNION ALL
SELECT '120' AS version, 'V120__agent_goal.sql' AS script, -2102548168 AS checksum
UNION ALL
SELECT '121' AS version, 'V121__tool_disclosure_tier.sql' AS script, 323260577 AS checksum
UNION ALL
SELECT '122' AS version, 'V122__fix_generative_tool_tier_names.sql' AS script, -643758644 AS checksum
UNION ALL
SELECT '123' AS version, 'V123__conversation_progress_ledger.sql' AS script, 1501949742 AS checksum
UNION ALL
SELECT '124' AS version, 'V124__agent_max_iterations_150.sql' AS script, -283223535 AS checksum
UNION ALL
SELECT '125' AS version, 'V125__agent_workspace_base_path.sql' AS script, 3430675 AS checksum
UNION ALL
SELECT '126' AS version, 'V126__agent_binding_disabled_flags.sql' AS script, -651850883 AS checksum
UNION ALL
SELECT '127' AS version, 'V127__approval_auto_grant.sql' AS script, 764407285 AS checksum
UNION ALL
SELECT '128' AS version, 'V128__approval_resolution_log.sql' AS script, 224683909 AS checksum
UNION ALL
SELECT '129' AS version, 'V129__wiki_page_broken_links.sql' AS script, 1077563682 AS checksum
UNION ALL
SELECT '130' AS version, 'V130__agent_primary_kb.sql' AS script, 578587113 AS checksum
UNION ALL
SELECT '131' AS version, 'V131__claude_48_models.sql' AS script, 338517431 AS checksum
UNION ALL
SELECT '132' AS version, 'V132__memory_consolidation_cron_tier_discipline.sql' AS script, -1786572222 AS checksum
UNION ALL
SELECT '133' AS version, 'V133__wiki_agent_page_type_permission.sql' AS script, -260210747 AS checksum
UNION ALL
SELECT '134' AS version, 'V134__wiki_page_type_profile.sql' AS script, 410866481 AS checksum
UNION ALL
SELECT '135' AS version, 'V135__wiki_layered_knowledge.sql' AS script, -1128245439 AS checksum
UNION ALL
SELECT '136' AS version, 'V136__wiki_pipeline_runtime.sql' AS script, 668746338 AS checksum
UNION ALL
SELECT '137' AS version, 'V137__memory_owner_scope.sql' AS script, 1959784774 AS checksum
UNION ALL
SELECT '138' AS version, 'V138__rename_search_tool_to_web_search.sql' AS script, 1874877426 AS checksum
UNION ALL
SELECT '139' AS version, 'V139__mcp_default_read_timeout_60s.sql' AS script, -2118895719 AS checksum
UNION ALL
SELECT '140' AS version, 'V140__goal_criteria_checklist.sql' AS script, 1356304362 AS checksum
UNION ALL
SELECT '141' AS version, 'V141__agent_wiki_kb_scope.sql' AS script, 355041186 AS checksum
UNION ALL
SELECT '142' AS version, 'V142__wiki_transformation_target_page_type.sql' AS script, 2054405003 AS checksum
UNION ALL
SELECT '143' AS version, 'V143__register_code_execute_tool.sql' AS script, -299353561 AS checksum
UNION ALL
SELECT '144' AS version, 'V144__ckjia_mcp_fix_production_endpoint.sql' AS script, -1217609908 AS checksum
UNION ALL
SELECT '145' AS version, 'V145__claude_fable_5_models.sql' AS script, -462492346 AS checksum
UNION ALL
SELECT '146' AS version, 'V146__wiki_kb_watcher_enabled.sql' AS script, 1875992274 AS checksum
UNION ALL
SELECT '147' AS version, 'V147__wiki_page_aliases.sql' AS script, 1276366776 AS checksum
UNION ALL
SELECT '148' AS version, 'V148__wiki_entity.sql' AS script, -1091034435 AS checksum
UNION ALL
SELECT '149' AS version, 'V149__wiki_entity_mention.sql' AS script, -1247141228 AS checksum
UNION ALL
SELECT '150' AS version, 'V150__wiki_entity_relation.sql' AS script, -1853056378 AS checksum
UNION ALL
SELECT '151' AS version, 'V151__webchat_session_id.sql' AS script, 498108620 AS checksum
UNION ALL
SELECT '152' AS version, 'V152__webchat_archive_and_revocation.sql' AS script, -1961121424 AS checksum
UNION ALL
SELECT '153' AS version, 'V153__zhipu_glm_5_2.sql' AS script, 177268820 AS checksum
UNION ALL
SELECT '154' AS version, 'V154__agent_wiki_disabled.sql' AS script, -1258637730 AS checksum
UNION ALL
SELECT '155' AS version, 'V155__plan_conversation_id.sql' AS script, -2071669960 AS checksum
UNION ALL
SELECT '156' AS version, 'V156__sub_plan_assigned_agent.sql' AS script, 417586296 AS checksum
UNION ALL
SELECT '157' AS version, 'V157__register_session_list_tool.sql' AS script, -751436973 AS checksum
UNION ALL
SELECT '158' AS version, 'V158__register_session_send_tool.sql' AS script, -1405583677 AS checksum
UNION ALL
SELECT '159' AS version, 'V159__sso_external_identity.sql' AS script, 1222058844 AS checksum
UNION ALL
SELECT '160' AS version, 'V160__register_local_tools.sql' AS script, -1615154134 AS checksum
UNION ALL
SELECT '161' AS version, 'V161__agent_provider_preference_model.sql' AS script, 1403656801 AS checksum
UNION ALL
SELECT '162' AS version, 'V162__wiki_raw_material_error_code.sql' AS script, 1100404120 AS checksum
UNION ALL
SELECT '163' AS version, 'V163__wiki_raw_material_warning.sql' AS script, -1138734010 AS checksum
UNION ALL
SELECT '164' AS version, 'V164__kb_open_api_key.sql' AS script, -2065519282 AS checksum
UNION ALL
SELECT '165' AS version, 'V165__wiki_transformation_starter_pack_global.sql' AS script, -305559264 AS checksum
UNION ALL
SELECT '166' AS version, 'V166__message_usage_detail.sql' AS script, -1289217150 AS checksum
UNION ALL
SELECT '167' AS version, 'V167__volcengine_agent_plan_provider.sql' AS script, -945925913 AS checksum
UNION ALL
SELECT '168' AS version, 'V168__content_studio_seed.sql' AS script, -1360423918 AS checksum
UNION ALL
SELECT '169' AS version, 'V169__content_item_ledger.sql' AS script, -2080992866 AS checksum
UNION ALL
SELECT '170' AS version, 'V170__remove_public_content_studio.sql' AS script, 1790309814 AS checksum
UNION ALL
SELECT '171' AS version, 'V171__simplify_default_assistant_capabilities.sql' AS script, 928358438 AS checksum
UNION ALL
SELECT '172' AS version, 'V172__workspace_scoped_memory.sql' AS script, -692559303 AS checksum
UNION ALL
SELECT '173' AS version, 'V173__wiki_raw_material_ingest_mode.sql' AS script, -1558360246 AS checksum
UNION ALL
SELECT '174' AS version, 'V174__remove_wiki_system_pages.sql' AS script, 2076042998 AS checksum
UNION ALL
SELECT '175' AS version, 'V175__update_general_assistant_portal_prompt.sql' AS script, 1853070052 AS checksum
UNION ALL
SELECT '176' AS version, 'V176__rebrand_default_prompt_documents.sql' AS script, 651573112 AS checksum
UNION ALL
SELECT '177' AS version, 'V177__user_department_and_job_title.sql' AS script, 250891108 AS checksum
UNION ALL
SELECT '178' AS version, 'V178__revocable_login_sessions.sql' AS script, 179839113 AS checksum
UNION ALL
SELECT '179' AS version, 'V179__mdm_source_snapshots.sql' AS script, 1260317311 AS checksum
UNION ALL
SELECT '180' AS version, 'V180__mdm_link_columns.sql' AS script, -1884815793 AS checksum
UNION ALL
SELECT '181' AS version, 'V181__mdm_local_login_policy.sql' AS script, 989070612 AS checksum
UNION ALL
SELECT '182' AS version, 'V182__portal_announcements.sql' AS script, -639864064 AS checksum
UNION ALL
SELECT '183' AS version, 'V183__portal_learning_videos.sql' AS script, -1135077882 AS checksum
UNION ALL
SELECT '185' AS version, 'V185__user_center_client.sql' AS script, -1418842590 AS checksum
UNION ALL
SELECT '186' AS version, 'V186__center_directory_consumer.sql' AS script, 1809287969 AS checksum
UNION ALL
SELECT '187' AS version, 'V187__portal_admission_management.sql' AS script, -2064514302 AS checksum
UNION ALL
SELECT '188' AS version, 'V188__mdm_batch_log.sql' AS script, 732132366 AS checksum
UNION ALL
SELECT '189' AS version, 'V189__center_directory_cursor_rename.sql' AS script, 1851694366 AS checksum
UNION ALL
SELECT '190' AS version, 'V190__shedlock_explicit_timestamp_defaults.sql' AS script, -796946101 AS checksum
) e ON BINARY h.version = BINARY e.version
WHERE h.version IS NOT NULL AND (e.version IS NULL OR h.success <> 1 OR h.checksum IS NULL OR h.checksum <> e.checksum OR BINARY h.script <> BINARY e.script)
ORDER BY h.installed_rank;
