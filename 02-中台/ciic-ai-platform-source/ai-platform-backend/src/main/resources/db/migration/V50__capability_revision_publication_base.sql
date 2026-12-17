-- NULL denotes legacy revisions whose ancestry was not recorded. An empty string
-- records a new draft created while the capability had no active publication.
ALTER TABLE capability_revision ADD COLUMN publication_base VARCHAR(64) NULL;
