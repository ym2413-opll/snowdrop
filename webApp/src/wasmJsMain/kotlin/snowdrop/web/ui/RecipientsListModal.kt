package snowdrop.web.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import snowdrop.shared.model.RecipientDto
import snowdrop.shared.search.KoreanSearchMatcher
import snowdrop.web.dom.HtmlTextField

@Composable
fun RecipientsListModal(
    recipients: List<RecipientDto>,
    isRecipientUnlocked: (RecipientDto) -> Boolean,
    onSelectRecipient: (RecipientDto) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(recipients, query) {
        val q = query.trim()
        if (q.isEmpty()) {
            recipients
        } else {
            recipients.filter {
                KoreanSearchMatcher.matches(it.name, q) ||
                    KoreanSearchMatcher.matches(formatHonorific(it.name), q)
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
        val columns = if (isCompact) 1 else 2
        val rows = filtered.chunked(columns)

        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.84f)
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
                    text = "받을 사람 (${recipients.size}명)",
                    color = Color(0xFFF5F9FF),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onClose) {
                    Text("닫기", color = Color(0xFFCDE0F7), fontSize = 14.sp)
                }
            }

            HtmlTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "이름 검색",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF15294C))
                    .border(1.dp, Color(0x667CA5D6), RoundedCornerShape(10.dp)),
            )

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (filtered.isEmpty()) {
                    Text(
                        text = "해당하는 사람이 없어요.",
                        color = Color(0xFFB5CDE8),
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(rows) { rowItems ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                rowItems.forEach { rec ->
                                    val badge = when {
                                        isRecipientUnlocked(rec) -> "${rec.noteCount}통"
                                        rec.myNoteCount > 0 -> "내 편지"
                                        else -> "쓰기"
                                    }
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xFF142748))
                                            .border(
                                                width = 1.dp,
                                                color = if (rec.myNoteCount > 0) Color(0xFFFFDF80) else Color(0x448EB4E2),
                                                shape = RoundedCornerShape(12.dp),
                                            )
                                            .clickable { onSelectRecipient(rec) }
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = formatHonorific(rec.name),
                                            color = Color(0xFFF5F9FF),
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = badge,
                                            color = if (rec.myNoteCount > 0) Color(0xFFFFE58F) else Color(0xFF9CB8D9),
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                                if (rowItems.size < columns) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
