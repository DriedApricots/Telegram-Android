package org.telegram.ui.profilemusic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.os.Build;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;

/**
 * The night club's light (ProfileClubLightView.swift + ProfileClubLight.metal): a screen-sized pass over the backdrop and
 * under the gifts and the photo, drawn only while the club shows (Club.swift:20-26: a full-screen pass for nothing would
 * cost every frame). Android 13+ (AGSL); below it the club is the plain dim of {@link #drawFallback}.
 */
public final class ProfileClubLight {

    public static final int MAX_DROPS = 16;

    private static String code;
    private static boolean failed;

    private RuntimeShader shader;
    private final Paint paint = new Paint();
    private final Paint dimPaint = new Paint();

    /** This frame's light, set by the page. */
    public float club, beat, bass;
    public float avatarX, avatarY, avatarRadiusPt;
    public final float[] fallback = { 1f, 1f, 1f };
    public final float[] drops = new float[MAX_DROPS * 7];
    public int dropsCount;

    public boolean isVisible() {
        return club > 0.001f;
    }

    /** Over {@code left, top, right, bottom} of the canvas, whose coordinates the avatar and the drops are in. */
    public void draw(Canvas canvas, float left, float top, float right, float bottom) {
        if (!isVisible() || right <= left || bottom <= top) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated() && ensureShader()) {
            shader.setFloatUniform("density", AndroidUtilities.density);
            shader.setFloatUniform("avatar", avatarX, avatarY, avatarRadiusPt);
            shader.setFloatUniform("club", club);
            shader.setFloatUniform("beat", beat);
            shader.setFloatUniform("bass", bass);
            shader.setFloatUniform("fallback", fallback[0], fallback[1], fallback[2]);
            shader.setFloatUniform("drops", drops);
            shader.setFloatUniform("count", dropsCount);
            canvas.drawRect(left, top, right, bottom, paint);
        } else {
            drawFallback(canvas, left, top, right, bottom);
        }
    }

    /** Without AGSL: the dim alone, {@code club · (0.5 − 0.14 · bass)}. */
    private void drawFallback(Canvas canvas, float left, float top, float right, float bottom) {
        dimPaint.setColor(0xFF000000);
        dimPaint.setAlpha(Math.round(255 * Math.max(0f, Math.min(1f, club * (0.5f - 0.14f * bass)))));
        canvas.drawRect(left, top, right, bottom, dimPaint);
    }

    private boolean ensureShader() {
        if (shader != null) {
            return true;
        }
        if (failed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        try {
            if (code == null) {
                code = AndroidUtilities.readRes(R.raw.profile_club_light);
            }
            shader = new RuntimeShader(code);
            paint.setShader(shader);
            return true;
        } catch (Exception e) {
            FileLog.e(e);
            failed = true;
            return false;
        }
    }

    /** Compiles the shader once (the debug self-check's log). */
    public static boolean selfCheck() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        return new ProfileClubLight().ensureShader();
    }
}
