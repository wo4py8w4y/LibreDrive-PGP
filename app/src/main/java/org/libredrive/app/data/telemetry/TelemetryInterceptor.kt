package org.libredrive.app.data.telemetry

import okhttp3.Interceptor
import okhttp3.Response
import org.libredrive.app.domain.model.ApiEndpointCategory
import org.libredrive.app.domain.util.DriveQuerySanitizer
import java.io.IOException

/**
 * OkHttp interceptor that records sanitized HTTP telemetry without ever reading
 * Authorization headers, request/response bodies, or query string parameters.
 */
class TelemetryInterceptor(
    private val telemetryRepository: TelemetryRepository,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val sanitizedPath = DriveQuerySanitizer.sanitizeUrlPathForTelemetry(url.toString())
        val category = classify(request.method, url.encodedPath, url.queryParameter("alt"), url.queryParameter("uploadType"))
        val requestBytes = request.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
        val startNs = System.nanoTime()

        return try {
            val response = chain.proceed(request)
            val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            val responseBytes = response.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
            val success = response.code in 200..399
            val errorSummary = if (success) null else "HTTP ${response.code}"

            telemetryRepository.recordApiCall(
                method = request.method,
                sanitizedPath = sanitizedPath,
                category = category,
                statusCode = response.code,
                latencyMs = latencyMs,
                requestBytes = requestBytes,
                responseBytes = responseBytes,
                isSuccess = success,
                errorSummary = errorSummary,
            )
            response
        } catch (e: IOException) {
            val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            telemetryRepository.recordApiCall(
                method = request.method,
                sanitizedPath = sanitizedPath,
                category = category,
                statusCode = 0,
                latencyMs = latencyMs,
                requestBytes = requestBytes,
                responseBytes = 0L,
                isSuccess = false,
                errorSummary = e.javaClass.simpleName,
            )
            throw e
        }
    }

    private fun classify(
        method: String,
        encodedPath: String,
        altParam: String?,
        uploadTypeParam: String?,
    ): ApiEndpointCategory = when {
        encodedPath.endsWith("/token") || encodedPath.endsWith("/revoke") -> ApiEndpointCategory.AUTH_TOKEN
        encodedPath.contains("/upload/drive/") || uploadTypeParam == "resumable" -> ApiEndpointCategory.DRIVE_UPLOAD
        encodedPath.contains("/about") -> ApiEndpointCategory.DRIVE_ABOUT
        encodedPath.endsWith("/export") || (method == "GET" && altParam == "media") -> ApiEndpointCategory.DRIVE_DOWNLOAD
        method == "GET" && encodedPath.contains("/files") -> ApiEndpointCategory.DRIVE_LIST
        encodedPath.contains("/files") && (method == "POST" || method == "PATCH" || method == "PUT" || method == "DELETE") -> {
            ApiEndpointCategory.DRIVE_MUTATE
        }
        else -> ApiEndpointCategory.OTHER
    }
}
