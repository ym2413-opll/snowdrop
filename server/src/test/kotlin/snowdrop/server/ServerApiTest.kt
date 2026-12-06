package snowdrop.server

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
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
        val baFile = listOf(File(".people/ba.txt"), File("../.people/ba.txt")).first { it.isFile }
        val bgmConfig = BgmConfig.fromFile(baFile)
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
        val adminToken = adminLogin.token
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
        val jiseopLogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(jiseop.loginId, jiseop.password))
        }.body()
        assertEquals(BgmConfig.BA_BGM_VIDEO_ID, jiseopLogin.user.bgmVideoId)
        assertTrue(jiseopLogin.user.mustChangePassword)
        client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${jiseopLogin.token}")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = jiseop.password, newPassword = "JiseopCustom!2026"))
        }

        val boraLogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, bora.password))
        }.body()
        assertEquals(BgmConfig.DEFAULT_BGM_VIDEO_ID, boraLogin.user.bgmVideoId)
        assertTrue(boraLogin.user.mustChangePassword)

        // Bora changes her password after first login
        val newBoraPassword = "NewSnowdrop!2026"
        val changedUser: UserInfoDto = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${boraLogin.token}")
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

        val boraRelogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, newBoraPassword))
        }.body()
        assertFalse(boraRelogin.user.mustChangePassword)

        // 7. Rolling paper creation, access rules, writing lock, admin delete, timezone shift
        val jihoonToken = loginAndChangePassword(client, jihoon.loginId, jihoon.password, "JihoonCustom!2026")

        val boraNote: NoteDto = client.post("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer ${boraRelogin.token}")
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
            header(HttpHeaders.Authorization, "Bearer ${boraRelogin.token}")
        }.body()
        assertEquals(0, recipientsBefore.first { it.id == recipient.id }.noteCount)
        assertEquals(1, recipientsBefore.first { it.id == recipient.id }.myNoteCount)

        val boraViewBefore: List<NoteDto> = client.get("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer ${boraRelogin.token}")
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
            header(HttpHeaders.Authorization, "Bearer ${boraRelogin.token}")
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
            header(HttpHeaders.Authorization, "Bearer ${jiseopLogin.token}")
        }.body()
        assertEquals(1, recipientsAfter.first { it.id == recipient.id }.noteCount)

        val jiseopViewAfter: List<NoteDto> = client.get("/api/recipients/${recipient.id}/notes") {
            header(HttpHeaders.Authorization, "Bearer ${jiseopLogin.token}")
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
        val baFile = listOf(File(".people/ba.txt"), File("../.people/ba.txt")).first { it.isFile }
        val bgmConfig = BgmConfig.fromFile(baFile)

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

        val adminLogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(adminCreds.loginId, adminCreds.password))
        }.body()

        val bulkRes: BulkCreateUsersResponse = client.post("/api/admin/users/bulk") {
            header(HttpHeaders.Authorization, "Bearer ${adminLogin.token}")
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
        val baFile = listOf(File(".people/ba.txt"), File("../.people/ba.txt")).first { it.isFile }
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(clock),
            bgmConfig = BgmConfig.fromFile(baFile),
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
        }.body<LoginResponse>().token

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
        val baFile = listOf(File(".people/ba.txt"), File("../.people/ba.txt")).first { it.isFile }
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(MutableClock(Instant.parse("2026-12-24T23:30:00Z"))),
            bgmConfig = BgmConfig.fromFile(baFile),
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
        }.body<LoginResponse>().token

        val bora = client.post("/api/admin/users") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody(CreateUserRequest(displayName = "보라", isAdmin = false, addAsRecipient = true))
        }.body<CreatedAccountCredentialDto>()

        val boraLogin = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(bora.loginId, bora.password))
        }.body<LoginResponse>()

        val customPassword = "BoraCustom!2026"
        val afterChange = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${boraLogin.token}")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = bora.password, newPassword = customPassword))
        }.body<UserInfoDto>()
        assertFalse(afterChange.mustChangePassword)

        // Non-admin cannot reset password
        val forbiddenReset = client.post("/api/admin/users/${bora.userId}/reset-password") {
            header(HttpHeaders.Authorization, "Bearer ${boraLogin.token}")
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
            header(HttpHeaders.Authorization, "Bearer ${boraLogin.token}")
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
        val baFile = listOf(File(".people/ba.txt"), File("../.people/ba.txt")).first { it.isFile }
        val service = SnowdropService(
            db = db,
            timeService = ServerTimeService(MutableClock(Instant.parse("2026-12-24T23:30:00Z"))),
            bgmConfig = BgmConfig.fromFile(baFile),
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
        val adminToken = adminLoginRes.body<LoginResponse>().token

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

        val firstLogin = client.post("/api/auth/login") {
            header("X-Forwarded-For", "203.0.113.7")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(userCreds.loginId, userCreds.password))
        }.body<LoginResponse>()
        assertTrue(firstLogin.user.mustChangePassword)

        // /api/auth/me still works
        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/auth/me") { header(HttpHeaders.Authorization, "Bearer ${firstLogin.token}") }.status,
        )

        // Non-auth endpoint is blocked with 403 until password is changed
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/api/recipients") { header(HttpHeaders.Authorization, "Bearer ${firstLogin.token}") }.status,
        )

        // After changing password, /api/recipients succeeds (200)
        assertEquals(
            HttpStatusCode.OK,
            client.post("/api/auth/change-password") {
                header(HttpHeaders.Authorization, "Bearer ${firstLogin.token}")
                contentType(ContentType.Application.Json)
                setBody(ChangePasswordRequest(currentPassword = userCreds.password, newPassword = "NewUserPass!2026"))
            }.status,
        )
        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/recipients") { header(HttpHeaders.Authorization, "Bearer ${firstLogin.token}") }.status,
        )

        db.close()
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
        }.body<LoginResponse>()
        val changeRes = client.post("/api/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${loginRes.token}")
            contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(currentPassword = initialPassword, newPassword = newPassword))
        }
        assertEquals(HttpStatusCode.OK, changeRes.status)
        return loginRes.token
    }
}
