package app.tabside;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

/** Plays the Mac's sound as it arrives, staying close behind the picture. */
final class Sound {
    private static final int SECOND = 48000 * 4;        // bytes
    private static final byte[] HEAD_START = new byte[SECOND * 5 / 100];
    private AudioTrack track;
    private int gaps;

    synchronized void play(byte[] b, int off, int len) {
        if (track == null) {
            AudioFormat f = new AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
            AudioTrack t = new AudioTrack.Builder().setAudioFormat(f)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setBufferSizeInBytes(Math.max(SECOND * 12 / 100, AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build();
            t.play();
            track = t;
            gaps = -1;
        }
        int now = track.getUnderrunCount();
        // After running dry, wait a moment with silence, or every late packet would be heard as a click.
        if (now != gaps) { gaps = now; track.write(HEAD_START, 0, HEAD_START.length, AudioTrack.WRITE_NON_BLOCKING); }
        // What does not fit is dropped: better a blink than sound that trails further and further behind.
        track.write(b, off, len & ~3, AudioTrack.WRITE_NON_BLOCKING);
    }

    synchronized void stop() {
        if (track == null) return;
        track.release();
        track = null;
    }
}
