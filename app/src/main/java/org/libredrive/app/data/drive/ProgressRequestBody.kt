package org.libredrive.app.data.drive

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink

/**
 * Streams a byte slice in 16 KiB sub-chunks to OkHttp's BufferedSink so transfer
 * speed telemetry and progress bars update smoothly during large uploads.
 */
class ProgressRequestBody(
    private val data: ByteArray,
    private val offset: Int = 0,
    private val length: Int = data.size - offset,
    private val contentTypeValue: MediaType?,
    private val onBytesWritten: (deltaBytes: Long) -> Unit,
) : RequestBody() {

    override fun contentType(): MediaType? = contentTypeValue

    override fun contentLength(): Long = length.toLong()

    override fun writeTo(sink: BufferedSink) {
        var cursor = offset
        val end = offset + length
        while (cursor < end) {
            val count = (end - cursor).coerceAtMost(SUB_CHUNK_BYTES)
            sink.write(data, cursor, count)
            sink.flush()
            cursor += count
            onBytesWritten(count.toLong())
        }
    }

    private companion object {
        const val SUB_CHUNK_BYTES = 16 * 1024
    }
}
