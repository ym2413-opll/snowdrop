package snowdrop.shared.id

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KoreanGlobalIdGeneratorTest {

    private fun hasNieunOrEunEnding(token: String): Boolean {
        if (token.endsWith("은")) return true
        val last = token.lastOrNull() ?: return false
        val code = last.code
        if (code !in 0xAC00..0xD7A3) return false
        val jong = (code - 0xAC00) % 28
        return jong == 4 // ㄴ 받침
    }

    @Test
    fun `generated tokens follow Korean grammar and avoid duplicate stems`() {
        val adj1Set = KoreanGlobalIdGenerator.firstAdjectives.map { it.form }.toSet()
        val adj2Set = KoreanGlobalIdGenerator.secondAdjectives.map { it.form }.toSet()
        val adj3Set = KoreanGlobalIdGenerator.thirdAdjectives.map { it.form }.toSet()
        val nounSet = KoreanGlobalIdGenerator.nouns.toSet()

        assertTrue(adj1Set.all { it.endsWith("고") })
        assertTrue(adj2Set.all { it.endsWith("며") })
        assertTrue(adj3Set.all { hasNieunOrEunEnding(it) })

        val random = Random(20261225)
        repeat(500) {
            val id = KoreanGlobalIdGenerator.generateBase(random)
            assertFalse(id.contains(" "), "Identifier should not contain spaces: $id")

            val a1 = KoreanGlobalIdGenerator.firstAdjectives.firstOrNull { id.startsWith(it.form) }
            assertTrue(a1 != null, "Missing valid -고 first adjective in $id")
            val rest1 = id.removePrefix(a1.form)

            val a2 = KoreanGlobalIdGenerator.secondAdjectives.firstOrNull { rest1.startsWith(it.form) }
            assertTrue(a2 != null, "Missing valid -며 second adjective in $id")
            val rest2 = rest1.removePrefix(a2.form)

            val a3 = KoreanGlobalIdGenerator.thirdAdjectives.firstOrNull { rest2.startsWith(it.form) }
            assertTrue(a3 != null, "Missing valid -은/-ㄴ third adjective in $id")
            val noun = rest2.removePrefix(a3.form)

            assertTrue(noun in nounSet, "Missing valid noun in $id (got '$noun')")
            assertEquals(3, setOf(a1.stemKey, a2.stemKey, a3.stemKey).size, "Duplicate stem in $id")
        }
    }

    @Test
    fun `collision appends numeric suffix`() {
        val taken = mutableSetOf<String>()
        val first = KoreanGlobalIdGenerator.generate({ it in taken }, Random(42))
        taken.add(first)

        val second = KoreanGlobalIdGenerator.generate({ it in taken }, Random(42))
        taken.add(second)

        val third = KoreanGlobalIdGenerator.generate({ it in taken }, Random(42))

        assertEquals("${first}2", second)
        assertEquals("${first}3", third)
    }
}
