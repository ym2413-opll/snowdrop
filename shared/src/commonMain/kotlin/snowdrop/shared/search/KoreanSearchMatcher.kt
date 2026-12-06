package snowdrop.shared.search

/**
 * Matches search queries against Korean display names with chosung (initial consonant) support.
 */
object KoreanSearchMatcher {
    private val CHOSEONG = charArrayOf(
        'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ',
        'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ',
        'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ',
        'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ',
    )

    private val CHOSEONG_SET = CHOSEONG.toHashSet()

    fun matches(target: String, query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val tokens = trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        return tokens.all { token -> matchesToken(target, token) }
    }

    private fun matchesToken(target: String, token: String): Boolean {
        if (matchesSliding(target, token)) return true
        if (target.any { it.isWhitespace() }) {
            val compactTarget = target.filterNot { it.isWhitespace() }
            if (matchesSliding(compactTarget, token)) return true
        }
        return false
    }

    private fun matchesSliding(target: String, token: String): Boolean {
        if (token.length > target.length) return false
        for (start in 0..(target.length - token.length)) {
            var allMatched = true
            for (i in token.indices) {
                if (!charMatches(target[start + i], token[i])) {
                    allMatched = false
                    break
                }
            }
            if (allMatched) return true
        }
        return false
    }

    private fun charMatches(targetChar: Char, queryChar: Char): Boolean {
        if (queryChar in CHOSEONG_SET) {
            if (targetChar == queryChar) return true
            if (targetChar in '\uAC00'..'\uD7A3') {
                val choIdx = (targetChar.code - 0xAC00) / 588
                return CHOSEONG[choIdx] == queryChar
            }
            return false
        }
        return targetChar.equals(queryChar, ignoreCase = true)
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}
