package aletheia.webserver

import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager
import java.io.File
import java.time.Duration
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The server's read-only database following the changes made by another
 * process ([TestWriter]) that keeps it open read-write meanwhile.
 */
class RefreshingBerkeleyDBPersistenceTest {
    private lateinit var dbDir: File
    private lateinit var writer: Process

    @BeforeTest
    fun setUp() {
        dbDir = createTempDirectory("aletheia-webserver-refresh-test").toFile()
        writer = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"),
            TestWriter::class.java.name, dbDir.path,
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        assertEquals("ready", writer.inputReader().readLine())
    }

    @AfterTest
    fun tearDown() {
        if (writer.isAlive) command("quit")
        writer.waitFor()
        dbDir.deleteRecursively()
    }

    private fun command(c: String) {
        writer.outputWriter().apply { write(c + "\n"); flush() }
        writer.inputReader().readLine()
    }

    private fun roots(p: PersistenceSource): Set<String> = p.use { pm ->
        pm.beginTransaction().use { tx -> pm.rootContexts(tx).values.mapNotNull { it.identifier?.qualifiedName() }.toSet() }
    }

    /** The writer's commits reach the files within seconds (JE flushes its log buffer periodically). */
    private fun eventually(p: PersistenceSource, expected: Set<String>) {
        val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        var seen: Set<String>
        do {
            seen = runCatching { roots(p) }.getOrDefault(emptySet())
            if (seen == expected) return
            Thread.sleep(200)
        } while (System.nanoTime() < deadline)
        assertEquals(expected, seen)
    }

    private fun withPersistence(block: (PersistenceSource) -> Unit) {
        val p = RefreshingBerkeleyDBPersistence(dbDir, 10, Duration.ZERO, Duration.ofMinutes(10))
        try {
            block(p)
        } finally {
            p.close()
        }
    }

    @Test
    fun followsAnotherProcessWritingToTheDatabase() {
        command("add A")
        withPersistence { p ->
            eventually(p, setOf("A"))
            command("add B")
            eventually(p, setOf("A", "B"))
            command("add C")
            eventually(p, setOf("A", "B", "C"))
        }
    }

    @Test
    fun neverWritesTheDatabase() {
        command("add A")
        withPersistence { p ->
            eventually(p, setOf("A"))
            p.use { pm -> assertTrue((pm as BerkeleyDBPersistenceManager).isReadOnly, "opened read-only") }
        }
    }
}
