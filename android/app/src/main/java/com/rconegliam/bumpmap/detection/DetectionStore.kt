package com.rconegliam.bumpmap.detection

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.UUID

internal const val SUMMARY_PREFIX = "bumpmap_summary_"

/** Stages derived observations for upload, including detections left by earlier app versions. */
internal object DetectionStore {
    private const val DIR = "detections"

    fun newSummary(context: Context, tripId: UUID, block: Int): File =
        File(dir(context), "$SUMMARY_PREFIX${tripId}_$block.ndjson").also {
            if (!it.createNewFile()) throw IOException("Summary file already exists")
        }

    fun list(context: Context): List<File> =
        dir(context).listFiles { file -> file.extension == "ndjson" }
            ?.toList()
            .orEmpty()

    private fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }
}

internal fun File.isRecordingSummary() = extension == "ndjson" && name.startsWith(SUMMARY_PREFIX)

/** All blocks of a trip have one recording ID, but each block has its own observation IDs. */
internal fun File.summaryTripName() = nameWithoutExtension.substringBeforeLast('_')
