-- ArcheOn Design Studio — Migration V19
-- Allow vendors to be registered without an email address (portal login uses default username)

ALTER TABLE vendors ALTER COLUMN email DROP NOT NULL;
