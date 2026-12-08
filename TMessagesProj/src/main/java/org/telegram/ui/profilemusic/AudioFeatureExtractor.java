package org.telegram.ui.profilemusic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The music's frames for the beat analysis: Telegram-iOS's {@code AudioFeatureExtraction} module, whose source is not in
 * our checkout. What the iOS code tells about it is kept exactly:
 * <ul>
 * <li>a frame every 512 samples at 44.1 kHz ({@code ProfileMusicLiveAnalysis(framesPerSecond: 44100 / hop)},
 *     ProfileMusicPulseSource.swift:19; the test's {@code frames[100].time == 100 * 512 / 44100},
 *     ProfileMusicAnalysisTests.swift:96);</li>
 * <li>each frame has the stream's time, the bass and the level in dB, and the spectral flux;</li>
 * <li>16-bit interleaved PCM in uneven chunks gives the same frames as the whole mono array, and the extractor keeps less
 *     than a window plus a block (ProfileMusicAnalysisTests.swift:68-98);</li>
 * <li>{@code reset(at:)} restarts the stream's time (a seek, a new track).</li>
 * </ul>
 * The analysis normalises every envelope by its own percentiles (ProfileBeatMath.range, onsetEnvelope), so only the
 * shapes matter, not the units. Chosen here: a 2048-sample Hann window ending at each hop's end (zeros before the stream's
 * start), its FFT; bass = the power of 40-160 Hz in dB; level = the hop's mean square in dB; flux = the sum of the rises of
 * the log-compressed magnitudes from 30 Hz to 8 kHz. At another sample rate the hop scales (48 kHz: 557), so the frames
 * stay ~86 a second.
 */
public final class AudioFeatureExtractor {

    public static final int HOP_44100 = 512;
    private static final int WINDOW = 2048;

    public static final class Frame {
        public double time;
        public float bassDB, levelDB, flux;
    }

    public final double sampleRate;
    public final int hop;
    public final double framesPerSecond;

    private final float[] ring = new float[WINDOW];
    /** Samples in the ring since the reset, capped at the window; the ring's next slot. */
    private int filled, head;
    /** Samples of the current hop so far, and their sum of squares. */
    private int hopFill;
    private double hopSquares;
    private long frameIndex;
    private double startTime;

    private final float[] window = new float[WINDOW];
    private final float[] re = new float[WINDOW], im = new float[WINDOW];
    private final float[] previous;
    private boolean hasPrevious;
    private final int bassFrom, bassTo, fluxFrom, fluxTo;

    /** The interleaved channels of a chunk not yet whole (a sample split across buffers). */
    private final byte[] carry = new byte[16];
    private int carryLength;

    public AudioFeatureExtractor(double sampleRate) {
        this.sampleRate = sampleRate;
        hop = Math.max(1, (int) Math.round(HOP_44100 * sampleRate / 44100.0));
        framesPerSecond = sampleRate / hop;
        for (int i = 0; i < WINDOW; ++i) {
            window[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / WINDOW));
        }
        final double binHz = sampleRate / WINDOW;
        bassFrom = Math.max(1, (int) Math.round(40.0 / binHz));
        bassTo = Math.max(bassFrom + 1, (int) Math.round(160.0 / binHz) + 1);
        fluxFrom = Math.max(1, (int) Math.round(30.0 / binHz));
        fluxTo = Math.min(WINDOW / 2, (int) Math.round(8000.0 / binHz) + 1);
        previous = new float[WINDOW / 2 + 1];
    }

    /** The stream starts over at {@code time} seconds. */
    public void reset(double time) {
        startTime = time;
        frameIndex = 0;
        filled = 0;
        head = 0;
        hopFill = 0;
        hopSquares = 0.0;
        hasPrevious = false;
        carryLength = 0;
    }

    /** What is held: the window, the hop's part, a split sample. */
    public int bufferedSampleCount() {
        return filled + hopFill + carryLength;
    }

    public interface FrameSink {
        void onFrame(Frame frame);
    }

    /** Mono float samples. */
    public void append(float[] samples, int from, int to, FrameSink sink) {
        for (int i = from; i < to; ++i) {
            push(samples[i], sink);
        }
    }

    /**
     * Interleaved PCM as the player's tee gives it: 16-bit (encoding 2) or 32-bit float (encoding 4) little-endian,
     * {@code channels} channels averaged to mono. The buffer's position is left as it was.
     */
    public void append(ByteBuffer buffer, int channels, boolean isFloat, FrameSink sink) {
        final ByteBuffer b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        final int bytes = isFloat ? 4 : 2;
        final int frameBytes = bytes * Math.max(1, channels);
        if (frameBytes > carry.length) {
            return;
        }
        // a sample split by the last buffer: completed with this one's first bytes
        while (carryLength > 0 && b.hasRemaining()) {
            carry[carryLength++] = b.get();
            if (carryLength == frameBytes) {
                final ByteBuffer c = ByteBuffer.wrap(carry, 0, frameBytes).order(ByteOrder.LITTLE_ENDIAN);
                push(readMono(c, channels, isFloat), sink);
                carryLength = 0;
            }
        }
        while (b.remaining() >= frameBytes) {
            push(readMono(b, channels, isFloat), sink);
        }
        while (b.hasRemaining()) {
            carry[carryLength++] = b.get();
        }
    }

    private static float readMono(ByteBuffer b, int channels, boolean isFloat) {
        float sum = 0f;
        final int n = Math.max(1, channels);
        for (int c = 0; c < n; ++c) {
            sum += isFloat ? b.getFloat() : b.getShort() / 32768f;
        }
        return sum / n;
    }

    private void push(float sample, FrameSink sink) {
        ring[head] = sample;
        head = (head + 1) % WINDOW;
        if (filled < WINDOW) {
            filled++;
        }
        hopSquares += (double) sample * sample;
        hopFill++;
        if (hopFill >= hop) {
            sink.onFrame(frame());
            hopFill = 0;
            hopSquares = 0.0;
        }
    }

    private Frame frame() {
        // the window ends at the newest sample; before the stream's start, zeros
        for (int i = 0; i < WINDOW; ++i) {
            final int age = WINDOW - i; // 1 = the newest
            re[i] = age <= filled ? ring[(head - age + WINDOW) % WINDOW] * window[i] : 0f;
            im[i] = 0f;
        }
        fft(re, im);
        double bass = 0.0;
        for (int k = bassFrom; k < bassTo; ++k) {
            bass += (double) re[k] * re[k] + (double) im[k] * im[k];
        }
        float flux = 0f;
        for (int k = fluxFrom; k < fluxTo; ++k) {
            final float magnitude = (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]) / WINDOW;
            final float compressed = (float) Math.log1p(1000.0 * magnitude);
            if (hasPrevious) {
                flux += Math.max(0f, compressed - previous[k]);
            }
            previous[k] = compressed;
        }
        hasPrevious = true;
        final Frame frame = new Frame();
        frame.time = startTime + frameIndex * (double) hop / sampleRate;
        frame.bassDB = (float) (10.0 * Math.log10(bass / ((double) WINDOW * WINDOW) + 1e-10));
        frame.levelDB = (float) (10.0 * Math.log10(hopSquares / hop + 1e-10));
        frame.flux = flux;
        frameIndex++;
        return frame;
    }

    /** In-place radix-2 FFT, n a power of two. */
    private static void fft(float[] re, float[] im) {
        final int n = re.length;
        for (int i = 1, j = 0; i < n; ++i) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) {
                j ^= bit;
            }
            j ^= bit;
            if (i < j) {
                float t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            final double angle = -2.0 * Math.PI / len;
            final float wr = (float) Math.cos(angle), wi = (float) Math.sin(angle);
            for (int i = 0; i < n; i += len) {
                float cr = 1f, ci = 0f;
                for (int k = 0; k < len / 2; ++k) {
                    final int a = i + k, b = a + len / 2;
                    final float xr = re[b] * cr - im[b] * ci;
                    final float xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr;
                    im[b] = im[a] - xi;
                    re[a] += xr;
                    im[a] += xi;
                    final float ncr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = ncr;
                }
            }
        }
    }
}
