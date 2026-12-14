package snowdrop.web.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.browser.document
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import snowdrop.shared.model.*
import snowdrop.web.api.ApiClient
import snowdrop.web.audio.BgmPlayer
import snowdrop.web.font.FontLoader
import snowdrop.web.notification.BrowserNotifier
import kotlin.time.TimeSource

private sealed interface ActiveModal {
    data object None : ActiveModal
    data object RecipientsList : ActiveModal
    data class RecipientNotes(val recipient: RecipientDto) : ActiveModal
    data class NoteEditor(
        val recipientId: String,
        val recipientName: String,
        val editingNote: NoteDto?,
        val returnToRecipient: RecipientDto?,
        val returnToMyNotes: Boolean,
    ) : ActiveModal
    data class ReplyEditor(
        val note: NoteDto,
        val returnToRecipient: RecipientDto,
    ) : ActiveModal
    data object MyNotes : ActiveModal
    data object Admin : ActiveModal
    data class ChangePassword(val isFirstLoginPrompt: Boolean) : ActiveModal
}

private fun snowdropTypography(fontFamily: FontFamily): Typography {
    val d = Typography()
    return Typography(
        displayLarge = d.displayLarge.copy(fontFamily = fontFamily),
        displayMedium = d.displayMedium.copy(fontFamily = fontFamily),
        displaySmall = d.displaySmall.copy(fontFamily = fontFamily),
        headlineLarge = d.headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = d.headlineMedium.copy(fontFamily = fontFamily),
        headlineSmall = d.headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = d.titleLarge.copy(fontFamily = fontFamily),
        titleMedium = d.titleMedium.copy(fontFamily = fontFamily),
        titleSmall = d.titleSmall.copy(fontFamily = fontFamily),
        bodyLarge = d.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = d.bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = d.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = d.labelLarge.copy(fontFamily = fontFamily),
        labelMedium = d.labelMedium.copy(fontFamily = fontFamily),
        labelSmall = d.labelSmall.copy(fontFamily = fontFamily),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun App() {
    val scope = rememberCoroutineScope()

    var serverStatus by remember { mutableStateOf<ServerStatusDto?>(null) }
    var syncServerMillis by remember { mutableStateOf(0L) }
    var syncMark by remember { mutableStateOf(TimeSource.Monotonic.markNow()) }
    var displayServerMillis by remember { mutableStateOf(0L) }

    var currentUser by remember { mutableStateOf<UserInfoDto?>(null) }
    var recipients by remember { mutableStateOf<List<RecipientDto>>(emptyList()) }

    var activeModal by remember { mutableStateOf<ActiveModal>(ActiveModal.None) }
    var modalNotes by remember { mutableStateOf<List<NoteDto>>(emptyList()) }
    var modalLoading by remember { mutableStateOf(false) }
    var modalError by remember { mutableStateOf<String?>(null) }

    var loginLoading by remember { mutableStateOf(false) }
    var loginError by remember { mutableStateOf<String?>(null) }
    var isBootstrapping by remember { mutableStateOf(true) }
    var isBgmMuted by remember { mutableStateOf(BgmPlayer.isMuted()) }
    var replyNotifications by remember { mutableStateOf<List<ReplyNotificationDto>>(emptyList()) }
    var notifPermission by remember { mutableStateOf(BrowserNotifier.permissionState()) }
    val shownBrowserNotifIds = remember { mutableSetOf<String>() }

    fun applyStatus(status: ServerStatusDto) {
        serverStatus = status
        syncServerMillis = status.serverEpochMillis
        syncMark = TimeSource.Monotonic.markNow()
        displayServerMillis = status.serverEpochMillis
    }

    suspend fun openRecipientModal(recipient: RecipientDto) {
        activeModal = ActiveModal.RecipientNotes(recipient)
        modalLoading = true
        modalError = null
        runCatching { ApiClient.listNotesForRecipient(recipient.id) }
            .onSuccess { modalNotes = it }
            .onFailure { modalError = it.message ?: "불러오지 못했어요." }
        modalLoading = false
    }

    suspend fun openMyNotesModal() {
        activeModal = ActiveModal.MyNotes
        modalLoading = true
        modalError = null
        runCatching { ApiClient.listMyNotes() }
            .onSuccess { modalNotes = it }
            .onFailure { modalError = it.message ?: "불러오지 못했어요." }
        modalLoading = false
    }

    suspend fun deliverBrowserNotifications(items: List<ReplyNotificationDto>): List<ReplyNotificationDto> {
        notifPermission = BrowserNotifier.permissionState()
        if (notifPermission != "granted") {
            return items
        }
        val remaining = mutableListOf<ReplyNotificationDto>()
        for (item in items) {
            if (!shownBrowserNotifIds.add(item.id)) {
                continue
            }
            val shown = BrowserNotifier.showReplyNotification(
                title = "ローリングペーパー",
                body = "${formatHonorific(item.senderDisplayName)}의 답장이 도착했어요.",
                tag = "snowdrop-reply-${item.id}",
                onClick = { scope.launch { openMyNotesModal() } },
            )
            if (shown) {
                runCatching { ApiClient.markReplyNotificationRead(item.id) }
            } else {
                shownBrowserNotifIds.remove(item.id)
                remaining.add(item)
            }
        }
        return remaining
    }

    suspend fun refreshNotificationsIfEnabled(user: UserInfoDto?) {
        notifPermission = BrowserNotifier.permissionState()
        if (user != null && user.earlyUnlockReplies && user.notifyOnReply) {
            runCatching { ApiClient.listReplyNotifications() }
                .onSuccess { fetched ->
                    replyNotifications = deliverBrowserNotifications(fetched)
                }
        } else {
            replyNotifications = emptyList()
        }
    }

    suspend fun refreshAuthenticatedData() {
        runCatching { ApiClient.getStatus() }.onSuccess(::applyStatus)
        if (currentUser != null) {
            runCatching { ApiClient.getMe() }.onSuccess {
                currentUser = it
                refreshNotificationsIfEnabled(it)
            }
            runCatching { ApiClient.listRecipients() }.onSuccess { recipients = it }
        }
    }

    // Bootstrap Pretendard JP UI font + default handwriting font + session cookie + status before revealing UI
    LaunchedEffect(Unit) {
        coroutineScope {
            val uiFontJob = async { FontLoader.preloadUiFont() }
            val defaultHandwritingJob = async { FontLoader.preloadFont(HandwritingFont.GOM_SIN) }
            val statusJob = async { runCatching { ApiClient.getStatus() }.getOrNull() }
            val meJob = async { runCatching { ApiClient.getMe() }.getOrNull() }

            uiFontJob.await()
            defaultHandwritingJob.await()
            statusJob.await()?.let(::applyStatus)
            val user = meJob.await()
            if (user != null) {
                currentUser = user
                if (!user.isAdmin && user.mustChangePassword) {
                    activeModal = ActiveModal.ChangePassword(isFirstLoginPrompt = true)
                } else {
                    runCatching { ApiClient.listRecipients() }.onSuccess { recipients = it }
                    refreshNotificationsIfEnabled(user)
                }
            }
        }
        isBootstrapping = false
        document.getElementById("loading-splash")?.let { splash ->
            splash.parentNode?.removeChild(splash)
        }
    }

    // Apply global YouTube BGM for current user (or default when logged out)
    val activeBgmVideoId = currentUser?.bgmVideoId ?: serverStatus?.defaultBgmVideoId
    LaunchedEffect(activeBgmVideoId) {
        if (!activeBgmVideoId.isNullOrBlank()) {
            BgmPlayer.setVideo(activeBgmVideoId)
        }
    }

    // Background server status sync (no timer displayed)
    LaunchedEffect(Unit) {
        var secondsSinceSync = 0
        while (true) {
            delay(1000)
            if (serverStatus != null) {
                val nowServer = syncServerMillis + syncMark.elapsedNow().inWholeMilliseconds
                displayServerMillis = nowServer
                val crossedUnlock = !(serverStatus?.isUnlocked ?: true) &&
                    nowServer >= (serverStatus?.unlockEpochMillis ?: Long.MAX_VALUE)
                val crossedReplyUnlock = !(serverStatus?.isReplyUnlocked ?: true) &&
                    nowServer >= (serverStatus?.replyUnlockEpochMillis ?: Long.MAX_VALUE)
                secondsSinceSync++
                if (secondsSinceSync >= 20 || crossedUnlock || crossedReplyUnlock) {
                    secondsSinceSync = 0
                    runCatching { ApiClient.getStatus() }.onSuccess(::applyStatus)
                    if (currentUser != null) {
                        runCatching { ApiClient.getMe() }.onSuccess { updated ->
                            currentUser = updated
                            refreshNotificationsIfEnabled(updated)
                        }
                    }
                }
            }
        }
    }

    val status = serverStatus
    val globalUnlocked = status != null && (status.isUnlocked || displayServerMillis >= status.unlockEpochMillis)
    val globalReplyUnlocked = status != null &&
        (status.isReplyUnlocked || displayServerMillis >= status.replyUnlockEpochMillis)
    val effectiveReplyUnlocked = globalReplyUnlocked || (currentUser?.earlyUnlockReplies == true)
    val isRecipientUnlocked: (RecipientDto) -> Boolean = { rec ->
        globalUnlocked || (currentUser?.earlyUnlockNotes == true && rec.userId == currentUser?.id)
    }

    // Auto-refresh open modal and recipient counts when unlock or early-unlock state changes
    LaunchedEffect(
        globalUnlocked,
        globalReplyUnlocked,
        currentUser?.earlyUnlockNotes,
        currentUser?.earlyUnlockReplies,
    ) {
        if (currentUser != null) {
            refreshAuthenticatedData()
            val modal = activeModal
            if (modal is ActiveModal.RecipientNotes) {
                runCatching { ApiClient.listNotesForRecipient(modal.recipient.id) }
                    .onSuccess { modalNotes = it }
            } else if (modal is ActiveModal.MyNotes) {
                runCatching { ApiClient.listMyNotes() }
                    .onSuccess { modalNotes = it }
            }
        }
    }

    val uiFontFamily = FontLoader.uiFontFamily
    if (isBootstrapping || uiFontFamily == null) {
        Box(modifier = Modifier.fillMaxSize().background(Color(0xFF060B1A)))
        return
    }
    val appTypography = remember(uiFontFamily) { snowdropTypography(uiFontFamily) }

    MaterialTheme(typography = appTypography) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isCompact = maxWidth < 600.dp

            WinterNightScene(
                recipients = if (currentUser != null) recipients else emptyList(),
                isRecipientUnlocked = isRecipientUnlocked,
                onRecipientClick = { recipient ->
                    if (currentUser != null) {
                        scope.launch { openRecipientModal(recipient) }
                    }
                },
                onShowAllRecipients = {
                    if (currentUser != null) {
                        activeModal = ActiveModal.RecipientsList
                    }
                },
            )

            // Responsive top navigation bar (1 row on tablet/desktop, 2 wrapping rows on compact mobile)
            val navControls: @Composable () -> Unit = {
                TextButton(
                    onClick = { isBgmMuted = BgmPlayer.toggleMute() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (isBgmMuted) "BGM 꺼짐" else "BGM 켜짐",
                        color = if (isBgmMuted) Color(0xFF9CB8D9) else Color(0xFFFFE58F),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (currentUser != null) {
                    val user = currentUser!!
                    Text(
                        text = formatHonorific(user.displayName),
                        color = Color(0xFFF5F9FF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    TextButton(
                        onClick = { activeModal = ActiveModal.RecipientsList },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("받을 사람", color = Color(0xFFCDE2FA), fontSize = 12.sp)
                    }
                    if (!user.isAdmin) {
                        TextButton(
                            onClick = {
                                modalError = null
                                activeModal = ActiveModal.ChangePassword(isFirstLoginPrompt = false)
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("비밀번호 변경", color = Color(0xFFCDE2FA), fontSize = 12.sp)
                        }
                    }
                    TextButton(
                        onClick = { scope.launch { openMyNotesModal() } },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("내 편지", color = Color(0xFFCDE2FA), fontSize = 12.sp)
                    }
                    if (user.earlyUnlockReplies && user.notifyOnReply && notifPermission == "default") {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    notifPermission = BrowserNotifier.requestPermission()
                                    if (notifPermission == "granted" && replyNotifications.isNotEmpty()) {
                                        replyNotifications = deliverBrowserNotifications(replyNotifications)
                                    }
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("알림 허용", color = Color(0xFFFFDF80), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (user.isAdmin) {
                        Button(
                            onClick = { activeModal = ActiveModal.Admin },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
                        ) {
                            Text("관리", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                ApiClient.logout()
                                currentUser = null
                                recipients = emptyList()
                                replyNotifications = emptyList()
                                shownBrowserNotifIds.clear()
                                activeModal = ActiveModal.None
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("로그아웃", color = Color(0xFFFFB8C0), fontSize = 12.sp)
                    }
                }
            }

            if (isCompact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .align(Alignment.TopCenter),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xBB0A172E))
                            .border(1.dp, Color(0x44A0C3EC), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "ローリングペーパー",
                            color = Color(0xFFF6FAFF),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (status?.isWritingLocked == true) {
                            Text(
                                text = "잠김",
                                color = Color(0xFFFFB2BA),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xBB0A172E))
                            .border(1.dp, Color(0x44A0C3EC), RoundedCornerShape(14.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        navControls()
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp)
                        .align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xBB0A172E))
                            .border(1.dp, Color(0x44A0C3EC), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "ローリングペーパー",
                            color = Color(0xFFF6FAFF),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (status?.isWritingLocked == true) {
                            Text(
                                text = "잠김",
                                color = Color(0xFFFFB2BA),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xBB0A172E))
                            .border(1.dp, Color(0x44A0C3EC), RoundedCornerShape(14.dp))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        navControls()
                    }
                }
            }

            // Login overlay
            if (!isBootstrapping && currentUser == null) {
                LoginOverlay(
                    isLoading = loginLoading,
                    errorMessage = loginError,
                    onLogin = { loginId, password ->
                        scope.launch {
                            loginLoading = true
                            loginError = null
                            runCatching { ApiClient.login(loginId, password) }
                                .onSuccess { res ->
                                    currentUser = res.user
                                    applyStatus(res.status)
                                    if (!res.user.isAdmin && res.user.mustChangePassword) {
                                        recipients = emptyList()
                                        replyNotifications = emptyList()
                                        modalError = null
                                        activeModal = ActiveModal.ChangePassword(isFirstLoginPrompt = true)
                                    } else {
                                        recipients = ApiClient.listRecipients()
                                        refreshNotificationsIfEnabled(res.user)
                                    }
                                }
                                .onFailure { err ->
                                    loginError = err.message ?: "로그인하지 못했어요."
                                }
                            loginLoading = false
                        }
                    },
                )
            }

            if (replyNotifications.isNotEmpty() && currentUser != null && activeModal == ActiveModal.None) {
                val first = replyNotifications.first()
                val extra = if (replyNotifications.size > 1) " (외 ${replyNotifications.size - 1}건)" else ""
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 20.dp)
                        .widthIn(max = 460.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xF0152B4F))
                        .border(1.dp, Color(0x99FFDF80), RoundedCornerShape(16.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${formatHonorific(first.senderDisplayName)}의 답장이 도착했어요$extra",
                        color = Color(0xFFFFF5D4),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (notifPermission == "default") {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        notifPermission = BrowserNotifier.requestPermission()
                                        if (notifPermission == "granted" && replyNotifications.isNotEmpty()) {
                                            replyNotifications = deliverBrowserNotifications(replyNotifications)
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("알림 허용", color = Color(0xFFA7E3FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching { ApiClient.markAllReplyNotificationsRead() }
                                    replyNotifications = emptyList()
                                    openMyNotesModal()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("확인", color = Color(0xFFFFDF80), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching { ApiClient.markAllReplyNotificationsRead() }
                                    replyNotifications = emptyList()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("닫기", color = Color(0xFFCDE0F7), fontSize = 12.sp)
                        }
                    }
                }
            }

            // Topmost active modal
            when (val modal = activeModal) {
                ActiveModal.None -> Unit

                ActiveModal.RecipientsList -> {
                    RecipientsListModal(
                        recipients = recipients,
                        isRecipientUnlocked = isRecipientUnlocked,
                        onSelectRecipient = { selected ->
                            scope.launch { openRecipientModal(selected) }
                        },
                        onClose = { activeModal = ActiveModal.None },
                    )
                }

                is ActiveModal.RecipientNotes -> {
                    RecipientNotesModal(
                        recipient = modal.recipient,
                        currentUserId = currentUser?.id.orEmpty(),
                        notes = modalNotes,
                        isLoading = modalLoading,
                        errorMessage = modalError,
                        isUnlocked = isRecipientUnlocked(modal.recipient),
                        isReplyUnlocked = effectiveReplyUnlocked,
                        isWritingLocked = status?.isWritingLocked == true,
                        onWriteNew = {
                            modalError = null
                            activeModal = ActiveModal.NoteEditor(
                                recipientId = modal.recipient.id,
                                recipientName = modal.recipient.name,
                                editingNote = null,
                                returnToRecipient = modal.recipient,
                                returnToMyNotes = false,
                            )
                        },
                        onEditNote = { note ->
                            modalError = null
                            activeModal = ActiveModal.NoteEditor(
                                recipientId = modal.recipient.id,
                                recipientName = modal.recipient.name,
                                editingNote = note,
                                returnToRecipient = modal.recipient,
                                returnToMyNotes = false,
                            )
                        },
                        onDeleteNote = { note ->
                            scope.launch {
                                modalLoading = true
                                modalError = null
                                runCatching { ApiClient.deleteNote(note.id) }
                                    .onSuccess {
                                        refreshAuthenticatedData()
                                        openRecipientModal(modal.recipient)
                                    }
                                    .onFailure { err ->
                                        modalError = err.message ?: "삭제하지 못했어요."
                                        modalLoading = false
                                    }
                            }
                        },
                        onReplyNote = { note ->
                            modalError = null
                            activeModal = ActiveModal.ReplyEditor(
                                note = note,
                                returnToRecipient = modal.recipient,
                            )
                        },
                        onDeleteReply = { note ->
                            scope.launch {
                                modalLoading = true
                                modalError = null
                                runCatching { ApiClient.deleteReply(note.id) }
                                    .onSuccess {
                                        refreshAuthenticatedData()
                                        openRecipientModal(modal.recipient)
                                    }
                                    .onFailure { err ->
                                        modalError = err.message ?: "삭제하지 못했어요."
                                        modalLoading = false
                                    }
                            }
                        },
                        onClose = { activeModal = ActiveModal.None },
                    )
                }

                is ActiveModal.NoteEditor -> {
                    NoteEditorModal(
                        recipientName = modal.recipientName,
                        editingNote = modal.editingNote,
                        isSaving = modalLoading,
                        errorMessage = modalError,
                        onSave = { content, isAnonymous, design, font ->
                            scope.launch {
                                modalLoading = true
                                modalError = null
                                val req = CreateOrUpdateNoteRequest(
                                    content = content,
                                    isAnonymous = isAnonymous,
                                    paperDesign = design,
                                    font = font,
                                )
                                val result = runCatching {
                                    if (modal.editingNote == null) {
                                        ApiClient.createNote(modal.recipientId, req)
                                    } else {
                                        ApiClient.updateNote(modal.editingNote.id, req)
                                    }
                                }
                                result.onSuccess {
                                    refreshAuthenticatedData()
                                    when {
                                        modal.returnToRecipient != null -> openRecipientModal(modal.returnToRecipient)
                                        modal.returnToMyNotes -> openMyNotesModal()
                                        else -> activeModal = ActiveModal.None
                                    }
                                }.onFailure { err ->
                                    modalError = err.message ?: "저장하지 못했어요."
                                    modalLoading = false
                                }
                            }
                        },
                        onDelete = modal.editingNote?.let { targetNote ->
                            {
                                scope.launch {
                                    modalLoading = true
                                    modalError = null
                                    runCatching { ApiClient.deleteNote(targetNote.id) }
                                        .onSuccess {
                                            refreshAuthenticatedData()
                                            when {
                                                modal.returnToRecipient != null -> openRecipientModal(modal.returnToRecipient)
                                                modal.returnToMyNotes -> openMyNotesModal()
                                                else -> activeModal = ActiveModal.None
                                            }
                                        }
                                        .onFailure { err ->
                                            modalError = err.message ?: "삭제하지 못했어요."
                                            modalLoading = false
                                        }
                                }
                            }
                        },
                        onClose = {
                            scope.launch {
                                modalError = null
                                when {
                                    modal.returnToRecipient != null -> openRecipientModal(modal.returnToRecipient)
                                    modal.returnToMyNotes -> openMyNotesModal()
                                    else -> activeModal = ActiveModal.None
                                }
                            }
                        },
                    )
                }

                is ActiveModal.ReplyEditor -> {
                    ReplyEditorModal(
                        note = modal.note,
                        currentUserName = currentUser?.displayName.orEmpty(),
                        isSaving = modalLoading,
                        errorMessage = modalError,
                        onSave = { content, design, font ->
                            scope.launch {
                                modalLoading = true
                                modalError = null
                                val req = UpsertReplyRequest(
                                    content = content,
                                    paperDesign = design,
                                    font = font,
                                )
                                runCatching { ApiClient.upsertReply(modal.note.id, req) }
                                    .onSuccess {
                                        openRecipientModal(modal.returnToRecipient)
                                    }
                                    .onFailure { err ->
                                        modalError = err.message ?: "저장하지 못했어요."
                                        modalLoading = false
                                    }
                            }
                        },
                        onDelete = if (modal.note.reply != null) {
                            {
                                scope.launch {
                                    modalLoading = true
                                    modalError = null
                                    runCatching { ApiClient.deleteReply(modal.note.id) }
                                        .onSuccess {
                                            openRecipientModal(modal.returnToRecipient)
                                        }
                                        .onFailure { err ->
                                            modalError = err.message ?: "삭제하지 못했어요."
                                            modalLoading = false
                                        }
                                }
                            }
                        } else {
                            null
                        },
                        onClose = {
                            scope.launch {
                                modalError = null
                                openRecipientModal(modal.returnToRecipient)
                            }
                        },
                    )
                }

                ActiveModal.MyNotes -> {
                    MyNotesModal(
                        notes = modalNotes,
                        isLoading = modalLoading,
                        isUnlocked = globalUnlocked,
                        isNoteRecipientUnlocked = { note ->
                            globalUnlocked || (
                                currentUser?.earlyUnlockNotes == true &&
                                    recipients.any { it.id == note.recipientId && it.userId == currentUser?.id }
                                )
                        },
                        isReplyUnlocked = effectiveReplyUnlocked,
                        isWritingLocked = status?.isWritingLocked == true,
                        onEditNote = { note ->
                            modalError = null
                            activeModal = ActiveModal.NoteEditor(
                                recipientId = note.recipientId,
                                recipientName = note.recipientName,
                                editingNote = note,
                                returnToRecipient = null,
                                returnToMyNotes = true,
                            )
                        },
                        onDeleteNote = { note ->
                            scope.launch {
                                modalLoading = true
                                modalError = null
                                runCatching { ApiClient.deleteNote(note.id) }
                                    .onSuccess {
                                        refreshAuthenticatedData()
                                        openMyNotesModal()
                                    }
                                    .onFailure { err ->
                                        modalError = err.message ?: "삭제하지 못했어요."
                                        modalLoading = false
                                    }
                            }
                        },
                        onClose = { activeModal = ActiveModal.None },
                    )
                }

                ActiveModal.Admin -> {
                    if (status != null) {
                        AdminModal(
                            status = status,
                            recipients = recipients,
                            onDataChanged = {
                                scope.launch { refreshAuthenticatedData() }
                            },
                            onStatusChanged = { updated ->
                                applyStatus(updated)
                            },
                            onClose = { activeModal = ActiveModal.None },
                        )
                    }
                }

                is ActiveModal.ChangePassword -> {
                    ChangePasswordModal(
                        isFirstLoginPrompt = modal.isFirstLoginPrompt,
                        isLoading = modalLoading,
                        errorMessage = modalError,
                        onSubmit = { currentPw, newPw ->
                            scope.launch {
                                modalLoading = true
                                modalError = null
                                runCatching { ApiClient.changePassword(currentPw, newPw) }
                                    .onSuccess { updatedUser ->
                                        currentUser = updatedUser
                                        activeModal = ActiveModal.None
                                        refreshAuthenticatedData()
                                    }
                                    .onFailure { err ->
                                        modalError = err.message ?: "변경하지 못했어요."
                                    }
                                modalLoading = false
                            }
                        },
                        onClose = {
                            if (modal.isFirstLoginPrompt) {
                                scope.launch {
                                    ApiClient.logout()
                                    currentUser = null
                                    recipients = emptyList()
                                    modalError = null
                                    activeModal = ActiveModal.None
                                }
                            } else {
                                modalError = null
                                activeModal = ActiveModal.None
                            }
                        },
                    )
                }
            }
        }
    }
}
