package snowdrop.web.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import snowdrop.shared.model.NoteDto
import snowdrop.shared.model.PaperDesign
import snowdrop.web.font.FontLoader
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private data class PaperFiber(
    val xFrac: Float,
    val yFrac: Float,
    val lengthDp: Float,
    val angleRad: Float,
    val alpha: Float,
    val dark: Boolean,
)

@Composable
fun PaperSurface(
    design: PaperDesign,
    seedKey: Any,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val bgColor = Color(design.backgroundHex)
    val borderColor = Color(design.borderHex)
    val textColor = Color(design.textHex)
    val accentColor = Color(design.accentHex)
    val isLight = design == PaperDesign.WARM_CREAM || design == PaperDesign.FROST_BLUE

    val fibers = remember(seedKey) {
        val rng = Random(seedKey.hashCode())
        List(140) { idx ->
            PaperFiber(
                xFrac = rng.nextFloat(),
                yFrac = rng.nextFloat(),
                lengthDp = 2.0f + rng.nextFloat() * 7.5f,
                angleRad = rng.nextFloat() * 3.14159f,
                alpha = 0.03f + rng.nextFloat() * 0.055f,
                dark = idx % 2 == 0,
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bgColor)
            .border(1.5.dp, borderColor, RoundedCornerShape(16.dp)),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            // Subtle paper edge vignette
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (isLight) 0.25f else 0.06f),
                        Color.Transparent,
                        Color.Black.copy(alpha = if (isLight) 0.08f else 0.22f),
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.45f),
                    radius = size.maxDimension * 0.78f,
                ),
            )

            // Fine paper grain fibers and specks
            for (fiber in fibers) {
                val x = fiber.xFrac * size.width
                val y = fiber.yFrac * size.height
                val len = fiber.lengthDp.dp.toPx()
                val dx = cos(fiber.angleRad) * len
                val dy = sin(fiber.angleRad) * len
                val tint = if (fiber.dark) Color.Black else Color.White
                drawLine(
                    color = tint.copy(alpha = fiber.alpha),
                    start = Offset(x, y),
                    end = Offset(x + dx, y + dy),
                    strokeWidth = 0.85.dp.toPx(),
                )
            }

            // Faint ruled stationery lines
            val lineSpacing = 32.dp.toPx()
            val startY = 54.dp.toPx()
            var y = startY
            while (y < size.height - 26.dp.toPx()) {
                drawLine(
                    color = textColor.copy(alpha = if (isLight) 0.075f else 0.065f),
                    start = Offset(18.dp.toPx(), y),
                    end = Offset(size.width - 18.dp.toPx(), y),
                    strokeWidth = 0.8.dp.toPx(),
                )
                y += lineSpacing
            }

            // Inner double stationery frame
            val inset = 7.dp.toPx()
            drawRoundRect(
                color = borderColor.copy(alpha = 0.48f),
                topLeft = Offset(inset, inset),
                size = Size(size.width - inset * 2f, size.height - inset * 2f),
                cornerRadius = CornerRadius(11.dp.toPx(), 11.dp.toPx()),
                style = Stroke(width = 0.9.dp.toPx()),
            )

            // Subtle corner accents
            val dotOffset = 14.dp.toPx()
            val dotRadius = 2.dp.toPx()
            listOf(
                Offset(dotOffset, dotOffset),
                Offset(size.width - dotOffset, dotOffset),
                Offset(dotOffset, size.height - dotOffset),
                Offset(size.width - dotOffset, size.height - dotOffset),
            ).forEach { corner ->
                drawCircle(
                    color = accentColor.copy(alpha = 0.45f),
                    radius = dotRadius,
                    center = corner,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun PaperCard(
    note: NoteDto,
    canEdit: Boolean,
    onEditClick: () -> Unit,
    onDeleteClick: (() -> Unit)? = null,
    isReplyUnlocked: Boolean = false,
    canReply: Boolean = false,
    onReplyClick: (() -> Unit)? = null,
    onDeleteReplyClick: (() -> Unit)? = null,
    canSaveNoteImage: Boolean = false,
    onSaveNoteImage: (() -> Unit)? = null,
    canSaveReplyImage: Boolean = false,
    onSaveReplyImage: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var confirmDeleteNote by remember(note.id) { mutableStateOf(false) }
    var confirmDeleteReply by remember(note.reply?.id) { mutableStateOf(false) }
    val handwritingFamily = FontLoader.rememberHandwritingFontFamilyOrNull(note.font)
    val uiFamily = FontLoader.uiFontFamily
    val textColor = Color(note.paperDesign.textHex)
    val accentColor = Color(note.paperDesign.accentHex)
    val isLightNotePaper = note.paperDesign == PaperDesign.WARM_CREAM || note.paperDesign == PaperDesign.FROST_BLUE
    val noteDeleteColor = if (isLightNotePaper) Color(0xFFB33945) else Color(0xFFFFA8B0)

    val recipientHeaderText = "${formatHonorific(note.recipientName)}에게"
    val fromLabel = when {
        note.isAnonymous && note.isMine -> "익명 (내 글)"
        note.isAnonymous -> "익명"
        !note.authorDisplayName.isNullOrBlank() -> formatHonorific(note.authorDisplayName!!)
        else -> ""
    }
    val hasJpInNote = FontLoader.containsJapaneseOrCjk(recipientHeaderText) ||
        FontLoader.containsJapaneseOrCjk(note.content) ||
        FontLoader.containsJapaneseOrCjk(fromLabel)
    val noteJpFallback = FontLoader.rememberJpFallbackFontFamily(note.font, needed = hasJpInNote)

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isCompact = maxWidth < 460.dp

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PaperSurface(
                design = note.paperDesign,
                seedKey = note.id,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = FontLoader.buildHandwritingText(recipientHeaderText, noteJpFallback),
                        color = accentColor,
                        fontFamily = handwritingFamily ?: uiFamily,
                        fontSize = if (isCompact) 18.sp else 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (canSaveNoteImage && onSaveNoteImage != null) {
                            TextButton(
                                onClick = onSaveNoteImage,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "이미지 저장",
                                    color = accentColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        if (canEdit) {
                            TextButton(
                                onClick = onEditClick,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "수정",
                                    color = accentColor,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            if (onDeleteClick != null) {
                                if (confirmDeleteNote) {
                                    TextButton(
                                        onClick = {
                                            confirmDeleteNote = false
                                            onDeleteClick()
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "삭제 확인",
                                            color = noteDeleteColor,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    TextButton(
                                        onClick = { confirmDeleteNote = false },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "취소",
                                            color = accentColor,
                                            fontSize = 12.sp,
                                        )
                                    }
                                } else {
                                    TextButton(
                                        onClick = { confirmDeleteNote = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "삭제",
                                            color = noteDeleteColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (handwritingFamily == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (isCompact) 44.dp else 52.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = "불러오는 중...",
                            color = textColor.copy(alpha = 0.55f),
                            fontFamily = uiFamily,
                            fontSize = 13.sp,
                        )
                    }
                } else {
                    Text(
                        text = FontLoader.buildHandwritingText(note.content, noteJpFallback),
                        color = textColor,
                        fontFamily = handwritingFamily,
                        fontSize = if (isCompact) 21.sp else 25.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = if (isCompact) 30.sp else 35.sp,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = note.id,
                        color = textColor.copy(alpha = 0.42f),
                        fontSize = 10.sp,
                    )
                    if (fromLabel.isNotEmpty() && handwritingFamily != null) {
                        Text(
                            text = FontLoader.buildHandwritingText(fromLabel, noteJpFallback),
                            color = accentColor,
                            fontFamily = handwritingFamily,
                            fontSize = if (isCompact) 17.sp else 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                if (canReply && onReplyClick != null) {
                    val replyBtnLabel = when {
                        note.reply != null -> "답장 수정"
                        note.isAnonymous || note.authorDisplayName.isNullOrBlank() -> "누군가에게 답장 보내기"
                        else -> "${formatHonorific(note.authorDisplayName!!)}에게 답장 보내기"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = onReplyClick,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = replyBtnLabel,
                                color = accentColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            val reply = note.reply
            if (reply != null) {
                val replyFontFamily = FontLoader.rememberHandwritingFontFamilyOrNull(reply.font)
                val replyTextColor = Color(reply.paperDesign.textHex)
                val replyAccentColor = Color(reply.paperDesign.accentHex)
                val isLightReplyPaper = reply.paperDesign == PaperDesign.WARM_CREAM || reply.paperDesign == PaperDesign.FROST_BLUE
                val replyDeleteColor = if (isLightReplyPaper) Color(0xFFB33945) else Color(0xFFFFA8B0)
                val replyHeaderText = "${formatHonorific(reply.authorDisplayName)}의 답장"
                val hasJpInReply = FontLoader.containsJapaneseOrCjk(replyHeaderText) ||
                    FontLoader.containsJapaneseOrCjk(reply.content)
                val replyJpFallback = FontLoader.rememberJpFallbackFontFamily(reply.font, needed = hasJpInReply)

                PaperSurface(
                    design = reply.paperDesign,
                    seedKey = reply.id,
                    modifier = Modifier.padding(start = if (isCompact) 14.dp else 24.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = FontLoader.buildHandwritingText(replyHeaderText, replyJpFallback),
                            color = replyAccentColor,
                            fontFamily = replyFontFamily ?: uiFamily,
                            fontSize = if (isCompact) 16.sp else 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (canSaveReplyImage && onSaveReplyImage != null) {
                                TextButton(
                                    onClick = onSaveReplyImage,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "이미지 저장",
                                        color = replyAccentColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            if (!isReplyUnlocked && reply.isMine) {
                                if (canReply && onDeleteReplyClick != null) {
                                    if (confirmDeleteReply) {
                                        TextButton(
                                            onClick = {
                                                confirmDeleteReply = false
                                                onDeleteReplyClick()
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = "삭제 확인",
                                                color = replyDeleteColor,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        TextButton(
                                            onClick = { confirmDeleteReply = false },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = "취소",
                                                color = replyAccentColor,
                                                fontSize = 11.sp,
                                            )
                                        }
                                    } else {
                                        TextButton(
                                            onClick = { confirmDeleteReply = true },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = "삭제",
                                                color = replyDeleteColor,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "1월 1일 공개",
                                    color = replyAccentColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .border(1.dp, replyAccentColor.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    if (replyFontFamily == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isCompact) 36.dp else 44.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = "불러오는 중...",
                                color = replyTextColor.copy(alpha = 0.55f),
                                fontFamily = uiFamily,
                                fontSize = 13.sp,
                            )
                        }
                    } else {
                        Text(
                            text = FontLoader.buildHandwritingText(reply.content, replyJpFallback),
                            color = replyTextColor,
                            fontFamily = replyFontFamily,
                            fontSize = if (isCompact) 19.sp else 23.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = if (isCompact) 28.sp else 33.sp,
                        )
                    }

                    Text(
                        text = reply.id,
                        color = replyTextColor.copy(alpha = 0.42f),
                        fontSize = 10.sp,
                    )
                }
            }
        }
    }
}
