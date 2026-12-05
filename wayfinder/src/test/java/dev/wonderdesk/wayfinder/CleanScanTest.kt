package dev.wonderdesk.wayfinder

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CleanScanTest {
    private fun make(dir: File, name: String, bytes: ByteArray, at: Long) = File(dir, name).apply { writeBytes(bytes); setLastModified(at) }

    @Test fun only_identical_files_are_duplicates_and_oldest_comes_first() = runBlocking {
        val dir = Files.createTempDirectory("dupes").toFile()
        val size = 700 * 1024
        val a = ByteArray(size) { (it % 251).toByte() }
        val sameEnds = a.copyOf().also { it[size / 2] = 99 }          // same size, start and end; differs in the middle
        val newer = make(dir, "copy.bin", a, 2_000_000_000_000L)
        val older = make(dir, "orig.bin", a, 1_000_000_000_000L)
        val near = make(dir, "near.bin", sameEnds, 1_500_000_000_000L)
        val small = make(dir, "s1.txt", ByteArray(100), 0L); make(dir, "s2.txt", ByteArray(100), 0L)
        val groups = CleanScan.duplicates(listOf(newer, older, near, small, File(dir, "s2.txt")))
        assertEquals(listOf(listOf(older, newer)), groups)
        dir.deleteRecursively(); Unit
    }
}
