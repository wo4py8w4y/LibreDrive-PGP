package org.libredrive.app.domain.model

enum class TransferDirection(val label: String) {
    LOCAL_TO_DRIVE("Upload"),
    DRIVE_TO_LOCAL("Download"),
}

enum class TransferOperation(val label: String) {
    COPY("Copy"),
    MOVE("Move"),
}

enum class TransferStatus(val label: String) {
    QUEUED("Queued"),
    RUNNING("Transferring"),
    VERIFYING("Verifying"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
    ;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isActive: Boolean get() = this == QUEUED || this == RUNNING || this == VERIFYING
}

data class TransferTask(
    val id: String,
    val fileName: String,
    val direction: TransferDirection,
    val operation: TransferOperation,
    val totalBytes: Long,
    val bytesTransferred: Long,
    val currentBytesPerSec: Long,
    val status: TransferStatus,
    val errorMessage: String? = null,
    val startedAtMs: Long,
    val completedAtMs: Long? = null,
    val isPgpProtected: Boolean = false,
) {
    val progressFraction: Float
        get() = when {
            status == TransferStatus.COMPLETED -> 1f
            totalBytes <= 0L -> 0f
            else -> (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }
}
