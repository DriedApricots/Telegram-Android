package org.telegram.ui.Components;

import android.graphics.Path;
import android.graphics.RectF;

/**
 * The avatar drawn into the camera's cutout as on Telegram-iOS Profile v2's island (no blur, no metaballs): the
 * scroll's curves (ProfileModel/Sources/ProfileCollapse.swift) and the black outline of the island and its neck
 * (ProfileModel/Sources/ProfileSuctionShape.swift). Lengths in px; the iOS point constants are scaled by the density.
 */
public final class ProfileSuction {

    private ProfileSuction() {
    }

    /** The avatar is drawn in from the first point of scroll to 135 (ProfileCollapse.swift:34-35). */
    public static final float SUCTION_END_DP = 135f;
    /** The circle's radius falls as (1 − p)^0.85 (ProfileCollapse.swift:37). */
    public static final float RADIUS_EXPONENT = 0.85f;
    /** The overlay fades in over these scrolls (ProfileCollapse.swift:39-40). */
    public static final float FADE_IN_START_DP = 0.5f, FADE_IN_END_DP = 8f;
    /** Without a cutout, the stand-in pill's width (ProfileCollapse.swift:68). */
    public static final float PILL_WIDTH_DP = 126f;
    /** The island's shade under its bottom (ProfileSuctionView.swift:63-64). */
    public static final float SHADE_DP = 36f;
    /** `1 − smoothstep(0, 36, d)` at d = 0, 9, 18, 27, 36 (ProfileSuctionView.swift:15). */
    public static final float[] SHADE_FALLOFF = { 1f, 0.84375f, 0.5f, 0.15625f, 0f };

    public static float ramp(float x, float a, float b) {
        return Math.min(1f, Math.max(0f, (x - a) / (b - a)));
    }

    public static float smooth(float x) {
        final float t = Math.min(1f, Math.max(0f, x));
        return t * t * (3f - 2f * t);
    }

    public static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** The scroll's shading at `suction` (ProfileCollapse.swift:216-219): {darkening, islandShade, softCopyAlpha}. */
    public static void shading(float suction, float[] out) {
        out[0] = smooth(ramp(suction, 0.35f, 0.95f));
        out[1] = smooth(ramp(suction, 0f, 0.3f));
        out[2] = smooth(ramp(suction, 0.2f, 0.7f));
    }

    /** The overlay's own alpha (ProfileCollapse.swift:208): `scrollDp` the page's scroll in dp. */
    public static float overlayAlpha(float scrollDp, float suction) {
        return smooth(ramp(scrollDp, FADE_IN_START_DP, FADE_IN_END_DP)) * (1f - smooth(ramp(suction, 0.96f, 1f)));
    }

    /**
     * The neck over suction: {suction, islandSpread, avatarAngle, islandHandle, avatarHandle}, interpolated linearly
     * (ProfileSuctionShape.swift:39-58, fitted on iOS to the shader the paths replaced).
     */
    private static final float[][] NECK = {
        { 0.0f, 0f, 0f, 0f, 0f },
        { 0.298f, 0f, 0f, 0f, 0f },
        { 0.299f, 0.699f, 0.525f, 0.925f, 0.600f },
        { 0.304f, 0.703f, 0.551f, 0.725f, 0.575f },
        { 0.309f, 0.707f, 0.576f, 0.650f, 0.525f },
        { 0.319f, 0.739f, 0.623f, 0.450f, 0.600f },
        { 0.35f, 0.977f, 0.747f, 0.350f, 0.725f },
        { 0.4f, 1.218f, 0.892f, 0.425f, 0.700f },
        { 0.45f, 1.357f, 1.008f, 0.450f, 0.675f },
        { 0.5f, 1.442f, 1.134f, 0.425f, 0.650f },
        { 0.55f, 1.511f, 1.274f, 0.400f, 0.625f },
        { 0.6f, 1.683f, 1.434f, 0.425f, 0.675f },
        { 0.65f, 1.844f, 1.627f, 0.500f, 0.775f },
        { 0.7f, 1.994f, 1.877f, 0.575f, 0.950f },
        { 0.75f, 2.076f, 2.160f, 0.825f, 1.225f },
        { 0.8f, 2.117f, 2.478f, 0.975f, 1.100f },
        { 0.85f, 2.173f, 3.142f, 1.200f, 1.075f },
        { 1.0f, 2.173f, 3.142f, 1.200f, 1.075f },
    };

    /** The table at `suction` (ProfileSuctionShape.swift:62-79): out = {islandSpread, avatarAngle, islandHandle, avatarHandle}. */
    public static void neck(float suction, float[] out) {
        final float s = Math.max(0f, Math.min(1f, suction));
        int upper = -1;
        for (int i = 0; i < NECK.length; ++i) {
            if (NECK[i][0] >= s) {
                upper = i;
                break;
            }
        }
        if (upper < 0) {
            System.arraycopy(NECK[NECK.length - 1], 1, out, 0, 4);
            return;
        }
        if (upper == 0) {
            System.arraycopy(NECK[0], 1, out, 0, 4);
            return;
        }
        final float[] lo = NECK[upper - 1], hi = NECK[upper];
        final float t = (s - lo[0]) / Math.max(0.0001f, hi[0] - lo[0]);
        for (int k = 0; k < 4; ++k) {
            out[k] = lo[k + 1] + (hi[k + 1] - lo[k + 1]) * t;
        }
    }

    private static final RectF oval = new RectF();

    private static void arc(Path p, float cx, float cy, float c, float start, float sweep) {
        if (c <= 0f) {
            p.lineTo(cx, cy);
            return;
        }
        oval.set(cx - c, cy - c, cx + c, cy + c);
        p.arcTo(oval, start, sweep, false);
    }

    /** A rounded rect, clockwise from the top edge, the same elements for any corner (ProfileSuctionShape.swift:105-118). */
    public static void addRoundedRect(Path p, float l, float t, float r, float b, float corner) {
        final float c = Math.max(0f, Math.min(corner, Math.min((r - l) / 2f, (b - t) / 2f)));
        p.moveTo(l + c, t);
        p.lineTo(r - c, t);
        arc(p, r - c, t + c, c, -90f, 90f);
        p.lineTo(r, b - c);
        arc(p, r - c, b - c, c, 0f, 90f);
        p.lineTo(l + c, b);
        arc(p, l + c, b - c, c, 90f, 90f);
        p.lineTo(l, t + c);
        arc(p, l + c, t + c, c, 180f, 90f);
        p.close();
    }

    private static final float[] foot = new float[6];

    /**
     * The suck-in's outlines (ProfileSuctionShape.swift:126-196), in px: `black` the island's capsule and the neck,
     * `avatarExact` the avatar's shape (the black stops at it), `avatarOutset` the avatar grown by half a pixel (the
     * darkening's mask). `islandCornerRadius` < 0: a capsule. `pt` = px per point.
     */
    public static void paths(RectF cutout, float islandCornerRadius, float cx, float cy, float radius, float avatarCorner, float[] neck, float pt, Path black, Path avatarExact, Path avatarOutset) {
        final float r = Math.max(0f, radius);
        black.rewind();
        avatarExact.rewind();
        avatarOutset.rewind();

        float il = cutout.left, it = cutout.top, ir = cutout.right, ib = cutout.bottom;
        if (islandCornerRadius >= 0f && islandCornerRadius * 2f > cutout.height()) {
            final float height = Math.min(islandCornerRadius, cutout.width() / 2f) * 2f;
            it = ib - height;
        }
        final float iw = ir - il, ih = ib - it;
        final float imx = (il + ir) / 2f, imy = (it + ib) / 2f;
        final float corner = Math.min(iw, ih) / 2f;
        addRoundedRect(black, il, it, ir, ib, corner);

        final float halfStraight = Math.max(0f, iw / 2f - corner);
        final float x0 = Math.max(imx - halfStraight, Math.min(imx + halfStraight, cx));
        // iOS's table is fitted to a 37 pt tall island and an avatar ~1.9 times its half height at the joint. A phone's
        // camera hole is far smaller: the bridge kept at the avatar's size bulged into a second ball under it. Its
        // width at the island and its handles are scaled down to the island's size (an Android adaptation).
        final float fit = Math.min(1f, 1.9f * corner / Math.max(0.0001f, r));
        final float spread = Math.max(0f, neck[0] * r * fit);

        footAt(spread, -1f, x0, imx, imy, ib, halfStraight, corner, pt);
        final float lpx = foot[0], lpy = foot[1], lix = foot[2], liy = foot[3], linx = foot[4], liny = foot[5];
        footAt(spread, 1f, x0, imx, imy, ib, halfStraight, corner, pt);
        final float rpx = foot[0], rpy = foot[1], rix = foot[2], riy = foot[3], rinx = foot[4], riny = foot[5];

        final float sinA = (float) Math.sin(neck[1]);
        final float cosA = (float) Math.cos(neck[1]);
        final float floorY = ib - 1f * pt;
        final float meetY = cy - r * cosA;
        final float handleScale = Math.max(0f, Math.min(1f, (meetY - floorY) / (2f * pt)));
        final float attachY = Math.max(floorY, meetY);
        final float p2x = cx - r * sinA, p3x = cx + r * sinA;
        final float islandHandle = neck[2] * r * fit * handleScale;
        final float avatarHandle = neck[3] * r * handleScale;

        black.moveTo(lpx, lpy);
        black.lineTo(linx, liny);
        black.lineTo(rinx, riny);
        black.lineTo(rpx, rpy);
        black.cubicTo(
            rpx + islandHandle * rix, rpy + islandHandle * riy,
            p3x - avatarHandle * cosA, attachY - avatarHandle * sinA,
            p3x, attachY
        );
        black.lineTo(p2x, attachY);
        black.cubicTo(
            p2x + avatarHandle * cosA, attachY - avatarHandle * sinA,
            lpx + islandHandle * lix, lpy + islandHandle * liy,
            lpx, lpy
        );
        black.close();

        final float halfPixel = 0.5f;
        addRoundedRect(avatarOutset, cx - r - halfPixel, cy - r - halfPixel, cx + r + halfPixel, cy + r + halfPixel, avatarCorner + halfPixel);
        addRoundedRect(avatarExact, cx - r, cy - r, cx + r, cy + r, avatarCorner);
    }

    /** A foot on the capsule's outline: {point, inward direction, point 2 pt inside}. */
    private static void footAt(float distance, float side, float x0, float imx, float imy, float ib, float halfStraight, float corner, float pt) {
        final float straight = halfStraight - side * (x0 - imx);
        final float phi = distance <= straight ? 0f : Math.min((float) Math.PI / 2f, (distance - straight) / Math.max(0.0001f, corner));
        final float px, py;
        if (distance <= straight) {
            px = x0 + side * distance;
            py = ib;
        } else {
            px = imx + side * (halfStraight + corner * (float) Math.sin(phi));
            py = imy + corner * (float) Math.cos(phi);
        }
        final float depth = Math.min(2f * pt, corner * 0.5f);
        foot[0] = px;
        foot[1] = py;
        foot[2] = -side * (float) Math.cos(phi);
        foot[3] = (float) Math.sin(phi);
        foot[4] = px - side * depth * (float) Math.sin(phi);
        foot[5] = py - depth * (float) Math.cos(phi);
    }
}
