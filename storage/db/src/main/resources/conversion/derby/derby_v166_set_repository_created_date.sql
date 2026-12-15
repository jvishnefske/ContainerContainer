UPDATE repository_config
SET created = modified
WHERE created <> modified;