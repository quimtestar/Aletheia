package aletheia.webserver

import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceConfiguration
import java.io.File
import java.util.Properties

/**
 * Configuration of the stand-alone web server, read from a properties file
 * (see `aletheia.webserver.properties.sample`).
 */
data class WebServerConfiguration(
    val dbFile: File,
    val readOnly: Boolean = true,
    val allowCreate: Boolean = false,
    val allowUpgrade: Boolean = false,
    val cachePercent: Int = 50,
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    /** Origins allowed by CORS (e.g. `http://localhost:5173`). Empty: CORS disabled. */
    val corsOrigins: List<String> = emptyList(),
) {
    fun persistenceConfiguration(): BerkeleyDBPersistenceConfiguration =
        BerkeleyDBPersistenceConfiguration().also {
            it.dbFile = dbFile
            it.isReadOnly = readOnly
            it.isAllowCreate = allowCreate
            it.isAllowUpgrade = allowUpgrade
            it.cachePercent = cachePercent
        }

    companion object {
        private const val PREFIX = "aletheia.webserver."

        fun load(file: File): WebServerConfiguration {
            val props = Properties()
            file.reader().use(props::load)
            return fromProperties(props)
        }

        fun fromProperties(props: Properties): WebServerConfiguration {
            fun get(key: String): String? = props.getProperty(PREFIX + key)?.trim()?.ifEmpty { null }
            fun bool(key: String, default: Boolean) = get(key)?.toBooleanStrict() ?: default
            fun int(key: String, default: Int) = get(key)?.toInt() ?: default

            val dbFile = get("dbfile_name") ?: throw IllegalArgumentException("Missing property ${PREFIX}dbfile_name")
            return WebServerConfiguration(
                dbFile = File(dbFile),
                readOnly = bool("read_only", true),
                allowCreate = bool("allow_create", false),
                allowUpgrade = bool("allow_upgrade", false),
                cachePercent = int("cache_percent", 50),
                host = get("host") ?: "127.0.0.1",
                port = int("port", 8080),
                corsOrigins = get("cors_origins")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
            )
        }
    }
}
