package io.github.iojh2021.tvguide;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.MediaExtractorCompat;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.mp3.Mp3Extractor;
import androidx.media3.extractor.mp4.FragmentedMp4Extractor;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.Ac3Extractor;
import androidx.media3.extractor.ts.AdtsExtractor;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Repackages the recording as MP4 without re-encoding, so picture and sound stay as broadcast. */
@SuppressWarnings("deprecation") // MediaExtractorCompat moved packages in newer media3
final class Remux {
    /** The player's own readers: they find sound tracks that the phone's MediaExtractor can miss. */
    private static ExtractorsFactory readers() {
        return () -> new Extractor[] {
                // MODE_NO_OFFSET keeps broadcast timestamps, so a separate sound file stays in sync.
                new TsExtractor(TsExtractor.MODE_SINGLE_PMT, TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
                        SubtitleParser.Factory.UNSUPPORTED, new TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
                        new DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES),
                        TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES),
                new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED),
                new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED),
                new AdtsExtractor(), new Ac3Extractor(), new Mp3Extractor()
        };
    }

    private static final class Input {
        final MediaExtractorCompat extractor;
        final int[] target;
        long offset;

        Input(Context context, File file) throws IOException {
            extractor = new MediaExtractorCompat(readers(), new DefaultDataSource.Factory(context));
            extractor.setDataSource(file.getPath());
            target = new int[extractor.getTrackCount()];
        }
    }

    /**
     * audio is null when the sound is inside the video file. With needSound, a result without sound
     * counts as a failure, so the caller keeps the original recording. Returns the track types.
     */
    static String toMp4(Context context, File video, File audio, File out, boolean needSound)
            throws IOException {
        List<Input> inputs = new ArrayList<>();
        MediaMuxer muxer = null;
        try {
            inputs.add(new Input(context, video));
            if (audio != null) inputs.add(new Input(context, audio));
            muxer = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            boolean haveVideo = false, haveAudio = false;
            int tracks = 0;
            StringBuilder kinds = new StringBuilder();
            for (int n = 0; n < inputs.size(); n++) {
                Input in = inputs.get(n);
                for (int i = 0; i < in.target.length; i++) {
                    in.target[i] = -1;
                    MediaFormat format = in.extractor.getTrackFormat(i);
                    String mime = format.getString(MediaFormat.KEY_MIME);
                    boolean isVideo = mime.startsWith("video/") && !haveVideo && n == 0;
                    boolean isAudio = mime.startsWith("audio/") && !haveAudio && (audio == null || n == 1);
                    if (!isVideo && !isAudio) continue;
                    kinds.append(kinds.length() > 0 ? " + " : "").append(mime);
                    in.target[i] = muxer.addTrack(format);
                    in.extractor.selectTrack(i);
                    haveVideo |= isVideo;
                    haveAudio |= isAudio;
                    tracks++;
                }
            }
            if (tracks == 0) throw new IOException("no tracks");
            if (needSound && !haveAudio) throw new IOException("no sound track: " + kinds);
            muxer.start();

            // Common start time keeps sync. Sound without broadcast timestamps starts at zero: align it.
            long[] start = new long[inputs.size()];
            for (int n = 0; n < start.length; n++)
                start[n] = Math.max(0, inputs.get(n).extractor.getSampleTime());
            boolean sameClock = start.length < 2 || Math.abs(start[0] - start[1]) < 10_000_000;
            if (start.length == 2 && sameClock) start[0] = start[1] = Math.min(start[0], start[1]);
            for (int n = 0; n < start.length; n++) inputs.get(n).offset = -start[n];
            long[] last = new long[tracks];
            for (int i = 0; i < tracks; i++) last[i] = -1;
            ByteBuffer buffer = ByteBuffer.allocate(8 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                Input next = null; // take the earliest sample, so sound and picture stay interleaved
                for (Input in : inputs)
                    if (in.extractor.getSampleTrackIndex() >= 0 && (next == null
                            || in.extractor.getSampleTime() + in.offset < next.extractor.getSampleTime() + next.offset))
                        next = in;
                if (next == null) break;
                int size = next.extractor.readSampleData(buffer, 0);
                if (size < 0) break;
                int track = next.target[next.extractor.getSampleTrackIndex()];
                long time = next.extractor.getSampleTime() + next.offset;
                // Live streams restart their clock at programme breaks: close the gap.
                if (last[track] >= 0 && (time - last[track] > 5_000_000 || last[track] - time > 1_000_000)) {
                    next.offset += last[track] + 30_000 - time;
                    time = last[track] + 30_000;
                }
                time = Math.max(0, time);
                last[track] = time;
                boolean key = (next.extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                info.set(0, size, time, key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                muxer.writeSampleData(track, buffer, info);
                next.extractor.advance();
            }
            muxer.stop();
            return kinds.toString();
        } catch (RuntimeException e) {
            throw new IOException("MP4: " + e.getMessage(), e);
        } finally {
            if (muxer != null) muxer.release();
            for (Input in : inputs) in.extractor.release();
        }
    }
}
