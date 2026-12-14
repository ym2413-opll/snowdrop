package snowdrop.web.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import snowdrop.shared.model.HandwritingFont
import snowdrop.shared.model.NoteDto
import snowdrop.shared.model.PaperDesign
import snowdrop.web.dom.HtmlTextArea
import snowdrop.web.dom.LocalDomClipBounds
import snowdrop.web.font.FontLoader

private fun Long.toReplyCssHex(): String {
    val rgb = (this and 0xFFFFFFL).toString(16).padStart(6, '0').uppercase()
    return "#$rgb"
}

@Composable
fun ReplyEditorModal(
    note: NoteDto,
    currentUserName: String,
    isSaving: Boolean,
    errorMessage: String?,
    onSave: (content: String, design: PaperDesign, font: HandwritingFont) -> Unit,
    onDelete: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val existingReply = note.reply
    var content by remember(note.id, existingReply?.id) {
        mutableStateOf(existingReply?.content.orEmpty())
    }
    var selectedDesign by remember(note.id, existingReply?.id) {
        mutableStateOf(existingReply?.paperDesign ?: note.paperDesign)
    }
    var selectedFont by remember(note.id, existingReply?.id) {
        mutableStateOf(existingReply?.font ?: HandwritingFont.GOM_SIN)
    }
    var confirmDelete by remember(note.id, existingReply?.id) { mutableStateOf(false) }

    val previewFontFamily = FontLoader.rememberHandwritingFontFamily(selectedFont)
    val isLightPaper = selectedDesign == PaperDesign.WARM_CREAM || selectedDesign == PaperDesign.FROST_BLUE
    var scrollViewportBounds by remember { mutableStateOf<Rect?>(null) }

    val targetLabel = if (note.isAnonymous || note.authorDisplayName.isNullOrBlank()) {
        "누군가"
    } else {
        formatHonorific(note.authorDisplayName!!)
    }
    val headerPreviewText = "${targetLabel}에게"
    val footerPreviewText = formatHonorific(currentUserName)
    val previewJpFallback = FontLoader.rememberJpFallbackFontFamily(
        font = selectedFont,
        needed = FontLoader.containsJapaneseOrCjk(headerPreviewText) ||
            FontLoader.containsJapaneseOrCjk(footerPreviewText),
    )
    val modalTitle = if (existingReply != null) {
        "${targetLabel}에게 답장 수정"
    } else {
        "${targetLabel}에게 답장 보내기"
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xAA040814)),
        contentAlignment = Alignment.Center,
    ) {
        val isCompact = maxWidth < 600.dp

        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth(if (isCompact) 0.96f else 0.92f)
                .fillMaxHeight(if (isCompact) 0.92f else 0.88f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF50E1E3A))
                .border(1.dp, Color(0x55A7C6ED), RoundedCornerShape(22.dp))
                .padding(if (isCompact) 16.dp else 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = modalTitle,
                    color = Color(0xFFF5F9FF),
                    fontSize = if (isCompact) 18.sp else 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onClose, enabled = !isSaving) {
                    Text("닫기", color = Color(0xFFCDE0F7), fontSize = 14.sp)
                }
            }

            CompositionLocalProvider(LocalDomClipBounds provides scrollViewportBounds) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onGloballyPositioned { scrollViewportBounds = it.boundsInWindow() }
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF142748))
                            .border(1.dp, Color(0x448EB4E2), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${targetLabel}의 편지",
                                color = Color(0xFFFFE58F),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = note.id,
                                color = Color(0xFF9CB8D9),
                                fontSize = 10.sp,
                            )
                        }
                        Text(
                            text = note.content,
                            color = Color(0xFFE6F0FF),
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("디자인", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PaperDesign.entries.forEach { design ->
                                val active = design == selectedDesign
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) Color(0xFF284D7E) else Color(0xFF15294C))
                                        .border(
                                            width = if (active) 1.5.dp else 1.dp,
                                            color = if (active) Color(0xFFFFDF80) else Color(0x448AB2DE),
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        .clickable { selectedDesign = design }
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(design.backgroundHex))
                                            .border(1.dp, Color(design.borderHex), RoundedCornerShape(4.dp)),
                                    )
                                    Text(
                                        text = design.koreanName,
                                        color = Color(0xFFF2F7FF),
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("글꼴", color = Color(0xFFD6E6FA), fontSize = 13.sp)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HandwritingFont.entries.forEach { font ->
                                ChoicePill(
                                    label = font.koreanName,
                                    selected = font == selectedFont,
                                    onClick = { selectedFont = font },
                                )
                            }
                        }
                    }

                    PaperSurface(
                        design = selectedDesign,
                        seedKey = "reply-editor-${selectedDesign.name}",
                    ) {
                        Text(
                            text = FontLoader.buildHandwritingText(headerPreviewText, previewJpFallback),
                            color = Color(selectedDesign.accentHex),
                            fontFamily = previewFontFamily,
                            fontSize = if (isCompact) 18.sp else 20.sp,
                            fontWeight = FontWeight.Bold,
                        )

                        HtmlTextArea(
                            value = content,
                            onValueChange = { content = it },
                            placeholder = "답장을 적어 주세요",
                            textColorCss = selectedDesign.textHex.toReplyCssHex(),
                            fontFamilyCss = selectedFont.cssFontStack(),
                            fontSizePx = if (isCompact) 21 else 25,
                            paddingPx = 4,
                            lightBackground = isLightPaper,
                            boldHandwriting = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isCompact) 160.dp else 190.dp),
                        )

                        Text(
                            text = FontLoader.buildHandwritingText(footerPreviewText, previewJpFallback),
                            color = Color(selectedDesign.accentHex),
                            fontFamily = previewFontFamily,
                            fontSize = if (isCompact) 16.sp else 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.End),
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(errorMessage, color = Color(0xFFFFA8B0), fontSize = 13.sp)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (existingReply != null && onDelete != null) {
                    if (confirmDelete) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = onDelete,
                                enabled = !isSaving,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFA94452),
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("삭제 확인", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = { confirmDelete = false },
                                enabled = !isSaving,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("취소", color = Color(0xFFCDE0F7), fontSize = 12.sp)
                            }
                        }
                    } else {
                        TextButton(onClick = { confirmDelete = true }, enabled = !isSaving) {
                            Text("삭제", color = Color(0xFFFFA8B0))
                        }
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onClose, enabled = !isSaving) {
                        Text("닫기", color = Color(0xFFC3D7F0))
                    }
                    Button(
                        onClick = { onSave(content, selectedDesign, selectedFont) },
                        enabled = !isSaving,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF3E78B2),
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = if (isSaving) "저장 중..." else "저장",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
