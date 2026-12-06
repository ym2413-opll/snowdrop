package snowdrop.web.ui

/**
 * Formats a person's display name with the Korean honorific suffix "님" without duplicating it.
 */
fun formatHonorific(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.endsWith("님")) trimmed else "${trimmed}님"
}
