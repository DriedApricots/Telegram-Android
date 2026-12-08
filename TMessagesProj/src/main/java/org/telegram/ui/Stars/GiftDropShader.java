package org.telegram.ui.Stars;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;

/**
 * A gift's glass drop around the profile's avatar (AGSL, Android 13+), ported from Telegram-iOS Profile v2
 * (ProfileGiftDrop.metal, ProfileGiftDropView.swift): the body under the gift's sticker and the front over it, two paints
 * of one shader, drawn at the drop's surface's size (iOS profileGiftDropSurface) and scaled to the drop's; the lens over
 * a capture of what is behind it.
 */
@RequiresApi(api = Build.VERSION_CODES.TIRAMISU)
public final class GiftDropShader {

    private static final String MARKER = "// ---- body and front ----";
    private static String code, lensCode;
    private static boolean lensFailed;
    private static BitmapShader emptyIcon;

    /** iOS profileGiftLensStrength: 3.5 times the demo's curve; the middle's magnification at most 0.7 (ProfileGiftOrbits.swift:96-112). */
    /** The backdrop's blur under the lens, dp (iOS 0.5 pt). */
    public static final float LENS_BLUR_DP = 1f;

    public static final float LENS_MAGNIFICATION = Math.min(0.34f * 3.5f, 0.7f), LENS_RIM_PULL = 0.42f * 3.5f;

    public final RuntimeShader body, front;
    public final Paint bodyPaint, frontPaint;
    /** The surface's radius (px): the shader draws at it. */
    public final float surfaceRadius;
    /** How far the body's halo reaches past the radius, in surface px. */
    public final float haloReach;
    private boolean hasIcon;

    private GiftDropShader(RuntimeShader body, RuntimeShader front, float surfaceRadius, float haloReach) {
        this.body = body;
        this.front = front;
        this.surfaceRadius = surfaceRadius;
        this.haloReach = haloReach;
        bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bodyPaint.setShader(body);
        frontPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        frontPaint.setShader(front);
    }

    /** The drop of the given surface radius (px) in the gift's colour, or null when the shader fails to compile. */
    @Nullable
    public static GiftDropShader create(int color, float radius) {
        try {
            if (code == null) {
                code = AndroidUtilities.readRes(R.raw.gift_drop);
            }
            if (emptyIcon == null) {
                emptyIcon = new BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            final float density = AndroidUtilities.density;
            final RuntimeShader body = new RuntimeShader(code);
            final RuntimeShader front = new RuntimeShader(code);
            final float[] noStars = new float[ProfileGiftSparkles.MAX * 8];
            for (RuntimeShader s : new RuntimeShader[] { body, front }) {
                s.setFloatUniform("radius", radius);
                s.setFloatUniform("density", density);
                s.setFloatUniform("pixel", 1f);
                s.setFloatUniform("time", 0f);
                s.setFloatUniform("flow", 0f);
                s.setFloatUniform("wobble", 1.05f);
                s.setColorUniform("tint", color);
                s.setFloatUniform("dim", 0f);
                s.setFloatUniform("fill", 1f);
                s.setFloatUniform("glow", 0f);
                s.setFloatUniform("pull", 0f, 0f);
                s.setFloatUniform("squash", 0f, 0f);
                s.setFloatUniform("stars", noStars);
                s.setFloatUniform("starCount", 0f);
                s.setFloatUniform("hasIcon", 0f);
                s.setFloatUniform("levelScale", 1f);
                s.setInputShader("icon", emptyIcon);
            }
            body.setFloatUniform("layer", 0f);
            front.setFloatUniform("layer", 1f);
            final float haloWidth = Math.max(2f, Math.min(4.5f, radius / density * 0.12f)) * density;
            return new GiftDropShader(body, front, radius, haloWidth * 5f);
        } catch (Exception e) {
            FileLog.e(e);
            android.util.Log.e("GiftDrops", "shader", e);
            return null;
        }
    }

    /** The pattern's atlas for the stars (ProfileGiftSymbolAtlas), once it is ready. */
    public void setIcon(Bitmap atlas) {
        if (hasIcon || atlas == null) {
            return;
        }
        hasIcon = true;
        final BitmapShader shader = new BitmapShader(atlas, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        for (RuntimeShader s : new RuntimeShader[] { body, front }) {
            s.setInputShader("icon", shader);
            s.setFloatUniform("hasIcon", 1f);
        }
    }

    public boolean hasIcon() {
        return hasIcon;
    }

    /** This frame's stars (ProfileGiftSparkles.packed, in surface px) and how many numbers are used. */
    public void setStars(float[] stars, int count) {
        for (RuntimeShader s : new RuntimeShader[] { body, front }) {
            s.setFloatUniform("stars", stars);
            s.setFloatUniform("starCount", count);
        }
    }

    /** The liquid lagging its motion (surface px, on its rubber band) and a neighbour's dent (radii). */
    public void setPull(float pullX, float pullY, float squashX, float squashY) {
        for (RuntimeShader s : new RuntimeShader[] { body, front }) {
            s.setFloatUniform("pull", pullX, pullY);
            s.setFloatUniform("squash", squashX, squashY);
        }
        if (lens != null) {
            lens.setFloatUniform("pull", pullX, pullY);
            lens.setFloatUniform("squash", squashX, squashY);
        }
    }

    /**
     * This frame's liquid (ProfileGiftOrbitsView.swift:960-973): the time, the flow's phase, the edge's wobble, the shade
     * behind the avatar, the haze's fill, the glow; {@code scale}: the drop on screen over its surface.
     */
    public void update(float time, float flow, float wobble, float dim, float fill, float glow, float scale) {
        for (RuntimeShader s : new RuntimeShader[] { body, front }) {
            s.setFloatUniform("time", time);
            s.setFloatUniform("flow", flow);
            s.setFloatUniform("wobble", wobble);
            s.setFloatUniform("dim", dim);
            s.setFloatUniform("fill", fill);
            s.setFloatUniform("glow", glow);
            s.setFloatUniform("pixel", 1f / Math.max(scale, 0.01f));
            s.setFloatUniform("levelScale", scale);
        }
    }

    private RuntimeShader lens;

    /**
     * The lens (iOS slice 8d, profileGiftLensMapFragment) over {@code node}, whose content is the backdrop: the drop at
     * (cx, cy) of the node's pixels, {@code scale} times its surface. False when the lens shader does not compile (then
     * there is none, the drop is drawn over the backdrop as before).
     */
    public boolean applyLens(RenderNode node, float cx, float cy, float scale, float time, float flow, float wobble) {
        if (lens == null) {
            if (lensFailed) {
                return false;
            }
            try {
                if (lensCode == null) {
                    final String shared = code.substring(0, code.indexOf(MARKER));
                    lensCode = shared + AndroidUtilities.readRes(R.raw.gift_drop_lens);
                }
                lens = new RuntimeShader(lensCode);
                lens.setFloatUniform("radius", surfaceRadius);
                lens.setFloatUniform("density", AndroidUtilities.density);
                lens.setFloatUniform("pixel", 1f);
                lens.setFloatUniform("magnification", LENS_MAGNIFICATION);
                lens.setFloatUniform("rimPull", LENS_RIM_PULL);
                lens.setFloatUniform("pull", 0f, 0f);
                lens.setFloatUniform("squash", 0f, 0f);
            } catch (Exception e) {
                FileLog.e(e);
            android.util.Log.e("GiftDrops", "shader", e);
                lensFailed = true;
                lens = null;
                return false;
            }
        }
        lens.setFloatUniform("center", cx, cy);
        lens.setFloatUniform("scale", scale);
        lens.setFloatUniform("time", time);
        lens.setFloatUniform("flow", flow);
        lens.setFloatUniform("wobble", wobble);
        // an effect keeps the uniforms it was made with
        // iOS softens the backdrop through the glass with a light blur (inputRadius 0.5 pt, ProfileGiftDropLayers.swift:293-297);
        // a little stronger here, as the user asked
        final float blur = LENS_BLUR_DP * AndroidUtilities.density;
        node.setRenderEffect(RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(lens, "img"),
            RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP)
        ));
        return true;
    }

    /** The displacement's reach past the drop (iOS profileGiftLensAmount): the backdrop is captured that far around it. */
    public static float lensAmount(float radius) {
        return radius * (LENS_RIM_PULL + 0.02f) * 1.1f;
    }
}
