package com.rconegliam.bumpmap.api

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class TripPrivacyMigrationTest {
    @Test
    fun keepsOnlyTheOrderedInteriorAndRebuildsThePublicMap() {
        val timedTrip = UUID.randomUUID()
        val untimedTrip = UUID.randomUUID()
        val road = "privacy-test-${UUID.randomUUID()}"
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            pool.connection.use { connection ->
                connection.autoCommit = false
                try {
                    connection.createStatement().use { sql ->
                        sql.executeUpdate("""
                            INSERT INTO map_street_ways (id, name, geom)
                            VALUES ('$road', 'Privacy test', ST_GeomFromText('LINESTRING(0 0, 0.005 0)', 4326));
                            INSERT INTO road_observations (id, feature, geometry)
                            SELECT gen_random_uuid(), jsonb_build_object('properties', jsonb_build_object(
                                'recording_id', trip, 'kind', 'segment', 'roughness', 0.7, 'speed_kmh', 36,
                                'potholes', 0, 'speed_bumps', 0, 'start_ns', start_ns, 'end_ns', start_ns + 10
                            )), ST_SetSRID(ST_MakeLine(ST_MakePoint(i * 0.001, 0), ST_MakePoint((i + 1) * 0.001, 0)), 4326)
                            FROM generate_series(0, 4) i
                            CROSS JOIN LATERAL (VALUES ('$timedTrip', i * 10), ('$untimedTrip', NULL)) AS trips(trip, start_ns);
                            INSERT INTO road_observations (id, feature, geometry)
                            SELECT gen_random_uuid(), jsonb_build_object('properties', jsonb_build_object(
                                'recording_id', '$timedTrip', 'kind', 'event', 'type', 'pothole', 'speed_kmh', 36, 't_ns', t
                            )), ST_SetSRID(ST_MakePoint(t * 0.0001, 0), 4326)
                            FROM (VALUES (5), (25), (45)) AS events(t)
                        """.trimIndent())
                        fun count(query: String): Int = sql.executeQuery(query).use { rows ->
                            rows.next()
                            rows.getInt(1)
                        }
                        assertEquals(13, count("SELECT count(*) FROM public_map_samples WHERE road_id = '$road'"))
                        val migration = checkNotNull(javaClass.getResourceAsStream(
                            "/db/migration/V15__trim_historical_trip_ends.sql",
                        )).bufferedReader().use { it.readText() }
                        sql.execute(migration)
                        assertEquals(0, count("SELECT count(*) FROM road_observations WHERE feature->'properties'->>'recording_id' = '$untimedTrip'"))
                        assertEquals(2, count("SELECT count(*) FROM road_observations WHERE feature->'properties'->>'recording_id' = '$timedTrip'"))
                        assertEquals(2, count("SELECT count(*) FROM public_map_samples WHERE road_id = '$road'"))
                        assertEquals(1, count("SELECT count(*) FROM public_map_features WHERE road_id = '$road' AND NOT overview AND event_type = 'pothole'"))
                    }
                } finally {
                    connection.rollback()
                }
            }
        }
    }
}
