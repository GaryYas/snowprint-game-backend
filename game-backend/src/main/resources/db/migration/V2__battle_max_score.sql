-- The level's maximum score, fixed when the battle starts: completing a battle doesn't need the
-- Config service, and a level changed mid-battle can't change the rules of a running battle.
ALTER TABLE battle ADD COLUMN max_score INT NOT NULL DEFAULT 0;
ALTER TABLE battle ALTER COLUMN max_score DROP DEFAULT;
