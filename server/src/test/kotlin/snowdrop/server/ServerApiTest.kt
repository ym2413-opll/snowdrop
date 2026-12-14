package snowdrop.server

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import snowdrop.shared.model.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.*

class ServerApiTest {

    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = current
    }

    @Test
    fun `account-based recipients, BGM mapping, password change, and security controls`() = testApplication {
        // 2026-12-24 23:30 UTC == 2026-12-25 08:30 KST (+09:00), 30 minutes before unlock
        val clock = MutableClock(Instant.parse("2026-12-24T23:30:00Z"))
        val db = Database("jdbc:sqlite::memory:")
        val timeService = ServerTimeService(clock)
        val bgmConfig = loadTestBgmConfig()
        val rateLimiter = LoginRateLimiter(
            maxIpAttemptsPerMinute = 50,
            maxLoginIdFailuresPerWindow = 4,
        )
        val service = SnowdropService(db, timeService, bgmConfig, rateLimiter)
        val adminCreds = service.ensureInitialAdmin(
            configuredLoginId = null,
            configuredPassword = null,
            credentialOutputFile = null,
        )!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        // 1. Public signup does not exist
        val signupRes = client.post("/api/auth/signup")
        assertEquals(HttpStatusCode.NotFound, signupRes.status)

        // 2. Security headers & default BGM on /api/status
        val statusRes = client.get("/api/status")
        assertEquals(HttpStatusCode.OK, statusRes.status)
        assertEquals("nosniff", statusRes.headers["X-Content-Type-Options"])
        assertEquals("DENY", statusRes.headers["X-Frame-Options"])
        assertEquals("no-referrer", statusRes.headers["Referrer-Policy"])
        assertTrue(statusRes.headers["Content-Security-Policy"].orEmpty().contains("default-src 'self'"))

        val statusBefore: ServerStatusDto = statusRes.body()
        assertFalse(statusBefore.isUnlocked)
        assertEquals(BgmConfig.DEFAULT_BGM_VIDEO_ID, statusBefore.defaultBgmVideoId)

        // 3. Admin login issues HttpOnly + SameSite=Strict cookie & stores hashed token in DB
        val adminLoginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }
        assertEquals(HttpStatusCode.OK, adminLoginRes.status)
        val setCookieHeader = adminLoginRes.headers.getAll(HttpHeaders.SetCookie)?.joinToString(";") ?: ""
        assertTrue(setCookieHeader.contains("snowdrop_session="))
        assertTrue(setCookieHeader.contains("HttpOnly", ignoreCase = true))
        assertTrue(setCookieHeader.contains("SameSite=Strict", ignoreCase = true))

        val adminLogin: LoginResponse = adminLoginRes.body()
        val adminToken = adminLoginRes.sessionCookieToken()
        assertFalse(adminLoginRes.bodyAsText().contains(adminToken))
        assertTrue(adminLogin.user.isAdmin)
        assertFalse(adminLogin.user.mustChangePassword)

        // Verify raw token is NOT stored in sessions table
        val rawStoredCount = db.withConnection { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM sessions WHERE token_hash = ?").use { ps ->
                ps.setString(1, adminToken)
                ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
        }
        assertEquals(0, rawStoredCount)

        // 4. Bulk create users: 심지섭 (in ba.txt), 보라, 지훈; trailing duplicate '심지섭' must be ignored
        val bulkRes: BulkCreateUsersResponse = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(
                BulkCreateUsersRequest(
                    rawLinesText = "# 명단\n\n심지섭\n보라\n지훈\n심지섭\n",
                    isAdmin = false,
                    addAsRecipient = false,
                ),
            )
        }.body()
        assertEquals(3, bulkRes.created.size)
        assertEquals(2, bulkRes.skippedCount) // "# 명단" + trailing duplicate "심지섭"
        val jiseop = bulkRes.created[0]
        val bora = bulkRes.created[1]
        val jihoon = bulkRes.created[2]

        // Trailing duplicates against existing DB users are also ignored
        val dupBulkRes: BulkCreateUsersResponse = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(
                BulkCreateUsersRequest(
                    rawLinesText = "보라\n민수\n",
                    isAdmin = false,
                    addAsRecipient = false,
                ),
            )
        }.body()
        assertEquals(1, dupBulkRes.created.size)
        assertEquals("민수", dupBulkRes.created[0].displayName)
        assertEquals(1, dupBulkRes.skippedCount)

        // Font static resource returns long-term Cache-Control
        val fontRes = client.get("/fonts/NanumYeBbeunMinGyeongCe.ttf")
        assertEquals(HttpStatusCode.OK, fontRes.status)
        assertTrue(fontRes.headers[HttpHeaders.CacheControl].orEmpty().contains("immutable"))

        // Exceeding 200 names in bulk is rejected
        val hugeNames = (1..205).joinToString("\n") { "사용자$it" }
        val hugeBulkRes = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(BulkCreateUsersRequest(rawLinesText = hugeNames))
        }
        assertEquals(HttpStatusCode.BadRequest, hugeBulkRes.status)

        // 5. Account-based recipient registration (register 심지섭 by userId)
        val recipient: RecipientDto = client.post("/api/admin/recipients") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateRecipientRequest(userId = jiseop.userId))
        }.body()
        assertEquals("심지섭", recipient.name)
        assertEquals(jiseop.userId, recipient.userId)

        // Duplicate recipient for same userId returns 409 Conflict
        val dupRecipientRes = client.post("/api/admin/recipients") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateRecipientRequest(userId = jiseop.userId))
        }
        assertEquals(HttpStatusCode.Conflict, dupRecipientRes.status)

        // 6. BGM routing + mustChangePassword on first login for general users
        val jiseopLoginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(jiseop.loginId, jiseop.password))
        }
        val jiseopLogin: LoginResponse = jiseopLoginRes.body()
        val jiseopToken = jiseopLoginRes.sessionCookieToken()
        assertEquals(BgmConfig.BA_BGM_VIDEO_ID, jiseopLogin.user.bgmVideoId)
        assertTrue(jiseopLogin.user.mustChangePassword)
        client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = jiseop.password, newPassword = "JiseopCustom!2026"))
        }

        val boraLoginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, bora.password))
        }
        val boraLogin: LoginResponse = boraLoginRes.body()
        val boraFirstToken = boraLoginRes.sessionCookieToken()
        assertEquals(BgmConfig.DEFAULT_BGM_VIDEO_ID, boraLogin.user.bgmVideoId)
        assertTrue(boraLogin.user.mustChangePassword)

        // Bora changes her password after first login
        val newBoraPassword = "NewSnowdrop!2026"
        val changedUser: UserInfoDto = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer $boraFirstToken")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = bora.password, newPassword = newBoraPassword))
        }.body()
        assertFalse(changedUser.mustChangePassword)

        // Old password fails, new password succeeds
        val oldPwRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, bora.password))
        }
        assertEquals(HttpStatusCode.Unauthorized, oldPwRes.status)

        val boraReloginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, newBoraPassword))
        }
        val boraRelogin: LoginResponse = boraReloginRes.body()
        val boraReloginToken = boraReloginRes.sessionCookieToken()
        assertFalse(boraRelogin.user.mustChangePassword)

        // 7. Rolling paper creation, access rules, writing lock, admin delete, timezone shift
        val jihoonToken = loginAndChangePassword(client, jihoon.loginId, jihoon.password, "JihoonCustom!2026")

        val boraNote: NoteDto = client.post("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $boraReloginToken")
            contentType(ContentType.Application.Json)
            setBody(
                CreateOrUpdateNoteRequest(
                    content = "지섭아 메리 크리스마스!",
                    isAnonymous = true,
                    paperDesign = PaperDesign.WARM_CREAM,
                    font = HandwritingFont.YE_BBEUN_MIN_GYEONG,
                ),
            )
        }.body()
        assertTrue(boraNote.isAnonymous)
        assertNull(boraNote.authorDisplayName)

        val jihoonNote: NoteDto = client.post("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $jihoonToken")
            contentType(ContentType.Application.Json)
            setBody(
                CreateOrUpdateNoteRequest(
                    content = "성탄절에 보자!",
                    isAnonymous = false,
                    paperDesign = PaperDesign.PINE_GREEN,
                    font = HandwritingFont.GOM_SIN,
                ),
            )
        }.body()

        // Before Christmas: Bora sees only Bora's note, and /api/recipients masks total noteCount (0)
        val recipientsBefore: List<RecipientDto> = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $boraReloginToken")
        }.body()
        assertEquals(0, recipientsBefore.first { it.id == recipient.id }.noteCount)
        assertEquals(1, recipientsBefore.first { it.id == recipient.id }.myNoteCount)

        val boraViewBefore: List<NoteDto> = client.get("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $boraReloginToken")
        }.body()
        assertEquals(1, boraViewBefore.size)
        assertEquals(boraNote.id, boraViewBefore[0].id)

        // Writing lock returns 423 Locked
        client.put("/api/admin/settings/writing-lock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateWritingLockRequest(locked = true))
        }
        val lockedWrite = client.post("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $boraReloginToken")
            contentType(ContentType.Application.Json)
            setBody(
                CreateOrUpdateNoteRequest(
                    content = "잠금 테스트",
                    isAnonymous = false,
                    paperDesign = PaperDesign.SNOWY_NIGHT,
                    font = HandwritingFont.YE_BBEUN_MIN_GYEONG,
                ),
            )
        }
        assertEquals(HttpStatusCode.Locked, lockedWrite.status)

        // Admin cannot see author of anonymous rolling paper
        val adminNotes: List<AdminNoteDto> = client.get("/api/admin/notes") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body()
        assertEquals(2, adminNotes.size)
        val adminAnonView = adminNotes.first { it.id == boraNote.id }
        assertTrue(adminAnonView.isAnonymous)
        assertNull(adminAnonView.authorLoginId)
        assertNull(adminAnonView.authorDisplayName)
        val adminNamedView = adminNotes.first { it.id == jihoonNote.id }
        assertFalse(adminNamedView.isAnonymous)
        assertEquals("지훈", adminNamedView.authorDisplayName)
        assertEquals(jihoon.loginId, adminNamedView.authorLoginId)

        // Unlock & delete specific note as admin
        client.put("/api/admin/settings/writing-lock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateWritingLockRequest(locked = false))
        }
        val delNoteRes = client.delete("/api/admin/notes/${jihoonNote.id}") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.NoContent, delNoteRes.status)

        // Shift timezone offset so 2026-12-24 23:30 UTC becomes unlocked (+10:00)
        val shiftedStatus: ServerStatusDto = client.put("/api/admin/settings/timezone-offset") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateTimezoneOffsetRequest(offsetMinutes = 600))
        }.body()
        assertTrue(shiftedStatus.isUnlocked)

        // After Christmas: Jiseop sees Bora's anonymous note without author name, and noteCount is revealed
        val recipientsAfter: List<RecipientDto> = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
        }.body()
        assertEquals(1, recipientsAfter.first { it.id == recipient.id }.noteCount)

        val jiseopViewAfter: List<NoteDto> = client.get("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
        }.body()
        assertEquals(1, jiseopViewAfter.size)
        assertNull(jiseopViewAfter[0].authorDisplayName)

        // 8. Rate limiter blocks repeated wrong password attempts (429 Too Many Requests)
        repeat(4) {
            val res = client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(bora.loginId, "wrong-password-$it"))
            }
            assertEquals(HttpStatusCode.Unauthorized, res.status)
        }
        val throttled = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, "wrong-password-final"))
        }
        assertEquals(HttpStatusCode.TooManyRequests, throttled.status)

        db.close()
    }

    @Test
    fun `ba list matches cohort-prefixed display names via BgmConfig and login`() = testApplication {
        val bgmConfig = loadTestBgmConfig()

        assertEquals(BgmConfig.BA_BGM_VIDEO_ID, bgmConfig.resolveBgmVideoId("심지섭"))
        assertEquals(BgmConfig.BA_BGM_VIDEO_ID, bgmConfig.resolveBgmVideoId("28기 심지섭"))
        assertEquals(BgmConfig.DEFAULT_BGM_VIDEO_ID, bgmConfig.resolveBgmVideoId("28기 보라"))

        val db = Database("jdbc:sqlite::memory:")
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(MutableClock(Instant.parse("2026-12-24T23:30:00Z"))),
            bgmConfig = bgmConfig,
        )
        val adminCreds = service.ensureInitialAdmin(
            configuredLoginId = null,
            configuredPassword = null,
            credentialOutputFile = null,
        )!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminLoginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }
        val adminToken = adminLoginRes.sessionCookieToken()

        val bulkRes: BulkCreateUsersResponse = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(
                BulkCreateUsersRequest(
                    rawLinesText = "28기 정윤원\n28기 보라\n",
                    isAdmin = false,
                    addAsRecipient = false,
                ),
            )
        }.body()
        assertEquals(2, bulkRes.created.size)

        val yoonwon = bulkRes.created[0]
        val bora = bulkRes.created[1]

        val yoonwonLogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(yoonwon.loginId, yoonwon.password))
        }.body()
        assertEquals(BgmConfig.BA_BGM_VIDEO_ID, yoonwonLogin.user.bgmVideoId)

        val boraLogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, bora.password))
        }.body()
        assertEquals(BgmConfig.DEFAULT_BGM_VIDEO_ID, boraLogin.user.bgmVideoId)

        db.close()
    }

    @Test
    fun `replies work for anonymous notes until Jan 1 midnight and unlock afterwards`() = testApplication {
        // Start before Dec 25 09:00 KST (2026-12-24 23:30 UTC == 2026-12-25 08:30 KST)
        val clock = MutableClock(Instant.parse("2026-12-24T23:30:00Z"))
        val db = Database("jdbc:sqlite::memory:")
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(clock),
            bgmConfig = loadTestBgmConfig(),
        )
        val adminCreds = service.ensureInitialAdmin(
            configuredLoginId = null,
            configuredPassword = null,
            credentialOutputFile = null,
        )!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        val createdUsers = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(BulkCreateUsersRequest(rawLinesText = "지섭\n보라\n지훈\n", isAdmin = false, addAsRecipient = true))
        }.body<BulkCreateUsersResponse>().created

        val jiseop = createdUsers[0]
        val bora = createdUsers[1]
        val jihoon = createdUsers[2]

        val jiseopToken = loginAndChangePassword(client, jiseop.loginId, jiseop.password, "JiseopCustom!2026")
        val boraToken = loginAndChangePassword(client, bora.loginId, bora.password, "BoraCustom!2026")
        val jihoonToken = loginAndChangePassword(client, jihoon.loginId, jihoon.password, "JihoonCustom!2026")

        val jiseopRecipient = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
        }.body<List<RecipientDto>>().first { it.userId == jiseop.userId }

        val anonNote = client.post("/api/recipients/${jiseopRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
            contentType(ContentType.Application.Json)
            setBody(
                CreateOrUpdateNoteRequest(
                    content = "익명 응원 편지!",
                    isAnonymous = true,
                    paperDesign = PaperDesign.WARM_CREAM,
                    font = HandwritingFont.GOM_SIN,
                ),
            )
        }.body<NoteDto>()

        // Before Dec 25 09:00 KST, replies are rejected
        val preUnlockReplyRes = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("고마워요!", PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }
        assertEquals(HttpStatusCode.Forbidden, preUnlockReplyRes.status)

        // Advance to Dec 25 09:00 KST (2026-12-25 00:00 UTC)
        clock.current = Instant.parse("2026-12-25T00:00:00Z")
        val statusDec25 = client.get("/api/status").body<ServerStatusDto>()
        assertTrue(statusDec25.isUnlocked)
        assertFalse(statusDec25.isReplyUnlocked)

        // Non-recipient cannot reply
        val nonRecipientRes = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jihoonToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("남의 편지에 답장", PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }
        assertEquals(HttpStatusCode.Forbidden, nonRecipientRes.status)

        // Writing lock blocks replies (423 Locked)
        client.put("/api/admin/settings/writing-lock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateWritingLockRequest(locked = true))
        }
        val lockedReplyRes = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("잠김 테스트", PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }
        assertEquals(HttpStatusCode.Locked, lockedReplyRes.status)
        client.put("/api/admin/settings/writing-lock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateWritingLockRequest(locked = false))
        }

        // Recipient creates, updates, deletes, and re-creates a reply to the anonymous note
        val createdReply = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("누군가님 고마워요!", PaperDesign.PINE_GREEN, HandwritingFont.DA_HAENG))
        }.body<ReplyDto>()
        assertEquals(anonNote.id, createdReply.noteId)
        assertEquals("지섭", createdReply.authorDisplayName)
        assertTrue(createdReply.isMine)

        val delRes = client.delete("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
        }
        assertEquals(HttpStatusCode.NoContent, delRes.status)

        val finalReply = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("새해 복 많이 받으세요!", PaperDesign.STARLIGHT_GOLD, HandwritingFont.YE_BBEUN_MIN_GYEONG))
        }.body<ReplyDto>()
        assertEquals("새해 복 많이 받으세요!", finalReply.content)

        // Before Jan 1 midnight: recipient sees own reply, original anonymous author & third parties see null
        val jiseopNotesBefore = client.get("/api/recipients/${jiseopRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
        }.body<List<NoteDto>>()
        assertEquals("새해 복 많이 받으세요!", jiseopNotesBefore.single().reply?.content)

        val boraMineBefore = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<NoteDto>>()
        assertNull(boraMineBefore.single().reply)

        val jihoonViewBefore = client.get("/api/recipients/${jiseopRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $jihoonToken")
        }.body<List<NoteDto>>()
        assertNull(jihoonViewBefore.single().reply)

        // 1 second before Jan 1 00:00 KST (2026-12-31 14:59:59 UTC): still masked & still writable
        clock.current = Instant.parse("2026-12-31T14:59:59Z")
        assertFalse(client.get("/api/status").body<ServerStatusDto>().isReplyUnlocked)

        // Advance to Jan 1 00:00:00 KST (2026-12-31 15:00:00 UTC)
        clock.current = Instant.parse("2026-12-31T15:00:00Z")
        assertTrue(client.get("/api/status").body<ServerStatusDto>().isReplyUnlocked)

        // Writing/deleting replies is now forbidden (403)
        val postNewYearWrite = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("수정 시도", PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }
        assertEquals(HttpStatusCode.Forbidden, postNewYearWrite.status)

        val postNewYearDelete = client.delete("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
        }
        assertEquals(HttpStatusCode.Forbidden, postNewYearDelete.status)

        // Original anonymous author now sees the reply in /api/notes/mine & /api/recipients/{id}/notes,
        // while the note's anonymity (isAnonymous = true, authorDisplayName = null) remains protected
        val boraMineAfter = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<NoteDto>>()
        assertTrue(boraMineAfter.single().isAnonymous)
        assertNull(boraMineAfter.single().authorDisplayName)
        assertEquals("새해 복 많이 받으세요!", boraMineAfter.single().reply?.content)
        assertEquals("지섭", boraMineAfter.single().reply?.authorDisplayName)
        assertFalse(boraMineAfter.single().reply!!.isMine)

        val jihoonViewAfter = client.get("/api/recipients/${jiseopRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $jihoonToken")
        }.body<List<NoteDto>>()
        assertNull(jihoonViewAfter.single().authorDisplayName)
        assertEquals("새해 복 많이 받으세요!", jihoonViewAfter.single().reply?.content)

        db.close()
    }

    @Test
    fun `admin password reset revokes sessions, clears rate limit, and forces password change for normal users`() = testApplication {
        val db = Database("jdbc:sqlite::memory:")
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(MutableClock(Instant.parse("2026-12-24T23:30:00Z"))),
            bgmConfig = loadTestBgmConfig(),
            rateLimiter = LoginRateLimiter(
                maxIpAttemptsPerMinute = 50,
                maxLoginIdFailuresPerWindow = 4,
            ),
        )
        val adminCreds = service.ensureInitialAdmin(
            configuredLoginId = null,
            configuredPassword = null,
            credentialOutputFile = null,
        )!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        val bora = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "보라", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val boraLoginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, bora.password))
        }
        val boraToken = boraLoginRes.sessionCookieToken()

        val customPassword = "BoraCustom!2026"
        val afterChange = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = bora.password, newPassword = customPassword))
        }.body<UserInfoDto>()
        assertFalse(afterChange.mustChangePassword)

        // Non-admin cannot reset password
        val forbiddenReset = client.post("/api/admin/users/${bora.userId}/reset-password") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }
        assertEquals(HttpStatusCode.Forbidden, forbiddenReset.status)

        // Trigger login rate-limit lockout for Bora
        repeat(4) {
            val res = client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(bora.loginId, "wrong-$it"))
            }
            assertEquals(HttpStatusCode.Unauthorized, res.status)
        }
        val lockedOutRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, customPassword))
        }
        assertEquals(HttpStatusCode.TooManyRequests, lockedOutRes.status)

        // Admin resets Bora's password
        val resetCreds = client.post("/api/admin/users/${bora.userId}/reset-password") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body<CreatedAccountCredentialDto>()
        assertEquals(bora.userId, resetCreds.userId)
        assertEquals(bora.loginId, resetCreds.loginId)
        assertNotEquals(customPassword, resetCreds.password)

        // Existing session is revoked
        val revokedMe = client.get("/api/auth/me") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }
        assertEquals(HttpStatusCode.Unauthorized, revokedMe.status)

        // Old password no longer works
        val oldPwLogin = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, customPassword))
        }
        assertEquals(HttpStatusCode.Unauthorized, oldPwLogin.status)

        // New temporary password works immediately (rate limit cleared) & requires password change
        val reloginAfterReset = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, resetCreds.password))
        }.body<LoginResponse>()
        assertTrue(reloginAfterReset.user.mustChangePassword)

        // Admin resetting own password keeps current admin session valid and allows new password login
        val adminReset = client.post("/api/admin/users/${adminCreds.userId}/reset-password") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body<CreatedAccountCredentialDto>()
        val adminMe = client.get("/api/auth/me") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.OK, adminMe.status)

        val adminNewLogin = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminReset.password))
        }
        assertEquals(HttpStatusCode.OK, adminNewLogin.status)

        db.close()
    }

    @Test
    fun `security controls enforce password change, cache headers, HSTS, forwarded IP rate limits, origin check, and password length`() = testApplication {
        val db = Database("jdbc:sqlite::memory:")
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(MutableClock(Instant.parse("2026-12-24T23:30:00Z"))),
            bgmConfig = loadTestBgmConfig(),
            rateLimiter = LoginRateLimiter(
                maxIpAttemptsPerMinute = 2,
                maxLoginIdFailuresPerWindow = 50,
            ),
        )
        val adminCreds = service.ensureInitialAdmin(
            configuredLoginId = null,
            configuredPassword = null,
            credentialOutputFile = null,
        )!!

        application {
            configureSnowdropModule(service, secureCookies = true)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        // 1. /api/* returns Cache-Control: no-store, Pragma: no-cache, and HSTS when secureCookies = true
        val statusRes = client.get("/api/status")
        assertEquals(HttpStatusCode.OK, statusRes.status)
        assertEquals("no-store", statusRes.headers[HttpHeaders.CacheControl])
        assertEquals("no-cache", statusRes.headers[HttpHeaders.Pragma])
        assertTrue(statusRes.headers[HttpHeaders.StrictTransportSecurity].orEmpty().contains("max-age="))

        // 2. Cross-origin Origin header on state-changing /api/* is rejected with 403
        val crossOriginRes = client.post("/api/auth/login") {
            header(HttpHeaders.Origin, "https://evil.example")
            header(HttpHeaders.Host, "26xmas.kro.kr")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }
        assertEquals(HttpStatusCode.Forbidden, crossOriginRes.status)

        // Same-origin Origin header matching X-Forwarded-Host / Host succeeds
        val adminLoginRes = client.post("/api/auth/login") {
            header(HttpHeaders.Origin, "https://26xmas.kro.kr")
            header("X-Forwarded-Host", "26xmas.kro.kr")
            header("X-Forwarded-For", "198.51.100.10")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }
        assertEquals(HttpStatusCode.OK, adminLoginRes.status)
        val adminToken = adminLoginRes.sessionCookieToken()

        // 3. Oversized password (>128 chars) is rejected immediately with 401
        val oversizedPwRes = client.post("/api/auth/login") {
            header("X-Forwarded-For", "198.51.100.11")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, "a".repeat(200)))
        }
        assertEquals(HttpStatusCode.Unauthorized, oversizedPwRes.status)

        // 4. Loopback X-Forwarded-For isolates IP rate limits per real client IP (last hop, preventing spoofing)
        repeat(2) {
            val res = client.post("/api/auth/login") {
                header("X-Forwarded-For", "spoof-$it, 203.0.113.5")
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("unknown-id", "wrong"))
            }
            assertEquals(HttpStatusCode.Unauthorized, res.status)
        }
        val throttledClient = client.post("/api/auth/login") {
            header("X-Forwarded-For", "spoof-new, 203.0.113.5")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("unknown-id", "wrong"))
        }
        assertEquals(HttpStatusCode.TooManyRequests, throttledClient.status)

        // Different client IP is NOT blocked by 203.0.113.5's limit
        val otherClientRes = client.post("/api/auth/login") {
            header("X-Forwarded-For", "203.0.113.6")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }
        assertEquals(HttpStatusCode.OK, otherClientRes.status)

        // 5. Normal user with mustChangePassword == true is blocked (403) on /api/recipients until password changed
        val userCreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "보라", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val firstLoginRes = client.post("/api/auth/login") {
            header("X-Forwarded-For", "203.0.113.7")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(userCreds.loginId, userCreds.password))
        }
        val firstLogin = firstLoginRes.body<LoginResponse>()
        val firstLoginToken = firstLoginRes.sessionCookieToken()
        assertTrue(firstLogin.user.mustChangePassword)

        // /api/auth/me still works
        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/auth/me") { header(HttpHeaders.Authorization, "Bearer $firstLoginToken") }.status,
        )

        // Non-auth endpoint is blocked with 403 until password is changed
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/api/recipients") { header(HttpHeaders.Authorization, "Bearer $firstLoginToken") }.status,
        )

        // After changing password, /api/recipients succeeds (200)
        assertEquals(
            HttpStatusCode.OK,
            client.post("/api/auth/change-password") {
                header(HttpHeaders.Authorization, "Bearer $firstLoginToken")
                contentType(ContentType.Application.Json)
                setBody(ChangePasswordRequest(currentPassword = userCreds.password, newPassword = "NewUserPass!2026"))
            }.status,
        )
        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/recipients") { header(HttpHeaders.Authorization, "Bearer $firstLoginToken") }.status,
        )

        db.close()
    }

    @Test
    fun `per-user early unlock for rolling papers and replies`() = testApplication {
        // 2026-12-24 23:30 UTC == 2026-12-25 08:30 KST (+09:00), before both unlocks
        val clock = MutableClock(Instant.parse("2026-12-24T23:30:00Z"))
        val db = Database("jdbc:sqlite::memory:")
        val timeService = ServerTimeService(clock)
        val service = SnowdropService(db, timeService, loadTestBgmConfig(), LoginRateLimiter(50, 10))
        val adminCreds = service.ensureInitialAdmin(null, null, null)!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        // Create two users (both are recipients)
        val userACreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "민지", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val userBCreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "서준", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val tokenA = loginAndChangePassword(client, userACreds.loginId, userACreds.password, "UserAPass!2026")
        val tokenB = loginAndChangePassword(client, userBCreds.loginId, userBCreds.password, "UserBPass!2026")

        val recipientsA = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<RecipientDto>>()
        val recipientA = recipientsA.first { it.userId == userACreds.userId }
        val recipientB = recipientsA.first { it.userId == userBCreds.userId }

        // User B writes a note to User A, and User A writes a note to User B
        val noteToA = client.post("/api/recipients/${recipientA.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("민지야 미리 메리 크리스마스!", false, PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }.body<NoteDto>()

        val noteToB = client.post("/api/recipients/${recipientB.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("서준아 행복하자!", false, PaperDesign.WARM_CREAM, HandwritingFont.DA_HAENG))
        }.body<NoteDto>()

        val adminNoteToB = client.post("/api/recipients/${recipientB.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("관리자 축하 편지", false, PaperDesign.PINE_GREEN, HandwritingFont.GOM_SIN))
        }.body<NoteDto>()

        // Before early unlock: A sees 0 notes for A and noteCount == 0
        assertEquals(0, client.get("/api/recipients/${recipientA.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<NoteDto>>().size)

        // Non-admin cannot toggle early unlock -> 403
        assertEquals(
            HttpStatusCode.Forbidden,
            client.put("/api/admin/users/${userACreds.userId}/early-unlock") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
                contentType(ContentType.Application.Json)
                setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = true, earlyUnlockReplies = false))
            }.status,
        )

        // Unknown user -> 404
        assertEquals(
            HttpStatusCode.NotFound,
            client.put("/api/admin/users/nonexistent-user/early-unlock") {
                header(HttpHeaders.Authorization, "Bearer $adminToken")
                contentType(ContentType.Application.Json)
                setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = true, earlyUnlockReplies = false))
            }.status,
        )

        // Enable earlyUnlockNotes for user A
        val updatedA = client.put("/api/admin/users/${userACreds.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = true, earlyUnlockReplies = false))
        }.body<AdminUserSummaryDto>()
        assertTrue(updatedA.earlyUnlockNotes)
        assertFalse(updatedA.earlyUnlockReplies)

        // /api/auth/me reflects earlyUnlockNotes for A
        val meA = client.get("/api/auth/me") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<UserInfoDto>()
        assertTrue(meA.earlyUnlockNotes)
        assertFalse(meA.earlyUnlockReplies)

        // A now sees A's own total noteCount (1) and noteToA, while B's rolling paper remains sealed to A
        val recipientsAfterNotesUnlockA = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<RecipientDto>>()
        assertEquals(1, recipientsAfterNotesUnlockA.first { it.id == recipientA.id }.noteCount)
        assertEquals(0, recipientsAfterNotesUnlockA.first { it.id == recipientB.id }.noteCount)

        val notesForAAfterUnlock = client.get("/api/recipients/${recipientA.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<NoteDto>>()
        assertEquals(1, notesForAAfterUnlock.size)
        assertEquals(noteToA.id, notesForAAfterUnlock[0].id)

        // A still sees only A's own note to B (not adminNoteToB)
        val notesForBSeenByA = client.get("/api/recipients/${recipientB.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<NoteDto>>()
        assertEquals(1, notesForBSeenByA.size)
        assertEquals(noteToB.id, notesForBSeenByA[0].id)
        assertFalse(notesForBSeenByA.any { it.id == adminNoteToB.id })

        val recipientsB = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
        }.body<List<RecipientDto>>()
        assertEquals(0, recipientsB.first { it.id == recipientA.id }.noteCount)
        val bViewOfA = client.get("/api/recipients/${recipientA.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
        }.body<List<NoteDto>>()
        assertEquals(1, bViewOfA.size)
        assertEquals(noteToA.id, bViewOfA[0].id)

        // A cannot write a note to A's own early-unlocked rolling paper -> 403, but A can still write to B
        assertEquals(
            HttpStatusCode.Forbidden,
            client.post("/api/recipients/${recipientA.id}/notes") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
                contentType(ContentType.Application.Json)
                setBody(CreateOrUpdateNoteRequest("내게 쓰는 추가 편지", false, PaperDesign.PINE_GREEN, HandwritingFont.GOM_SIN))
            }.status,
        )
        assertEquals(
            HttpStatusCode.Created,
            client.post("/api/recipients/${recipientB.id}/notes") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
                contentType(ContentType.Application.Json)
                setBody(CreateOrUpdateNoteRequest("서준에게 추가 편지", false, PaperDesign.PINE_GREEN, HandwritingFont.GOM_SIN))
            }.status,
        )

        // A can reply to noteToA, and B can also reply only after B gets earlyUnlockNotes
        val replyFromA = client.put("/api/notes/${noteToA.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("고마워 서준아!", PaperDesign.FROST_BLUE, HandwritingFont.DA_HAENG))
        }
        assertEquals(HttpStatusCode.OK, replyFromA.status)

        // B cannot see A's reply yet (reply is still sealed for B)
        val bMyNotesBeforeReplyUnlock = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
        }.body<List<NoteDto>>()
        assertNull(bMyNotesBeforeReplyUnlock.first { it.id == noteToA.id }.reply)

        // Enable earlyUnlockNotes for B so B can reply to noteToB, and enable earlyUnlockReplies for B
        client.put("/api/admin/users/${userBCreds.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = true, earlyUnlockReplies = false))
        }
        assertEquals(
            HttpStatusCode.OK,
            client.put("/api/notes/${noteToB.id}/reply") {
                header(HttpHeaders.Authorization, "Bearer $tokenB")
                contentType(ContentType.Application.Json)
                setBody(UpsertReplyRequest("민지야 고마워!", PaperDesign.STARLIGHT_GOLD, HandwritingFont.GOM_SIN))
            }.status,
        )

        // A still cannot see B's reply to noteToB until A gets earlyUnlockReplies
        val aMyNotesBeforeReplyUnlock = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<NoteDto>>()
        assertNull(aMyNotesBeforeReplyUnlock.first { it.id == noteToB.id }.reply)

        // Enable earlyUnlockReplies for A
        client.put("/api/admin/users/${userACreds.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = true, earlyUnlockReplies = true))
        }

        val aMyNotesAfterReplyUnlock = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<List<NoteDto>>()
        assertEquals("민지야 고마워!", aMyNotesAfterReplyUnlock.first { it.id == noteToB.id }.reply?.content)

        // A can no longer edit A's own reply once earlyUnlockReplies is enabled -> 403
        assertEquals(
            HttpStatusCode.Forbidden,
            client.put("/api/notes/${noteToA.id}/reply") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
                contentType(ContentType.Application.Json)
                setBody(UpsertReplyRequest("수정 시도", PaperDesign.FROST_BLUE, HandwritingFont.DA_HAENG))
            }.status,
        )

        // Disable early unlock for A -> restores sealed state
        client.put("/api/admin/users/${userACreds.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = false, earlyUnlockReplies = false))
        }
        assertEquals(
            0,
            client.get("/api/recipients/${recipientA.id}/notes") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
            }.body<List<NoteDto>>().size,
        )
        assertNull(
            client.get("/api/notes/mine") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
            }.body<List<NoteDto>>().first { it.id == noteToB.id }.reply,
        )

        db.close()
    }

    @Test
    fun `database migrates legacy users table with early unlock columns`() {
        val tempDbFile = File.createTempFile("snowdrop-migration-", ".db")
        try {
            val jdbcUrl = "jdbc:sqlite:${tempDbFile.absolutePath}"
            java.sql.DriverManager.getConnection(jdbcUrl).use { conn ->
                conn.createStatement().use { st ->
                    st.execute(
                        """
                        CREATE TABLE users (
                            id TEXT PRIMARY KEY,
                            login_id TEXT NOT NULL UNIQUE,
                            display_name TEXT NOT NULL,
                            password_hash TEXT NOT NULL,
                            password_salt TEXT NOT NULL,
                            is_admin INTEGER NOT NULL,
                            must_change_password INTEGER NOT NULL DEFAULT 0,
                            created_at INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    st.execute(
                        """
                        INSERT INTO users (id, login_id, display_name, password_hash, password_salt, is_admin, must_change_password, created_at)
                        VALUES ('u1', 'legacy-id', '기존유저', 'hash', 'salt', 0, 0, 1000)
                        """.trimIndent(),
                    )
                }
            }

            val migratedDb = Database(jdbcUrl)
            migratedDb.withConnection { conn ->
                conn.prepareStatement("SELECT early_unlock_notes, early_unlock_replies FROM users WHERE id = 'u1'").use { ps ->
                    ps.executeQuery().use { rs ->
                        assertTrue(rs.next())
                        assertEquals(0, rs.getInt("early_unlock_notes"))
                        assertEquals(0, rs.getInt("early_unlock_replies"))
                    }
                }
            }
            migratedDb.close()
        } finally {
            tempDbFile.delete()
        }
    }

    @Test
    fun `change-password rate limit and note creation caps enforce limits`() = testApplication {
        val db = Database("jdbc:sqlite::memory:")
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(MutableClock(Instant.parse("2026-12-24T23:30:00Z"))),
            bgmConfig = loadTestBgmConfig(),
            rateLimiter = LoginRateLimiter(
                maxIpAttemptsPerMinute = 50,
                maxLoginIdFailuresPerWindow = 50,
                maxPasswordChangeFailuresPerWindow = 5,
                maxNoteCreatesPerMinute = 50,
            ),
        )
        val adminCreds = service.ensureInitialAdmin(null, null, null)!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        val userCreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "하늘", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val userToken = loginAndChangePassword(client, userCreds.loginId, userCreds.password, "HaneulPass!2026")
        val recipient = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $userToken")
        }.body<List<RecipientDto>>().first()

        // 5 wrong currentPassword attempts -> 6th attempt returns 429 TooManyRequests
        repeat(5) {
            val res = client.post("/api/auth/change-password") {
                header(HttpHeaders.Authorization, "Bearer $userToken")
                contentType(ContentType.Application.Json)
                setBody(ChangePasswordRequest(currentPassword = "wrong-pw-$it", newPassword = "AnotherPass!2026"))
            }
            assertEquals(HttpStatusCode.Unauthorized, res.status)
        }
        val throttledPwChange = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer $userToken")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = "HaneulPass!2026", newPassword = "AnotherPass!2026"))
        }
        assertEquals(HttpStatusCode.TooManyRequests, throttledPwChange.status)

        // Creating more than MAX_NOTES_PER_AUTHOR_PER_RECIPIENT (20) notes to same recipient returns 429
        assertEquals(4096, SnowdropService.MAX_NOTES_PER_RECIPIENT)
        repeat(SnowdropService.MAX_NOTES_PER_AUTHOR_PER_RECIPIENT) { idx ->
            val res = client.post("/api/recipients/${recipient.id}/notes") {
                header(HttpHeaders.Authorization, "Bearer $userToken")
                contentType(ContentType.Application.Json)
                setBody(CreateOrUpdateNoteRequest("편지 #$idx", false, PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
            }
            assertEquals(HttpStatusCode.Created, res.status)
        }
        val cappedNoteRes = client.post("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $userToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("초과 편지", false, PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }
        assertEquals(HttpStatusCode.TooManyRequests, cappedNoteRes.status)

        db.close()
    }

    @Test
    fun `reply notifications require early reply unlock, admin notes show replies, and Gemini moderation runs pre-notify and scheduled`() = testApplication {
        // 2026-12-24 14:00 UTC == 2026-12-24 23:00 KST (PM slot)
        val clock = MutableClock(Instant.parse("2026-12-24T14:00:00Z"))
        val db = Database("jdbc:sqlite::memory:")
        val timeService = ServerTimeService(clock)

        var evaluatorCalls = 0
        val fakeEvaluator = object : ModerationEvaluator {
            override val isConfigured: Boolean = true
            override fun evaluateBatch(items: List<ModerationItem>): Map<String, String> {
                evaluatorCalls++
                return items.filter { it.content.contains("BADWORD") }
                    .associate { it.id to "심한 욕설 감지" }
            }
        }

        val service = SnowdropService(
            db = db,
            timeService = timeService,
            bgmConfig = loadTestBgmConfig(),
            rateLimiter = LoginRateLimiter(50, 10),
            moderationEvaluator = fakeEvaluator,
        )
        val adminCreds = service.ensureInitialAdmin(null, null, null)!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        val createdUsers = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(BulkCreateUsersRequest("지섭\n보라\n", isAdmin = false, addAsRecipient = true))
        }.body<BulkCreateUsersResponse>().created

        val jiseop = createdUsers[0]
        val bora = createdUsers[1]

        val jiseopToken = loginAndChangePassword(client, jiseop.loginId, jiseop.password, "JiseopPass!2026")
        val boraToken = loginAndChangePassword(client, bora.loginId, bora.password, "BoraPass!2026")

        // 1. Enabling notifyOnReply without earlyUnlockReplies is rejected (400)
        val invalidNotifyRes = client.put("/api/admin/users/${bora.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = false, earlyUnlockReplies = false, notifyOnReply = true))
        }
        assertEquals(HttpStatusCode.BadRequest, invalidNotifyRes.status)

        // Enabling earlyUnlockReplies + notifyOnReply succeeds
        val enabledNotifyDto = client.put("/api/admin/users/${bora.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = false, earlyUnlockReplies = true, notifyOnReply = true))
        }.body<AdminUserSummaryDto>()
        assertTrue(enabledNotifyDto.earlyUnlockReplies)
        assertTrue(enabledNotifyDto.notifyOnReply)

        // Turning off earlyUnlockReplies auto-disables notifyOnReply
        val disabledRepliesDto = client.put("/api/admin/users/${bora.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = false, earlyUnlockReplies = false, notifyOnReply = false))
        }.body<AdminUserSummaryDto>()
        assertFalse(disabledRepliesDto.earlyUnlockReplies)
        assertFalse(disabledRepliesDto.notifyOnReply)

        // Re-enable earlyUnlockReplies + notifyOnReply for Bora, and earlyUnlockNotes for Jiseop
        client.put("/api/admin/users/${bora.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = false, earlyUnlockReplies = true, notifyOnReply = true))
        }
        client.put("/api/admin/users/${jiseop.userId}/early-unlock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateUserEarlyUnlockRequest(earlyUnlockNotes = true, earlyUnlockReplies = false, notifyOnReply = false))
        }

        val recipients = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<RecipientDto>>()
        val jiseopRec = recipients.first { it.userId == jiseop.userId }
        val boraRec = recipients.first { it.userId == bora.userId }

        // Bora writes an anonymous note to Jiseop and a public note to Jiseop
        val anonNote = client.post("/api/recipients/${jiseopRec.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("익명 편지예요", true, PaperDesign.WARM_CREAM, HandwritingFont.GOM_SIN))
        }.body<NoteDto>()

        val cleanNote = client.post("/api/recipients/${jiseopRec.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("공개 편지예요", false, PaperDesign.SNOWY_NIGHT, HandwritingFont.DA_HAENG))
        }.body<NoteDto>()

        // 2. Scheduled twice-daily check + pre-unlock check
        service.moderationRunner.runScheduledTick()
        assertEquals(1, evaluatorCalls)
        // Second tick in same PM slot should NOT re-run
        service.moderationRunner.runScheduledTick()
        assertEquals(1, evaluatorCalls)

        // Move to 2026-12-24 23:55 UTC == 2026-12-25 08:55 KST (AM slot AND within 10 min before note unlock!)
        clock.current = Instant.parse("2026-12-24T23:55:00Z")
        // Add one more pending note to verify pre-unlock tick inspects it
        client.post("/api/recipients/${boraRec.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("성탄절 직전 편지", false, PaperDesign.PINE_GREEN, HandwritingFont.GOM_SIN))
        }
        service.moderationRunner.runScheduledTick()
        assertEquals(2, evaluatorCalls)
        // Tick 1 minute later should NOT re-run since both AM slot and pre-note-unlock were recorded
        clock.current = Instant.parse("2026-12-24T23:56:00Z")
        service.moderationRunner.runScheduledTick()
        assertEquals(2, evaluatorCalls)

        // 3. Pre-notification moderation on reply: flagged reply creates NO notification & stays hidden
        val callsBeforeReply = evaluatorCalls
        val flaggedReply = client.put("/api/notes/${anonNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("BADWORD 포함한 답장", PaperDesign.BERRY_RED, HandwritingFont.GOM_SIN))
        }.body<ReplyDto>()
        assertEquals(callsBeforeReply + 1, evaluatorCalls)

        val notifsAfterFlagged = client.get("/api/notifications/replies") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<ReplyNotificationDto>>()
        assertTrue(notifsAfterFlagged.isEmpty())

        // Flagged reply is hidden from Bora's /api/notes/mine
        val boraMineFlagged = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<NoteDto>>()
        assertNull(boraMineFlagged.first { it.id == anonNote.id }.reply)

        // Clean reply creates immediate notification & passes pre-notification moderation
        val cleanReply = client.put("/api/notes/${cleanNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("고마워요 보라!", PaperDesign.WARM_CREAM, HandwritingFont.DA_HAENG))
        }.body<ReplyDto>()
        assertEquals(callsBeforeReply + 2, evaluatorCalls)

        val notifsAfterClean = client.get("/api/notifications/replies") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<ReplyNotificationDto>>()
        assertEquals(1, notifsAfterClean.size)
        assertEquals(cleanReply.id, notifsAfterClean[0].replyId)
        assertEquals("지섭", notifsAfterClean[0].senderDisplayName)

        // Mark notification read
        val markReadRes = client.post("/api/notifications/replies/${notifsAfterClean[0].id}/read") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }
        assertEquals(HttpStatusCode.NoContent, markReadRes.status)
        assertTrue(
            client.get("/api/notifications/replies") {
                header(HttpHeaders.Authorization, "Bearer $boraToken")
            }.body<List<ReplyNotificationDto>>().isEmpty(),
        )

        // 4. Admin sees both notes and replies in GET /api/admin/notes, preserving anonymous parent masking
        val adminItems = client.get("/api/admin/notes") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body<List<AdminNoteDto>>()
        val adminFlaggedReply = adminItems.first { it.id == flaggedReply.id && it.isReply }
        assertTrue(adminFlaggedReply.isReply)
        assertEquals(anonNote.id, adminFlaggedReply.parentNoteId)
        assertNull(adminFlaggedReply.authorDisplayName)
        assertEquals("FLAGGED", adminFlaggedReply.moderationStatus)
        assertEquals("심한 욕설 감지", adminFlaggedReply.moderationReason)

        // Admin approves the flagged reply -> Bora gets notification & sees reply
        val approveRes = client.post("/api/admin/moderation/approve/reply/${flaggedReply.id}") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.NoContent, approveRes.status)

        val notifsAfterApprove = client.get("/api/notifications/replies") {
            header(HttpHeaders.Authorization, "Bearer $boraToken")
        }.body<List<ReplyNotificationDto>>()
        assertEquals(1, notifsAfterApprove.size)
        assertEquals(flaggedReply.id, notifsAfterApprove[0].replyId)

        // Admin deletes cleanReply without deleting cleanNote
        val delReplyRes = client.delete("/api/admin/replies/${cleanReply.id}") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.NoContent, delReplyRes.status)
        val adminItemsAfterDel = client.get("/api/admin/notes") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body<List<AdminNoteDto>>()
        assertFalse(adminItemsAfterDel.any { it.id == cleanReply.id && it.isReply })
        assertTrue(adminItemsAfterDel.any { it.id == cleanNote.id && !it.isReply })

        // 5. Pre-reply-unlock tick within 10 min before 2027-01-01 00:00 KST (2026-12-31 14:55 UTC)
        clock.current = Instant.parse("2026-12-31T14:55:00Z")
        // Update cleanNote's reply status indirectly by creating a new reply from Jiseop (status becomes PENDING)
        client.put("/api/notes/${cleanNote.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $jiseopToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("새해 답장!", PaperDesign.FROST_BLUE, HandwritingFont.GOM_SIN))
        }
        // Notice: upsertReply ran moderateSingleReply for Bora's notifyOnReply, so add a note to Jiseop's reply? Or test manual run endpoint:
        val runRes = client.post("/api/admin/moderation/run") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body<ModerationRunResultDto>()
        assertTrue(runRes.geminiConfigured)

        db.close()
    }

    @Test
    fun `admin can manage Gemini API settings without exposing raw key`() = testApplication {
        val clock = MutableClock(Instant.parse("2026-12-24T23:30:00Z"))
        val db = Database("jdbc:sqlite::memory:")
        val timeService = ServerTimeService(clock)
        val service = SnowdropService(db, timeService, loadTestBgmConfig(), LoginRateLimiter(50, 10))
        val adminCreds = service.ensureInitialAdmin(null, null, null)!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        val userCreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "민서", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()
        val userToken = loginAndChangePassword(client, userCreds.loginId, userCreds.password, "MinseoPass!2026")

        // Non-admin rejected on GET & PUT
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/api/admin/settings/moderation") { header(HttpHeaders.Authorization, "Bearer $userToken") }.status,
        )
        assertEquals(
            HttpStatusCode.Forbidden,
            client.put("/api/admin/settings/moderation") {
                header(HttpHeaders.Authorization, "Bearer $userToken")
                contentType(ContentType.Application.Json)
                setBody(UpdateModerationSettingsRequest(apiKey = "AIzaSyTestSecretKey1234", model = "gemini-2.5-flash"))
            }.status,
        )

        // Initial settings
        val initial = client.get("/api/admin/settings/moderation") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }.body<AdminModerationSettingsDto>()
        assertFalse(initial.hasDbApiKey)
        assertEquals(GeminiModerationEvaluator.resolveEnvModel(), initial.model)

        // Set API key and model
        val secretKey = "AIzaSyTestSecretKey1234"
        val updateRes = client.put("/api/admin/settings/moderation") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateModerationSettingsRequest(apiKey = secretKey, model = "gemini-2.5-flash-lite"))
        }
        assertEquals(HttpStatusCode.OK, updateRes.status)
        val rawBody = updateRes.bodyAsText()
        assertFalse(rawBody.contains(secretKey), "Raw Gemini API key must never be returned in API response")

        val updated = updateRes.body<AdminModerationSettingsDto>()
        assertTrue(updated.hasApiKey)
        assertTrue(updated.hasDbApiKey)
        assertEquals("AIza...1234", updated.maskedApiKey)
        assertFalse(updated.usingEnvFallback)
        assertEquals("gemini-2.5-flash-lite", updated.model)
        assertTrue(GeminiModerationEvaluator.fromDatabase(db).isConfigured)

        // Updating model with blank/null apiKey preserves stored DB key
        val modelOnlyUpdated = client.put("/api/admin/settings/moderation") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateModerationSettingsRequest(apiKey = null, clearApiKey = false, model = "gemini-2.5-flash"))
        }.body<AdminModerationSettingsDto>()
        assertTrue(modelOnlyUpdated.hasDbApiKey)
        assertEquals("AIza...1234", modelOnlyUpdated.maskedApiKey)
        assertEquals("gemini-2.5-flash", modelOnlyUpdated.model)

        // Invalid model name rejected with 400
        assertEquals(
            HttpStatusCode.BadRequest,
            client.put("/api/admin/settings/moderation") {
                header(HttpHeaders.Authorization, "Bearer $adminToken")
                contentType(ContentType.Application.Json)
                setBody(UpdateModerationSettingsRequest(apiKey = null, model = "../evil"))
            }.status,
        )

        // Clearing DB API key removes it
        val cleared = client.put("/api/admin/settings/moderation") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateModerationSettingsRequest(apiKey = null, clearApiKey = true, model = "gemini-2.5-flash"))
        }.body<AdminModerationSettingsDto>()
        assertFalse(cleared.hasDbApiKey)
        if (GeminiModerationEvaluator.resolveEnvApiKey() == null) {
            assertFalse(cleared.hasApiKey)
            assertFalse(GeminiModerationEvaluator.fromDatabase(db).isConfigured)
        }

        db.close()
    }

    @Test
    fun `users can delete their own notes and replies only within allowed window`() = testApplication {
        // 2026-12-24 23:30 UTC == 2026-12-25 08:30 KST (+09:00), before note unlock
        val clock = MutableClock(Instant.parse("2026-12-24T23:30:00Z"))
        val db = Database("jdbc:sqlite::memory:")
        val timeService = ServerTimeService(clock)
        val service = SnowdropService(db, timeService, loadTestBgmConfig(), LoginRateLimiter(50, 10))
        val adminCreds = service.ensureInitialAdmin(null, null, null)!!

        application {
            configureSnowdropModule(service)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val adminToken = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.sessionCookieToken()

        val authorCreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "하은", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()
        val recipientCreds = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "도윤", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val authorToken = loginAndChangePassword(client, authorCreds.loginId, authorCreds.password, "HaeunPass!2026")
        val recipientToken = loginAndChangePassword(client, recipientCreds.loginId, recipientCreds.password, "DoyoonPass!2026")

        val recipients = client.get("/api/recipients") {
            header(HttpHeaders.Authorization, "Bearer $authorToken")
        }.body<List<RecipientDto>>()
        val doyunRecipient = recipients.first { it.userId == recipientCreds.userId }

        val noteToDelete = client.post("/api/recipients/${doyunRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $authorToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("지울 편지", false, PaperDesign.WARM_CREAM, HandwritingFont.GOM_SIN))
        }.body<NoteDto>()

        val noteToKeep = client.post("/api/recipients/${doyunRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $authorToken")
            contentType(ContentType.Application.Json)
            setBody(CreateOrUpdateNoteRequest("남길 편지", false, PaperDesign.SNOWY_NIGHT, HandwritingFont.GOM_SIN))
        }.body<NoteDto>()

        // Non-owner cannot delete author's note
        assertEquals(
            HttpStatusCode.Forbidden,
            client.delete("/api/notes/${noteToDelete.id}") {
                header(HttpHeaders.Authorization, "Bearer $recipientToken")
            }.status,
        )

        // Writing lock blocks author deletion (423 Locked)
        client.put("/api/admin/settings/writing-lock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateWritingLockRequest(true))
        }
        assertEquals(
            HttpStatusCode.Locked,
            client.delete("/api/notes/${noteToDelete.id}") {
                header(HttpHeaders.Authorization, "Bearer $authorToken")
            }.status,
        )
        client.put("/api/admin/settings/writing-lock") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(UpdateWritingLockRequest(false))
        }

        // Author deletes note before unlock -> 204 No Content
        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/api/notes/${noteToDelete.id}") {
                header(HttpHeaders.Authorization, "Bearer $authorToken")
            }.status,
        )
        val myNotes = client.get("/api/notes/mine") {
            header(HttpHeaders.Authorization, "Bearer $authorToken")
        }.body<List<NoteDto>>()
        assertFalse(myNotes.any { it.id == noteToDelete.id })
        assertTrue(myNotes.any { it.id == noteToKeep.id })

        // After Christmas unlock (2026-12-25 09:05 KST == 2026-12-25 00:05 UTC), note deletion is forbidden
        clock.current = Instant.parse("2026-12-25T00:05:00Z")
        assertEquals(
            HttpStatusCode.Forbidden,
            client.delete("/api/notes/${noteToKeep.id}") {
                header(HttpHeaders.Authorization, "Bearer $authorToken")
            }.status,
        )

        // During reply window, recipient writes a reply, non-owner cannot delete it, recipient deletes own reply
        client.put("/api/notes/${noteToKeep.id}/reply") {
            header(HttpHeaders.Authorization, "Bearer $recipientToken")
            contentType(ContentType.Application.Json)
            setBody(UpsertReplyRequest("고마워!", PaperDesign.FROST_BLUE, HandwritingFont.DA_HAENG))
        }
        assertEquals(
            HttpStatusCode.Forbidden,
            client.delete("/api/notes/${noteToKeep.id}/reply") {
                header(HttpHeaders.Authorization, "Bearer $authorToken")
            }.status,
        )
        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/api/notes/${noteToKeep.id}/reply") {
                header(HttpHeaders.Authorization, "Bearer $recipientToken")
            }.status,
        )
        val notesAfterReplyDelete = client.get("/api/recipients/${doyunRecipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer $recipientToken")
        }.body<List<NoteDto>>()
        assertNull(notesAfterReplyDelete.first { it.id == noteToKeep.id }.reply)

        db.close()
    }

    private fun loadTestBgmConfig(): BgmConfig {
        val baFile = listOf(File(".people/ba.txt"), File("../.people/ba.txt")).firstOrNull { it.isFile }
        return if (baFile != null) BgmConfig.fromFile(baFile) else BgmConfig(setOf("심지섭", "28기 정윤원"))
    }

    private fun HttpResponse.sessionCookieToken(): String {
        val cookieHeaders = headers.getAll(HttpHeaders.SetCookie).orEmpty()
        for (raw in cookieHeaders) {
            val firstPair = raw.substringBefore(";").trim()
            if (firstPair.startsWith("snowdrop_session=")) {
                return firstPair.removePrefix("snowdrop_session=")
            }
        }
        error("Missing snowdrop_session Set-Cookie header")
    }

    private suspend fun loginAndChangePassword(
        client: HttpClient,
        loginId: String,
        initialPassword: String,
        newPassword: String,
    ): String {
        val loginRes = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(loginId, initialPassword))
        }
        val token = loginRes.sessionCookieToken()
        val changeRes = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = initialPassword, newPassword = newPassword))
        }
        assertEquals(HttpStatusCode.OK, changeRes.status)
        return token
    }
}
