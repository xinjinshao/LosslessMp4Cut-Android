package com.betterappsforyou.LosslessMp4Cut

import android.net.Uri

data class CutRangeUi(
    val id: Long,
    val startSeconds: Int,
    val endSeconds: Int,
)

data class SelectedVideo(
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
)

data class PendingReplace(
    val filePath: String,
    val targetUri: Uri,
)

sealed interface ExportResult {
    data class Saved(val uri: Uri, val replacedOriginal: Boolean) : ExportResult
    data class NeedsWriteAccess(val pending: PendingReplace, val intentSender: android.content.IntentSender) : ExportResult
}
