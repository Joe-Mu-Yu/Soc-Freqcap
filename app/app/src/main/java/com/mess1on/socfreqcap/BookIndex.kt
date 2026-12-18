// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

internal class BookRow<out E>(
    val pkg: String,
    val label: String,
    val entry: E?,
    searchLabel: String = label
) {
    private val packageKey = pkg.lowercase()
    val labelKey = searchLabel.lowercase()
    fun matches(key: String) = key.isEmpty() || packageKey.contains(key) || labelKey.contains(key)
}

/** Only the last result per list is retained. Selection and page size are not filter inputs. */
private class BookFilter<E>(private val rows: List<BookRow<E>>) {
    private var query = ""
    private var key = ""
    private var group = "all"
    private var result = rows

    fun select(text: String, scene: String, accepts: (E?) -> Boolean): List<BookRow<E>> {
        if (text == query && group == scene) return result
        val nextKey = if (text == query) key else text.trim().lowercase()
        if (nextKey != key || group != scene) {
            result = if (nextKey.isEmpty() && scene == "all") rows else buildList {
                for (row in rows) if (accepts(row.entry) && row.matches(nextKey)) add(row)
            }
        }
        query = text
        key = nextKey
        group = scene
        return result
    }
}

/** Owned by one BookUi, on the UI thread. Published source lists/maps are replaced, never
 * edited in place. Compare their identities, not their contents, on the render hot path. */
internal class BookIndex<E : Any>(
    private val packageOf: (E) -> String,
    private val sourceOf: (E) -> String,
    private val modeOf: (E) -> String,
    private val previewNames: Map<String, String>? = null
) {
    private var installedRef: List<Pair<String, String>>? = null
    private var labelsRef: Map<String, String>? = null
    private var firstInstalled = emptyMap<String, String>()
    private var entriesRef: List<E>? = null
    private var scenes = emptyMap<String, E>()
    private var appsFilter: BookFilter<E>? = null
    private var whiteRef: List<String>? = null
    private var builtinRef: Map<String, String>? = null
    private var whiteFilter: BookFilter<Nothing>? = null

    private fun updateNames(installed: List<Pair<String, String>>, labels: Map<String, String>) {
        if (installedRef === installed && labelsRef === labels) return
        if (installedRef !== installed) {
            firstInstalled = buildMap(installed.size) {
                // appLabel used the first installed record, even if its name was blank.
                for ((pkg, name) in installed) if (pkg !in this) put(pkg, name)
            }
            installedRef = installed
        }
        labelsRef = labels
        appsFilter = null
        whiteFilter = null
    }

    private fun label(pkg: String): String {
        if (previewNames != null) return previewNames[pkg] ?: pkg
        return labelsRef?.get(pkg) ?: firstInstalled[pkg]?.takeIf { it.isNotBlank() }
            ?: pkg.substringAfterLast('.').ifBlank { pkg }
    }

    private fun updateScenes(entries: List<E>) {
        if (entriesRef === entries) return
        scenes = entries.associateBy(packageOf)
        entriesRef = entries
        appsFilter = null
    }

    fun entry(entries: List<E>, pkg: String): E? {
        updateScenes(entries)
        return scenes[pkg]
    }

    fun apps(
        entries: List<E>, installed: List<Pair<String, String>>, labels: Map<String, String>,
        query: String, group: String
    ): List<BookRow<E>> {
        updateNames(installed, labels)
        updateScenes(entries)
        val filter = appsFilter ?: run {
            // Keep configured but uninstalled apps. The last installed row overrides its title.
            val names = HashMap<String, String>()
            for ((pkg, name) in installed) names[pkg] = name.ifBlank { label(pkg) }
            for (pkg in scenes.keys) if (pkg !in names) names[pkg] = label(pkg)
            val rows = buildList<BookRow<E>>(names.size) {
                for ((pkg, name) in names) add(BookRow(pkg, name, scenes[pkg]))
                sortWith(compareBy({ it.entry == null }, { it.labelKey }, { it.pkg }))
            }
            BookFilter(rows).also { appsFilter = it }
        }
        return filter.select(query, group) { entry ->
            when (group) {
                "all" -> true
                "none" -> entry == null
                "game", "mode" -> entry != null && sourceOf(entry) == group
                else -> entry != null && modeOf(entry) == group
            }
        }
    }

    fun white(
        packages: List<String>, installed: List<Pair<String, String>>, labels: Map<String, String>,
        builtin: Map<String, String>, query: String
    ): List<BookRow<Nothing>> {
        updateNames(installed, labels)
        if (whiteRef !== packages || builtinRef !== builtin) whiteFilter = null
        val filter = whiteFilter ?: run {
            val rows = buildList<BookRow<Nothing>>(packages.size) {
                for (pkg in packages) {
                    // Built-in names affect the title only, not the original search semantics.
                    val search = label(pkg)
                    val title = labels[pkg] ?: builtin[pkg].orEmpty().ifBlank { search }
                    add(BookRow(pkg, title, null, search))
                }
            }
            whiteRef = packages
            builtinRef = builtin
            BookFilter<Nothing>(rows).also { whiteFilter = it }
        }
        return filter.select(query, "all") { true }
    }
}

/** Constant-time window over an immutable result; no prefix or remaining-list copies. */
internal fun <T> List<T>.bookPage(limit: Int, offset: Int = 0): List<T> {
    val start = offset.coerceIn(0, size)
    val end = start + limit.coerceIn(0, size - start)
    return if (start == 0 && end == size) this else subList(start, end)
}
