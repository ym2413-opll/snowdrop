package snowdrop.web.font

import androidx.compose.runtime.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.withStyle
import kotlinx.browser.window
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.khronos.webgl.get
import snowdrop.shared.model.HandwritingFont
import snowdrop.web.api.awaitResult

object FontLoader {
    var uiFontFamily by mutableStateOf<FontFamily?>(null)
        private set

    private val cache = mutableStateMapOf<HandwritingFont, FontFamily>()
    private val inFlight = mutableSetOf<HandwritingFont>()
    private val jpCache = mutableStateMapOf<HandwritingFont, FontFamily>()
    private val jpInFlight = mutableSetOf<HandwritingFont>()

    suspend fun preloadUiFont(): FontFamily? {
        uiFontFamily?.let { return it }
        return try {
            coroutineScope {
                val regularJob = async { fetchFontBytes("/fonts/PretendardJP-Regular.otf") }
                val boldJob = async { fetchFontBytes("/fonts/PretendardJP-Bold.otf") }
                val regularBytes = regularJob.await()
                val boldBytes = boldJob.await()
                val family = FontFamily(
                    Font(identity = "PretendardJP-Regular", data = regularBytes, weight = FontWeight.Normal),
                    Font(identity = "PretendardJP-Medium", data = regularBytes, weight = FontWeight.Medium),
                    Font(identity = "PretendardJP-SemiBold", data = boldBytes, weight = FontWeight.SemiBold),
                    Font(identity = "PretendardJP-Bold", data = boldBytes, weight = FontWeight.Bold),
                )
                uiFontFamily = family
                family
            }
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun preloadFont(font: HandwritingFont): FontFamily? {
        cache[font]?.let { return it }
        if (!inFlight.add(font)) return cache[font]
        return try {
            val bytes = fetchFontBytes("/fonts/${font.fileName}")
            val family = FontFamily(
                Font(identity = "${font.name}-normal", data = bytes, weight = FontWeight.Normal),
                Font(identity = "${font.name}-bold", data = bytes, weight = FontWeight.Bold),
            )
            cache[font] = family
            family
        } catch (_: Throwable) {
            null
        } finally {
            inFlight.remove(font)
        }
    }

    @Composable
    fun rememberHandwritingFontFamilyOrNull(font: HandwritingFont): FontFamily? {
        val cached = cache[font]
        LaunchedEffect(font) {
            if (!cache.containsKey(font)) {
                preloadFont(font)
            }
        }
        return cached
    }

    @Composable
    fun rememberHandwritingFontFamily(font: HandwritingFont): FontFamily {
        return rememberHandwritingFontFamilyOrNull(font) ?: uiFontFamily ?: FontFamily.SansSerif
    }

    suspend fun preloadJpFallbackFont(font: HandwritingFont): FontFamily? {
        jpCache[font]?.let { return it }
        if (!jpInFlight.add(font)) return jpCache[font]
        return try {
            val bytes = fetchFontBytes("/fonts/${font.jpFileName}")
            val family = FontFamily(
                Font(identity = "${font.name}-jp-normal", data = bytes, weight = FontWeight.Normal),
                Font(identity = "${font.name}-jp-bold", data = bytes, weight = FontWeight.Bold),
            )
            jpCache[font] = family
            family
        } catch (_: Throwable) {
            null
        } finally {
            jpInFlight.remove(font)
        }
    }

    @Composable
    fun rememberJpFallbackFontFamily(
        font: HandwritingFont,
        needed: Boolean = true,
    ): FontFamily {
        val cached = jpCache[font]
        LaunchedEffect(font, needed) {
            if (needed && !jpCache.containsKey(font)) {
                preloadJpFallbackFont(font)
            }
        }
        return cached ?: uiFontFamily ?: FontFamily.SansSerif
    }

    fun containsJapaneseOrCjk(text: String): Boolean {
        return text.any(::isJapaneseOrCjkChar)
    }

    fun buildHandwritingText(
        text: String,
        jpFallbackFamily: FontFamily,
    ): AnnotatedString {
        if (text.isEmpty() || !containsJapaneseOrCjk(text)) {
            return AnnotatedString(text)
        }
        return buildAnnotatedString {
            var i = 0
            while (i < text.length) {
                val isJp = isJapaneseOrCjkChar(text[i])
                var j = i + 1
                while (j < text.length && isJapaneseOrCjkChar(text[j]) == isJp) {
                    j++
                }
                val chunk = text.substring(i, j)
                if (isJp) {
                    withStyle(SpanStyle(fontFamily = jpFallbackFamily)) {
                        append(chunk)
                    }
                } else {
                    append(chunk)
                }
                i = j
            }
        }
    }

    private fun isJapaneseOrCjkChar(c: Char): Boolean {
        return c in '\u3040'..'\u309F' ||
            c in '\u30A0'..'\u30FF' ||
            c in '\u31F0'..'\u31FF' ||
            c in '\uFF65'..'\uFF9F' ||
            c in '\u4E00'..'\u9FFF' ||
            c in '\u3400'..'\u4DBF' ||
            c in '\uF900'..'\uFAFF' ||
            c in '\u3000'..'\u303F' ||
            c in '\uFF01'..'\uFF60'
    }

    private suspend fun fetchFontBytes(url: String): ByteArray {
        val response = window.fetch(url).awaitResult()
        if (!response.ok) error("Failed to load font $url: ${response.status}")
        val buffer: ArrayBuffer = response.arrayBuffer().awaitResult()
        val view = Int8Array(buffer)
        val bytes = ByteArray(view.length)
        for (i in 0 until view.length) {
            bytes[i] = view[i]
        }
        return bytes
    }
}
