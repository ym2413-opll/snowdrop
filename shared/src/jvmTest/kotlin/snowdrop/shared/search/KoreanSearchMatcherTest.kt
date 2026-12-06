package snowdrop.shared.search

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KoreanSearchMatcherTest {

    @Test
    fun `blank or empty queries match everything`() {
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", ""))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "   "))
    }

    @Test
    fun `matches exact substrings and case-insensitive latin characters`() {
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "홍길"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "24기"))
        assertTrue(KoreanSearchMatcher.matches("24기 Alice", "alice"))
        assertTrue(KoreanSearchMatcher.matches("24기 Alice", "ALICE"))
    }

    @Test
    fun `matches pure chosung queries including double consonants`() {
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "ㅎㄱㄷ"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "ㅎㄱ"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "ㄱㄷ"))
        assertTrue(KoreanSearchMatcher.matches("25기 까치", "ㄲㅊ"))
        assertTrue(KoreanSearchMatcher.matches("25기 쌀집", "ㅆㅈ"))
        assertTrue(KoreanSearchMatcher.matches("25기 짱구", "ㅉㄱ"))
        assertFalse(KoreanSearchMatcher.matches("25기 강아지", "ㄲㅇㅈ"))
    }

    @Test
    fun `matches mixed syllable and chosung queries`() {
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "홍ㄱ"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "24기 ㅎㄱ"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "24ㄱ ㅎ길"))
        assertFalse(KoreanSearchMatcher.matches("24기 홍길동", "홍ㄴ"))
    }

    @Test
    fun `matches ignoring spaces in target and supports multi-token queries`() {
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "24기ㅎㄱㄷ"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "24 ㅎㄱㄷ"))
        assertTrue(KoreanSearchMatcher.matches("24기 홍길동", "홍길 24"))
        assertFalse(KoreanSearchMatcher.matches("24기 홍길동", "25 ㅎㄱㄷ"))
    }
}
