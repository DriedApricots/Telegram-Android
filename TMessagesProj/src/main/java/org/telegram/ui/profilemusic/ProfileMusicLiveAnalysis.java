package org.telegram.ui.profilemusic;

import java.util.Arrays;
import java.util.List;

/**
 * The music analysed as it plays (ProfileMusicAnalysis.swift:292-548): the player hands over its frames as it decodes, ahead
 * of what is heard. It keeps the last 24 s; every second it fits the tempo and the phase on the last 10 s.
 * <ul>
 * <li>The grid stays continuous under the position: a fit within 4 % of the tempo moves the period and the phase only 30 %
 *     of the way, keeping the beat nearest the newest frame where it was; a different tempo is taken once two fits agree.</li>
 * <li>The bass and the energy are smoothed as the frames arrive, against a normalisation re-fitted each second and eased, so
 *     they do not step.</li>
 * <li>A jump in the stream's time (a seek, a new track) starts over.</li>
 * </ul>
 */
public final class ProfileMusicLiveAnalysis {

    private static final class Grid {
        double period;
        double anchor;
        int anchorIndex;
        int barPhase;

        Grid(double period, double anchor, int anchorIndex, int barPhase) {
            this.period = period;
            this.anchor = anchor;
            this.anchorIndex = anchorIndex;
            this.barPhase = barPhase;
        }

        int index(double t) {
            return anchorIndex + (int) Math.floor((t - anchor) / period + 1e-9);
        }

        double time(int k) {
            return anchor + (k - anchorIndex) * period;
        }
    }

    private static final double KEEP_SECONDS = 24.0;
    private static final double WINDOW_SECONDS = 10.0;
    private static final double INTERVAL = 1.0;
    /** How far ahead of what is heard the player decodes (its buffer's lead). */
    private static final double LEAD = 2.0;
    /** About 2.4 s: the least a fit reads (the whole-track analysis's 200 frames, and a margin). */
    private static final int MINIMUM_FRAMES = 210;

    public final double framesPerSecond;

    // growable arrays of one length: times, bassDB, levelDB, flux; bass and energy may lag (smoothed from the first fit)
    private int count;
    private double[] times = new double[1024];
    private float[] bassDB = new float[1024], levelDB = new float[1024], flux = new float[1024];
    private int smoothedCount;
    private float[] bass = new float[1024], energy = new float[1024];
    private float[] bassRange, levelRange;
    private float bassValue, energyValue;
    private Grid grid;
    private double pendingPeriod;
    private int pendingCount;
    /** The last fit's onsets: the beats' strengths. */
    private double onsetStart;
    private float[] onset;
    private double lastFitTime = Double.NEGATIVE_INFINITY;

    public ProfileMusicLiveAnalysis(double framesPerSecond) {
        this.framesPerSecond = framesPerSecond;
    }

    /** The tempo the grid keeps (bpm), or NaN before there is one. */
    public double tempo() {
        return grid != null ? 60.0 / grid.period : Double.NaN;
    }

    public void reset() {
        count = 0;
        smoothedCount = 0;
        bassRange = null;
        levelRange = null;
        bassValue = 0f;
        energyValue = 0f;
        grid = null;
        pendingCount = 0;
        onset = null;
        lastFitTime = Double.NEGATIVE_INFINITY;
    }

    private void grow() {
        final int n = times.length * 2;
        times = Arrays.copyOf(times, n);
        bassDB = Arrays.copyOf(bassDB, n);
        levelDB = Arrays.copyOf(levelDB, n);
        flux = Arrays.copyOf(flux, n);
        bass = Arrays.copyOf(bass, n);
        energy = Arrays.copyOf(energy, n);
    }

    /** The player's frames, in the stream's order. */
    public void append(List<AudioFeatureExtractor.Frame> frames) {
        final double rate = framesPerSecond;
        for (int f = 0; f < frames.size(); ++f) {
            final AudioFeatureExtractor.Frame frame = frames.get(f);
            if (count > 0) {
                final double dt = frame.time - times[count - 1];
                if (dt <= 0.5 / rate || dt > 0.25) {
                    reset();
                }
            }
            if (count == times.length) {
                grow();
            }
            times[count] = frame.time;
            bassDB[count] = frame.bassDB;
            levelDB[count] = frame.levelDB;
            flux[count] = frame.flux;
            count++;
            smoothPending();
        }
        // Keep the last 24 s, dropped in blocks.
        final int keep = (int) (KEEP_SECONDS * rate);
        if (count > keep + 256) {
            final int drop = count - keep;
            System.arraycopy(times, drop, times, 0, keep);
            System.arraycopy(bassDB, drop, bassDB, 0, keep);
            System.arraycopy(levelDB, drop, levelDB, 0, keep);
            System.arraycopy(flux, drop, flux, 0, keep);
            final int smoothedDrop = Math.min(drop, smoothedCount);
            System.arraycopy(bass, smoothedDrop, bass, 0, smoothedCount - smoothedDrop);
            System.arraycopy(energy, smoothedDrop, energy, 0, smoothedCount - smoothedDrop);
            smoothedCount -= smoothedDrop;
            count = keep;
        }
        if (count > 0 && times[count - 1] - lastFitTime >= INTERVAL && count >= MINIMUM_FRAMES) {
            fit();
        }
    }

    /** Smooths the frames not smoothed yet, once a normalisation exists. */
    private void smoothPending() {
        if (bassRange == null || levelRange == null) {
            return;
        }
        final double rate = framesPerSecond;
        while (smoothedCount < count) {
            final int i = smoothedCount;
            bassValue = ProfileBeatMath.smoothStep(bassValue, ProfileBeatMath.normalized(bassDB[i], bassRange), 0.02, 0.18, rate);
            energyValue = ProfileBeatMath.smoothStep(energyValue, ProfileBeatMath.normalized(levelDB[i], levelRange), 0.05, 0.4, rate);
            bass[i] = bassValue;
            energy[i] = energyValue;
            smoothedCount++;
        }
    }

    private void fit() {
        final double rate = framesPerSecond;
        final int end = count;
        final int start = Math.max(0, end - (int) (WINDOW_SECONDS * rate));
        final double now = times[end - 1];
        lastFitTime = now;

        // The normalisation over everything kept, eased after the first.
        final float[] newBass = ProfileBeatMath.range(bassDB, 0, count);
        final float[] newLevel = ProfileBeatMath.range(levelDB, 0, count);
        if (bassRange != null && levelRange != null) {
            bassRange = new float[] { bassRange[0] + (newBass[0] - bassRange[0]) * 0.3f, bassRange[1] + (newBass[1] - bassRange[1]) * 0.3f };
            levelRange = new float[] { levelRange[0] + (newLevel[0] - levelRange[0]) * 0.3f, levelRange[1] + (newLevel[1] - levelRange[1]) * 0.3f };
        } else {
            bassRange = newBass;
            levelRange = newLevel;
            smoothPending();
        }

        final float[] windowOnset = ProfileBeatMath.onsetEnvelope(flux, start, end, rate);
        final double windowStart = times[start];
        onsetStart = windowStart;
        onset = windowOnset;
        final int lag = ProfileBeatMath.tempoLag(windowOnset, rate);
        if (lag < 0) {
            return;
        }
        final double[] fit = ProfileBeatMath.combFit(windowOnset, lag);
        final double period = fit[0] / rate;
        final double anchor = windowStart + fit[1] / rate;
        // The player decodes about 2 s ahead of what is heard: the grid is kept continuous there, under the playhead,
        // not at the newest frame (the live beat review's M2).
        final boolean isNew = grid == null;
        updateGrid(period, anchor, Math.max(windowStart, now - LEAD));

        // The strong beat of each bar: the one of four with the most bass, over the window.
        if (grid != null) {
            final float[] sums = new float[4];
            final int first = grid.index(windowStart) + 1;
            final int last = grid.index(now);
            for (int k = first; k <= last; ++k) {
                final int i = frameIndex(grid.time(k));
                if (i >= 0 && i < smoothedCount) {
                    sums[((k % 4) + 4) % 4] += bass[i];
                }
            }
            // The strong beat moves only for a clearly stronger one (15 %), so the accent does not hop between fits (M3).
            int best = 0;
            for (int i = 1; i < 4; ++i) {
                if (sums[i] > sums[best]) {
                    best = i;
                }
            }
            if (isNew || sums[best] > sums[grid.barPhase] * 1.15f) {
                grid.barPhase = best;
            }
        }
    }

    private void updateGrid(double period, double anchor, double now) {
        if (grid == null) {
            grid = new Grid(period, anchor, 0, 0);
            pendingCount = 0;
            return;
        }
        final int k = grid.index(now);
        final double beat = grid.time(k);
        if (Math.abs(period / grid.period - 1.0) < 0.04) {
            // The fit's beat nearest the grid's, and the grid moved 30 % of the way to it.
            final double fitted = anchor + roundHalfAway((beat - anchor) / period) * period;
            grid.period += (period - grid.period) * 0.3;
            grid.anchor = beat + (fitted - beat) * 0.3;
            grid.anchorIndex = k;
            pendingCount = 0;
        } else {
            if (pendingCount > 0 && Math.abs(period / pendingPeriod - 1.0) < 0.04) {
                pendingPeriod = period;
                pendingCount++;
            } else {
                pendingPeriod = period;
                pendingCount = 1;
            }
            if (pendingCount >= 2) {
                // A new tempo: the fit's grid from its beat at or before now, the count going on.
                final double fitted = anchor + Math.floor((now - anchor) / period) * period;
                grid = new Grid(period, fitted, k, grid.barPhase);
                pendingCount = 0;
            }
        }
    }

    /** Swift's {@code rounded()}: halves away from zero. */
    private static double roundHalfAway(double x) {
        return Math.signum(x) * Math.floor(Math.abs(x) + 0.5);
    }

    /** The frame at or before {@code t}, or -1. */
    private int frameIndex(double t) {
        if (count == 0 || t < times[0]) {
            return -1;
        }
        int lo = 0, hi = count - 1;
        while (lo < hi) {
            final int mid = (lo + hi + 1) / 2;
            if (times[mid] <= t) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    private float strength(double t) {
        if (onset == null) {
            return 0.5f;
        }
        final double x = (t - onsetStart) * framesPerSecond;
        if (x < 0.0 || x >= onset.length - 1) {
            return 0.5f;
        }
        return Math.min(Math.max(ProfileBeatMath.at(onset, x), Math.max(ProfileBeatMath.at(onset, x - 1), ProfileBeatMath.at(onset, x + 1))), 1f);
    }

    /**
     * The music at {@code t} seconds into the stream; null where nothing is known (before the first fit, outside the
     * frames kept, before a seek's place has its own music).
     */
    public ProfileMusicPulse sample(double t) {
        final int i = frameIndex(t);
        if (grid == null || i < 0 || i + 1 >= smoothedCount) {
            return null;
        }
        final float f = (float) Math.min(Math.max((t - times[i]) / Math.max(times[i + 1] - times[i], 1e-6), 0.0), 1.0);
        final double b = bass[i] * (1f - f) + bass[i + 1] * f;
        final double e = energy[i] * (1f - f) + energy[i + 1] * f;
        final int k = grid.index(t);
        final double first = times[0];
        // The beat at or before `t` and the two before it, while they are in the music kept.
        final double[] beatTimes = new double[3];
        final float[] accents = new float[3];
        int n = 0;
        for (int j = k - 2; j <= k; ++j) {
            final double time = grid.time(j);
            if (time < first) {
                continue;
            }
            beatTimes[n] = time;
            accents[n] = ProfileBeatMath.accent(((j % 4) + 4) % 4 == grid.barPhase, strength(time));
            n++;
        }
        if (n == 0) {
            final ProfileMusicPulse pulse = new ProfileMusicPulse();
            pulse.bass = b;
            pulse.energy = e;
            return pulse;
        }
        return ProfileBeatMath.pulse(t, b, e, Arrays.copyOf(beatTimes, n), Arrays.copyOf(accents, n), n - 1, k, grid.period);
    }
}
