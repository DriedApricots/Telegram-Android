package org.telegram.ui.profilemusic;

import java.util.ArrayList;

/**
 * A whole track's beat analysis (ProfileMusicAnalysis.swift:160-290, the prototype's {@code Analysis}, Music.swift:300-506),
 * ported line for line over the stream's frames. The app analyses the music live as the player plays it
 * ({@link ProfileMusicLiveAnalysis}); this is the reference the self-check checks the steps against.
 */
public final class ProfileMusicAnalysis {

    /** Frames a second. */
    public final double rate;
    public final float[] bass;
    public final float[] energy;
    /** Seconds. */
    public final double[] beats;
    public final float[] accents;
    public final double tempo;

    /** Seconds of music the analysis read. */
    public double duration() {
        return bass.length / rate;
    }

    /**
     * Whether {@code t} is inside the analysed music. A second before the start counts: the track's first moments less the
     * output latency are before zero, and {@link #sample} reads silence there.
     */
    public boolean covers(double t) {
        return t >= -1.0 && t <= duration();
    }

    /** The whole track at once (the self-check's click tracks); null when too short or without a tempo. */
    public static ProfileMusicAnalysis of(float[] samples, double sampleRate) {
        final AudioFeatureExtractor extractor = new AudioFeatureExtractor(sampleRate);
        final ArrayList<AudioFeatureExtractor.Frame> frames = new ArrayList<>();
        extractor.append(samples, 0, samples.length, frames::add);
        final int n = frames.size();
        final float[] bassDB = new float[n], levelDB = new float[n], flux = new float[n];
        for (int i = 0; i < n; ++i) {
            bassDB[i] = frames.get(i).bassDB;
            levelDB[i] = frames.get(i).levelDB;
            flux[i] = frames.get(i).flux;
        }
        return of(bassDB, levelDB, flux, extractor.framesPerSecond);
    }

    static ProfileMusicAnalysis of(float[] bassDB, float[] levelDB, float[] flux, double rate) {
        if (flux.length <= 200) {
            return null;
        }
        final float[] bassRange = ProfileBeatMath.range(bassDB, 0, bassDB.length);
        final float[] levelRange = ProfileBeatMath.range(levelDB, 0, levelDB.length);
        final float[] bass = new float[bassDB.length];
        final float[] energy = new float[levelDB.length];
        float v = 0f;
        for (int i = 0; i < bass.length; ++i) {
            v = ProfileBeatMath.smoothStep(v, ProfileBeatMath.normalized(bassDB[i], bassRange), 0.02, 0.18, rate);
            bass[i] = v;
        }
        v = 0f;
        for (int i = 0; i < energy.length; ++i) {
            v = ProfileBeatMath.smoothStep(v, ProfileBeatMath.normalized(levelDB[i], levelRange), 0.05, 0.4, rate);
            energy[i] = v;
        }
        final float[] onset = ProfileBeatMath.onsetEnvelope(flux, 0, flux.length, rate);
        final int lag = ProfileBeatMath.tempoLag(onset, rate);
        if (lag < 0) {
            return null;
        }
        final double[] fit = ProfileBeatMath.combFit(onset, lag);
        final double period = fit[0], phase = fit[1];
        final double tempo = 60.0 * rate / period;

        final ArrayList<Double> beats = new ArrayList<>();
        final ArrayList<Float> strength = new ArrayList<>();
        for (double x = phase; x < onset.length - 1; x += period) {
            beats.add(x / rate);
            strength.add(Math.min(Math.max(ProfileBeatMath.at(onset, x), Math.max(ProfileBeatMath.at(onset, x - 1), ProfileBeatMath.at(onset, x + 1))), 1f));
        }
        // The strong beat of each bar: the one of four with the most bass.
        int barPhase = 0;
        float barBest = -1f;
        for (int b = 0; b < 4; ++b) {
            float s = 0f;
            for (int i = b; i < beats.size(); i += 4) {
                s += bass[Math.min((int) (beats.get(i) * rate), bass.length - 1)];
            }
            if (s > barBest) {
                barBest = s;
                barPhase = b;
            }
        }
        final double[] beatArray = new double[beats.size()];
        final float[] accents = new float[beats.size()];
        for (int i = 0; i < beatArray.length; ++i) {
            beatArray[i] = beats.get(i);
            accents[i] = ProfileBeatMath.accent(i % 4 == barPhase, strength.get(i));
        }
        return new ProfileMusicAnalysis(rate, bass, energy, beatArray, accents, tempo);
    }

    private ProfileMusicAnalysis(double rate, float[] bass, float[] energy, double[] beats, float[] accents, double tempo) {
        this.rate = rate;
        this.bass = bass;
        this.energy = energy;
        this.beats = beats;
        this.accents = accents;
        this.tempo = tempo;
    }

    /** The music at {@code t} seconds into the track ({@code Analysis.sample}). */
    public ProfileMusicPulse sample(double t) {
        final ProfileMusicPulse pulse = new ProfileMusicPulse();
        final double x = t * rate;
        final int i = (int) x;
        if (i < 0 || i + 1 >= bass.length || beats.length == 0) {
            return pulse;
        }
        final float f = (float) (x - i);
        pulse.bass = bass[i] * (1f - f) + bass[i + 1] * f;
        pulse.energy = energy[i] * (1f - f) + energy[i + 1] * f;
        if (t < beats[0]) {
            return pulse;
        }
        int lo = 0, hi = beats.length - 1;
        while (lo < hi) {
            final int mid = (lo + hi + 1) / 2;
            if (beats[mid] <= t) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return ProfileBeatMath.pulse(t, pulse.bass, pulse.energy, beats, accents, lo, lo, 60.0 / tempo);
    }
}
