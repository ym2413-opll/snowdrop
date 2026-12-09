package snowdrop.web.export

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import snowdrop.shared.model.NoteDto
import snowdrop.shared.model.PaperDesign
import snowdrop.shared.model.ReplyDto
import snowdrop.web.api.awaitResult
import snowdrop.web.ui.formatHonorific
import kotlin.js.Promise

private fun jsExportCards(payloadJson: String): Promise<JsBoolean> =
    js("window.__snowdropExport.exportCards(payloadJson)")

@Serializable
private data class ExportCardPayload(
    val id: String,
    val header: String,
    val content: String,
    val footerRight: String = "",
    val backgroundHex: String,
    val borderHex: String,
    val textHex: String,
    val accentHex: String,
    val isLight: Boolean,
    val fontFamily: String,
    val jpFontFamily: String = "",
    val isReply: Boolean = false,
    val quoteHeader: String? = null,
)

@Serializable
private data class ExportCardsRequest(
    val filename: String,
    val title: String? = null,
    val subtitle: String? = null,
    val cards: List<ExportCardPayload>,
)

object PaperImageExporter {
    private val json = Json { encodeDefaults = true }

    suspend fun exportSingleNote(note: NoteDto): Boolean {
        val filename = "${sanitizeFilePart(note.recipientName)}_편지_${sanitizeFilePart(note.id)}.png"
        val req = ExportCardsRequest(
            filename = filename,
            cards = listOf(note.toCardPayload()),
        )
        return runExport(req)
    }

    suspend fun exportSingleReply(note: NoteDto, reply: ReplyDto): Boolean {
        val filename = "${sanitizeFilePart(reply.authorDisplayName)}_답장_${sanitizeFilePart(reply.id)}.png"
        val quote = "${formatHonorific(note.recipientName)}에게 보낸 편지 (${note.id})에 대한 답장"
        val req = ExportCardsRequest(
            filename = filename,
            cards = listOf(reply.toCardPayload(isReply = false, quoteHeader = quote)),
        )
        return runExport(req)
    }

    suspend fun exportRecipientRollingPaper(
        recipientName: String,
        notes: List<NoteDto>,
        includeReplies: Boolean,
    ): Boolean {
        if (notes.isEmpty()) return false
        val cards = buildList {
            for (note in notes) {
                add(note.toCardPayload())
                val reply = note.reply
                if (includeReplies && reply != null) {
                    add(reply.toCardPayload(isReply = true, quoteHeader = null))
                }
            }
        }
        val req = ExportCardsRequest(
            filename = "${sanitizeFilePart(recipientName)}_롤링페이퍼.png",
            title = "${formatHonorific(recipientName)}의 롤링페이퍼",
            subtitle = "총 ${notes.size}통의 편지",
            cards = cards,
        )
        return runExport(req)
    }

    suspend fun exportReceivedReplies(notes: List<NoteDto>): Boolean {
        val withReplies = notes.filter { it.reply != null }
        if (withReplies.isEmpty()) return false
        val cards = withReplies.map { note ->
            val reply = note.reply!!
            val quote = "${formatHonorific(note.recipientName)}에게 보낸 편지 (${note.id})에 대한 답장"
            reply.toCardPayload(isReply = false, quoteHeader = quote)
        }
        val req = ExportCardsRequest(
            filename = "받은_답장_모음.png",
            title = "내가 받은 답장",
            subtitle = "총 ${cards.size}통의 답장",
            cards = cards,
        )
        return runExport(req)
    }

    private suspend fun runExport(req: ExportCardsRequest): Boolean {
        val payloadJson = json.encodeToString(req)
        return jsExportCards(payloadJson).awaitResult().toBoolean()
    }

    private fun NoteDto.toCardPayload(): ExportCardPayload {
        val fromLabel = when {
            isAnonymous && isMine -> "익명 (내 글)"
            isAnonymous -> "익명"
            !authorDisplayName.isNullOrBlank() -> formatHonorific(authorDisplayName!!)
            else -> ""
        }
        val isLight = paperDesign == PaperDesign.WARM_CREAM || paperDesign == PaperDesign.FROST_BLUE
        return ExportCardPayload(
            id = id,
            header = "${formatHonorific(recipientName)}에게",
            content = content,
            footerRight = fromLabel,
            backgroundHex = formatRgbHex(paperDesign.backgroundHex),
            borderHex = formatRgbHex(paperDesign.borderHex),
            textHex = formatRgbHex(paperDesign.textHex),
            accentHex = formatRgbHex(paperDesign.accentHex),
            isLight = isLight,
            fontFamily = font.cssFamily,
            jpFontFamily = font.jpCssFamily,
            isReply = false,
        )
    }

    private fun ReplyDto.toCardPayload(isReply: Boolean, quoteHeader: String?): ExportCardPayload {
        val isLight = paperDesign == PaperDesign.WARM_CREAM || paperDesign == PaperDesign.FROST_BLUE
        return ExportCardPayload(
            id = id,
            header = "${formatHonorific(authorDisplayName)}의 답장",
            content = content,
            footerRight = "",
            backgroundHex = formatRgbHex(paperDesign.backgroundHex),
            borderHex = formatRgbHex(paperDesign.borderHex),
            textHex = formatRgbHex(paperDesign.textHex),
            accentHex = formatRgbHex(paperDesign.accentHex),
            isLight = isLight,
            fontFamily = font.cssFamily,
            jpFontFamily = font.jpCssFamily,
            isReply = isReply,
            quoteHeader = quoteHeader,
        )
    }

    private fun formatRgbHex(argb: Long): String {
        val rgb = (argb and 0xFFFFFFL).toString(16).padStart(6, '0').uppercase()
        return "#$rgb"
    }

    private fun sanitizeFilePart(raw: String): String {
        val cleaned = buildString {
            for (ch in raw.trim()) {
                when {
                    ch in '0'..'9' || ch in 'a'..'z' || ch in 'A'..'Z' -> append(ch)
                    ch in '\uAC00'..'\uD7A3' || ch in '\u3131'..'\u318E' -> append(ch)
                    ch == '-' || ch == '_' -> append(ch)
                    ch == ' ' -> append('_')
                }
            }
        }
        return cleaned.ifEmpty { "snowdrop" }
    }
}
