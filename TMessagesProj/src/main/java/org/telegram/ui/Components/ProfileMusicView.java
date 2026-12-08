package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.ui.ActionBar.Theme.multAlpha;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.profilemusic.ProfileMusicController;
import org.telegram.ui.profilemusic.ProfileMusicIsland;
import org.telegram.ui.profilemusic.ProfileMusicPulse;

public class ProfileMusicView extends View {

    private final Theme.ResourcesProvider resourcesProvider;
    private final PorterDuffColorFilter filterColorWhite = new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
    private final PorterDuffColorFilter filterColorBlack = new PorterDuffColorFilter(Color.BLACK, PorterDuff.Mode.SRC_IN);

    private Text author, title;
    private ProfileMusicView trailingView;
    private ProfileMusicView leadingView;

    // The two pills share a centered row and the same profile/blur animation state.
    public void setTrailingView(ProfileMusicView view) {
        trailingView = view;
        view.leadingView = this;
        invalidate();
        view.invalidate();
    }

    private final Paint iconPaint = new Paint();
    private final Paint arrowPaint = new Paint();
    private final Path arrowPath = new Path();
    private final Drawable icon;

    private final RectF rect = new RectF();

    public void getButtonBoundsOnScreen(RectF bounds) {
        int[] location = new int[2];
        getLocationOnScreen(location);
        bounds.set(rect);
        bounds.offset(location[0], location[1]);
    }

    private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();

    private final ButtonBounce bounce = new ButtonBounce(this);

    public ProfileMusicView(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;

        icon = context.getResources().getDrawable(R.drawable.files_music).mutate();

        arrowPaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStrokeCap(Paint.Cap.ROUND);
        arrowPaint.setStrokeJoin(Paint.Join.ROUND);
        arrowPath.moveTo(0, -dpf2(3.33f));
        arrowPath.lineTo(dpf2(3.16f), 0);
        arrowPath.lineTo(0, dpf2(3.33f));

        setColor(null);
        setText("Author", " - Title");
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(
                MeasureSpec.getSize(widthMeasureSpec),
                MeasureSpec.EXACTLY
            ),
            MeasureSpec.makeMeasureSpec(
                dp(37),
                MeasureSpec.EXACTLY
            )
        );
    }

    protected int textColor = Color.WHITE;
    protected boolean hasProfileColor;
    private float parentExpanded;
    private int buttonColor;
    private boolean hasColorById;
    private RadialGradient radialGradient;
    private float radialGradientWidth;
    private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();

    public void setColor(MessagesController.PeerColor peerColor) {
        hasProfileColor = peerColor != null;
        if (trailingView != null) trailingView.setColor(peerColor);
        invalidate();
    }

    // Same color as ProfileActionsView buttons.
    public void setButtonColor(int color, boolean hasColorById) {
        if (trailingView != null) trailingView.setButtonColor(color, hasColorById);
        if (buttonColor == color && this.hasColorById == hasColorById) return;
        buttonColor = color;
        this.hasColorById = hasColorById;
        radialGradient = null;
        backgroundPaint.setColor(color);
        checkTextColor();
    }

    private boolean isButtonColorLight() {
        return AndroidUtilities.computePerceivedBrightness(buttonColor) > 0.72f;
    }

    private void checkTextColor() {
        final boolean useBlackText = parentExpanded < 0.8f && isButtonColorLight();
        textColor = useBlackText ? Color.BLACK : Color.WHITE;
        icon.setColorFilter(useBlackText ? filterColorBlack : filterColorWhite);
        iconPaint.setColor(textColor);
        arrowPaint.setColor(Theme.multAlpha(textColor, 0.85f));
        invalidate();
    }

    public void setParentExpanded(float expanded) {
        if (trailingView != null) trailingView.setParentExpanded(expanded);
        if (parentExpanded != expanded) {
            parentExpanded = expanded;
            checkTextColor();
            invalidate();
        }
    }



    public void setMusicDocument(TLRPC.Document document) {
        musicDocument = document;
        if (island != null) {
            island.setDocument(document);
        }
        CharSequence author = getAuthor(document);
        CharSequence title = getTitle(document);
        if (TextUtils.isEmpty(author)) {
            if (TextUtils.isEmpty(title)) {
                author = getString(R.string.AudioUnknownArtist);
                title = " - " + getString(R.string.AudioUnknownTitle);
            } else {
                author = "";
            }
        } else if (!TextUtils.isEmpty(title)) {
            title = " - " + title;
        } else {
            title = "";
        }
        setText(author, title);
    }

    public static CharSequence getTitle(TLRPC.Document document) {
        if (document == null) {
            return null;
        }
        for (int a = 0; a < document.attributes.size(); a++) {
            TLRPC.DocumentAttribute attribute = document.attributes.get(a);
            if (attribute instanceof TLRPC.TL_documentAttributeAudio) {
                String title = attribute.title;
                if (title == null || title.length() == 0) {
                    title = FileLoader.getDocumentFileName(document);
                }
                return title;
            }
        }
        String fileName = FileLoader.getDocumentFileName(document);
        if (!TextUtils.isEmpty(fileName)) {
            return fileName;
        }
//        return getString(R.string.AudioUnknownTitle);
        return null;
    }

    public static CharSequence getAuthor(TLRPC.Document document) {
        if (document == null) {
            return null;
        }
        for (int a = 0; a < document.attributes.size(); a++) {
            TLRPC.DocumentAttribute attribute = document.attributes.get(a);
            if (attribute instanceof TLRPC.TL_documentAttributeAudio) {
                if (!attribute.voice) {
                    return attribute.performer;
                }
            }
        }
        return null;
    }

    public void setText(CharSequence author, CharSequence title) {
        this.author = new Text(author, 11, AndroidUtilities.bold());
        this.title = new Text(title, 11);

        setContentDescription(getString(R.string.AccDescrProfileMusic) + " " + author + " — " + title);
    }

    /** The pill's glass, like the action buttons'; without it the pill is filled with their color. */
    @Nullable
    private BlurredBackgroundDrawable glass;
    private float glassRadius;

    /** The pill on glass, see {@link ProfileButtonsGlass#actionsFactory}. */
    public void setGlassFactory(@Nullable BlurredBackgroundDrawableViewFactory factory) {
        if (trailingView != null) trailingView.setGlassFactory(factory);
        glass = factory != null ? factory.create(this, ProfileButtonsGlass.NO_COLORS) : null;
        glassRadius = 0;
        invalidate();
    }

    private float currentHeight;

    @Override
    public void setAlpha(float alpha) {
        super.setAlpha(alpha);
        if (trailingView != null) trailingView.setAlpha(alpha);
    }

    protected boolean isOnProfilePhoto() {
        return parentExpanded >= 0.8f;
    }

    public void updatePosition(float y, float newHeight) {
        if (trailingView != null) trailingView.updatePosition(y, newHeight);
        currentHeight = newHeight;
        setTranslationY(y - dp(12));
        invalidate();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        final float alpha = Utilities.clamp01((currentHeight) / dp(21));
        if (alpha <= 0) return false;
        if (island != null) {
            return island.onTouch(event);
        }
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            bounce.setPressed(rect.contains(event.getX(), event.getY()));
        } else if (event.getAction() == MotionEvent.ACTION_MOVE && bounce.isPressed()) {
            if (!rect.contains(event.getX(), event.getY())) {
                bounce.setPressed(false);
            }
        } else if (event.getAction() == MotionEvent.ACTION_CANCEL) {
            bounce.setPressed(false);
        } else if (event.getAction() == MotionEvent.ACTION_UP) {
            if (bounce.isPressed()) {
                performClick();
            }
            bounce.setPressed(false);
        }
        return bounce.isPressed();
    }

    protected float getContentWidth(float maxWidth) {
        if (island != null) {
            return island.contentWidth(maxWidth);
        }
        final float textWidth = Math.max(0, maxWidth - dp(16) - dp(16.6f) - dp(8));
        this.author.ellipsize(textWidth / 2f);
        this.title.ellipsize(Math.max(0, textWidth - this.author.getWidth()));
        return dp(16.6f) + this.author.getWidth() + this.title.getWidth() + dp(8);
    }

    protected void drawContent(Canvas canvas, float alpha) {
        if (island != null) {
            island.draw(canvas, alpha);
            return;
        }
        final float cy = getHeight() / 2f;

        final int iconSz = dp(13);
        icon.setBounds(0, (int) cy - iconSz / 2, iconSz, (int) cy + iconSz / 2);
        icon.draw(canvas);

        canvas.translate(dp(16.6f), 0);
        this.author.draw(canvas, 0, cy, textColor, alpha);
        canvas.translate(this.author.getWidth(), 0);
        this.title.draw(canvas, 0, cy, textColor, 0.85f * alpha);
        canvas.translate(this.title.getWidth(), 0);

        arrowPaint.setStrokeWidth(dpf2(1.16f));
        canvas.translate(dpf2(4.8f), cy);
        canvas.drawPath(arrowPath, arrowPaint);
    }

    private boolean hasVisibleCompanion() {
        ProfileMusicView companion = trailingView != null ? trailingView : leadingView;
        return companion != null && companion.getVisibility() == VISIBLE;
    }

    private float getPillWidth(float maxWidth) {
        if (island != null) {
            return getContentWidth(maxWidth);
        }
        return dp(16) + getContentWidth(maxWidth);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (this.author == null || this.title == null) return;

        final float alpha = Utilities.clamp01((currentHeight) / dp(21));
        final float scale = bounce.getScale(0.02f);
        if (alpha <= 0) {
            if (glass != null) {
                glass.setAlpha(0);
            }
            return;
        }

        final int padding = dp(12);
        final int maxWidth = getWidth() - padding * 2;

        float containerWidth;
        float left;
        if (hasVisibleCompanion()) {
            ProfileMusicView leading = leadingView != null ? leadingView : this;
            ProfileMusicView trailing = trailingView != null ? trailingView : this;
            // Reserve the balance first so long song titles cannot push it offscreen.
            float trailingWidth = trailing.getPillWidth(maxWidth / 2f);
            float leadingWidth = leading.getPillWidth(Math.max(0, maxWidth - trailingWidth - dp(6)));
            left = (getWidth() - leadingWidth - dp(6) - trailingWidth) / 2f;
            containerWidth = leadingView != null ? trailingWidth : leadingWidth;
            if (leadingView != null) left += leadingWidth + dp(6);
        } else {
            containerWidth = getPillWidth(maxWidth);
            left = (getWidth() - containerWidth) / 2f;
        }

        if (island != null || (leadingView != null && leadingView.island != null)) {
            // the music row's 24 pt glass capsules (ProfileMusicIslandMetrics.height), the island's and the balance's
            rect.set(left, (getHeight() - dp(ProfileMusicIsland.HEIGHT)) / 2f, left + containerWidth, (getHeight() - dp(ProfileMusicIsland.HEIGHT)) / 2f + dp(ProfileMusicIsland.HEIGHT) * alpha);
        } else {
            rect.set(left, dp(10), left + containerWidth, dp(10) + dp(17) * alpha);
        }
        canvas.save();
        canvas.scale(scale, scale, rect.centerX(), getHeight() / 2f);

        if (glass != null) {
            final float radius = rect.height() / 2f;
            if (glassRadius != radius) {
                glassRadius = radius;
                glass.setRadius(radius);
            }
            glass.setBounds((int) rect.left, (int) rect.top, (int) Math.ceil(rect.right), (int) Math.ceil(rect.bottom));
            glass.setAlpha((int) (0xFF * alpha));
            glass.draw(canvas);
        } else {
            final float bgAlpha = hasColorById ? 0.1f : 1f;
            backgroundPaint.setShadowLayer(0, 0, 0, 0);
            int wasAlpha = backgroundPaint.getAlpha();
            backgroundPaint.setAlpha((int) (wasAlpha * alpha * bgAlpha));
            canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, backgroundPaint);
            backgroundPaint.setAlpha(wasAlpha);
            if (hasColorById && buttonColor != 0) {
                if (radialGradient == null || radialGradientWidth != rect.width()) {
                    radialGradientWidth = rect.width();
                    radialGradient = new RadialGradient(
                        rect.width() / 2f, dp(17) / 2f, rect.width() * 0.65f,
                        Theme.multAlpha(buttonColor, 0.8f), buttonColor,
                        Shader.TileMode.CLAMP
                    );
                    shaderPaint.setShader(radialGradient);
                }
                matrix.setTranslate(rect.left, rect.top);
                radialGradient.setLocalMatrix(matrix);
                shaderPaint.setAlpha((int) (0xFF * alpha));
                canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, shaderPaint);
            }
        }

        clipPath.rewind();
        clipPath.addRoundRect(rect, rect.height() / 2f, rect.height() / 2f, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(clipPath);
        if (island != null) {
            island.drawFill(canvas, rect, alpha);
            canvas.translate(rect.left, 0);
        } else {
            canvas.translate(rect.left + dp(8), 0);
        }
        drawContent(canvas, alpha);

        canvas.restore();

        canvas.restore();
    }

    // ---- the music island (Profile v2, ProfileMusicIslandView.swift, slice 8b/8c) ----

    @Nullable
    private Island island;

    /**
     * The new profile's music island instead of the pill: the three bars, "Title - Artist", the progress filling the whole
     * capsule; a tap plays or pauses, a horizontal drag seeks, a long press opens the playlist.
     */
    public void setIsland(@Nullable ProfileMusicController controller, @Nullable Runnable onStart, @Nullable Runnable onShowPlaylist) {
        island = controller != null ? new Island(controller, onStart, onShowPlaylist) : null;
        if (island != null) {
            island.setDocument(musicDocument);
        }
        requestLayout();
        invalidate();
    }

    /** The header's colour at the island's height (a coloured profile), or 0: the progress's light. */
    public void setIslandHeaderColor(int color, boolean colorful, boolean isDark) {
        if (island != null) {
            island.setFill(color, colorful, isDark);
        }
    }

    /** This peer's session moved (a track, play or pause): the island's look. */
    public void onMusicSessionChanged() {
        if (island != null) {
            island.onSessionChanged();
        }
    }

    private TLRPC.Document musicDocument;

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (island != null) {
            island.updateBarsLoop();
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (island != null) {
            island.onInitializeAccessibilityNodeInfo(info);
        }
    }

    @Override
    public boolean performAccessibilityAction(int action, @Nullable Bundle arguments) {
        if (island != null && island.performAccessibilityAction(action)) {
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private final class Island {

        private final ProfileMusicController controller;
        private final Runnable onStart, onShowPlaylist;
        private Text title, artist;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bar = new RectF();
        // the bars' springs (Music.swift:687-718): k 380, c 30, towards ProfileMusicIsland.barTargets
        private final float[] heights = { 12f, 8f, 4f };
        private final float[] velocities = new float[3];
        private final float[] targets = new float[3];
        private double barsTime;
        private long lastBarsFrame;
        private boolean barsLoop;
        // the touch
        private float downX, downY;
        private boolean tracking, scrubbing, longPressed;
        private double scrubStart = -1, scrubFraction = -1;
        private long justScrubbedUntil;
        private final int touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final Runnable longPress = this::onLongPress;

        private void onLongPress() {
            if (tracking && !scrubbing) {
                longPressed = true;
                bounce.setPressed(false);
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (onShowPlaylist != null) {
                    onShowPlaylist.run();
                }
            }
        }

        Island(ProfileMusicController controller, Runnable onStart, Runnable onShowPlaylist) {
            this.controller = controller;
            this.onStart = onStart;
            this.onShowPlaylist = onShowPlaylist;
            fillPaint.setColor(multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText, resourcesProvider), Theme.isCurrentThemeDark() ? 0.4f : 0.22f));
        }

        /** The progress's light (ProfilePageCore+Music.swift:340-352). */
        void setFill(int color, boolean colorful, boolean isDark) {
            if (colorful && color != 0) {
                final float[] hsv = new float[3];
                Color.colorToHSV(color, hsv);
                hsv[1] = Math.min(hsv[1] * 1.15f, 1f);
                hsv[2] = 1f;
                fillPaint.setColor(Color.HSVToColor(Math.round(255 * 0.4f), hsv));
            } else {
                fillPaint.setColor(multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText, resourcesProvider), isDark ? 0.4f : 0.22f));
            }
            invalidate();
        }

        /**
         * What the island shows (ProfileMusicHandler.displayTrack, ProfilePageCore+Music.musicContent): the track this
         * peer's session plays, else the profile's; the title or the file's name or "Unknown Track", the performer or
         * "Unknown Artist".
         */
        void setDocument(TLRPC.Document document) {
            final MessageObject playing = controller.getThisPeerMessage();
            if (playing != null && playing.getDocument() != null) {
                document = playing.getDocument();
            }
            CharSequence t = getTitle(document);
            CharSequence a = getAuthor(document);
            if (TextUtils.isEmpty(t)) {
                t = getString(R.string.AudioUnknownTitle);
            }
            if (TextUtils.isEmpty(a)) {
                a = getString(R.string.AudioUnknownArtist);
            }
            // title semibold 12, " - artist" regular 12 at 65 %
            title = new Text(t, ProfileMusicIsland.FONT_SIZE, AndroidUtilities.bold());
            artist = new Text(" - " + a, ProfileMusicIsland.FONT_SIZE);
            setContentDescription(t + " " + a);
            requestLayout();
            invalidate();
        }

        void onSessionChanged() {
            setDocument(musicDocument);
            updateBarsLoop();
        }

        /** The island's width for its content: the insets, the bars, their gap and the text (Music.swift:539-542). */
        float contentWidth(float maxWidth) {
            final float fixed = dp(ProfileMusicIsland.INSET * 2 + ProfileMusicIsland.BARS_WIDTH + ProfileMusicIsland.BARS_GAP);
            final float room = Math.max(0, maxWidth - fixed);
            title.ellipsize(room);
            artist.ellipsize(Math.max(0, room - title.getWidth()));
            return fixed + title.getWidth() + artist.getWidth();
        }

        private boolean isPlaying() {
            final ProfileMusicIsland.Session session = controller.getSession();
            return session != null && session.isThisPeer && session.isPlaying;
        }

        /** The position now as a fraction of the track: the scrub's, else this peer's player's. */
        private double currentFraction() {
            if (scrubFraction >= 0) {
                return scrubFraction;
            }
            final MessageObject playing = controller.getThisPeerMessage();
            if (playing == null) {
                return 0;
            }
            final double duration = playing.getDuration();
            final long position = MediaController.getInstance().getAudioPlayerPosition();
            if (!(duration > 0) || position < 0) {
                return playing.audioProgress;
            }
            return Math.min(Math.max(position / 1000.0 / duration, 0.0), 1.0);
        }

        /** The island fills with light left to right as the track plays. */
        void drawFill(Canvas canvas, RectF rect, float alpha) {
            final double fraction = currentFraction();
            if (fraction <= 0) {
                return;
            }
            final int was = fillPaint.getAlpha();
            fillPaint.setAlpha(Math.round(was * alpha));
            canvas.drawRect(rect.left, rect.top, rect.left + (float) (rect.width() * fraction), rect.bottom, fillPaint);
            fillPaint.setAlpha(was);
        }

        void draw(Canvas canvas, float alpha) {
            final float cy = getHeight() / 2f;
            float x = dp(ProfileMusicIsland.INSET);
            barPaint.setColor(textColor);
            barPaint.setAlpha(Math.round(255 * alpha));
            for (int i = 0; i < 3; ++i) {
                final float h = dp(Math.max(2f, Math.min(12f, heights[i])));
                bar.set(x + dp(3) * i, cy - h / 2f, x + dp(3) * i + dp(2), cy + h / 2f);
                canvas.drawRoundRect(bar, dp(1), dp(1), barPaint);
            }
            x += dp(ProfileMusicIsland.BARS_WIDTH + ProfileMusicIsland.BARS_GAP);
            canvas.translate(x, 0);
            title.draw(canvas, 0, cy, textColor, alpha);
            canvas.translate(title.getWidth(), 0);
            artist.draw(canvas, 0, cy, textColor, 0.65f * alpha);
        }

        // ---- the bars: they move while playing and settle back into the ▶ glyph after; a 30 Hz clock only then ----

        void updateBarsLoop() {
            boolean settled = true;
            final float[] rest = { 12f, 8f, 4f };
            for (int i = 0; i < 3; ++i) {
                if (Math.abs(heights[i] - rest[i]) > 0.05f || Math.abs(velocities[i]) > 0.05f) {
                    settled = false;
                }
            }
            final boolean needs = isAttachedToWindow() && getVisibility() == VISIBLE && (isPlaying() || !settled);
            if (needs && !barsLoop) {
                barsLoop = true;
                lastBarsFrame = 0;
                postOnAnimation(barsStep);
            }
        }

        private final Runnable barsStep = new Runnable() {
            @Override
            public void run() {
                final long now = SystemClock.uptimeMillis();
                final double dt = lastBarsFrame == 0 ? 1.0 / 30.0 : Math.min(Math.max((now - lastBarsFrame) / 1000.0, 0.0), 1.0 / 30.0);
                lastBarsFrame = now;
                stepBars(dt);
                invalidate();
                barsLoop = false;
                if (isAttachedToWindow()) {
                    updateBarsLoopDelayed();
                }
            }
        };

        private void updateBarsLoopDelayed() {
            boolean settled = true;
            final float[] rest = { 12f, 8f, 4f };
            for (int i = 0; i < 3; ++i) {
                if (Math.abs(heights[i] - rest[i]) > 0.05f || Math.abs(velocities[i]) > 0.05f) {
                    settled = false;
                }
            }
            if (getVisibility() == VISIBLE && (isPlaying() || !settled)) {
                barsLoop = true;
                postOnAnimationDelayed(barsStep, 33);
            }
        }

        private void stepBars(double dt) {
            barsTime += dt;
            final boolean playing = isPlaying();
            final ProfileMusicPulse pulse = controller.pulse.hasAnalysis() ? controller.pulse.music : null;
            if (ProfileMusicController.isReduceMotion(getContext())) {
                // still under Reduce Motion (spec §7): a steady playing pose, apart from the ▶ glyph
                ProfileMusicIsland.barTargets(playing, 0.5, 0.5, 0.5, 0.5, targets);
            } else if (pulse != null) {
                // the analysed music (slice 8c, Music.swift:705-715)
                ProfileMusicIsland.barTargets(playing, pulse.bass, pulse.beat, pulse.energy, pulse.step, targets);
            } else {
                // no analysis (the file still loading, the first seconds): 8b's placeholder (its ruling 7)
                final double t = barsTime;
                final double bass = 0.5 + 0.5 * Math.sin(t * 2.0 * Math.PI * 1.7);
                final double beat = Math.max(0.0, Math.sin(t * 2.0 * Math.PI * 2.0));
                final double energy = 0.55 + 0.35 * Math.sin(t * 2.0 * Math.PI * 0.9 + 1.0);
                ProfileMusicIsland.barTargets(playing, bass, beat, energy, t * 2.0, targets);
            }
            for (int i = 0; i < 3; ++i) {
                velocities[i] += (float) ((380.0 * (targets[i] - heights[i]) - 30.0 * velocities[i]) * dt);
                heights[i] += (float) (velocities[i] * dt);
            }
        }

        // ---- the touches (ProfileMusicIslandView.swift:330-395) ----

        boolean onTouch(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tracking = rect.contains(event.getX(), event.getY());
                    if (!tracking) {
                        return false;
                    }
                    downX = event.getX();
                    downY = event.getY();
                    scrubbing = false;
                    longPressed = false;
                    bounce.setPressed(true);
                    postDelayed(longPress, 400);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!tracking) {
                        return false;
                    }
                    final float dx = event.getX() - downX, dy = event.getY() - downY;
                    if (!scrubbing && !longPressed && Math.hypot(dx, dy) > touchSlop) {
                        removeCallbacks(longPress);
                        final ProfileMusicIsland.Session session = controller.getSession();
                        // a seek on this peer's music only, and only sideways: a vertical drag scrolls the page
                        if (session != null && session.isThisPeer && Math.abs(dx) > Math.abs(dy)) {
                            scrubbing = true;
                            bounce.setPressed(false);
                            getParent().requestDisallowInterceptTouchEvent(true);
                            scrubStart = currentFraction();
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        } else {
                            tracking = false;
                            bounce.setPressed(false);
                            return false;
                        }
                    }
                    if (scrubbing) {
                        // the island is the whole track: across its width, the whole duration
                        scrubFraction = Math.min(Math.max(scrubStart + dx / Math.max(rect.width(), 1f), 0.0), 1.0);
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    removeCallbacks(longPress);
                    final boolean wasTracking = tracking;
                    tracking = false;
                    bounce.setPressed(false);
                    if (!wasTracking) {
                        return false;
                    }
                    if (scrubbing) {
                        scrubbing = false;
                        final double end = scrubFraction;
                        scrubFraction = -1;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        final MessageObject playing = controller.getThisPeerMessage();
                        if (event.getActionMasked() == MotionEvent.ACTION_UP && playing != null && end >= 0) {
                            MediaController.getInstance().seekToProgress(playing, (float) end);
                        }
                        justScrubbedUntil = SystemClock.uptimeMillis() + 300;
                        invalidate();
                        return true;
                    }
                    if (event.getActionMasked() == MotionEvent.ACTION_UP && !longPressed) {
                        tap(SystemClock.uptimeMillis() < justScrubbedUntil);
                    }
                    return true;
                }
            }
            return tracking;
        }

        /** Play or pause this peer's music; anything else playing (or nothing) starts it (ProfileMusicHandler.tap). */
        private void tap(boolean justScrubbed) {
            final int action = ProfileMusicIsland.tapAction(controller.getSession(), justScrubbed);
            if (action == ProfileMusicIsland.TAP_NONE) {
                return;
            }
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (action == ProfileMusicIsland.TAP_TOGGLE) {
                final MessageObject playing = controller.getThisPeerMessage();
                if (playing != null) {
                    if (MediaController.getInstance().isMessagePaused()) {
                        MediaController.getInstance().playMessage(playing);
                    } else {
                        MediaController.getInstance().pauseMessage(playing);
                    }
                }
            } else if (onStart != null) {
                onStart.run();
            }
            controller.updateSession();
        }

        // ---- accessibility (ProfileMusicIslandView.swift:150-175, 400-424) ----

        void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            info.setClassName("android.widget.Button");
            info.setHintText(getString(isPlaying() ? R.string.AccActionPause : R.string.AccActionPlay));
            final ProfileMusicIsland.Session session = controller.getSession();
            if (session != null && session.isThisPeer) {
                final String value = ProfileMusicIsland.positionText(currentFraction(), session.duration);
                if (value != null && android.os.Build.VERSION.SDK_INT >= 30) {
                    info.setStateDescription(value);
                }
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            }
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.acc_action_profile_music_playlist, getString(R.string.ProfileMusicShowPlaylist)));
        }

        boolean performAccessibilityAction(int action) {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                tap(false);
                return true;
            }
            if (action == R.id.acc_action_profile_music_playlist) {
                if (onShowPlaylist != null) {
                    onShowPlaylist.run();
                }
                return true;
            }
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                // ±15 s on this peer's music; a stream's unknown duration has nowhere to seek to
                final MessageObject playing = controller.getThisPeerMessage();
                final double duration = playing != null ? playing.getDuration() : 0;
                if (playing == null || !(duration > 0) || Double.isInfinite(duration)) {
                    return true;
                }
                final double seconds = currentFraction() * duration + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 15 : -15);
                MediaController.getInstance().seekToProgress(playing, (float) (Math.min(Math.max(seconds, 0), duration) / duration));
                return true;
            }
            return false;
        }
    }
}
