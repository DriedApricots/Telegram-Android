package org.telegram.ui.profilemusic;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.telegram.messenger.MediaController;
import org.telegram.ui.Components.VideoPlayer;
import org.telegram.ui.Stars.ProfileGiftOrbit;

import java.nio.ByteBuffer;
import java.util.ArrayList;

/**
 * The music's pulse for the page (ProfileMusicPulseSource.swift, slice 8c): the frames of this peer's playing track as the
 * global player decodes it (iOS: {@code MediaManager.filteredMusicPlayerAudioFeatures}, on demand; here the music
 * player's tee, {@link VideoPlayer.AudioFeatureSink}: no second decode of the track), analysed as they come
 * ({@link ProfileMusicLiveAnalysis}), sampled each frame at the player's position. Where the analysis knows nothing yet
 * (the first seconds, just after a seek), no pulse: no club, no dance.
 * <p>
 * The frames' times: the tee gives no timestamps, so each flush (a prepare, a seek) starts the stream's clock at the
 * player's position then (read on the main thread, which the frames reach after the flush); the samples since the flush
 * advance it. The position is ExoPlayer's, which already is what is heard (the audio track's timestamp less its
 * latency): iOS subtracts {@code AVAudioSession.outputLatency} from the player's own clock instead.
 */
public final class ProfileMusicPulseSource {

    private final ProfileMusicLiveAnalysis live = new ProfileMusicLiveAnalysis(44100.0 / AudioFeatureExtractor.HOP_44100);
    private final Handler main = new Handler(Looper.getMainLooper());

    /** This peer's playing track (0: not this peer's music), and the one subscribed to. */
    private long item, subscribedItem;
    private boolean isActive = true;
    private long holdUntil;
    private boolean isPlaying;
    /** The analysis covered the position at the last step. */
    private boolean isCovered;
    /** How much the music is "on" ({@code Music.pulse}'s level): eases in with a playing, analysed track and out after. */
    private double level;
    /** Frames arrived: the page wakes its clock. */
    public Runnable onAnalysis;

    /** The last frame's pulse ({@link #step}), read by the orbits, the island's bars, the avatar and the club. */
    public final ProfileGiftOrbit.Pulse orbit = new ProfileGiftOrbit.Pulse();
    public ProfileMusicPulse music = new ProfileMusicPulse();

    // ---- the main thread ----
    private int mainGeneration = -1;
    private double streamStart;

    /** This peer's playing track (0: not this peer's) and whether it plays. */
    public void update(long item, boolean isPlaying) {
        this.item = item;
        this.isPlaying = isPlaying && item != 0;
        updateSubscription();
    }

    /** The page's visibility and the app's: off screen the frames are not asked for. */
    public void setActive(boolean isActive) {
        if (this.isActive != isActive) {
            this.isActive = isActive;
            updateSubscription();
        }
    }

    public void release() {
        isActive = false;
        updateSubscription();
    }

    private void updateSubscription() {
        final long wanted = isActive ? item : 0;
        if (wanted == subscribedItem) {
            return;
        }
        final boolean isResuming = subscribedItem == 0 && wanted != 0;
        subscribedItem = wanted;
        if (isResuming && isPlaying && level > 0.5) {
            holdUntil = SystemClock.uptimeMillis() + 1000;
        }
        // Another item, or frames that stopped coming: the analysis starts over with the next ones.
        live.reset();
        isCovered = false;
        mainGeneration = -1;
        Tap.get().setListener(wanted != 0 ? this : null);
    }

    /** A flush (a prepare, a seek) on the main thread: the stream's clock starts at the player's position now. */
    void onStream(int g, double position) {
        mainGeneration = g;
        streamStart = position;
    }

    /** Frames of the stream {@code g}, their times since its flush. */
    void deliver(int g, ArrayList<AudioFeatureExtractor.Frame> frames, double flushPosition) {
        if (subscribedItem == 0 || frames.isEmpty()) {
            return;
        }
        if (g != mainGeneration) {
            // the stream's flush came before the tap was there: its start is not known; the frames are taken as heard
            // now (the audio track's buffer, a fraction of a second, is the error)
            mainGeneration = g;
            streamStart = Double.isNaN(flushPosition) ? Math.max(0, MediaController.getInstance().getAudioPlayerPosition()) / 1000.0 - frames.get(0).time : flushPosition;
        }
        for (int i = 0; i < frames.size(); ++i) {
            frames.get(i).time += streamStart;
        }
        live.append(frames);
        if (onAnalysis != null) {
            onAnalysis.run();
        }
    }

    /** This peer's track has an analysis at the player's position (the last step's). */
    public boolean hasAnalysis() {
        return isCovered;
    }

    /** This peer's track plays and its analysis covers the position (or a fresh subscription is catching up). */
    public boolean isPlayingAnalysed() {
        return isPlaying && (isCovered || SystemClock.uptimeMillis() < holdUntil);
    }

    /** Whether the clock should keep running for the music. */
    public boolean needsFrames() {
        return (isPlaying && subscribedItem != 0) || level > 0.001;
    }

    /** The live analysis's tempo (bpm), NaN before its first fit. */
    public double tempo() {
        return live.tempo();
    }

    public double level() {
        return level;
    }

    /**
     * The pulse this frame ({@code Music.pulse(at:)}, ProfileMusicPulseSource.swift:143-157): the level eases (τ 0.35 s)
     * to 1 while this peer's analysed track plays, to 0 otherwise; the analysis is sampled at the player's position.
     */
    public void step(double dt) {
        ProfileMusicPulse sample = null;
        if (subscribedItem != 0) {
            final long position = MediaController.getInstance().getAudioPlayerPosition();
            if (position >= 0) {
                sample = live.sample(position / 1000.0);
            }
        }
        isCovered = sample != null;
        final double target = isPlayingAnalysed() ? 1.0 : 0.0;
        level += (target - level) * (1.0 - Math.exp(-Math.min(Math.max(dt, 0.0), 0.1) / 0.35));
        if (level <= 0.001 || sample == null) {
            orbit.on = 0;
            orbit.beat = 0;
            orbit.bass = 0;
            orbit.energy = 0;
            orbit.recentSince = new double[0];
            orbit.recentAccent = new double[0];
            music = new ProfileMusicPulse();
            return;
        }
        orbit.on = level;
        orbit.beat = sample.beat;
        orbit.bass = sample.bass;
        orbit.energy = sample.energy;
        orbit.recentSince = new double[sample.recent.length];
        orbit.recentAccent = new double[sample.recent.length];
        for (int i = 0; i < sample.recent.length; ++i) {
            orbit.recentSince[i] = sample.recent[i].since;
            orbit.recentAccent[i] = sample.recent[i].accent;
        }
        music = sample;
    }

    /**
     * The music player's tee, installed once and for every player after (MediaController hands it to each): it counts the
     * samples since each flush always, so frames asked for mid-stream still have the stream's time; it extracts frames
     * only while a page listens.
     */
    static final class Tap implements VideoPlayer.AudioFeatureSink {

        private static Tap instance;

        static Tap get() {
            if (instance == null) {
                instance = new Tap();
                MediaController.getInstance().setAudioFeatureSink(instance);
            }
            return instance;
        }

        private final Handler main = new Handler(Looper.getMainLooper());
        private volatile ProfileMusicPulseSource listener;
        // the playback thread's
        private int sampleRate = 44100, channels = 2;
        private boolean isFloat;
        private long samples;
        private int generation;
        private AudioFeatureExtractor extractor;
        private ArrayList<AudioFeatureExtractor.Frame> batch = new ArrayList<>();
        // the main thread's: each flush's position
        private int flushGeneration = -1;
        private double flushPosition = Double.NaN;

        void setListener(ProfileMusicPulseSource source) {
            listener = source;
        }

        @Override
        public synchronized void onFlush(int sampleRateHz, int channelCount, int encoding) {
            sampleRate = sampleRateHz > 0 ? sampleRateHz : 44100;
            channels = Math.max(1, channelCount);
            isFloat = encoding == 4; // C.ENCODING_PCM_FLOAT
            samples = 0;
            extractor = null;
            batch = new ArrayList<>();
            final int g = ++generation;
            main.post(() -> {
                flushGeneration = g;
                flushPosition = Math.max(0, MediaController.getInstance().getAudioPlayerPosition()) / 1000.0;
                final ProfileMusicPulseSource l = listener;
                if (l != null) {
                    l.onStream(g, flushPosition);
                }
            });
        }

        @Override
        public synchronized void onBuffer(ByteBuffer buffer) {
            final int frameBytes = (isFloat ? 4 : 2) * channels;
            final long count = buffer.remaining() / frameBytes;
            if (listener == null) {
                extractor = null;
                batch = new ArrayList<>();
                samples += count;
                return;
            }
            if (extractor == null) {
                extractor = new AudioFeatureExtractor(sampleRate);
                extractor.reset((double) samples / sampleRate);
            }
            extractor.append(buffer, channels, isFloat, batch::add);
            samples += count;
            if (batch.size() >= 8) {
                final ArrayList<AudioFeatureExtractor.Frame> frames = batch;
                final int g = generation;
                batch = new ArrayList<>();
                main.post(() -> {
                    final ProfileMusicPulseSource l = listener;
                    if (l != null) {
                        l.deliver(g, frames, g == flushGeneration ? flushPosition : Double.NaN);
                    }
                });
            }
        }
    }
}
