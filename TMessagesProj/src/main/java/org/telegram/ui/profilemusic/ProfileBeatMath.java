package org.telegram.ui.profilemusic;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * The analysis's steps (ProfileMusicAnalysis.swift:30-158, the prototype's {@code Analysis}, Music.swift:300-506), shared
 * by the whole-track analysis and the live one: the envelopes' normalisation and smoothing, spectral-flux onsets, the
 * tempo by autocorrelation (70-180 bpm, a prior at 120), the period and phase by a comb fit, and the pulse at an instant.
 */
final class ProfileBeatMath {

    private ProfileBeatMath() {
    }

    /** The 10th and 98th percentiles: the envelope's floor and ceiling. {lo, hi}. */
    static float[] range(float[] x, int from, int to) {
        final float[] sorted = Arrays.copyOfRange(x, from, to);
        Arrays.sort(sorted);
        return new float[] { sorted[sorted.length / 10], sorted[sorted.length * 98 / 100] };
    }

    static float normalized(float value, float[] range) {
        return Math.min(Math.max((value - range[0]) / Math.max(range[1] - range[0], 1e-3f), 0f), 1f);
    }

    /** One step of an attack/release envelope at {@code rate} frames a second. */
    static float smoothStep(float v, float x, double attack, double release, double rate) {
        final float up = (float) (1.0 - Math.exp(-1.0 / (attack * rate)));
        final float down = (float) (1.0 - Math.exp(-1.0 / (release * rate)));
        return v + (x - v) * (x > v ? up : down);
    }

    /** Onsets: the flux above its half-second mean, normalised by its 99th percentile. */
    static float[] onsetEnvelope(float[] flux, int from, int to, double rate) {
        final int count = to - from;
        final int span = (int) (rate * 0.5);
        final double[] prefix = new double[count + 1];
        for (int i = 0; i < count; ++i) {
            prefix[i + 1] = prefix[i] + flux[from + i];
        }
        final float[] onset = new float[count];
        for (int i = 0; i < count; ++i) {
            final int a = Math.max(0, i - span);
            final int b = Math.min(count, i + span + 1);
            final float mean = (float) ((prefix[b] - prefix[a]) / (b - a));
            onset[i] = Math.max(0f, flux[from + i] - mean);
        }
        final float[] sorted = onset.clone();
        Arrays.sort(sorted);
        final float peak = sorted[count * 99 / 100];
        for (int i = 0; i < count; ++i) {
            onset[i] = Math.min(onset[i] / Math.max(peak, 1e-6f), 1.5f);
        }
        return onset;
    }

    static float at(float[] onset, double x) {
        final int i = (int) Math.floor(x);
        if (i < 0 || i + 1 >= onset.length) {
            return 0f;
        }
        final float f = (float) (x - i);
        return onset[i] * (1f - f) + onset[i + 1] * f;
    }

    /** The tempo's lag in frames: autocorrelation over 70-180 bpm, weighted towards 120; -1 for none. */
    static int tempoLag(float[] onset, double rate) {
        double best = 0.0;
        int bestLag = 0;
        final int minLag = (int) (60.0 * rate / 180.0);
        final int maxLag = (int) (60.0 * rate / 70.0);
        if (minLag >= maxLag) {
            return -1;
        }
        for (int lag = minLag; lag <= maxLag && lag < onset.length; ++lag) {
            double sum = 0.0;
            for (int i = 0; i < onset.length - lag; ++i) {
                sum += onset[i] * onset[i + lag];
            }
            final double bpm = 60.0 * rate / lag;
            final double l = Math.log(bpm / 120.0) / Math.log(2.0);
            final double weight = Math.exp(-0.5 * l * l);
            if (sum * weight > best) {
                best = sum * weight;
                bestLag = lag;
            }
        }
        return bestLag > 0 ? bestLag : -1;
    }

    /** The period and the phase (frames) by a comb fit around the lag: {period, phase}. */
    static double[] combFit(float[] onset, int lag) {
        double period = lag;
        double phase = 0.0;
        double score = -1.0;
        // A counter, not `p += 0.01` (ProfileMusicAnalysis.swift:107-128): the same 201 periods without the float drift.
        for (int pi = 0; pi <= 200; ++pi) {
            final double p = lag - 1.0 + pi * 0.01;
            for (double phi = 0.0; phi < p; phi += 0.5) {
                double s = 0.0;
                for (double x = phi; x < onset.length - 1; x += p) {
                    s += at(onset, x);
                }
                if (s > score) {
                    score = s;
                    period = p;
                    phase = phi;
                }
            }
        }
        return new double[] { period, phase };
    }

    /** A beat's accent: the strong beat of its bar at full, the others at 0.7, by the onset's strength there. */
    static float accent(boolean isBarStart, float strength) {
        return (isBarStart ? 1f : 0.7f) * (0.55f + 0.45f * strength);
    }

    private static double shape(double s) {
        final double rise = Math.min(s / 0.08, 1.0);
        return rise * rise * (3.0 - 2.0 * rise) * Math.exp(-Math.max(s - 0.08, 0.0) / 0.28);
    }

    /**
     * The pulse at {@code t} ({@code Analysis.sample}): {@code beatTimes}/{@code accents} up to the beat at or before
     * {@code t} (index {@code lo}), {@code step} that beat's number.
     */
    static ProfileMusicPulse pulse(double t, double bass, double energy, double[] beatTimes, float[] accents, int lo, double step, double period) {
        final ProfileMusicPulse pulse = new ProfileMusicPulse();
        pulse.bass = bass;
        pulse.energy = energy;
        final double since = t - beatTimes[lo];
        final double loud = 0.35 + 0.65 * pulse.energy;
        pulse.since = since;
        pulse.accent = accents[lo] * loud;
        final ArrayList<ProfileMusicPulse.Hit> recent = new ArrayList<>(3);
        for (int j = 0; j < 3; ++j) {
            if (lo - j >= 0) {
                recent.add(new ProfileMusicPulse.Hit(t - beatTimes[lo - j], accents[lo - j] * loud));
            }
        }
        pulse.recent = recent.toArray(new ProfileMusicPulse.Hit[0]);
        double beat = shape(since) * pulse.accent;
        if (lo > 0) {
            beat += shape(since + period) * accents[lo - 1] * loud;
        }
        pulse.beat = Math.min(beat, 1.0);
        final double phase = Math.min(Math.max(since / period, 0.0), 1.0);
        pulse.step = step + phase;
        final double skewed = phase + 0.17 * Math.sin(Math.PI * phase);
        final double s = Math.sin(Math.PI * skewed);
        pulse.surge = s * s * pulse.accent;
        return pulse;
    }
}
