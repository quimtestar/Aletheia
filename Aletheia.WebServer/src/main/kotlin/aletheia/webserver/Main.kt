package aletheia.webserver

import aletheia.log4j.LoggerManager
import aletheia.version.VersionManager
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.io.File
import kotlin.system.exitProcess

private const val DEFAULT_CONF_FILE = "aletheia.webserver.properties"

/**
 * Stand-alone Aletheia navigation web server: serves the read-only `/api/v1`
 * and the web client over a BerkeleyDB database, which it opens read-only on
 * demand and reopens when another process changes it.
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
    if (RefreshingBerkeleyDBPersistence.logSignature(conf.dbFile) == null) {
        System.err.println("No BerkeleyDB database in ${conf.dbFile.absolutePath}")
        exitProcess(1)
    }
    logger.info("Database ${conf.dbFile}: read-only, opened on demand, checked for changes every " +
        "${conf.refreshInterval.toMillis() / 1000.0} s, " +
        (if (conf.idleTimeout.isZero) "never closed when idle" else "closed after ${conf.idleTimeout.toMillis() / 1000.0} s idle"))
    val persistence = RefreshingBerkeleyDBPersistence(conf.dbFile, conf.cachePercent, conf.refreshInterval, conf.idleTimeout)

    // Ktor installs its own shutdown hook (SIGTERM/SIGINT): the database is
    // closed (if open) once the application has stopped serving requests.
    val server = embeddedServer(Netty, host = conf.host, port = conf.port) {
        aletheiaApi(persistence, conf.corsOrigins, ClientConfig(conf.catalogContext?.toString()))
        monitor.subscribe(ApplicationStopped) { persistence.close() }
    }
    logger.info("Listening on http://${conf.host}:${conf.port}/api/v1")
    server.start(wait = true)
}
