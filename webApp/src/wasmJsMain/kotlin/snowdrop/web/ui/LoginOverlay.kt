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
fun LoginOverlay(
    isLoading: Boolean,
    errorMessage: String?,
    onLogin: (loginId: String, password: String) -> Unit,
) {
    var loginId by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var scrollViewportBounds by remember { mutableStateOf<Rect?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x66040814))
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalDomClipBounds provides scrollViewportBounds) {
            Column(
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth(0.90f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xEB0E1E3A))
                    .border(1.dp, Color(0x55A7C6ED), RoundedCornerShape(22.dp))
                    .onGloballyPositioned { scrollViewportBounds = it.boundsInWindow() }
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "ローリングペーパー",
                    color = Color(0xFFF5F9FF),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ID", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                    HtmlTextField(
                        value = loginId,
                        onValueChange = { loginId = it },
                        placeholder = "ID",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF15294C))
                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                        onSubmit = { if (!isLoading) onLogin(loginId, password) },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("비밀번호", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                    HtmlTextField(
                        value = password,
                        onValueChange = { password = it },
                        placeholder = "비밀번호",
                        isPassword = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF15294C))
                            .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
                        onSubmit = { if (!isLoading) onLogin(loginId, password) },
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        color = Color(0xFFFFA8B0),
                        fontSize = 13.sp,
                    )
                }

                Button(
                    onClick = { onLogin(loginId, password) },
                    enabled = !isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF3E78B2),
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Text(
                        text = if (isLoading) "확인 중..." else "로그인",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
