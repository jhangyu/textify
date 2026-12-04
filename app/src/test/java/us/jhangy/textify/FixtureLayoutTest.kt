package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The one fixture rule, checked over the whole unit-test tree (app/src/test):
 * - test data lives only in `src/test/resources/fixtures/<test-class-kebab>/<subject>-<variant>.<ext>`
 *   (lowercase a-z0-9 and dashes), at most [MAX_FIXTURE_BYTES] each, and is loaded from the classpath
 *   (`javaClass.getResource("/fixtures/...")`);
 * - no other file in the test tree besides Kotlin/Java sources;
 * - no test source reads files outside the test tree (home dir, working dir, scripts/tmp, caches, /tmp).
 */
class FixtureLayoutTest {

    /** Gradle runs unit tests with the module directory (app/) as working directory. */
    private val testTree = File("src/test").absoluteFile

    private fun files() = testTree.walkTopDown().filter { it.isFile }.map { it.relativeTo(testTree).invariantSeparatorsPath }.toList()

    @Test
    fun fixturesFollowTheLayoutAndStayInTheTestTree() {
        assertTrue("expected the unit-test tree at $testTree, not found", testTree.isDirectory)
        val all = files()
        assertTrue("expected test sources under $testTree, found none", all.any { it.endsWith("Test.kt") })
        val bad = all.filterNot { SOURCE.matches(it) || FIXTURE.matches(it) }
        assertEquals("files in $testTree outside the fixture layout resources/fixtures/<test-class-kebab>/<subject>-<variant>.<ext>", emptyList<String>(), bad)
        val big = all.filter { FIXTURE.matches(it) && File(testTree, it).length() > MAX_FIXTURE_BYTES }
        assertEquals("fixtures over $MAX_FIXTURE_BYTES bytes", emptyList<String>(), big)
    }

    @Test
    fun testSourcesReadNoFilesOutsideTheTestTree() {
        val self = "java/us/jhangy/textify/FixtureLayoutTest.kt"
        val hits = files().filter { SOURCE.matches(it) && it != self }.flatMap { path ->
            File(testTree, path).readLines().withIndex()
                .filter { (_, line) -> OUTSIDE.any { it in line } }
                .map { (i, line) -> "$path:${i + 1}: ${line.trim()}" }
        }
        assertEquals("test sources reading outside the test tree (use a classpath fixture)", emptyList<String>(), hits)
    }

    private companion object {
        const val MAX_FIXTURE_BYTES = 256 * 1024
        val SOURCE = Regex("""(java|kotlin)/.+\.(kt|java)""")
        val FIXTURE = Regex("""resources/fixtures/[a-z0-9]+(-[a-z0-9]+)*/[a-z0-9]+(-[a-z0-9]+)+\.[a-z0-9]+""")
        val OUTSIDE = listOf("user.home", "user.dir", "scripts/tmp", ".cache/", "\"/tmp", "File(\"/")
    }
}
