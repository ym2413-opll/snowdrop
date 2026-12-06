package snowdrop.web.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import snowdrop.shared.model.NoteDto
import snowdrop.shared.model.RecipientDto

@Composable
fun RecipientNotesModal(
    recipient: RecipientDto,
    currentUserId: String,
    notes: List<NoteDto>,
    isLoading: Boolean,
    errorMessage: String?,
    isUnlocked: Boolean,
    isReplyUnlocked: Boolean,
    isWritingLocked: Boolean,
    onWriteNew: () -> Unit,
    onEditNote: (NoteDto) -> Unit,
    onReplyNote: (NoteDto) -> Unit,
    onClose: () -> Unit,
) {
    val isRecipientOwner = recipient.userId == currentUserId

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99040814)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF20D1B34))
                .border(1.dp, Color(0x55A4C3EB), RoundedCornerShape(22.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatHonorific(recipient.name),
                    color = Color(0xFFF5F9FF),
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onClose) {
                    Text("닫기", color = Color(0xFFCDE0F7), fontSize = 14.sp)
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(errorMessage, color = Color(0xFFFFA8B0), fontSize = 13.sp)
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isLoading -> {
                        Text(
                            text = "불러오는 중...",
                            color = Color(0xFFC2D7F0),
                            fontSize = 14.sp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    notes.isEmpty() -> {
                        Text(
                            text = "아직 편지가 없어요.",
                            color = Color(0xFFB5CDE8),
                            fontSize = 14.sp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    else -> {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(notes, key = { it.id }) { note ->
                                PaperCard(
                                    note = note,
                                    canEdit = note.isMine && !isUnlocked && !isWritingLocked,
                                    onEditClick = { onEditNote(note) },
                                    isReplyUnlocked = isReplyUnlocked,
                                    canReply = isRecipientOwner && isUnlocked && !isReplyUnlocked && !isWritingLocked,
                                    onReplyClick = { onReplyNote(note) },
                                )
                            }
                        }
                    }
                }
            }

            if (!isUnlocked) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onWriteNew,
                        enabled = !isWritingLocked,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF3E78B2),
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = if (isWritingLocked) "잠김" else "편지 쓰기",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
