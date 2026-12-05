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

private const val SESSION_COOKIE_NAME = "snowdrop_session"

private val CSP_POLICY = listOf(
    "default-src 'self'",
    "script-src 'self' 'wasm-unsafe-eval' https://www.youtube.com https://s.ytimg.com",
    "style-src 'self' 'unsafe-inline'",
    "frame-src https://www.youtube.com https://www.youtube-nocookie.com",
    "img-src 'self' data: https://i.ytimg.com",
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
        if (call.request.path().startsWith("/fonts/")) {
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
                val clientIp = call.request.local.remoteAddress
                val loginResponse = service.login(req, clientIp)
                call.response.cookies.append(
                    Cookie(
                        name = SESSION_COOKIE_NAME,
                        value = loginResponse.token,
                        maxAge = 30 * 24 * 60 * 60,
                        path = "/",
                        httpOnly = true,
                        secure = secureCookies,
                        extensions = mapOf("SameSite" to "Strict"),
                    ),
                )
                call.respond(loginResponse)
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
                val auth = service.authenticate(extractSessionToken(call))
                call.respond(auth.user)
            }

            post("/auth/change-password") {
                val auth = service.authenticate(extractSessionToken(call))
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
