package org.telegram.ui.profilemusic;

import android.graphics.Canvas;
import android.view.Choreographer;

import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.Stars.ProfileGiftOrbit;
import org.telegram.ui.Stars.ProfileGiftsView;

/**
 * The profile's music (Profile v2, slices 8b and 8c), ported from Telegram-iOS: the music handler's session
 * (ProfileMusicHandler.swift: this peer's saved music in the global player) and the page core's ticker
 * (ProfilePageCore+Music.swift: the pulse, the club channel, the groove and the night, the avatar's beat, the drops' dance
 * and neon, the club's light). One ticker on the frame clock; it never relayouts the page.
 */
public final class ProfileMusicController implements NotificationCenter.NotificationCenterDelegate {

    /** What the page gives the music. */
    public interface Host {
        long getDialogId();

        /** A coloured profile: only it goes night club (ruling 1). */
        boolean isColorful();

        /** The backdrop's centre colour {r, g, b} 0…1, null on a standard profile. */
        float[] getBackdropCenter();

        /** The photo's expansion, 0…1. */
        float getExpand();

        /** Edit mode, search, selection: the club fades over 0.2 s. */
        boolean isMusicHidden();

        /** The avatar is the expanded photo's (iOS's loan): it does not beat. */
        boolean isAvatarLent();

        ProfileGiftsView getGifts();

        /** Where the gifts view is in the club's canvas (the page's background), px. */
        void getGiftsOffset(float[] out);

        void setAvatarBeat(float scale);

        /** The club's canvases (the page's background and the header) draw again. */
        void invalidateClub();

        /** This peer's session changed (the island's look). */
        void onMusicSessionChanged();

        boolean isReduceMotion();
    }

    private final int account;
    private final Host host;
    public final ProfileMusicPulseSource pulse = new ProfileMusicPulseSource();
    public final ProfileClubLight clubLight = new ProfileClubLight();

    private ProfileMusicIsland.Session session;
    private boolean pageVisible = true;
    private boolean released;

    // the club channel's spring (no bounce), the page's say, the groove and the night
    private double club, clubVelocity;
    private double musicShown;
    private double groove, night;
    private final ProfileGiftOrbit.Pulse orbitPulse = new ProfileGiftOrbit.Pulse();
    private final float[] giftsOffset = new float[2];
    private final float[] avatar = new float[3];

    private static boolean checkedShader;
    private boolean wasCovered;
    private boolean ticking;
    private long lastFrameNanos;
    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            final double dt = lastFrameNanos == 0 ? 0.0 : (frameTimeNanos - lastFrameNanos) / 1e9;
            lastFrameNanos = frameTimeNanos;
            if (released) {
                ticking = false;
                return;
            }
            if (stepMusic(dt)) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                ticking = false;
                lastFrameNanos = 0;
            }
        }
    };

    public ProfileMusicController(int account, Host host) {
        this.account = account;
        this.host = host;
        pulse.onAnalysis = this::wakeTicker;
        if (!checkedShader) {
            checkedShader = true;
            android.util.Log.d("ProfileMusic", "club shader=" + ProfileClubLight.selfCheck());
        }
        final NotificationCenter nc = NotificationCenter.getInstance(account);
        nc.addObserver(this, NotificationCenter.messagePlayingDidStart);
        nc.addObserver(this, NotificationCenter.messagePlayingPlayStateChanged);
        nc.addObserver(this, NotificationCenter.messagePlayingDidReset);
        nc.addObserver(this, NotificationCenter.messagePlayingDidSeek);
        updateSession();
    }

    public void release() {
        released = true;
        final NotificationCenter nc = NotificationCenter.getInstance(account);
        nc.removeObserver(this, NotificationCenter.messagePlayingDidStart);
        nc.removeObserver(this, NotificationCenter.messagePlayingPlayStateChanged);
        nc.removeObserver(this, NotificationCenter.messagePlayingDidReset);
        nc.removeObserver(this, NotificationCenter.messagePlayingDidSeek);
        pulse.release();
        host.setAvatarBeat(1f);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        updateSession();
    }

    /** The page on screen and the app active (iOS: the page's visibility and the app's state): only then the frames. */
    public void setPageVisible(boolean visible) {
        pageVisible = visible;
        pulse.setActive(visible);
        if (visible) {
            wakeTicker();
        }
    }

    // ---- the session (ProfileMusicHandler.swift) ----

    /** The global player as this page sees it; null when nothing plays. */
    public ProfileMusicIsland.Session getSession() {
        return session;
    }

    /** The playing message when it is this peer's saved music, else null. */
    public MessageObject getThisPeerMessage() {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        final MessagesController.SavedMusicList list = mc.currentSavedMusicList;
        if (playing == null || list == null || list.currentAccount != account || list.dialogId != host.getDialogId()) {
            return null;
        }
        for (int i = 0; i < list.list.size(); ++i) {
            if (mc.isPlayingMessage(list.list.get(i))) {
                return playing;
            }
        }
        return null;
    }

    public void updateSession() {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        final ProfileMusicIsland.Session old = session;
        if (playing == null) {
            session = null;
        } else {
            final MessageObject mine = getThisPeerMessage();
            final long id = playing.getDocument() != null ? playing.getDocument().id : playing.getId();
            session = new ProfileMusicIsland.Session(mine != null, !mc.isMessagePaused(), playing.audioProgressSec, playing.getDuration(), id);
        }
        final boolean isThisPeer = session != null && session.isThisPeer;
        pulse.update(isThisPeer ? session.playingId : 0, isThisPeer && session.isPlaying);
        if (ProfileMusicIsland.needsRelayout(old, session) || old == null != (session == null)) {
            host.onMusicSessionChanged();
        }
        wakeTicker();
    }

    // ---- the ticker (ProfilePageCore+Music.swift:53-100) ----

    private boolean musicNeedsFrames() {
        if (!pageVisible || released) {
            return false;
        }
        final double target = pulse.isPlayingAnalysed() ? 1.0 : 0.0;
        return pulse.needsFrames() || Math.abs(club - target) > 0.001 || Math.abs(clubVelocity) > 0.001 || Math.abs(musicShown - (host.isMusicHidden() ? 0 : 1)) > 0.001 && club > 0.001;
    }

    public void wakeTicker() {
        if (ticking || !musicNeedsFrames()) {
            return;
        }
        ticking = true;
        lastFrameNanos = 0;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private boolean stepMusic(double dt) {
        // the island's session's position and play state move without notifications in between
        final MediaController mc = MediaController.getInstance();
        if (session != null && session.isThisPeer && session.isPlaying == mc.isMessagePaused()) {
            updateSession();
        }
        pulse.step(dt);
        if (pulse.hasAnalysis() != wasCovered) {
            wasCovered = pulse.hasAnalysis();
            android.util.Log.d("ProfileMusic", "analysis covers the position: " + wasCovered + (wasCovered ? " tempo=" + Math.round(pulse.tempo()) : ""));
        }
        final boolean isOn = pulse.isPlayingAnalysed();
        final double target = isOn ? 1.0 : 0.0;
        final double omega = 2.0 * Math.PI / ProfileMusicClub.clubDuration(isOn);
        final double step = Math.min(Math.max(dt, 0.0), 0.05); // ProfileMotion.maximumStep
        clubVelocity += (omega * omega * (target - club) - 2.0 * omega * clubVelocity) * step;
        club += clubVelocity * step;
        if (Math.abs(club - target) < 0.001 && Math.abs(clubVelocity) < 0.001) {
            club = target;
            clubVelocity = 0.0;
        }
        applyMusicDance(dt);
        return musicNeedsFrames();
    }

    /** The dance this frame (ProfilePageCore+Music.swift:102-190): the avatar's beat, the drops' neon, the club's light. */
    private void applyMusicDance(double dt) {
        final boolean lent = host.isAvatarLent();
        // Edit mode, search, selection and a loan fade the club over 0.2 s; the avatar stops beating at once.
        final double shownTarget = host.isMusicHidden() || lent ? 0.0 : 1.0;
        final double fade = Math.min(Math.max(dt, 0.0), 0.1) / 0.2;
        musicShown = musicShown < shownTarget ? Math.min(shownTarget, musicShown + fade) : Math.max(shownTarget, musicShown - fade);
        final ProfileGiftsView gifts = host.getGifts();
        final double suction = gifts != null ? gifts.getSuction() : 0.0;
        groove = ProfileMusicClub.groove(club, musicShown, host.getExpand(), suction, ProfileGiftsView.MUSIC_GONE_SUCTION);
        final boolean colorful = host.isColorful();
        night = ProfileMusicClub.night(groove, colorful);
        final boolean reduceMotion = host.isReduceMotion();

        host.setAvatarBeat(lent ? 1f : (float) ProfileMusicClub.avatarPulseScale(pulse.orbit.ripple(0.0), groove, reduceMotion));

        // The formation dances to this peer's music, as much as the groove (none under Reduce Motion: spec §7;
        // ProfilePageCore+Pass.swift:197-204).
        if (gifts != null) {
            if (reduceMotion) {
                gifts.setMusic(ProfileGiftOrbit.SILENCE, (float) night);
            } else {
                orbitPulse.on = pulse.orbit.on * groove;
                orbitPulse.beat = pulse.orbit.beat;
                orbitPulse.bass = pulse.orbit.bass;
                orbitPulse.energy = pulse.orbit.energy;
                orbitPulse.recentSince = pulse.orbit.recentSince;
                orbitPulse.recentAccent = pulse.orbit.recentAccent;
                gifts.setMusic(orbitPulse, (float) night);
            }
        }

        // The club's light: the drops' pools, the flash behind the avatar (ProfilePageCore+Music.swift:128-170).
        final boolean wasVisible = clubLight.isVisible();
        clubLight.club = (float) night;
        if (night > 0.001) {
            if (gifts != null) {
                host.getGiftsOffset(giftsOffset);
                clubLight.dropsCount = gifts.getClubLights(clubLight.drops, giftsOffset[0], giftsOffset[1]);
                if (!lent) {
                    gifts.getAvatarCircle(avatar);
                    clubLight.avatarX = avatar[0] + giftsOffset[0];
                    clubLight.avatarY = avatar[1] + giftsOffset[1];
                    clubLight.avatarRadiusPt = avatar[2] / org.telegram.messenger.AndroidUtilities.density;
                }
            } else {
                clubLight.dropsCount = 0;
            }
            // `pulse.on` scales the beat and the bass (Club.swift:52-53): the flash eases in with the music.
            final double[] music = ProfileMusicClub.clubMusic(pulse.orbit.on * pulse.orbit.beat, pulse.orbit.on * pulse.orbit.bass, reduceMotion);
            clubLight.beat = (float) music[0];
            clubLight.bass = (float) music[1];
            final float[] f = ProfileMusicClub.flashFallback(colorful ? host.getBackdropCenter() : null);
            System.arraycopy(f, 0, clubLight.fallback, 0, 3);
        }
        if (night > 0.001 || wasVisible) {
            host.invalidateClub();
        }
    }

    /** Reduce Motion: the system's animations off, or Telegram's own particles (as the gifts' drops read it). */
    public static boolean isReduceMotion(android.content.Context context) {
        try {
            if (android.provider.Settings.Global.getFloat(context.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) {
                return true;
            }
        } catch (Exception ignore) {
        }
        return !org.telegram.messenger.LiteMode.isEnabled(org.telegram.messenger.LiteMode.FLAG_PARTICLES);
    }

    public double getGroove() {
        return groove;
    }

    /** How much the profile is in the night club (the cards dim with it, ProfileMusicClub.swift:63-71). */
    public double getNight() {
        return night;
    }

    /** The club's light over the backdrop, in the canvas the gifts' offset is in. */
    public void drawClub(Canvas canvas, float left, float top, float right, float bottom) {
        clubLight.draw(canvas, left, top, right, bottom);
    }
}
