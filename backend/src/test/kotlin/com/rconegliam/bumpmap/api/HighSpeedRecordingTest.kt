package com.rconegliam.bumpmap.api

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class HighSpeedRecordingTest {
    @Test
    fun blocksFastMeasurementsAndHoldsTheRecordingAfterTwoDistinctFastSegments() {
        val trip = UUID.randomUUID()
        val control = UUID.randomUUID()
        val road = "speed-test-${UUID.randomUUID()}"
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            pool.connection.use { connection ->
                connection.autoCommit = false
                try {
                    connection.createStatement().use { sql ->
                        sql.execute("""
                            INSERT INTO map_street_ways (id, name, geom)
                            VALUES ('$road', 'Speed test', ST_GeomFromText('LINESTRING(0 0, 0.005 0)', 4326))
                        """.trimIndent())

                        fun add(recording: UUID, speed: Double, event: Boolean = false): UUID {
                            val id = UUID.randomUUID()
                            val (kind, geometry) = if (event) "event" to "POINT(0.002 0)"
                            else "segment" to "LINESTRING(0.001 0, 0.003 0)"
                            val details = if (event) "'type', 'pothole'" else "'score', 98, 'potholes', 0, 'speed_bumps', 0"
                            sql.execute("""
                                INSERT INTO road_observations (id, feature, geometry)
                                VALUES ('$id', jsonb_build_object('properties', jsonb_build_object(
                                    'recording_id', '$recording', 'kind', '$kind', 'speed_kmh', $speed, $details
                                )), ST_GeomFromText('$geometry', 4326))
                            """.trimIndent())
                            return id
                        }

                        fun count(query: String): Int = sql.executeQuery(query).use { rows ->
                            rows.next()
                            rows.getInt(1)
                        }

                        fun sampleCount(recording: UUID) =
                            count("SELECT count(*) FROM public_map_samples WHERE recording_id = '$recording'")

                        fun rematchCount(id: UUID) = count("""
                            SELECT count(*) FROM road_observations observation
                            CROSS JOIN LATERAL bumpmap_match_public_sample(
                                observation.id, observation.feature, observation.geometry
                            ) sample
                            WHERE observation.id = '$id'
                        """.trimIndent())

                        val atLimit = add(trip, 200.0)
                        add(trip, 40.0, event = true)
                        add(control, 30.0)
                        val fastEvent = add(trip, 200.1, event = true)
                        val fastSegment = add(trip, 250.0)
                        sql.execute("""
                            INSERT INTO road_observations (id, feature, geometry)
                            SELECT id, feature, geometry FROM road_observations WHERE id = '$fastSegment'
                            ON CONFLICT (id) DO UPDATE SET feature = EXCLUDED.feature
                        """.trimIndent())

                        assertEquals(2, sampleCount(trip))
                        assertEquals(1, rematchCount(atLimit))
                        assertEquals(0, rematchCount(fastEvent))
                        assertEquals(0, rematchCount(fastSegment))
                        assertEquals(4, count("SELECT count(*) FROM public_map_features WHERE road_id = '$road'"))

                        add(trip, 300.0)
                        val laterSlowEvent = add(trip, 20.0, event = true)
                        assertEquals(1, count("SELECT count(*) FROM public_map_held_recordings WHERE recording_id = '$trip'"))
                        assertEquals(0, sampleCount(trip))
                        assertEquals(1, sampleCount(control))
                        assertEquals(0, rematchCount(atLimit))
                        assertEquals(0, rematchCount(laterSlowEvent))
                        assertEquals(2, count("SELECT count(*) FROM public_map_features WHERE road_id = '$road'"))
                        assertEquals(0, count("""
                            SELECT count(*) FROM road_observations
                            WHERE id IN ('$atLimit', '$fastEvent', '$laterSlowEvent')
                              AND bumpmap_allows_public_observation(feature->'properties')
                        """.trimIndent()))
                    }
                } finally {
                    connection.rollback()
                }
            }
        }
    }
}
