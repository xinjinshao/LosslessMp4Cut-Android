package com.betterappsforyou.LosslessMp4Cut

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

internal class VideoRepository(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    fun loadVideo(uri: Uri): SelectedVideo =
        SelectedVideo(
            uri = uri,
            displayName = queryDisplayName(uri),
            durationMs = readDurationMs(uri),
        )

    internal fun export(
        selectedVideo: SelectedVideo,
        keepRanges: List<LosslessMp4Cutter.Range>,
        replaceOriginal: Boolean,
    ): ExportResult {
        val inputFile = File(context.cacheDir, "input-${System.currentTimeMillis()}.mp4")
        val outputFile = File(context.cacheDir, "output-${System.currentTimeMillis()}.mp4")
        return try {
            copyUriToFile(selectedVideo.uri, inputFile)
            LosslessMp4Cutter.cut(context, inputFile, outputFile, keepRanges)
            if (replaceOriginal) {
                replaceOrRequestAccess(outputFile, selectedVideo.uri)
            } else {
                ExportResult.Saved(saveCopyToMediaStore(outputFile, selectedVideo.displayName), replacedOriginal = false)
            }
        } finally {
            inputFile.delete()
            outputFile.delete()
        }
    }

    fun finishPendingReplace(pendingReplace: PendingReplace) {
        val pendingFile = File(pendingReplace.filePath)
        copyFileToUri(pendingFile, pendingReplace.targetUri)
        pendingFile.delete()
    }

    private fun replaceOrRequestAccess(outputFile: File, selectedUri: Uri): ExportResult {
        return try {
            copyFileToUri(outputFile, selectedUri)
            ExportResult.Saved(selectedUri, replacedOriginal = true)
        } catch (exception: RuntimeException) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw exception
            createPendingReplace(outputFile, selectedUri)
        } catch (exception: SecurityException) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw exception
            createPendingReplace(outputFile, selectedUri)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun createPendingReplace(outputFile: File, selectedUri: Uri): ExportResult.NeedsWriteAccess {
        val pendingFile = File(context.cacheDir, "pending-replace.mp4")
        FileInputStream(outputFile).use { input ->
            FileOutputStream(pendingFile).use { output -> copy(input, output) }
        }
        val targetUri = resolveMediaStoreUri(selectedUri)
        val pendingIntent: PendingIntent = MediaStore.createWriteRequest(resolver, listOf(targetUri))
        return ExportResult.NeedsWriteAccess(
            PendingReplace(pendingFile.absolutePath, targetUri),
            pendingIntent.intentSender,
        )
    }

    private fun copyUriToFile(uri: Uri, file: File) {
        resolver.openInputStream(uri).use { input ->
            if (input == null) throw IllegalStateException(context.getString(R.string.cannot_read_selected_video))
            FileOutputStream(file).use { output -> copy(input, output) }
        }
    }

    private fun copyFileToUri(file: File, uri: Uri) {
        FileInputStream(file).use { input ->
            resolver.openOutputStream(uri, "rwt").use { output ->
                if (output == null) throw IllegalStateException(context.getString(R.string.cannot_write_original_video))
                copy(input, output)
            }
        }
    }

    private fun saveCopyToMediaStore(file: File, selectedFileName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, buildCopyFileName(selectedFileName))
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LosslessMp4Cut")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException(context.getString(R.string.cannot_create_output_video))
        copyFileToUri(file, itemUri)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)
        }
        return itemUri
    }

    private fun queryDisplayName(uri: Uri): String {
        resolver.query(uri, null, null, null, null).use { cursor: Cursor? ->
            if (cursor != null && cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) return cursor.getString(nameIndex)
            }
        }
        return uri.lastPathSegment ?: "video.mp4"
    }

    private fun readDurationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun resolveMediaStoreUri(uri: Uri): Uri {
        if (DocumentsContract.isDocumentUri(context, uri) && uri.authority == "com.android.providers.media.documents") {
            val parts = DocumentsContract.getDocumentId(uri).split(":")
            if (parts.size == 2 && parts[0] == "video") {
                parts[1].toLongOrNull()?.let { id ->
                    return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                }
            }
        }
        return uri
    }

    private fun buildCopyFileName(selectedFileName: String): String {
        val dot = selectedFileName.lowercase(Locale.US).lastIndexOf(".mp4")
        return if (dot >= 0) {
            selectedFileName.substring(0, dot) + "_cut.mp4"
        } else {
            selectedFileName + "_cut.mp4"
        }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
        }
    }
}
