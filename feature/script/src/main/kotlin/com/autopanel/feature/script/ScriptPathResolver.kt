package com.autopanel.feature.script

import com.autopanel.core.model.ScriptFile

internal fun ScriptFile.currentScriptPath(inheritedParent: String = ""): String {
    val rawPath = key?.takeIf(String::isNotBlank)
        ?: listOf(parent?.takeIf(String::isNotBlank) ?: inheritedParent, title.orEmpty())
            .filter(String::isNotBlank)
            .joinToString("/")
    return normalizeScriptManagerPath(rawPath)
}

internal fun ScriptFile.scriptActionKey(path: String = currentScriptPath()): String =
    "${if (isDirectory) "directory" else "file"}:$path"

internal fun findScriptByPath(files: List<ScriptFile>, requestedPath: String): ScriptFile? {
    return findScriptEntryByPath(files, requestedPath)?.takeUnless { it.isDirectory }
}

internal fun findScriptEntryByPath(files: List<ScriptFile>, requestedPath: String): ScriptFile? {
    val target = normalizeScriptManagerPath(requestedPath)
    if (target.isBlank()) return null

    fun find(nodes: List<ScriptFile>, inheritedParent: String): ScriptFile? {
        nodes.forEach { node ->
            val actualPath = node.currentScriptPath(inheritedParent)
            if (actualPath == target) {
                return node.copy(
                    key = node.key ?: actualPath,
                    parent = actualPath.substringBeforeLast('/', missingDelimiterValue = "")
                )
            }
            if (node.isDirectory) {
                find(node.children.orEmpty(), actualPath)?.let { return it }
            }
        }
        return null
    }

    return find(files, "")
}

internal fun normalizeScriptManagerPath(rawPath: String): String = rawPath
    .trim()
    .replace('\\', '/')
    .replace(repeatedPathSeparators, "/")
    .removePrefix("./")
    .trimStart('/')

private val repeatedPathSeparators = Regex("/+")
