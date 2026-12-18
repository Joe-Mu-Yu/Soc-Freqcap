// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import org.junit.Assert.*
import org.junit.Test

class IconRequestsTest {
    @Test fun concurrentRequestsCoalesceByPackageAndSize() {
        val q = IconRequests<String>()
        val a = IconKey("com.example.one", 80)
        val b = IconKey("com.example.one", 120)
        val c = IconKey("com.example.two", 80)
        val seen = mutableListOf<String?>()
        assertTrue(q.join(a) { seen.add(it) })
        assertFalse(q.join(a) { seen.add(it) })
        assertTrue(q.join(b) { seen.add(it) })
        assertTrue(q.join(c) { seen.add(it) })
        assertTrue(q.complete(a, q.generation, "one"))
        assertEquals(listOf("one", "one"), seen)
        assertTrue(q.complete(b, q.generation, "large"))
        assertTrue(q.complete(c, q.generation, null))
        assertEquals(listOf("one", "one", "large", null), seen)
    }

    @Test fun resettingDoesNotLetOldResultCompleteNewRequest() {
        val q = IconRequests<String>(); val k = IconKey("com.example", 96)
        val seen = mutableListOf<String?>()
        assertTrue(q.join(k) { seen.add(it) }); val old = q.generation
        q.reset(); assertTrue(q.join(k) { seen.add(it) })
        assertFalse(q.complete(k, old, "wrong")); assertTrue(seen.isEmpty())
        assertTrue(q.complete(k, q.generation, "new")); assertEquals(listOf("new"), seen)
    }

    @Test fun packageRowsAreUniqueAndKeepNonemptyLabel() {
        val input = listOf("z.example" to "  Zeta  ", "a.example" to "Alpha", "a.example" to "Second", "b.example" to "", "" to "Invalid")
        assertEquals(listOf("a.example" to "Alpha", "b.example" to "b.example", "z.example" to "Zeta"), localBookRows(input))
    }

    @Test fun fallbackMarksHandleChineseEmojiAndBlankNames() {
        assertEquals("微", iconFallback("微信", "com.example"))
        assertEquals("A", iconFallback("apple", "com.example"))
        assertEquals("🎵", iconFallback("🎵音乐", "com.example"))
        assertEquals("C", iconFallback("", "com.example"))
        assertEquals("?", iconFallback("  ", ""))
    }
}
