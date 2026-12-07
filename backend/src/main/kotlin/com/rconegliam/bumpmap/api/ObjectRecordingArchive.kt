package com.rconegliam.bumpmap.api

import java.net.URI
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadObjectResponse
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import software.amazon.awssdk.services.s3.model.S3Exception

private const val RECORDINGS_PREFIX = "recordings-v2/"

internal class ObjectRecordingArchive(private val s3: S3Client, private val bucket: String) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val retention = Executors.newSingleThreadScheduledExecutor()
    private val recordingLocks = Array(64) { ReentrantLock() }

    fun save(part: RecordingPart, bytes: ByteArray): RecordingSaveResult = try {
        lockFor(part.id).withLock { storePart(part, bytes) }
    } catch (failure: SdkException) {
        logger.warn("Object archive upload failed ({})", failure.javaClass.simpleName)
        RecordingSaveResult.UNAVAILABLE
    }

    private fun storePart(part: RecordingPart, bytes: ByteArray): RecordingSaveResult {
        val prefix = "${recordingPrefix(part.id)}${part.kind}/"
        val key = prefix + part.number
        val shape = mapOf("name" to part.fileName, "parts" to part.partCount.toString())
        if (part.number > 0) {
            val previous = head(prefix + (part.number - 1)) ?: return RecordingSaveResult.MISSING_EARLIER_PARTS
            if (shape.any { (name, value) -> previous.metadata()[name] != value }) return RecordingSaveResult.CONFLICT
        }

        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val metadata = shape + ("sha256" to digest)
        try {
            s3.putObject({
                it.bucket(bucket).key(key).metadata(metadata).contentType("application/octet-stream").ifNoneMatch("*")
            }, RequestBody.fromBytes(bytes))
        } catch (failure: S3Exception) {
            if (failure.statusCode() != 412) throw failure
            val existing = head(key) ?: return RecordingSaveResult.UNAVAILABLE
            if (existing.contentLength() != bytes.size.toLong() ||
                metadata.any { (name, value) -> existing.metadata()[name] != value }
            ) return RecordingSaveResult.CONFLICT
        }
        if (part.number == part.partCount - 1 && part.partCount > 1) {
            val count = s3.listObjectsV2Paginator { it.bucket(bucket).prefix(prefix) }.contents().stream().count()
            if (count != part.partCount.toLong()) return RecordingSaveResult.MISSING_EARLIER_PARTS
        }
        return RecordingSaveResult.STORED
    }

    private fun head(key: String): HeadObjectResponse? = try {
        s3.headObject { it.bucket(bucket).key(key) }
    } catch (failure: S3Exception) {
        if (failure.statusCode() != 404) throw failure
        null
    }

    fun scheduleRetention() {
        retention.scheduleWithFixedDelay({
            try {
                deleteExpired(Instant.now().minus(Duration.ofDays(30)))
            } catch (failure: Exception) {
                logger.warn("Object archive retention failed ({})", failure.javaClass.simpleName)
            }
        }, 0, 1, TimeUnit.DAYS)
    }

    internal fun deleteExpired(before: Instant) {
        var current: UUID? = null
        var expired = false
        // Bucket listings sort by key, so a recording's parts stay together across pages.
        for (item in s3.listObjectsV2Paginator { it.bucket(bucket).prefix(RECORDINGS_PREFIX) }.contents()) {
            val id = parseId(item.key().removePrefix(RECORDINGS_PREFIX).substringBefore('/')) ?: continue
            if (id != current) {
                if (expired) current?.let { deleteIfExpired(it, before) }
                current = id
                expired = true
            }
            expired = expired && item.lastModified().isBefore(before)
        }
        if (expired) current?.let { deleteIfExpired(it, before) }
    }

    private fun deleteIfExpired(id: UUID, before: Instant) = lockFor(id).withLock {
        // An upload may have resumed since the retention scan listed this recording.
        val parts = s3.listObjectsV2Paginator { it.bucket(bucket).prefix(recordingPrefix(id)) }.contents().toList()
        if (parts.any { !it.lastModified().isBefore(before) }) return@withLock
        for (batch in parts.chunked(1000)) {
            val response = s3.deleteObjects { request ->
                request.bucket(bucket).delete { deletion ->
                    deletion.quiet(true).objects(batch.map { item ->
                        ObjectIdentifier.builder().key(item.key()).build()
                    })
                }
            }
            check(response.errors().isEmpty()) { "Some expired parts could not be removed" }
        }
    }

    private fun recordingPrefix(id: UUID) = "$RECORDINGS_PREFIX$id/"

    private fun lockFor(id: UUID) = recordingLocks[(id.hashCode() and Int.MAX_VALUE) % recordingLocks.size]

    override fun close() {
        retention.shutdownNow()
        s3.close()
    }

    companion object {
        fun fromEnvironment(env: Map<String, String>): ObjectRecordingArchive? {
            val endpoint = env["BUMPMAP_BUCKET_ENDPOINT"]?.let(URI::create) ?: return null
            val bucket = env.getValue("BUMPMAP_BUCKET_NAME")
            val credentials = AwsBasicCredentials.create(
                env.getValue("BUMPMAP_BUCKET_ACCESS_KEY"), env.getValue("BUMPMAP_BUCKET_SECRET_KEY"),
            )
            val client = S3Client.builder()
                .endpointOverride(endpoint)
                .region(Region.of(env["BUMPMAP_BUCKET_REGION"] ?: "auto"))
                .credentialsProvider(StaticCredentialsProvider.create(credentials))
                .forcePathStyle(env["BUMPMAP_BUCKET_PATH_STYLE"].toBoolean())
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .overrideConfiguration {
                    it.apiCallTimeout(Duration.ofSeconds(25)).apiCallAttemptTimeout(Duration.ofSeconds(8))
                }
                .build()
            return ObjectRecordingArchive(client, bucket)
        }
    }
}
