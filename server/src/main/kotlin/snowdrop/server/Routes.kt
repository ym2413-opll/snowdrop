package snowdrop.server

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json
import snowdrop.shared.model.*
import java.net.URI

private const val SESSION_COOKIE_NAME = "snowdrop_session"

private val CSP_POLICY = listOf(
    "default-src 'self'",
    "script-src 'self' 'wasm-unsafe-eval' https://www.youtube.com https://s.ytimg.com",
    "style-src 'self' 'unsafe-inline'",
    "frame-src https://www.youtube.com https://www.youtube-nocookie.com",
    "img-src 'self' data: blob: https://i.ytimg.com",
    "font-src 'self' https://fonts.gstatic.com",
    "connect-src 'self' https://fonts.gstatic.com",
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self'",
).joinToString("; ")

fun Application.configureSnowdropModule(
    service: SnowdropService,
    secureCookies: Boolean = System.getenv("SNOWDROP_SECURE_COOKIE")?.equals("true", ignoreCase = true) == true,
) {
    install(CallLogging)
    install(ContentNegotiation) {
        json(
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            },
        )
    }
    install(StatusPages) {
        exception<ApiException> { call, cause ->
            call.respond(cause.status, ApiErrorDto(cause.message))
        }
        exception<Throwable> { call, cause ->
            this@configureSnowdropModule.environment.log.error("Unhandled server error", cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                ApiErrorDto("문제가 생겼어요. 잠시 뒤에 다시 시도해 주세요."),
            )
        }
    }

    intercept(ApplicationCallPipeline.Plugins) {
        call.response.headers.append("X-Content-Type-Options", "nosniff")
        call.response.headers.append("X-Frame-Options", "DENY")
        call.response.headers.append("Referrer-Policy", "no-referrer")
        call.response.headers.append("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
        call.response.headers.append("Content-Security-Policy", CSP_POLICY)
        if (secureCookies) {
            call.response.headers.append("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
        }
        val path = call.request.path()
        if (path.startsWith("/api/")) {
            call.response.headers.append("Cache-Control", "no-store")
            call.response.headers.append("Pragma", "no-cache")
            val method = call.request.httpMethod
            if (method == HttpMethod.Post || method == HttpMethod.Put || method == HttpMethod.Delete || method == HttpMethod.Patch) {
                val origin = call.request.headers[HttpHeaders.Origin]
                if (origin != null && !isAllowedOrigin(call, origin)) {
                    call.respond(HttpStatusCode.Forbidden, ApiErrorDto("허용되지 않은 요청 출처예요."))
                    finish()
                    return@intercept
                }
            }
        } else if (path.startsWith("/fonts/")) {
            call.response.headers.append("Cache-Control", "public, max-age=31536000, immutable")
        }
    }

    routing {
        staticResources("/fonts", "static/fonts")
        staticResources("/", "static/web", index = "index.html") {
            default("index.html")
        }

        route("/api") {
            get("/status") {
                call.respond(service.getStatus())
            }

            post("/auth/login") {
                val req = call.receive<LoginRequest>()
                val clientIp = resolveClientIp(call)
                val loginResult = service.login(req, clientIp)
                call.response.cookies.append(
                    Cookie(
                        name = SESSION_COOKIE_NAME,
                        value = loginResult.rawToken,
                        maxAge = 30 * 24 * 60 * 60,
                        path = "/",
                        httpOnly = true,
                        secure = secureCookies,
                        extensions = mapOf("SameSite" to "Strict"),
                    ),
                )
                call.respond(loginResult.response)
            }

            post("/auth/logout") {
                val token = extractSessionToken(call)
                service.logout(token)
                call.response.cookies.append(
                    Cookie(
                        name = SESSION_COOKIE_NAME,
                        value = "",
                        maxAge = 0,
                        path = "/",
                        httpOnly = true,
                        secure = secureCookies,
                        extensions = mapOf("SameSite" to "Strict"),
                    ),
                )
                call.respond(HttpStatusCode.NoContent)
            }

            get("/auth/me") {
                val auth = service.authenticate(extractSessionToken(call), requirePasswordChanged = false)
                call.respond(auth.user)
            }

            post("/auth/change-password") {
                val auth = service.authenticate(extractSessionToken(call), requirePasswordChanged = false)
                val req = call.receive<ChangePasswordRequest>()
                call.respond(service.changePassword(auth.user, auth.token, req))
            }

            get("/recipients") {
                val auth = service.authenticate(extractSessionToken(call))
                call.respond(service.listRecipients(auth.user))
            }

            get("/recipients/{id}/notes") {
                val auth = service.authenticate(extractSessionToken(call))
                val recipientId = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "받을 사람 ID가 빠져 있어요.")
                call.respond(service.listNotesForRecipient(recipientId, auth.user))
            }

            post("/recipients/{id}/notes") {
                val auth = service.authenticate(extractSessionToken(call))
                val recipientId = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "받을 사람 ID가 빠져 있어요.")
                val req = call.receive<CreateOrUpdateNoteRequest>()
                call.respond(HttpStatusCode.Created, service.createNote(recipientId, auth.user, req))
            }

            get("/notes/mine") {
                val auth = service.authenticate(extractSessionToken(call))
                call.respond(service.listMyNotes(auth.user))
            }

            put("/notes/{id}") {
                val auth = service.authenticate(extractSessionToken(call))
                val noteId = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "편지 ID가 빠져 있어요.")
                val req = call.receive<CreateOrUpdateNoteRequest>()
                call.respond(service.updateNote(noteId, auth.user, req))
            }

            delete("/notes/{id}") {
                val auth = service.authenticate(extractSessionToken(call))
                val noteId = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "편지 ID가 빠져 있어요.")
                service.deleteNote(noteId, auth.user)
                call.respond(HttpStatusCode.NoContent)
            }

            put("/notes/{id}/reply") {
                val auth = service.authenticate(extractSessionToken(call))
                val noteId = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "편지 ID가 빠져 있어요.")
                val req = call.receive<UpsertReplyRequest>()
                call.respond(service.upsertReply(noteId, auth.user, req))
            }

            delete("/notes/{id}/reply") {
                val auth = service.authenticate(extractSessionToken(call))
                val noteId = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "편지 ID가 빠져 있어요.")
                service.deleteReply(noteId, auth.user)
                call.respond(HttpStatusCode.NoContent)
            }

            get("/notifications/replies") {
                val auth = service.authenticate(extractSessionToken(call))
                call.respond(service.listReplyNotifications(auth.user))
            }

            post("/notifications/replies/{id}/read") {
                val auth = service.authenticate(extractSessionToken(call))
                val id = call.parameters["id"]
                    ?: throw ApiException(HttpStatusCode.BadRequest, "알림 ID가 빠져 있어요.")
                service.markReplyNotificationRead(auth.user, id)
                call.respond(HttpStatusCode.NoContent)
            }

            post("/notifications/replies/read-all") {
                val auth = service.authenticate(extractSessionToken(call))
                service.markAllReplyNotificationsRead(auth.user)
                call.respond(HttpStatusCode.NoContent)
            }

            route("/admin") {
                post("/recipients") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val req = call.receive<CreateRecipientRequest>()
                    call.respond(HttpStatusCode.Created, service.createRecipient(auth.user, req))
                }

                delete("/recipients/{id}") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val id = call.parameters["id"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "받을 사람 ID가 빠져 있어요.")
                    service.deleteRecipient(auth.user, id)
                    call.respond(HttpStatusCode.NoContent)
                }

                get("/users") {
                    val auth = service.authenticate(extractSessionToken(call))
                    call.respond(service.listUsersAdmin(auth.user))
                }

                post("/users") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val req = call.receive<CreateUserRequest>()
                    call.respond(HttpStatusCode.Created, service.createUserAdmin(auth.user, req))
                }

                post("/users/bulk") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val req = call.receive<BulkCreateUsersRequest>()
                    call.respond(HttpStatusCode.Created, service.bulkCreateUsersAdmin(auth.user, req))
                }

                post("/users/{id}/reset-password") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val id = call.parameters["id"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "계정 ID가 빠져 있어요.")
                    call.respond(service.resetUserPasswordAdmin(auth.user, auth.token, id))
                }

                put("/users/{id}/early-unlock") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val id = call.parameters["id"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "계정 ID가 빠져 있어요.")
                    val req = call.receive<UpdateUserEarlyUnlockRequest>()
                    call.respond(service.updateUserEarlyUnlockAdmin(auth.user, id, req))
                }

                get("/notes") {
                    val auth = service.authenticate(extractSessionToken(call))
                    call.respond(service.listNotesAdmin(auth.user))
                }

                delete("/notes/{id}") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val id = call.parameters["id"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "편지 ID가 빠져 있어요.")
                    service.deleteNoteAdmin(auth.user, id)
                    call.respond(HttpStatusCode.NoContent)
                }

                delete("/replies/{id}") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val id = call.parameters["id"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "답장 ID가 빠져 있어요.")
                    service.deleteReplyAdmin(auth.user, id)
                    call.respond(HttpStatusCode.NoContent)
                }

                post("/moderation/run") {
                    val auth = service.authenticate(extractSessionToken(call))
                    call.respond(service.runModerationNowAdmin(auth.user))
                }

                post("/moderation/approve/{type}/{id}") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val type = call.parameters["type"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "대상 종류가 빠져 있어요.")
                    val id = call.parameters["id"]
                        ?: throw ApiException(HttpStatusCode.BadRequest, "대상 ID가 빠져 있어요.")
                    val isReply = when (type) {
                        "note" -> false
                        "reply" -> true
                        else -> throw ApiException(HttpStatusCode.BadRequest, "잘못된 대상 종류예요.")
                    }
                    service.approveModeratedItemAdmin(auth.user, isReply, id)
                    call.respond(HttpStatusCode.NoContent)
                }

                put("/settings/writing-lock") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val req = call.receive<UpdateWritingLockRequest>()
                    call.respond(service.updateWritingLock(auth.user, req))
                }

                put("/settings/timezone-offset") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val req = call.receive<UpdateTimezoneOffsetRequest>()
                    call.respond(service.updateTimezoneOffset(auth.user, req))
                }

                get("/settings/moderation") {
                    val auth = service.authenticate(extractSessionToken(call))
                    call.respond(service.getModerationSettingsAdmin(auth.user))
                }

                put("/settings/moderation") {
                    val auth = service.authenticate(extractSessionToken(call))
                    val req = call.receive<UpdateModerationSettingsRequest>()
                    call.respond(service.updateModerationSettingsAdmin(auth.user, req))
                }
            }
        }
    }
}

private fun extractSessionToken(call: ApplicationCall): String? {
    val cookieToken = call.request.cookies[SESSION_COOKIE_NAME]?.takeIf { it.isNotBlank() }
    if (cookieToken != null) return cookieToken

    val header = call.request.headers[HttpHeaders.Authorization] ?: return null
    if (!header.startsWith("Bearer ", ignoreCase = true)) return null
    return header.substring(7).trim()
}

private fun isLoopbackAddress(address: String): Boolean {
    val clean = address.trim().lowercase()
    return clean == "127.0.0.1" || clean == "::1" || clean == "0:0:0:0:0:0:0:1" || clean == "localhost"
}

private fun resolveClientIp(call: ApplicationCall): String {
    val remote = call.request.local.remoteAddress.trim()
    if (isLoopbackAddress(remote)) {
        val xff = call.request.headers["X-Forwarded-For"]
        val lastHop = xff?.split(",")
            ?.map { it.trim() }
            ?.lastOrNull { it.isNotEmpty() }
        if (lastHop != null) return lastHop
    }
    return remote.ifEmpty { "unknown" }
}

private fun isAllowedOrigin(call: ApplicationCall, originHeader: String): Boolean {
    val originUri = runCatching { URI.create(originHeader.trim()) }.getOrNull() ?: return false
    val scheme = originUri.scheme?.lowercase() ?: return false
    if (scheme != "http" && scheme != "https") return false
    val originHost = originUri.host ?: return false

    val remote = call.request.local.remoteAddress.trim()
    val rawHostHeader = if (isLoopbackAddress(remote)) {
        call.request.headers["X-Forwarded-Host"]
            ?.substringBefore(",")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: call.request.headers[HttpHeaders.Host]
    } else {
        call.request.headers[HttpHeaders.Host]
    } ?: return false

    val expectedUri = runCatching { URI.create("http://${rawHostHeader.trim()}") }.getOrNull() ?: return false
    val expectedHost = expectedUri.host ?: return false
    if (!originHost.equals(expectedHost, ignoreCase = true)) return false

    val expectedPort = expectedUri.port
    if (expectedPort != -1) {
        val originEffectivePort = if (originUri.port != -1) originUri.port else if (scheme == "https") 443 else 80
        return originEffectivePort == expectedPort
    }
    return originUri.port == -1 || originUri.port == 80 || originUri.port == 443
}
