-- overview/log were UI-visible system scaffolds but were excluded from normal
-- retrieval. Remove the noise and all page-id references before deleting them.

DELETE FROM mate_wiki_page_citation
WHERE page_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
);

DELETE FROM mate_wiki_relation
WHERE page_a_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
) OR page_b_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
);

DELETE FROM mate_wiki_page_dependency
WHERE page_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
) OR depends_on_page_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
);

UPDATE mate_wiki_entity_mention
SET page_id = NULL
WHERE page_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
);

UPDATE mate_wiki_transformation_run
SET page_id = NULL
WHERE page_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
);

UPDATE mate_wiki_transformation_run
SET output_page_id = NULL
WHERE output_page_id IN (
    SELECT id FROM mate_wiki_page
    WHERE page_type = 'system' AND slug IN ('overview', 'log')
);

DELETE FROM mate_wiki_page
WHERE page_type = 'system' AND slug IN ('overview', 'log');
