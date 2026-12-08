package org.telegram.ui.Stars;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.LongSparseArray;
import android.view.View;

import org.telegram.messenger.ImageReceiver;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.AnimatedEmojiDrawable;

import java.util.ArrayList;

/**
 * The gift's symbol for its drop's stars, ported from Telegram-iOS Profile v2 (ProfileScreen/Sources/ProfileGiftSymbolAtlas.swift):
 * the pattern's first frame as an alpha atlas of 64, 32 and 16 px levels in a row, 2 px apart (118 × 64, the shader's
 * stars()). Made once per file and kept.
 */
public final class ProfileGiftSymbolAtlas {

    public static final int WIDTH = 118, HEIGHT = 64;

    private static final LongSparseArray<Bitmap> atlases = new LongSparseArray<>();

    /** A pattern being loaded: its drawable, attached to the view that waits for it. */
    private static final class Pending {
        AnimatedEmojiDrawable drawable;
        final ArrayList<View> views = new ArrayList<>();
    }

    private static final LongSparseArray<Pending> pending = new LongSparseArray<>();
    private static Bitmap scratch;
    private static Canvas scratchCanvas;

    /** The atlas of the pattern, or null while it loads (the view is redrawn as frames come; call again then). */
    public static Bitmap get(int account, long documentId, TLRPC.Document document, View view) {
        if (documentId == 0) {
            return null;
        }
        final Bitmap ready = atlases.get(documentId);
        if (ready != null) {
            return ready;
        }
        Pending p = pending.get(documentId);
        if (p == null) {
            p = new Pending();
            p.drawable = document != null
                ? AnimatedEmojiDrawable.make(account, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, document)
                : AnimatedEmojiDrawable.make(account, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, documentId);
            pending.put(documentId, p);
        }
        if (!p.views.contains(view)) {
            p.views.add(view);
            p.drawable.addView(view);
        }
        final ImageReceiver receiver = p.drawable.getImageReceiver();
        final Bitmap frame = receiver == null ? null : receiver.getBitmap();
        if (frame == null || frame.isRecycled()) {
            // drawn, it loads and decodes its first frame
            if (scratch == null) {
                scratch = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
                scratchCanvas = new Canvas(scratch);
            }
            p.drawable.setBounds(0, 0, 64, 64);
            p.drawable.draw(scratchCanvas);
            return null;
        }
        final Bitmap atlas = makeAtlas(frame);
        atlases.put(documentId, atlas);
        for (View v : p.views) {
            p.drawable.removeView(v);
        }
        pending.remove(documentId);
        return atlas;
    }

    /** A view no longer waits for its patterns. */
    public static void forget(View view) {
        for (int i = pending.size() - 1; i >= 0; --i) {
            final Pending p = pending.valueAt(i);
            if (p.views.remove(view)) {
                p.drawable.removeView(view);
            }
            if (p.views.isEmpty()) {
                pending.removeAt(i);
            }
        }
    }

    private static Bitmap makeAtlas(Bitmap image) {
        final Bitmap atlas = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(atlas);
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final Rect src = new Rect(0, 0, image.getWidth(), image.getHeight());
        // the levels sit at the top of the atlas
        final int[][] levels = { { 0, 64 }, { 66, 32 }, { 100, 16 } };
        final RectF dst = new RectF();
        for (int[] level : levels) {
            dst.set(level[0], 0, level[0] + level[1], level[1]);
            canvas.drawBitmap(image, src, dst, paint);
        }
        return atlas;
    }
}
