package journal

import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private val jpegSignature = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
private val unsafeFilenameCharacters = Regex("[^A-Za-z0-9-]+")

internal fun tradePictureExtension(bytes: ByteArray): String? {
    fun startsWith(signature: ByteArray) =
        bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it] }
    return when {
        startsWith(pngSignature) -> "png"
        startsWith(jpegSignature) -> "jpg"
        else -> null
    }
}

internal fun tradePictureFilename(
    key: TradeKey, number: Long?, pair: String, side: Direction, time: Instant, bytes: ByteArray
): String {
    val extension = tradePictureExtension(bytes) ?: "bin"
    val tradeNumber = number?.let { "trade-$it" } ?: "trade-${key.workflow.name}-${key.id}"
    val safePair = unsafeFilenameCharacters.replace(pair, "-").trim('-').take(60).ifEmpty { "pair" }
    val date = time.atOffset(ZoneOffset.UTC).toLocalDate()
    return "${tradeNumber}_${safePair}_${side.name}_$date.$extension"
}

internal suspend fun writeTradeArchive(
    target: Path, planned: List<Trade>, quick: List<LoggedTrade>, numbers: Map<TradeKey, Long>,
    loadPicture: suspend (TradeKey) -> ByteArray?
) {
    ZipOutputStream(Files.newOutputStream(target).buffered()).use { zip ->
        val pictures = mutableMapOf<TradeKey, String>()
        suspend fun addPicture(key: TradeKey, pair: String, side: Direction, time: Instant) {
            val bytes = requireNotNull(loadPicture(key)) { "A trade attachment could not be read." }
            val name = "pictures/" + tradePictureFilename(key, numbers[key], pair, side, time, bytes)
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
            pictures[key] = name
        }

        for (trade in planned) {
            if (trade.details?.hasPicture == true) {
                addPicture(TradeKey(TradeWorkflow.Planned, trade.id), "BTC/USDT", trade.plan.direction,
                    trade.closed ?: trade.created)
            }
        }
        for (record in quick) {
            if (record.hasPicture) {
                val trade = record.trade
                addPicture(TradeKey(TradeWorkflow.Quick, record.id), trade.pair, trade.direction, trade.closed)
            }
        }
        zip.putNextEntry(ZipEntry("trades.csv"))
        val writer = OutputStreamWriter(zip, Charsets.UTF_8).buffered()
        writeTradeCsv(writer, planned, quick, numbers, pictures)
        writer.flush()
        zip.closeEntry()
    }
}
