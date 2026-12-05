package snowdrop.server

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
        val jihoonLogin: LoginResponse = client.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(jihoon.loginId, jihoon.password))
        }.body()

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
            header(HttpHeaders.Authorization, "Bearer ${jihoonLogin.token}")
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
}
