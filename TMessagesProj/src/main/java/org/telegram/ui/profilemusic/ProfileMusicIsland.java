package org.telegram.ui.profilemusic;

import java.util.Locale;

/** The music island's numbers and decisions (ProfileMusicIsland.swift, F §2.7, spec §2.8; Music.swift:506-549). */
public final class ProfileMusicIsland {

    private ProfileMusicIsland() {
    }

    public static final float HEIGHT = 24f;
    /** Its top below the status's centre. */
    public static final float BELOW_STATUS = 27f;
    /** How far it pushes the buttons and the cards down. */
    public static final float PUSH = 40f;
    /** Side insets (the design's 24 looked empty, Music.swift:521-523). */
    public static final float INSET = 14f;
    /** The bars' frame and the gap after it. */
    public static final float BARS_WIDTH = 8f;
    public static final float BARS_GAP = 8f;
    public static final float FONT_SIZE = 12f;

    /** The global music player as this page sees it. */
    public static final class Session {
        /** The player plays this peer's saved music. */
        public boolean isThisPeer;
        public boolean isPlaying;
        /** Seconds. */
        public double position, duration;
        /** The playing track's file id, 0 for none. */
        public long playingId;

        public Session(boolean isThisPeer, boolean isPlaying, double position, double duration, long playingId) {
            this.isThisPeer = isThisPeer;
            this.isPlaying = isPlaying;
            this.position = position;
            this.duration = duration;
            this.playingId = playingId;
        }
    }

    public static final int TAP_TOGGLE = 0, TAP_START = 1, TAP_NONE = 2;

    /**
     * The island's tap (ProfileMusicIsland.swift:48-56): play or pause this peer's music; anything else playing (or
     * nothing) starts it; a tap right after a scrub was the scrub's end.
     */
    public static int tapAction(Session session, boolean justScrubbed) {
        if (justScrubbed) {
            return TAP_NONE;
        }
        if (session != null && session.isThisPeer) {
            return TAP_TOGGLE;
        }
        return TAP_START;
    }

    /** The position now, as a fraction of the track (ProfileMusicIsland.swift:58-72). */
    public static double fraction(double timestamp, boolean isPlaying, double generationTimestamp, double baseRate, double duration, double now) {
        if (!(duration > 0.0) || Double.isInfinite(duration)) {
            return 0.0;
        }
        double position = timestamp;
        if (isPlaying) {
            position += (now - generationTimestamp) * baseRate;
        }
        if (Double.isNaN(position) || Double.isInfinite(position)) {
            return 0.0;
        }
        return Math.min(Math.max(position / duration, 0.0), 1.0);
    }

    /** The island's accessibility value: "m:ss"; null without a finite duration (ProfileMusicIsland.swift:74-81). */
    public static String positionText(double fraction, double duration) {
        if (!(duration > 0.0) || Double.isInfinite(duration) || Double.isNaN(fraction) || Double.isInfinite(fraction)) {
            return null;
        }
        final int seconds = (int) (Math.min(Math.max(fraction, 0.0), 1.0) * duration);
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    /** The scrub: a drag across the island's width runs through the whole duration (ProfileMusicIsland.swift:83-87). */
    public static double seek(double startFraction, double translation, double islandWidth, double duration) {
        final double fraction = islandWidth > 0.0 ? startFraction + translation / islandWidth : startFraction;
        return Math.min(Math.max(fraction, 0.0), 1.0) * Math.max(duration, 0.0);
    }

    /**
     * The three bars' heights (ProfileMusicIsland.swift:89-103, Music.swift:705-715): the ▶ glyph (12, 8, 4) while not
     * playing; playing, the bass, the beat with a little energy, and the energy on the beat's step; within 2…12 pt.
     */
    public static void barTargets(boolean isPlaying, double bass, double beat, double energy, double step, float[] out) {
        if (!isPlaying) {
            out[0] = 12f;
            out[1] = 8f;
            out[2] = 4f;
            return;
        }
        out[0] = (float) Math.min(Math.max(4.0 + 8.0 * bass, 2.0), 12.0);
        out[1] = (float) Math.min(Math.max(4.0 + 8.0 * Math.min(0.35 * energy + 0.8 * beat, 1.0), 2.0), 12.0);
        out[2] = (float) Math.min(Math.max(4.0 + 8.0 * energy * (0.55 + 0.45 * Math.sin(Math.PI * step)), 2.0), 12.0);
    }

    /** Whether a new session changes the island's look (ProfileMusicIsland.swift:105-115). */
    public static boolean needsRelayout(Session old, Session now) {
        final boolean a = old != null && old.isThisPeer, b = now != null && now.isThisPeer;
        if (a != b) {
            return true;
        }
        if (!a) {
            return false;
        }
        return old.isPlaying != now.isPlaying || old.playingId != now.playingId;
    }

    /**
     * The track a profile's music strip shows (PeerInfoProfileMusic.swift): the first of the saved-music list; while that
     * list has not answered, the full user's track; a list that answered empty shows none.
     */
    public static <T> T profileMusic(java.util.List<T> files, boolean listAnswered, boolean isLoading, T fullUserMusic) {
        if (!listAnswered) {
            return fullUserMusic;
        }
        if (files != null && !files.isEmpty()) {
            return files.get(0);
        }
        return isLoading ? fullUserMusic : null;
    }
}
