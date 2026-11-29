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

internal class RecordingUploadWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        RecordingSync.clearLegacyToken(applicationContext)
        val files = RecordingStore.archiveFiles(applicationContext)
        if (files.none { it.exists() && (it.extension == "csv" || it.extension == "ndjson") }) {
            RecordingSync.notifyPendingChanged()
            return Result.success()
        }
        val installationId = RecordingSync.installationId(applicationContext)
        val token = RecordingSync.enrollmentToken(applicationContext)
        val archiveStatus = try {
            PilotMapApi.objectArchiveStatus()
        } catch (_: IOException) {
            return Result.retry()
        }
        val useObjectStorage = when (archiveStatus) {
            HttpURLConnection.HTTP_NO_CONTENT -> true
            HttpURLConnection.HTTP_NOT_FOUND -> false
            else -> return Result.retry()
        }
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
            else -> failure(outcome)
        }
    }

    private fun failure(outcome: ArchiveOutcome) = Result.failure(workDataOf(SYNC_OUTCOME to outcome.name))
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
