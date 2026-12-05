ALTER TABLE road_observations ADD COLUMN received_at timestamptz;
ALTER TABLE road_observations ALTER COLUMN received_at SET DEFAULT CURRENT_TIMESTAMP;
