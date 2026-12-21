package aletheia.webserver

import aletheia.persistence.PersistenceManager
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceConfiguration
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock

/** Where requests get their [PersistenceManager] from. */
interface PersistenceSource : AutoCloseable {
    /** Runs [block] with a persistence manager that stays open until it returns. */
    fun <T> use(block: (PersistenceManager) -> T): T
}

/** Always the same, already open, persistence manager (owned by the caller). */
class FixedPersistence(private val persistenceManager: PersistenceManager) : PersistenceSource {
    override fun <T> use(block: (PersistenceManager) -> T): T = block(persistenceManager)
    override fun close() {}
}

class DatabaseUnavailableException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * A resource opened on demand and reopened when what it reads has changed.
 *
 * A BerkeleyDB JE read-only environment sees the database as it was when it
 * was opened; to see what another process wrote since, it must be closed and
 * opened again. And within a process there can be only one open at a time
 * (JE shares the environment per directory, and Aletheia's persistence
 * manager refuses a second one on the same path). Hence:
 *
 * - It is opened by the first request, not before.
 * - At most once per [refreshInterval], a request compares the cheap
 *   [signature] of the files with the one taken when opening. If it changed,
 *   new requests wait while the ones in progress finish, then it is closed and
 *   opened again. However fast the writer goes, that is at most one reopening
 *   per interval, and only while requests come.
 * - After [idleTimeout] without requests it is closed (an open read-only
 *   environment keeps the writer from deleting old log files). Zero: never.
 */
class RefreshingResource<R : Any>(
    private val name: String,
    private val open: () -> R,
    private val close: (R) -> Unit,
    private val signature: () -> Any?,
    private val refreshInterval: Duration,
    private val idleTimeout: Duration,
    private val clock: () -> Long = System::nanoTime,
    startIdleMonitor: Boolean = true,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(RefreshingResource::class.java)

    // Fair: a reopening waiting for the write lock holds back new readers, so
    // the requests in progress drain.
    private val lock = ReentrantReadWriteLock(true)
    private val checkLock = Any()

    @Volatile private var current: R? = null
    @Volatile private var currentSignature: Any? = null
    @Volatile private var closed = false
    private val lastCheck = AtomicLong()
    private val lastUse = AtomicLong(clock())

    /** How many times it has been opened (for tests and logs). */
    @Volatile var openings = 0
        private set

    val isOpen: Boolean get() = current != null

    private val idleMonitor: ScheduledExecutorService? =
        if (startIdleMonitor && !idleTimeout.isZero) {
            val period = idleTimeout.dividedBy(4).coerceIn(Duration.ofSeconds(1), Duration.ofMinutes(1)).toMillis()
            Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "$name-idle-monitor").apply { isDaemon = true } }
                .also { it.scheduleWithFixedDelay(::closeIfIdle, period, period, TimeUnit.MILLISECONDS) }
        } else null

    fun <T> use(block: (R) -> T): T {
        while (true) {
            if (needsReopening()) reopen()
            val readLock = lock.readLock()
            readLock.lock()
            try {
                val resource = current ?: continue // closed meanwhile (idle): open it again
                lastUse.set(clock())
                return block(resource)
            } finally {
                readLock.unlock()
            }
        }
    }

    private fun needsReopening(): Boolean {
        check(!closed) { "$name is closed" }
        if (current == null) return true
        val now = clock()
        if (now - lastCheck.get() < refreshInterval.toNanos()) return false
        synchronized(checkLock) {
            // Another request may have just checked.
            if (now - lastCheck.get() < refreshInterval.toNanos()) return false
            lastCheck.set(now)
            return signature() != currentSignature
        }
    }

    private fun reopen() {
        val writeLock = lock.writeLock()
        writeLock.lock()
        try {
            check(!closed) { "$name is closed" }
            // Taken before opening: a change made while opening is caught by the next check.
            val newSignature = signature()
            val old = current
            if (old != null && newSignature == currentSignature) return // someone else just did it
            if (old != null) {
                logger.info("Closing {} (changed)", name)
                current = null
                close(old)
            }
            logger.info("Opening {}", name)
            val start = System.nanoTime()
            current = try {
                open()
            } catch (e: RuntimeException) {
                throw DatabaseUnavailableException("Cannot open $name: ${e.message}", e)
            }
            currentSignature = newSignature
            lastCheck.set(clock())
            openings++
            logger.info("Opened {} in {} ms", name, (System.nanoTime() - start) / 1_000_000)
        } finally {
            writeLock.unlock()
        }
    }

    /** Closes it if unused for [idleTimeout] and no request is using it. */
    fun closeIfIdle() {
        if (idleTimeout.isZero || current == null || clock() - lastUse.get() < idleTimeout.toNanos()) return
        val writeLock = lock.writeLock()
        if (!writeLock.tryLock()) return // in use
        try {
            val resource = current ?: return
            if (clock() - lastUse.get() < idleTimeout.toNanos()) return
            logger.info("Closing {} (idle)", name)
            current = null
            close(resource)
        } finally {
            writeLock.unlock()
        }
    }

    override fun close() {
        idleMonitor?.shutdownNow()
        val writeLock = lock.writeLock()
        writeLock.lock()
        try {
            if (closed) return
            closed = true
            current?.let {
                logger.info("Closing {}", name)
                current = null
                close(it)
            }
        } finally {
            writeLock.unlock()
        }
    }
}

/**
 * The server's database: a BerkeleyDB environment, always opened read-only,
 * on demand, and reopened when its log files change (see [RefreshingResource]).
 */
class RefreshingBerkeleyDBPersistence(
    dbFile: File,
    cachePercent: Int,
    refreshInterval: Duration,
    idleTimeout: Duration,
) : PersistenceSource {
    private val resource = RefreshingResource(
        name = "database $dbFile",
        open = {
            BerkeleyDBPersistenceManager(BerkeleyDBPersistenceConfiguration().also {
                it.dbFile = dbFile
                it.isReadOnly = true
                it.isAllowCreate = false
                it.isAllowUpgrade = false
                it.cachePercent = cachePercent
            })
        },
        close = { it.close() },
        signature = { logSignature(dbFile) },
        refreshInterval = refreshInterval,
        idleTimeout = idleTimeout,
    )

    override fun <T> use(block: (PersistenceManager) -> T): T = resource.use(block)
    override fun close() = resource.close()

    companion object {
        /**
         * The state of a JE environment's log: JE only appends to its last
         * `.jdb` file, and starts a new one when full; the cleaner deletes old
         * ones. Null if there is none.
         */
        fun logSignature(dir: File): Any? {
            val files = dir.listFiles { f -> f.name.endsWith(".jdb") } ?: return null
            val last = files.maxByOrNull { it.name } ?: return null
            return listOf(last.name, last.length(), last.lastModified(), files.size)
        }
    }
}
