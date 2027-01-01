package dev.wonderdesk.wayfinder

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SafeAddTest {
    private fun fixture(run: (Context, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "safe-add-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        try { Safe.setUp(context, "fixture-password", ""); run(context, root) }
        finally { Safe.lock(context); root.deleteRecursively() }
    }

    @Test fun addingLocksAndRetainsTheCompleteFile() = fixture { context, root ->
        val original = File(root, "fixture.txt").apply { writeText("A complete private fixture.\n") }
        Safe.addAndLock(context, listOf(original), Jobs.Job(0, "Add fixture") {})
        assertFalse(Safe.unlocked)
        assertFalse(original.exists())
        assertTrue(Safe.unlock(context, "fixture-password"))
        val item = Safe.items(context).single()
        val bytes = ByteArray(item.size.toInt())
        Safe.reader(context, item.id).use { assertEquals(bytes.size, it.read(0, bytes.size, bytes)) }
        assertEquals("A complete private fixture.\n", bytes.decodeToString())
    }

    /** What was open in the viewer kept its list of names after locking, and came back with black pictures (1 January report). */
    @Test fun lockingTakesAwayWhatWasBeingLookedAt() = fixture { context, root ->
        Preview.showPrivate(listOf(File(root, "secret name.mp4")), 0) {}
        assertTrue(Preview.current != null)
        Safe.lock(context)
        assertNull(Preview.current)
        Preview.show(listOf(File(root, "ordinary.txt")), 0)
        Safe.lock(context)
        assertTrue("an ordinary file stays open", Preview.current != null)
        Preview.current = null
    }

    /** Five minutes unused is locked, even before anything has noticed: no list, and using it can't bring it back. */
    @Test fun anExpiredFolderCannotBeRead() = fixture { context, _ ->
        Safe.lastUse = System.currentTimeMillis() - 6 * 60_000
        Safe.touch()
        assertFalse(Safe.unlocked)
        assertTrue(runCatching { Safe.items(context) }.isFailure)
        assertFalse(Safe.unlocked)
    }

    @Test fun cancellationLocksAndKeepsTheOriginal() = fixture { context, root ->
        val original = File(root, "fixture.txt").apply { writeText("Keep me") }
        val job = Jobs.Job(0, "Cancelled fixture") {}.apply { cancelled = true }
        try { Safe.addAndLock(context, listOf(original), job); fail("Cancellation was ignored") }
        catch (_: Cancelled) { }
        assertFalse(Safe.unlocked)
        assertEquals("Keep me", original.readText())
        assertTrue(Safe.unlock(context, "fixture-password"))
        assertTrue(Safe.items(context).isEmpty())
    }

    @Test fun cancellingBeforeTheMoveStartsAlsoLocks() = fixture { context, root ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val release = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(1)
        val original = File(root, "queued.txt").apply { writeText("Still here") }
        try {
            instrumentation.runOnMainSync {
                Jobs.enqueue(context, "Queue fixture", onFinished = { finished.countDown() }) { release.await(20, java.util.concurrent.TimeUnit.SECONDS) }
                val queued = Safe.enqueueAdd(context, listOf(original))
                assertEquals("waiting", queued.state)
                Jobs.cancel(queued)
                assertEquals("cancelled", queued.state)
                assertFalse(Safe.unlocked)
            }
            assertEquals("Still here", original.readText())
        } finally {
            release.countDown()
            assertTrue(finished.await(10, java.util.concurrent.TimeUnit.SECONDS))
        }
    }
}
