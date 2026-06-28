package com.xinjinshao.losslessmp4cut;

import android.app.Activity;
import android.app.PendingIntent;
import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentSender;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@androidx.media3.common.util.UnstableApi
public class MainActivity extends Activity {
    private static final int REQUEST_PICK_VIDEO = 1001;
    private static final int REQUEST_WRITE_VIDEO = 1002;
    private static final String TAG = "LosslessMp4Cut";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<CutRow> cutRows = new ArrayList<>();

    private ExoPlayer player;
    private PlayerView playerView;
    private SeekBar seekBar;
    private TextView currentTimeText;
    private TextView durationText;
    private TextView fileNameText;
    private TextView statusText;
    private LinearLayout cutList;
    private Switch replaceSwitch;
    private ProgressBar busyBar;
    private Button exportButton;

    private Uri selectedVideoUri;
    private String selectedFileName = "output.mp4";
    private long durationMs;
    private boolean draggingSeekBar;
    private File pendingReplaceFile;
    private Uri pendingReplaceUri;

    private final Runnable progressTicker = new Runnable() {
        @Override
        public void run() {
            updatePlaybackProgress();
            mainHandler.postDelayed(this, 250);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        player = new ExoPlayer.Builder(this)
                .setSeekBackIncrementMs(1000)
                .setSeekForwardIncrementMs(1000)
                .build();
        setContentView(buildContentView());
        playerView.setPlayer(player);
        addCutRow(0, 0);
        bindPlayerCallbacks();
    }

    @Override
    protected void onStart() {
        super.onStart();
        mainHandler.post(progressTicker);
    }

    @Override
    protected void onStop() {
        super.onStop();
        mainHandler.removeCallbacks(progressTicker);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
        player.release();
    }

    @Override
    @SuppressLint("WrongConstant")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_VIDEO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            selectedVideoUri = data.getData();
            getContentResolver().takePersistableUriPermission(
                    selectedVideoUri,
                    data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
            loadSelectedVideo();
        } else if (requestCode == REQUEST_WRITE_VIDEO) {
            if (resultCode == RESULT_OK) {
                finishPendingReplace();
            } else {
                setWorking(false, getString(R.string.replace_write_authorization_denied));
            }
        }
    }

    private View buildContentView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(color(R.color.page_background));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), 0, dp(16), dp(32));
        scrollView.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView appTitle = new TextView(this);
        appTitle.setText(R.string.app_name);
        appTitle.setTextColor(color(R.color.text_primary));
        appTitle.setTextSize(22);
        appTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        appTitle.setGravity(Gravity.CENTER_VERTICAL);
        appTitle.setPadding(0, dp(16), 0, dp(14));
        root.addView(appTitle, matchWrap());

        LinearLayout fileRow = new LinearLayout(this);
        fileRow.setGravity(Gravity.CENTER_VERTICAL);
        fileRow.setPadding(0, dp(4), 0, dp(12));

        fileNameText = new TextView(this);
        fileNameText.setText(R.string.no_video_selected);
        fileNameText.setTextColor(color(R.color.text_secondary));
        fileNameText.setTextSize(14);
        fileNameText.setSingleLine(true);
        fileNameText.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        fileRow.addView(fileNameText, weightWrap(1));

        Button pickButton = new Button(this);
        pickButton.setText(R.string.pick_video);
        pickButton.setAllCaps(false);
        pickButton.setTextColor(color(R.color.primary));
        pickButton.setTextSize(14);
        pickButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        pickButton.setMinHeight(0);
        pickButton.setMinWidth(0);
        pickButton.setPadding(dp(16), 0, dp(16), 0);
        pickButton.setBackgroundResource(R.drawable.button_outline_background);
        pickButton.setOnClickListener(view -> pickVideo());
        LinearLayout.LayoutParams pickParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        pickParams.setMargins(dp(12), 0, 0, 0);
        fileRow.addView(pickButton, pickParams);
        root.addView(fileRow, matchWrap());

        playerView = new PlayerView(this);
        playerView.setUseController(true);
        playerView.setShowPreviousButton(false);
        playerView.setShowNextButton(false);
        playerView.setBackgroundResource(R.drawable.video_background);
        playerView.setClipToOutline(true);
        LinearLayout.LayoutParams playerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220));
        root.addView(playerView, playerParams);

        seekBar = new SeekBar(this);
        seekBar.setProgressTintList(android.content.res.ColorStateList.valueOf(color(R.color.primary)));
        seekBar.setThumbTintList(android.content.res.ColorStateList.valueOf(color(R.color.primary)));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    currentTimeText.setText(formatTime(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                draggingSeekBar = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                draggingSeekBar = false;
                player.seekTo(seekBar.getProgress());
            }
        });
        LinearLayout.LayoutParams seekParams = matchWrap();
        seekParams.setMargins(0, dp(8), 0, 0);
        root.addView(seekBar, seekParams);

        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        currentTimeText = timeLabel("00:00", Gravity.START);
        durationText = timeLabel("00:00", Gravity.END);
        timeRow.addView(currentTimeText, weightWrap(1));
        timeRow.addView(durationText, weightWrap(1));
        root.addView(timeRow, matchWrap());

        LinearLayout sectionHeader = new LinearLayout(this);
        sectionHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView cutTitle = title(getString(R.string.cut_settings_title));
        sectionHeader.addView(cutTitle, weightWrap(1));

        Button addButton = new Button(this);
        addButton.setText(R.string.add_cut_range_compact);
        addButton.setAllCaps(false);
        addButton.setTextColor(color(R.color.primary));
        addButton.setTextSize(14);
        addButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        addButton.setMinHeight(0);
        addButton.setMinWidth(0);
        addButton.setPadding(dp(12), 0, dp(12), 0);
        addButton.setBackgroundResource(R.drawable.button_tonal_background);
        addButton.setOnClickListener(view -> addCutRow(0, (int) Math.max(0, durationMs / 1000)));
        sectionHeader.addView(addButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        root.addView(sectionHeader, matchWrap());

        cutList = new LinearLayout(this);
        cutList.setOrientation(LinearLayout.VERTICAL);
        root.addView(cutList, matchWrap());

        LinearLayout replaceRow = new LinearLayout(this);
        replaceRow.setGravity(Gravity.CENTER_VERTICAL);
        replaceRow.setPadding(0, dp(18), 0, dp(12));
        LinearLayout replaceCopy = new LinearLayout(this);
        replaceCopy.setOrientation(LinearLayout.VERTICAL);
        TextView replaceLabel = label(getString(R.string.replace_original));
        replaceLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        TextView replaceHint = helperText(getString(R.string.replace_setting_hint));
        replaceCopy.addView(replaceLabel, matchWrap());
        replaceCopy.addView(replaceHint, matchWrap());
        replaceSwitch = new Switch(this);
        replaceSwitch.setShowText(false);
        replaceSwitch.setOnCheckedChangeListener(this::onReplaceChanged);
        replaceRow.addView(replaceCopy, weightWrap(1));
        replaceRow.addView(replaceSwitch, wrapWrap());
        root.addView(replaceRow, matchWrap());

        exportButton = new Button(this);
        exportButton.setText(R.string.start_cut);
        exportButton.setAllCaps(false);
        exportButton.setTextColor(Color.WHITE);
        exportButton.setTextSize(16);
        exportButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        exportButton.setBackgroundResource(R.drawable.button_primary_background);
        exportButton.setOnClickListener(view -> exportVideo());
        LinearLayout.LayoutParams exportParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        exportParams.setMargins(0, dp(6), 0, 0);
        root.addView(exportButton, exportParams);

        busyBar = new ProgressBar(this);
        busyBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams busyParams = centeredWrap();
        busyParams.setMargins(0, dp(12), 0, 0);
        root.addView(busyBar, busyParams);

        statusText = helperText("");
        statusText.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(statusText, matchWrap());

        return scrollView;
    }

    private void pickVideo() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/mp4");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_PICK_VIDEO);
    }

    private void loadSelectedVideo() {
        selectedFileName = queryDisplayName(selectedVideoUri);
        fileNameText.setText(selectedFileName);
        durationMs = readDurationMs(selectedVideoUri);
        seekBar.setMax((int) Math.min(Integer.MAX_VALUE, durationMs));
        durationText.setText(formatTime(durationMs));
        for (CutRow row : cutRows) {
            row.updateMaxSeconds(maxDurationSeconds());
        }
        player.setMediaItem(MediaItem.fromUri(selectedVideoUri));
        player.prepare();
        statusText.setText("");
    }

    private void bindPlayerCallbacks() {
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY) {
                    long playerDuration = player.getDuration();
                    if (playerDuration > 0 && playerDuration != durationMs) {
                        durationMs = playerDuration;
                        seekBar.setMax((int) Math.min(Integer.MAX_VALUE, durationMs));
                        durationText.setText(formatTime(durationMs));
                    }
                }
            }
        });
    }

    private void updatePlaybackProgress() {
        if (player == null || draggingSeekBar) {
            return;
        }
        long position = Math.max(0, player.getCurrentPosition());
        seekBar.setProgress((int) Math.min(Integer.MAX_VALUE, position));
        currentTimeText.setText(formatTime(position));
    }

    private void addCutRow(int startSeconds, int endSeconds) {
        CutRow row = new CutRow(startSeconds, endSeconds);
        cutRows.add(row);
        cutList.addView(row.container);
    }

    private void removeCutRow(CutRow row) {
        cutRows.remove(row);
        cutList.removeView(row.container);
        if (cutRows.isEmpty()) {
            addCutRow(0, maxDurationSeconds());
        }
    }

    private void onReplaceChanged(CompoundButton buttonView, boolean isChecked) {
        statusText.setText(isChecked
                ? getString(R.string.replace_will_write_original)
                : getString(R.string.replace_will_save_copy));
    }

    private void exportVideo() {
        if (selectedVideoUri == null) {
            toast(getString(R.string.select_mp4_first));
            return;
        }
        List<LosslessMp4Cutter.Range> removed = new ArrayList<>();
        for (CutRow row : cutRows) {
            int start = row.getStartSeconds();
            int end = row.getEndSeconds();
            if (end > start) {
                removed.add(new LosslessMp4Cutter.Range(start, end));
            }
        }
        if (removed.isEmpty()) {
            toast(getString(R.string.need_valid_cut_range));
            return;
        }
        List<LosslessMp4Cutter.Range> kept = LosslessMp4Cutter.removedToKeptRanges(removed, durationMs / 1000.0);
        if (kept.isEmpty()) {
            toast(getString(R.string.cut_ranges_cover_all));
            return;
        }

        setWorking(true, getString(R.string.cutting_losslessly));
        executor.execute(() -> {
            File inputFile = new File(getCacheDir(), "input-" + System.currentTimeMillis() + ".mp4");
            File outputFile = new File(getCacheDir(), "output-" + System.currentTimeMillis() + ".mp4");
            try {
                copyUriToFile(selectedVideoUri, inputFile);
                LosslessMp4Cutter.cut(this, inputFile, outputFile, kept);
                Uri savedUri;
                if (replaceSwitch.isChecked()) {
                    if (!tryCopyFileToUri(outputFile, selectedVideoUri)) {
                        preparePendingReplace(outputFile);
                        return;
                    } else {
                        savedUri = selectedVideoUri;
                    }
                } else {
                    savedUri = saveCopyToMediaStore(outputFile);
                }
                Uri finalSavedUri = savedUri;
                mainHandler.post(() -> {
                    setWorking(false, getString(R.string.done_with_uri, finalSavedUri));
                    toast(getString(R.string.cut_done));
                    if (replaceSwitch.isChecked()) {
                        player.setMediaItem(MediaItem.fromUri(selectedVideoUri));
                        player.prepare();
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Export failed", e);
                mainHandler.post(() -> setWorking(false, getString(R.string.failed_with_message, e.getMessage())));
            } finally {
                inputFile.delete();
                outputFile.delete();
            }
        });
    }

    private boolean tryCopyFileToUri(File file, Uri uri) throws Exception {
        try {
            copyFileToUri(file, uri);
            return true;
        } catch (IllegalArgumentException | SecurityException e) {
            if (replaceSwitch.isChecked() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return false;
            }
            throw e;
        }
    }

    private void preparePendingReplace(File outputFile) throws Exception {
        File pendingFile = new File(getCacheDir(), "pending-replace.mp4");
        try (InputStream input = new FileInputStream(outputFile);
             OutputStream output = new FileOutputStream(pendingFile)) {
            copy(input, output);
        }
        pendingReplaceFile = pendingFile;
        mainHandler.post(this::requestWriteAccessForReplace);
    }

    private void requestWriteAccessForReplace() {
        if (selectedVideoUri == null || pendingReplaceFile == null) {
            setWorking(false, getString(R.string.replace_failed_no_pending_file));
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            finishPendingReplace();
            return;
        }
        try {
            pendingReplaceUri = resolveMediaStoreUri(selectedVideoUri);
            PendingIntent pendingIntent = MediaStore.createWriteRequest(
                    getContentResolver(),
                    java.util.Collections.singletonList(pendingReplaceUri));
            setWorking(false, getString(R.string.need_system_write_access));
            startIntentSenderForResult(
                    pendingIntent.getIntentSender(),
                    REQUEST_WRITE_VIDEO,
                    null,
                    0,
                    0,
                    0);
        } catch (IntentSender.SendIntentException | RuntimeException e) {
            Log.e(TAG, "Write request failed", e);
            setWorking(false, getString(R.string.replace_failed_with_message, e.getMessage()));
        }
    }

    private void finishPendingReplace() {
        if (selectedVideoUri == null || pendingReplaceFile == null) {
            setWorking(false, getString(R.string.replace_failed_no_pending_file));
            return;
        }
        setWorking(true, getString(R.string.writing_original_video));
        executor.execute(() -> {
            try {
                Uri targetUri = pendingReplaceUri == null ? selectedVideoUri : pendingReplaceUri;
                copyFileToUri(pendingReplaceFile, targetUri);
                pendingReplaceFile.delete();
                pendingReplaceFile = null;
                pendingReplaceUri = null;
                mainHandler.post(() -> {
                    setWorking(false, getString(R.string.done_with_uri, selectedVideoUri));
                    toast(getString(R.string.replace_done));
                    player.setMediaItem(MediaItem.fromUri(selectedVideoUri));
                    player.prepare();
                });
            } catch (Exception e) {
                Log.e(TAG, "Pending replace failed", e);
                mainHandler.post(() -> setWorking(false, getString(R.string.replace_failed_with_message, e.getMessage())));
            }
        });
    }

    private void copyUriToFile(Uri uri, File file) throws Exception {
        try (InputStream input = getContentResolver().openInputStream(uri);
             OutputStream output = new FileOutputStream(file)) {
            if (input == null) {
                throw new IllegalStateException(getString(R.string.cannot_read_selected_video));
            }
            copy(input, output);
        }
    }

    private void copyFileToUri(File file, Uri uri) throws Exception {
        try (InputStream input = new FileInputStream(file);
             OutputStream output = getContentResolver().openOutputStream(uri, "rwt")) {
            if (output == null) {
                throw new IllegalStateException(getString(R.string.cannot_write_original_video));
            }
            copy(input, output);
        }
    }

    private Uri saveCopyToMediaStore(File file) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, buildCopyFileName());
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LosslessMp4Cut");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
        }
        ContentResolver resolver = getContentResolver();
        Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        Uri itemUri = resolver.insert(collection, values);
        if (itemUri == null) {
            throw new IllegalStateException(getString(R.string.cannot_create_output_video));
        }
        copyFileToUri(file, itemUri);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear();
            values.put(MediaStore.Video.Media.IS_PENDING, 0);
            resolver.update(itemUri, values, null, null);
        }
        return itemUri;
    }

    private void copy(InputStream input, OutputStream output) throws Exception {
        byte[] buffer = new byte[1024 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIndex >= 0) {
                    return cursor.getString(nameIndex);
                }
            }
        }
        String lastSegment = uri.getLastPathSegment();
        return lastSegment == null ? "video.mp4" : lastSegment;
    }

    private long readDurationMs(Uri uri) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(this, uri);
            String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return duration == null ? 0 : Long.parseLong(duration);
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    private Uri resolveMediaStoreUri(Uri uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && DocumentsContract.isDocumentUri(this, uri)
                && "com.android.providers.media.documents".equals(uri.getAuthority())) {
            String documentId = DocumentsContract.getDocumentId(uri);
            String[] parts = documentId.split(":");
            if (parts.length == 2 && "video".equals(parts[0])) {
                try {
                    return ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            Long.parseLong(parts[1]));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return uri;
    }

    private String buildCopyFileName() {
        String base = selectedFileName;
        int dot = base.toLowerCase(Locale.US).lastIndexOf(".mp4");
        if (dot >= 0) {
            return base.substring(0, dot) + "_cut.mp4";
        }
        return base + "_cut.mp4";
    }

    private int maxDurationSeconds() {
        return (int) Math.max(0, Math.ceil(durationMs / 1000.0));
    }

    private void setWorking(boolean working, String status) {
        busyBar.setVisibility(working ? View.VISIBLE : View.GONE);
        exportButton.setEnabled(!working);
        statusText.setText(status);
    }

    private TextView label(String text) {
        TextView textView = new TextView(this);
        textView.setText(text);
        textView.setTextColor(color(R.color.text_primary));
        textView.setTextSize(15);
        return textView;
    }

    private TextView helperText(String text) {
        TextView textView = new TextView(this);
        textView.setText(text);
        textView.setTextColor(color(R.color.text_secondary));
        textView.setTextSize(13);
        textView.setPadding(0, dp(4), 0, dp(4));
        return textView;
    }

    private TextView timeLabel(String text, int gravity) {
        TextView textView = helperText(text);
        textView.setGravity(gravity);
        textView.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        return textView;
    }

    private TextView title(String text) {
        TextView textView = label(text);
        textView.setTextSize(18);
        textView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        textView.setGravity(Gravity.START);
        textView.setPadding(0, dp(24), 0, dp(12));
        return textView;
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(color(R.color.page_background));
        window.setNavigationBarColor(color(R.color.page_background));
        int systemUiFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            systemUiFlags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        window.getDecorView().setSystemUiVisibility(systemUiFlags);
    }

    private int color(int resourceId) {
        return getResources().getColor(resourceId, getTheme());
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams weightWrap(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    private LinearLayout.LayoutParams centeredWrap() {
        LinearLayout.LayoutParams params = wrapWrap();
        params.gravity = Gravity.CENTER_HORIZONTAL;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String formatTime(long millis) {
        long totalSeconds = Math.max(0, millis / 1000);
        long seconds = totalSeconds % 60;
        long minutes = (totalSeconds / 60) % 60;
        long hours = totalSeconds / 3600;
        if (hours > 0) {
            return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private final class CutRow {
        final LinearLayout container;
        final EditText startMinuteInput;
        final EditText startSecondInput;
        final EditText endMinuteInput;
        final EditText endSecondInput;

        CutRow(int startSeconds, int endSeconds) {
            container = new LinearLayout(MainActivity.this);
            container.setGravity(Gravity.CENTER_VERTICAL);
            container.setPadding(dp(12), dp(10), dp(12), dp(10));
            container.setBackgroundResource(R.drawable.cut_row_background);

            LinearLayout.LayoutParams containerParams = matchWrap();
            containerParams.setMargins(0, dp(6), 0, dp(6));
            container.setLayoutParams(containerParams);

            Button removeButton = new Button(MainActivity.this);
            removeButton.setText("-");
            removeButton.setTextSize(20);
            removeButton.setTextColor(color(R.color.text_secondary));
            removeButton.setMinHeight(0);
            removeButton.setMinWidth(0);
            removeButton.setPadding(0, 0, 0, 0);
            removeButton.setBackgroundResource(R.drawable.icon_button_background);
            removeButton.setContentDescription(getString(R.string.remove_cut_range));
            removeButton.setOnClickListener(view -> removeCutRow(this));
            LinearLayout.LayoutParams removeParams = new LinearLayout.LayoutParams(dp(38), dp(38));
            removeParams.setMargins(0, 0, dp(10), 0);
            container.addView(removeButton, removeParams);

            startMinuteInput = buildNumberInput(startSeconds / 60, false);
            startSecondInput = buildNumberInput(startSeconds % 60, true);
            endMinuteInput = buildNumberInput(endSeconds / 60, false);
            endSecondInput = buildNumberInput(endSeconds % 60, true);

            LinearLayout rows = new LinearLayout(MainActivity.this);
            rows.setOrientation(LinearLayout.VERTICAL);
            rows.addView(buildTimeRow(getString(R.string.start), startMinuteInput, startSecondInput), matchWrap());
            rows.addView(buildTimeRow(getString(R.string.end), endMinuteInput, endSecondInput), matchWrap());
            container.addView(rows, weightWrap(1));
        }

        void updateMaxSeconds(int maxSeconds) {
            setStartSeconds(Math.min(getStartSeconds(), maxSeconds));
            setEndSeconds(Math.min(getEndSeconds(), maxSeconds));
        }

        int getStartSeconds() {
            return clampInputSeconds(readInput(startMinuteInput) * 60 + readInput(startSecondInput));
        }

        int getEndSeconds() {
            return clampInputSeconds(readInput(endMinuteInput) * 60 + readInput(endSecondInput));
        }

        void setStartSeconds(int seconds) {
            setTimeInputs(startMinuteInput, startSecondInput, seconds);
        }

        void setEndSeconds(int seconds) {
            setTimeInputs(endMinuteInput, endSecondInput, seconds);
        }

        private EditText buildNumberInput(int value, boolean secondsField) {
            EditText input = new EditText(MainActivity.this);
            input.setInputType(InputType.TYPE_CLASS_NUMBER);
            input.setSingleLine(true);
            input.setSelectAllOnFocus(true);
            input.setGravity(Gravity.CENTER);
            input.setTextSize(14);
            input.setTextColor(color(R.color.text_primary));
            input.setBackgroundResource(R.drawable.time_input_background);
            input.setPadding(dp(6), 0, dp(6), 0);
            input.setMinWidth(dp(secondsField ? 44 : 38));
            input.setText(secondsField ? String.format(Locale.US, "%02d", Math.min(value, 59)) : String.valueOf(Math.max(0, value)));
            return input;
        }

        private LinearLayout buildTimeRow(String labelText, EditText minuteInput, EditText secondInput) {
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(3), 0, dp(3));

            TextView label = compactText(labelText);
            TextView minuteLabel = compactText(getString(R.string.minute_unit));
            TextView secondLabel = compactText(getString(R.string.second_unit));

            row.addView(label, new LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(minuteInput, new LinearLayout.LayoutParams(dp(52), dp(40)));
            row.addView(minuteLabel, wrapWrap());
            row.addView(secondInput, new LinearLayout.LayoutParams(dp(56), dp(40)));
            row.addView(secondLabel, wrapWrap());
            return row;
        }

        private TextView compactText(String text) {
            TextView textView = new TextView(MainActivity.this);
            textView.setText(text);
            textView.setTextColor(color(R.color.text_secondary));
            textView.setTextSize(14);
            textView.setGravity(Gravity.CENTER_VERTICAL);
            textView.setPadding(dp(4), 0, dp(4), 0);
            return textView;
        }

        private int readInput(EditText input) {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) {
                return 0;
            }
            try {
                return Math.max(0, Integer.parseInt(text));
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        private void setTimeInputs(EditText minuteInput, EditText secondInput, int seconds) {
            int clamped = clampInputSeconds(seconds);
            minuteInput.setText(String.valueOf(clamped / 60));
            secondInput.setText(String.format(Locale.US, "%02d", clamped % 60));
        }

        private int clampInputSeconds(int seconds) {
            return Math.max(0, Math.min(seconds, maxDurationSeconds()));
        }
    }
}
