package snowdrop.web.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import snowdrop.shared.model.*
import snowdrop.web.api.ApiClient
import snowdrop.web.dom.*

private enum class AdminTab(val title: String) {
    RECIPIENTS("받을 사람"),
    USERS("계정 생성"),
    NOTES("편지 관리"),
    SETTINGS("설정"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminModal(
    status: ServerStatusDto,
    recipients: List<RecipientDto>,
    onDataChanged: () -> Unit,
    onStatusChanged: (ServerStatusDto) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(AdminTab.RECIPIENTS) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    var users by remember { mutableStateOf<List<AdminUserSummaryDto>>(emptyList()) }
    var adminNotes by remember { mutableStateOf<List<AdminNoteDto>>(emptyList()) }
    var latestCreated by remember { mutableStateOf<List<CreatedAccountCredentialDto>>(emptyList()) }
    var confirmResetUserId by remember { mutableStateOf<String?>(null) }
    var latestResetCredential by remember { mutableStateOf<CreatedAccountCredentialDto?>(null) }

    var singleUserName by remember { mutableStateOf("") }
    var singleUserAdmin by remember { mutableStateOf(false) }
    var singleAddRecipient by remember { mutableStateOf(true) }
    var bulkLinesText by remember { mutableStateOf("") }
    var bulkAdmin by remember { mutableStateOf(false) }
    var bulkAddRecipient by remember { mutableStateOf(true) }
    var offsetInput by remember(status.offsetMinutes) { mutableStateOf(status.offsetMinutes.toString()) }
    var modSettings by remember { mutableStateOf<AdminModerationSettingsDto?>(null) }
    var geminiApiKeyInput by remember { mutableStateOf("") }
    var geminiModelInput by remember { mutableStateOf("gemini-2.5-flash") }
    var tabViewportBounds by remember { mutableStateOf<Rect?>(null) }

    fun showInfo(msg: String) {
        feedback = msg
        isError = false
    }

    fun showErr(msg: String) {
        feedback = msg
        isError = true
    }

    LaunchedEffect(activeTab) {
        when (activeTab) {
            AdminTab.RECIPIENTS, AdminTab.USERS -> runCatching { ApiClient.listUsers() }.onSuccess { users = it }
            AdminTab.NOTES -> runCatching { ApiClient.listAllNotesAdmin() }.onSuccess { adminNotes = it }
            AdminTab.SETTINGS -> runCatching { ApiClient.getModerationSettingsAdmin() }.onSuccess { ms ->
                modSettings = ms
                geminiModelInput = ms.model
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99040814)),
        contentAlignment = Alignment.Center,
    ) {
        val isCompact = maxWidth < 600.dp

        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth(if (isCompact) 0.96f else 0.94f)
                .fillMaxHeight(if (isCompact) 0.92f else 0.88f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF50D1B34))
                .border(1.dp, Color(0x55A4C3EB), RoundedCornerShape(22.dp))
                .padding(if (isCompact) 16.dp else 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "관리",
                    color = Color(0xFFF5F9FF),
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onClose) {
                    Text("닫기", color = Color(0xFFCDE0F7), fontSize = 14.sp)
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AdminTab.entries.forEach { tab ->
                    ChoicePill(
                        label = tab.title,
                        selected = tab == activeTab,
                        onClick = {
                            activeTab = tab
                            feedback = null
                            confirmResetUserId = null
                        },
                    )
                }
            }

            if (!feedback.isNullOrBlank()) {
                Text(
                    text = feedback!!,
                    color = if (isError) Color(0xFFFFA8B0) else Color(0xFFA7F0C4),
                    fontSize = 13.sp,
                )
            }

            val resetCred = latestResetCredential
            if (resetCred != null && activeTab == AdminTab.USERS) {
                val resetSummary = "${formatHonorific(resetCred.displayName)} | ID: ${resetCred.loginId} | 비밀번호: ${resetCred.password} | ${resetCred.userId}"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1A352D))
                        .border(1.dp, Color(0x6680D8A6), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${formatHonorific(resetCred.displayName)} — ID: ${resetCred.loginId} / 임시 비밀번호: ${resetCred.password}",
                        color = Color(0xFFF3FFF7),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(
                            onClick = {
                                copyToClipboard(resetSummary)
                                showInfo("복사했어요.")
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) { Text("복사", color = Color(0xFFFFDF80), fontSize = 12.sp) }
                        TextButton(
                            onClick = { latestResetCredential = null },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) { Text("닫기", color = Color(0xFFCDE0F7), fontSize = 12.sp) }
                    }
                }
            }

            CompositionLocalProvider(LocalDomClipBounds provides tabViewportBounds) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onGloballyPositioned { tabViewportBounds = it.boundsInWindow() },
                ) {
                    when (activeTab) {
                        AdminTab.RECIPIENTS -> {
                            val recipientUserIds = recipients.map { it.userId }.toSet()
                            val availableUsers = users.filter { it.id !in recipientUserIds }

                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item {
                                    Text(
                                        text = "등록된 받을 사람 (${recipients.size}명)",
                                        color = Color(0xFFD6E6FA),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                    )
                                }
                                if (recipients.isEmpty()) {
                                    item {
                                        Text("아직 없어요.", color = Color(0xFF9CB8D9), fontSize = 13.sp)
                                    }
                                } else {
                                    items(recipients, key = { it.id }) { rec ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(Color(0xFF142748))
                                                .border(1.dp, Color(0x3393B8E3), RoundedCornerShape(12.dp))
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(formatHonorific(rec.name), color = Color(0xFFF5F9FF), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                                Text("${rec.id} · ${rec.noteCount}통", color = Color(0xFF9CB8D9), fontSize = 12.sp)
                                            }
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        runCatching { ApiClient.deleteRecipient(rec.id) }
                                                            .onSuccess {
                                                                showInfo("${formatHonorific(rec.name)}을 제외했어요.")
                                                                onDataChanged()
                                                            }
                                                            .onFailure { showErr(it.message ?: "제외하지 못했어요.") }
                                                    }
                                                },
                                            ) {
                                                Text("제거", color = Color(0xFFFFA8B0), fontSize = 13.sp)
                                            }
                                        }
                                    }
                                }

                                item {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = "추가 가능한 계정 (${availableUsers.size}명)",
                                        color = Color(0xFFD6E6FA),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                    )
                                }
                                if (availableUsers.isEmpty()) {
                                    item {
                                        Text("추가할 계정이 없어요.", color = Color(0xFF9CB8D9), fontSize = 13.sp)
                                    }
                                } else {
                                    items(availableUsers, key = { it.id }) { user ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(Color(0xFF10203B))
                                                .border(1.dp, Color(0x2893B8E3), RoundedCornerShape(12.dp))
                                                .padding(horizontal = 14.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = "${formatHonorific(user.displayName)}${if (user.isAdmin) " (관리자)" else ""}",
                                                    color = Color(0xFFF5F9FF),
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                Text(user.loginId, color = Color(0xFF9CB8D9), fontSize = 11.sp)
                                            }
                                            Button(
                                                onClick = {
                                                    scope.launch {
                                                        runCatching { ApiClient.createRecipient(user.id) }
                                                            .onSuccess {
                                                                showInfo("${formatHonorific(it.name)}을 받을 사람으로 추가했어요.")
                                                                onDataChanged()
                                                            }
                                                            .onFailure { showErr(it.message ?: "추가하지 못했어요.") }
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                            ) {
                                                Text("추가", fontSize = 13.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.USERS -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                item {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(Color(0xFF142748))
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text("개별 생성", color = Color(0xFFF2F7FF), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                        val createSingle: () -> Unit = {
                                            val name = singleUserName.trim()
                                            if (name.isNotEmpty()) {
                                                scope.launch {
                                                    runCatching { ApiClient.createUser(name, singleUserAdmin, singleAddRecipient) }
                                                        .onSuccess { created ->
                                                            singleUserName = ""
                                                            latestCreated = listOf(created) + latestCreated
                                                            users = ApiClient.listUsers()
                                                            showInfo("${formatHonorific(created.displayName)} 계정을 만들었어요.")
                                                            onDataChanged()
                                                        }
                                                        .onFailure { showErr(it.message ?: "만들지 못했어요.") }
                                                }
                                            }
                                        }
                                        if (isCompact) {
                                            HtmlTextField(
                                                value = singleUserName,
                                                onValueChange = { singleUserName = it },
                                                placeholder = "이름",
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(42.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Color(0xFF0E1D37))
                                                    .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    ChoicePill(
                                                        label = if (singleAddRecipient) "받을 사람 포함" else "작성만",
                                                        selected = singleAddRecipient,
                                                        onClick = { singleAddRecipient = !singleAddRecipient },
                                                    )
                                                    ChoicePill(
                                                        label = if (singleUserAdmin) "관리자" else "일반",
                                                        selected = singleUserAdmin,
                                                        onClick = { singleUserAdmin = !singleUserAdmin },
                                                    )
                                                }
                                                Button(
                                                    onClick = createSingle,
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                                                ) { Text("생성") }
                                            }
                                        } else {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                HtmlTextField(
                                                    value = singleUserName,
                                                    onValueChange = { singleUserName = it },
                                                    placeholder = "이름",
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(42.dp)
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .background(Color(0xFF0E1D37))
                                                        .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                                                )
                                                ChoicePill(
                                                    label = if (singleAddRecipient) "받을 사람 포함" else "작성만",
                                                    selected = singleAddRecipient,
                                                    onClick = { singleAddRecipient = !singleAddRecipient },
                                                )
                                                ChoicePill(
                                                    label = if (singleUserAdmin) "관리자" else "일반",
                                                    selected = singleUserAdmin,
                                                    onClick = { singleUserAdmin = !singleUserAdmin },
                                                )
                                                Button(
                                                    onClick = createSingle,
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                                                ) { Text("생성") }
                                            }
                                        }
                                    }
                                }

                                item {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(Color(0xFF142748))
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("txt 일괄 생성", color = Color(0xFFF2F7FF), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                            TextButton(
                                                onClick = {
                                                    pickTextFile { loadedText ->
                                                        bulkLinesText = loadedText
                                                    }
                                                },
                                            ) {
                                                Text("txt 불러오기", color = Color(0xFFFFDF80))
                                            }
                                        }

                                        HtmlTextArea(
                                            value = bulkLinesText,
                                            onValueChange = { bulkLinesText = it },
                                            placeholder = "줄마다 이름을 입력하거나 txt 파일을 선택하세요",
                                            fontFamilyCss = "'PretendardJP', sans-serif",
                                            fontSizePx = 14,
                                            paddingPx = 10,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(104.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF0E1D37))
                                                .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                                        )

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                ChoicePill(
                                                    label = if (bulkAddRecipient) "받을 사람 포함" else "작성만",
                                                    selected = bulkAddRecipient,
                                                    onClick = { bulkAddRecipient = !bulkAddRecipient },
                                                )
                                                ChoicePill(
                                                    label = if (bulkAdmin) "모두 관리자" else "모두 일반",
                                                    selected = bulkAdmin,
                                                    onClick = { bulkAdmin = !bulkAdmin },
                                                )
                                            }
                                            Button(
                                                onClick = {
                                                    if (bulkLinesText.isBlank()) return@Button
                                                    scope.launch {
                                                        runCatching { ApiClient.bulkCreateUsers(bulkLinesText, bulkAdmin, bulkAddRecipient) }
                                                            .onSuccess { res ->
                                                                bulkLinesText = ""
                                                                latestCreated = res.created + latestCreated
                                                                users = ApiClient.listUsers()
                                                                val extra = if (res.skippedCount > 0) " (중복 등 ${res.skippedCount}줄 제외)" else ""
                                                                showInfo("${res.created.size}명의 계정을 만들었어요.$extra")
                                                                onDataChanged()
                                                            }
                                                            .onFailure { showErr(it.message ?: "생성에 실패했어요.") }
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                                            ) {
                                                Text("일괄 생성")
                                            }
                                        }
                                    }
                                }

                                if (latestCreated.isNotEmpty()) {
                                    item {
                                        val summaryText = latestCreated.joinToString("\n") {
                                            "${formatHonorific(it.displayName)} | ID: ${it.loginId} | 비밀번호: ${it.password} | ${it.userId}"
                                        }
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(Color(0xFF1A352D))
                                                .border(1.dp, Color(0x6680D8A6), RoundedCornerShape(14.dp))
                                                .padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text("생성된 계정", color = Color(0xFFD5FFE4), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    TextButton(
                                                        onClick = {
                                                            copyToClipboard(summaryText)
                                                            showInfo("복사했어요.")
                                                        },
                                                    ) { Text("복사", color = Color(0xFFFFDF80)) }
                                                    TextButton(
                                                        onClick = { downloadTextFile("snowdrop-accounts.txt", summaryText) },
                                                    ) { Text("txt 저장", color = Color(0xFFA7E3FF)) }
                                                }
                                            }
                                            latestCreated.forEach { acc ->
                                                Text(
                                                    text = "• ${formatHonorific(acc.displayName)} — ID: ${acc.loginId} / 비밀번호: ${acc.password}",
                                                    color = Color(0xFFF3FFF7),
                                                    fontSize = 13.sp,
                                                )
                                            }
                                        }
                                    }
                                }

                                item {
                                    Text("전체 계정 (${users.size}명)", color = Color(0xFFD6E6FA), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                                items(users, key = { it.id }) { u ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF142748))
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = "${formatHonorific(u.displayName)}${if (u.isAdmin) " (관리자)" else ""} · ${u.loginId}",
                                                    color = Color(0xFFF0F6FF),
                                                    fontSize = 13.sp,
                                                )
                                                if (!isCompact) {
                                                    Text(u.id, color = Color(0xFF93B2D6), fontSize = 11.sp)
                                                }
                                            }
                                            if (confirmResetUserId == u.id) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Button(
                                                        onClick = {
                                                            scope.launch {
                                                                runCatching { ApiClient.resetUserPasswordAdmin(u.id) }
                                                                    .onSuccess { res ->
                                                                        confirmResetUserId = null
                                                                        latestResetCredential = res
                                                                        showInfo("${formatHonorific(res.displayName)}의 비밀번호를 초기화했어요.")
                                                                    }
                                                                    .onFailure {
                                                                        confirmResetUserId = null
                                                                        showErr(it.message ?: "초기화하지 못했어요.")
                                                                    }
                                                            }
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFA94452)),
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    ) {
                                                        Text("확인", fontSize = 12.sp)
                                                    }
                                                    TextButton(
                                                        onClick = { confirmResetUserId = null },
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                    ) {
                                                        Text("취소", color = Color(0xFFCDE0F7), fontSize = 12.sp)
                                                    }
                                                }
                                            } else {
                                                TextButton(
                                                    onClick = { confirmResetUserId = u.id },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                ) {
                                                    Text("비밀번호 초기화", color = Color(0xFFFFDF80), fontSize = 12.sp)
                                                }
                                            }
                                        }

                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            ChoicePill(
                                                label = "페이퍼 조기개방",
                                                selected = u.earlyUnlockNotes,
                                                onClick = {
                                                    val nextNotes = !u.earlyUnlockNotes
                                                    scope.launch {
                                                        runCatching {
                                                            ApiClient.updateUserEarlyUnlock(
                                                                userId = u.id,
                                                                earlyUnlockNotes = nextNotes,
                                                                earlyUnlockReplies = u.earlyUnlockReplies,
                                                                notifyOnReply = u.notifyOnReply,
                                                            )
                                                        }.onSuccess { updated ->
                                                            users = users.map { if (it.id == updated.id) updated else it }
                                                            showInfo(
                                                                if (updated.earlyUnlockNotes) {
                                                                    "${formatHonorific(updated.displayName)}의 롤링 페이퍼를 조기 개방했어요."
                                                                } else {
                                                                    "${formatHonorific(updated.displayName)}의 롤링 페이퍼 조기 개방을 해제했어요."
                                                                },
                                                            )
                                                            onDataChanged()
                                                        }.onFailure {
                                                            showErr(it.message ?: "변경하지 못했어요.")
                                                        }
                                                    }
                                                },
                                            )
                                            ChoicePill(
                                                label = "답장 조기개방",
                                                selected = u.earlyUnlockReplies,
                                                onClick = {
                                                    val nextReplies = !u.earlyUnlockReplies
                                                    val nextNotify = if (nextReplies) u.notifyOnReply else false
                                                    scope.launch {
                                                        runCatching {
                                                            ApiClient.updateUserEarlyUnlock(
                                                                userId = u.id,
                                                                earlyUnlockNotes = u.earlyUnlockNotes,
                                                                earlyUnlockReplies = nextReplies,
                                                                notifyOnReply = nextNotify,
                                                            )
                                                        }.onSuccess { updated ->
                                                            users = users.map { if (it.id == updated.id) updated else it }
                                                            showInfo(
                                                                if (updated.earlyUnlockReplies) {
                                                                    "${formatHonorific(updated.displayName)}의 답장을 조기 개방했어요."
                                                                } else {
                                                                    "${formatHonorific(updated.displayName)}의 답장 조기 개방을 해제했어요."
                                                                },
                                                            )
                                                            onDataChanged()
                                                        }.onFailure {
                                                            showErr(it.message ?: "변경하지 못했어요.")
                                                        }
                                                    }
                                                },
                                            )
                                            ChoicePill(
                                                label = "답장 도착 시 알림",
                                                selected = u.notifyOnReply,
                                                onClick = {
                                                    if (!u.earlyUnlockReplies) {
                                                        showErr("먼저 답장 조기 개방을 켜야 해요.")
                                                        return@ChoicePill
                                                    }
                                                    val nextNotify = !u.notifyOnReply
                                                    scope.launch {
                                                        runCatching {
                                                            ApiClient.updateUserEarlyUnlock(
                                                                userId = u.id,
                                                                earlyUnlockNotes = u.earlyUnlockNotes,
                                                                earlyUnlockReplies = true,
                                                                notifyOnReply = nextNotify,
                                                            )
                                                        }.onSuccess { updated ->
                                                            users = users.map { if (it.id == updated.id) updated else it }
                                                            showInfo(
                                                                if (updated.notifyOnReply) {
                                                                    "${formatHonorific(updated.displayName)}에게 답장 도착 시 알림을 켰어요."
                                                                } else {
                                                                    "${formatHonorific(updated.displayName)}의 답장 도착 시 알림을 껐어요."
                                                                },
                                                            )
                                                            onDataChanged()
                                                        }.onFailure {
                                                            showErr(it.message ?: "변경하지 못했어요.")
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.NOTES -> {
                            if (adminNotes.isEmpty()) {
                                Text(
                                    text = "편지가 없어요.",
                                    color = Color(0xFFB5CDE8),
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            } else {
                                LazyColumn(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    items(adminNotes, key = { "${if (it.isReply) "r" else "n"}-${it.id}" }) { n ->
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(Color(0xFF142748))
                                                .border(
                                                    width = 1.dp,
                                                    color = if (n.moderationStatus == "FLAGGED") Color(0x88FF7B89) else Color(0x3393B8E3),
                                                    shape = RoundedCornerShape(12.dp),
                                                )
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                val authorLabel = if (n.isAnonymous) {
                                                    "익명"
                                                } else {
                                                    n.authorDisplayName?.let(::formatHonorific) ?: "알 수 없음"
                                                }
                                                val arrow = if (n.isReply) "→" else "←"
                                                Text(
                                                    text = "${formatHonorific(n.recipientName)} $arrow $authorLabel",
                                                    color = Color(0xFFFFE58F),
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (n.moderationStatus == "FLAGGED") {
                                                        Text(
                                                            text = "자동 차단",
                                                            color = Color(0xFFFFB2BA),
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .background(Color(0x55A94452))
                                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                    if (n.isReply) {
                                                        Text(
                                                            text = "답장",
                                                            color = Color(0xFFA7E3FF),
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .background(Color(0x552E5B88))
                                                                .border(1.dp, Color(0x668AB4DF), RoundedCornerShape(6.dp))
                                                                .padding(horizontal = 7.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                                ) {
                                                    Text(n.contentPreview, color = Color(0xFFEAF2FF), fontSize = 13.sp)
                                                    if (n.moderationStatus == "FLAGGED" && !n.moderationReason.isNullOrBlank()) {
                                                        Text(
                                                            text = "사유: ${n.moderationReason}",
                                                            color = Color(0xFFFFB2BA),
                                                            fontSize = 11.sp,
                                                        )
                                                    }
                                                    Text(n.id, color = Color(0xFF8FAFD4), fontSize = 11.sp)
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (n.moderationStatus == "FLAGGED") {
                                                        TextButton(
                                                            onClick = {
                                                                scope.launch {
                                                                    runCatching { ApiClient.approveModeratedItemAdmin(n.isReply, n.id) }
                                                                        .onSuccess {
                                                                            adminNotes = adminNotes.map {
                                                                                if (it.id == n.id && it.isReply == n.isReply) {
                                                                                    it.copy(moderationStatus = "APPROVED", moderationReason = null)
                                                                                } else {
                                                                                    it
                                                                                }
                                                                            }
                                                                            showInfo("차단을 해제했어요.")
                                                                            onDataChanged()
                                                                        }
                                                                        .onFailure { showErr(it.message ?: "해제하지 못했어요.") }
                                                                }
                                                            },
                                                        ) {
                                                            Text("차단 해제", color = Color(0xFFA7F0C4), fontSize = 12.sp)
                                                        }
                                                    }
                                                    TextButton(
                                                        onClick = {
                                                            scope.launch {
                                                                val res = runCatching {
                                                                    if (n.isReply) ApiClient.deleteReplyAdmin(n.id)
                                                                    else ApiClient.deleteNoteAdmin(n.id)
                                                                }
                                                                res.onSuccess {
                                                                    adminNotes = adminNotes.filterNot { it.id == n.id && it.isReply == n.isReply }
                                                                    showInfo("삭제했어요.")
                                                                    onDataChanged()
                                                                }.onFailure { showErr(it.message ?: "삭제하지 못했어요.") }
                                                            }
                                                        },
                                                    ) {
                                                        Text("삭제", color = Color(0xFFFFA8B0), fontSize = 13.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.SETTINGS -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF142748))
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("작성 잠금", color = Color(0xFFF5F9FF), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                runCatching { ApiClient.updateWritingLock(!status.isWritingLocked) }
                                                    .onSuccess { updated ->
                                                        onStatusChanged(updated)
                                                        showInfo(
                                                            if (updated.isWritingLocked) "작성을 잠갔어요." else "작성 잠금을 풀었어요.",
                                                        )
                                                    }
                                                    .onFailure { showErr(it.message ?: "변경하지 못했어요.") }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (status.isWritingLocked) Color(0xFF2D7D5B) else Color(0xFFA94452),
                                        ),
                                    ) {
                                        Text(if (status.isWritingLocked) "잠금 해제" else "작성 잠금")
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF142748))
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "서버 표준시 오프셋 (${formatOffset(status.offsetMinutes)})",
                                        color = Color(0xFFF5F9FF),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                    )
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        listOf(
                                            540 to "+09:00",
                                            0 to "+00:00",
                                            -300 to "-05:00",
                                            600 to "+10:00",
                                        ).forEach { (mins, label) ->
                                            ChoicePill(
                                                label = label,
                                                selected = status.offsetMinutes == mins,
                                                onClick = { offsetInput = mins.toString() },
                                            )
                                        }
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        HtmlTextField(
                                            value = offsetInput,
                                            onValueChange = { offsetInput = it },
                                            placeholder = "분 단위",
                                            modifier = Modifier
                                                .width(120.dp)
                                                .height(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF0E1D37))
                                                .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                                        )
                                        Button(
                                            onClick = {
                                                val mins = offsetInput.trim().toIntOrNull()
                                                if (mins == null) {
                                                    showErr("숫자를 입력해 주세요.")
                                                    return@Button
                                                }
                                                scope.launch {
                                                    runCatching { ApiClient.updateTimezoneOffset(mins) }
                                                        .onSuccess { updated ->
                                                            onStatusChanged(updated)
                                                            showInfo("${formatOffset(updated.offsetMinutes)}(으)로 변경했어요.")
                                                            onDataChanged()
                                                        }
                                                        .onFailure { showErr(it.message ?: "변경하지 못했어요.") }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                                        ) {
                                            Text("적용")
                                        }
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF142748))
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "자동 욕설/부적절 내용 검사 (Gemini API)",
                                        color = Color(0xFFF5F9FF),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                    )
                                    val ms = modSettings
                                    val keyStatusText = when {
                                        ms == null -> "API 키: 불러오는 중..."
                                        ms.hasDbApiKey && ms.maskedApiKey != null -> "API 키: ${ms.maskedApiKey} (관리자 설정)"
                                        ms.usingEnvFallback && ms.maskedApiKey != null -> "API 키: ${ms.maskedApiKey} (환경변수)"
                                        else -> "API 키: 미설정"
                                    }
                                    Text(
                                        text = keyStatusText,
                                        color = if (ms?.hasApiKey == true) Color(0xFFA7F0C4) else Color(0xFFFFD088),
                                        fontSize = 12.sp,
                                    )
                                    HtmlTextField(
                                        value = geminiApiKeyInput,
                                        onValueChange = { geminiApiKeyInput = it },
                                        placeholder = "새 Gemini API 키 (비워 두면 유지)",
                                        isPassword = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(42.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF0E1D37))
                                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                                    )
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash").forEach { m ->
                                            ChoicePill(
                                                label = m,
                                                selected = geminiModelInput.trim() == m,
                                                onClick = { geminiModelInput = m },
                                            )
                                        }
                                    }
                                    HtmlTextField(
                                        value = geminiModelInput,
                                        onValueChange = { geminiModelInput = it },
                                        placeholder = "모델 이름 (예: gemini-2.5-flash)",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(42.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF0E1D37))
                                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    runCatching {
                                                        ApiClient.updateModerationSettingsAdmin(
                                                            apiKey = geminiApiKeyInput.ifBlank { null },
                                                            clearApiKey = false,
                                                            model = geminiModelInput,
                                                        )
                                                    }.onSuccess { updated ->
                                                        modSettings = updated
                                                        geminiApiKeyInput = ""
                                                        geminiModelInput = updated.model
                                                        showInfo("Gemini API 설정을 저장했어요.")
                                                    }.onFailure {
                                                        showErr(it.message ?: "저장하지 못했어요.")
                                                    }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                                        ) {
                                            Text("저장")
                                        }
                                        if (ms?.hasDbApiKey == true) {
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        runCatching {
                                                            ApiClient.updateModerationSettingsAdmin(
                                                                apiKey = null,
                                                                clearApiKey = true,
                                                                model = geminiModelInput,
                                                            )
                                                        }.onSuccess { updated ->
                                                            modSettings = updated
                                                            geminiApiKeyInput = ""
                                                            geminiModelInput = updated.model
                                                            showInfo("저장된 API 키를 삭제했어요.")
                                                        }.onFailure {
                                                            showErr(it.message ?: "삭제하지 못했어요.")
                                                        }
                                                    }
                                                },
                                            ) {
                                                Text("키 삭제", color = Color(0xFFFFA8B0), fontSize = 13.sp)
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    runCatching { ApiClient.runModerationNowAdmin() }
                                                        .onSuccess { res ->
                                                            if (!res.geminiConfigured) {
                                                                showErr("Gemini API 키가 설정되지 않았어요.")
                                                            } else {
                                                                showInfo("${res.checkedCount}건 검사 완료 (차단 ${res.flaggedCount}건)")
                                                            }
                                                            onDataChanged()
                                                        }
                                                        .onFailure { showErr(it.message ?: "검사하지 못했어요.") }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2D7D5B)),
                                        ) {
                                            Text("지금 검사")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

fun formatOffset(offsetMinutes: Int): String {
    val sign = if (offsetMinutes >= 0) "+" else "-"
    val abs = kotlin.math.abs(offsetMinutes)
    val h = (abs / 60).toString().padStart(2, '0')
    val m = (abs % 60).toString().padStart(2, '0')
    return "UTC$sign$h:$m"
}
