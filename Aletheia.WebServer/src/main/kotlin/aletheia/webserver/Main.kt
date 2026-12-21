package aletheia.webserver

import aletheia.log4j.LoggerManager
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager
import aletheia.version.VersionManager
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

private const val DEFAULT_CONF_FILE = "aletheia.webserver.properties"

/**
 * Stand-alone Aletheia navigation web server: opens its own BerkeleyDB
 * database and serves the read-only `/api/v1` over it.
 *
 * Usage: `aletheia-webserver [properties-file]` (default: `aletheia.webserver.properties`).
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "--version") {
        println(VersionManager.getVersion())
        return
    }
    // Must be set before anything touches Log4j (Aletheia's LoggerManager only sets a default).
    if (System.getProperty("log4j.configurationFile") == null)
        System.setProperty("log4j.configurationFile", "aletheia.webserver.log4j2.xml")
    LoggerManager.instance.setUncaughtExceptionHandler()
    val logger = LoggerManager.instance.logger()

    val confFile = File(args.firstOrNull() ?: DEFAULT_CONF_FILE)
    if (!confFile.isFile) {
        System.err.println("Configuration file not found: ${confFile.absolutePath}")
        exitProcess(1)
    }
    val conf = WebServerConfiguration.load(confFile)
    logger.info("Opening database ${conf.dbFile} (read only: ${conf.readOnly})")
    val persistenceManager = BerkeleyDBPersistenceManager(conf.persistenceConfiguration())
    val closed = AtomicBoolean(false)
    fun closePersistence() {
        if (closed.compareAndSet(false, true)) {
            logger.info("Closing database")
            persistenceManager.close()
        }
    }

    // Ktor installs its own shutdown hook (SIGTERM/SIGINT): the database is
    // closed once the application has stopped serving requests.
    val server = embeddedServer(Netty, host = conf.host, port = conf.port) {
        aletheiaApi(NavigationService(persistenceManager), conf.corsOrigins)
        monitor.subscribe(ApplicationStopped) { closePersistence() }
    }
    logger.info("Listening on http://${conf.host}:${conf.port}/api/v1")
    server.start(wait = true)
}
