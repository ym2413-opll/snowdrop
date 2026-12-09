package snowdrop.web.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import snowdrop.shared.model.RecipientDto
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private data class StarSpec(
    val xFrac: Float,
    val yFrac: Float,
    val radiusDp: Float,
    val phase: Float,
    val speed: Float,
    val warmTint: Boolean,
)

private data class SnowflakeSpec(
    val xFrac: Float,
    val ySeed: Float,
    val radiusDp: Float,
    val fallSpeed: Float,
    val swayAmpDp: Float,
    val swaySpeed: Float,
    val phase: Float,
    val alpha: Float,
)

private data class TreeLightSpec(
    val xOffsetFrac: Float,
    val yFrac: Float,
    val color: Color,
    val phase: Float,
)

private data class OrnamentAnchor(
    val xFracFromCenter: Float,
    val yTreeFrac: Float,
)

private val ornamentAnchors = listOf(
    OrnamentAnchor(0.00f, 0.20f),
    OrnamentAnchor(-0.22f, 0.34f),
    OrnamentAnchor(0.22f, 0.36f),
    OrnamentAnchor(-0.38f, 0.51f),
    OrnamentAnchor(0.00f, 0.49f),
    OrnamentAnchor(0.38f, 0.52f),
    OrnamentAnchor(-0.44f, 0.68f),
    OrnamentAnchor(0.00f, 0.66f),
    OrnamentAnchor(0.44f, 0.69f),
    OrnamentAnchor(-0.27f, 0.82f),
    OrnamentAnchor(0.27f, 0.82f),
)

private val compactOrnamentAnchors = listOf(
    OrnamentAnchor(0.00f, 0.22f),
    OrnamentAnchor(-0.26f, 0.42f),
    OrnamentAnchor(0.26f, 0.44f),
    OrnamentAnchor(-0.31f, 0.64f),
    OrnamentAnchor(0.31f, 0.66f),
    OrnamentAnchor(0.00f, 0.82f),
)

@Composable
fun WinterNightScene(
    recipients: List<RecipientDto>,
    isRecipientUnlocked: (RecipientDto) -> Boolean,
    onRecipientClick: (RecipientDto) -> Unit,
    onShowAllRecipients: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Low-density starfield (30 stars)
    val stars = remember {
        val rng = Random(202612)
        List(30) { idx ->
            StarSpec(
                xFrac = 0.04f + rng.nextFloat() * 0.92f,
                yFrac = 0.04f + rng.nextFloat() * 0.56f,
                radiusDp = 1.2f + rng.nextFloat() * 1.9f,
                phase = rng.nextFloat() * 6.28f,
                speed = 0.8f + rng.nextFloat() * 1.6f,
                warmTint = idx % 4 == 0,
            )
        }
    }

    // Two layers of gently falling snowflakes
    val snowflakes = remember {
        val rng = Random(12252026)
        List(64) { idx ->
            val foreground = idx % 3 == 0
            SnowflakeSpec(
                xFrac = rng.nextFloat(),
                ySeed = rng.nextFloat(),
                radiusDp = if (foreground) 2.2f + rng.nextFloat() * 2.0f else 1.1f + rng.nextFloat() * 1.3f,
                fallSpeed = if (foreground) 0.055f + rng.nextFloat() * 0.03f else 0.030f + rng.nextFloat() * 0.02f,
                swayAmpDp = if (foreground) 14f + rng.nextFloat() * 14f else 6f + rng.nextFloat() * 8f,
                swaySpeed = 0.6f + rng.nextFloat() * 0.9f,
                phase = rng.nextFloat() * 6.28f,
                alpha = if (foreground) 0.82f else 0.48f,
            )
        }
    }

    val treeLights = remember {
        val palette = listOf(
            Color(0xFFFFE082),
            Color(0xFFFF9E9E),
            Color(0xFF9EE6FF),
            Color(0xFFFFF3B8),
        )
        val rng = Random(777)
        List(22) { idx ->
            val row = idx / 4
            val yFrac = 0.20f + row * 0.12f + rng.nextFloat() * 0.05f
            val maxHalf = (yFrac - 0.08f) * 0.62f
            TreeLightSpec(
                xOffsetFrac = (rng.nextFloat() * 2f - 1f) * maxHalf,
                yFrac = yFrac.coerceIn(0.16f, 0.83f),
                color = palette[idx % palette.size],
                phase = rng.nextFloat() * 6.28f,
            )
        }
    }

    var elapsedSeconds by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    elapsedSeconds += dt
                }
                lastNanos = nanos
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isCompact = maxWidth < 600.dp
        val density = androidx.compose.ui.platform.LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        // Responsive tree geometry in pixels
        val groundTopY = heightPx * if (isCompact) 0.78f else 0.80f
        val treeHeight = if (isCompact) {
            (heightPx * 0.46f).coerceIn(210f, 420f)
        } else {
            (heightPx * 0.56f).coerceIn(240f, 520f)
        }
        val treeWidth = (treeHeight * 0.80f).coerceAtMost(widthPx * if (isCompact) 0.88f else 0.78f)
        val treeTopY = groundTopY - treeHeight + 18f
        val treeCenterX = widthPx * 0.5f

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 1. Deep starry night sky
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF050A18),
                        Color(0xFF0C1A34),
                        Color(0xFF172C50),
                        Color(0xFF203A63),
                    ),
                ),
            )

            // Subtle moon aura at top-right
            val moonCenter = Offset(size.width * 0.84f, size.height * 0.16f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0x33FFF3D1),
                        Color(0x14D9E9FF),
                        Color.Transparent,
                    ),
                    center = moonCenter,
                    radius = 120.dp.toPx(),
                ),
                radius = 120.dp.toPx(),
                center = moonCenter,
            )
            drawCircle(
                color = Color(0xFFFDF5D9),
                radius = 18.dp.toPx(),
                center = moonCenter,
            )
            drawCircle(
                color = Color(0xFF0D1D3A),
                radius = 15.dp.toPx(),
                center = Offset(moonCenter.x - 7.dp.toPx(), moonCenter.y - 4.dp.toPx()),
            )

            // 2. Low-density twinkling stars
            for (star in stars) {
                val twinkle = 0.35f + 0.65f * ((sin(elapsedSeconds * star.speed + star.phase) + 1f) * 0.5f)
                val center = Offset(star.xFrac * size.width, star.yFrac * size.height)
                val r = star.radiusDp.dp.toPx()
                val baseColor = if (star.warmTint) Color(0xFFFFF2C6) else Color(0xFFE7F2FF)
                drawCircle(
                    color = baseColor.copy(alpha = twinkle * 0.25f),
                    radius = r * 2.8f,
                    center = center,
                )
                drawCircle(
                    color = baseColor.copy(alpha = twinkle),
                    radius = r,
                    center = center,
                )
            }

            // 3. Snow-covered hills at bottom
            drawSnowGround(groundTopY)

            // 4. Centered Christmas pine tree with snow-dusted tiers
            drawCenteredTree(
                centerX = treeCenterX,
                topY = treeTopY,
                treeWidth = treeWidth,
                treeHeight = treeHeight,
                elapsedSeconds = elapsedSeconds,
                lights = treeLights,
            )

            // 5. Gently falling snow
            for (flake in snowflakes) {
                val yNorm = (flake.ySeed + elapsedSeconds * flake.fallSpeed) % 1.0f
                val sway = sin(elapsedSeconds * flake.swaySpeed + flake.phase) * flake.swayAmpDp.dp.toPx()
                val fx = (flake.xFrac * size.width + sway + size.width) % size.width
                val fy = yNorm * size.height
                drawCircle(
                    color = Color.White.copy(alpha = flake.alpha),
                    radius = flake.radiusDp.dp.toPx(),
                    center = Offset(fx, fy),
                )
            }
        }

        // 6. Responsive randomized recipient ornaments on tree + overflow chips & directory button at snow base
        val recipientIdsKey = remember(recipients) { recipients.map { it.id }.toSet() }
        val shuffledOrderIds = remember(recipientIdsKey) { recipients.map { it.id }.shuffled() }
        val orderedRecipients = remember(recipients, shuffledOrderIds) {
            val byId = recipients.associateBy { it.id }
            shuffledOrderIds.mapNotNull { byId[it] }
        }

        val activeAnchors = if (isCompact) compactOrnamentAnchors else ornamentAnchors
        val treeRecipients = orderedRecipients.take(activeAnchors.size)
        val overflowRecipients = orderedRecipients.drop(activeAnchors.size)
        val marginPx = with(density) { 8.dp.roundToPx() }

        treeRecipients.forEachIndexed { index, recipient ->
            val anchor = activeAnchors[index]
            val oxPx = treeCenterX + anchor.xFracFromCenter * treeWidth
            val oyPx = treeTopY + anchor.yTreeFrac * treeHeight

            OrnamentTag(
                recipient = recipient,
                index = index,
                isUnlocked = isRecipientUnlocked(recipient),
                isCompact = isCompact,
                onClick = { onRecipientClick(recipient) },
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        val maxX = (widthPx.roundToInt() - placeable.width - marginPx).coerceAtLeast(marginPx)
                        val maxY = (heightPx.roundToInt() - placeable.height - marginPx).coerceAtLeast(marginPx)
                        val x = (oxPx - placeable.width / 2f).roundToInt().coerceIn(marginPx, maxX)
                        val y = (oyPx - placeable.height / 2f).roundToInt().coerceIn(marginPx, maxY)
                        layout(placeable.width, placeable.height) {
                            placeable.placeRelative(x, y)
                        }
                    }
                    .widthIn(min = if (isCompact) 76.dp else 88.dp, max = 220.dp),
            )
        }

        if (overflowRecipients.isNotEmpty()) {
            val previewOverflow = overflowRecipients.take(8)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 18.dp, start = 16.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                previewOverflow.forEachIndexed { i, recipient ->
                    OrnamentTag(
                        recipient = recipient,
                        index = i + treeRecipients.size,
                        isUnlocked = isRecipientUnlocked(recipient),
                        isCompact = isCompact,
                        onClick = { onRecipientClick(recipient) },
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xE0254675))
                        .border(1.dp, Color(0xFFFFDF80), RoundedCornerShape(14.dp))
                        .clickable(onClick = onShowAllRecipients)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = if (overflowRecipients.size > previewOverflow.size) {
                            "전체 보기 (+${overflowRecipients.size - previewOverflow.size})"
                        } else {
                            "전체 보기"
                        },
                        color = Color(0xFFFFF5D4),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun OrnamentTag(
    recipient: RecipientDto,
    index: Int,
    isUnlocked: Boolean,
    isCompact: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ornamentColors = listOf(
        Color(0xFFC94A5A),
        Color(0xFFD99B38),
        Color(0xFF3E7CB1),
        Color(0xFF7D5BA6),
        Color(0xFF3A8D6B),
    )
    val badgeColor = ornamentColors[index % ornamentColors.size]
    val countLabel = if (isUnlocked) "${recipient.noteCount}통" else if (recipient.myNoteCount > 0) "내 편지" else "쓰기"

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xCC0D1B34))
            .border(
                width = 1.dp,
                color = if (recipient.myNoteCount > 0) Color(0xFFFFDF80) else Color(0x66DCEBFF),
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(1.dp, Color(0xB3FFF5D6), CircleShape),
            )
            Text(
                text = formatHonorific(recipient.name),
                color = Color(0xFFF6FAFF),
                fontSize = if (isCompact) 12.sp else 13.sp,
                fontWeight = FontWeight.Bold,
                softWrap = false,
                maxLines = 1,
            )
        }
        Text(
            text = countLabel,
            color = if (recipient.myNoteCount > 0) Color(0xFFFFE58F) else Color(0xFFB5CDE8),
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

private fun DrawScope.drawSnowGround(groundTopY: Float) {
    val backHill = Path().apply {
        moveTo(0f, groundTopY + 18.dp.toPx())
        cubicTo(
            size.width * 0.28f, groundTopY - 26.dp.toPx(),
            size.width * 0.70f, groundTopY + 10.dp.toPx(),
            size.width, groundTopY - 14.dp.toPx(),
        )
        lineTo(size.width, size.height)
        lineTo(0f, size.height)
        close()
    }
    drawPath(
        path = backHill,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFFCDE0F4), Color(0xFFB8CFE8)),
            startY = groundTopY - 28.dp.toPx(),
            endY = size.height,
        ),
    )

    val frontHill = Path().apply {
        moveTo(0f, groundTopY + 8.dp.toPx())
        cubicTo(
            size.width * 0.25f, groundTopY + 34.dp.toPx(),
            size.width * 0.52f, groundTopY - 12.dp.toPx(),
            size.width * 0.80f, groundTopY + 18.dp.toPx(),
        )
        cubicTo(
            size.width * 0.92f, groundTopY + 26.dp.toPx(),
            size.width * 0.97f, groundTopY + 14.dp.toPx(),
            size.width, groundTopY + 12.dp.toPx(),
        )
        lineTo(size.width, size.height)
        lineTo(0f, size.height)
        close()
    }
    drawPath(
        path = frontHill,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFFF6FAFF), Color(0xFFDFECFA)),
            startY = groundTopY - 14.dp.toPx(),
            endY = size.height,
        ),
    )
}

private fun DrawScope.drawCenteredTree(
    centerX: Float,
    topY: Float,
    treeWidth: Float,
    treeHeight: Float,
    elapsedSeconds: Float,
    lights: List<TreeLightSpec>,
) {
    // Soft snow shadow under tree
    drawOval(
        color = Color(0x337696BA),
        topLeft = Offset(centerX - treeWidth * 0.34f, topY + treeHeight - 10.dp.toPx()),
        size = Size(treeWidth * 0.68f, 20.dp.toPx()),
    )

    // Tree trunk
    val trunkW = treeWidth * 0.13f
    val trunkH = treeHeight * 0.14f
    val trunkTop = topY + treeHeight - trunkH
    drawRect(
        color = Color(0xFF4E301F),
        topLeft = Offset(centerX - trunkW / 2f, trunkTop),
        size = Size(trunkW, trunkH),
    )

    // 4 pine tiers from bottom to top
    val tiers = 4
    for (t in (tiers - 1) downTo 0) {
        val tierTopFrac = t * 0.18f
        val tierBottomFrac = 0.33f + t * 0.19f
        val yTop = topY + treeHeight * tierTopFrac
        val yBottom = topY + treeHeight * tierBottomFrac
        val halfW = treeWidth * (0.21f + t * 0.095f)

        val tierPath = Path().apply {
            moveTo(centerX, yTop)
            lineTo(centerX + halfW, yBottom)
            quadraticTo(centerX + halfW * 0.45f, yBottom + 10.dp.toPx(), centerX, yBottom + 4.dp.toPx())
            quadraticTo(centerX - halfW * 0.45f, yBottom + 10.dp.toPx(), centerX - halfW, yBottom)
            close()
        }

        drawPath(
            path = tierPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF216445),
                    Color(0xFF13442E),
                ),
                startY = yTop,
                endY = yBottom + 10.dp.toPx(),
            ),
        )

        // Delicate snow dusting along tier edge
        val snowRim = Path().apply {
            moveTo(centerX - halfW * 0.96f, yBottom - 2.dp.toPx())
            quadraticTo(centerX - halfW * 0.45f, yBottom + 9.dp.toPx(), centerX, yBottom + 3.dp.toPx())
            quadraticTo(centerX + halfW * 0.45f, yBottom + 9.dp.toPx(), centerX + halfW * 0.96f, yBottom - 2.dp.toPx())
            quadraticTo(centerX + halfW * 0.45f, yBottom + 4.dp.toPx(), centerX, yBottom - 1.dp.toPx())
            quadraticTo(centerX - halfW * 0.45f, yBottom + 4.dp.toPx(), centerX - halfW * 0.96f, yBottom - 2.dp.toPx())
            close()
        }
        drawPath(path = snowRim, color = Color(0xDCEAF4FF))
    }

    // Fairy lights
    for (light in lights) {
        val pulse = 0.45f + 0.55f * ((sin(elapsedSeconds * 2.2f + light.phase) + 1f) * 0.5f)
        val lx = centerX + light.xOffsetFrac * treeWidth
        val ly = topY + light.yFrac * treeHeight
        drawCircle(
            color = light.color.copy(alpha = pulse * 0.35f),
            radius = 8.dp.toPx(),
            center = Offset(lx, ly),
        )
        drawCircle(
            color = light.color.copy(alpha = 0.7f + 0.3f * pulse),
            radius = 2.8.dp.toPx(),
            center = Offset(lx, ly),
        )
    }

    // Golden star at top
    val starCenter = Offset(centerX, topY - 4.dp.toPx())
    val starPulse = 0.75f + 0.25f * sin(elapsedSeconds * 2.5f)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0x66FFE27A).copy(alpha = 0.45f * starPulse),
                Color.Transparent,
            ),
            center = starCenter,
            radius = 28.dp.toPx(),
        ),
        radius = 28.dp.toPx(),
        center = starCenter,
    )
    drawFivePointStar(
        center = starCenter,
        outerRadius = 13.dp.toPx(),
        innerRadius = 5.5.dp.toPx(),
        color = Color(0xFFFFDF73),
    )
}

private fun DrawScope.drawFivePointStar(
    center: Offset,
    outerRadius: Float,
    innerRadius: Float,
    color: Color,
) {
    val path = Path()
    for (i in 0 until 10) {
        val angle = -PI / 2.0 + i * PI / 5.0
        val r = if (i % 2 == 0) outerRadius else innerRadius
        val x = center.x + (cos(angle) * r).toFloat()
        val y = center.y + (sin(angle) * r).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path = path, color = color)
}
