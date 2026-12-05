package snowdrop.server

import org.slf4j.LoggerFactory
import java.io.File

class BgmConfig(
    baNames: Set<String>,
) {
    private val exactNames: Set<String> = baNames
        .map(::normalizeName)
        .filter { it.isNotEmpty() }
        .toSet()

    private val strippedNames: Set<String> = exactNames
        .map(::stripCohortPrefix)
        .filter { it.isNotEmpty() }
        .toSet()

    fun resolveBgmVideoId(displayName: String): String {
        val normalized = normalizeName(displayName)
        val stripped = stripCohortPrefix(normalized)
        val matched = normalized in exactNames || (stripped.isNotEmpty() && stripped in strippedNames)
        return if (matched) BA_BGM_VIDEO_ID else DEFAULT_BGM_VIDEO_ID
    }

    companion object {
        const val BA_BGM_VIDEO_ID = "HwuRvtu6HlQ"
        const val DEFAULT_BGM_VIDEO_ID = "IPCu6Yxk1NM"

        private val logger = LoggerFactory.getLogger(BgmConfig::class.java)
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val COHORT_PREFIX_REGEX = Regex("^\\d+기\\s*")

        private fun normalizeName(raw: String): String {
            return raw.removePrefix("\uFEFF").trim().replace(WHITESPACE_REGEX, " ")
        }

        private fun stripCohortPrefix(normalized: String): String {
            return normalized.replace(COHORT_PREFIX_REGEX, "").trim()
        }

        fun loadDefault(): BgmConfig {
            val envPath = System.getenv("SNOWDROP_BA_LIST_PATH")?.takeIf { it.isNotBlank() }
            val candidates = listOfNotNull(
                envPath?.let { File(it) },
                File(".people/ba.txt"),
                File("../.people/ba.txt"),
            )
            val file = candidates.firstOrNull { it.isFile }
            if (file == null) {
                logger.warn("No ba.txt file found in candidates: {}", candidates.map { it.path })
                return BgmConfig(emptySet())
            }
            val config = fromFile(file)
            logger.info("Loaded {} BGM names from {}", config.exactNames.size, file.path)
            return config
        }

        fun fromFile(file: File): BgmConfig {
            if (!file.isFile) return BgmConfig(emptySet())
            val names = file.readLines(Charsets.UTF_8)
                .map(::normalizeName)
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()
            return BgmConfig(names)
        }
    }
}
