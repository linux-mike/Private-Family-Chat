-- A file can be given a lifetime shorter than the general one (the photo or video of a status, shown for a day):
-- past expires_at it is deleted, whoever has or has not fetched it.
ALTER TABLE media ADD COLUMN expires_at timestamptz;
CREATE INDEX media_expires_at ON media (expires_at) WHERE expires_at IS NOT NULL;
