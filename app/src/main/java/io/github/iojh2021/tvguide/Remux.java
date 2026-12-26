package io.github.iojh2021.tvguide;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Repackages the recording as MP4 without re-encoding, so picture and sound stay as broadcast. */
final class Remux {
    private static final class Input {
        final MediaExtractor extractor = new MediaExtractor();
        final int[] target;
        long offset;

        Input(File file) throws IOException {
            extractor.setDataSource(file.getPath());
            target = new int[extractor.getTrackCount()];
        }
    }

    /** audio is null when the sound is inside the video file. */
    static void toMp4(File video, File audio, File out) throws IOException {
        List<Input> inputs = new ArrayList<>();
        MediaMuxer muxer = null;
        try {
            inputs.add(new Input(video));
            if (audio != null) inputs.add(new Input(audio));
            muxer = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            boolean haveVideo = false, haveAudio = false;
            int tracks = 0;
            for (int n = 0; n < inputs.size(); n++) {
                Input in = inputs.get(n);
                for (int i = 0; i < in.target.length; i++) {
                    in.target[i] = -1;
                    MediaFormat format = in.extractor.getTrackFormat(i);
                    String mime = format.getString(MediaFormat.KEY_MIME);
                    boolean isVideo = mime.startsWith("video/") && !haveVideo && n == 0;
                    boolean isAudio = mime.startsWith("audio/") && !haveAudio && (audio == null || n == 1);
                    if (!isVideo && !isAudio) continue;
                    in.target[i] = muxer.addTrack(format);
                    in.extractor.selectTrack(i);
                    haveVideo |= isVideo;
                    haveAudio |= isAudio;
                    tracks++;
                }
            }
            if (tracks == 0) throw new IOException("no tracks");
            muxer.start();

            long base = Long.MAX_VALUE;
            for (Input in : inputs) {
                long t = in.extractor.getSampleTime();
                if (t >= 0) base = Math.min(base, t);
            }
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
                long time = next.extractor.getSampleTime() - base + next.offset;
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
        } catch (RuntimeException e) {
            throw new IOException("MP4: " + e.getMessage(), e);
        } finally {
            if (muxer != null) muxer.release();
            for (Input in : inputs) in.extractor.release();
        }
    }
}
