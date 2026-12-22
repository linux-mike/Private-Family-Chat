-- Files on their way up in pieces. The bytes so far are in the media directory's tmp folder; a finished upload becomes a row in media.
CREATE TABLE media_uploads (
    id          uuid PRIMARY KEY,
    owner       uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    size        bigint NOT NULL,
    readers     integer NOT NULL DEFAULT 1,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX media_uploads_owner ON media_uploads (owner);
