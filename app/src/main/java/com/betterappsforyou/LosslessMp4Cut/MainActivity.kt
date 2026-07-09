package com.betterappsforyou.LosslessMp4Cut

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

@androidx.media3.common.util.UnstableApi
class MainActivity : ComponentActivity() {
    private lateinit var repository: VideoRepository
    private lateinit var player: ExoPlayer

    private var selectedVideo by mutableStateOf<SelectedVideo?>(null)
    private var replaceOriginal by mutableStateOf(false)
    private var working by mutableStateOf(false)
    private var statusText by mutableStateOf("")
    private var currentPositionMs by mutableLongStateOf(0L)
    private var isSeeking by mutableStateOf(false)
    private var pendingReplace by mutableStateOf<PendingReplace?>(null)
    private var nextCutRangeId = 1L

    private val cutRanges = mutableStateListOf<CutRangeUi>()

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        val flags = result.data?.flags ?: 0
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION),
            )
        }
        lifecycleScope.launch {
            val video = withContext(Dispatchers.IO) { repository.loadVideo(uri) }
            selectedVideo = video
            trimRangesToDuration(maxDurationSeconds(video.durationMs))
            player.setMediaItem(MediaItem.fromUri(video.uri))
            player.prepare()
            statusText = ""
        }
    }

    private val writeAccessLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            finishPendingReplace()
        } else {
            working = false
            statusText = getString(R.string.replace_write_authorization_denied)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = VideoRepository(applicationContext)
        player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(1000)
            .setSeekForwardIncrementMs(1000)
            .build()
        configureWindow()
        if (cutRanges.isEmpty()) cutRanges += CutRangeUi(nextCutRangeId++, 0, 0)
        bindPlayerCallbacks()
        setContent {
            LosslessMp4CutTheme {
                LosslessMp4CutApp(
                    player = player,
                    selectedVideo = selectedVideo,
                    cutRanges = cutRanges,
                    replaceOriginal = replaceOriginal,
                    working = working,
                    statusText = statusText,
                    currentPositionMs = currentPositionMs,
                    isSeeking = isSeeking,
                    onPickVideo = ::pickVideo,
                    onSeekStart = { isSeeking = true },
                    onSeek = { position -> currentPositionMs = position },
                    onSeekFinished = { position ->
                        isSeeking = false
                        player.seekTo(position)
                    },
                    onJump = { deltaMs -> seekBy(deltaMs) },
                    onAddRange = ::addCutRange,
                    onRemoveRange = ::removeCutRange,
                    onUpdateRange = ::updateCutRange,
                    onReplaceOriginalChange = { enabled ->
                        replaceOriginal = enabled
                        statusText = if (enabled) {
                            getString(R.string.replace_will_write_original)
                        } else {
                            getString(R.string.replace_will_save_copy)
                        }
                    },
                    onExport = ::exportVideo,
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        player.release()
    }

    private fun bindPlayerCallbacks() {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && player.duration > 0) {
                    selectedVideo = selectedVideo?.copy(durationMs = player.duration)
                    trimRangesToDuration(maxDurationSeconds(player.duration))
                }
            }
        })
    }

    private fun pickVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/mp4"
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
        pickVideoLauncher.launch(intent)
    }

    private fun exportVideo() {
        val video = selectedVideo
        if (video == null) {
            toast(getString(R.string.select_mp4_first))
            return
        }
        val removed = cutRanges
            .mapNotNull { range ->
                if (range.endSeconds > range.startSeconds) {
                    LosslessMp4Cutter.Range(range.startSeconds.toDouble(), range.endSeconds.toDouble())
                } else {
                    null
                }
            }
        if (removed.isEmpty()) {
            toast(getString(R.string.need_valid_cut_range))
            return
        }
        val kept = LosslessMp4Cutter.removedToKeptRanges(removed, video.durationMs / 1000.0)
        if (kept.isEmpty()) {
            toast(getString(R.string.cut_ranges_cover_all))
            return
        }

        working = true
        statusText = getString(R.string.cutting_losslessly)
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    repository.export(video, kept, replaceOriginal)
                }
            }.onSuccess { result ->
                when (result) {
                    is ExportResult.Saved -> {
                        working = false
                        statusText = getString(R.string.done_with_uri, result.uri)
                        toast(getString(R.string.cut_done))
                        if (result.replacedOriginal) {
                            player.setMediaItem(MediaItem.fromUri(video.uri))
                            player.prepare()
                        }
                    }
                    is ExportResult.NeedsWriteAccess -> {
                        pendingReplace = result.pending
                        working = false
                        statusText = getString(R.string.need_system_write_access)
                        writeAccessLauncher.launch(IntentSenderRequest.Builder(result.intentSender).build())
                    }
                }
            }.onFailure { error ->
                working = false
                statusText = getString(R.string.failed_with_message, error.message)
            }
        }
    }

    private fun finishPendingReplace() {
        val pending = pendingReplace
        val video = selectedVideo
        if (pending == null || video == null) {
            working = false
            statusText = getString(R.string.replace_failed_no_pending_file)
            return
        }
        working = true
        statusText = getString(R.string.writing_original_video)
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { repository.finishPendingReplace(pending) }
            }.onSuccess {
                pendingReplace = null
                working = false
                statusText = getString(R.string.done_with_uri, video.uri)
                toast(getString(R.string.replace_done))
                player.setMediaItem(MediaItem.fromUri(video.uri))
                player.prepare()
            }.onFailure { error ->
                working = false
                statusText = getString(R.string.replace_failed_with_message, error.message)
            }
        }
    }

    private fun addCutRange() {
        val end = maxDurationSeconds(selectedVideo?.durationMs ?: 0L)
        cutRanges += CutRangeUi(nextCutRangeId++, 0, end)
    }

    private fun removeCutRange(id: Long) {
        cutRanges.removeAll { it.id == id }
        if (cutRanges.isEmpty()) cutRanges += CutRangeUi(nextCutRangeId++, 0, maxDurationSeconds(selectedVideo?.durationMs ?: 0L))
    }

    private fun updateCutRange(id: Long, startSeconds: Int, endSeconds: Int) {
        val maxSeconds = maxDurationSeconds(selectedVideo?.durationMs ?: 0L)
        val index = cutRanges.indexOfFirst { it.id == id }
        if (index >= 0) {
            cutRanges[index] = cutRanges[index].copy(
                startSeconds = startSeconds.coerceIn(0, maxSeconds),
                endSeconds = endSeconds.coerceIn(0, maxSeconds),
            )
        }
    }

    private fun trimRangesToDuration(maxSeconds: Int) {
        cutRanges.indices.forEach { index ->
            val range = cutRanges[index]
            cutRanges[index] = range.copy(
                startSeconds = range.startSeconds.coerceAtMost(maxSeconds),
                endSeconds = range.endSeconds.coerceAtMost(maxSeconds),
            )
        }
    }

    private fun seekBy(deltaMs: Long) {
        val duration = selectedVideo?.durationMs ?: player.duration.takeIf { it > 0 } ?: 0L
        val target = (player.currentPosition + deltaMs).coerceIn(0L, max(0L, duration))
        player.seekTo(target)
        currentPositionMs = target
    }

    private fun maxDurationSeconds(durationMs: Long): Int =
        max(0.0, ceil(durationMs / 1000.0)).toInt()

    private fun configureWindow() {
        val window: Window = window
        val background = getColor(R.color.page_background)
        window.statusBarColor = background
        window.navigationBarColor = background
        var systemUiFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            systemUiFlags = systemUiFlags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = systemUiFlags
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun LosslessMp4CutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Mp4CutColors.Primary,
            onPrimary = ComposeColor.White,
            primaryContainer = Mp4CutColors.PrimaryContainer,
            onPrimaryContainer = Mp4CutColors.PrimaryPressed,
            background = Mp4CutColors.Background,
            onBackground = Mp4CutColors.Text,
            surface = Mp4CutColors.Surface,
            onSurface = Mp4CutColors.Text,
            surfaceVariant = Mp4CutColors.SurfaceVariant,
            onSurfaceVariant = Mp4CutColors.Muted,
            outline = Mp4CutColors.OutlineStrong,
            error = Mp4CutColors.Error,
        ),
        content = content,
    )
}

private object Mp4CutColors {
    val Primary = ComposeColor(0xFF6750A4)
    val PrimaryPressed = ComposeColor(0xFF4F378B)
    val PrimaryContainer = ComposeColor(0xFFEADDFF)
    val PrimaryContainerSoft = ComposeColor(0xFFF0E8FF)
    val Background = ComposeColor(0xFFF8F7FC)
    val Surface = ComposeColor(0xFFFFFFFF)
    val SurfaceVariant = ComposeColor(0xFFFBF9FF)
    val InputBackground = ComposeColor(0xFFFAF8FD)
    val OutlineStrong = ComposeColor(0xFFDAD4E2)
    val Text = ComposeColor(0xFF201D2B)
    val TextStrong = ComposeColor(0xFF1F1D30)
    val Muted = ComposeColor(0xFF605C70)
    val Muted2 = ComposeColor(0xFF7E7989)
    val Error = ComposeColor(0xFFB3261E)
}

private object Mp4CutComponentDefaults {
    @Composable
    fun primaryButtonColors() = ButtonDefaults.buttonColors(
        containerColor = Mp4CutColors.Primary,
        contentColor = ComposeColor.White,
        disabledContainerColor = Mp4CutColors.PrimaryContainer,
        disabledContentColor = Mp4CutColors.Muted,
    )

    @Composable
    fun secondaryButtonColors() = ButtonDefaults.outlinedButtonColors(
        contentColor = Mp4CutColors.Primary,
        containerColor = Mp4CutColors.PrimaryContainerSoft,
        disabledContentColor = Mp4CutColors.Muted2,
    )

    @Composable
    fun textButtonColors() = ButtonDefaults.textButtonColors(
        contentColor = Mp4CutColors.Primary,
    )

    @Composable
    fun textFieldColors() = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Mp4CutColors.Primary,
        unfocusedBorderColor = Mp4CutColors.OutlineStrong,
        focusedLabelColor = Mp4CutColors.Primary,
        unfocusedLabelColor = Mp4CutColors.Muted,
        cursorColor = Mp4CutColors.Primary,
        focusedContainerColor = Mp4CutColors.InputBackground,
        unfocusedContainerColor = Mp4CutColors.InputBackground,
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun LosslessMp4CutApp(
    player: ExoPlayer,
    selectedVideo: SelectedVideo?,
    cutRanges: List<CutRangeUi>,
    replaceOriginal: Boolean,
    working: Boolean,
    statusText: String,
    currentPositionMs: Long,
    isSeeking: Boolean,
    onPickVideo: () -> Unit,
    onSeekStart: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
    onJump: (Long) -> Unit,
    onAddRange: () -> Unit,
    onRemoveRange: (Long) -> Unit,
    onUpdateRange: (Long, Int, Int) -> Unit,
    onReplaceOriginalChange: (Boolean) -> Unit,
    onExport: () -> Unit,
) {
    LaunchedEffect(player, isSeeking) {
        while (true) {
            if (!isSeeking) onSeek(max(0L, player.currentPosition))
            delay(250)
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilePickerRow(
                fileName = selectedVideo?.displayName ?: stringResource(R.string.no_video_selected),
                onPickVideo = onPickVideo,
            )
            VideoPreview(player)
            PlaybackControls(
                positionMs = currentPositionMs,
                durationMs = selectedVideo?.durationMs ?: 0L,
                onSeekStart = onSeekStart,
                onSeek = onSeek,
                onSeekFinished = onSeekFinished,
                onJump = onJump,
            )
            CutRangesSection(
                ranges = cutRanges,
                maxDurationSeconds = maxDurationSeconds(selectedVideo?.durationMs ?: 0L),
                onAddRange = onAddRange,
                onRemoveRange = onRemoveRange,
                onUpdateRange = onUpdateRange,
            )
            ReplaceOriginalRow(
                checked = replaceOriginal,
                onCheckedChange = onReplaceOriginalChange,
            )
            Button(
                onClick = onExport,
                enabled = !working,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = Mp4CutComponentDefaults.primaryButtonColors(),
            ) {
                Text(stringResource(R.string.start_cut), fontWeight = FontWeight.Bold)
            }
            if (working) {
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            if (statusText.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = statusText,
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun FilePickerRow(fileName: String, onPickVideo: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = fileName,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.width(12.dp))
        OutlinedButton(
            onClick = onPickVideo,
            shape = RoundedCornerShape(16.dp),
            colors = Mp4CutComponentDefaults.secondaryButtonColors(),
        ) {
            Text(stringResource(R.string.pick_video), fontWeight = FontWeight.Bold)
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoPreview(player: ExoPlayer) {
    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                this.player = player
                setUseController(true)
                setShowPreviousButton(false)
                setShowNextButton(false)
                setBackgroundColor(Color.rgb(14, 16, 22))
            }
        },
        update = { it.player = player },
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(ComposeColor(0xFF0E1016)),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackControls(
    positionMs: Long,
    durationMs: Long,
    onSeekStart: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
    onJump: (Long) -> Unit,
) {
    val safeDuration = max(0L, durationMs)
    var sliderPosition by remember { mutableLongStateOf(positionMs.coerceIn(0L, safeDuration)) }
    LaunchedEffect(positionMs, safeDuration) {
        sliderPosition = positionMs.coerceIn(0L, safeDuration)
    }
    Slider(
        value = sliderPosition.toFloat(),
        onValueChange = {
            onSeekStart()
            sliderPosition = it.toLong()
            onSeek(sliderPosition)
        },
        onValueChangeFinished = { onSeekFinished(sliderPosition) },
        valueRange = 0f..max(1f, safeDuration.toFloat()),
        modifier = Modifier.fillMaxWidth(),
        enabled = safeDuration > 0,
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(formatTime(sliderPosition), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(formatTime(safeDuration), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        TextButton(
            onClick = { onJump(-5_000) },
            modifier = Modifier.weight(1f),
            colors = Mp4CutComponentDefaults.textButtonColors(),
        ) { Text("-5s") }
        TextButton(
            onClick = { onJump(-1_000) },
            modifier = Modifier.weight(1f),
            colors = Mp4CutComponentDefaults.textButtonColors(),
        ) { Text("-1s") }
        TextButton(
            onClick = { onJump(1_000) },
            modifier = Modifier.weight(1f),
            colors = Mp4CutComponentDefaults.textButtonColors(),
        ) { Text("+1s") }
        TextButton(
            onClick = { onJump(15_000) },
            modifier = Modifier.weight(1f),
            colors = Mp4CutComponentDefaults.textButtonColors(),
        ) { Text("+15s") }
    }
}

@Composable
private fun CutRangesSection(
    ranges: List<CutRangeUi>,
    maxDurationSeconds: Int,
    onAddRange: () -> Unit,
    onRemoveRange: (Long) -> Unit,
    onUpdateRange: (Long, Int, Int) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.cut_settings_title),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = Mp4CutColors.TextStrong,
        )
        Button(
            onClick = onAddRange,
            colors = Mp4CutComponentDefaults.secondaryButtonColors(),
            shape = RoundedCornerShape(16.dp),
        ) {
            Text(stringResource(R.string.add_cut_range_compact), fontWeight = FontWeight.Bold)
        }
    }
    Spacer(Modifier.height(8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ranges.forEach { range ->
            CutRangeCard(
                range = range,
                maxDurationSeconds = maxDurationSeconds,
                onRemove = { onRemoveRange(range.id) },
                onUpdate = { start, end -> onUpdateRange(range.id, start, end) },
            )
        }
    }
}

@Composable
private fun CutRangeCard(
    range: CutRangeUi,
    maxDurationSeconds: Int,
    onRemove: () -> Unit,
    onUpdate: (Int, Int) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Mp4CutColors.Surface),
        shape = RoundedCornerShape(22.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            OutlinedButton(
                onClick = onRemove,
                modifier = Modifier
                    .width(42.dp)
                    .height(42.dp),
                contentPadding = ButtonDefaults.ContentPadding,
                shape = RoundedCornerShape(14.dp),
                colors = Mp4CutComponentDefaults.secondaryButtonColors(),
            ) {
                Text("-", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                TimeInputRow(
                    label = stringResource(R.string.start),
                    totalSeconds = range.startSeconds,
                    maxDurationSeconds = maxDurationSeconds,
                    onChange = { onUpdate(it, range.endSeconds) },
                )
                TimeInputRow(
                    label = stringResource(R.string.end),
                    totalSeconds = range.endSeconds,
                    maxDurationSeconds = maxDurationSeconds,
                    onChange = { onUpdate(range.startSeconds, it) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeInputRow(
    label: String,
    totalSeconds: Int,
    maxDurationSeconds: Int,
    onChange: (Int) -> Unit,
) {
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            modifier = Modifier.width(42.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CompactNumberField(
            value = minutes,
            width = 58,
            onChange = { onChange(((it * 60) + seconds).coerceIn(0, maxDurationSeconds)) },
        )
        Text(
            text = stringResource(R.string.minute_unit),
            modifier = Modifier.padding(horizontal = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CompactNumberField(
            value = seconds,
            width = 58,
            twoDigits = true,
            onChange = { onChange((minutes * 60 + it.coerceIn(0, 59)).coerceIn(0, maxDurationSeconds)) },
        )
        Text(
            text = stringResource(R.string.second_unit),
            modifier = Modifier.padding(start = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactNumberField(
    value: Int,
    width: Int,
    twoDigits: Boolean = false,
    onChange: (Int) -> Unit,
) {
    OutlinedTextField(
        value = if (twoDigits) String.format(Locale.US, "%02d", value.coerceIn(0, 59)) else value.toString(),
        onValueChange = { text ->
            val parsed = text.filter(Char::isDigit).toIntOrNull() ?: 0
            onChange(if (twoDigits) parsed.coerceIn(0, 59) else parsed)
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier
            .width(width.dp)
            .height(48.dp),
        textStyle = MaterialTheme.typography.bodyMedium,
        colors = Mp4CutComponentDefaults.textFieldColors(),
    )
}

@Composable
private fun ReplaceOriginalRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.replace_original),
                fontWeight = FontWeight.Bold,
                color = Mp4CutColors.TextStrong,
            )
            Text(
                text = stringResource(R.string.replace_setting_hint),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ComposeColor.White,
                checkedTrackColor = Mp4CutColors.Primary,
                uncheckedThumbColor = Mp4CutColors.Muted2,
                uncheckedTrackColor = Mp4CutColors.PrimaryContainerSoft,
                uncheckedBorderColor = Mp4CutColors.OutlineStrong,
            ),
        )
    }
}

private fun maxDurationSeconds(durationMs: Long): Int =
    max(0.0, ceil(durationMs / 1000.0)).toInt()

private fun formatTime(millis: Long): String {
    val totalSeconds = max(0L, millis / 1000)
    val seconds = totalSeconds % 60
    val minutes = (totalSeconds / 60) % 60
    val hours = totalSeconds / 3600
    return if (hours > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
