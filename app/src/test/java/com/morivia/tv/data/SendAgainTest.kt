package com.morivia.tv.data

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/** A dispatcher with a clock of its own, so hours pass at once. */
@OptIn(InternalCoroutinesApi::class)
private class PretendTime : CoroutineDispatcher(), Delay {
    private class Task(val at: Long, val run: Runnable)
    private val tasks = ArrayList<Task>()
    var now = 0L
        private set

    private fun add(after: Long, run: Runnable) = Task(now + after, run).also { tasks += it }

    override fun dispatch(context: CoroutineContext, block: Runnable) { add(0, block) }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val task = add(timeMillis) { with(continuation) { resumeUndispatched(Unit) } }
        continuation.invokeOnCancellation { tasks -= task }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val task = add(timeMillis, block)
        return DisposableHandle { tasks -= task }
    }

    /** Lets [ms] pass, with everything that is due in it. */
    fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val next = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
            tasks -= next
            now = maxOf(now, next.at)
            next.run.run()
        }
        now = end
    }
}

/** When what the account could not take goes again by itself (395). */
class SendAgainTest {
    private var waiting = false
    private var serverUp = false
    private var allowed = true
    private val tries = mutableListOf<Long>()

    private val time = PretendTime()

    private fun again(): SendAgain {
        lateinit var again: SendAgain
        again = SendAgain(CoroutineScope(time), waits = { waiting }, mayTry = { allowed }) {
            tries += time.now / 1000
            if (serverUp) waiting = false else again.failed()
        }
        return again
    }

    @Test
    fun `the waits grow to five minutes`() =
        assertEquals(listOf(30L, 60L, 120L, 240L, 300L, 300L, 300L), (0..6).map { SendAgain.waitMs(it) / 1000 })

    @Test
    fun `nothing is asked while nothing waits`() {
        val again = again().apply { start() }
        time.pass(3_600_000)
        again.failed()
        time.pass(3_600_000)
        assertTrue(tries.isEmpty())
        again.stop()
    }

    @Test
    fun `it tries after growing waits until it is taken, then rests`() {
        val again = again().apply { start() }
        time.pass(20_000)
        waiting = true
        again.failed()
        time.pass(13 * 60_000)
        // Failed at 20 s: 30 s, 1, 2, 4 and 5 minutes on.
        assertEquals(listOf(50L, 110L, 230L, 470L, 770L), tries)
        serverUp = true
        time.pass(5 * 60_000)
        assertEquals(1070L, tries.last())
        val done = tries.size
        time.pass(3_600_000)
        assertEquals(done, tries.size)
        // The next failure begins with half a minute again.
        serverUp = false
        waiting = true
        val at = time.now / 1000
        again.failed()
        time.pass(31_000)
        assertEquals(at + 30, tries.last())
        again.stop()
    }

    @Test
    fun `a network that comes back sends at once`() {
        val again = again().apply { start() }
        time.pass(1_000)
        waiting = true
        again.failed()
        time.pass(40_000)
        assertEquals(1, tries.size)
        serverUp = true
        again.networkBack()
        time.pass(2_000)
        assertEquals(2, tries.size)
        assertFalse(waiting)
        again.stop()
    }

    @Test
    fun `told to slow down it asks nothing, and stopped it asks nothing`() {
        val again = again().apply { start() }
        waiting = true
        allowed = false
        again.failed()
        time.pass(20 * 60_000)
        assertTrue(tries.isEmpty())
        allowed = true
        again.stop()
        time.pass(20 * 60_000)
        assertTrue(tries.isEmpty())
    }

    @Test
    fun `only what was tried counts as left over`() {
        val mine = SyncWaiting()
        val mark = SyncWaiting.Mark("tt1", "movie", "Film", null, null, watched = true, at = 10)
        mine.mark(mark)
        assertFalse(mine.leftOver)
        mine.tried(mine.fresh(withPlaces = true))
        assertTrue(mine.leftOver)
        // Changed again since: the new one has not been tried.
        mine.mark(mark.copy(watched = false, at = 20))
        assertFalse(mine.leftOver)
        // Kept from before the app was opened.
        assertTrue(SyncWaiting.fromJson(mine.toJson()).leftOver)
    }
}
