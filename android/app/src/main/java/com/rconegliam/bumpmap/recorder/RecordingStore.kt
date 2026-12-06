package com.rconegliam.bumpmap.recorder

import android.content.Context
import com.rconegliam.bumpmap.detection.DetectionStore
import com.rconegliam.bumpmap.detection.isRecordingSummary
import java.io.File
import java.util.UUID

/** Finished groups waiting for the server, one group per summary block or legacy trip. */
data class PendingUploads(val groups: Int = 0, val bytes: Long = 0)

/** App-private queue of summary blocks and legacy recordings. */
object RecordingStore {
    private const val DIR = "recordings"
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
        (list(context) + DetectionStore.list(context))
            .filter { it.name !in activeNames }
            .sortedBy { it.name }

    fun pending(context: Context): PendingUploads {
        val files = finishedFiles(context)
        return PendingUploads(files.map { it.nameWithoutExtension }.distinct().size, files.sumOf { it.length() })
    }

    internal fun uploadFiles(context: Context, summaries: Boolean): List<File> =
        finishedFiles(context).filter { it.isRecordingSummary() == summaries }
            .let { if (summaries) it.sortedBy(File::lastModified) else it }

    private fun list(context: Context): List<File> =
        dir(context).listFiles { file -> file.extension == "csv" }?.toList().orEmpty()

    private fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }
}
