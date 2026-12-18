// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import org.junit.Assert.*
import org.junit.Test

class BookIndexTest {
    private data class Scene(val pkg: String, val mode: String, val source: String)
    private fun index(preview: Map<String, String>? = null) =
        BookIndex(Scene::pkg, Scene::source, Scene::mode, preview)

    // Deliberately use the former linear lookup and filter-before-sort as an oracle.
    private fun reference(
        entries: List<Scene>, installed: List<Pair<String, String>>, labels: Map<String, String>,
        query: String, group: String
    ): List<Triple<String, String, Scene?>> {
        fun label(pkg: String) = labels[pkg] ?: installed.firstOrNull { it.first == pkg }
            ?.second?.takeIf { it.isNotBlank() } ?: pkg.substringAfterLast('.').ifBlank { pkg }
        val byPkg = entries.associateBy { it.pkg }
        val names = linkedMapOf<String, String>()
        entries.forEach { names[it.pkg] = label(it.pkg) }
        installed.forEach { names[it.first] = it.second.ifBlank { label(it.first) } }
        val q = query.trim().lowercase()
        return names.entries.filter { (pkg, name) ->
            q.isEmpty() || pkg.lowercase().contains(q) || name.lowercase().contains(q)
        }.filter { (pkg, _) ->
            val scene = byPkg[pkg]
            when (group) {
                "all" -> true
                "none" -> scene == null
                "game" -> scene?.source == "game"
                "mode" -> scene?.source == "mode"
                else -> scene?.mode == group
            }
        }.sortedWith(compareBy({ if (it.key in byPkg) 0 else 1 }, { it.value.lowercase() }, { it.key }))
            .map { Triple(it.key, it.value, byPkg[it.key]) }
    }

    @Test fun configuredFirstAndEveryGroupMatchThePreviousPipeline() {
        val entries = listOf(
            Scene("x.GAME", "full", "game"), Scene("x.manual", "full", "mode"),
            Scene("x.removed", "keep", "mode"), Scene("x.a", "social", "category"),
            Scene("x.b", "video", "category"), Scene("x.book", "reading", "category"),
            Scene("x.news", "news", "category"), Scene("x.audio", "audio", "category")
        )
        val installed = listOf(
            "x.none" to "AAA", "x.b" to "ab", "x.a" to "AB", "x.GAME" to "游戏",
            "x.manual" to "  ", "x.news" to "新闻台", "x.audio" to "音乐🎵",
            "x.dup" to "First", "x.dup" to "Last", "x.dup" to "", "x." to " ",
            "x.blank" to "", "x.blank" to "非空", "x.blank" to " ", "x.intl" to "İstanbul"
        )
        val labels = mapOf("x.GAME" to "旧名", "x.manual" to "手动", "x.removed" to "已卸载")
        val index = index()
        for (group in listOf("all", "none", "game", "mode", "full", "social", "video", "reading", "audio", "news", "unknown")) {
            for (query in listOf("", "   ", "  x.gAMe ", "AB", "手动", "卸载", "旧名", "新闻", "乐🎵", "i\u0307s", "no-match")) {
                val actual = index.apps(entries, installed, labels, query, group)
                assertEquals("$group/$query", reference(entries, installed, labels, query, group),
                    actual.map { Triple(it.pkg, it.label, it.entry) })
            }
        }
    }

    @Test fun sameSizeReplacementsInvalidateOnlyDependentRows() {
        val index = index()
        val audio = listOf(Scene("x.player", "audio", "category"))
        val game = listOf(Scene("x.player", "full", "game"))
        val installed = listOf("x.player" to "音乐")
        val renamed = listOf("x.player" to "播放器")
        val labels = mapOf("x.player" to "缓存名")
        assertEquals("音乐", index.apps(audio, installed, labels, "", "audio").single().label)
        assertSame(game.single(), index.entry(game, "x.player"))
        assertTrue(index.apps(game, installed, labels, "", "audio").isEmpty())
        assertEquals("播放器", index.apps(game, renamed, labels, "", "game").single().label)
        assertEquals("缓存名", index.apps(game, emptyList(), labels, "", "game").single().label)
        val updated = mapOf("x.player" to "已更新")
        assertEquals("已更新", index.apps(game, emptyList(), updated, "", "game").single().label)
        assertTrue(index.apps(emptyList(), renamed, updated, "", "game").isEmpty())
        assertNull(index.entry(emptyList(), "x.player"))
        assertEquals("播放器", index.apps(emptyList(), renamed, updated, "", "none").single().label)
    }

    private class CountingList<T>(private val items: List<T>) : AbstractList<T>() {
        var reads = 0
        override val size get() = items.size
        override fun get(index: Int): T {
            reads++
            return items[index]
        }
    }

    @Test fun selectionAndPageChangesDoNotRevisitSourcesOrRunPredicates() {
        val entries = CountingList(List(240) { Scene("x.$it", "full", "game") })
        val installed = CountingList(List(240) { "x.$it" to "游戏$it" })
        val white = CountingList(List(100) { "x.$it" })
        var checks = 0
        val index = BookIndex<Scene>(Scene::pkg, { checks++; it.source }, Scene::mode)
        val labels = emptyMap<String, String>()
        val apps = index.apps(entries, installed, labels, " 游戏 ", "game")
        val exempt = index.white(white, installed, labels, labels, "X.")
        assertEquals(240, apps.size)
        assertEquals(100, exempt.size)
        assertTrue(installed.reads <= 2 * installed.size)
        val before = listOf(entries.reads, installed.reads, white.reads, checks)
        for (limit in 30..270 step 30) {
            assertSame(apps, index.apps(entries, installed, labels, "游戏", "game"))
            assertSame(exempt, index.white(white, installed, labels, labels, "x."))
            assertEquals(apps.take(limit), apps.bookPage(limit))
            assertEquals(exempt.take(limit), exempt.bookPage(limit))
            assertEquals("full", index.entry(entries, "x.12")?.mode)
        }
        assertEquals(before, listOf(entries.reads, installed.reads, white.reads, checks))
        val none = index.apps(entries, installed, labels, "游戏", "none")
        assertTrue(none.isEmpty())
        assertSame(exempt, index.white(white, installed, labels, labels, "x."))
    }

    @Test fun whitePreservesOrderAndSeparatesDisplayFromSearchAcrossReplacements() {
        val index = index()
        val white = listOf("x.z", "x.a", "x.b")
        val installed = listOf("x.z" to "原名", "x.z" to "后名")
        val labels = mapOf("x.a" to "本地")
        val builtin = mapOf("x.z" to "内置", "x.a" to "忽略", "x.b" to " ")
        val rows = index.white(white, installed, labels, builtin, "")
        assertEquals(white, rows.map { it.pkg })
        assertEquals(listOf("内置", "本地", "b"), rows.map { it.label })
        assertTrue(index.white(white, installed, labels, builtin, "内置").isEmpty())
        assertSame(rows.first(), index.white(white, installed, labels, builtin, " 原名 ").single())
        val titles = builtin + ("x.z" to "更新")
        assertEquals("更新", index.white(white, installed, labels, titles, " 原名 ").single().label)
        val replaced = listOf("x.z" to "新名", "x.z" to "后名")
        assertTrue(index.white(white, replaced, labels, titles, " 原名 ").isEmpty())
        assertEquals(white.reversed(), index.white(white.reversed(), replaced, labels, titles, "").map { it.pkg })
        assertEquals("新标签", index.white(white, replaced, mapOf("x.a" to "新标签"), titles, "")[1].label)
        assertTrue(index.white(emptyList(), replaced, labels, titles, "").isEmpty())
    }

    @Test fun sessionsNeverShareRowsAndPreviewFallsBackToFullPackage() {
        val preview = index(mapOf("x.news" to "新闻"))
        val real = index()
        val entries = listOf(Scene("x.news", "news", "category"), Scene("x.audio", "audio", "category"))
        val labels = emptyMap<String, String>()
        val sample = preview.apps(entries, emptyList(), labels, "", "all")
        assertEquals(listOf("x.audio", "新闻"), sample.map { it.label })
        val active = real.apps(entries, emptyList(), labels, "", "all")
        assertEquals(listOf("audio", "news"), active.map { it.label })
        assertNotSame(sample.first(), active.first())
        assertTrue(real.apps(emptyList(), emptyList(), labels, "", "news").isEmpty())
        assertSame(sample, preview.apps(entries, emptyList(), labels, "", "all"))
    }

    @Test fun pageWindowsDoNotSkipOrDuplicateRowsAtBoundaries() {
        for (count in listOf(0, 1, 29, 30, 31, 39, 40, 41, 80, 81)) {
            val list = List(count) { it }
            assertEquals(list, (0..count step 40).flatMap { list.bookPage(40, it) })
            assertTrue(list.bookPage(-1).isEmpty())
            assertTrue(list.bookPage(40, Int.MAX_VALUE).isEmpty())
            assertEquals(list.drop(1), list.bookPage(Int.MAX_VALUE, 1))
            assertSame(list, list.bookPage(Int.MAX_VALUE, -1))
        }
    }
}
