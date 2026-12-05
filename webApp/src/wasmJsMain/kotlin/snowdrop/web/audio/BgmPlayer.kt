package snowdrop.web.audio

private fun jsSetBgmVideo(videoId: String): Unit =
    js("window.__snowdropBgm && window.__snowdropBgm.setVideo(videoId)")

private fun jsToggleBgmMute(): Boolean =
    js("window.__snowdropBgm ? window.__snowdropBgm.toggleMute() : false")

private fun jsIsBgmMuted(): Boolean =
    js("window.__snowdropBgm ? window.__snowdropBgm.isMuted() : false")

private fun jsGetBgmState(): String =
    js("window.__snowdropBgm ? window.__snowdropBgm.getState() : 'idle'")

object BgmPlayer {
    fun setVideo(videoId: String) {
        jsSetBgmVideo(videoId)
    }

    fun toggleMute(): Boolean {
        return jsToggleBgmMute()
    }

    fun isMuted(): Boolean {
        return jsIsBgmMuted()
    }

    fun getState(): String {
        return jsGetBgmState()
    }
}
