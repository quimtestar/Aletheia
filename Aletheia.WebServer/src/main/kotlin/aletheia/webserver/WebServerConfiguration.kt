package aletheia.webserver

import org.slf4j.LoggerFactory
import java.io.File
import java.time.Duration
import java.util.UUID
import java.util.Properties

/**
 * Configuration of the stand-alone web server, read from a properties file
 * (see `aletheia.webserver.properties.sample`).
 *
 * The database is always opened read-only, on demand, and reopened when it
 * changes (see [RefreshingResource]): another process may be writing to it.
 */
data class WebServerConfiguration(
    val dbFile: File,
    val cachePercent: Int = 50,
    /** Minimum time between checks for changes in the database. */
    val refreshInterval: Duration = Duration.ofSeconds(5),
    /** Close the database after this long without requests. Zero: never. */
    val idleTimeout: Duration = Duration.ofMinutes(10),
    /** The context whose catalog the web client shows next to the tree (as CatalogJTree); null: none. */
    val catalogContext: UUID? = null,
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    /** Origins allowed by CORS (e.g. `http://localhost:5173`). Empty: CORS disabled. */
    val corsOrigins: List<String> = emptyList(),
) {
    companion object {
        private const val PREFIX = "aletheia.webserver."

        /** Options of earlier versions, now ignored: the database is always read-only. */
        private val OBSOLETE = listOf("read_only", "allow_create", "allow_upgrade")

        private val logger = LoggerFactory.getLogger(WebServerConfiguration::class.java)

        fun load(file: File): WebServerConfiguration {
            val props = Properties()
            file.reader().use(props::load)
            return fromProperties(props)
        }

        fun fromProperties(props: Properties): WebServerConfiguration {
            fun get(key: String): String? = props.getProperty(PREFIX + key)?.trim()?.ifEmpty { null }
            fun int(key: String, default: Int) = get(key)?.toInt() ?: default
            fun seconds(key: String, default: Duration): Duration = get(key)?.let {
                val s = it.toBigDecimal()
                require(s.signum() >= 0) { "${PREFIX}$key must not be negative" }
                Duration.ofMillis(s.movePointRight(3).toLong())
            } ?: default

            for (key in OBSOLETE)
                if (get(key) != null)
                    logger.warn("Ignoring {}{}: the database is always opened read-only", PREFIX, key)

            val dbFile = get("dbfile_name") ?: throw IllegalArgumentException("Missing property ${PREFIX}dbfile_name")
            return WebServerConfiguration(
                dbFile = File(dbFile),
                cachePercent = int("cache_percent", 50),
                refreshInterval = seconds("refresh_interval", Duration.ofSeconds(5)),
                idleTimeout = seconds("idle_timeout", Duration.ofMinutes(10)),
                catalogContext = get("catalog_context")?.let {
                    try {
                        UUID.fromString(it)
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("Invalid uuid in ${PREFIX}catalog_context: '$it'", e)
                    }
                },
                host = get("host") ?: "127.0.0.1",
                port = int("port", 8080),
                corsOrigins = get("cors_origins")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
            )
        }
    }
}
