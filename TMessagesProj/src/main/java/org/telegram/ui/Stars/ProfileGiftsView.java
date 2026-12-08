package org.telegram.ui.Stars;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.ui.Stars.StarsController.findAttribute;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.LongSparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.AnimatedFloat;
import org.telegram.ui.Components.ButtonBounce;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.ProfileActivity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * The pinned gifts around the profile's avatar. On Android 13+ with the new profile design they are Telegram-iOS Profile v2's
 * glass drops, ported: each on one of three tilted rings round the avatar (ProfileGiftOrbit), a liquid drop of the gift's
 * colour with its pattern's stars inside, its sticker and the glass over it (GiftDropShader), the backdrop seen through it,
 * the avatar's rim and the action buttons lit by it; taken by a finger at once and carried anywhere on the screen, thrown
 * back, the rings spun. The drops behind the avatar are drawn here, under it; the ones in front over the whole screen by
 * {@link #getOverlayLayer()} (or above the avatar by {@link #getFrontLayer()} without a host), which also draws the rim.
 * Before Android 13, flat gifts in fixed places around it.
 */
public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    private static final boolean BUBBLES_SUPPORTED = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    /** Drops or flat gifts, see {@link #setBubbles}. */
    private boolean bubbles = BUBBLES_SUPPORTED;

    private final int currentAccount;
    private final long dialogId;
    private final View avatarContainer;
    private final ProfileActivity.AvatarImageView avatarImage;
    private final Theme.ResourcesProvider resourcesProvider;

    private boolean active = true;
    public void setActive(boolean f) {
        this.active = f;
    }

    public ProfileGiftsView(Context context, int currentAccount, long dialogId, @NonNull View avatarContainer, ProfileActivity.AvatarImageView avatarImage, Theme.ResourcesProvider resourcesProvider) {
        super(context);

        this.currentAccount = currentAccount;
        this.dialogId = dialogId;

        this.avatarContainer = avatarContainer;
        this.avatarImage = avatarImage;

        this.resourcesProvider = resourcesProvider;
    }

    private View frontLayer;

    /** The drops (Android 13+) or flat gifts; before the gifts are loaded. */
    public void setBubbles(boolean enabled) {
        bubbles = BUBBLES_SUPPORTED && enabled;
        if (bubbles && !shadersChecked) {
            shadersChecked = true;
            checkShaders();
        }
    }

    private static boolean shadersChecked;

    /** The drops' shaders compile once, at the first profile with them: a failure is in the log (FileLog and "GiftDrops"). */
    private void checkShaders() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        final GiftDropShader drop = GiftDropShader.create(0xFF3366CC, dp(30));
        boolean lens = false;
        if (drop != null) {
            try {
                final RenderNode node = new RenderNode("giftsLensCheck");
                node.setPosition(0, 0, 8, 8);
                lens = drop.applyLens(node, 4, 4, 1f, 0f, 0f, 1f);
                node.discardDisplayList();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        final boolean light = makeLightShader() != null;
        android.util.Log.d("GiftDrops", "shaders: drop=" + (drop != null) + " lens=" + lens + " light=" + light);
    }

    /** Right above the avatar: the drops' light on its rim (and the front drops without a host). Null where the gifts are flat. */
    public View getFrontLayer() {
        if (!bubbles) {
            return null;
        }
        if (frontLayer == null) {
            frontLayer = new View(getContext()) {
                @Override
                protected void onDraw(@NonNull Canvas canvas) {
                    if (ProfileGiftsView.this.getVisibility() != VISIBLE || !dropsVisible) {
                        return;
                    }
                    final float alpha = ProfileGiftsView.this.getAlpha();
                    if (alpha <= 0f) {
                        return;
                    }
                    drawRim(canvas);
                    if (host == null || overlayLayer == null) {
                        if (alpha < 1f) {
                            canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), (int) (0xFF * alpha));
                        }
                        drawFrontDrops(canvas);
                        if (alpha < 1f) {
                            canvas.restore();
                        }
                    }
                }
            };
        }
        return frontLayer;
    }

    /**
     * The screen the gifts are on: where this view is in it (a held drop goes anywhere over it), what it shows (the drops'
     * lens), its action buttons' glass (the glints) and where the rings' spin area ends.
     */
    public interface Host {
        /** This view's origin in the screen's view (the one {@link #getOverlayLayer()} is added to). */
        void getOffset(float[] out);
        /** The screen's view. */
        View getScreen();
        /** Draws what is behind the gifts in {@code rect} of the screen's view, the canvas in its coordinates. */
        void captureBackdrop(Canvas canvas, RectF rect);
        /** The action buttons' glass in the screen's view's coordinates, and each one's corner radius (px). */
        void getGlassSpots(ArrayList<RectF> out, float[] corners);
        /** The top of the action buttons in the screen's view (the spin area ends there), or -1 without them. */
        float getSpinAreaBottom();
    }

    private Host host;
    private View overlayLayer;
    private final float[] hostOffset = new float[2];

    public void setHost(Host host) {
        this.host = host;
    }

    /**
     * The drops in front of the avatar (over the page, iOS frontContainer) and the action buttons' glints, over the whole
     * screen: to be added on top of the screen's view, the size of it. Null where the gifts are flat.
     */
    public View getOverlayLayer() {
        if (!bubbles) {
            return null;
        }
        if (overlayLayer == null) {
            overlayLayer = new View(getContext()) {
                @Override
                protected void onDraw(@NonNull Canvas canvas) {
                    if (!dropsVisible || host == null || ProfileGiftsView.this.getVisibility() != VISIBLE) {
                        return;
                    }
                    final float alpha = ProfileGiftsView.this.getAlpha();
                    if (alpha <= 0f) {
                        return;
                    }
                    canvas.save();
                    canvas.translate(hostOffset[0], hostOffset[1]);
                    drawGlints(canvas);
                    if (alpha < 1f) {
                        canvas.saveLayerAlpha(-hostOffset[0], -hostOffset[1], getWidth() - hostOffset[0], getHeight() - hostOffset[1], (int) (0xFF * alpha));
                    }
                    drawFrontDrops(canvas);
                    if (alpha < 1f) {
                        canvas.restore();
                    }
                    canvas.restore();
                }
            };
        }
        return overlayLayer;
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (frontLayer != null) {
            frontLayer.invalidate();
        }
        if (overlayLayer != null) {
            overlayLayer.invalidate();
        }
    }

    @Override
    public void setAlpha(float alpha) {
        super.setAlpha(alpha);
        if (frontLayer != null) {
            frontLayer.invalidate();
        }
    }

    public float expandProgress, collapseProgress;
    public boolean isOpening;

    public void setExpandProgress(float progress) {
        if (this.expandProgress != progress) {
            this.expandProgress = progress;
            invalidate();
        }
    }

    public void setCollapseProgress(float progress, boolean isOpening) {
        this.isOpening = isOpening;
        float newProgress = Utilities.clamp01((progress - 0.3f) / 0.7f);
        if (this.collapseProgress != newProgress) {
            this.collapseProgress = newProgress;
            invalidate();
        }
    }

    /**
     * The island's suction itself (Profile v2: ProfileCollapse.swift's `suction`, 0 at rest, 1 drawn in at 135 pt of
     * scroll), as the iOS gates take it (profileGiftOrbitsGates: suck = smooth(ramp(suction, 0, 0.7))).
     */
    public void setSuction(float suction, boolean isOpening) {
        this.isOpening = isOpening;
        final float newProgress = 1f - Utilities.clamp01(suction);
        if (this.collapseProgress != newProgress) {
            this.collapseProgress = newProgress;
            invalidate();
        }
    }

    private float actionBarProgress;

    public void setActionBarActionMode(float progress) {
//        if (Theme.isCurrentThemeDark()) {
//            return;
//        }
        actionBarProgress = progress;
        invalidate();
    }


    private float left, right, cy;
    private float expandY, maxExpandY;
    private final AnimatedFloat rightAnimated = new AnimatedFloat(this, 0, 350, CubicBezierInterpolator.EASE_OUT_QUINT);

    public void setBounds(float left, float right, float cy, boolean animated, int maxExpandY) {
        boolean changed = Math.abs(left - this.left) > 0.1f || Math.abs(right - this.right) > 0.1f || Math.abs(cy - this.cy) > 0.1f;
        this.left = left;
        this.right = right;
        if (!animated) {
            this.rightAnimated.set(this.right, true);
        }
        this.cy = cy;
        this.maxExpandY = maxExpandY + cy;
        if (changed) {
            invalidate();
        }
    }

    public void setExpandCoords(float y) {
        this.expandY = y;
        invalidate();
    }

    private float progressToInsets = 1f;

    public void setProgressToStoriesInsets(float progressToInsets) {
        if (this.progressToInsets == progressToInsets) {
            return;
        }
        this.progressToInsets = progressToInsets;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        NotificationCenter.getInstance(currentAccount).addWeakObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) {
                gift.emojiDrawable.addView(this);
            }
        }
        for (int i = 0; i < drops.size(); ++i) {
            drops.valueAt(i).attach();
        }
        frameTime = 0;

        update();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) {
                gift.emojiDrawable.removeView(this);
            }
        }
        for (int i = 0; i < drops.size(); ++i) {
            drops.valueAt(i).detach();
        }
        ProfileGiftSymbolAtlas.forget(this);
        if (touchState == TOUCH_BEGAN) {
            orbit.cancelTouch();
        }
        touchState = TOUCH_NONE;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.starUserGiftsLoaded) {
            if ((long) args[0] == dialogId) {
                update();
            }
        }
    }

    public final class Gift {

        public final long id;
        public final TLRPC.Document document;
        public final long documentId;
        public final int color, edgeColor;
        public final String slug;
        /** The pattern's symbol (the drop's stars), if known. */
        public final TLRPC.Document pattern;
        public final long patternId;
        private StarsReactionsSheet.Particles particles;

        public int position = -1;

        public Gift(TL_stars.TL_starGiftUnique gift) {
            id = gift.id;
            document = gift.getDocument();
            documentId = document == null ? 0 : document.id;
            final TL_stars.starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            color = backdrop.center_color | 0xFF000000;
            edgeColor = backdrop.edge_color | 0xFF000000;
            slug = gift.slug;
            final TL_stars.starGiftAttributePattern patternAttribute = findAttribute(gift.attributes, TL_stars.starGiftAttributePattern.class);
            pattern = patternAttribute == null ? null : patternAttribute.document;
            patternId = pattern == null ? 0 : pattern.id;
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            edgeColor = status.edge_color | 0xFF000000;
            slug = status.slug;
            pattern = null;
            patternId = status.pattern_document_id;
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 6);
            final float gsz = dp(36);
            particles.bounds.set(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f);
        }

        public boolean equals(Gift b) {
            return b != null && b.id == id;
        }

        public RadialGradient gradient;
        public final Matrix gradientMatrix = new Matrix();
        public Paint gradientPaint;
        public AnimatedEmojiDrawable emojiDrawable;
        public AnimatedFloat animatedFloat;

        public final RectF bounds = new RectF();
        public final ButtonBounce bounce = new ButtonBounce(ProfileGiftsView.this);

        public void copy(Gift b) {
            gradient = b.gradient;
            emojiDrawable = b.emojiDrawable;
            gradientPaint = b.gradientPaint;
            animatedFloat = b.animatedFloat;
            particles = b.particles;
            position = b.position;
        }

        public void draw(
                Canvas canvas,
                float cx, float cy,
                float ascale, float rotate,
                float alpha,
                float gradientAlpha
        ) {
            if (alpha <= 0.0f) return;
            final float gsz = dp(45);
            bounds.set(cx - gsz / 2, cy - gsz / 2, cx + gsz / 2, cy + gsz / 2);
            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate(rotate);
            final float scale = ascale * bounce.getScale(0.1f);
            canvas.scale(scale, scale);
            particles.process();
            particles.draw(canvas, color, alpha);
            if (gradientPaint != null) {
                gradientPaint.setAlpha((int) (0xFF * alpha * gradientAlpha));
                canvas.drawRect(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f, gradientPaint);
            }
            if (emojiDrawable != null) {
                final int sz = dp(24);
                emojiDrawable.setBounds(-sz / 2, -sz / 2, sz / 2, sz / 2);
                emojiDrawable.setAlpha((int) (0xFF * alpha));
                emojiDrawable.draw(canvas);
            }
            canvas.restore();
        }

    }

    private StarsController.GiftsList list;

    public final ArrayList<Gift> oldGifts = new ArrayList<>();
    public final ArrayList<Gift> gifts = new ArrayList<>();
    public final HashSet<Long> giftIds = new HashSet<>();
    public int maxCount;

    public void update() {
        if (!MessagesController.getInstance(currentAccount).config.enableGiftsInProfile.get()) {
            return;
        }

        maxCount = MessagesController.getInstance(currentAccount).config.stargiftsPinnedToTopLimit.get();
        oldGifts.clear();
        oldGifts.addAll(gifts);
        gifts.clear();
        giftIds.clear();

        final TLRPC.EmojiStatus emojiStatus;
        if (dialogId >= 0) {
            final TLRPC.User user = MessagesController.getInstance(currentAccount).getUser(dialogId);
            emojiStatus = user == null ? null : user.emoji_status;
        } else {
            final TLRPC.User chat = MessagesController.getInstance(currentAccount).getUser(-dialogId);
            emojiStatus = chat == null ? null : chat.emoji_status;
        }
        if (emojiStatus instanceof TLRPC.TL_emojiStatusCollectible) {
            giftIds.add(((TLRPC.TL_emojiStatusCollectible) emojiStatus).collectible_id);
        }
        list = StarsController.getInstance(currentAccount).getProfileGiftsList(dialogId);
        if (list != null) {
            for (int i = 0; i < list.gifts.size(); i++) {
                final TL_stars.SavedStarGift savedGift = list.gifts.get(i);
                if (!savedGift.unsaved && savedGift.pinned_to_top && savedGift.gift instanceof TL_stars.TL_starGiftUnique) {
                    final Gift gift = new Gift((TL_stars.TL_starGiftUnique) savedGift.gift);
                    if (!giftIds.contains(gift.id)) {
                        gifts.add(gift);
                        giftIds.add(gift.id);
                    }
                }
            }
        }

        boolean changed = false;
        if (gifts.size() != oldGifts.size()) {
            changed = true;
        } else for (int i = 0; i < gifts.size(); i++) {
            if (!gifts.get(i).equals(oldGifts.get(i))) {
                changed = true;
                break;
            }
        }

        for (int i = 0; i < gifts.size(); i++) {
            final Gift g = gifts.get(i);
            Gift oldGift = null;
            for (int j = 0; j < oldGifts.size(); ++j) {
                if (oldGifts.get(j).id == g.id) {
                    oldGift = oldGifts.get(j);
                    break;
                }
            }

            if (oldGift != null) {
                g.copy(oldGift);
            } else {
                g.gradient = new RadialGradient(0, 0, dp(22.5f), new int[]{g.color, Theme.multAlpha(g.color, 0.0f)}, new float[]{0, 1}, Shader.TileMode.CLAMP);
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);
                if (bubbles) {
                    // the drops make their own (ProfileGiftsView.Drop)
                    continue;
                }
                if (g.document != null) {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.document);
                } else {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.documentId);
                }
                g.animatedFloat = new AnimatedFloat(this, 0, 320, null);
                g.animatedFloat.force(0.0f);
                if (isAttachedToWindow()) {
                    g.emojiDrawable.addView(this);
                }
            }
        }

        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < maxCount; i++) {
            positions.add(i);
        }

        for (int i = 0; i < oldGifts.size(); i++) {
            final Gift g = oldGifts.get(i);
            Gift newGift = null;
            for (int j = 0; j < gifts.size(); ++j) {
                if (gifts.get(j).id == g.id) {
                    newGift = gifts.get(j);
                    break;
                }
            }
            if (newGift == null) {
                if (g.emojiDrawable != null) {
                    g.emojiDrawable.removeView(this);
                }
                g.emojiDrawable = null;
                g.gradient = null;
            } else {
                positions.remove((Object) g.position);
            }
        }

        if (!positions.isEmpty()) {
            BagRandomizer<Integer> bagRandomizer = new BagRandomizer<>(positions);
            for (int i = 0; i < gifts.size(); ++i) {
                final Gift g = gifts.get(i);
                if (g.position == -1) {
                    g.position = bagRandomizer.next();
                }
            }
        }

        if (bubbles) {
            syncDrops();
        }

        if (changed)
            invalidate();
    }

    private final TimeInterpolator giftCollapseXInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator giftCollapseYInterpolator = new LinearInterpolator();

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        if (bubbles) {
            tickDrops();
            drawBackDrops(canvas);
            if (frontLayer != null) {
                frontLayer.invalidate();
            }
            if (overlayLayer != null) {
                overlayLayer.invalidate();
            }
            if (dropsMoving) {
                postInvalidateOnAnimation();
            }
            return;
        }
        if (gifts.isEmpty() || expandProgress >= 1.0f || collapseProgress <= 0f) return;

        final float realX = avatarContainer.getX();
        final float realY = avatarContainer.getY();
        final float realW = (avatarContainer.getWidth()) * avatarContainer.getScaleX();
        final float realH = (avatarContainer.getHeight()) * avatarContainer.getScaleY();

        final float sz = dpf2(96);
        final float ax = Math.min(realX, (getWidth() - sz) / 2f);
        final float ay = Math.max(realY, (maxExpandY - sz) / 2f);
        final float aw = Math.max(realW, sz);
        final float ah = Math.max(realH, sz);


        canvas.save();
        canvas.clipRect(0, 0, getWidth(), expandY);

        final float acx = ax + aw / 2.0f;
        final float acy = ay + ah / 2.0f;

        final float realCX = realX + realW / 2.0f;
        final float realCY = realY + realH / 2.0f;

        float expandScale = expandY / maxExpandY;
        float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        for (int i = 0; i < gifts.size(); ++i) {
            final Gift gift = gifts.get(i);
            final float enter = gift.animatedFloat.set(1.0f);
            float scale = lerp(0.5f, 1.0f, enter);
            final float alpha = enter * (1.0f - expandProgress) * (1.0f - actionBarProgress) * (closedAlpha);

            float gx, gy;
            float delayValue;

            switch (gift.position) {
                case 0: // left
                    gx = acx / 2f - (dp(20) * expandScale);
                    gy = acy - dp(13);
                    delayValue = 1.6f;
                    break;
                case 1: // top left
                    gx = acx * 2f / 3f - (dp(6) * expandScale);
                    gy = ay - dp(4);
                    delayValue = 0;
                    break;
                case 2: // bottom left
                    gx = acx * 2f / 3f - (dp(12) * expandScale);
                    gy = ay + ah - dp(16);
                    delayValue = 0.9f;
                    break;
                case 3: // right
                    gx = acx * 1.5f + (dp(20) * expandScale);
                    gy = acy - dp(13);
                    delayValue = 1.6f;
                    break;
                case 4: // top right
                    gx = acx * 4f / 3f + (dp(12) * expandScale);
                    gy = ay - dp(4);
                    delayValue = 0.9f;
                    break;
                default: // bottom right
                    gx = acx * 4f / 3f + (dp(12) * expandScale);
                    gy = ay + ah - dp(16);
                    delayValue = 0;
                    break;
            }

            final float collapseProgressWithEnter;
            if (isOpening || enter >= 1f) {
                collapseProgressWithEnter = collapseProgress;
            } else {
                collapseProgressWithEnter = Math.min(enter, collapseProgress);
            }

            final float delayFraction = 0.2f;
            final float maxDelayFraction = 1.6f * delayFraction;
            final float intervalFraction = 1f - maxDelayFraction;

            float delay = delayValue * delayFraction;
            float collapse = collapseProgressWithEnter >= 1f - delay ? 1f
                    : Utilities.clamp01((collapseProgressWithEnter - maxDelayFraction + delay) / intervalFraction);
            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                scale = AndroidUtilities.lerp(scale / 2f, scale, collapse);
            }

            gift.draw(canvas, gx, gy, scale, 0, alpha, 1f);
        }

        canvas.restore();
    }

    // ==== The drops: Telegram-iOS Profile v2's gifts on orbits, ported (ProfileGiftOrbitsView.swift, ProfileGiftDropView.swift,
    // ProfileGiftDropPlacement.swift, ProfileGiftDropSurface.swift). The orbit and the stars work in points, this view in
    // pixels: a point is AndroidUtilities.density pixels. ====

    /** A gift's drop on the orbits: kept while its satellite shrinks out after the gift is gone (iOS 8a review I1). */
    final class Drop {
        final long id;
        final int color;
        final String slug;
        final TLRPC.Document model;
        final long modelId;
        final TLRPC.Document pattern;
        final long patternId;
        GiftDropShader shader;
        int ringIndex = -1;
        /** Without the shader (it did not compile): a soft circle of the gift's colour. */
        Paint fallbackPaint;
        final ProfileGiftSparkles globe = new ProfileGiftSparkles();
        Flight flight;
        /** Today's sticker of the gift's model: still, played while held (ProfileGiftDropView.swift:73-94, 247-265). */
        ImageReceiver sticker;
        AnimatedEmojiDrawable stickerEmoji;
        boolean isPlaying;
        double releasedAt = Double.NaN;
        // this frame, in this view's pixels
        float x, y, radius, alpha, out, sucked;
        boolean isFront, shown;
        float z;
        double grow, glow, liquid, beat;
        boolean held;
        float pullX, pullY, squashX, squashY;
        final float[] stars = new float[ProfileGiftSparkles.MAX * 8];
        int starCount;
        // the lens: the backdrop through the drop, drawn under it at (lensX, lensY) of this view when lensReady
        RenderNode lensNode;
        boolean lensReady;
        float lensX, lensY;
        int lensSide;

        Drop(Gift gift) {
            id = gift.id;
            color = gift.color;
            slug = gift.slug;
            model = gift.document;
            modelId = gift.documentId;
            pattern = gift.pattern;
            patternId = gift.patternId;
            if (model != null) {
                sticker = new ImageReceiver(ProfileGiftsView.this);
                sticker.setAllowStartLottieAnimation(false);
                sticker.setAllowDecodeSingleFrame(true);
                sticker.setAutoRepeat(0);
                sticker.setAspectFit(true);
                StarsIntroActivity.setGiftImage(sticker, model, 160);
                if (isAttachedToWindow()) {
                    sticker.onAttachedToWindow();
                }
            } else if (modelId != 0) {
                stickerEmoji = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, modelId);
                if (isAttachedToWindow()) {
                    stickerEmoji.addView(ProfileGiftsView.this);
                }
            }
        }

        /** The surface for the drop's ring (iOS profileGiftDropSurface): drawn at the ring's size on the near side. */
        void keepSurface(int ring) {
            if (ring == ringIndex && (shader != null || fallbackPaint != null)) {
                return;
            }
            ringIndex = ring;
            final float surface = AndroidUtilities.dpf2(ProfileGiftOrbit.RINGS[ring].size * 1.32f);
            shader = GiftDropShader.create(color, surface);
            if (shader == null) {
                fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                fallbackPaint.setShader(new RadialGradient(0, 0, surface, new int[] { color, Theme.multAlpha(color, 0f) }, new float[] { 0, 1 }, Shader.TileMode.CLAMP));
            } else {
                final Bitmap atlas = ProfileGiftSymbolAtlas.get(currentAccount, patternId, pattern, ProfileGiftsView.this);
                if (atlas != null) {
                    shader.setIcon(atlas);
                }
            }
        }

        float surfaceRadius() {
            return shader != null ? shader.surfaceRadius : AndroidUtilities.dpf2(ProfileGiftOrbit.RINGS[Math.max(ringIndex, 0)].size * 1.32f);
        }

        void attach() {
            if (sticker != null) sticker.onAttachedToWindow();
            if (stickerEmoji != null) stickerEmoji.addView(ProfileGiftsView.this);
        }

        void detach() {
            if (sticker != null) sticker.onDetachedFromWindow();
            if (stickerEmoji != null) stickerEmoji.removeView(ProfileGiftsView.this);
        }

        /** Held, it plays; let go, it finishes its loop and stops on the first frame (ProfileGiftDropView.swift:247-265). */
        void updatePlaying(boolean playing) {
            if (sticker == null) {
                return;
            }
            final RLottieDrawable lottie = sticker.getLottieAnimation();
            if (playing) {
                if (!isPlaying) {
                    sticker.setAllowStartLottieAnimation(true);
                    sticker.setAutoRepeat(1);
                    if (lottie != null) {
                        lottie.start();
                    }
                }
                releasedAt = Double.NaN;
            } else if (isPlaying) {
                // the loop runs out
                sticker.setAutoRepeat(0);
                releasedAt = time;
            } else if (!Double.isNaN(releasedAt) && time - releasedAt > 4.0) {
                releasedAt = Double.NaN;
                sticker.setAllowStartLottieAnimation(false);
                if (lottie != null) {
                    lottie.stop();
                    lottie.setCurrentFrame(0, false);
                }
            }
            isPlaying = playing;
        }

        /** The drop: the lens, the body, the sticker, the front (ProfileGiftDropView's layers), in this view's coordinates. */
        void draw(Canvas canvas, float viewAlpha) {
            if (!shown) {
                return;
            }
            final float a = alpha * viewAlpha;
            if (a <= 0.004f) {
                return;
            }
            final boolean asDrop = shader != null && canvas.isHardwareAccelerated(); // RuntimeShader throws on software canvases
            if (asDrop && lensReady && lensNode != null) {
                canvas.save();
                canvas.translate(lensX, lensY);
                lensNode.setAlpha(a);
                canvas.drawRenderNode(lensNode);
                canvas.restore();
            }
            final float surface = surfaceRadius();
            final float scale = radius / surface;
            canvas.save();
            canvas.translate(x, y);
            canvas.scale(scale, scale);
            // the stretched liquid reaches past the radius
            final float reach = surface * (1.1f + 1.3f * Math.min((float) Math.hypot(pullX, pullY) / surface, 0.6f) + 0.6f * (float) Math.hypot(squashX, squashY));
            final int alpha8 = (int) (0xFF * Utilities.clamp01(a));
            if (asDrop) {
                shader.bodyPaint.setAlpha(alpha8);
                canvas.drawCircle(0, 0, reach + shader.haloReach, shader.bodyPaint);
            } else if (fallbackPaint != null) {
                fallbackPaint.setAlpha(alpha8);
                canvas.drawCircle(0, 0, surface, fallbackPaint);
            }
            // the gift floats in the liquid as its middle does (0.45 of the pull): about its width, a fifth larger held,
            // swaying ±5° (ProfileGiftDropView.swift:236-245)
            final double t = time;
            final float shownSize = surface * 0.95f * (1f + 0.2f * (float) Utilities.clamp(grow, 1.2, -0.2));
            final float angle = (float) (5.0 * Math.sin(t * 0.5));
            final float sx = surface * 0.07f * (float) Math.sin(t * 0.43) + pullX * 0.45f;
            final float sy = surface * (float) (0.06 * Math.sin(t * 0.61 + 1.0) + 0.03 * Math.sin(t * 1.1)) + pullY * 0.45f;
            canvas.save();
            canvas.translate(sx, sy);
            canvas.rotate(angle);
            if (sticker != null) {
                sticker.setImageCoords(-shownSize / 2f, -shownSize / 2f, shownSize, shownSize);
                sticker.setAlpha(a);
                sticker.draw(canvas);
            } else if (stickerEmoji != null) {
                final int half = (int) (shownSize / 2f);
                stickerEmoji.setBounds(-half, -half, half, half);
                stickerEmoji.setAlpha(alpha8);
                stickerEmoji.draw(canvas);
            }
            canvas.restore();
            if (asDrop) {
                shader.frontPaint.setAlpha(alpha8);
                canvas.drawCircle(0, 0, reach, shader.frontPaint);
            }
            canvas.restore();
        }
    }

    /** A drop's flight away from the avatar: the pull's spread and the photo's scatter, one spring each, and its melt (ProfileGiftDropPlacement.swift:7-31). */
    static final class Flight {
        float spread, spreadVelocity, scatter, scatterVelocity, vanish, fading, spreadTarget, scatterTarget;

        Flight(float spread, float scatter) {
            this.spread = spread;
            this.scatter = scatter;
            this.spreadTarget = spread;
            this.scatterTarget = scatter;
        }
    }

    /** iOS ProfileCurve.ramp: clamp((x − a)/(b − a), 0, 1). */
    private static float ramp(float x, float a, float b) {
        return Math.min(1f, Math.max(0f, (x - a) / (b - a)));
    }

    /** iOS ProfileCurve.smooth: smoothstep on x clamped to 0…1. */
    private static float smooth(float x) {
        final float t = Math.min(1f, Math.max(0f, x));
        return t * t * (3f - 2f * t);
    }

    /**
     * A spring of {@code duration} (its response) and {@code bounce} (1 − its damping ratio), as SwiftUI's and iOS
     * NavigationTransitionSpring: advances (value, velocity) towards target by dt in closed form, into out.
     */
    private static void advanceSpring(float value, float velocity, float target, float duration, float bounce, float dt, float[] out) {
        final double w0 = 2.0 * Math.PI / Math.max(duration, 0.001);
        final double zeta = 1.0 - bounce;
        final double x0 = value - target, v0 = velocity;
        double x, v;
        if (zeta < 1.0) {
            final double a = zeta * w0;
            final double wd = w0 * Math.sqrt(1.0 - zeta * zeta);
            final double b = (v0 + a * x0) / wd;
            final double e = Math.exp(-a * dt), c = Math.cos(wd * dt), s = Math.sin(wd * dt);
            x = e * (x0 * c + b * s);
            v = e * ((-a * x0 + b * wd) * c + (-a * b - x0 * wd) * s);
        } else {
            final double e = Math.exp(-w0 * dt);
            x = e * (x0 + (v0 + w0 * x0) * dt);
            v = e * (v0 - w0 * (v0 + w0 * x0) * dt);
        }
        out[0] = (float) (target + x);
        out[1] = (float) v;
    }

    /** The scatter's reach at 1, points: past the screen's edges (ProfileGiftDropPlacement.swift:83). */
    private static final float SCATTER_REACH = 300f;

    private final ProfileGiftOrbit orbit = new ProfileGiftOrbit();
    private final LongSparseArray<Drop> drops = new LongSparseArray<>();
    private final ArrayList<Drop> backOrder = new ArrayList<>(), frontOrder = new ArrayList<>();
    private boolean dropsVisible, dropsMoving;
    private double time;
    private float flowPhase;
    private long frameTime;
    private float lastExpand;
    private boolean expandIsRising = true;
    private float shownFade = 1f;
    // the gates this frame (ProfileGiftOrbits.swift:63-110)
    private float gateScatterTarget, gateSuck, gateShown = 1f;
    private boolean gateInteractive;
    // the avatar now and at rest, this view's pixels
    private float avatarCX, avatarCY, avatarR, restCX, restCY, restR;
    private final float[] spring2 = new float[2];

    /** Reduce Motion: the system's animations off, or Telegram's own particles. */
    private boolean isReduceMotion() {
        try {
            if (android.provider.Settings.Global.getFloat(getContext().getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) {
                return true;
            }
        } catch (Exception ignore) {}
        return !LiteMode.isEnabled(LiteMode.FLAG_PARTICLES);
    }

    /** The gifts on the orbits changed: kept ones keep their place, new ones spring in, removed ones shrink out. */
    private void syncDrops() {
        final long[] ids = new long[gifts.size()];
        for (int i = 0; i < gifts.size(); ++i) {
            final Gift gift = gifts.get(i);
            ids[i] = gift.id;
            if (drops.get(gift.id) == null) {
                drops.put(gift.id, new Drop(gift));
            }
        }
        orbit.setIds(ids);
        invalidate();
    }

    /** One frame of the orbits (ProfileGiftOrbitsView.tick + layoutDrops): the orbit's step, each drop's place, stars and lens. */
    private void tickDrops() {
        final long now = android.os.SystemClock.uptimeMillis();
        final double dt = frameTime == 0 ? 0.0 : Math.min(Math.max(now - frameTime, 0), 100) / 1000.0;
        frameTime = now;
        if (host != null) {
            host.getOffset(hostOffset);
        }
        final float d = AndroidUtilities.density;

        // the avatar now (the suction draws the drops there) and at rest (the orbits' centre)
        final float realX = avatarContainer.getX();
        final float realY = avatarContainer.getY();
        final float realW = avatarContainer.getWidth() * avatarContainer.getScaleX();
        final float realH = avatarContainer.getHeight() * avatarContainer.getScaleY();
        final float sz = dpf2(96);
        final float ax = Math.min(realX, (getWidth() - sz) / 2f);
        final float ay = Math.max(realY, (maxExpandY - sz) / 2f);
        final float aw = Math.max(realW, sz);
        final float ah = Math.max(realH, sz);
        restCX = ax + aw / 2f;
        restCY = ay + ah / 2f;
        restR = aw / 2f;
        avatarCX = realX + realW / 2f;
        avatarCY = realY + realH / 2f;
        avatarR = realW / 2f;

        // the gates: the photo throws the drops out, the scroll draws them in, the selection fades them (profileGiftOrbitsGates)
        final float expand = expandProgress;
        if (expand != lastExpand) {
            expandIsRising = expand > lastExpand;
            lastExpand = expand;
        }
        final float suction = 1f - collapseProgress;
        gateScatterTarget = expandIsRising ? smooth(ramp(expand, 0.02f, 0.25f)) : smooth(ramp(expand, 0.05f, 0.6f));
        gateSuck = smooth(ramp(suction, 0f, 0.7f));
        gateShown = actionBarProgress > 0.5f || !active ? 0f : 1f;
        gateInteractive = gateShown > 0f && expand < 0.02f && gateSuck < 0.05f;
        final float fadeStep = (float) (dt / 0.2);
        if (shownFade < gateShown) {
            shownFade = Math.min(gateShown, shownFade + fadeStep);
        } else if (shownFade > gateShown) {
            shownFade = Math.max(gateShown, shownFade - fadeStep);
        }

        final boolean reduceMotion = isReduceMotion();
        orbit.reduceMotion = reduceMotion;
        orbit.setCruise(reduceMotion ? 0.0 : 0.35);
        orbit.centerX = restCX / d;
        orbit.centerY = restCY / d;
        orbit.avatarRadius = restR / d;
        // a held drop goes anywhere on the screen (iOS: the page's band, its whole height)
        if (host != null && host.getScreen() != null) {
            orbit.boundsLeft = -hostOffset[0] / d;
            orbit.boundsTop = -hostOffset[1] / d;
            orbit.boundsRight = (host.getScreen().getWidth() - hostOffset[0]) / d;
            orbit.boundsBottom = (host.getScreen().getHeight() - hostOffset[1]) / d;
        } else {
            orbit.boundsLeft = 0;
            orbit.boundsTop = 0;
            orbit.boundsRight = getWidth() / d;
            orbit.boundsBottom = getHeight() / d;
        }
        if (!gateInteractive && orbit.hasTouch()) {
            orbit.cancelTouch();
            touchState = TOUCH_NONE;
        }

        time += dt;
        flowPhase += (float) (dt * 0.9);
        final ArrayList<ProfileGiftOrbit.Moment> moments = orbit.step(dt, time, musicPulse);

        backOrder.clear();
        frontOrder.clear();
        lightCount = 0;
        boolean flightsMoving = false;
        for (int i = 0; i < drops.size(); ++i) {
            drops.valueAt(i).shown = false;
        }
        for (int i = 0; i < moments.size(); ++i) {
            final ProfileGiftOrbit.Moment m = moments.get(i);
            final Drop drop = drops.get(m.id);
            if (drop == null) continue;
            place(drop, m, (float) dt, reduceMotion);
            if (drop.flight.vanish > 0.001f || Math.abs(drop.flight.spread - drop.flight.spreadTarget) > 0.01f || Math.abs(drop.flight.scatter - drop.flight.scatterTarget) > 0.001f) {
                flightsMoving = true;
            }
            final float grow = (float) Utilities.clamp(m.grow, 1.0, 0.0);
            drop.globe.step(dt, drop.x / d, drop.y / d, drop.radius / d, grow, 0.0);
            drop.keepSurface(m.ringIndex);
            if (drop.alpha < 0.01f || drop.radius < 0.5f * d) {
                continue;
            }
            drop.shown = true;
            drop.z = m.z;
            drop.grow = m.grow;
            drop.held = m.held;
            drop.glow = m.glow;
            drop.liquid = m.liquid;
            drop.beat = m.beat;
            // the liquid in the surface's pixels: the pull on a rubber band of 0.55 radii (profileGiftDropSurfacePull)
            final float surface = drop.surfaceRadius();
            final float radiusPt = drop.radius / d;
            final float pullLength = (float) Math.hypot(m.pullX, m.pullY);
            if (pullLength > 0.01f && radiusPt > 0f) {
                final float limit = radiusPt * 0.55f;
                final float k = limit * (float) Math.tanh(pullLength / limit) / pullLength * (surface / d / radiusPt);
                drop.pullX = m.pullX * k * d;
                drop.pullY = m.pullY * k * d;
            } else {
                drop.pullX = drop.pullY = 0f;
            }
            drop.squashX = m.squashX;
            drop.squashY = m.squashY;
            drop.updatePlaying(m.isPlaying);
            if (drop.shader != null) {
                if (!drop.shader.hasIcon()) {
                    final Bitmap atlas = ProfileGiftSymbolAtlas.get(currentAccount, drop.patternId, drop.pattern, this);
                    if (atlas != null) {
                        drop.shader.setIcon(atlas);
                    } else if (drop.patternId != 0) {
                        flightsMoving = true; // keep asking while it loads
                    }
                }
                drop.starCount = drop.globe.packed(surface, time, grow, m.beat, drop.stars);
                drop.shader.setStars(drop.stars, drop.starCount);
                // ProfileGiftOrbitsView.swift:960-973: the edge's wobble quieter when held, the shade behind the avatar,
                // the haze thicker when held, the glow neon in the night club (profileClubNeonGlow, ProfileMusicClub.swift:32-35)
                drop.shader.update((float) (time % 3600.0), flowPhase % 3600f, 1.05f * (1f - 0.45f * grow) * (float) m.liquid,
                    0.08f * Utilities.clamp(-m.z / 100f, 1f, 0f), 1f + (float) Utilities.clamp(m.grow, 1.2, 0.0),
                    (float) org.telegram.ui.profilemusic.ProfileMusicClub.neonGlow(Math.min(m.glow, 1.4), musicNight), drop.radius / surface);
                drop.shader.setPull(drop.pullX, drop.pullY, drop.squashX, drop.squashY);
            }
            addLight(drop, m);
            if (drop.isFront) {
                frontOrder.add(drop);
            } else {
                backOrder.add(drop);
            }
        }
        // a removed gift's drop goes once its satellite is gone
        for (int i = drops.size() - 1; i >= 0; --i) {
            final Drop drop = drops.valueAt(i);
            if (orbit.find(drop.id) == null) {
                drop.detach();
                if (drop.lensNode != null) {
                    drop.lensNode.discardDisplayList();
                }
                drops.removeAt(i);
            }
        }
        dropsVisible = !backOrder.isEmpty() || !frontOrder.isEmpty();
        updateLenses();
        final boolean gone = gateScatterTarget >= 0.999f && expand >= 0.999f || gateSuck >= 0.999f;
        // the music keeps the drops dancing (ProfilePageCore+Music.swift:63-75: the orbits wake for the music)
        dropsMoving = flightsMoving || (orbit.isMoving() && !gone) || !Double.isNaN(anyReleased()) || shownFade != gateShown || (!gone && (musicPulse.on > 0.001 || musicNight > 0.001));
    }

    private double anyReleased() {
        for (int i = 0; i < drops.size(); ++i) {
            if (!Double.isNaN(drops.valueAt(i).releasedAt)) return drops.valueAt(i).releasedAt;
        }
        return Double.NaN;
    }

    /**
     * Where the orbit's moment is drawn, and the drop's flight after dt (profileGiftDropPlacement,
     * ProfileGiftDropPlacement.swift:91-140): the photo throws the drops past the screen's edges and back, the scroll draws
     * a drop behind the avatar on a spiral (nearer ones first), and flying off a drop melts. The pull's spread has no input
     * on Android (the header's stretch is the photo's expansion here): 0.
     */
    private void place(Drop drop, ProfileGiftOrbit.Moment m, float dt, boolean reduceMotion) {
        final float d = AndroidUtilities.density;
        final float ring = m.ringIndex;
        final float stretch = 0f;
        final float scatterTarget = gateScatterTarget;
        final float spreadTarget = Math.max(stretch, 0f) * (0.45f + 0.12f * ring);
        if (drop.flight == null) {
            drop.flight = new Flight(spreadTarget, scatterTarget);
        }
        final Flight flight = drop.flight;
        if (dt > 0f) {
            advanceSpring(flight.spread, flight.spreadVelocity, spreadTarget, 0.34f + 0.04f * ring, reduceMotion ? 0f : 0.18f, dt, spring2);
            flight.spread = spring2[0];
            flight.spreadVelocity = spring2[1];
            if (scatterTarget > 0.5f) {
                advanceSpring(flight.scatter, flight.scatterVelocity, scatterTarget, 0.3f + 0.03f * ring, 0f, dt, spring2);
            } else {
                advanceSpring(flight.scatter, flight.scatterVelocity, scatterTarget, 0.6f + 0.07f * ring, reduceMotion ? 0f : 0.3f, dt, spring2);
            }
            flight.scatter = spring2[0];
            flight.scatterVelocity = spring2[1];
        }
        flight.spreadTarget = spreadTarget;
        flight.scatterTarget = scatterTarget;

        final float cx = orbit.centerX, cy = orbit.centerY;
        final float dx = m.x - cx, dy = m.y - cy;
        final float r = Math.max((float) Math.hypot(dx, dy), 1f);
        final float push = flight.spread + SCATTER_REACH * flight.scatter;
        float px = m.x + dx / r * push, py = m.y + dy / r * push + stretch * 0.6f;
        final float out = Utilities.clamp01(flight.scatter);
        float sucked = 0f;
        if (gateSuck > 0.001f) {
            final float relX = px - cx, relY = py - cy;
            final float delay = 0.3f * Math.min((float) Math.hypot(relX, relY) / 250f, 1f);
            sucked = Utilities.clamp01((gateSuck - delay) / (1f - delay));
            final float e = sucked * sucked;
            final float turn = 1.3f * e * (relX < 0f ? -1f : 1f);
            final float c = (float) Math.cos(turn), s = (float) Math.sin(turn);
            // The spiral's centre goes from the orbits' (the avatar at rest) to the avatar where it is now as the drop is drawn
            // in: centred on the moved avatar from the first frame, every drop jumped by the avatar's rise at once.
            final float centerX = cx + (avatarCX / d - cx) * e, centerY = cy + (avatarCY / d - cy) * e;
            px = centerX + (relX * c - relY * s) * (1f - e);
            py = centerY + (relX * s + relY * c) * (1f - e);
        }
        final float gone = smooth(ramp(out, 0.25f, 0.7f));
        final float fading = expandIsRising ? Math.max(smooth(ramp(expandProgress, 0.02f, 0.2f)), gone) : gone;
        final float vanish = Math.max(fading, flight.vanish - dt * 6f);
        flight.vanish = vanish;
        flight.fading = fading;
        drop.alpha = (1f - vanish) * (1f - smooth(ramp(sucked, 0.8f, 1f))) * shownFade;
        drop.radius = m.radius * (1f - 0.2f * out) * (1f - 0.7f * sucked) * d;
        drop.x = px * d;
        drop.y = py * d;
        drop.isFront = m.z >= 0f;
        drop.out = out;
        drop.sucked = sucked;
    }

    // ---- the drops' light on the avatar's rim and the action buttons' glass (ProfileGiftOrbitsView.swift:1028-1090) ----

    private static final int MAX_LIGHTS = 12;
    /** Seven numbers a light: x, y (this view's px), radius (pt), r, g, b, glow; then its alpha and side. */
    private final float[] lights = new float[MAX_LIGHTS * 7];
    private final float[] lightAlpha = new float[MAX_LIGHTS];
    private final boolean[] lightFront = new boolean[MAX_LIGHTS];
    private int lightCount;

    // ---- the music (ProfilePageCore+Music.swift): the orbits' pulse, the night's neon, the club's light pools ----

    private ProfileGiftOrbit.Pulse musicPulse = ProfileGiftOrbit.SILENCE;
    private float musicNight;

    /** This frame's music: the orbits dance to {@code pulse}; {@code night} turns the drops' glow neon. */
    public void setMusic(ProfileGiftOrbit.Pulse pulse, float night) {
        musicPulse = pulse != null ? pulse : ProfileGiftOrbit.SILENCE;
        musicNight = night;
        if (bubbles && (musicPulse.on > 0.001 || night > 0.001 || dropsMoving)) {
            invalidate();
        }
    }

    /** The drops are hidden by the page (selection, the action bar's mode, not active): the music's say over them. */
    public float getMusicShown() {
        return shownFade;
    }

    /** The scroll's suction (0 at rest; the drops are drawn in at {@link #MUSIC_GONE_SUCTION}). */
    public float getSuction() {
        return 1f - collapseProgress;
    }

    /**
     * Where the drops are drawn in: iOS's {@code profileGiftOrbitsGoneScroll}, 0.72 of the suction's run
     * (ProfileGiftOrbits.swift:82-85); the suction is iOS's own now ({@link #setSuction}).
     */
    public static final float MUSIC_GONE_SUCTION = 0.72f;

    /**
     * The drops' lights for the club (ProfileGiftOrbitsView.swift:1000, {@code clubLights}): seven numbers a drop, x and y
     * in px shifted by {@code dx, dy}, its radius in points times its alpha, r, g, b, glow. Returns the numbers written.
     */
    public int getClubLights(float[] out, float dx, float dy) {
        int n = 0;
        for (int i = 0; i < lightCount && n + 7 <= out.length; ++i) {
            out[n] = lights[i * 7] + dx;
            out[n + 1] = lights[i * 7 + 1] + dy;
            out[n + 2] = lights[i * 7 + 2] * lightAlpha[i];
            out[n + 3] = lights[i * 7 + 3];
            out[n + 4] = lights[i * 7 + 4];
            out[n + 5] = lights[i * 7 + 5];
            out[n + 6] = lights[i * 7 + 6];
            n += 7;
        }
        return n;
    }

    /** The avatar now: centre x, y and radius in this view's px. */
    public void getAvatarCircle(float[] out) {
        out[0] = avatarCX;
        out[1] = avatarCY;
        out[2] = avatarR;
    }

    private void addLight(Drop drop, ProfileGiftOrbit.Moment m) {
        if (lightCount >= MAX_LIGHTS) {
            return;
        }
        final int i = lightCount * 7;
        lights[i] = drop.x;
        lights[i + 1] = drop.y;
        lights[i + 2] = drop.radius / AndroidUtilities.density;
        lights[i + 3] = Color.red(drop.color) / 255f;
        lights[i + 4] = Color.green(drop.color) / 255f;
        lights[i + 5] = Color.blue(drop.color) / 255f;
        lights[i + 6] = (float) m.glow;
        lightAlpha[lightCount] = drop.alpha;
        lightFront[lightCount] = m.z > 0f;
        lightCount++;
    }

    private static String lightCode;
    private static boolean lightFailed;
    private RuntimeShader rimShader;
    private Paint rimPaint;
    private final ArrayList<RuntimeShader> glintShaders = new ArrayList<>();
    private final ArrayList<Paint> glintPaints = new ArrayList<>();
    private final ArrayList<RectF> glassSpots = new ArrayList<>();
    private final float[] glassCorners = new float[16];
    private final float[] lightData = new float[MAX_LIGHTS * 7];

    private RuntimeShader makeLightShader() {
        if (lightFailed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return null;
        }
        try {
            if (lightCode == null) {
                lightCode = AndroidUtilities.readRes(R.raw.gift_light);
            }
            final RuntimeShader shader = new RuntimeShader(lightCode);
            shader.setFloatUniform("density", AndroidUtilities.density);
            return shader;
        } catch (Exception e) {
            FileLog.e(e);
            android.util.Log.e("GiftDrops", "shader", e);
            lightFailed = true;
            return null;
        }
    }

    /** The rim: only while the photo is a circle, fading as the photo opens and the suction draws the drops in. */
    private void drawRim(Canvas canvas) {
        if (lightCount == 0 || !canvas.isHardwareAccelerated() || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        final float rimAlpha = (1f - smooth(ramp(expandProgress, 0f, 0.1f))) * (1f - gateSuck) * shownFade * getAlpha();
        if (rimAlpha <= 0.01f || expandProgress >= 0.02f || avatarR <= 0f) {
            return;
        }
        if (rimShader == null) {
            rimShader = makeLightShader();
            if (rimShader == null) {
                return;
            }
            rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            rimPaint.setBlendMode(BlendMode.PLUS);
        }
        final float d = AndroidUtilities.density;
        final float radiusPt = avatarR / d;
        int n = 0;
        for (int i = 0; i < lightCount; ++i) {
            System.arraycopy(lights, i * 7, lightData, n, 6);
            lightData[n + 6] = (lightFront[i] ? 1f : 0.55f) * lightAlpha[i];
            n += 7;
        }
        for (int i = n; i < lightData.length; ++i) lightData[i] = 0f;
        rimShader.setFloatUniform("center", avatarCX, avatarCY);
        rimShader.setFloatUniform("halfSize", radiusPt, radiusPt);
        rimShader.setFloatUniform("corner", radiusPt);
        rimShader.setFloatUniform("isCircle", 1f);
        rimShader.setFloatUniform("drops", lightData);
        rimShader.setFloatUniform("count", n);
        rimPaint.setShader(rimShader);
        rimPaint.setAlpha((int) (0xFF * Utilities.clamp01(rimAlpha)));
        final float side = (avatarR * 2f * 1.04f + 8f * d) / 2f;
        canvas.drawRect(avatarCX - side, avatarCY - side, avatarCX + side, avatarCY + side, rimPaint);
    }

    /** The glints: a drop within 130 pt of a button lights its edge on its side. In this view's coordinates. */
    private void drawGlints(Canvas canvas) {
        if (lightCount == 0 || host == null || !canvas.isHardwareAccelerated() || shownFade <= 0.01f || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        glassSpots.clear();
        host.getGlassSpots(glassSpots, glassCorners);
        final float d = AndroidUtilities.density;
        for (int s = 0; s < glassSpots.size() && s < glassCorners.length; ++s) {
            final RectF spot = glassSpots.get(s);
            // the screen's coordinates into this view's
            final float left = spot.left - hostOffset[0], top = spot.top - hostOffset[1], right = spot.right - hostOffset[0], bottom = spot.bottom - hostOffset[1];
            int n = 0;
            for (int i = 0; i < lightCount; ++i) {
                final float lx = lights[i * 7], ly = lights[i * 7 + 1], lr = lights[i * 7 + 2];
                if (lightAlpha[i] <= 0.01f || lr <= 0.5f) continue;
                final float dx = Math.max(Math.max(left - lx, 0f), lx - right) / d;
                final float dy = Math.max(Math.max(top - ly, 0f), ly - bottom) / d;
                if (Math.hypot(dx, dy) - lr >= 130f) continue;
                System.arraycopy(lights, i * 7, lightData, n, 6);
                lightData[n + 6] = lightAlpha[i] * (lightFront[i] ? 1f : 0.55f) * (0.5f + 0.6f * lights[i * 7 + 6]);
                n += 7;
            }
            if (n == 0) continue;
            for (int i = n; i < lightData.length; ++i) lightData[i] = 0f;
            while (glintShaders.size() <= s) {
                final RuntimeShader shader = makeLightShader();
                if (shader == null) {
                    return;
                }
                final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setBlendMode(BlendMode.PLUS);
                glintShaders.add(shader);
                glintPaints.add(paint);
            }
            final RuntimeShader shader = glintShaders.get(s);
            final Paint paint = glintPaints.get(s);
            shader.setFloatUniform("center", (left + right) / 2f, (top + bottom) / 2f);
            shader.setFloatUniform("halfSize", (right - left) / 2f / d, (bottom - top) / 2f / d);
            shader.setFloatUniform("corner", glassCorners[s] / d);
            shader.setFloatUniform("isCircle", 0f);
            shader.setFloatUniform("drops", lightData);
            shader.setFloatUniform("count", n);
            paint.setShader(shader);
            paint.setAlpha((int) (0xFF * Utilities.clamp01(shownFade * getAlpha())));
            canvas.drawRect(left - 3f * d, top - 3f * d, right + 3f * d, bottom + 3f * d, paint);
        }
    }

    // ---- the lens: the backdrop through each drop (iOS slice 8d), a RenderEffect over a capture of the screen ----

    private RenderNode lensBackdrop;
    private boolean lensFailed;
    private final RectF lensUnion = new RectF();

    private void updateLenses() {
        // no lens while the profile opens or the photo expands (iOS: none while the open runs, ProfileGiftDropView.swift:154-162)
        final boolean allowed = host != null && !lensFailed && !isOpening && collapseProgress >= 1f && expandProgress <= 0f && isHardwareAccelerated();
        lensUnion.setEmpty();
        for (int pass = 0; pass < 2; ++pass) {
            final ArrayList<Drop> list = pass == 0 ? backOrder : frontOrder;
            for (int i = 0; i < list.size(); ++i) {
                final Drop drop = list.get(i);
                drop.lensReady = false;
                if (!allowed || drop.shader == null || drop.alpha <= 0.01f || drop.radius < 1f) continue;
                final float r = drop.radius;
                final float step = dp(32);
                final int side = (int) Math.max(step, Math.ceil((r + GiftDropShader.lensAmount(r) + 2f) * 2f / step) * step);
                final float cx = drop.x + hostOffset[0], cy = drop.y + hostOffset[1];
                final int left = Math.round(cx - side / 2f), top = Math.round(cy - side / 2f);
                lensUnion.union(left, top, left + side, top + side);
                drop.lensX = left;
                drop.lensY = top;
                drop.lensSide = side;
                drop.lensReady = true;
            }
        }
        if (lensUnion.isEmpty()) {
            return;
        }
        try {
            if (lensBackdrop == null) {
                lensBackdrop = new RenderNode("giftsLensBackdrop");
            }
            lensBackdrop.setPosition((int) lensUnion.left, (int) lensUnion.top, (int) lensUnion.right, (int) lensUnion.bottom);
            final RecordingCanvas c = lensBackdrop.beginRecording();
            c.translate(-lensUnion.left, -lensUnion.top);
            host.captureBackdrop(c, lensUnion);
            lensBackdrop.endRecording();
            for (int pass = 0; pass < 2; ++pass) {
                final ArrayList<Drop> list = pass == 0 ? backOrder : frontOrder;
                for (int i = 0; i < list.size(); ++i) {
                    final Drop drop = list.get(i);
                    if (!drop.lensReady) continue;
                    final int side = drop.lensSide;
                    if (drop.lensNode == null) {
                        drop.lensNode = new RenderNode("giftLens");
                    }
                    final RenderNode node = drop.lensNode;
                    node.setPosition(0, 0, side, side);
                    final RecordingCanvas nc = node.beginRecording();
                    nc.translate(-drop.lensX, -drop.lensY);
                    nc.drawRenderNode(lensBackdrop);
                    node.endRecording();
                    final float cx = drop.x + hostOffset[0] - drop.lensX, cy = drop.y + hostOffset[1] - drop.lensY;
                    if (!drop.shader.applyLens(node, cx, cy, drop.radius / drop.shader.surfaceRadius, (float) (time % 3600.0), flowPhase % 3600f, 1.05f * (1f - 0.45f * (float) Utilities.clamp(drop.grow, 1.0, 0.0)) * (float) drop.liquid)) {
                        drop.lensReady = false;
                        continue;
                    }
                    // in this view's coordinates
                    drop.lensX -= hostOffset[0];
                    drop.lensY -= hostOffset[1];
                }
            }
        } catch (Exception e) {
            FileLog.e(e);
            lensFailed = true;
            for (int i = 0; i < drops.size(); ++i) {
                drops.valueAt(i).lensReady = false;
            }
        }
    }

    /** The drops behind the avatar (under the header), in depth order. */
    private void drawBackDrops(Canvas canvas) {
        if (!dropsVisible) {
            return;
        }
        canvas.save();
        canvas.clipRect(0, 0, getWidth(), Math.max(expandY, 0));
        for (int i = 0; i < backOrder.size(); ++i) {
            backOrder.get(i).draw(canvas, 1f);
        }
        canvas.restore();
    }

    /** The drops in front of the avatar, over the page, in depth order (a held one is 500 in front of everything). */
    private void drawFrontDrops(Canvas canvas) {
        for (int i = 0; i < frontOrder.size(); ++i) {
            frontOrder.get(i).draw(canvas, 1f);
        }
    }

    public Gift getGiftUnder(float x, float y) {
        if (bubbles) {
            final ProfileGiftOrbit.Satellite s = orbit.hit(x / AndroidUtilities.density, y / AndroidUtilities.density);
            if (s == null) {
                return null;
            }
            for (int i = 0; i < gifts.size(); ++i) {
                if (gifts.get(i).id == s.id) {
                    return gifts.get(i);
                }
            }
            return null;
        }
        for (int i = 0; i < gifts.size(); ++i) {
            if (gifts.get(i).bounds.contains(x, y))
                return gifts.get(i);
        }
        return null;
    }

    // ---- the finger: ProfileGiftOrbitsGestureRecognizer.swift and ProfileGiftOrbitsView.swift:1092-1166 ----

    private static final int TOUCH_NONE = 0, TOUCH_POSSIBLE = 1, TOUCH_BEGAN = 2;
    private int touchState = TOUCH_NONE;
    private float touchStartX, touchStartY;
    /** The finger's last tenth of a second: points and times, for its velocity. */
    private final float[] sampleX = new float[64], sampleY = new float[64];
    private final long[] sampleTime = new long[64];
    private int sampleCount;

    private void record(float x, float y, long t) {
        if (sampleCount == sampleX.length) {
            System.arraycopy(sampleX, 1, sampleX, 0, sampleCount - 1);
            System.arraycopy(sampleY, 1, sampleY, 0, sampleCount - 1);
            System.arraycopy(sampleTime, 1, sampleTime, 0, sampleCount - 1);
            sampleCount--;
        }
        sampleX[sampleCount] = x;
        sampleY[sampleCount] = y;
        sampleTime[sampleCount] = t;
        sampleCount++;
        int drop = 0;
        while (drop < sampleCount - 1 && t - sampleTime[drop] > 100) drop++;
        if (drop > 0) {
            System.arraycopy(sampleX, drop, sampleX, 0, sampleCount - drop);
            System.arraycopy(sampleY, drop, sampleY, 0, sampleCount - drop);
            System.arraycopy(sampleTime, drop, sampleTime, 0, sampleCount - drop);
            sampleCount -= drop;
        }
    }

    /** Points per second over the last tenth of a second. */
    private void velocity(float[] out) {
        out[0] = out[1] = 0f;
        if (sampleCount < 2) return;
        final long dtMs = sampleTime[sampleCount - 1] - sampleTime[0];
        if (dtMs <= 1) return;
        final float d = AndroidUtilities.density;
        out[0] = (sampleX[sampleCount - 1] - sampleX[0]) / d / (dtMs / 1000f);
        out[1] = (sampleY[sampleCount - 1] - sampleY[0]) / d / (dtMs / 1000f);
    }

    private boolean dropsTakeTouches() {
        return bubbles && active && getVisibility() == VISIBLE && getAlpha() >= 1f && gateInteractive && shownFade > 0.99f && !gifts.isEmpty();
    }

    /** Whether a horizontal swipe from (x, y) of this view turns the orbits: the header above the action buttons. */
    public boolean isInSpinArea(float x, float y) {
        if (!dropsTakeTouches() || x + hostOffset[0] < dp(16)) {
            return false;
        }
        float bottom = host != null ? host.getSpinAreaBottom() : -1f;
        bottom = bottom >= 0f ? bottom - hostOffset[1] : avatarCY + avatarR + dp(48);
        return y >= 0 && y <= bottom && x >= 0 && x <= getWidth();
    }

    public boolean isSpinning() {
        return touchState == TOUCH_BEGAN;
    }

    /** A drop is under the point, and the drops take touches now (not at the screen's left edge, the swipe back's). */
    public boolean canGrab(float x, float y) {
        if (!dropsTakeTouches() || x + hostOffset[0] < dp(16)) {
            return false;
        }
        return orbit.hit(x / AndroidUtilities.density, y / AndroidUtilities.density) != null;
    }

    private final float[] velocity2 = new float[2];

    /**
     * A touch of the screen, (x, y) in this view's coordinates, before its views get it: true from the moment the orbits take
     * it (a drop at once on touch-down, or a horizontal swipe in their area, decided after 8 pt); the others are to be
     * cancelled then. A vertical swipe is the page's.
     */
    public boolean onSpinTouchEvent(MotionEvent e, float x, float y) {
        if (!bubbles) {
            return false;
        }
        final float d = AndroidUtilities.density;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (touchState == TOUCH_BEGAN) {
                    orbit.cancelTouch();
                }
                touchState = TOUCH_NONE;
                sampleCount = 0;
                touchStartX = x;
                touchStartY = y;
                record(x, y, e.getEventTime());
                if (x + hostOffset[0] < dp(16)) {
                    return false;
                }
                if (canGrab(x, y)) {
                    touchState = TOUCH_BEGAN;
                    handle(orbit.drag(0f, 0f, x / d, y / d, time));
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    invalidate();
                    return true;
                }
                if (isInSpinArea(x, y)) {
                    touchState = TOUCH_POSSIBLE;
                    // no swipe of the screens above starts here: a horizontal one is the orbits'
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (touchState == TOUCH_NONE) {
                    return false;
                }
                record(x, y, e.getEventTime());
                final float tx = (x - touchStartX) / d, ty = (y - touchStartY) / d;
                if (touchState == TOUCH_POSSIBLE) {
                    if (Math.hypot(tx, ty) >= 8f) {
                        if (Math.abs(tx) > Math.abs(ty)) {
                            touchState = TOUCH_BEGAN;
                            handle(orbit.drag(0f, 0f, touchStartX / d, touchStartY / d, time));
                            orbit.drag(tx, ty, touchStartX / d, touchStartY / d, time);
                            invalidate();
                            return true;
                        }
                        touchState = TOUCH_NONE;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(false);
                        }
                    }
                    return false;
                }
                if (orbit.hasTouch()) {
                    orbit.drag(tx, ty, touchStartX / d, touchStartY / d, time);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                final boolean began = touchState == TOUCH_BEGAN;
                touchState = TOUCH_NONE;
                if (!began) {
                    return false;
                }
                if (!orbit.hasTouch()) {
                    return true;
                }
                if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    orbit.cancelTouch();
                } else {
                    record(x, y, e.getEventTime());
                    velocity(velocity2);
                    handle(orbit.release((x - touchStartX) / d, (y - touchStartY) / d, velocity2[0], velocity2[1], time));
                }
                invalidate();
                return true;
            }
        }
        return touchState == TOUCH_BEGAN;
    }

    /** The haptics (iOS F §4.4) and a tap's gift. */
    private void handle(int event) {
        // iOS ProfileGiftOrbitsView.swift:1152-1164: grabbed soft 1.0, spin started light 0.3, released light 0.5, tapped
        // light 0.5, a fast spin's release light 0.5 (a slow one none); played whatever the system's touch feedback says,
        // as Telegram's other haptics
        switch (event) {
            case ProfileGiftOrbit.EVENT_GRABBED:
                haptic(HapticFeedbackConstants.KEYBOARD_TAP);
                break;
            case ProfileGiftOrbit.EVENT_SPIN_STARTED:
                haptic(HapticFeedbackConstants.CLOCK_TICK);
                break;
            case ProfileGiftOrbit.EVENT_RELEASED:
            case ProfileGiftOrbit.EVENT_SPIN_RELEASED_FAST:
                haptic(HapticFeedbackConstants.KEYBOARD_TAP);
                break;
            case ProfileGiftOrbit.EVENT_TAPPED: {
                haptic(HapticFeedbackConstants.KEYBOARD_TAP);
                final Drop drop = drops.get(orbit.eventId);
                if (drop != null && drop.slug != null) {
                    Browser.openUrl(getContext(), "https://t.me/nft/" + drop.slug);
                }
                break;
            }
        }
    }

    private void haptic(int constant) {
        try {
            performHapticFeedback(constant, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Exception ignore) {
        }
    }

    private Gift pressedGift;

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!active || bubbles) return false;
        final Gift hit = getGiftUnder(event.getX(), event.getY());
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            pressedGift = hit;
            if (pressedGift != null) {
                pressedGift.bounce.setPressed(true);
            }
        } else if (event.getAction() == MotionEvent.ACTION_MOVE) {
            if (pressedGift != hit && pressedGift != null) {
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
        } else if (event.getAction() == MotionEvent.ACTION_UP) {
            if (pressedGift != null) {
                onGiftClick(pressedGift);
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
        } else if (event.getAction() == MotionEvent.ACTION_CANCEL) {
            if (pressedGift != null) {
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
        }
        return pressedGift != null;
    }

    public void onGiftClick(Gift gift) {
        Browser.openUrl(getContext(), "https://t.me/nft/" + gift.slug);
    }
}
