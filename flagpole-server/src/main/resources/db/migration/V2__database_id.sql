-- Change numbers start again when a database is created anew, so on their own
-- they can't tell an app whether "change 41" is the one it knows. Every
-- position given to an SDK is this id plus the number (design section 8).
-- After restoring a backup, give the database a new id:
--   UPDATE database_identity SET id = substr(replace(gen_random_uuid()::text, '-', ''), 1, 12);
CREATE TABLE database_identity (
  only_row boolean PRIMARY KEY DEFAULT true CHECK (only_row),
  id       text    NOT NULL CHECK (id ~ '^[0-9a-f]{12}$')
);
INSERT INTO database_identity (id)
VALUES (substr(replace(gen_random_uuid()::text, '-', ''), 1, 12));
