package de.danielscholz.fileSync.actions.sync

import de.danielscholz.fileSync.SyncFilesParams
import de.danielscholz.fileSync.ui.UI
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Tests for collisions: the same file was changed in source AND in target since the last sync.
 *
 * Every test
 *  1. creates files in source and runs an initial sync (-> common base / last sync result),
 *  2. changes the files in source and target,
 *  3. runs the sync again and checks the result.
 *
 * Two kinds of expected results:
 *  - [assertAutoFixed]: pseudo collision; the sync must merge both changes without conflict and without failure,
 *    and a further sync must have nothing left to do (no endless loop of failing actions).
 *  - [assertConflict]: real collision; the sync must report a conflict and must not touch any file.
 *
 * Abbreviations: C = contentChanged, M = modifiedChanged, D = deleted, A = added,
 * R = movedOrRenamed, RC = movedAndContentChanged.
 */
class SyncCollisionTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var source: File
    private lateinit var target: File

    private val t0: Instant = Instant.parse("2024-01-01T10:00:00Z")
    private val t1: Instant = Instant.parse("2024-02-01T10:00:00Z")
    private val t2: Instant = Instant.parse("2024-03-01T10:00:00Z")

    @BeforeEach
    fun setup() {
        source = File(tempDir, "source").apply { mkdirs() }
        target = File(tempDir, "target").apply { mkdirs() }
    }

    // ------------------------------------------------------------------------------------------------
    // C + M
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `C+M - content changed in source, only modification date changed in target - content wins`() {
        initialSync("file.txt" to "v1")

        source.write("file.txt", "v2 source", t1)
        target.touch("file.txt", t2)

        assertAutoFixed("file.txt" to ("v2 source" at t1))
    }

    @Test
    fun `M+C - only modification date changed in source, content changed in target - content wins`() {
        initialSync("file.txt" to "v1")

        source.touch("file.txt", t2)
        target.write("file.txt", "v2 target", t1)

        assertAutoFixed("file.txt" to ("v2 target" at t1))
    }

    // ------------------------------------------------------------------------------------------------
    // M + D
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `M+D - only modification date changed in source, deleted in target - deletion wins`() {
        initialSync("file.txt" to "v1", "other.txt" to "other")

        source.touch("file.txt", t1)
        target.delete("file.txt")

        assertAutoFixed("other.txt" to ("other" at t0))
    }

    @Test
    fun `D+M - deleted in source, only modification date changed in target - deletion wins`() {
        initialSync("file.txt" to "v1", "other.txt" to "other")

        source.delete("file.txt")
        target.touch("file.txt", t1)

        assertAutoFixed("other.txt" to ("other" at t0))
    }

    // ------------------------------------------------------------------------------------------------
    // R + M
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `R+M - renamed in source, only modification date changed in target - rename and new date are merged`() {
        initialSync("a.txt" to "v1")

        source.move("a.txt", "b.txt")
        target.touch("a.txt", t1)

        assertAutoFixed("b.txt" to ("v1" at t1))
    }

    @Test
    fun `R+M - moved to other folder in source, only modification date changed in target - move and new date are merged`() {
        initialSync("dir1/a.txt" to "v1")

        source.move("dir1/a.txt", "dir2/a.txt")
        target.touch("dir1/a.txt", t1)

        assertAutoFixed("dir2/a.txt" to ("v1" at t1))
    }

    // ------------------------------------------------------------------------------------------------
    // R + C
    // ------------------------------------------------------------------------------------------------

    /** Already detected by CheckAndFix (contentChanged.from() - currentFiles, reverse direction). Regression test. */
    @Test
    fun `R+C - renamed in source, content changed in target - conflict`() {
        initialSync("a.txt" to "v1")

        source.move("a.txt", "b.txt")
        target.write("a.txt", "v2 target", t1)

        assertConflict("a.txt")
    }

    // ------------------------------------------------------------------------------------------------
    // RC + C / RC + M
    // ------------------------------------------------------------------------------------------------

    /** Already detected by CheckAndFix (contentChanged.from() - currentFiles, reverse direction). Regression test. */
    @Test
    fun `RC+C - moved and content changed in source, content changed in target - conflict and target change is not discarded`() {
        initialSync("dir1/a.txt" to "v1")

        source.move("dir1/a.txt", "dir2/a.txt")
        source.write("dir2/a.txt", "v2 source", t1)
        target.write("dir1/a.txt", "v2 target", t2)

        assertConflict("a.txt")
    }

    @Test
    fun `RC+M - moved and content changed in source, only modification date changed in target - conflict`() {
        initialSync("dir1/a.txt" to "v1")

        source.move("dir1/a.txt", "dir2/a.txt")
        source.write("dir2/a.txt", "v2 source", t1)
        target.touch("dir1/a.txt", t2)

        assertConflict("a.txt")
    }

    // ------------------------------------------------------------------------------------------------
    // RC + RC (identical)
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `RC+RC - identically moved and content changed in source and target - no conflict`() {
        initialSync("dir1/a.txt" to "v1")

        source.move("dir1/a.txt", "dir2/a.txt")
        source.write("dir2/a.txt", "v2", t1)
        target.move("dir1/a.txt", "dir2/a.txt")
        target.write("dir2/a.txt", "v2", t1)

        assertAutoFixed("dir2/a.txt" to ("v2" at t1))
    }

    // ------------------------------------------------------------------------------------------------
    // R + (D + A): the same rename, but detected differently
    // ------------------------------------------------------------------------------------------------

    /**
     * Within target the rename is not detected as rename (but as deletion + addition), because there is
     * an additional copy with identical content and modification date (ignoreDuplicatesOnIntersect).
     */
    @Test
    fun `R vs D+A - identically renamed in source and target, but in target not detected as rename - no conflict`() {
        initialSync("a.txt" to "v1")

        source.move("a.txt", "b.txt")
        target.move("a.txt", "b.txt")
        target.copy("b.txt", "c.txt") // creates a duplicate in target -> rename is not detected there

        assertAutoFixed(
            "b.txt" to ("v1" at t0),
            "c.txt" to ("v1" at t0),
        )
    }

    // ------------------------------------------------------------------------------------------------
    // folder deleted / renamed vs. new file within this folder
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `folder deleted in source, new file added within this folder in target - conflict`() {
        initialSync("F/a.txt" to "v1")

        source.delete("F")
        target.write("F/new.txt", "new", t1)

        assertConflict("/F/")
    }

    @Test
    fun `folder renamed in source, new file added within old folder in target - conflict`() {
        initialSync("F/a.txt" to "v1")

        source.move("F", "G")
        target.write("F/new.txt", "new", t1)

        assertConflict("/F/")
    }

    @Test
    fun `folder deleted in source, existing file moved into this folder in target - conflict`() {
        initialSync("F/a.txt" to "v1", "b.txt" to "b")

        source.delete("F")
        target.move("b.txt", "F/b.txt")

        assertConflict("/F/")
    }

    // ------------------------------------------------------------------------------------------------
    // further combinations, which could be merged automatically (lower priority)
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `R+RC - moved to same destination in source and target, additionally content changed in source - merged to content change`() {
        initialSync("dir1/a.txt" to "v1")

        source.move("dir1/a.txt", "dir2/a.txt")
        source.write("dir2/a.txt", "v2", t1)
        target.move("dir1/a.txt", "dir2/a.txt")

        assertAutoFixed("dir2/a.txt" to ("v2" at t1))
    }

    /**
     * Source made an identical copy b.txt of a.txt, target renamed a.txt to b.txt.
     * The rename corresponds to "delete a.txt + add b.txt"; the addition of b.txt is identical on both sides.
     */
    @Test
    fun `A vs R - identical file added in source at destination of rename in target - merged`() {
        initialSync("a.txt" to "v1")

        source.copy("a.txt", "b.txt")
        target.move("a.txt", "b.txt")

        assertAutoFixed("b.txt" to ("v1" at t0))
    }


    // ================================================================================================
    // helper
    // ================================================================================================

    private data class Content(val text: String, val modified: Instant)

    private infix fun String.at(modified: Instant) = Content(this, modified)

    private class SyncRun(val conflicts: List<String>, val failures: List<String>, val actions: Int) {
        override fun toString() = "conflicts: $conflicts, failures: $failures, actions: $actions"
    }

    private fun sync(): SyncRun {
        // UI is a global object: reset all values which are evaluated by the tests
        UI.conflicts = listOf()
        UI.failures = listOf()
        UI.warnings = listOf()
        UI.totalActions = -1 // stays -1, if no actions were created (e.g. because of conflicts)
        UI.actionsExecuted = 0
        UI.syncFinished = false

        val params = SyncFilesParams().apply {
            syncName = "test"
            confirmations = false
            minDiskFreeSpaceMB = 0
            minDiskFreeSpacePercent = 0
            maxChangedFilesWarningPercent = 100
            minAllowedChanges = Int.MAX_VALUE
        }

        SyncFiles(
            syncFilesParams = params,
            sourceDir = source.canonicalFile,
            targetDir = target.canonicalFile,
            filter = getFilter(params.defaultExcludedFiles, params.defaultExcludedPaths),
            encryptSourcePaths = listOf(),
            encryptTargetPaths = listOf(),
        ).sync()

        return SyncRun(UI.conflicts.map { it.first }, UI.failures, UI.totalActions)
    }

    /** Creates the files in source (modification date [t0]) and synchronizes them to target. */
    private fun initialSync(vararg files: Pair<String, String>) {
        files.forEach { [path, text] -> source.write(path, text, t0) }

        val run = sync()
        assertTrue(run.conflicts.isEmpty() && run.failures.isEmpty(), "initial sync failed: $run")
        assertEquals(snapshot(source), snapshot(target), "initial sync: source and target differ")
    }

    /**
     * Pseudo collision: sync must succeed without conflicts and failures, both directories must contain exactly
     * the [expectedFiles], and a further sync must have nothing left to do.
     */
    private fun assertAutoFixed(vararg expectedFiles: Pair<String, Content>) {
        val expected = expectedFiles.toMap()

        val run = sync()
        assertTrue(run.conflicts.isEmpty(), "unexpected conflicts: ${run.conflicts}")
        assertTrue(run.failures.isEmpty(), "unexpected failures: ${run.failures}")
        assertEquals(expected, snapshot(source).filesOnly(), "source dir")
        assertEquals(expected, snapshot(target).filesOnly(), "target dir")

        val run2 = sync()
        assertTrue(run2.conflicts.isEmpty() && run2.failures.isEmpty() && run2.actions == 0, "second sync still has something to do: $run2")
    }

    /**
     * Real collision: sync must report a conflict regarding [fileOrPathPart], must not produce failures
     * and must not change any file within source or target.
     */
    private fun assertConflict(fileOrPathPart: String) {
        val sourceBefore = snapshot(source)
        val targetBefore = snapshot(target)

        val run = sync()

        if (run.conflicts.none { fileOrPathPart in it }) {
            fail("expected a conflict regarding '$fileOrPathPart', but was: $run")
        }
        assertTrue(run.failures.isEmpty(), "unexpected failures: ${run.failures}")
        assertEquals(sourceBefore, snapshot(source), "source dir must not be changed")
        assertEquals(targetBefore, snapshot(target), "target dir must not be changed")
    }

    /**
     * All files and folders (except .syncFiles directory and lockfile) with path relative to [this].
     * Folders end with '/' and have an empty content.
     */
    private fun snapshot(dir: File): Map<String, Content> {
        val result = sortedMapOf<String, Content>()
        dir.walkTopDown()
            .onEnter { it.name != SyncFiles.syncFilesDir }
            .filter { it != dir && it.name != ".syncFiles_lockfile" }
            .forEach {
                val relPath = it.relativeTo(dir).invariantSeparatorsPath
                result[if (it.isDirectory) "$relPath/" else relPath] =
                    if (it.isDirectory) Content("", Instant.EPOCH)
                    else Content(it.readText(), Instant.ofEpochMilli(it.lastModified() / 1000 * 1000))
            }
        return result
    }

    private fun Map<String, Content>.filesOnly() = filterKeys { !it.endsWith("/") }

    private fun File.write(path: String, text: String, modified: Instant) {
        val file = File(this, path)
        file.parentFile.mkdirs()
        file.writeText(text)
        file.setLastModified(modified.toEpochMilli()) || throw Exception("setLastModified failed")
    }

    private fun File.touch(path: String, modified: Instant) {
        val file = File(this, path)
        if (!file.isFile) throw Exception("$file does not exist")
        file.setLastModified(modified.toEpochMilli()) || throw Exception("setLastModified failed")
    }

    /** Moves/renames a file or folder (modification date is preserved). */
    private fun File.move(from: String, to: String) {
        val toFile = File(this, to)
        toFile.parentFile.mkdirs()
        Files.move(File(this, from).toPath(), toFile.toPath())
    }

    /** Copies a file (modification date is preserved). */
    private fun File.copy(from: String, to: String) {
        val toFile = File(this, to)
        toFile.parentFile.mkdirs()
        Files.copy(File(this, from).toPath(), toFile.toPath(), COPY_ATTRIBUTES)
    }

    /** Deletes a file or a folder (recursively). */
    private fun File.delete(path: String) {
        File(this, path).deleteRecursively() || throw Exception("delete of $path failed")
    }
}
