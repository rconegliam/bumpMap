package com.rconegliam.bumpmap.recorder

import android.content.Context
import com.rconegliam.bumpmap.detection.DetectionStore
import com.rconegliam.bumpmap.detection.isRecordingSummary
import com.rconegliam.bumpmap.detection.trimLegacyDetections
import java.io.File
import java.io.IOException
import java.util.UUID

/** Finished summary blocks waiting for the server. */
data class PendingUploads(val groups: Int = 0, val bytes: Long = 0)

/** App-private queue of privacy-trimmed summary blocks. */
object RecordingStore {
    private val activeNames = mutableSetOf<String>()

    @Synchronized
    internal fun newSummary(context: Context, tripId: UUID, block: Int): File =
        DetectionStore.newSummary(context, tripId, block).also { activeNames += it.name }

    @Synchronized
    fun finish(file: File) {
        activeNames.remove(file.name)
    }

    /** Finished files only. A mid-recording process exit also leaves a recoverable summary. */
    @Synchronized
    internal fun finishedFiles(context: Context): List<File> =
        DetectionStore.list(context)
            .filter { it.name !in activeNames }
            .sortedBy { it.name }

    fun pending(context: Context): PendingUploads {
        val files = finishedFiles(context)
        return PendingUploads(files.map { it.nameWithoutExtension }.distinct().size, files.sumOf { it.length() })
    }

    internal fun uploadFiles(context: Context): List<File> =
        finishedFiles(context).filter(File::isRecordingSummary).sortedBy(File::lastModified)

    @Synchronized
    internal fun stageLegacySummaries(context: Context) {
        val preferences = context.getSharedPreferences("privacy-trimmed-legacy", Context.MODE_PRIVATE)
        val detections = File(context.filesDir, "detections")
        val recordings = File(context.filesDir, "recordings")
        val legacyName = Regex("""bumpmap_[0-9]{8}_[0-9]{6}""")
        for (file in detections.listFiles().orEmpty()) {
            val name = file.nameWithoutExtension
            if (file.extension != "ndjson" || !legacyName.matches(name) || preferences.contains(name) ||
                !File(recordings, "$name.csv").isFile) continue
            val id = UUID.nameUUIDFromBytes("privacy-trimmed-legacy/$name".encodeToByteArray())
            val staged = DetectionStore.summaryPath(context, id, 0)
            if (!staged.exists()) {
                val lines = file.useLines(block = ::trimLegacyDetections)
                if (!lines.isNullOrEmpty()) {
                    val temporary = File(staged.parentFile, "${staged.name}.tmp")
                    temporary.bufferedWriter().use { output -> lines.forEach { output.appendLine(it) } }
                    if (!temporary.renameTo(staged)) throw IOException("Cannot stage private legacy summary")
                }
            }
            if (!preferences.edit().putBoolean(name, true).commit()) throw IOException("Cannot checkpoint legacy summary")
        }
    }
}
