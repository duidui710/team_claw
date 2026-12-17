-- Rename the directory sync cursor columns.
-- V186 keeps its original column name so that the checksum recorded by Flyway for
-- an already-applied V186 stays valid; the rename is done here instead, so the
-- schema matches the sync_cursor column names used by PortalDirectoryConsumer.
ALTER TABLE mate_center_sync_state ALTER COLUMN cursor RENAME TO sync_cursor;
ALTER TABLE mate_center_consumed_event ALTER COLUMN cursor RENAME TO sync_cursor;
