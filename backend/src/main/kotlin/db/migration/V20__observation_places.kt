package db.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import java.util.zip.CRC32

/** Locating every existing measurement can take longer than the API's 10 s read timeout. */
class V20__observation_places : BaseJavaMigration() {
    override fun getChecksum(): Int = CRC32().apply { update(script().toByteArray()) }.value.toInt()

    override fun migrate(context: Context) {
        val connection = context.connection
        val timeout = connection.networkTimeout
        connection.setNetworkTimeout({ it.run() }, 0)
        try {
            connection.createStatement().use { it.execute(script()) }
        } finally {
            connection.setNetworkTimeout({ it.run() }, timeout)
        }
    }

    private fun script() = checkNotNull(javaClass.getResourceAsStream("/db/observation-places.sql"))
        .bufferedReader().use { it.readText() }
}
