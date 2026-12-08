-- SURVEY-14: unit_skip.user_id gets a foreign key to app_user, so deleting a user removes their skips.
-- Orphan skips (user already gone) cannot be valid and would break the constraint: delete them first. Additive otherwise.
DELETE FROM unit_skip WHERE user_id NOT IN (SELECT id FROM app_user);
ALTER TABLE unit_skip ADD CONSTRAINT fk_unit_skip_user FOREIGN KEY (user_id) REFERENCES app_user(id) ON DELETE CASCADE;
CREATE INDEX IF NOT EXISTS idx_unit_skip_user ON unit_skip (user_id);
