package snowdrop.shared.id

import kotlin.random.Random

/**
 * Generates Korean global identifiers in the form:
 * (형용사1-고)(형용사2-며)(형용사3-은/-ㄴ)(명사), appending a numeric suffix on collision.
 */
object KoreanGlobalIdGenerator {

    data class AdjectiveToken(val stemKey: String, val form: String)

    val firstAdjectives: List<AdjectiveToken> = listOf(
        AdjectiveToken("따뜻", "따뜻하고"),
        AdjectiveToken("포근", "포근하고"),
        AdjectiveToken("맑", "맑고"),
        AdjectiveToken("곱", "곱고"),
        AdjectiveToken("하얗", "하얗고"),
        AdjectiveToken("부드럽", "부드럽고"),
        AdjectiveToken("은은", "은은하고"),
        AdjectiveToken("다정", "다정하고"),
        AdjectiveToken("고요", "고요하고"),
        AdjectiveToken("아늑", "아늑하고"),
        AdjectiveToken("푸르", "푸르고"),
        AdjectiveToken("달콤", "달콤하고"),
        AdjectiveToken("소중", "소중하고"),
        AdjectiveToken("향기롭", "향기롭고"),
        AdjectiveToken("정겹", "정겹고"),
        AdjectiveToken("산뜻", "산뜻하고"),
        AdjectiveToken("너그럽", "너그럽고"),
        AdjectiveToken("찬란", "찬란하고"),
        AdjectiveToken("밝", "밝고"),
        AdjectiveToken("깊", "깊고"),
        AdjectiveToken("높", "높고"),
        AdjectiveToken("넓", "넓고"),
        AdjectiveToken("작", "작고"),
        AdjectiveToken("크", "크고"),
        AdjectiveToken("길", "길고"),
        AdjectiveToken("가깝", "가깝고"),
        AdjectiveToken("새롭", "새롭고"),
        AdjectiveToken("즐겁", "즐겁고"),
        AdjectiveToken("기쁘", "기쁘고"),
        AdjectiveToken("행복", "행복하고"),
        AdjectiveToken("눈부시", "눈부시고"),
        AdjectiveToken("영롱", "영롱하고"),
        AdjectiveToken("보드랍", "보드랍고"),
        AdjectiveToken("사뿐", "사뿐하고"),
        AdjectiveToken("잔잔", "잔잔하고"),
        AdjectiveToken("싱그럽", "싱그럽고"),
        AdjectiveToken("시원", "시원하고"),
        AdjectiveToken("풋풋", "풋풋하고"),
        AdjectiveToken("수줍", "수줍고"),
        AdjectiveToken("어여쁘", "어여쁘고"),
    )

    val secondAdjectives: List<AdjectiveToken> = listOf(
        AdjectiveToken("따뜻", "따뜻하며"),
        AdjectiveToken("포근", "포근하며"),
        AdjectiveToken("은은", "은은하며"),
        AdjectiveToken("다정", "다정하며"),
        AdjectiveToken("고요", "고요하며"),
        AdjectiveToken("아늑", "아늑하며"),
        AdjectiveToken("푸르", "푸르며"),
        AdjectiveToken("달콤", "달콤하며"),
        AdjectiveToken("소중", "소중하며"),
        AdjectiveToken("산뜻", "산뜻하며"),
        AdjectiveToken("찬란", "찬란하며"),
        AdjectiveToken("크", "크며"),
        AdjectiveToken("길", "길며"),
        AdjectiveToken("기쁘", "기쁘며"),
        AdjectiveToken("행복", "행복하며"),
        AdjectiveToken("눈부시", "눈부시며"),
        AdjectiveToken("영롱", "영롱하며"),
        AdjectiveToken("사뿐", "사뿐하며"),
        AdjectiveToken("잔잔", "잔잔하며"),
        AdjectiveToken("시원", "시원하며"),
        AdjectiveToken("풋풋", "풋풋하며"),
        AdjectiveToken("어여쁘", "어여쁘며"),
        AdjectiveToken("화사", "화사하며"),
        AdjectiveToken("단정", "단정하며"),
        AdjectiveToken("상냥", "상냥하며"),
        AdjectiveToken("명랑", "명랑하며"),
        AdjectiveToken("차분", "차분하며"),
        AdjectiveToken("온화", "온화하며"),
        AdjectiveToken("순수", "순수하며"),
        AdjectiveToken("청아", "청아하며"),
        AdjectiveToken("소담", "소담하며"),
        AdjectiveToken("단아", "단아하며"),
    )

    val thirdAdjectives: List<AdjectiveToken> = listOf(
        AdjectiveToken("따뜻", "따뜻한"),
        AdjectiveToken("포근", "포근한"),
        AdjectiveToken("맑", "맑은"),
        AdjectiveToken("곱", "고운"),
        AdjectiveToken("하얗", "하얀"),
        AdjectiveToken("부드럽", "부드러운"),
        AdjectiveToken("은은", "은은한"),
        AdjectiveToken("다정", "다정한"),
        AdjectiveToken("고요", "고요한"),
        AdjectiveToken("아늑", "아늑한"),
        AdjectiveToken("푸르", "푸른"),
        AdjectiveToken("달콤", "달콤한"),
        AdjectiveToken("소중", "소중한"),
        AdjectiveToken("향기롭", "향기로운"),
        AdjectiveToken("정겹", "정겨운"),
        AdjectiveToken("산뜻", "산뜻한"),
        AdjectiveToken("너그럽", "너그러운"),
        AdjectiveToken("찬란", "찬란한"),
        AdjectiveToken("밝", "밝은"),
        AdjectiveToken("깊", "깊은"),
        AdjectiveToken("높", "높은"),
        AdjectiveToken("넓", "넓은"),
        AdjectiveToken("작", "작은"),
        AdjectiveToken("크", "큰"),
        AdjectiveToken("길", "긴"),
        AdjectiveToken("가깝", "가까운"),
        AdjectiveToken("새롭", "새로운"),
        AdjectiveToken("즐겁", "즐거운"),
        AdjectiveToken("기쁘", "기쁜"),
        AdjectiveToken("행복", "행복한"),
        AdjectiveToken("눈부시", "눈부신"),
        AdjectiveToken("영롱", "영롱한"),
        AdjectiveToken("보드랍", "보드라운"),
        AdjectiveToken("사뿐", "사뿐한"),
        AdjectiveToken("잔잔", "잔잔한"),
        AdjectiveToken("싱그럽", "싱그러운"),
        AdjectiveToken("시원", "시원한"),
        AdjectiveToken("풋풋", "풋풋한"),
        AdjectiveToken("수줍", "수줍은"),
        AdjectiveToken("어여쁘", "어여쁜"),
    )

    val nouns: List<String> = listOf(
        "눈송이", "별빛", "달빛", "소나무", "겨울밤", "손편지", "촛불", "목도리",
        "장갑", "눈사람", "고드름", "서리꽃", "은하수", "새벽별", "산들바람", "솜눈",
        "함박눈", "싸라기눈", "첫눈", "꽃눈", "난로", "벽난로", "종소리", "노랫소리",
        "웃음소리", "발자국", "창가", "지붕", "굴뚝", "오솔길", "솔방울", "겨울나무",
        "하늘", "구름", "보름달", "초승달", "등불", "선물", "마음", "이야기",
    )

    fun generateBase(random: Random = Random.Default): String {
        val adj1 = firstAdjectives[random.nextInt(firstAdjectives.size)]
        val adj2Candidates = secondAdjectives.filter { it.stemKey != adj1.stemKey }
        val adj2 = adj2Candidates[random.nextInt(adj2Candidates.size)]
        val adj3Candidates = thirdAdjectives.filter {
            it.stemKey != adj1.stemKey && it.stemKey != adj2.stemKey
        }
        val adj3 = adj3Candidates[random.nextInt(adj3Candidates.size)]
        val noun = nouns[random.nextInt(nouns.size)]
        return "${adj1.form}${adj2.form}${adj3.form}$noun"
    }

    /**
     * Generates a unique Korean global identifier, appending 2, 3, ... if the base collides.
     */
    fun generate(exists: (String) -> Boolean, random: Random = Random.Default): String {
        val base = generateBase(random)
        if (!exists(base)) return base
        var suffix = 2
        while (true) {
            val candidate = "$base$suffix"
            if (!exists(candidate)) return candidate
            suffix++
        }
    }
}
