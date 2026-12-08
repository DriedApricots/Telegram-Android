package org.telegram.ui.profilemusic;

/**
 * The music at an instant, ported from Telegram-iOS Profile v2 (ProfileMusicAnalysis.swift:4-28, the prototype's
 * {@code Music.Pulse}). Plain Java, no Android: the JVM self-check runs it.
 */
public final class ProfileMusicPulse {

    public static final class Hit {
        /** Seconds since the beat. */
        public final double since;
        public final double accent;

        public Hit(double since, double accent) {
            this.since = since;
            this.accent = accent;
        }
    }

    /** The beat's push: a soft 80 ms rise, a 0.28 s decay, the last beat's tail under the next. */
    public double beat;
    /** A smooth step through the beat, zero at its ends, peaking in its first third. */
    public double surge;
    public double bass;
    public double energy;
    /** Seconds since the last beat, and its strength. */
    public double since = 100.0;
    public double accent;
    /** The beat grid's place: the beat's number plus the share of it gone. */
    public double step;
    /** The last beats, the latest first. */
    public Hit[] recent = new Hit[0];
}
