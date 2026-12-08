package org.telegram.ui.Stars;

/**
 * The gift's symbol repeated in its drop, a snow globe, ported line for line from Telegram-iOS Profile v2
 * (ProfileMotion/Sources/ProfileGiftSparkles.swift): the stars drift on a slow flow, turn and twinkle; shaken, they swirl
 * up and settle slowly. Positions are in drop radii from its middle.
 */
public final class ProfileGiftSparkles {

    static final class Star {
        float x, y;
        float vx, vy;
        /** In drop radii. */
        double size;
        double phase, tilt, spin, rate;
        /** In front of the gift, or behind it. */
        boolean front;
        double weight;
        /** Stays in a held drop: half as many stars there, each three times as large. */
        boolean keep;
    }

    /** At most this many stars: the shaders' arrays hold 16 × 8 numbers. */
    public static final int MAX = 16;

    final Star[] stars;

    private boolean hasLast;
    private float lastX, lastY;
    private float velocityX, velocityY, accelerationX, accelerationY;
    /** How stirred the globe is: shaking raises it, it settles by itself. */
    double stir;
    /** The stars keep this far from the wall. */
    private static final double WALL = 0.78;

    private long rng;

    private double random() {
        rng = rng * 6364136223846793005L + 1442695040888963407L;
        return (double) (rng >>> 11) / (double) (1L << 53);
    }

    public ProfileGiftSparkles() {
        this(16, 7);
    }

    public ProfileGiftSparkles(int count, long seed) {
        rng = seed;
        stars = new Star[Math.min(count, MAX)];
        for (int i = 0; i < stars.length; ++i) {
            final double angle = random() * 2.0 * Math.PI;
            final double r = 0.15 + 0.62 * Math.sqrt(random());
            final boolean big = random() < 0.3;
            final Star s = new Star();
            s.x = (float) (Math.cos(angle) * r);
            s.y = (float) (Math.sin(angle) * r);
            s.size = big ? 0.085 + 0.03 * random() : 0.055 + 0.025 * random();
            s.phase = random() * 2.0 * Math.PI;
            s.tilt = (random() - 0.5) * 0.9;
            s.spin = (random() - 0.5) * 0.5;
            s.rate = 0.5 + 0.5 * random();
            s.front = i % 3 != 0;
            s.weight = big ? 1.3 : 0.9;
            s.keep = i % 2 == 0;
            stars[i] = s;
        }
    }

    private final float[] spreadX = new float[MAX], spreadY = new float[MAX];

    /** {@code grow}: how large the drop is; {@code kick}: a beat stirs the globe. Center and radius in points. */
    public void step(double rawDt, float centerX, float centerY, float radius, double grow, double kick) {
        final double dt = Math.min(Math.max(rawDt, 0.0), 1.0 / 30.0);
        try {
            if (dt <= 0.0 || !hasLast || radius <= 1f) {
                return;
            }

            // The drop's velocity and acceleration, smoothed over frames.
            final float rawX = (float) ((centerX - lastX) / dt), rawY = (float) ((centerY - lastY) / dt);
            final float previousX = velocityX, previousY = velocityY;
            final float kv = (float) (1.0 - Math.exp(-dt / 0.03));
            velocityX += (rawX - velocityX) * kv;
            velocityY += (rawY - velocityY) * kv;
            final float ka = (float) (1.0 - Math.exp(-dt / 0.05));
            accelerationX += ((velocityX - previousX) / (float) dt - accelerationX) * ka;
            accelerationY += ((velocityY - previousY) / (float) dt - accelerationY) * ka;

            // Inertia against the drop's acceleration, in radii.
            final double inertia = 0.9 / radius;
            final double pushX = -accelerationX * inertia, pushY = -accelerationY * inertia;
            // Shaking stirs the globe; it calms down in about three seconds.
            final double shake = Math.hypot(accelerationX, accelerationY) / radius;
            stir = Math.min(stir + shake * dt * 0.08, 1.0);
            stir = Math.max(stir, 0.22 * kick);
            stir *= Math.exp(-dt / 1.6);

            // The stars keep apart and off the gift in the middle; a held drop has fewer, with more room each.
            final double big = Math.min(Math.max(grow, 0.0), 1.0);
            final double reach = 0.34 + 0.18 * big;
            for (int i = 0; i < stars.length; ++i) {
                spreadX[i] = spreadY[i] = 0f;
            }
            for (int i = 0; i < stars.length; ++i) {
                if (!(stars[i].keep || big < 0.5)) continue;
                for (int j = i + 1; j < stars.length; ++j) {
                    if (!(stars[j].keep || big < 0.5)) continue;
                    final double dx = stars[i].x - stars[j].x;
                    final double dy = stars[i].y - stars[j].y;
                    final double d = Math.max(Math.hypot(dx, dy), 0.001);
                    if (d >= reach) continue;
                    final double f = (reach - d) / reach * 2.4;
                    spreadX[i] += (float) (dx / d * f);
                    spreadY[i] += (float) (dy / d * f);
                    spreadX[j] -= (float) (dx / d * f);
                    spreadY[j] -= (float) (dy / d * f);
                }
            }

            for (int i = 0; i < stars.length; ++i) {
                final Star star = stars[i];
                final double px = star.x, py = star.y;
                final double r = Math.hypot(px, py);
                // At rest a faint flow around, a touch faster at the wall; stirred, a whirl with eddies of each star's own.
                final double swirl = 0.08 + 0.9 * stir;
                double flowX = -py * swirl;
                double flowY = px * swirl;
                if (stir > 0.02) {
                    final double eddy = Math.sin(px * 5.0 + star.phase * 3.0) * Math.cos(py * 4.0 - star.phase);
                    flowX += eddy * 1.2 * stir;
                    flowY += Math.cos(px * 4.0 + star.phase) * 1.2 * stir;
                }
                // Viscosity: at rest a star settles on the flow at once; in the whirl it is freer.
                final double drag = 3.0 - 1.8 * stir;
                double ax = pushX * star.weight + (flowX - star.vx) * drag;
                double ay = pushY * star.weight + (flowY - star.vy) * drag;
                // Snow is heavier than the liquid: it sinks a little while the globe is calm; away from each other and the gift.
                ay += 0.03 * star.weight * (1.0 - stir);
                ax += spreadX[i];
                ay += spreadY[i];
                final double gift = 0.36 + 0.06 * big;
                if (r < gift && r > 0.001) {
                    ax += px / r * (gift - r) * 6.0;
                    ay += py / r * (gift - r) * 6.0;
                }
                // The wall is a soft spring.
                if (r > WALL) {
                    final double over = r - WALL;
                    ax -= px / r * over * 90.0;
                    ay -= py / r * over * 90.0;
                }
                star.vx += (float) (ax * dt);
                star.vy += (float) (ay * dt);
                final float speed = (float) Math.hypot(star.vx, star.vy);
                if (speed > 5f) {
                    star.vx *= 5f / speed;
                    star.vy *= 5f / speed;
                }
                star.x += star.vx * (float) dt;
                star.y += star.vy * (float) dt;
                // Never through the glass.
                final float out = (float) Math.hypot(star.x, star.y);
                if (out > 0.88f) {
                    star.x *= 0.88f / out;
                    star.y *= 0.88f / out;
                }
            }
        } finally {
            lastX = centerX;
            lastY = centerY;
            hasLast = true;
        }
    }

    /**
     * The stars this frame for the drop's shaders, into {@code out} (MAX × 8): eight numbers a star (x, y from the drop's
     * middle and the size in the units of {@code radius}, the turn's cos and sin, the icon's and the halo's opacity, 1 in
     * front of the gift). Returns how many numbers are used; nothing left: one star far away.
     */
    public int packed(float radius, double time, double grow, double beat, float[] out) {
        final double big = Math.min(Math.max(grow, 0.0), 1.0);
        int n = 0;
        for (Star star : stars) {
            final double presence = star.keep ? 1.0 : 1.0 - big;
            if (presence < 0.02) {
                continue;
            }
            final double twinkle = Math.min((0.5 + 0.5 * Math.sin(time * star.rate + star.phase)) * presence * (1.0 + 0.8 * beat), 1.0);
            final double size = star.size * radius * (0.8 + 0.2 * twinkle) * (star.keep ? 1.0 + 2.0 * big : 1.0) * (1.0 + 0.45 * beat);
            final double spread = radius * (1.0 + 0.1 * beat);
            final double angle = -(star.tilt + star.spin * time);
            out[n++] = (float) (star.x * spread);
            out[n++] = (float) (star.y * spread);
            out[n++] = (float) size;
            out[n++] = (float) Math.cos(angle);
            out[n++] = (float) Math.sin(angle);
            out[n++] = (float) ((0.35 + 0.55 * twinkle) * presence);
            out[n++] = (float) (0.4 * twinkle);
            out[n++] = star.front ? 1f : 0f;
        }
        if (n == 0) {
            out[n++] = 1e4f;
            out[n++] = 1e4f;
            out[n++] = 1f;
            out[n++] = 1f;
            out[n++] = 0f;
            out[n++] = 0f;
            out[n++] = 0f;
            out[n++] = 0f;
        }
        for (int i = n; i < out.length; ++i) {
            out[i] = 0f;
        }
        return n;
    }
}
