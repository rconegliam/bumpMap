package db.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import org.postgresql.PGConnection
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

class V18__seed_sp_highways : BaseJavaMigration() {
    override fun getChecksum(): Int = snapshot().use { input ->
        val checksum = CRC32()
        val buffer = ByteArray(8192)
        var count = input.read(buffer)
        while (count != -1) {
            checksum.update(buffer, 0, count)
            count = input.read(buffer)
        }
        checksum.value.toInt()
    }

    override fun migrate(context: Context) {
        val connection = context.connection
        val timeout = connection.networkTimeout
        connection.setNetworkTimeout({ it.run() }, 0)
        try {
            connection.createStatement().use { sql ->
                sql.execute("CREATE TEMP TABLE sp_highways (LIKE map_street_ways) ON COMMIT DROP")
                snapshot().use { input ->
                    connection.unwrap(PGConnection::class.java).copyAPI.copyIn(
                        "COPY sp_highways (id, name, geom) FROM STDIN WITH (FORMAT csv)", input,
                    )
                }
                // Keep the live insert trigger and the backfill on the same set of roads.
                sql.execute("LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE")
                sql.executeUpdate(
                    """
                    INSERT INTO map_street_ways (id, name, geom)
                    SELECT id, name, geom FROM sp_highways
                    ON CONFLICT (id) DO NOTHING
                    """.trimIndent(),
                )
                sql.execute("ANALYZE map_street_ways")
                sql.executeUpdate(
                    """
                    WITH unmatched AS MATERIALIZED (
                        SELECT observation.id, observation.feature, observation.geometry
                        FROM road_observations observation
                        WHERE NOT EXISTS (
                            SELECT 1 FROM public_map_samples sample WHERE sample.observation_id = observation.id
                        )
                    )
                    INSERT INTO public_map_samples
                    SELECT sample.* FROM unmatched observation
                    CROSS JOIN LATERAL bumpmap_match_public_sample(
                        observation.id, observation.feature, observation.geometry
                    ) sample
                    """.trimIndent(),
                )
            }
        } finally {
            connection.setNetworkTimeout({ it.run() }, timeout)
        }
    }

    private fun snapshot() = GZIPInputStream(checkNotNull(javaClass.getResourceAsStream(
        "/geography/v18-sp-highways.csv.gz",
    )))
}
