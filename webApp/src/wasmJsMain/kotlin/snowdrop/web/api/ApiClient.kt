package snowdrop.web.api

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.w3c.fetch.Response
import snowdrop.shared.model.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.Promise

private fun jsEncodeURIComponent(value: String): String =
    js("encodeURIComponent(value)")

private fun jsFetchWithCredentials(
    url: String,
    method: String,
    bodyJson: String,
    hasBody: Boolean,
): Promise<Response> = js(
    """
    (function() {
        var headers = {};
        var opts = {
            method: method,
            headers: headers,
            credentials: 'same-origin'
        };
        if (hasBody) {
            headers['Content-Type'] = 'application/json';
            opts.body = bodyJson;
        }
        return window.fetch(url, opts);
    })()
    """,
)

suspend fun <T : JsAny?> Promise<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    then(
        onFulfilled = { value ->
            cont.resume(value)
            null
        },
        onRejected = { err ->
            cont.resumeWithException(RuntimeException(err.toString()))
            null
        },
    )
}

class ApiClientException(val statusCode: Int, override val message: String) : RuntimeException(message)

object ApiClient {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private suspend fun requestRaw(
        path: String,
        method: String = "GET",
        bodyJson: String? = null,
    ): String {
        val response = jsFetchWithCredentials(
            url = path,
            method = method,
            bodyJson = bodyJson ?: "",
            hasBody = bodyJson != null,
        ).awaitResult()

        val text = response.text().awaitResult().toString()
        val status = response.status.toInt()
        if (status !in 200..299) {
            val errorMsg = runCatching {
                json.decodeFromString<ApiErrorDto>(text).message
            }.getOrElse {
                when (status) {
                    401 -> "먼저 로그인해 주세요."
                    403 -> "권한이 없어요."
                    423 -> "지금은 편지 작성이 잠겨 있어요."
                    429 -> "요청이 너무 많아요. 잠시 뒤에 다시 시도해 주세요."
                    else -> "요청을 처리하지 못했어요. ($status)"
                }
            }
            throw ApiClientException(status, errorMsg)
        }
        return text
    }

    suspend fun getStatus(): ServerStatusDto {
        return json.decodeFromString(requestRaw("/api/status"))
    }

    suspend fun login(loginId: String, password: String): LoginResponse {
        val body = json.encodeToString(LoginRequest(loginId, password))
        return json.decodeFromString(requestRaw("/api/auth/login", "POST", body))
    }

    suspend fun logout() {
        runCatching { requestRaw("/api/auth/logout", "POST") }
    }

    suspend fun getMe(): UserInfoDto {
        return json.decodeFromString(requestRaw("/api/auth/me"))
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): UserInfoDto {
        val body = json.encodeToString(ChangePasswordRequest(currentPassword, newPassword))
        return json.decodeFromString(requestRaw("/api/auth/change-password", "POST", body))
    }

    suspend fun listRecipients(): List<RecipientDto> {
        return json.decodeFromString(requestRaw("/api/recipients"))
    }

    suspend fun listNotesForRecipient(recipientId: String): List<NoteDto> {
        val encoded = jsEncodeURIComponent(recipientId)
        return json.decodeFromString(requestRaw("/api/recipients/$encoded/notes"))
    }

    suspend fun listMyNotes(): List<NoteDto> {
        return json.decodeFromString(requestRaw("/api/notes/mine"))
    }

    suspend fun createNote(recipientId: String, req: CreateOrUpdateNoteRequest): NoteDto {
        val encoded = jsEncodeURIComponent(recipientId)
        val body = json.encodeToString(req)
        return json.decodeFromString(requestRaw("/api/recipients/$encoded/notes", "POST", body))
    }

    suspend fun updateNote(noteId: String, req: CreateOrUpdateNoteRequest): NoteDto {
        val encoded = jsEncodeURIComponent(noteId)
        val body = json.encodeToString(req)
        return json.decodeFromString(requestRaw("/api/notes/$encoded", "PUT", body))
    }

    suspend fun deleteNote(noteId: String) {
        val encoded = jsEncodeURIComponent(noteId)
        requestRaw("/api/notes/$encoded", "DELETE")
    }

    suspend fun upsertReply(noteId: String, req: UpsertReplyRequest): ReplyDto {
        val encoded = jsEncodeURIComponent(noteId)
        val body = json.encodeToString(req)
        return json.decodeFromString(requestRaw("/api/notes/$encoded/reply", "PUT", body))
    }

    suspend fun deleteReply(noteId: String) {
        val encoded = jsEncodeURIComponent(noteId)
        requestRaw("/api/notes/$encoded/reply", "DELETE")
    }

    suspend fun listReplyNotifications(): List<ReplyNotificationDto> {
        return json.decodeFromString(requestRaw("/api/notifications/replies"))
    }

    suspend fun markReplyNotificationRead(id: String) {
        val encoded = jsEncodeURIComponent(id)
        requestRaw("/api/notifications/replies/$encoded/read", "POST")
    }

    suspend fun markAllReplyNotificationsRead() {
        requestRaw("/api/notifications/replies/read-all", "POST")
    }

    // --- Admin ---

    suspend fun createRecipient(userId: String): RecipientDto {
        val body = json.encodeToString(CreateRecipientRequest(userId))
        return json.decodeFromString(requestRaw("/api/admin/recipients", "POST", body))
    }

    suspend fun deleteRecipient(recipientId: String) {
        val encoded = jsEncodeURIComponent(recipientId)
        requestRaw("/api/admin/recipients/$encoded", "DELETE")
    }

    suspend fun listUsers(): List<AdminUserSummaryDto> {
        return json.decodeFromString(requestRaw("/api/admin/users"))
    }

    suspend fun createUser(
        displayName: String,
        isAdmin: Boolean,
        addAsRecipient: Boolean,
    ): CreatedAccountCredentialDto {
        val body = json.encodeToString(CreateUserRequest(displayName, isAdmin, addAsRecipient))
        return json.decodeFromString(requestRaw("/api/admin/users", "POST", body))
    }

    suspend fun bulkCreateUsers(
        rawLinesText: String,
        isAdmin: Boolean,
        addAsRecipient: Boolean,
    ): BulkCreateUsersResponse {
        val body = json.encodeToString(BulkCreateUsersRequest(rawLinesText, isAdmin, addAsRecipient))
        return json.decodeFromString(requestRaw("/api/admin/users/bulk", "POST", body))
    }

    suspend fun resetUserPasswordAdmin(userId: String): CreatedAccountCredentialDto {
        val encoded = jsEncodeURIComponent(userId)
        return json.decodeFromString(requestRaw("/api/admin/users/$encoded/reset-password", "POST"))
    }

    suspend fun updateUserEarlyUnlock(
        userId: String,
        earlyUnlockNotes: Boolean,
        earlyUnlockReplies: Boolean,
        notifyOnReply: Boolean = false,
    ): AdminUserSummaryDto {
        val encoded = jsEncodeURIComponent(userId)
        val body = json.encodeToString(
            UpdateUserEarlyUnlockRequest(
                earlyUnlockNotes = earlyUnlockNotes,
                earlyUnlockReplies = earlyUnlockReplies,
                notifyOnReply = notifyOnReply,
            ),
        )
        return json.decodeFromString(requestRaw("/api/admin/users/$encoded/early-unlock", "PUT", body))
    }

    suspend fun listAllNotesAdmin(): List<AdminNoteDto> {
        return json.decodeFromString(requestRaw("/api/admin/notes"))
    }

    suspend fun deleteNoteAdmin(noteId: String) {
        val encoded = jsEncodeURIComponent(noteId)
        requestRaw("/api/admin/notes/$encoded", "DELETE")
    }

    suspend fun deleteReplyAdmin(replyId: String) {
        val encoded = jsEncodeURIComponent(replyId)
        requestRaw("/api/admin/replies/$encoded", "DELETE")
    }

    suspend fun runModerationNowAdmin(): ModerationRunResultDto {
        return json.decodeFromString(requestRaw("/api/admin/moderation/run", "POST"))
    }

    suspend fun approveModeratedItemAdmin(isReply: Boolean, id: String) {
        val type = if (isReply) "reply" else "note"
        val encoded = jsEncodeURIComponent(id)
        requestRaw("/api/admin/moderation/approve/$type/$encoded", "POST")
    }

    suspend fun updateWritingLock(locked: Boolean): ServerStatusDto {
        val body = json.encodeToString(UpdateWritingLockRequest(locked))
        return json.decodeFromString(requestRaw("/api/admin/settings/writing-lock", "PUT", body))
    }

    suspend fun updateTimezoneOffset(offsetMinutes: Int): ServerStatusDto {
        val body = json.encodeToString(UpdateTimezoneOffsetRequest(offsetMinutes))
        return json.decodeFromString(requestRaw("/api/admin/settings/timezone-offset", "PUT", body))
    }

    suspend fun getModerationSettingsAdmin(): AdminModerationSettingsDto {
        return json.decodeFromString(requestRaw("/api/admin/settings/moderation"))
    }

    suspend fun updateModerationSettingsAdmin(
        apiKey: String?,
        clearApiKey: Boolean,
        model: String,
    ): AdminModerationSettingsDto {
        val body = json.encodeToString(
            UpdateModerationSettingsRequest(
                apiKey = apiKey,
                clearApiKey = clearApiKey,
                model = model,
            ),
        )
        return json.decodeFromString(requestRaw("/api/admin/settings/moderation", "PUT", body))
    }
}
