package snowdrop.server

import java.io.File

class BgmConfig(
    private val baNames: Set<String>,
) {
    fun resolveBgmVideoId(displayName: String): String {
        return if (displayName.trim() in baNames) BA_BGM_VIDEO_ID else DEFAULT_BGM_VIDEO_ID
    }

    companion object {
        const val BA_BGM_VIDEO_ID = "HwuRvtu6HlQ"
        const val DEFAULT_BGM_VIDEO_ID = "IPCu6Yxk1NM"

        fun loadDefault(): BgmConfig {
            val envPath = System.getenv("SNOWDROP_BA_LIST_PATH")?.takeIf { it.isNotBlank() }
            val candidates = listOfNotNull(
                envPath?.let { File(it) },
                File(".people/ba.txt"),
                File("../.people/ba.txt"),
            )
            val file = candidates.firstOrNull { it.isFile }
            return if (file != null) fromFile(file) else BgmConfig(emptySet())
        }

        fun fromFile(file: File): BgmConfig {
            if (!file.isFile) return BgmConfig(emptySet())
            val names = file.readLines(Charsets.UTF_8)
                .map { it.removePrefix("\uFEFF").trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()
            return BgmConfig(names)
        }
    }
}
