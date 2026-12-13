CREATE TABLE observation_recording_owners (
    recording_id uuid PRIMARY KEY,
    installation_id uuid NOT NULL REFERENCES app_installations (id) ON DELETE CASCADE
);

CREATE INDEX observation_recording_owners_installation_idx ON observation_recording_owners (installation_id);

CREATE INDEX road_observations_recording_idx
    ON road_observations (((feature->'properties'->>'recording_id')::uuid))
    WHERE feature->'properties'->>'recording_id' IS NOT NULL;

-- This is an operator action on the private database. The installation can drive again after
-- erasure. The app must stop and remove any pending uploads before the operator runs it.
CREATE FUNCTION bumpmap_erase_installation_observations(installation uuid) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    erased bigint;
BEGIN
    -- Serialize with the ownership check in ObservationStore.save.
    PERFORM 1 FROM app_installations WHERE id = installation FOR UPDATE;

    DELETE FROM road_observations observation
    USING observation_recording_owners owner
    WHERE owner.installation_id = installation
      AND observation.feature->'properties'->>'recording_id' IS NOT NULL
      AND (observation.feature->'properties'->>'recording_id')::uuid = owner.recording_id;
    GET DIAGNOSTICS erased = ROW_COUNT;

    DELETE FROM public_map_held_recordings held
    USING observation_recording_owners owner
    WHERE owner.installation_id = installation AND owner.recording_id = held.recording_id;

    DELETE FROM observation_recording_owners WHERE installation_id = installation;
    RETURN erased;
END;
$$;

REVOKE EXECUTE ON FUNCTION bumpmap_erase_installation_observations(uuid) FROM PUBLIC;
