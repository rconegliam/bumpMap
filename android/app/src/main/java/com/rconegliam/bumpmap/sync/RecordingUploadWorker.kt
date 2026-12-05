package com.rconegliam.bumpmap.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rconegliam.bumpmap.recorder.RecordingStore
import org.maplibre.geojson.Feature
import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID

internal const val SYNC_OUTCOME = "recording-sync-outcome"
internal const val SYNC_SUMMARIES = "recording-sync-summaries"

internal class RecordingUploadWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        RecordingSync.clearLegacyToken(applicationContext)
        val summaries = inputData.getBoolean(SYNC_SUMMARIES, false)
        val files = RecordingStore.uploadFiles(applicationContext, summaries)
        if (files.isEmpty()) {
            RecordingSync.notifyPendingChanged()
            return Result.success()
        }
        val installationId = RecordingSync.installationId(applicationContext)
        val token = RecordingSync.enrollmentToken(applicationContext)
        val useObjectStorage = !summaries && (objectArchiveAvailable() ?: return Result.retry())
        val archiver = RecordingArchiver(
            api = HttpArchiveApi(token),
            checkpoints = PreferenceCheckpoints(RecordingSync.checkpoints(applicationContext)),
            installationId = installationId,
            isCancelled = { isStopped },
            onPublished = RecordingSync::notifyPublished,
            useObjectStorage = useObjectStorage,
        )
        val outcome = archiver.run(files)
        RecordingSync.notifyPendingChanged()
        return when (outcome) {
            ArchiveOutcome.SUCCESS -> Result.success()
            ArchiveOutcome.RETRY -> Result.retry()
            else -> {
                val details = workDataOf(SYNC_OUTCOME to outcome.name)
                // Keep the next summary request runnable even if this batch was rejected.
                if (summaries) Result.success(details) else Result.failure(details)
            }
        }
    }

    private fun objectArchiveAvailable(): Boolean? = try {
        when (PilotMapApi.objectArchiveStatus()) {
            HttpURLConnection.HTTP_NO_CONTENT -> true
            HttpURLConnection.HTTP_NOT_FOUND -> false
            else -> null
        }
    } catch (_: IOException) {
        null
    }
}

private class HttpArchiveApi(private val token: String) : ArchiveApi {
    override fun registerInstallation(installationId: String): Int =
        PilotMapApi.registerInstallation(installationId, token)

    override fun putPart(
        id: UUID, kind: String, number: Int, parts: Int, name: String, bytes: ByteArray, useObjectStorage: Boolean,
    ): Int {
        val storage = if (useObjectStorage) "&storage=object" else ""
        return PilotMapApi.putPart("/v1/recordings/$id/$kind/$number?parts=$parts&name=$name$storage", bytes, token)
    }

    override fun publish(features: List<Feature>, recordingName: String?): Int =
        PilotMapApi.publish(features, token, recordingName = recordingName)
}

private class PreferenceCheckpoints(private val preferences: SharedPreferences) : ArchiveCheckpoints {
    override fun getInt(key: String) = preferences.getInt(key, 0)
    override fun putInt(key: String, value: Int) = preferences.edit().putInt(key, value).commit()
    override fun putBoolean(key: String, value: Boolean) = preferences.edit().putBoolean(key, value).commit()
    override fun remove(keys: List<String>) = preferences.edit().apply { keys.forEach(::remove) }.commit()
}
