package snowdrop.web.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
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
import snowdrop.web.dom.HtmlTextField
import snowdrop.web.dom.LocalDomClipBounds

@Composable
fun ChangePasswordModal(
    isFirstLoginPrompt: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
    onSubmit: (currentPassword: String, newPassword: String) -> Unit,
    onClose: () -> Unit,
) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var scrollViewportBounds by remember { mutableStateOf<Rect?>(null) }

    fun submit() {
        localError = null
        if (currentPassword.isEmpty() || newPassword.length < 8) {
            localError = "새 비밀번호는 8자 이상으로 입력해 주세요."
            return
        }
        if (newPassword != confirmPassword) {
            localError = "새 비밀번호 확인이 맞지 않아요."
            return
        }
        onSubmit(currentPassword, newPassword)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99040814))
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalDomClipBounds provides scrollViewportBounds) {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xF50E1E3A))
                    .border(1.dp, Color(0x55A7C6ED), RoundedCornerShape(22.dp))
                    .onGloballyPositioned { scrollViewportBounds = it.boundsInWindow() }
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "비밀번호 변경",
                        color = Color(0xFFF5F9FF),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(onClick = onClose, enabled = !isLoading) {
                        Text(
                            text = if (isFirstLoginPrompt) "로그아웃" else "닫기",
                            color = if (isFirstLoginPrompt) Color(0xFFFFB8C0) else Color(0xFFCDE0F7),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("현재 비밀번호", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                    HtmlTextField(
                        value = currentPassword,
                        onValueChange = { currentPassword = it },
                        placeholder = "현재 비밀번호",
                        isPassword = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF15294C))
                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("새 비밀번호", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                    HtmlTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        placeholder = "8자 이상",
                        isPassword = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF15294C))
                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("새 비밀번호 확인", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                    HtmlTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        placeholder = "새 비밀번호 다시 입력",
                        isPassword = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF15294C))
                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                        onSubmit = { if (!isLoading) submit() },
                    )
                }

                val displayError = localError ?: errorMessage
                if (!displayError.isNullOrBlank()) {
                    Text(displayError, color = Color(0xFFFFA8B0), fontSize = 13.sp)
                }

                Button(
                    onClick = { submit() },
                    enabled = !isLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3E78B2)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Text(if (isLoading) "변경 중..." else "변경", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
