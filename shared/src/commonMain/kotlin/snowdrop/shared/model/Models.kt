package snowdrop.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class PaperDesign(
    val koreanName: String,
    val backgroundHex: Long,
    val borderHex: Long,
    val textHex: Long,
    val accentHex: Long,
) {
    SNOWY_NIGHT(
        koreanName = "눈 내리는 밤",
        backgroundHex = 0xFF152238,
        borderHex = 0xFF6B8BB8,
        textHex = 0xFFF3F7FF,
        accentHex = 0xFF9AC5F4,
    ),
    WARM_CREAM(
        koreanName = "따뜻한 미색 종이",
        backgroundHex = 0xFFFFF8EC,
        borderHex = 0xFFD9BE93,
        textHex = 0xFF3E2D20,
        accentHex = 0xFFB8743B,
    ),
    PINE_GREEN(
        koreanName = "푸른 솔잎",
        backgroundHex = 0xFF17352A,
        borderHex = 0xFF5D967B,
        textHex = 0xFFF0F8F2,
        accentHex = 0xFF9BE0BA,
    ),
    BERRY_RED(
        koreanName = "붉은 열매",
        backgroundHex = 0xFF4A1922,
        borderHex = 0xFFC26A78,
        textHex = 0xFFFFF3F5,
        accentHex = 0xFFF7A8B4,
    ),
    FROST_BLUE(
        koreanName = "서리꽃 하늘",
        backgroundHex = 0xFFEAF4FF,
        borderHex = 0xFF8AB4DF,
        textHex = 0xFF1B334E,
        accentHex = 0xFF3A72AB,
    ),
    STARLIGHT_GOLD(
        koreanName = "별빛 노을",
        backgroundHex = 0xFF2B2316,
        borderHex = 0xFFD4AC58,
        textHex = 0xFFFFF6DE,
        accentHex = 0xFFF4D078,
    ),
}

@Serializable
enum class HandwritingFont(
    val koreanName: String,
    val fileName: String,
    val cssFamily: String,
    val jpFileName: String,
    val jpCssFamily: String,
) {
    YE_BBEUN_MIN_GYEONG(
        koreanName = "나눔손글씨 예쁜 민경체",
        fileName = "NanumYeBbeunMinGyeongCe.ttf",
        cssFamily = "NanumYeBbeunMinGyeongCe",
        jpFileName = "Yomogi-Regular.ttf",
        jpCssFamily = "Yomogi",
    ),
    GOM_SIN(
        koreanName = "나눔손글씨 곰신체",
        fileName = "NanumGomSinCe.ttf",
        cssFamily = "NanumGomSinCe",
        jpFileName = "HachiMaruPop-Regular.ttf",
        jpCssFamily = "HachiMaruPop",
    ),
    DA_HAENG(
        koreanName = "나눔손글씨 다행체",
        fileName = "NanumDaHaengCe.ttf",
        cssFamily = "NanumDaHaengCe",
        jpFileName = "KleeOne-SemiBold.ttf",
        jpCssFamily = "KleeOne",
    ),
    DDAR_E_GE_EOM_MA_GA(
        koreanName = "나눔손글씨 딸에게 엄마가",
        fileName = "NanumDdarEGeEomMaGa.ttf",
        cssFamily = "NanumDdarEGeEomMaGa",
        jpFileName = "ZenKurenaido-Regular.ttf",
        jpCssFamily = "ZenKurenaido",
    ),
    BU_JANG_NIM_NUN_CI(
        koreanName = "나눔손글씨 부장님 눈치체",
        fileName = "NanumBuJangNimNunCiCe.ttf",
        cssFamily = "NanumBuJangNimNunCiCe",
        jpFileName = "YujiSyuku-Regular.ttf",
        jpCssFamily = "YujiSyuku",
    ),
    GO_DIG_A_NI_GO(
        koreanName = "나눔손글씨 고딕 아니고 고딩",
        fileName = "NanumGoDigANiGoGoDing.ttf",
        cssFamily = "NanumGoDigANiGoGoDing",
        jpFileName = "YuseiMagic-Regular.ttf",
        jpCssFamily = "YuseiMagic",
    ),
    BA_REUN_JEONG_SIN(
        koreanName = "나눔손글씨 바른정신",
        fileName = "NanumBaReunJeongSin.ttf",
        cssFamily = "NanumBaReunJeongSin",
        jpFileName = "KiwiMaru-Medium.ttf",
        jpCssFamily = "KiwiMaru",
    );

    fun cssFontStack(): String = "'$cssFamily', '$jpCssFamily', 'PretendardJP', sans-serif"
}

@Serializable
data class ServerStatusDto(
    val settingsId: String,
    val serverEpochMillis: Long,
    val unlockEpochMillis: Long,
    val replyUnlockEpochMillis: Long = 0L,
    val offsetMinutes: Int,
    val isUnlocked: Boolean,
    val isReplyUnlocked: Boolean = false,
    val isWritingLocked: Boolean,
    val defaultBgmVideoId: String = "IPCu6Yxk1NM",
)

@Serializable
data class UserInfoDto(
    val id: String,
    val loginId: String,
    val displayName: String,
    val isAdmin: Boolean,
    val mustChangePassword: Boolean,
    val bgmVideoId: String,
    val earlyUnlockNotes: Boolean = false,
    val earlyUnlockReplies: Boolean = false,
    val notifyOnReply: Boolean = false,
)

@Serializable
data class ReplyNotificationDto(
    val id: String,
    val noteId: String,
    val replyId: String,
    val senderDisplayName: String,
    val createdAtMillis: Long,
)

@Serializable
data class LoginRequest(
    val loginId: String,
    val password: String,
)

@Serializable
data class LoginResponse(
    val sessionId: String,
    val user: UserInfoDto,
    val status: ServerStatusDto,
)

@Serializable
data class ChangePasswordRequest(
    val currentPassword: String,
    val newPassword: String,
)

@Serializable
data class RecipientDto(
    val id: String,
    val userId: String,
    val name: String,
    val noteCount: Int,
    val myNoteCount: Int,
    val createdAtMillis: Long,
)

@Serializable
data class ReplyDto(
    val id: String,
    val noteId: String,
    val authorDisplayName: String,
    val isMine: Boolean,
    val content: String,
    val paperDesign: PaperDesign,
    val font: HandwritingFont,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

@Serializable
data class NoteDto(
    val id: String,
    val recipientId: String,
    val recipientName: String,
    val content: String,
    val isAnonymous: Boolean,
    val authorDisplayName: String?,
    val isMine: Boolean,
    val paperDesign: PaperDesign,
    val font: HandwritingFont,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val reply: ReplyDto? = null,
)

@Serializable
data class CreateOrUpdateNoteRequest(
    val content: String,
    val isAnonymous: Boolean,
    val paperDesign: PaperDesign,
    val font: HandwritingFont,
)

@Serializable
data class UpsertReplyRequest(
    val content: String,
    val paperDesign: PaperDesign,
    val font: HandwritingFont,
)

@Serializable
data class AdminNoteDto(
    val id: String,
    val recipientId: String,
    val recipientName: String,
    val authorLoginId: String?,
    val authorDisplayName: String?,
    val isAnonymous: Boolean,
    val contentPreview: String,
    val paperDesign: PaperDesign,
    val font: HandwritingFont,
    val updatedAtMillis: Long,
    val isReply: Boolean = false,
    val parentNoteId: String? = null,
    val moderationStatus: String = "PENDING",
    val moderationReason: String? = null,
)

@Serializable
data class ModerationRunResultDto(
    val checkedCount: Int,
    val flaggedCount: Int,
    val geminiConfigured: Boolean,
)

@Serializable
data class AdminModerationSettingsDto(
    val hasApiKey: Boolean,
    val hasDbApiKey: Boolean,
    val maskedApiKey: String?,
    val usingEnvFallback: Boolean,
    val model: String,
)

@Serializable
data class UpdateModerationSettingsRequest(
    val apiKey: String? = null,
    val clearApiKey: Boolean = false,
    val model: String,
)

@Serializable
data class CreateRecipientRequest(
    val userId: String,
)

@Serializable
data class CreateUserRequest(
    val displayName: String,
    val isAdmin: Boolean = false,
    val addAsRecipient: Boolean = true,
)

@Serializable
data class BulkCreateUsersRequest(
    val rawLinesText: String,
    val isAdmin: Boolean = false,
    val addAsRecipient: Boolean = true,
)

@Serializable
data class CreatedAccountCredentialDto(
    val userId: String,
    val displayName: String,
    val loginId: String,
    val password: String,
    val isAdmin: Boolean,
)

@Serializable
data class BulkCreateUsersResponse(
    val created: List<CreatedAccountCredentialDto>,
    val skippedCount: Int,
)

@Serializable
data class AdminUserSummaryDto(
    val id: String,
    val loginId: String,
    val displayName: String,
    val isAdmin: Boolean,
    val createdAtMillis: Long,
    val earlyUnlockNotes: Boolean = false,
    val earlyUnlockReplies: Boolean = false,
    val notifyOnReply: Boolean = false,
)

@Serializable
data class UpdateUserEarlyUnlockRequest(
    val earlyUnlockNotes: Boolean,
    val earlyUnlockReplies: Boolean,
    val notifyOnReply: Boolean = false,
)

@Serializable
data class UpdateWritingLockRequest(
    val locked: Boolean,
)

@Serializable
data class UpdateTimezoneOffsetRequest(
    val offsetMinutes: Int,
)

@Serializable
data class ApiErrorDto(
    val message: String,
)
