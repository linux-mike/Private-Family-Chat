-- When a person last had the app open, for those who share it ("last seen"). NULL: not known, or not shared.
ALTER TABLE users ADD COLUMN last_seen timestamptz;
