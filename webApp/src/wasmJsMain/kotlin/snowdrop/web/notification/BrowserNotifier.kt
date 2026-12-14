package snowdrop.web.notification

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsNotificationPermission(): String = js(
    """
    (function() {
        if (typeof window === 'undefined' || typeof Notification === 'undefined') {
            return 'unsupported';
        }
        return String(Notification.permission || 'default');
    })()
    """,
)

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsRequestNotificationPermission(onResult: (String) -> Unit): Unit = js(
    """
    (function() {
        if (typeof window === 'undefined' || typeof Notification === 'undefined') {
            onResult('unsupported');
            return;
        }
        try {
            var settled = false;
            var finish = function(val) {
                if (settled) return;
                settled = true;
                onResult(String(val || Notification.permission || 'default'));
            };
            var res = Notification.requestPermission(finish);
            if (res && typeof res.then === 'function') {
                res.then(finish, function() { finish(Notification.permission || 'default'); });
            }
        } catch (e) {
            onResult(String(Notification.permission || 'denied'));
        }
    })()
    """,
)

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsShowNotification(
    title: String,
    body: String,
    tag: String,
    onClick: () -> Unit,
): Boolean = js(
    """
    (function() {
        if (typeof window === 'undefined' || typeof Notification === 'undefined') {
            return false;
        }
        if (Notification.permission !== 'granted') {
            return false;
        }
        try {
            var n = new Notification(title, {
                body: body,
                icon: '/favicon.png',
                tag: tag
            });
            n.onclick = function() {
                try { window.focus(); } catch (e) {}
                try { n.close(); } catch (e) {}
                onClick();
            };
            return true;
        } catch (e) {
            return false;
        }
    })()
    """,
)

object BrowserNotifier {
    fun permissionState(): String = jsNotificationPermission()

    suspend fun requestPermission(): String {
        val current = permissionState()
        if (current == "unsupported" || current == "granted" || current == "denied") {
            return current
        }
        return suspendCancellableCoroutine { cont ->
            jsRequestNotificationPermission { result ->
                if (cont.isActive) {
                    cont.resume(result)
                }
            }
        }
    }

    fun showReplyNotification(
        title: String,
        body: String,
        tag: String,
        onClick: () -> Unit,
    ): Boolean = jsShowNotification(title, body, tag, onClick)
}
