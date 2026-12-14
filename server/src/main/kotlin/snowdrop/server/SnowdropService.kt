package snowdrop.server

import io.ktor.http.HttpStatusCode
import snowdrop.shared.model.*
import java.io.File
import java.sql.Connection

class ApiException(
    val status: HttpStatusCode,
    override val message: String,
) : RuntimeException(message)

class SnowdropService(
    private val db: Database,
    private val timeService: ServerTimeService = ServerTimeService(),
    private val bgmConfig: BgmConfig = BgmConfig.loadDefault(),
    private val rateLimiter: LoginRateLimiter = LoginRateLimiter(),
    moderationEvaluator: ModerationEvaluator? = null,
) {

    val moderationRunner: ModerationRunner = ModerationRunner(
        db = db,
        timeService = timeService,
        evaluator = moderationEvaluator ?: GeminiModerationEvaluator.fromDatabase(db),
    )

    companion object {
        const val MAX_NOTES_PER_AUTHOR_PER_RECIPIENT = 20
        const val MAX_NOTES_PER_RECIPIENT = 4096
        private val GEMINI_MODEL_REGEX = Regex("^[A-Za-z0-9._-]{1,80}$")
    }

    data class AuthSession(
        val token: String,
        val sessionId: String,
        val user: UserInfoDto,
    )

    data class LoginResult(
        val rawToken: String,
        val response: LoginResponse,
    )

    private data class SettingsRow(
        val id: String,
        val offsetMinutes: Int,
        val isWritingLocked: Boolean,
    )

    fun ensureInitialAdmin(
        configuredLoginId: String? = System.getenv("SNOWDROP_ADMIN_ID")?.takeIf { it.isNotBlank() },
        configuredPassword: String? = System.getenv("SNOWDROP_ADMIN_PASSWORD")?.takeIf { it.isNotBlank() },
        credentialOutputFile: File? = File("data/initial-admin.txt"),
    ): CreatedAccountCredentialDto? {
        return db.inTransaction { conn ->
            val hasAdmin = conn.prepareStatement("SELECT 1 FROM users WHERE is_admin = 1 LIMIT 1").use { ps ->
                ps.executeQuery().use { rs -> rs.next() }
            }
            if (hasAdmin) return@inTransaction null

            val loginId = configuredLoginId ?: generateUniqueLoginId(conn)
            val password = configuredPassword ?: Security.generatePassword()
            val userId = db.allocateGlobalId(conn, "user")
            val salt = Security.generateSalt()
            val hash = Security.hashPassword(password, salt)
            val now = timeService.nowEpochMillis()

            conn.prepareStatement(
                """
                INSERT INTO users (id, login_id, display_name, password_hash, password_salt, is_admin, must_change_password, created_at)
                VALUES (?, ?, ?, ?, ?, 1, 0, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, userId)
                ps.setString(2, loginId)
                ps.setString(3, "관리자")
                ps.setString(4, hash)
                ps.setString(5, salt)
                ps.setLong(6, now)
                ps.executeUpdate()
            }

            if (credentialOutputFile != null && (configuredLoginId == null || configuredPassword == null)) {
                credentialOutputFile.parentFile?.mkdirs()
                credentialOutputFile.writeText(
                    buildString {
                        appendLine("=== 눈꽃편지 최초 관리자 계정 안내 ===")
                        appendLine("식별자: $userId")
                        appendLine("ID: $loginId")
                        appendLine("비밀번호: $password")
                        appendLine("확인 후 이 파일은 삭제하거나 안전한 곳으로 옮겨 주세요.")
                    },
                    Charsets.UTF_8,
                )
                credentialOutputFile.setReadable(false, false)
                credentialOutputFile.setReadable(true, true)
                credentialOutputFile.setWritable(false, false)
                credentialOutputFile.setWritable(true, true)
            }

            CreatedAccountCredentialDto(
                userId = userId,
                displayName = "관리자",
                loginId = loginId,
                password = password,
                isAdmin = true,
            )
        }
    }

    fun getStatus(): ServerStatusDto {
        val settings = db.withConnection { readSettings(it) }
        return buildStatusDto(settings)
    }

    fun login(req: LoginRequest, clientIp: String = "unknown"): LoginResult {
        val loginId = req.loginId.trim()
        val password = req.password
        val now = timeService.nowEpochMillis()

        rateLimiter.checkAndRecordIpAttempt(clientIp, now)
        if (loginId.isEmpty() || password.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "ID와 비밀번호를 모두 입력해 주세요.")
        }
        if (loginId.length > 64 || password.length > 128) {
            throw ApiException(HttpStatusCode.Unauthorized, "ID 또는 비밀번호가 맞지 않아요.")
        }
        rateLimiter.checkLoginIdAllowed(loginId, now)

        return db.inTransaction { conn ->
            data class UserRow(
                val id: String,
                val loginId: String,
                val displayName: String,
                val passwordHash: String,
                val passwordSalt: String,
                val isAdmin: Boolean,
                val mustChangePassword: Boolean,
                val earlyUnlockNotes: Boolean,
                val earlyUnlockReplies: Boolean,
                val notifyOnReply: Boolean,
            )

            val userRow = conn.prepareStatement(
                """
                SELECT id, login_id, display_name, password_hash, password_salt,
                       is_admin, must_change_password, early_unlock_notes, early_unlock_replies,
                       notify_on_reply
                FROM users WHERE login_id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, loginId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else UserRow(
                        id = rs.getString("id"),
                        loginId = rs.getString("login_id"),
                        displayName = rs.getString("display_name"),
                        passwordHash = rs.getString("password_hash"),
                        passwordSalt = rs.getString("password_salt"),
                        isAdmin = rs.getInt("is_admin") == 1,
                        mustChangePassword = rs.getInt("must_change_password") == 1,
                        earlyUnlockNotes = rs.getInt("early_unlock_notes") == 1,
                        earlyUnlockReplies = rs.getInt("early_unlock_replies") == 1,
                        notifyOnReply = rs.getInt("notify_on_reply") == 1,
                    )
                }
            }

            val valid = if (userRow == null) {
                // Constant-work verification so unknown IDs do not leak via response timing.
                Security.verifyPassword(password, Security.DUMMY_SALT, Security.DUMMY_HASH)
                false
            } else {
                Security.verifyPassword(password, userRow.passwordSalt, userRow.passwordHash)
            }

            if (!valid || userRow == null) {
                rateLimiter.recordLoginIdFailure(loginId, now)
                throw ApiException(HttpStatusCode.Unauthorized, "ID 또는 비밀번호가 맞지 않아요.")
            }

            rateLimiter.clearLoginIdFailures(loginId)

            // Prune expired sessions opportunistically.
            conn.prepareStatement("DELETE FROM sessions WHERE expires_at < ?").use { ps ->
                ps.setLong(1, now)
                ps.executeUpdate()
            }

            val expiresAt = now + 30L * 24L * 60L * 60L * 1000L
            val sessionId = db.allocateGlobalId(conn, "session")
            val rawToken = Security.generateSessionToken()
            val tokenHash = Security.sha256Base64(rawToken)

            conn.prepareStatement(
                "INSERT INTO sessions (id, token_hash, user_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
            ).use { ps ->
                ps.setString(1, sessionId)
                ps.setString(2, tokenHash)
                ps.setString(3, userRow.id)
                ps.setLong(4, now)
                ps.setLong(5, expiresAt)
                ps.executeUpdate()
            }

            val status = buildStatusDto(readSettings(conn))
            LoginResult(
                rawToken = rawToken,
                response = LoginResponse(
                    sessionId = sessionId,
                    user = toUserInfoDto(
                        id = userRow.id,
                        loginId = userRow.loginId,
                        displayName = userRow.displayName,
                        isAdmin = userRow.isAdmin,
                        mustChangePassword = userRow.mustChangePassword,
                        earlyUnlockNotes = userRow.earlyUnlockNotes,
                        earlyUnlockReplies = userRow.earlyUnlockReplies,
                        notifyOnReply = userRow.notifyOnReply,
                    ),
                    status = status,
                ),
            )
        }
    }

    fun authenticate(token: String?, requirePasswordChanged: Boolean = true): AuthSession {
        val cleanToken = token?.trim().orEmpty()
        if (cleanToken.isEmpty()) {
            throw ApiException(HttpStatusCode.Unauthorized, "먼저 로그인해 주세요.")
        }

        val tokenHash = Security.sha256Base64(cleanToken)
        val now = timeService.nowEpochMillis()

        data class SessionLookup(
            val sessionId: String,
            val expiresAt: Long,
            val user: UserInfoDto,
        )

        val lookup = db.withConnection { conn ->
            conn.prepareStatement(
                """
                SELECT s.id AS session_id, s.expires_at,
                       u.id AS user_id, u.login_id, u.display_name, u.is_admin, u.must_change_password,
                       u.early_unlock_notes, u.early_unlock_replies, u.notify_on_reply
                FROM sessions s
                JOIN users u ON u.id = s.user_id
                WHERE s.token_hash = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, tokenHash)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else SessionLookup(
                        sessionId = rs.getString("session_id"),
                        expiresAt = rs.getLong("expires_at"),
                        user = toUserInfoDto(
                            id = rs.getString("user_id"),
                            loginId = rs.getString("login_id"),
                            displayName = rs.getString("display_name"),
                            isAdmin = rs.getInt("is_admin") == 1,
                            mustChangePassword = rs.getInt("must_change_password") == 1,
                            earlyUnlockNotes = rs.getInt("early_unlock_notes") == 1,
                            earlyUnlockReplies = rs.getInt("early_unlock_replies") == 1,
                            notifyOnReply = rs.getInt("notify_on_reply") == 1,
                        ),
                    )
                }
            }
        } ?: throw ApiException(HttpStatusCode.Unauthorized, "세션이 유효하지 않아요. 다시 로그인해 주세요.")

        if (lookup.expiresAt < now) {
            db.inTransaction { conn ->
                conn.prepareStatement("DELETE FROM sessions WHERE token_hash = ?").use { ps ->
                    ps.setString(1, tokenHash)
                    ps.executeUpdate()
                }
            }
            throw ApiException(HttpStatusCode.Unauthorized, "로그인 시간이 만료되었어요. 다시 로그인해 주세요.")
        }

        if (requirePasswordChanged && !lookup.user.isAdmin && lookup.user.mustChangePassword) {
            throw ApiException(HttpStatusCode.Forbidden, "먼저 비밀번호를 변경해 주세요.")
        }

        return AuthSession(
            token = cleanToken,
            sessionId = lookup.sessionId,
            user = lookup.user,
        )
    }

    fun logout(token: String?) {
        val cleanToken = token?.trim().orEmpty()
        if (cleanToken.isEmpty()) return
        val tokenHash = Security.sha256Base64(cleanToken)
        db.inTransaction { conn ->
            conn.prepareStatement("DELETE FROM sessions WHERE token_hash = ?").use { ps ->
                ps.setString(1, tokenHash)
                ps.executeUpdate()
            }
        }
    }

    fun changePassword(currentUser: UserInfoDto, currentRawToken: String, req: ChangePasswordRequest): UserInfoDto {
        val currentPassword = req.currentPassword
        val newPassword = req.newPassword
        val now = timeService.nowEpochMillis()
        rateLimiter.checkPasswordChangeAllowed(currentUser.id, now)

        if (currentPassword.isEmpty() || newPassword.length !in 8..128) {
            throw ApiException(HttpStatusCode.BadRequest, "새 비밀번호는 8자 이상 128자 이하로 입력해 주세요.")
        }
        if (currentPassword == newPassword) {
            throw ApiException(HttpStatusCode.BadRequest, "현재 비밀번호와 다른 새 비밀번호를 입력해 주세요.")
        }

        val currentTokenHash = Security.sha256Base64(currentRawToken)
        return db.inTransaction { conn ->
            data class Creds(val hash: String, val salt: String)
            val creds = conn.prepareStatement("SELECT password_hash, password_salt FROM users WHERE id = ?").use { ps ->
                ps.setString(1, currentUser.id)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null else Creds(rs.getString("password_hash"), rs.getString("password_salt"))
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "계정을 찾지 못했어요.")

            if (!Security.verifyPassword(currentPassword, creds.salt, creds.hash)) {
                rateLimiter.recordPasswordChangeFailure(currentUser.id, now)
                throw ApiException(HttpStatusCode.Unauthorized, "현재 비밀번호가 맞지 않아요.")
            }
            rateLimiter.clearPasswordChangeFailures(currentUser.id)

            val newSalt = Security.generateSalt()
            val newHash = Security.hashPassword(newPassword, newSalt)
            conn.prepareStatement(
                "UPDATE users SET password_hash = ?, password_salt = ?, must_change_password = 0 WHERE id = ?",
            ).use { ps ->
                ps.setString(1, newHash)
                ps.setString(2, newSalt)
                ps.setString(3, currentUser.id)
                ps.executeUpdate()
            }

            // Revoke other active sessions for this user.
            conn.prepareStatement("DELETE FROM sessions WHERE user_id = ? AND token_hash != ?").use { ps ->
                ps.setString(1, currentUser.id)
                ps.setString(2, currentTokenHash)
                ps.executeUpdate()
            }

            currentUser.copy(mustChangePassword = false)
        }
    }

    fun listRecipients(currentUser: UserInfoDto): List<RecipientDto> {
        return db.withConnection { conn ->
            val settings = readSettings(conn)
            conn.prepareStatement(
                """
                SELECT r.id, r.user_id, u.display_name, r.created_at,
                       (SELECT COUNT(*) FROM notes n WHERE n.recipient_id = r.id AND (n.moderation_status != 'FLAGGED' OR n.author_user_id = ?)) AS total_count,
                       (SELECT COUNT(*) FROM notes n WHERE n.recipient_id = r.id AND n.author_user_id = ?) AS my_count
                FROM recipients r
                JOIN users u ON u.id = r.user_id
                ORDER BY u.display_name ASC, r.created_at ASC
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, currentUser.id)
                ps.setString(2, currentUser.id)
                ps.executeQuery().use { rs ->
                    val list = mutableListOf<RecipientDto>()
                    while (rs.next()) {
                        val recipientUserId = rs.getString("user_id")
                        val unlockedForRow = isNotesUnlockedForRecipient(currentUser, recipientUserId, settings)
                        list.add(
                            RecipientDto(
                                id = rs.getString("id"),
                                userId = recipientUserId,
                                name = rs.getString("display_name"),
                                noteCount = if (unlockedForRow) rs.getInt("total_count") else 0,
                                myNoteCount = rs.getInt("my_count"),
                                createdAtMillis = rs.getLong("created_at"),
                            ),
                        )
                    }
                    list
                }
            }
        }
    }

    fun listNotesForRecipient(recipientId: String, currentUser: UserInfoDto): List<NoteDto> {
        return db.withConnection { conn ->
            val recipientUserId = conn.prepareStatement("SELECT user_id FROM recipients WHERE id = ?").use { ps ->
                ps.setString(1, recipientId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null else rs.getString("user_id")
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "받을 사람을 찾지 못했어요.")

            val settings = readSettings(conn)
            val unlocked = isNotesUnlockedForRecipient(currentUser, recipientUserId, settings)
            val replyUnlocked = isRepliesUnlockedFor(currentUser, settings)

            val sql = if (unlocked) {
                """
                SELECT n.id, n.recipient_id, ru.display_name AS recipient_name, n.author_user_id,
                       au.display_name AS author_name, n.content, n.is_anonymous,
                       n.paper_design, n.font, n.created_at, n.updated_at,
                       rep.id AS reply_id, rep.author_user_id AS reply_author_user_id,
                       repu.display_name AS reply_author_name, rep.content AS reply_content,
                       rep.paper_design AS reply_paper_design, rep.font AS reply_font,
                       rep.moderation_status AS reply_moderation_status,
                       rep.created_at AS reply_created_at, rep.updated_at AS reply_updated_at
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users ru ON ru.id = r.user_id
                JOIN users au ON au.id = n.author_user_id
                LEFT JOIN replies rep ON rep.note_id = n.id
                LEFT JOIN users repu ON repu.id = rep.author_user_id
                WHERE n.recipient_id = ? AND (n.moderation_status != 'FLAGGED' OR n.author_user_id = ?)
                ORDER BY n.created_at ASC
                """.trimIndent()
            } else {
                """
                SELECT n.id, n.recipient_id, ru.display_name AS recipient_name, n.author_user_id,
                       au.display_name AS author_name, n.content, n.is_anonymous,
                       n.paper_design, n.font, n.created_at, n.updated_at,
                       rep.id AS reply_id, rep.author_user_id AS reply_author_user_id,
                       repu.display_name AS reply_author_name, rep.content AS reply_content,
                       rep.paper_design AS reply_paper_design, rep.font AS reply_font,
                       rep.moderation_status AS reply_moderation_status,
                       rep.created_at AS reply_created_at, rep.updated_at AS reply_updated_at
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users ru ON ru.id = r.user_id
                JOIN users au ON au.id = n.author_user_id
                LEFT JOIN replies rep ON rep.note_id = n.id
                LEFT JOIN users repu ON repu.id = rep.author_user_id
                WHERE n.recipient_id = ? AND n.author_user_id = ?
                ORDER BY n.created_at ASC
                """.trimIndent()
            }

            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, recipientId)
                ps.setString(2, currentUser.id)
                ps.executeQuery().use { rs ->
                    val list = mutableListOf<NoteDto>()
                    while (rs.next()) {
                        val noteId = rs.getString("id")
                        val authorUserId = rs.getString("author_user_id")
                        val isAnonymous = rs.getInt("is_anonymous") == 1
                        val isMine = authorUserId == currentUser.id
                        list.add(
                            NoteDto(
                                id = noteId,
                                recipientId = rs.getString("recipient_id"),
                                recipientName = rs.getString("recipient_name"),
                                content = rs.getString("content"),
                                isAnonymous = isAnonymous,
                                authorDisplayName = if (isAnonymous) null else rs.getString("author_name"),
                                isMine = isMine,
                                paperDesign = parsePaperDesign(rs.getString("paper_design")),
                                font = parseHandwritingFont(rs.getString("font")),
                                createdAtMillis = rs.getLong("created_at"),
                                updatedAtMillis = rs.getLong("updated_at"),
                                reply = readVisibleReply(rs, noteId, currentUser.id, replyUnlocked),
                            ),
                        )
                    }
                    list
                }
            }
        }
    }

    fun listMyNotes(currentUser: UserInfoDto): List<NoteDto> {
        return db.withConnection { conn ->
            val settings = readSettings(conn)
            val replyUnlocked = isRepliesUnlockedFor(currentUser, settings)
            conn.prepareStatement(
                """
                SELECT n.id, n.recipient_id, ru.display_name AS recipient_name,
                       au.display_name AS author_name, n.content, n.is_anonymous,
                       n.paper_design, n.font, n.created_at, n.updated_at,
                       rep.id AS reply_id, rep.author_user_id AS reply_author_user_id,
                       repu.display_name AS reply_author_name, rep.content AS reply_content,
                       rep.paper_design AS reply_paper_design, rep.font AS reply_font,
                       rep.moderation_status AS reply_moderation_status,
                       rep.created_at AS reply_created_at, rep.updated_at AS reply_updated_at
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users ru ON ru.id = r.user_id
                JOIN users au ON au.id = n.author_user_id
                LEFT JOIN replies rep ON rep.note_id = n.id
                LEFT JOIN users repu ON repu.id = rep.author_user_id
                WHERE n.author_user_id = ?
                ORDER BY n.updated_at DESC
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, currentUser.id)
                ps.executeQuery().use { rs ->
                    val list = mutableListOf<NoteDto>()
                    while (rs.next()) {
                        val noteId = rs.getString("id")
                        val isAnonymous = rs.getInt("is_anonymous") == 1
                        list.add(
                            NoteDto(
                                id = noteId,
                                recipientId = rs.getString("recipient_id"),
                                recipientName = rs.getString("recipient_name"),
                                content = rs.getString("content"),
                                isAnonymous = isAnonymous,
                                authorDisplayName = if (isAnonymous) null else rs.getString("author_name"),
                                isMine = true,
                                paperDesign = parsePaperDesign(rs.getString("paper_design")),
                                font = parseHandwritingFont(rs.getString("font")),
                                createdAtMillis = rs.getLong("created_at"),
                                updatedAtMillis = rs.getLong("updated_at"),
                                reply = readVisibleReply(rs, noteId, currentUser.id, replyUnlocked),
                            ),
                        )
                    }
                    list
                }
            }
        }
    }

    fun createNote(recipientId: String, currentUser: UserInfoDto, req: CreateOrUpdateNoteRequest): NoteDto {
        val cleanContent = validateNoteContent(req.content)
        val now = timeService.nowEpochMillis()
        rateLimiter.checkAndRecordNoteCreate(currentUser.id, now)

        return db.inTransaction { conn ->
            val settings = readSettings(conn)

            data class RecipientRow(val userId: String, val displayName: String)
            val recipientRow = conn.prepareStatement(
                """
                SELECT r.user_id, u.display_name
                FROM recipients r
                JOIN users u ON u.id = r.user_id
                WHERE r.id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, recipientId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else RecipientRow(
                        userId = rs.getString("user_id"),
                        displayName = rs.getString("display_name"),
                    )
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "받을 사람을 찾지 못했어요.")

            ensureWritable(settings, currentUser, recipientRow.userId)

            val myNoteCount = conn.prepareStatement(
                "SELECT COUNT(*) FROM notes WHERE recipient_id = ? AND author_user_id = ?",
            ).use { ps ->
                ps.setString(1, recipientId)
                ps.setString(2, currentUser.id)
                ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
            if (myNoteCount >= MAX_NOTES_PER_AUTHOR_PER_RECIPIENT) {
                throw ApiException(
                    HttpStatusCode.TooManyRequests,
                    "한 사람에게 작성할 수 있는 편지 수(${MAX_NOTES_PER_AUTHOR_PER_RECIPIENT}통)를 초과했어요.",
                )
            }

            val totalRecipientNotes = conn.prepareStatement(
                "SELECT COUNT(*) FROM notes WHERE recipient_id = ?",
            ).use { ps ->
                ps.setString(1, recipientId)
                ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
            if (totalRecipientNotes >= MAX_NOTES_PER_RECIPIENT) {
                throw ApiException(
                    HttpStatusCode.TooManyRequests,
                    "이 분께 작성할 수 있는 최대 편지 수에 도달했어요.",
                )
            }

            val noteId = db.allocateGlobalId(conn, "note")
            conn.prepareStatement(
                """
                INSERT INTO notes (id, recipient_id, author_user_id, content, is_anonymous, paper_design, font, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, noteId)
                ps.setString(2, recipientId)
                ps.setString(3, currentUser.id)
                ps.setString(4, cleanContent)
                ps.setInt(5, if (req.isAnonymous) 1 else 0)
                ps.setString(6, req.paperDesign.name)
                ps.setString(7, req.font.name)
                ps.setLong(8, now)
                ps.setLong(9, now)
                ps.executeUpdate()
            }

            NoteDto(
                id = noteId,
                recipientId = recipientId,
                recipientName = recipientRow.displayName,
                content = cleanContent,
                isAnonymous = req.isAnonymous,
                authorDisplayName = if (req.isAnonymous) null else currentUser.displayName,
                isMine = true,
                paperDesign = req.paperDesign,
                font = req.font,
                createdAtMillis = now,
                updatedAtMillis = now,
            )
        }
    }

    fun updateNote(noteId: String, currentUser: UserInfoDto, req: CreateOrUpdateNoteRequest): NoteDto {
        val cleanContent = validateNoteContent(req.content)

        return db.inTransaction { conn ->
            val settings = readSettings(conn)

            data class ExistingRow(
                val recipientId: String,
                val recipientUserId: String,
                val recipientName: String,
                val authorUserId: String,
                val createdAt: Long,
            )

            val existing = conn.prepareStatement(
                """
                SELECT n.recipient_id, r.user_id AS recipient_user_id, ru.display_name AS recipient_name,
                       n.author_user_id, n.created_at
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users ru ON ru.id = r.user_id
                WHERE n.id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, noteId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else ExistingRow(
                        recipientId = rs.getString("recipient_id"),
                        recipientUserId = rs.getString("recipient_user_id"),
                        recipientName = rs.getString("recipient_name"),
                        authorUserId = rs.getString("author_user_id"),
                        createdAt = rs.getLong("created_at"),
                    )
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "수정할 편지를 찾지 못했어요.")

            ensureWritable(settings, currentUser, existing.recipientUserId)

            if (existing.authorUserId != currentUser.id) {
                throw ApiException(HttpStatusCode.Forbidden, "본인이 쓴 편지만 수정할 수 있어요.")
            }

            val now = timeService.nowEpochMillis()
            conn.prepareStatement(
                """
                UPDATE notes
                SET content = ?, is_anonymous = ?, paper_design = ?, font = ?,
                    moderation_status = 'PENDING', moderation_reason = NULL, moderated_at = NULL, updated_at = ?
                WHERE id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, cleanContent)
                ps.setInt(2, if (req.isAnonymous) 1 else 0)
                ps.setString(3, req.paperDesign.name)
                ps.setString(4, req.font.name)
                ps.setLong(5, now)
                ps.setString(6, noteId)
                ps.executeUpdate()
            }

            NoteDto(
                id = noteId,
                recipientId = existing.recipientId,
                recipientName = existing.recipientName,
                content = cleanContent,
                isAnonymous = req.isAnonymous,
                authorDisplayName = if (req.isAnonymous) null else currentUser.displayName,
                isMine = true,
                paperDesign = req.paperDesign,
                font = req.font,
                createdAtMillis = existing.createdAt,
                updatedAtMillis = now,
            )
        }
    }

    fun deleteNote(noteId: String, currentUser: UserInfoDto) {
        db.inTransaction { conn ->
            val settings = readSettings(conn)

            data class ExistingRow(
                val recipientUserId: String,
                val authorUserId: String,
            )

            val existing = conn.prepareStatement(
                """
                SELECT r.user_id AS recipient_user_id, n.author_user_id
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                WHERE n.id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, noteId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else ExistingRow(
                        recipientUserId = rs.getString("recipient_user_id"),
                        authorUserId = rs.getString("author_user_id"),
                    )
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "삭제할 편지를 찾지 못했어요.")

            ensureWritable(settings, currentUser, existing.recipientUserId)

            if (existing.authorUserId != currentUser.id) {
                throw ApiException(HttpStatusCode.Forbidden, "본인이 쓴 편지만 삭제할 수 있어요.")
            }

            conn.prepareStatement("DELETE FROM notes WHERE id = ?").use { ps ->
                ps.setString(1, noteId)
                ps.executeUpdate()
            }
        }
    }

    fun upsertReply(noteId: String, currentUser: UserInfoDto, req: UpsertReplyRequest): ReplyDto {
        val cleanContent = validateNoteContent(req.content)

        data class SaveReplyResult(
            val dto: ReplyDto,
            val notifyUserId: String?,
        )

        val saved = db.inTransaction { conn ->
            val settings = readSettings(conn)

            data class NoteMeta(
                val recipientUserId: String,
                val noteAuthorUserId: String,
                val notifyTarget: Boolean,
            )
            val meta = conn.prepareStatement(
                """
                SELECT r.user_id AS recipient_user_id, n.author_user_id AS note_author_user_id,
                       au.early_unlock_replies AS author_early_replies, au.notify_on_reply AS author_notify
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users au ON au.id = n.author_user_id
                WHERE n.id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, noteId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else NoteMeta(
                        recipientUserId = rs.getString("recipient_user_id"),
                        noteAuthorUserId = rs.getString("note_author_user_id"),
                        notifyTarget = rs.getInt("author_early_replies") == 1 && rs.getInt("author_notify") == 1,
                    )
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "답장할 편지를 찾지 못했어요.")

            ensureReplyWritable(settings, currentUser, meta.recipientUserId)

            if (meta.recipientUserId != currentUser.id) {
                throw ApiException(HttpStatusCode.Forbidden, "본인이 받은 편지에만 답장할 수 있어요.")
            }

            data class ExistingReplyRow(val id: String, val createdAt: Long)
            val existingReply = conn.prepareStatement(
                "SELECT id, created_at FROM replies WHERE note_id = ?",
            ).use { ps ->
                ps.setString(1, noteId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else ExistingReplyRow(id = rs.getString("id"), createdAt = rs.getLong("created_at"))
                }
            }

            val now = timeService.nowEpochMillis()
            val replyId: String
            val createdAt: Long
            if (existingReply != null) {
                replyId = existingReply.id
                createdAt = existingReply.createdAt
                conn.prepareStatement(
                    """
                    UPDATE replies
                    SET content = ?, paper_design = ?, font = ?,
                        moderation_status = 'PENDING', moderation_reason = NULL, moderated_at = NULL, updated_at = ?
                    WHERE note_id = ?
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, cleanContent)
                    ps.setString(2, req.paperDesign.name)
                    ps.setString(3, req.font.name)
                    ps.setLong(4, now)
                    ps.setString(5, noteId)
                    ps.executeUpdate()
                }
            } else {
                replyId = db.allocateGlobalId(conn, "reply")
                createdAt = now
                conn.prepareStatement(
                    """
                    INSERT INTO replies (id, note_id, author_user_id, content, paper_design, font, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, replyId)
                    ps.setString(2, noteId)
                    ps.setString(3, currentUser.id)
                    ps.setString(4, cleanContent)
                    ps.setString(5, req.paperDesign.name)
                    ps.setString(6, req.font.name)
                    ps.setLong(7, createdAt)
                    ps.setLong(8, now)
                    ps.executeUpdate()
                }
            }

            val dto = ReplyDto(
                id = replyId,
                noteId = noteId,
                authorDisplayName = currentUser.displayName,
                isMine = true,
                content = cleanContent,
                paperDesign = req.paperDesign,
                font = req.font,
                createdAtMillis = createdAt,
                updatedAtMillis = now,
            )
            val notifyUserId = if (meta.notifyTarget && meta.noteAuthorUserId != currentUser.id) {
                meta.noteAuthorUserId
            } else {
                null
            }
            SaveReplyResult(dto = dto, notifyUserId = notifyUserId)
        }

        if (saved.notifyUserId != null) {
            val approved = moderationRunner.moderateSingleReply(saved.dto.id)
            if (approved) {
                upsertReplyNotification(
                    userId = saved.notifyUserId,
                    noteId = noteId,
                    replyId = saved.dto.id,
                    senderDisplayName = currentUser.displayName,
                )
            }
        }

        return saved.dto
    }

    fun listReplyNotifications(currentUser: UserInfoDto): List<ReplyNotificationDto> {
        if (!currentUser.earlyUnlockReplies || !currentUser.notifyOnReply) return emptyList()
        return db.withConnection { conn ->
            conn.prepareStatement(
                """
                SELECT rn.id, rn.note_id, rn.reply_id, rn.sender_display_name, rn.created_at
                FROM reply_notifications rn
                JOIN replies rep ON rep.id = rn.reply_id
                WHERE rn.user_id = ? AND rn.read_at IS NULL AND rep.moderation_status != 'FLAGGED'
                ORDER BY rn.created_at DESC
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, currentUser.id)
                ps.executeQuery().use { rs ->
                    val list = mutableListOf<ReplyNotificationDto>()
                    while (rs.next()) {
                        list.add(
                            ReplyNotificationDto(
                                id = rs.getString("id"),
                                noteId = rs.getString("note_id"),
                                replyId = rs.getString("reply_id"),
                                senderDisplayName = rs.getString("sender_display_name"),
                                createdAtMillis = rs.getLong("created_at"),
                            ),
                        )
                    }
                    list
                }
            }
        }
    }

    fun markReplyNotificationRead(currentUser: UserInfoDto, notificationId: String) {
        val cleanId = notificationId.trim()
        if (cleanId.isEmpty()) return
        val now = timeService.nowEpochMillis()
        db.inTransaction { conn ->
            conn.prepareStatement(
                "UPDATE reply_notifications SET read_at = ? WHERE id = ? AND user_id = ?",
            ).use { ps ->
                ps.setLong(1, now)
                ps.setString(2, cleanId)
                ps.setString(3, currentUser.id)
                ps.executeUpdate()
            }
        }
    }

    fun markAllReplyNotificationsRead(currentUser: UserInfoDto) {
        val now = timeService.nowEpochMillis()
        db.inTransaction { conn ->
            conn.prepareStatement(
                "UPDATE reply_notifications SET read_at = ? WHERE user_id = ? AND read_at IS NULL",
            ).use { ps ->
                ps.setLong(1, now)
                ps.setString(2, currentUser.id)
                ps.executeUpdate()
            }
        }
    }

    fun deleteReply(noteId: String, currentUser: UserInfoDto) {
        db.inTransaction { conn ->
            val settings = readSettings(conn)

            data class ReplyTargetRow(val authorUserId: String, val recipientUserId: String)
            val replyRow = conn.prepareStatement(
                """
                SELECT rep.author_user_id, r.user_id AS recipient_user_id
                FROM replies rep
                JOIN notes n ON n.id = rep.note_id
                JOIN recipients r ON r.id = n.recipient_id
                WHERE rep.note_id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, noteId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else ReplyTargetRow(
                        authorUserId = rs.getString("author_user_id"),
                        recipientUserId = rs.getString("recipient_user_id"),
                    )
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "삭제할 답장을 찾지 못했어요.")

            ensureReplyWritable(settings, currentUser, replyRow.recipientUserId)

            if (replyRow.authorUserId != currentUser.id) {
                throw ApiException(HttpStatusCode.Forbidden, "본인이 쓴 답장만 삭제할 수 있어요.")
            }

            conn.prepareStatement("DELETE FROM replies WHERE note_id = ?").use { ps ->
                ps.setString(1, noteId)
                ps.executeUpdate()
            }
        }
    }

    // --- Admin operations ---

    fun createRecipient(currentUser: UserInfoDto, req: CreateRecipientRequest): RecipientDto {
        requireAdmin(currentUser)
        val userId = req.userId.trim()
        if (userId.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "받을 사람으로 등록할 계정을 골라 주세요.")
        }

        return db.inTransaction { conn ->
            val displayName = conn.prepareStatement("SELECT display_name FROM users WHERE id = ?").use { ps ->
                ps.setString(1, userId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null else rs.getString("display_name")
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "해당 계정을 찾지 못했어요.")

            val duplicate = conn.prepareStatement("SELECT 1 FROM recipients WHERE user_id = ?").use { ps ->
                ps.setString(1, userId)
                ps.executeQuery().use { rs -> rs.next() }
            }
            if (duplicate) {
                throw ApiException(HttpStatusCode.Conflict, "이미 받을 사람으로 등록된 계정이에요.")
            }

            val id = db.allocateGlobalId(conn, "recipient")
            val now = timeService.nowEpochMillis()
            conn.prepareStatement("INSERT INTO recipients (id, user_id, created_at) VALUES (?, ?, ?)").use { ps ->
                ps.setString(1, id)
                ps.setString(2, userId)
                ps.setLong(3, now)
                ps.executeUpdate()
            }
            RecipientDto(
                id = id,
                userId = userId,
                name = displayName,
                noteCount = 0,
                myNoteCount = 0,
                createdAtMillis = now,
            )
        }
    }

    fun deleteRecipient(currentUser: UserInfoDto, recipientId: String) {
        requireAdmin(currentUser)
        db.inTransaction { conn ->
            val deleted = conn.prepareStatement("DELETE FROM recipients WHERE id = ?").use { ps ->
                ps.setString(1, recipientId)
                ps.executeUpdate()
            }
            if (deleted == 0) {
                throw ApiException(HttpStatusCode.NotFound, "삭제할 받을 사람을 찾지 못했어요.")
            }
        }
    }

    fun listUsersAdmin(currentUser: UserInfoDto): List<AdminUserSummaryDto> {
        requireAdmin(currentUser)
        return db.withConnection { conn ->
            conn.prepareStatement(
                """
                SELECT id, login_id, display_name, is_admin, created_at, early_unlock_notes, early_unlock_replies, notify_on_reply
                FROM users ORDER BY created_at ASC
                """.trimIndent(),
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    val list = mutableListOf<AdminUserSummaryDto>()
                    while (rs.next()) {
                        list.add(
                            AdminUserSummaryDto(
                                id = rs.getString("id"),
                                loginId = rs.getString("login_id"),
                                displayName = rs.getString("display_name"),
                                isAdmin = rs.getInt("is_admin") == 1,
                                createdAtMillis = rs.getLong("created_at"),
                                earlyUnlockNotes = rs.getInt("early_unlock_notes") == 1,
                                earlyUnlockReplies = rs.getInt("early_unlock_replies") == 1,
                                notifyOnReply = rs.getInt("notify_on_reply") == 1,
                            ),
                        )
                    }
                    list
                }
            }
        }
    }

    fun updateUserEarlyUnlockAdmin(
        currentUser: UserInfoDto,
        targetUserId: String,
        req: UpdateUserEarlyUnlockRequest,
    ): AdminUserSummaryDto {
        requireAdmin(currentUser)
        val cleanTargetId = targetUserId.trim()
        if (cleanTargetId.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "대상 계정을 골라 주세요.")
        }
        if (req.notifyOnReply && !req.earlyUnlockReplies) {
            throw ApiException(HttpStatusCode.BadRequest, "답장 도착 시 알림을 켜려면 먼저 답장 조기 개방을 켜야 해요.")
        }

        val effectiveNotifyOnReply = req.earlyUnlockReplies && req.notifyOnReply

        return db.inTransaction { conn ->
            val updated = conn.prepareStatement(
                "UPDATE users SET early_unlock_notes = ?, early_unlock_replies = ?, notify_on_reply = ? WHERE id = ?",
            ).use { ps ->
                ps.setInt(1, if (req.earlyUnlockNotes) 1 else 0)
                ps.setInt(2, if (req.earlyUnlockReplies) 1 else 0)
                ps.setInt(3, if (effectiveNotifyOnReply) 1 else 0)
                ps.setString(4, cleanTargetId)
                ps.executeUpdate()
            }
            if (updated == 0) {
                throw ApiException(HttpStatusCode.NotFound, "해당 계정을 찾지 못했어요.")
            }

            conn.prepareStatement(
                """
                SELECT id, login_id, display_name, is_admin, created_at, early_unlock_notes, early_unlock_replies, notify_on_reply
                FROM users WHERE id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, cleanTargetId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) throw ApiException(HttpStatusCode.NotFound, "해당 계정을 찾지 못했어요.")
                    AdminUserSummaryDto(
                        id = rs.getString("id"),
                        loginId = rs.getString("login_id"),
                        displayName = rs.getString("display_name"),
                        isAdmin = rs.getInt("is_admin") == 1,
                        createdAtMillis = rs.getLong("created_at"),
                        earlyUnlockNotes = rs.getInt("early_unlock_notes") == 1,
                        earlyUnlockReplies = rs.getInt("early_unlock_replies") == 1,
                        notifyOnReply = rs.getInt("notify_on_reply") == 1,
                    )
                }
            }
        }
    }

    fun createUserAdmin(currentUser: UserInfoDto, req: CreateUserRequest): CreatedAccountCredentialDto {
        requireAdmin(currentUser)
        val displayName = req.displayName.trim()
        if (displayName.isEmpty() || displayName.length > 40) {
            throw ApiException(HttpStatusCode.BadRequest, "이름은 1자 이상 40자 이하로 적어 주세요.")
        }

        return db.inTransaction { conn ->
            insertUnpredictableUser(conn, displayName, req.isAdmin, req.addAsRecipient)
        }
    }

    fun bulkCreateUsersAdmin(currentUser: UserInfoDto, req: BulkCreateUsersRequest): BulkCreateUsersResponse {
        requireAdmin(currentUser)
        if (req.rawLinesText.length > 65_536) {
            throw ApiException(HttpStatusCode.BadRequest, "목록 파일 크기가 너무 커요.")
        }
        val rawLines = req.rawLinesText.lines()
        val seenInBatch = LinkedHashSet<String>()
        val names = mutableListOf<String>()
        var skipped = 0
        for (raw in rawLines) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                if (raw.isNotBlank()) skipped++
                continue
            }
            if (trimmed.length > 40) {
                skipped++
                continue
            }
            if (!seenInBatch.add(trimmed)) {
                skipped++
                continue
            }
            names.add(trimmed)
        }
        if (names.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "추가할 이름이 없어요.")
        }
        if (names.size > 200) {
            throw ApiException(HttpStatusCode.BadRequest, "한 번에 최대 200명까지만 만들 수 있어요.")
        }

        return db.inTransaction { conn ->
            val existingNames = HashSet<String>()
            conn.prepareStatement("SELECT display_name FROM users").use { ps ->
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        existingNames.add(rs.getString("display_name"))
                    }
                }
            }

            val created = mutableListOf<CreatedAccountCredentialDto>()
            for (name in names) {
                if (name in existingNames) {
                    skipped++
                    continue
                }
                existingNames.add(name)
                created.add(insertUnpredictableUser(conn, name, req.isAdmin, req.addAsRecipient))
            }
            BulkCreateUsersResponse(created = created, skippedCount = skipped)
        }
    }

    fun resetUserPasswordAdmin(
        currentUser: UserInfoDto,
        currentRawToken: String,
        targetUserId: String,
    ): CreatedAccountCredentialDto {
        requireAdmin(currentUser)
        val cleanTargetId = targetUserId.trim()
        if (cleanTargetId.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "초기화할 계정을 골라 주세요.")
        }

        val currentTokenHash = Security.sha256Base64(currentRawToken)
        return db.inTransaction { conn ->
            data class TargetRow(
                val id: String,
                val loginId: String,
                val displayName: String,
                val isAdmin: Boolean,
            )

            val target = conn.prepareStatement(
                "SELECT id, login_id, display_name, is_admin FROM users WHERE id = ?",
            ).use { ps ->
                ps.setString(1, cleanTargetId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else TargetRow(
                        id = rs.getString("id"),
                        loginId = rs.getString("login_id"),
                        displayName = rs.getString("display_name"),
                        isAdmin = rs.getInt("is_admin") == 1,
                    )
                }
            } ?: throw ApiException(HttpStatusCode.NotFound, "초기화할 계정을 찾지 못했어요.")

            val newPassword = Security.generatePassword()
            val newSalt = Security.generateSalt()
            val newHash = Security.hashPassword(newPassword, newSalt)
            val mustChangePassword = if (target.isAdmin) 0 else 1

            conn.prepareStatement(
                "UPDATE users SET password_hash = ?, password_salt = ?, must_change_password = ? WHERE id = ?",
            ).use { ps ->
                ps.setString(1, newHash)
                ps.setString(2, newSalt)
                ps.setInt(3, mustChangePassword)
                ps.setString(4, target.id)
                ps.executeUpdate()
            }

            if (target.id == currentUser.id) {
                conn.prepareStatement(
                    "DELETE FROM sessions WHERE user_id = ? AND token_hash != ?",
                ).use { ps ->
                    ps.setString(1, target.id)
                    ps.setString(2, currentTokenHash)
                    ps.executeUpdate()
                }
            } else {
                conn.prepareStatement("DELETE FROM sessions WHERE user_id = ?").use { ps ->
                    ps.setString(1, target.id)
                    ps.executeUpdate()
                }
            }

            rateLimiter.clearLoginIdFailures(target.loginId)

            CreatedAccountCredentialDto(
                userId = target.id,
                displayName = target.displayName,
                loginId = target.loginId,
                password = newPassword,
                isAdmin = target.isAdmin,
            )
        }
    }

    fun listNotesAdmin(currentUser: UserInfoDto): List<AdminNoteDto> {
        requireAdmin(currentUser)
        return db.withConnection { conn ->
            val list = mutableListOf<AdminNoteDto>()
            conn.prepareStatement(
                """
                SELECT n.id, n.recipient_id, ru.display_name AS recipient_name,
                       CASE WHEN n.is_anonymous = 1 THEN NULL ELSE au.login_id END AS author_login_id,
                       CASE WHEN n.is_anonymous = 1 THEN NULL ELSE au.display_name END AS author_name,
                       n.is_anonymous, n.content, n.paper_design, n.font,
                       n.moderation_status, n.moderation_reason, n.updated_at
                FROM notes n
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users ru ON ru.id = r.user_id
                JOIN users au ON au.id = n.author_user_id
                ORDER BY n.updated_at DESC
                """.trimIndent(),
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        val content = rs.getString("content")
                        val preview = if (content.length > 60) content.take(60) + "..." else content
                        val isAnonymous = rs.getInt("is_anonymous") == 1
                        list.add(
                            AdminNoteDto(
                                id = rs.getString("id"),
                                recipientId = rs.getString("recipient_id"),
                                recipientName = rs.getString("recipient_name"),
                                authorLoginId = if (isAnonymous) null else rs.getString("author_login_id"),
                                authorDisplayName = if (isAnonymous) null else rs.getString("author_name"),
                                isAnonymous = isAnonymous,
                                contentPreview = preview,
                                paperDesign = parsePaperDesign(rs.getString("paper_design")),
                                font = parseHandwritingFont(rs.getString("font")),
                                updatedAtMillis = rs.getLong("updated_at"),
                                isReply = false,
                                parentNoteId = null,
                                moderationStatus = rs.getString("moderation_status"),
                                moderationReason = rs.getString("moderation_reason"),
                            ),
                        )
                    }
                }
            }

            conn.prepareStatement(
                """
                SELECT rep.id, n.id AS parent_note_id, n.recipient_id, ru.display_name AS recipient_name,
                       CASE WHEN n.is_anonymous = 1 THEN NULL ELSE au.login_id END AS author_login_id,
                       CASE WHEN n.is_anonymous = 1 THEN NULL ELSE au.display_name END AS author_name,
                       n.is_anonymous, rep.content, rep.paper_design, rep.font,
                       rep.moderation_status, rep.moderation_reason, rep.updated_at
                FROM replies rep
                JOIN notes n ON n.id = rep.note_id
                JOIN recipients r ON r.id = n.recipient_id
                JOIN users ru ON ru.id = r.user_id
                JOIN users au ON au.id = n.author_user_id
                ORDER BY rep.updated_at DESC
                """.trimIndent(),
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        val content = rs.getString("content")
                        val preview = if (content.length > 60) content.take(60) + "..." else content
                        val isAnonymous = rs.getInt("is_anonymous") == 1
                        list.add(
                            AdminNoteDto(
                                id = rs.getString("id"),
                                recipientId = rs.getString("recipient_id"),
                                recipientName = rs.getString("recipient_name"),
                                authorLoginId = if (isAnonymous) null else rs.getString("author_login_id"),
                                authorDisplayName = if (isAnonymous) null else rs.getString("author_name"),
                                isAnonymous = isAnonymous,
                                contentPreview = preview,
                                paperDesign = parsePaperDesign(rs.getString("paper_design")),
                                font = parseHandwritingFont(rs.getString("font")),
                                updatedAtMillis = rs.getLong("updated_at"),
                                isReply = true,
                                parentNoteId = rs.getString("parent_note_id"),
                                moderationStatus = rs.getString("moderation_status"),
                                moderationReason = rs.getString("moderation_reason"),
                            ),
                        )
                    }
                }
            }

            list.sortedByDescending { it.updatedAtMillis }
        }
    }

    fun deleteNoteAdmin(currentUser: UserInfoDto, noteId: String) {
        requireAdmin(currentUser)
        db.inTransaction { conn ->
            val deleted = conn.prepareStatement("DELETE FROM notes WHERE id = ?").use { ps ->
                ps.setString(1, noteId)
                ps.executeUpdate()
            }
            if (deleted == 0) {
                throw ApiException(HttpStatusCode.NotFound, "삭제할 편지를 찾지 못했어요.")
            }
        }
    }

    fun deleteReplyAdmin(currentUser: UserInfoDto, replyId: String) {
        requireAdmin(currentUser)
        db.inTransaction { conn ->
            val deleted = conn.prepareStatement("DELETE FROM replies WHERE id = ?").use { ps ->
                ps.setString(1, replyId)
                ps.executeUpdate()
            }
            if (deleted == 0) {
                throw ApiException(HttpStatusCode.NotFound, "삭제할 답장을 찾지 못했어요.")
            }
        }
    }

    fun approveModeratedItemAdmin(currentUser: UserInfoDto, isReply: Boolean, id: String) {
        requireAdmin(currentUser)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "대상을 찾지 못했어요.")
        }
        val now = timeService.nowEpochMillis()
        var pendingReplyNotification: Triple<String, String, String>? = null
        db.inTransaction { conn ->
            val table = if (isReply) "replies" else "notes"
            val updated = conn.prepareStatement(
                "UPDATE $table SET moderation_status = 'APPROVED', moderation_reason = NULL, moderated_at = ? WHERE id = ?",
            ).use { ps ->
                ps.setLong(1, now)
                ps.setString(2, cleanId)
                ps.executeUpdate()
            }
            if (updated == 0) {
                throw ApiException(HttpStatusCode.NotFound, "대상을 찾지 못했어요.")
            }
            if (isReply) {
                conn.prepareStatement(
                    """
                    SELECT n.id AS note_id, n.author_user_id AS note_author_id,
                           rep.author_user_id AS reply_author_id, repu.display_name AS reply_author_name,
                           au.early_unlock_replies, au.notify_on_reply
                    FROM replies rep
                    JOIN notes n ON n.id = rep.note_id
                    JOIN users au ON au.id = n.author_user_id
                    JOIN users repu ON repu.id = rep.author_user_id
                    WHERE rep.id = ?
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, cleanId)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) {
                            val noteAuthorId = rs.getString("note_author_id")
                            val replyAuthorId = rs.getString("reply_author_id")
                            val shouldNotify = rs.getInt("early_unlock_replies") == 1 &&
                                rs.getInt("notify_on_reply") == 1 &&
                                noteAuthorId != replyAuthorId
                            if (shouldNotify) {
                                pendingReplyNotification = Triple(
                                    noteAuthorId,
                                    rs.getString("note_id"),
                                    rs.getString("reply_author_name"),
                                )
                            }
                        }
                    }
                }
            }
        }
        val notif = pendingReplyNotification
        if (notif != null) {
            upsertReplyNotification(
                userId = notif.first,
                noteId = notif.second,
                replyId = cleanId,
                senderDisplayName = notif.third,
            )
        }
    }

    fun runModerationNowAdmin(currentUser: UserInfoDto): ModerationRunResultDto {
        requireAdmin(currentUser)
        return moderationRunner.moderatePendingItems()
    }

    fun getModerationSettingsAdmin(currentUser: UserInfoDto): AdminModerationSettingsDto {
        requireAdmin(currentUser)
        return db.withConnection { conn ->
            readModerationSettingsDto(conn)
        }
    }

    fun updateModerationSettingsAdmin(
        currentUser: UserInfoDto,
        req: UpdateModerationSettingsRequest,
    ): AdminModerationSettingsDto {
        requireAdmin(currentUser)
        val cleanModel = req.model.trim()
        if (cleanModel.isEmpty() || !GEMINI_MODEL_REGEX.matches(cleanModel)) {
            throw ApiException(HttpStatusCode.BadRequest, "올바른 모델 이름을 입력해 주세요.")
        }

        val rawApiKey = req.apiKey?.trim()?.takeIf { it.isNotEmpty() }
        val newApiKey = if (!req.clearApiKey && rawApiKey != null) {
            if (rawApiKey.length > 256 || rawApiKey.any { it.isWhitespace() || it.isISOControl() }) {
                throw ApiException(HttpStatusCode.BadRequest, "올바른 API 키를 입력해 주세요.")
            }
            rawApiKey
        } else {
            null
        }

        val now = timeService.nowEpochMillis()
        return db.inTransaction { conn ->
            when {
                req.clearApiKey -> {
                    conn.prepareStatement(
                        "UPDATE server_settings SET gemini_api_key = NULL, gemini_model = ?, updated_at = ? WHERE singleton_key = 1",
                    ).use { ps ->
                        ps.setString(1, cleanModel)
                        ps.setLong(2, now)
                        ps.executeUpdate()
                    }
                }
                newApiKey != null -> {
                    conn.prepareStatement(
                        "UPDATE server_settings SET gemini_api_key = ?, gemini_model = ?, updated_at = ? WHERE singleton_key = 1",
                    ).use { ps ->
                        ps.setString(1, newApiKey)
                        ps.setString(2, cleanModel)
                        ps.setLong(3, now)
                        ps.executeUpdate()
                    }
                }
                else -> {
                    conn.prepareStatement(
                        "UPDATE server_settings SET gemini_model = ?, updated_at = ? WHERE singleton_key = 1",
                    ).use { ps ->
                        ps.setString(1, cleanModel)
                        ps.setLong(2, now)
                        ps.executeUpdate()
                    }
                }
            }
            readModerationSettingsDto(conn)
        }
    }

    fun updateWritingLock(currentUser: UserInfoDto, req: UpdateWritingLockRequest): ServerStatusDto {
        requireAdmin(currentUser)
        return db.inTransaction { conn ->
            conn.prepareStatement(
                "UPDATE server_settings SET is_writing_locked = ?, updated_at = ? WHERE singleton_key = 1",
            ).use { ps ->
                ps.setInt(1, if (req.locked) 1 else 0)
                ps.setLong(2, timeService.nowEpochMillis())
                ps.executeUpdate()
            }
            buildStatusDto(readSettings(conn))
        }
    }

    fun updateTimezoneOffset(currentUser: UserInfoDto, req: UpdateTimezoneOffsetRequest): ServerStatusDto {
        requireAdmin(currentUser)
        if (req.offsetMinutes !in -720..840) {
            throw ApiException(HttpStatusCode.BadRequest, "오프셋은 -720분부터 +840분 사이로 입력해 주세요.")
        }
        return db.inTransaction { conn ->
            conn.prepareStatement(
                "UPDATE server_settings SET offset_minutes = ?, updated_at = ? WHERE singleton_key = 1",
            ).use { ps ->
                ps.setInt(1, req.offsetMinutes)
                ps.setLong(2, timeService.nowEpochMillis())
                ps.executeUpdate()
            }
            buildStatusDto(readSettings(conn))
        }
    }

    // --- Helpers ---

    private fun insertUnpredictableUser(
        conn: Connection,
        displayName: String,
        isAdmin: Boolean,
        addAsRecipient: Boolean,
    ): CreatedAccountCredentialDto {
        val userId = db.allocateGlobalId(conn, "user")
        val loginId = generateUniqueLoginId(conn)
        val password = Security.generatePassword()
        val salt = Security.generateSalt()
        val hash = Security.hashPassword(password, salt)
        val now = timeService.nowEpochMillis()
        val mustChangePassword = if (isAdmin) 0 else 1

        conn.prepareStatement(
            """
            INSERT INTO users (id, login_id, display_name, password_hash, password_salt, is_admin, must_change_password, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, userId)
            ps.setString(2, loginId)
            ps.setString(3, displayName)
            ps.setString(4, hash)
            ps.setString(5, salt)
            ps.setInt(6, if (isAdmin) 1 else 0)
            ps.setInt(7, mustChangePassword)
            ps.setLong(8, now)
            ps.executeUpdate()
        }

        if (addAsRecipient) {
            val recipientId = db.allocateGlobalId(conn, "recipient")
            conn.prepareStatement("INSERT INTO recipients (id, user_id, created_at) VALUES (?, ?, ?)").use { ps ->
                ps.setString(1, recipientId)
                ps.setString(2, userId)
                ps.setLong(3, now)
                ps.executeUpdate()
            }
        }

        return CreatedAccountCredentialDto(
            userId = userId,
            displayName = displayName,
            loginId = loginId,
            password = password,
            isAdmin = isAdmin,
        )
    }

    private fun generateUniqueLoginId(conn: Connection): String {
        while (true) {
            val candidate = Security.generateLoginId()
            val exists = conn.prepareStatement("SELECT 1 FROM users WHERE login_id = ?").use { ps ->
                ps.setString(1, candidate)
                ps.executeQuery().use { rs -> rs.next() }
            }
            if (!exists) return candidate
        }
    }

    private fun toUserInfoDto(
        id: String,
        loginId: String,
        displayName: String,
        isAdmin: Boolean,
        mustChangePassword: Boolean,
        earlyUnlockNotes: Boolean = false,
        earlyUnlockReplies: Boolean = false,
        notifyOnReply: Boolean = false,
    ): UserInfoDto {
        return UserInfoDto(
            id = id,
            loginId = loginId,
            displayName = displayName,
            isAdmin = isAdmin,
            mustChangePassword = mustChangePassword,
            bgmVideoId = bgmConfig.resolveBgmVideoId(displayName),
            earlyUnlockNotes = earlyUnlockNotes,
            earlyUnlockReplies = earlyUnlockReplies,
            notifyOnReply = notifyOnReply,
        )
    }

    private fun upsertReplyNotification(
        userId: String,
        noteId: String,
        replyId: String,
        senderDisplayName: String,
    ) {
        val now = timeService.nowEpochMillis()
        db.inTransaction { conn ->
            val existingId = conn.prepareStatement(
                "SELECT id FROM reply_notifications WHERE reply_id = ?",
            ).use { ps ->
                ps.setString(1, replyId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString("id") else null }
            }
            if (existingId != null) {
                conn.prepareStatement(
                    """
                    UPDATE reply_notifications
                    SET sender_display_name = ?, created_at = ?, read_at = NULL
                    WHERE id = ?
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, senderDisplayName)
                    ps.setLong(2, now)
                    ps.setString(3, existingId)
                    ps.executeUpdate()
                }
            } else {
                val notifId = db.allocateGlobalId(conn, "notification")
                conn.prepareStatement(
                    """
                    INSERT INTO reply_notifications (id, user_id, note_id, reply_id, sender_display_name, created_at, read_at)
                    VALUES (?, ?, ?, ?, ?, ?, NULL)
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, notifId)
                    ps.setString(2, userId)
                    ps.setString(3, noteId)
                    ps.setString(4, replyId)
                    ps.setString(5, senderDisplayName)
                    ps.setLong(6, now)
                    ps.executeUpdate()
                }
            }
        }
    }

    private fun readModerationSettingsDto(conn: Connection): AdminModerationSettingsDto {
        val (dbKey, dbModel) = conn.prepareStatement(
            "SELECT gemini_api_key, gemini_model FROM server_settings WHERE singleton_key = 1",
        ).use { ps ->
            ps.executeQuery().use { rs ->
                if (!rs.next()) error("server_settings missing")
                rs.getString("gemini_api_key")?.takeIf { it.isNotBlank() } to
                    rs.getString("gemini_model")?.takeIf { it.isNotBlank() }
            }
        }
        val envKey = GeminiModerationEvaluator.resolveEnvApiKey()
        val effectiveKey = dbKey ?: envKey
        val effectiveModel = dbModel ?: GeminiModerationEvaluator.resolveEnvModel()
        return AdminModerationSettingsDto(
            hasApiKey = effectiveKey != null,
            hasDbApiKey = dbKey != null,
            maskedApiKey = effectiveKey?.let(::maskApiKey),
            usingEnvFallback = dbKey == null && envKey != null,
            model = effectiveModel,
        )
    }

    private fun maskApiKey(raw: String): String {
        return if (raw.length >= 10) "${raw.take(4)}...${raw.takeLast(4)}" else "••••"
    }

    private fun readSettings(conn: Connection): SettingsRow {
        return conn.prepareStatement(
            "SELECT id, offset_minutes, is_writing_locked FROM server_settings WHERE singleton_key = 1",
        ).use { ps ->
            ps.executeQuery().use { rs ->
                if (!rs.next()) error("server_settings missing")
                SettingsRow(
                    id = rs.getString("id"),
                    offsetMinutes = rs.getInt("offset_minutes"),
                    isWritingLocked = rs.getInt("is_writing_locked") == 1,
                )
            }
        }
    }

    private fun buildStatusDto(settings: SettingsRow): ServerStatusDto {
        return ServerStatusDto(
            settingsId = settings.id,
            serverEpochMillis = timeService.nowEpochMillis(),
            unlockEpochMillis = timeService.unlockEpochMillis(settings.offsetMinutes),
            replyUnlockEpochMillis = timeService.replyUnlockEpochMillis(settings.offsetMinutes),
            offsetMinutes = settings.offsetMinutes,
            isUnlocked = timeService.isUnlocked(settings.offsetMinutes),
            isReplyUnlocked = timeService.isReplyUnlocked(settings.offsetMinutes),
            isWritingLocked = settings.isWritingLocked,
            defaultBgmVideoId = BgmConfig.DEFAULT_BGM_VIDEO_ID,
        )
    }

    private fun readVisibleReply(
        rs: java.sql.ResultSet,
        noteId: String,
        currentUserId: String,
        replyUnlocked: Boolean,
    ): ReplyDto? {
        val replyId = rs.getString("reply_id") ?: return null
        val replyAuthorUserId = rs.getString("reply_author_user_id") ?: return null
        val isMine = replyAuthorUserId == currentUserId
        val moderationStatus = rs.getString("reply_moderation_status")
        if (moderationStatus == ModerationRunner.STATUS_FLAGGED && !isMine) return null
        if (!replyUnlocked && !isMine) return null
        return ReplyDto(
            id = replyId,
            noteId = noteId,
            authorDisplayName = rs.getString("reply_author_name"),
            isMine = isMine,
            content = rs.getString("reply_content"),
            paperDesign = parsePaperDesign(rs.getString("reply_paper_design")),
            font = parseHandwritingFont(rs.getString("reply_font")),
            createdAtMillis = rs.getLong("reply_created_at"),
            updatedAtMillis = rs.getLong("reply_updated_at"),
        )
    }

    private fun isNotesUnlockedForRecipient(
        user: UserInfoDto,
        recipientUserId: String,
        settings: SettingsRow,
    ): Boolean {
        return timeService.isUnlocked(settings.offsetMinutes) ||
            (user.earlyUnlockNotes && recipientUserId == user.id)
    }

    private fun isRepliesUnlockedFor(user: UserInfoDto, settings: SettingsRow): Boolean {
        return timeService.isReplyUnlocked(settings.offsetMinutes) || user.earlyUnlockReplies
    }

    private fun ensureWritable(settings: SettingsRow, currentUser: UserInfoDto, recipientUserId: String) {
        if (settings.isWritingLocked) {
            throw ApiException(HttpStatusCode.Locked, "지금은 편지 작성이 잠겨 있어요.")
        }
        if (timeService.isUnlocked(settings.offsetMinutes)) {
            throw ApiException(HttpStatusCode.Forbidden, "성탄절이 되어 더는 작성하거나 수정할 수 없어요.")
        }
        if (currentUser.earlyUnlockNotes && recipientUserId == currentUser.id) {
            throw ApiException(HttpStatusCode.Forbidden, "조기 개방된 본인의 롤링 페이퍼에는 더는 편지를 작성하거나 수정할 수 없어요.")
        }
    }

    private fun ensureReplyWritable(settings: SettingsRow, currentUser: UserInfoDto, recipientUserId: String) {
        if (settings.isWritingLocked) {
            throw ApiException(HttpStatusCode.Locked, "지금은 답장 작성이 잠겨 있어요.")
        }
        if (!isNotesUnlockedForRecipient(currentUser, recipientUserId, settings)) {
            throw ApiException(HttpStatusCode.Forbidden, "롤링 페이퍼가 공개된 뒤에 답장할 수 있어요.")
        }
        if (timeService.isReplyUnlocked(settings.offsetMinutes)) {
            throw ApiException(HttpStatusCode.Forbidden, "새해 자정이 지나 더는 답장을 작성하거나 수정할 수 없어요.")
        }
        if (currentUser.earlyUnlockReplies) {
            throw ApiException(HttpStatusCode.Forbidden, "답장이 조기 개방되어 더는 답장을 작성하거나 수정할 수 없어요.")
        }
    }

    private fun validateNoteContent(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest, "내용을 입력해 주세요.")
        }
        if (trimmed.length > 2000) {
            throw ApiException(HttpStatusCode.BadRequest, "2000자 이내로 적어 주세요.")
        }
        return trimmed
    }

    private fun requireAdmin(user: UserInfoDto) {
        if (!user.isAdmin) {
            throw ApiException(HttpStatusCode.Forbidden, "관리자만 이용할 수 있어요.")
        }
    }

    private fun parsePaperDesign(raw: String): PaperDesign {
        return PaperDesign.entries.firstOrNull { it.name == raw } ?: PaperDesign.SNOWY_NIGHT
    }

    private fun parseHandwritingFont(raw: String): HandwritingFont {
        return HandwritingFont.entries.firstOrNull { it.name == raw } ?: HandwritingFont.GOM_SIN
    }
}
