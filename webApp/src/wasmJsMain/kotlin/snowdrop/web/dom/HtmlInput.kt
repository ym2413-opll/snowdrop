package snowdrop.web.dom

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/**
 * Optional window-coordinate clipping bounds provided by scrollable modals so overlaid
 * HTML inputs clip cleanly inside the scroll viewport instead of overflowing the modal.
 */
val LocalDomClipBounds = compositionLocalOf<Rect?> { null }

private fun jsDevicePixelRatio(): Double = js("window.devicePixelRatio || 1")

private fun jsAddVisualViewportListener(onChanged: () -> Unit): Int = js(
    """
    (function() {
        var map = window.__snowdropVvHandlers || (window.__snowdropVvHandlers = {});
        var id = (window.__snowdropVvNextId = (window.__snowdropVvNextId || 0) + 1);
        var handler = function() { onChanged(); };
        map[id] = handler;
        if (window.visualViewport) {
            window.visualViewport.addEventListener('resize', handler);
            window.visualViewport.addEventListener('scroll', handler);
        }
        return id;
    })()
    """,
)

private fun jsRemoveVisualViewportListener(id: Int): Unit = js(
    """
    (function() {
        var map = window.__snowdropVvHandlers;
        if (!map || !map[id]) return;
        var handler = map[id];
        delete map[id];
        if (window.visualViewport) {
            window.visualViewport.removeEventListener('resize', handler);
            window.visualViewport.removeEventListener('scroll', handler);
        }
    })()
    """,
)

private fun jsPickTextFile(onLoaded: (String) -> Unit): Unit = js(
    """
    (function() {
        var input = document.createElement('input');
        input.type = 'file';
        input.accept = '.txt,text/plain';
        input.style.display = 'none';
        input.onchange = function(ev) {
            var file = input.files && input.files[0];
            if (file) {
                var reader = new FileReader();
                reader.onload = function() {
                    onLoaded(String(reader.result || ''));
                };
                reader.readAsText(file, 'UTF-8');
            }
            if (input.parentNode) input.parentNode.removeChild(input);
        };
        document.body.appendChild(input);
        input.click();
    })()
    """,
)

private fun jsDownloadTextFile(filename: String, content: String): Unit = js(
    """
    (function() {
        var blob = new Blob([content], { type: 'text/plain;charset=utf-8' });
        var url = URL.createObjectURL(blob);
        var a = document.createElement('a');
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        setTimeout(function() { URL.revokeObjectURL(url); }, 1000);
    })()
    """,
)

private fun jsCopyToClipboard(text: String): Unit = js(
    """
    (function() {
        if (navigator.clipboard && navigator.clipboard.writeText) {
            navigator.clipboard.writeText(text);
        }
    })()
    """,
)

fun pickTextFile(onLoaded: (String) -> Unit) = jsPickTextFile(onLoaded)

fun downloadTextFile(filename: String, content: String) = jsDownloadTextFile(filename, content)

fun copyToClipboard(text: String) = jsCopyToClipboard(text)

private fun applyElementBoundsAndClip(
    element: HTMLElement,
    coords: LayoutCoordinates?,
    clipBounds: Rect?,
) {
    if (coords == null || !coords.isAttached) return
    val rect = coords.boundsInWindow()
    val dpr = jsDevicePixelRatio().let { if (it <= 0.0) 1.0 else it }
    val left = rect.left / dpr
    val top = rect.top / dpr
    val width = (rect.width / dpr).coerceAtLeast(0.0)
    val height = (rect.height / dpr).coerceAtLeast(0.0)

    element.style.left = "${left}px"
    element.style.top = "${top}px"
    element.style.width = "${width}px"
    element.style.height = "${height}px"

    val isFocused = document.activeElement == element
    if (clipBounds == null) {
        element.style.opacity = "1"
        element.style.setProperty("pointer-events", "auto")
        element.style.setProperty("clip-path", "none")
        return
    }

    val clipLeftPx = clipBounds.left / dpr
    val clipTopPx = clipBounds.top / dpr
    val clipRightPx = clipBounds.right / dpr
    val clipBottomPx = clipBounds.bottom / dpr

    val insetTop = (clipTopPx - top).coerceAtLeast(0.0)
    val insetLeft = (clipLeftPx - left).coerceAtLeast(0.0)
    val insetBottom = ((top + height) - clipBottomPx).coerceAtLeast(0.0)
    val insetRight = ((left + width) - clipRightPx).coerceAtLeast(0.0)

    val visibleW = width - insetLeft - insetRight
    val visibleH = height - insetTop - insetBottom
    if (visibleW <= 1.0 || visibleH <= 1.0) {
        if (isFocused) {
            element.style.opacity = "1"
            element.style.setProperty("pointer-events", "auto")
            element.style.setProperty("clip-path", "none")
        } else {
            element.style.opacity = "0"
            element.style.setProperty("pointer-events", "none")
            element.style.setProperty("clip-path", "inset(100%)")
        }
    } else {
        element.style.opacity = "1"
        element.style.setProperty("pointer-events", "auto")
        element.style.setProperty("clip-path", "inset(${insetTop}px ${insetRight}px ${insetBottom}px ${insetLeft}px)")
    }
}

/**
 * Native HTML <input> overlaid accurately onto a Compose Box so Korean/CJK IME
 * composition works reliably on Compose Multiplatform Web (wasmJs).
 */
@Composable
fun HtmlTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    isPassword: Boolean = false,
    textColorCss: String = "#F4F8FF",
    fontFamilyCss: String = "'PretendardJP', sans-serif",
    fontSizePx: Int = 16,
    paddingHorizontalPx: Int = 12,
    lightBackground: Boolean = false,
    enabled: Boolean = true,
    onSubmit: (() -> Unit)? = null,
) {
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnSubmit by rememberUpdatedState(onSubmit)
    val clipBounds = LocalDomClipBounds.current
    val latestClipBounds by rememberUpdatedState(clipBounds)
    var isComposing by remember { mutableStateOf(false) }
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val inputElement = remember {
        (document.createElement("input") as HTMLInputElement).apply {
            className = if (lightBackground) "snowdrop-input snowdrop-input-light" else "snowdrop-input"
            type = if (isPassword) "password" else "text"
            this.placeholder = placeholder
            autocomplete = if (isPassword) "current-password" else "off"
            setAttribute("autocapitalize", "none")
            setAttribute("autocorrect", "off")
            setAttribute("spellcheck", "false")
        }
    }

    LaunchedEffect(placeholder, isPassword, textColorCss, fontFamilyCss, fontSizePx, paddingHorizontalPx, lightBackground, enabled) {
        inputElement.className = if (lightBackground) "snowdrop-input snowdrop-input-light" else "snowdrop-input"
        inputElement.type = if (isPassword) "password" else "text"
        inputElement.placeholder = placeholder
        inputElement.disabled = !enabled
        inputElement.style.color = textColorCss
        inputElement.style.fontFamily = fontFamilyCss
        inputElement.style.fontSize = "${fontSizePx.coerceAtLeast(16)}px"
        inputElement.style.padding = "0 ${paddingHorizontalPx}px"
    }

    LaunchedEffect(clipBounds) {
        applyElementBoundsAndClip(inputElement, lastCoords, clipBounds)
    }

    LaunchedEffect(value) {
        if (!isComposing && inputElement.value != value) {
            inputElement.value = value
        }
    }

    DisposableEffect(inputElement) {
        val overlay = document.getElementById("dom-overlay") ?: document.body
        overlay?.appendChild(inputElement)
        inputElement.value = value

        val reposition = {
            applyElementBoundsAndClip(inputElement, lastCoords, latestClipBounds)
        }
        val onCompStart: (Event) -> Unit = { isComposing = true }
        val onCompEnd: (Event) -> Unit = {
            isComposing = false
            latestOnValueChange(inputElement.value)
        }
        val onInput: (Event) -> Unit = {
            latestOnValueChange(inputElement.value)
        }
        val onKeyDown: (Event) -> Unit = { ev ->
            val kev = ev as? KeyboardEvent
            if (kev != null && kev.key == "Enter" && !isComposing) {
                latestOnSubmit?.invoke()
            }
        }
        val onResize: (Event) -> Unit = { reposition() }
        val onFocus: (Event) -> Unit = { reposition() }

        inputElement.addEventListener("compositionstart", onCompStart)
        inputElement.addEventListener("compositionend", onCompEnd)
        inputElement.addEventListener("input", onInput)
        inputElement.addEventListener("keydown", onKeyDown)
        inputElement.addEventListener("focus", onFocus)
        window.addEventListener("resize", onResize)
        val vvListenerId = jsAddVisualViewportListener(reposition)

        onDispose {
            jsRemoveVisualViewportListener(vvListenerId)
            inputElement.removeEventListener("compositionstart", onCompStart)
            inputElement.removeEventListener("compositionend", onCompEnd)
            inputElement.removeEventListener("input", onInput)
            inputElement.removeEventListener("keydown", onKeyDown)
            inputElement.removeEventListener("focus", onFocus)
            window.removeEventListener("resize", onResize)
            inputElement.parentNode?.removeChild(inputElement)
        }
    }

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            lastCoords = coords
            applyElementBoundsAndClip(inputElement, coords, latestClipBounds)
        },
    )
}

/**
 * Native HTML <textarea> overlaid onto a Compose Box for multi-line Korean IME input
 * with live Nanum handwriting font rendering.
 */
@Composable
fun HtmlTextArea(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    textColorCss: String = "#F4F8FF",
    fontFamilyCss: String = "'NanumGomSinCe', 'HachiMaruPop', 'PretendardJP', sans-serif",
    fontSizePx: Int = 24,
    paddingPx: Int = 14,
    lightBackground: Boolean = false,
    boldHandwriting: Boolean = false,
    enabled: Boolean = true,
) {
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val clipBounds = LocalDomClipBounds.current
    val latestClipBounds by rememberUpdatedState(clipBounds)
    var isComposing by remember { mutableStateOf(false) }
    var lastCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val textareaElement = remember {
        (document.createElement("textarea") as HTMLTextAreaElement).apply {
            className = buildTextareaClass(lightBackground, boldHandwriting)
            this.placeholder = placeholder
            setAttribute("spellcheck", "false")
        }
    }

    LaunchedEffect(placeholder, textColorCss, fontFamilyCss, fontSizePx, paddingPx, lightBackground, boldHandwriting, enabled) {
        textareaElement.className = buildTextareaClass(lightBackground, boldHandwriting)
        textareaElement.placeholder = placeholder
        textareaElement.disabled = !enabled
        textareaElement.style.color = textColorCss
        textareaElement.style.fontFamily = fontFamilyCss
        textareaElement.style.fontSize = "${fontSizePx.coerceAtLeast(16)}px"
        textareaElement.style.padding = "${paddingPx}px"
    }

    LaunchedEffect(clipBounds) {
        applyElementBoundsAndClip(textareaElement, lastCoords, clipBounds)
    }

    LaunchedEffect(value) {
        if (!isComposing && textareaElement.value != value) {
            textareaElement.value = value
        }
    }

    DisposableEffect(textareaElement) {
        val overlay = document.getElementById("dom-overlay") ?: document.body
        overlay?.appendChild(textareaElement)
        textareaElement.value = value

        val reposition = {
            applyElementBoundsAndClip(textareaElement, lastCoords, latestClipBounds)
        }
        val onCompStart: (Event) -> Unit = { isComposing = true }
        val onCompEnd: (Event) -> Unit = {
            isComposing = false
            latestOnValueChange(textareaElement.value)
        }
        val onInput: (Event) -> Unit = {
            latestOnValueChange(textareaElement.value)
        }
        val onResize: (Event) -> Unit = { reposition() }
        val onFocus: (Event) -> Unit = { reposition() }

        textareaElement.addEventListener("compositionstart", onCompStart)
        textareaElement.addEventListener("compositionend", onCompEnd)
        textareaElement.addEventListener("input", onInput)
        textareaElement.addEventListener("focus", onFocus)
        window.addEventListener("resize", onResize)
        val vvListenerId = jsAddVisualViewportListener(reposition)

        onDispose {
            jsRemoveVisualViewportListener(vvListenerId)
            textareaElement.removeEventListener("compositionstart", onCompStart)
            textareaElement.removeEventListener("compositionend", onCompEnd)
            textareaElement.removeEventListener("input", onInput)
            textareaElement.removeEventListener("focus", onFocus)
            window.removeEventListener("resize", onResize)
            textareaElement.parentNode?.removeChild(textareaElement)
        }
    }

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            lastCoords = coords
            applyElementBoundsAndClip(textareaElement, coords, latestClipBounds)
        },
    )
}

private fun buildTextareaClass(lightBackground: Boolean, boldHandwriting: Boolean): String {
    return buildString {
        append("snowdrop-input")
        if (lightBackground) append(" snowdrop-input-light")
        if (boldHandwriting) append(" snowdrop-textarea-bold")
    }
}
