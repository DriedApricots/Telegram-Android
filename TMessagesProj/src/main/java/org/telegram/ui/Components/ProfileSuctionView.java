package org.telegram.ui.Components;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;

/**
 * The avatar drawn into the camera's cutout (Telegram-iOS ProfileScreen/Sources/ProfileSuctionView.swift), over the
 * avatar and the drops: the island's capsule and the neck in black, stopping at the photo's edge; over the photo, clipped
 * to it, the darkening and the island's 36 pt shade, stacked. It samples nothing.
 */
public class ProfileSuctionView extends View {

    private final Paint blackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint darkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path black = new Path();
    private final Path avatarExact = new Path();
    private final Path avatarOutset = new Path();
    private final float[] neck = new float[4];
    private final RectF island = new RectF();
    private final RectF area = new RectF();

    private boolean active;
    private float overlayAlpha, darkening, islandShade;
    private float cx, cy, radius;
    private float shadeTop = Float.NaN;

    /*
     * The bridge's forming (an Android addition, the user's request): on iOS the neck snaps in at suction 0.299, where the
     * shader it was fitted to joins the two shapes. Here it grows from a thread to its width over CONNECT_MS, and thins
     * back over DISCONNECT_MS when the drop lets go, on the clock, however fast the page scrolls.
     */
    private static final float CONNECT_SUCTION = 0.2985f;
    private static final long CONNECT_MS = 220, DISCONNECT_MS = 150;
    private float connect, connectTarget;
    private long connectTime;
    private float suction, islandCornerRadius, avatarCorner;
    private final float[] neckNow = new float[4];

    public ProfileSuctionView(Context context) {
        super(context);
        blackPaint.setColor(Color.BLACK);
        darkPaint.setColor(Color.BLACK);
        setWillNotDraw(false);
    }

    public void hide() {
        connect = connectTarget = 0f;
        if (active) {
            active = false;
            invalidate();
        }
    }

    /**
     * This frame's suck-in: the island (px, this view's coordinates), its notch corner (< 0: a capsule), the avatar's
     * circle now and its corner, the suction and the overlay's alpha.
     */
    public void set(RectF cutout, float islandCornerRadius, float cx, float cy, float radius, float avatarCorner, float suction, float alpha) {
        active = alpha > 0f && radius > 0.01f;
        if (!active) {
            // hidden, the forming cannot run on: it would wait half-done and show as a ball on the next frame shown
            final float target = suction >= CONNECT_SUCTION ? 1f : 0f;
            connect = connectTarget = target;
            invalidate();
            return;
        }
        island.set(cutout);
        this.suction = suction;
        this.islandCornerRadius = islandCornerRadius;
        this.avatarCorner = avatarCorner;
        final float target = suction >= CONNECT_SUCTION ? 1f : 0f;
        if (target != connectTarget) {
            connectTarget = target;
            connectTime = android.view.animation.AnimationUtils.currentAnimationTimeMillis();
        }
        this.cx = cx;
        this.cy = cy;
        this.radius = radius;
        overlayAlpha = alpha;
        final float[] sh = new float[3];
        ProfileSuction.shading(suction, sh);
        darkening = sh[0];
        islandShade = sh[1];
        // letting go below the joint, the bridge thins from its width at the joint
        ProfileSuction.neck(Math.max(suction, connect > 0f ? CONNECT_SUCTION + 0.0005f : 0f), neck);
        stepConnect();
        buildPaths();
        // Black down to the island's bottom, then the falloff over 36 pt (ProfileSuctionView.swift:63-68).
        if (shadeTop != island.bottom) {
            shadeTop = island.bottom;
            final int[] colors = new int[ProfileSuction.SHADE_FALLOFF.length];
            for (int i = 0; i < colors.length; ++i) {
                colors[i] = Color.argb(Math.round(255 * ProfileSuction.SHADE_FALLOFF[i]), 0, 0, 0);
            }
            shadePaint.setShader(new LinearGradient(0, island.bottom, 0, island.bottom + AndroidUtilities.dp(ProfileSuction.SHADE_DP), colors, null, Shader.TileMode.CLAMP));
        }
        // the island and the avatar outset by the widest bridge (24 pt) and its edge (ProfileCollapse.swift:324-333)
        area.set(island);
        area.union(cx - radius, cy - radius, cx + radius, cy + radius);
        area.inset(-AndroidUtilities.dp(26), -AndroidUtilities.dp(26));
        invalidate();
    }

    /** Moves the bridge's forming on by the clock; true while it still moves. */
    private boolean stepConnect() {
        if (connect == connectTarget) {
            return false;
        }
        final long now = android.view.animation.AnimationUtils.currentAnimationTimeMillis();
        final float dt = Math.max(0, now - connectTime);
        connectTime = now;
        if (connectTarget > connect) {
            connect = Math.min(connectTarget, connect + dt / CONNECT_MS);
        } else {
            connect = Math.max(connectTarget, connect - dt / DISCONNECT_MS);
        }
        return connect != connectTarget;
    }

    private void buildPaths() {
        // a thread at first (no spread, met at the photo's top), out to the table's bridge; a little overshoot, as liquid
        final float k = connectTarget > 0f ? easeOutBack(connect) : connect * connect;
        neckNow[0] = neck[0] * k;
        neckNow[1] = neck[1] * Math.min(1f, k);
        // the handles grow with the bridge: full handles on a narrow bridge bulged it into a ball
        neckNow[2] = neck[2] * Math.min(1f, k);
        neckNow[3] = neck[3] * Math.min(1f, k);
        ProfileSuction.paths(island, islandCornerRadius, cx, cy, radius, avatarCorner, neckNow, AndroidUtilities.density, black, avatarExact, avatarOutset);
    }

    private static float easeOutBack(float t) {
        final float c = 1.2f;
        final float u = t - 1f;
        return 1f + (c + 1f) * u * u * u + c * u * u;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!active) {
            return;
        }
        if (connect != connectTarget) {
            stepConnect();
            buildPaths();
            postInvalidateOnAnimation();
        }
        canvas.saveLayerAlpha(area, Math.round(255 * Math.min(1f, overlayAlpha)));
        // the black stops at the photo's edge (the hole, even-odd on iOS)
        canvas.save();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            canvas.clipOutPath(avatarExact);
        }
        canvas.drawPath(black, blackPaint);
        canvas.restore();
        // over the photo: the darkening and the island's shade
        if (darkening > 0f || islandShade > 0f) {
            canvas.save();
            canvas.clipPath(avatarOutset);
            if (darkening > 0f) {
                darkPaint.setAlpha(Math.round(255 * darkening));
                canvas.drawRect(cx - radius - 1, cy - radius - 1, cx + radius + 1, cy + radius + 1, darkPaint);
            }
            if (islandShade > 0f) {
                shadePaint.setAlpha(Math.round(255 * islandShade));
                canvas.drawRect(cx - radius - 1, cy - radius - 1, cx + radius + 1, cy + radius + 1, shadePaint);
            }
            canvas.restore();
        }
        canvas.restore();
    }
}
