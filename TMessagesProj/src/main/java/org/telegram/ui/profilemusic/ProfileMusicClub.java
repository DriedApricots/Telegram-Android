package org.telegram.ui.profilemusic;

/**
 * The music's dance and the night club (ProfileMusicClub.swift, F §2.7, §6.5): while this peer's analysed music plays,
 * the club channel goes to 1 (in over 0.9 s, out over 0.6 s); the page's say turns it into the groove (every profile:
 * the avatar's pulse, the drops' dance) and the night (a coloured profile only: the dim, the light pools, the neon).
 * Colours are {r, g, b} in 0…1.
 */
public final class ProfileMusicClub {

    private ProfileMusicClub() {
    }

    private static double ramp(double x, double a, double b) {
        return Math.min(1.0, Math.max(0.0, (x - a) / (b - a)));
    }

    private static double smooth(double x) {
        final double t = Math.min(1.0, Math.max(0.0, x));
        return t * t * (3.0 - 2.0 * t);
    }

    /** How long the club channel takes to come in or leave, no bounce (ProfileMusicClub.swift:9-11). */
    public static double clubDuration(boolean isOn) {
        return isOn ? 0.9 : 0.6;
    }

    /**
     * How much the music is "in force" (ProfileMusicClub.swift:13-21): the club channel, times the drops' {@code shown},
     * less as the photo expands (gone between 5 % and 60 %), and less as the page scrolls the drops in (gone at
     * {@code goneScroll}, from half of it).
     */
    public static double groove(double club, double shown, double expand, double scroll, double goneScroll) {
        final double photo = smooth(ramp(Math.min(Math.max(expand, 0.0), 1.0), 0.05, 0.6));
        final double scrolled = smooth(ramp(scroll, goneScroll * 0.5, goneScroll));
        return Math.max(0.0, club) * Math.min(Math.max(shown, 0.0), 1.0) * (1.0 - photo) * (1.0 - scrolled);
    }

    /** The night (ProfileMusicClub.swift:23-30): the groove on a coloured profile; a standard one is never dimmed. */
    public static double night(double groove, boolean colorful) {
        return colorful ? groove : 0.0;
    }

    /** A drop's inner light in the club: neon, {@code glow·(1 + 1.3·club) + 0.25·club} (ProfileMusicClub.swift:32-35). */
    public static double neonGlow(double glow, double night) {
        return glow * (1.0 + 1.3 * night) + 0.25 * night;
    }

    /** The avatar's scale on the beat (ProfileMusicClub.swift:37-44): 5 % of the ripple, times the groove. */
    public static double avatarPulseScale(double ripple, double groove, boolean reduceMotion) {
        if (reduceMotion || groove <= 0.001) {
            return 1.0;
        }
        return 1.0 + 0.05 * ripple * groove;
    }

    /** The music the club's light takes {beat, bass}; a steady dim under Reduce Motion (ProfileMusicClub.swift:46-53). */
    public static double[] clubMusic(double beat, double bass, boolean reduceMotion) {
        return reduceMotion ? new double[] { 0.0, 0.0 } : new double[] { beat, bass };
    }

    /** The beat's flash without gifts: the backdrop's centre, 30 % towards white (ProfileMusicClub.swift:55-61). */
    public static float[] flashFallback(float[] center) {
        if (center == null) {
            return new float[] { 1f, 1f, 1f };
        }
        return new float[] { center[0] + (1f - center[0]) * 0.3f, center[1] + (1f - center[1]) * 0.3f, center[2] + (1f - center[2]) * 0.3f };
    }

    /** The backdrop under the cards in the club: half dark at full night (ProfileMusicClub.swift:63-71). */
    public static float[] dimmed(float[] color, double night) {
        if (night <= 0.0) {
            return color;
        }
        final float k = (float) (1.0 - 0.5 * Math.min(night, 1.0));
        return new float[] { color[0] * k, color[1] * k, color[2] * k };
    }
}
