// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

/** Main-thread ownership. Old responses cannot finish a newer request for the same key. */
internal data class IconKey(val pkg: String, val pixels: Int)
internal class IconRequests<T : Any> {
    private val waiting = mutableMapOf<IconKey, MutableList<(T?) -> Unit>>()
    var generation = 0L
        private set

    /** True only for the caller responsible for loading this bitmap. */
    fun join(key: IconKey, done: (T?) -> Unit): Boolean {
        val existing = waiting[key]
        if (existing != null) { existing.add(done); return false }
        waiting[key] = mutableListOf(done)
        return true
    }
    fun complete(key: IconKey, stamp: Long, result: T?): Boolean {
        if (stamp != generation) return false
        val clients = waiting.remove(key) ?: return false
        clients.forEach { if (generation == stamp) it(result) }
        return true
    }
    fun reset() { generation++; waiting.clear() }
}

/** Launcher aliases may repeat a package. These records never enter the writable module list. */
internal fun localBookRows(entries: List<Pair<String, String>>): List<Pair<String, String>> =
    entries.asSequence().filter { it.first.isNotBlank() }.distinctBy { it.first }
        .map { (pkg, title) -> pkg to title.trim().ifBlank { pkg } }
        .sortedWith(compareBy({ it.second.lowercase() }, { it.first })).toList()

internal fun iconFallback(title: String, pkg: String): String {
    val name = title.trim().ifEmpty { pkg.trim() }
    return if (name.isEmpty()) "?" else String(Character.toChars(name.codePointAt(0))).uppercase()
}
