package db.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import org.postgresql.PGConnection
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.GZIPInputStream

class V16__seed_capitals_geography : BaseJavaMigration() {
    private val areas = "/geography/v16-admin-areas.csv.gz"
    private val ways = "/geography/v16-street-ways.csv.gz"

    override fun getChecksum(): Int {
        val checksum = CRC32()
        for (path in listOf(areas, ways)) {
            CheckedInputStream(resource(path), checksum).use { input ->
                val buffer = ByteArray(8192)
                while (input.read(buffer) != -1) Unit
            }
        }
        return checksum.value.toInt()
    }

    override fun migrate(context: Context) {
        val connection = context.connection
        val networkTimeout = connection.networkTimeout
        connection.setNetworkTimeout({ it.run() }, 0)
        try {
            seed(context)
        } finally {
            connection.setNetworkTimeout({ it.run() }, networkTimeout)
        }
    }

    private fun seed(context: Context) {
        val connection = context.connection
        val copy = connection.unwrap(PGConnection::class.java).copyAPI
        connection.createStatement().use { sql ->
            sql.execute("CREATE TEMP TABLE capital_admin_areas (LIKE map_admin_areas) ON COMMIT DROP")
            GZIPInputStream(resource(areas)).use { input ->
                copy.copyIn("COPY capital_admin_areas (id, level, name, parent_id, geom) FROM STDIN WITH (FORMAT csv)", input)
            }
            sql.executeUpdate(
                """
                INSERT INTO map_admin_areas (id, level, name, parent_id, geom)
                SELECT id, level, name, parent_id, geom FROM capital_admin_areas
                ON CONFLICT (id) DO NOTHING
                """.trimIndent()
            )
            sql.execute("DROP TABLE capital_admin_areas")

            sql.execute("CREATE TEMP TABLE capital_street_ways (LIKE map_street_ways) ON COMMIT DROP")
            GZIPInputStream(resource(ways)).use { input ->
                copy.copyIn("COPY capital_street_ways (id, name, geom) FROM STDIN WITH (FORMAT csv)", input)
            }
            sql.executeUpdate(
                """
                INSERT INTO map_street_ways (id, name, geom)
                SELECT id, name, geom FROM capital_street_ways
                ON CONFLICT (id) DO NOTHING
                """.trimIndent()
            )
            sql.execute("DROP TABLE capital_street_ways")
            sql.execute("ANALYZE map_admin_areas")
            sql.execute("ANALYZE map_street_ways")
        }
    }

    private fun resource(path: String) = checkNotNull(javaClass.getResourceAsStream(path)) {
        "Missing packaged geography snapshot: $path"
    }
}
