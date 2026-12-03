package com.autopanel.feature.script

import com.autopanel.core.model.ScriptFile
import org.junit.Assert.assertEquals
import org.junit.Test

class ScriptTreeTest {
    @Test
    fun `collapsed descendants stay hidden and reappear with their previous expansion`() {
        val nested = ScriptFile(
            title = "nested",
            type = "directory",
            children = listOf(ScriptFile(title = "job.py"))
        )
        val roots = listOf(ScriptFile(title = "jobs", type = "directory", children = listOf(nested)))
        val nestedSelection = "directory:jobs/nested"
        val bothExpanded = setOf("directory:jobs", nestedSelection)

        val visible = visibleScriptTreeRows(roots, bothExpanded)
        assertEquals(listOf("directory:jobs", nestedSelection, "file:jobs/nested/job.py"), visible.map { it.key })
        assertEquals(listOf(0, 1, 2), visible.map { it.depth })
        assertEquals("jobs/nested", visible.last().file.parent)
        assertEquals(listOf("directory:jobs"), visibleScriptTreeRows(roots, setOf(nestedSelection)).map { it.key })

        val refreshed = roots.map { root -> root.copy(children = listOf(nested.copy(mtime = 42.0))) }
        assertEquals(visible.map { it.key }, visibleScriptTreeRows(refreshed, bothExpanded).map { it.key })
    }

    @Test
    fun `same-named children in different directories have independent stable identities`() {
        val child = ScriptFile(title = "daily.py")
        val roots = listOf("jobs", "archive").map { directory ->
            ScriptFile(title = directory, type = "directory", children = listOf(child))
        }
        val rows = visibleScriptTreeRows(roots, setOf("directory:jobs", "directory:archive"))

        assertEquals(listOf("file:jobs/daily.py", "file:archive/daily.py"), rows.filter { it.depth == 1 }.map { it.key })
        assertEquals(listOf("jobs/daily.py", "archive/daily.py"), rows.filter { it.depth == 1 }.map { it.file.currentScriptPath() })
    }

    @Test
    fun `entries with colliding normalized paths remain visible`() {
        val roots = listOf(
            ScriptFile(title = "job.py", key = "job.py"),
            ScriptFile(title = "job.py ", key = "job.py ")
        )

        val rows = visibleScriptTreeRows(roots, emptySet())

        assertEquals(roots, rows.map { it.file })
        assertEquals(2, rows.map { it.key }.toSet().size)
    }
}
