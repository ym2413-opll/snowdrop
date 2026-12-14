package snowdrop.server

import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory
import snowdrop.shared.model.ModerationRunResultDto
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class ModerationItem(
    val id: String,
    val isReply: Boolean,
    val content: String,
)

data class GeminiRuntimeConfig(
    val apiKey: String?,
    val model: String,
)

interface ModerationEvaluator {
    val isConfigured: Boolean

    /**
     * Evaluates a batch of items and returns a map of itemId -> reason for items that should be flagged.
     */
    fun evaluateBatch(items: List<ModerationItem>): Map<String, String>
}

class GeminiModerationEvaluator(
    private val configProvider: () -> GeminiRuntimeConfig,
    private val endpointBase: String = DEFAULT_ENDPOINT_BASE,
) : ModerationEvaluator {

    constructor(
        apiKey: String?,
        model: String = DEFAULT_MODEL,
        endpointBase: String = DEFAULT_ENDPOINT_BASE,
    ) : this(
        configProvider = { GeminiRuntimeConfig(apiKey = apiKey, model = model) },
        endpointBase = endpointBase,
    )

    override val isConfigured: Boolean
        get() = !configProvider().apiKey.isNullOrBlank()

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    override fun evaluateBatch(items: List<ModerationItem>): Map<String, String> {
        val cfg = configProvider()
        val key = cfg.apiKey?.takeIf { it.isNotBlank() } ?: return emptyMap()
        val model = cfg.model.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        if (items.isEmpty()) return emptyMap()

        val prompt = buildPrompt(items)
        val payload = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        addJsonObject { put("text", prompt) }
                    }
                }
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.0)
            }
        }.toString()

        return try {
            val url = "${endpointBase.trimEnd('/')}/models/$model:generateContent"
            val request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(payload, Charsets.UTF_8))
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
            if (response.statusCode() !in 200..299) {
                logger.warn("Gemini moderation API returned HTTP {}", response.statusCode())
                return emptyMap()
            }

            parseModerationResponse(response.body(), items.map { it.id }.toSet())
        } catch (t: Throwable) {
            logger.warn("Gemini moderation check failed open: {}", t.message)
            emptyMap()
        }
    }

    private fun buildPrompt(items: List<ModerationItem>): String {
        val itemsJson = buildJsonArray {
            for (item in items) {
                addJsonObject {
                    put("id", item.id)
                    put("type", if (item.isReply) "reply" else "note")
                    put("text", item.content)
                }
            }
        }.toString()

        return """
            You are a LOW-strictness safety moderator for a warm Christmas / New Year rolling paper app used by friends (Korean, Japanese, English).
            Allow playful banter, friendly teasing, casual slang, mild jokes, and affectionate expressions.
            ONLY flag unmistakable severe violations:
            1) Explicit sexual content or sexual harassment
            2) Severe hate speech, discriminatory slurs, or dehumanization
            3) Direct threats of violence, self-harm, or doxxing
            4) Extreme malicious profanity genuinely meant to abuse or harm someone

            Respond ONLY with valid JSON matching:
            {"flagged":[{"id":"<item id>","reason":"<short Korean reason under 25 chars>"}]}
            If nothing violates those severe rules, respond with:
            {"flagged":[]}

            Items to inspect:
            $itemsJson
        """.trimIndent()
    }

    internal fun parseModerationResponse(rawBody: String, allowedIds: Set<String>): Map<String, String> {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val text = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("text")?.jsonPrimitive?.contentOrNull
            ?: return emptyMap()

        val cleanedText = text.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val parsed = json.parseToJsonElement(cleanedText).jsonObject
        val flaggedArray = parsed["flagged"]?.jsonArray ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (entry in flaggedArray) {
            val obj = entry.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
            if (id !in allowedIds) continue
            val reason = obj["reason"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(80)
                ?: "부적절한 표현 감지"
            result[id] = reason
        }
        return result
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_ENDPOINT_BASE = "https://generativelanguage.googleapis.com/v1beta"
        private val logger = LoggerFactory.getLogger(GeminiModerationEvaluator::class.java)

        fun resolveEnvApiKey(): String? {
            return System.getenv("SNOWDROP_GEMINI_API_KEY")?.takeIf { it.isNotBlank() }
                ?: System.getenv("GEMINI_API_KEY")?.takeIf { it.isNotBlank() }
        }

        fun resolveEnvModel(): String {
            return System.getenv("SNOWDROP_GEMINI_MODEL")?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        }

        fun fromEnv(): GeminiModerationEvaluator {
            return GeminiModerationEvaluator(
                apiKey = resolveEnvApiKey(),
                model = resolveEnvModel(),
            )
        }

        fun fromDatabase(db: Database): GeminiModerationEvaluator {
            return GeminiModerationEvaluator(
                configProvider = {
                    val (dbKey, dbModel) = db.withConnection { conn ->
                        conn.prepareStatement(
                            "SELECT gemini_api_key, gemini_model FROM server_settings WHERE singleton_key = 1",
                        ).use { ps ->
                            ps.executeQuery().use { rs ->
                                if (rs.next()) {
                                    rs.getString("gemini_api_key")?.takeIf { it.isNotBlank() } to
                                        rs.getString("gemini_model")?.takeIf { it.isNotBlank() }
                                } else {
                                    null to null
                                }
                            }
                        }
                    }
                    GeminiRuntimeConfig(
                        apiKey = dbKey ?: resolveEnvApiKey(),
                        model = dbModel ?: resolveEnvModel(),
                    )
                },
            )
        }
    }
}

class ModerationRunner(
    private val db: Database,
    private val timeService: ServerTimeService,
    private val evaluator: ModerationEvaluator,
) {
    private val runLock = ReentrantLock()

    fun moderatePendingItems(
        includeNotes: Boolean = true,
        includeReplies: Boolean = true,
    ): ModerationRunResultDto {
        return runLock.withLock {
            val pending = db.withConnection { conn ->
                val items = mutableListOf<ModerationItem>()
                if (includeNotes) {
                    conn.prepareStatement(
                        "SELECT id, content FROM notes WHERE moderation_status = 'PENDING' ORDER BY updated_at ASC",
                    ).use { ps ->
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                items.add(
                                    ModerationItem(
                                        id = rs.getString("id"),
                                        isReply = false,
                                        content = rs.getString("content"),
                                    ),
                                )
                            }
                        }
                    }
                }
                if (includeReplies) {
                    conn.prepareStatement(
                        "SELECT id, content FROM replies WHERE moderation_status = 'PENDING' ORDER BY updated_at ASC",
                    ).use { ps ->
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                items.add(
                                    ModerationItem(
                                        id = rs.getString("id"),
                                        isReply = true,
                                        content = rs.getString("content"),
                                    ),
                                )
                            }
                        }
                    }
                }
                items
            }

            if (pending.isEmpty()) {
                return@withLock ModerationRunResultDto(
                    checkedCount = 0,
                    flaggedCount = 0,
                    geminiConfigured = evaluator.isConfigured,
                )
            }

            var totalFlagged = 0
            val now = timeService.nowEpochMillis()
            for (batch in pending.chunked(BATCH_SIZE)) {
                val flaggedMap = evaluator.evaluateBatch(batch)
                db.inTransaction { conn ->
                    for (item in batch) {
                        val reason = flaggedMap[item.id]
                        val status = if (reason != null) STATUS_FLAGGED else STATUS_APPROVED
                        if (reason != null) totalFlagged++
                        val table = if (item.isReply) "replies" else "notes"
                        conn.prepareStatement(
                            "UPDATE $table SET moderation_status = ?, moderation_reason = ?, moderated_at = ? WHERE id = ?",
                        ).use { ps ->
                            ps.setString(1, status)
                            if (reason != null) ps.setString(2, reason) else ps.setNull(2, java.sql.Types.VARCHAR)
                            ps.setLong(3, now)
                            ps.setString(4, item.id)
                            ps.executeUpdate()
                        }
                        if (item.isReply && reason != null) {
                            conn.prepareStatement("DELETE FROM reply_notifications WHERE reply_id = ?").use { ps ->
                                ps.setString(1, item.id)
                                ps.executeUpdate()
                            }
                        }
                    }
                }
            }

            ModerationRunResultDto(
                checkedCount = pending.size,
                flaggedCount = totalFlagged,
                geminiConfigured = evaluator.isConfigured,
            )
        }
    }

    /**
     * Moderates a single reply before delivering a notification; returns true if approved, false if flagged.
     */
    fun moderateSingleReply(replyId: String): Boolean {
        return runLock.withLock {
            val content = db.withConnection { conn ->
                conn.prepareStatement("SELECT content FROM replies WHERE id = ?").use { ps ->
                    ps.setString(1, replyId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getString("content") else null }
                }
            } ?: return@withLock false

            val flaggedMap = evaluator.evaluateBatch(listOf(ModerationItem(id = replyId, isReply = true, content = content)))
            val reason = flaggedMap[replyId]
            val status = if (reason != null) STATUS_FLAGGED else STATUS_APPROVED
            val now = timeService.nowEpochMillis()

            db.inTransaction { conn ->
                conn.prepareStatement(
                    "UPDATE replies SET moderation_status = ?, moderation_reason = ?, moderated_at = ? WHERE id = ?",
                ).use { ps ->
                    ps.setString(1, status)
                    if (reason != null) ps.setString(2, reason) else ps.setNull(2, java.sql.Types.VARCHAR)
                    ps.setLong(3, now)
                    ps.setString(4, replyId)
                    ps.executeUpdate()
                }
                if (reason != null) {
                    conn.prepareStatement("DELETE FROM reply_notifications WHERE reply_id = ?").use { ps ->
                        ps.setString(1, replyId)
                        ps.executeUpdate()
                    }
                }
            }

            reason == null
        }
    }

    fun runScheduledTick() {
        val state = db.withConnection { conn ->
            conn.prepareStatement(
                "SELECT offset_minutes, last_moderation_slot, pre_note_unlock_moderated, pre_reply_unlock_moderated FROM server_settings WHERE singleton_key = 1",
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else ScheduledSettingsState(
                        offsetMinutes = rs.getInt("offset_minutes"),
                        lastSlot = rs.getString("last_moderation_slot"),
                        preNoteDone = rs.getInt("pre_note_unlock_moderated") == 1,
                        preReplyDone = rs.getInt("pre_reply_unlock_moderated") == 1,
                    )
                }
            }
        } ?: return

        val nowInstant = timeService.nowInstant()
        val nowMillis = nowInstant.toEpochMilli()
        val zoneOffset = ZoneOffset.ofTotalSeconds(state.offsetMinutes * 60)
        val localNow = LocalDateTime.ofInstant(nowInstant, zoneOffset)
        val currentSlot = buildHalfDaySlot(localNow)

        val needTwiceDaily = state.lastSlot != currentSlot
        val preNoteThreshold = timeService.unlockEpochMillis(state.offsetMinutes) - PRE_UNLOCK_WINDOW_MILLIS
        val needPreNote = !state.preNoteDone && nowMillis >= preNoteThreshold
        val preReplyThreshold = timeService.replyUnlockEpochMillis(state.offsetMinutes) - PRE_UNLOCK_WINDOW_MILLIS
        val needPreReply = !state.preReplyDone && nowMillis >= preReplyThreshold

        if (!needTwiceDaily && !needPreNote && !needPreReply) return

        moderatePendingItems(
            includeNotes = needTwiceDaily || needPreNote,
            includeReplies = needTwiceDaily || needPreReply,
        )

        db.inTransaction { conn ->
            conn.prepareStatement(
                """
                UPDATE server_settings
                SET last_moderation_slot = ?,
                    pre_note_unlock_moderated = CASE WHEN ? = 1 THEN 1 ELSE pre_note_unlock_moderated END,
                    pre_reply_unlock_moderated = CASE WHEN ? = 1 THEN 1 ELSE pre_reply_unlock_moderated END,
                    updated_at = ?
                WHERE singleton_key = 1
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, currentSlot)
                ps.setInt(2, if (needPreNote) 1 else 0)
                ps.setInt(3, if (needPreReply) 1 else 0)
                ps.setLong(4, nowMillis)
                ps.executeUpdate()
            }
        }
    }

    private data class ScheduledSettingsState(
        val offsetMinutes: Int,
        val lastSlot: String?,
        val preNoteDone: Boolean,
        val preReplyDone: Boolean,
    )

    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_APPROVED = "APPROVED"
        const val STATUS_FLAGGED = "FLAGGED"
        private const val BATCH_SIZE = 25
        private const val PRE_UNLOCK_WINDOW_MILLIS = 10L * 60L * 1000L

        internal fun buildHalfDaySlot(localNow: LocalDateTime): String {
            val half = if (localNow.hour < 12) "AM" else "PM"
            val m = localNow.monthValue.toString().padStart(2, '0')
            val d = localNow.dayOfMonth.toString().padStart(2, '0')
            return "${localNow.year}-$m-$d-$half"
        }
    }
}

class ModerationScheduler(
    private val runner: ModerationRunner,
) {
    private val logger = LoggerFactory.getLogger(ModerationScheduler::class.java)
    private var executor: ScheduledExecutorService? = null

    fun start() {
        if (executor != null) return
        val exec = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "snowdrop-moderation").apply { isDaemon = true }
        }
        exec.scheduleWithFixedDelay(
            {
                try {
                    runner.runScheduledTick()
                } catch (t: Throwable) {
                    logger.warn("Scheduled moderation tick error: {}", t.message)
                }
            },
            15L,
            60L,
            TimeUnit.SECONDS,
        )
        executor = exec
    }

    fun stop() {
        executor?.shutdownNow()
        executor = null
    }
}
