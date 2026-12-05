package snowdrop.web.font

import androidx.compose.runtime.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import kotlinx.browser.window
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.khronos.webgl.get
import snowdrop.shared.model.HandwritingFont
import snowdrop.web.api.awaitResult

object FontLoader {
    private val cache = mutableStateMapOf<HandwritingFont, FontFamily>()
    private val inFlight = mutableSetOf<HandwritingFont>()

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
    fun rememberHandwritingFontFamily(font: HandwritingFont): FontFamily {
        val cached = cache[font]
        LaunchedEffect(font) {
            if (!cache.containsKey(font)) {
                preloadFont(font)
            }
        }
        return cached ?: FontFamily.SansSerif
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
