package com.autopanel.feature.dependency

import com.autopanel.core.model.DependencyInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class PythonDependencySourceTest {
    @Test
    fun `source type determines the delete warning`() {
        val cases = listOf(
            "requests>=2" to PythonDependencySource.PACKAGE,
            "git+https://example.com/project.git" to PythonDependencySource.PROJECT_OR_URL,
            "repo with spaces/pyproject.toml" to PythonDependencySource.PROJECT_OR_URL,
            "my repo/requirements-dev.txt" to PythonDependencySource.REQUIREMENTS,
            "requirements.in" to PythonDependencySource.REQUIREMENTS
        )
        cases.forEach { (name, expected) ->
            assertEquals(expected, DependencyInfo(name = name, type = 1).pythonSource())
        }
        assertEquals(PythonDependencySource.PACKAGE, DependencyInfo(name = "https://example.com/a.git", type = 0).pythonSource())
    }
}
