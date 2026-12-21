package aletheia.webserver

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [RefreshingResource] with a fake resource, signature and clock. */
class RefreshingResourceTest {
    private class Res(val n: Int) {
        @Volatile var closed = false
    }

    private var now = 0L
    private var sig = 0
    private var opened = 0
    private val all = ArrayList<Res>()
    private var failOpen = false

    private fun seconds(s: Long) { now += TimeUnit.SECONDS.toNanos(s) }

    private val resource = RefreshingResource(
        name = "test",
        open = { if (failOpen) error("broken"); Res(++opened).also { synchronized(all) { all += it } } },
        close = { it.closed = true },
        signature = { sig },
        refreshInterval = Duration.ofSeconds(5),
        idleTimeout = Duration.ofMinutes(10),
        clock = { now },
        startIdleMonitor = false,
    )

    @AfterTest
    fun tearDown() = resource.close()

    @Test
    fun opensOnDemand() {
        assertFalse(resource.isOpen)
        assertEquals(1, resource.use { it.n })
        assertEquals(1, resource.use { it.n })
        assertEquals(1, opened)
    }

    @Test
    fun reopensOnlyWhenChangedAndAtMostOncePerInterval() {
        resource.use {}
        sig++
        seconds(2)
        assertEquals(1, resource.use { it.n }, "within the interval: not even checked")
        sig++
        seconds(4)
        assertEquals(2, resource.use { it.n }, "interval elapsed and changed: reopened")
        assertTrue(all[0].closed)
        seconds(6)
        assertEquals(2, resource.use { it.n }, "interval elapsed but unchanged: same")
        // Many changes in a row: one reopening per interval.
        repeat(100) { sig++; seconds(1); resource.use {} }
        assertEquals(2 + 100 / 5, opened)
    }

    @Test
    fun waitsForRequestsInProgressBeforeReopening() {
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow = thread { resource.use { inside.countDown(); release.await(); assertFalse(it.closed) } }
        inside.await()
        sig++
        seconds(6)
        var second = 0
        val next = thread { second = resource.use { it.n } }
        next.join(300)
        assertTrue(next.isAlive, "the reopening waits for the slow request")
        assertFalse(all[0].closed)
        release.countDown()
        slow.join(); next.join()
        assertEquals(2, second)
        assertTrue(all[0].closed)
    }

    @Test
    fun closesWhenIdleAndReopensOnNextRequest() {
        resource.use {}
        seconds(9 * 60)
        resource.closeIfIdle()
        assertTrue(resource.isOpen)
        seconds(60)
        resource.closeIfIdle()
        assertFalse(resource.isOpen)
        assertTrue(all[0].closed)
        assertEquals(2, resource.use { it.n })
    }

    @Test
    fun theIdleMonitorClosesItByItself() {
        val closedLatch = CountDownLatch(1)
        val real = RefreshingResource(
            name = "idle test",
            open = { Res(1) },
            close = { it.closed = true; closedLatch.countDown() },
            signature = { 0 },
            refreshInterval = Duration.ofSeconds(5),
            idleTimeout = Duration.ofSeconds(1),
        )
        try {
            val res = real.use { it }
            assertTrue(real.isOpen)
            // Monitor period: max(idle/4, 1 s); closed between 1 and ~2 s after the last request.
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS), "closed by the monitor, with no request")
            assertTrue(res.closed)
            assertFalse(real.isOpen)
            assertEquals(1, real.use { 1 }, "and reopened by the next request")
        } finally {
            real.close()
        }
    }

    @Test
    fun aFailedOpeningIsReportedAndRetried() {
        failOpen = true
        assertFailsWith<DatabaseUnavailableException> { resource.use {} }
        failOpen = false
        assertEquals(1, resource.use { it.n })
    }
}
