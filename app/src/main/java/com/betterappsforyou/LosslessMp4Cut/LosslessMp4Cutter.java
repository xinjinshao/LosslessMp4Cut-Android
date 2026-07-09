package com.betterappsforyou.LosslessMp4Cut;

import android.content.Context;

import org.mp4parser.Container;
import org.mp4parser.PropertyBoxParserImpl;
import org.mp4parser.muxer.Movie;
import org.mp4parser.muxer.Track;
import org.mp4parser.muxer.builder.DefaultMp4Builder;
import org.mp4parser.muxer.container.mp4.MovieCreator;
import org.mp4parser.muxer.tracks.AppendTrack;
import org.mp4parser.muxer.tracks.ClippedTrack;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Properties;

public final class LosslessMp4Cutter {
    public static final class Range {
        public final double startSeconds;
        public final double endSeconds;

        public Range(double startSeconds, double endSeconds) {
            this.startSeconds = startSeconds;
            this.endSeconds = endSeconds;
        }
    }

    private LosslessMp4Cutter() {
    }

    public static void cut(Context context, File inputFile, File outputFile, List<Range> keepRanges) throws Exception {
        ensureBoxParserMapping(context);
        Movie sourceMovie = MovieCreator.build(inputFile.getAbsolutePath());
        List<Range> correctedRanges = correctRangesToSyncSamples(sourceMovie, keepRanges);
        Movie resultMovie = new Movie();

        for (Track track : sourceMovie.getTracks()) {
            List<Track> clippedTracks = new ArrayList<>();
            for (Range range : correctedRanges) {
                long startSample = sampleForTime(track, range.startSeconds);
                long endSample = sampleForTime(track, range.endSeconds);
                if (endSample > startSample) {
                    clippedTracks.add(new ClippedTrack(track, startSample, endSample));
                }
            }

            if (clippedTracks.size() == 1) {
                resultMovie.addTrack(clippedTracks.get(0));
            } else if (clippedTracks.size() > 1) {
                resultMovie.addTrack(new AppendTrack(clippedTracks.toArray(new Track[0])));
            }
        }

        Container out = new DefaultMp4Builder().build(resultMovie);
        try (FileChannel channel = new FileOutputStream(outputFile).getChannel()) {
            out.writeContainer(channel);
        }
    }

    private static List<Range> correctRangesToSyncSamples(Movie movie, List<Range> ranges) {
        double[] syncSampleTimes = null;
        double durationSeconds = 0;
        for (Track track : movie.getTracks()) {
            long[] syncSamples = track.getSyncSamples();
            if (syncSamples != null && syncSamples.length > 0) {
                syncSampleTimes = syncSampleTimes(track, syncSamples);
                durationSeconds = trackDurationSeconds(track);
                break;
            }
        }
        if (syncSampleTimes == null) {
            return ranges;
        }

        List<Range> corrected = new ArrayList<>();
        for (Range range : ranges) {
            double start = range.startSeconds <= 0 ? 0 : nextSyncTime(syncSampleTimes, range.startSeconds);
            double end = range.endSeconds;
            if (end > start) {
                corrected.add(new Range(start, end));
            }
        }
        return corrected;
    }

    private static double[] syncSampleTimes(Track track, long[] syncSamples) {
        double[] times = new double[syncSamples.length];
        long currentSample = 1;
        double currentTime = 0;
        int syncIndex = 0;
        long[] sampleDurations = track.getSampleDurations();
        long timeScale = track.getTrackMetaData().getTimescale();

        for (long sampleDuration : sampleDurations) {
            if (syncIndex < syncSamples.length && currentSample == syncSamples[syncIndex]) {
                times[syncIndex] = currentTime;
                syncIndex++;
            }
            currentTime += (double) sampleDuration / timeScale;
            currentSample++;
        }
        return times;
    }

    private static double nextSyncTime(double[] syncSampleTimes, double seconds) {
        for (double syncSampleTime : syncSampleTimes) {
            if (syncSampleTime >= seconds) {
                return syncSampleTime;
            }
        }
        return syncSampleTimes[syncSampleTimes.length - 1];
    }

    private static double trackDurationSeconds(Track track) {
        double duration = 0;
        long timeScale = track.getTrackMetaData().getTimescale();
        for (long sampleDuration : track.getSampleDurations()) {
            duration += (double) sampleDuration / timeScale;
        }
        return duration;
    }

    public static List<Range> removedToKeptRanges(List<Range> removedRanges, double durationSeconds) {
        List<Range> sorted = new ArrayList<>();
        for (Range range : removedRanges) {
            double start = clamp(range.startSeconds, 0, durationSeconds);
            double end = clamp(range.endSeconds, 0, durationSeconds);
            if (end > start) {
                sorted.add(new Range(start, end));
            }
        }
        java.util.Collections.sort(sorted,
                (left, right) -> Double.compare(left.startSeconds, right.startSeconds));

        List<Range> merged = new LinkedList<>();
        for (Range range : sorted) {
            if (merged.isEmpty()) {
                merged.add(range);
                continue;
            }
            Range last = merged.get(merged.size() - 1);
            if (range.startSeconds <= last.endSeconds) {
                merged.set(merged.size() - 1, new Range(last.startSeconds, Math.max(last.endSeconds, range.endSeconds)));
            } else {
                merged.add(range);
            }
        }

        List<Range> kept = new ArrayList<>();
        double cursor = 0;
        for (Range removed : merged) {
            if (removed.startSeconds > cursor) {
                kept.add(new Range(cursor, removed.startSeconds));
            }
            cursor = Math.max(cursor, removed.endSeconds);
        }
        if (cursor < durationSeconds) {
            kept.add(new Range(cursor, durationSeconds));
        }
        return kept;
    }

    private static long sampleForTime(Track track, double targetSeconds) {
        long currentSample = 0;
        double currentTime = 0;
        long[] sampleDurations = track.getSampleDurations();
        long timeScale = track.getTrackMetaData().getTimescale();

        for (long sampleDuration : sampleDurations) {
            if (currentTime >= targetSeconds) {
                return currentSample;
            }
            currentTime += (double) sampleDuration / timeScale;
            currentSample++;
        }
        return currentSample;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void ensureBoxParserMapping(Context context) throws Exception {
        if (PropertyBoxParserImpl.BOX_MAP_CACHE != null) {
            return;
        }
        Properties mapping = new Properties();
        try (InputStream input = context.getAssets().open("isoparser2-default.properties")) {
            mapping.load(input);
        }
        PropertyBoxParserImpl.BOX_MAP_CACHE = mapping;
    }
}
