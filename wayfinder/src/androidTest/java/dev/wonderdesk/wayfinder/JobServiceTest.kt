package dev.wonderdesk.wayfinder

import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class JobServiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    /** Everything posted so far has run. Not waitForIdleSync: the moving background never lets the screen be idle, and that hung. */
    private fun settle() { repeat(3) { main { }; SystemClock.sleep(150) } }
    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < end) {
            var ready = false
            main { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(message)
    }
    @Suppress("DEPRECATION")
    private fun serviceRunning() = context.getSystemService(ActivityManager::class.java)
        .getRunningServices(100).any { it.service.className == JobService::class.java.name }

    @Before fun openApp() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        settle()
        await("Previous file work did not finish") { Jobs.active.isEmpty() }
        main { Jobs.clearFinished() }
    }

    @Test fun lateStartAfterQueueDrainsDoesNotLeaveAnIdleService() {
        main { context.startService(Intent(context, JobService::class.java)) }
        settle()
        await("An empty queue left JobService running") { !serviceRunning() }
        // A stale notification action must also stop instead of acquiring a wake lock forever.
        main { context.startService(Intent(context, JobService::class.java).setAction("cancel")) }
        settle()
        await("An idle Cancel action left JobService running") { !serviceRunning() }
    }

    @Test fun failingUiListenerDoesNotStrandQueuedWorkOrService() {
        lateinit var first: Jobs.Job
        lateinit var second: Jobs.Job
        val listener: (Jobs.Job) -> Unit = { throw IllegalStateException("Closed UI fixture") }
        try {
            main {
                Jobs.listeners += listener
                first = Jobs.enqueue(context, "First fixture") {}
                second = Jobs.enqueue(context, "Second fixture") {}
            }
            await("A listener failure stranded the queue") { first.state == "done" && second.state == "done" }
            await("Completed work left JobService running") { !serviceRunning() }
        } finally { main { Jobs.listeners -= listener } }
    }

    @Test fun cancellingWaitingWorkDoesNotCancelTheRunningOperation() {
        val release = CountDownLatch(1)
        lateinit var first: Jobs.Job
        lateinit var second: Jobs.Job
        try {
            main {
                first = Jobs.enqueue(context, "Running fixture") { release.await(20, TimeUnit.SECONDS); it.check() }
                second = Jobs.enqueue(context, "Waiting fixture") { error("Cancelled job must not run") }
                Jobs.cancel(second)
                assertFalse("Cancelling the queue affected the running copy", Ops.cancel)
            }
            release.countDown()
            await("Running job failed after cancelling a queued job") { first.state == "done" }
            main { assertEquals("cancelled", second.state) }
            await("Completed work left JobService running") { !serviceRunning() }
        } finally { release.countDown() }
    }

    @Test fun androidTimeoutStopsImmediatelyEvenWhenIoIsBlocked() {
        if (Build.VERSION.SDK_INT < 35) return
        val device = UiDevice.getInstance(instrumentation)
        val key = "data_sync_fgs_timeout_duration"
        val previous = device.executeShellCommand("device_config get activity_manager $key").trim()
        val release = CountDownLatch(1)
        val exited = CountDownLatch(1)
        lateinit var running: Jobs.Job
        lateinit var waiting: Jobs.Job
        try {
            device.executeShellCommand("device_config put activity_manager $key 1500")
            main {
                running = Jobs.enqueue(context, "Blocked I/O fixture") {
                    try { release.await(25, TimeUnit.SECONDS); it.check() } finally { exited.countDown() }
                }
                waiting = Jobs.enqueue(context, "Must not start after timeout") { error("Timed-out queue restarted") }
            }
            await("JobService did not start") { serviceRunning() && running.state == "running" }
            device.pressHome()
            await("Android timeout did not cancel the queue") { running.cancelled && waiting.state == "cancelled" }
            await("Timed-out service waited for blocked I/O") { !serviceRunning() }
            main {
                assertTrue(running.error.orEmpty().contains("time limit"))
                assertEquals("cancelled", running.state)
            }
            release.countDown()
            assertTrue(exited.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            if (previous == "null" || previous.isEmpty()) device.executeShellCommand("device_config delete activity_manager $key")
            else device.executeShellCommand("device_config put activity_manager $key $previous")
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
