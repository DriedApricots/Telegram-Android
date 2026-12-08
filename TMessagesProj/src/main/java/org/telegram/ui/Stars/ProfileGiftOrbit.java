package org.telegram.ui.Stars;

import java.util.ArrayList;
import java.util.Collections;

/**
 * The gifts' orbits around the profile's avatar, ported line for line from Telegram-iOS Profile v2
 * (ProfileMotion/Sources/ProfileOrbit.swift): three tilted rings, the drops keeping formation on them, the finger (a drop
 * taken at once and carried on a tether, or the rings spun), a thrown drop knocking the others and going round the avatar,
 * the drops' growth, presence, pull, dent, pop and jelly. Everything in points (dp), the page's coordinates; the caller
 * converts. The music (ProfileOrbitPulse) comes from the profile's music (org.telegram.ui.profilemusic).
 */
public final class ProfileGiftOrbit {

    /** A gift's orbit: a ring tilted towards the viewer, an ellipse on the screen (ProfileOrbit.swift:43-104). */
    public static final class Ring {
        /** The major semi-axis, points. */
        public final float radius;
        /** The ring's plane against the view ray, degrees: 0 edge-on, 90 face-on. */
        public final double tilt;
        /** The ring's turn in the screen's plane, degrees. */
        public final double roll;
        /** A drop's radius at rest on this ring, points. */
        public final float size;

        Ring(float radius, double tilt, double roll, float size) {
            this.radius = radius;
            this.tilt = tilt;
            this.roll = roll;
            this.size = size;
        }

        /** The ring's point at {@code angle} around (cx, cy): x, y on the screen, z the depth (nearest at π/2, below). */
        public void point(double angle, float cx, float cy, float[] out) {
            final double t = Math.toRadians(tilt), r = Math.toRadians(roll);
            final double x = Math.cos(angle) * radius;
            final double y = Math.sin(angle) * radius * Math.sin(t);
            final double z = Math.sin(angle) * radius * Math.cos(t);
            out[0] = (float) (cx + x * Math.cos(r) - y * Math.sin(r));
            out[1] = (float) (cy + x * Math.sin(r) + y * Math.cos(r));
            out[2] = (float) z;
        }

        /** The angle on the near half nearest to (px, py). */
        public double nearestFront(float px, float py, float cx, float cy) {
            double best = Math.PI / 2.0;
            double bestDistance = Double.MAX_VALUE;
            final float[] q = new float[3];
            for (int step = 0; step <= 72; ++step) {
                final double a = Math.PI * (0.08 + 0.84 * step / 72.0);
                point(a, cx, cy, q);
                final double distance = Math.hypot(q[0] - px, q[1] - py);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = a;
                }
            }
            return best;
        }

        /** The tangent at {@code angle}: screen points per radian. */
        public void tangent(double angle, float cx, float cy, float[] out) {
            final float[] ahead = new float[3], behind = new float[3];
            point(angle + 0.001, cx, cy, ahead);
            point(angle - 0.001, cx, cy, behind);
            out[0] = (ahead[0] - behind[0]) / 0.002f;
            out[1] = (ahead[1] - behind[1]) / 0.002f;
        }
    }

    /** Inner, middle, outer: they never cross, and their far halves go behind the avatar (ProfileOrbit.swift:56-60). */
    public static final Ring[] RINGS = {
        new Ring(96f, 30.0, 14.0, 30f),
        new Ring(138f, 26.0, -10.0, 26f),
        new Ring(176f, 22.0, 6.0, 22f)
    };

    /** The first gift on the middle ring, the second inner, the third outer, then around (ProfileOrbit.swift:64-66). */
    public static int ringIndex(int index) {
        return new int[] { 1, 0, 2 }[index % 3];
    }

    /** Smaller drops the more there are (ProfileOrbit.swift:211-216). */
    public static float crowdScale(int count) {
        if (count <= 3) {
            return 1f;
        }
        return Math.max(0.5f, 0.92f - 0.06f * (count - 4));
    }

    /** The tight tether a held drop follows the finger on: half at first, then a lag of about 55 pt (ProfileOrbit.swift:219-226). */
    static void tether(float w, float h, float[] out) {
        final float length = (float) Math.hypot(w, h);
        if (length <= 0.01f) {
            out[0] = out[1] = 0f;
            return;
        }
        final float k = (length - 55f * (float) Math.tanh(length / 110f)) / length;
        out[0] = w * k;
        out[1] = h * k;
    }

    /**
     * The music this frame (ProfileOrbit.swift:107-153, the prototype's {@code Music.Pulse}): filled by the profile's music
     * (ProfileMusicPulseSource), silence otherwise.
     */
    public static final class Pulse {
        public double on, beat, bass, energy;
        /** The last beats, the latest first: seconds since each, and its accent. */
        public double[] recentSince = new double[0], recentAccent = new double[0];

        /** The beats' springy push arriving {@code delay} late (a wave from the avatar), summed over the last beats. */
        public double ripple(double delay) {
            double sum = 0.0;
            for (int i = 0; i < recentSince.length; ++i) {
                final double lag = recentSince[i] - delay;
                if (lag <= 0.0 || lag >= 3.0) {
                    continue;
                }
                sum += Math.exp(-lag / 0.32) * Math.sin(lag * 13.0) * recentAccent[i];
            }
            return sum * on;
        }
    }

    public static final Pulse SILENCE = new Pulse();

    /** One drop's state on its orbit (ProfileOrbit.swift:229-305). */
    public static final class Satellite {
        public final long id;
        int index;
        final Ring ring;
        public final int ringIndex;
        public double angle;
        /** Along the ring, radians per second. */
        public double speed;
        /** Away from the ring, and its velocity. */
        float offsetX, offsetY, offsetZ, offsetVX, offsetVY, offsetVZ;
        /** 0 at rest, 1 three times as large. */
        double grow, growVelocity;
        /** A tap's pop: when (the orbit's time), NaN for none. */
        double pop = Double.NaN;
        float pullX, pullY, pullVX, pullVY;
        float velocityX, velocityY, lastX, lastY;
        boolean hasLast;
        float squashX, squashY;
        double jelly, jellyVelocity;
        float positionX, positionY, positionZ;
        float radius;
        boolean held, landing, launched;
        /** 0 gone, 1 here: a new drop springs in past 1, a removed one shrinks out. */
        public double presence, presenceVelocity;
        boolean leaving;
        /** Its distance from its place in the formation (formation()), and this frame's dent target (strike()). */
        double lag;
        float dentX, dentY;
        final Moment moment = new Moment();

        Satellite(long id, int index, double angle, double cruise) {
            this.id = id;
            this.index = index;
            this.ringIndex = ProfileGiftOrbit.ringIndex(index);
            this.ring = RINGS[ringIndex];
            this.angle = angle;
            this.speed = cruise;
        }
    }

    /** A drop this frame (ProfileOrbit.swift:308-333). */
    public static final class Moment {
        public long id;
        public float x, y;
        /** Depth: below 0 behind the avatar. The held drop is 500 in front of everything. */
        public float z;
        public float radius;
        /** The liquid lagging its motion, points. */
        public float pullX, pullY;
        /** A knock's dent. */
        public float squashX, squashY;
        /** A tap's pop, −1…1. */
        public double pop;
        /** Held: its sticker plays. */
        public boolean isPlaying;
        public double grow;
        public boolean held;
        /** Inner light with the beat, 0…1. */
        public double glow;
        /** 1 as usual, more with the bass and the beat. */
        public double liquid;
        public double beat;
        public double presence;
        public int ringIndex;
    }

    /** What a touch did (ProfileOrbit.swift:335-341): the page plays the haptics and opens a tapped gift. */
    public static final int EVENT_NONE = 0, EVENT_GRABBED = 1, EVENT_SPIN_STARTED = 2, EVENT_RELEASED = 3, EVENT_TAPPED = 4, EVENT_SPIN_RELEASED = 5, EVENT_SPIN_RELEASED_FAST = 6;
    /** The drop the last event was about. */
    public long eventId;

    public float centerX = 201f, centerY = 136f;
    /** The avatar is a body too: a thrown drop goes around it. */
    public float avatarRadius = 60f;
    /** Radians per second: a turn in about 18 s. 0 under Reduce Motion. */
    private double cruise = 0.35;
    /** Where a held drop may go. */
    public float boundsLeft = 0f, boundsTop = 0f, boundsRight = 402f, boundsBottom = 874f;
    /** Reduce Motion: the springs come to rest without overshoot, a tap does not bounce. */
    public boolean reduceMotion;

    private double direction = 1.0;
    private static final double MAX_SPEED = 8.0;
    /** The ring a spin is measured on: every ring turns by the same angle. */
    private static final float REFERENCE = 138f;
    /** A touch within this many drop radii takes the drop. */
    static final float REACH = 1.1f;
    /** A release this soon and this still is a tap (it opens the gift). */
    static final double TAP_DURATION = 0.5;

    public final ArrayList<Satellite> satellites = new ArrayList<>();
    private double crowd = 1.0;
    private double groove = 0.0;
    private double throb = 0.0;

    private static final int TOUCH_NONE = 0, TOUCH_SPIN = 1, TOUCH_HOLD = 2;
    private int touch = TOUCH_NONE;
    private Satellite holdSatellite;
    private double holdSince;
    private float translationW, translationH, lastTranslationW;
    /**
     * The spin the finger asked for and the rings have not turned yet, radians (an Android addition, the user's request:
     * on iOS the near side follows the finger at once, ProfileOrbit.swift:841-847; here the rings take up the finger's
     * turn over SPIN_FOLLOW seconds, so they speed up behind it instead of jumping, and the rest goes on after a release).
     */
    private double spinPending;
    private static final double SPIN_FOLLOW = 0.08;

    /** The arrival spring's stiffness and damping (mass 1), ProfileOrbit.swift:398-399. */
    public static final double PRESENCE_STIFFNESS = 160.0;
    public static final double PRESENCE_DAMPING = 9.5;

    private final ArrayList<Moment> moments = new ArrayList<>();
    private final float[] p3 = new float[3], t2 = new float[2];

    public void setCruise(double cruise) {
        // only a change resets the speeds: the view sets it every frame, which cut every fling short at once
        if (this.cruise == cruise) {
            return;
        }
        this.cruise = cruise;
        for (Satellite s : satellites) {
            s.speed = cruise * direction;
        }
    }

    /**
     * The gifts on the orbits, in order (ProfileOrbit.swift:435-468). Kept ids keep their place; new ones spring in a third
     * of the circle apart, then opposite their ring's partner; removed ones shrink out.
     */
    public void setIds(long[] ids) {
        for (Satellite s : satellites) {
            int index = -1;
            for (int i = 0; i < ids.length; ++i) {
                if (ids[i] == s.id) {
                    index = i;
                    break;
                }
            }
            if (index >= 0) {
                s.index = index;
                s.leaving = false;
            } else {
                s.leaving = true;
            }
        }
        double base = 0.6;
        Satellite first = null;
        for (Satellite s : satellites) {
            if (!s.leaving && s.index == 0) {
                first = s;
                break;
            }
        }
        if (first == null) {
            for (Satellite s : satellites) {
                if (!s.leaving) {
                    first = s;
                    break;
                }
            }
        }
        if (first != null) {
            base = first.angle;
        }
        for (int index = 0; index < ids.length; ++index) {
            final long id = ids[index];
            boolean firstOccurrence = true;
            for (int j = 0; j < index; ++j) {
                if (ids[j] == id) {
                    firstOccurrence = false;
                    break;
                }
            }
            if (!firstOccurrence || find(id) != null) {
                continue;
            }
            Satellite partner = null;
            for (Satellite s : satellites) {
                if (!s.leaving && s.index == index - 3) {
                    partner = s;
                    break;
                }
            }
            final double angle = partner != null ? partner.angle + Math.PI : base + 2.0 * Math.PI / 3.0 * (index % 3);
            satellites.add(new Satellite(id, index, angle, cruise * direction));
        }
        if (touch == TOUCH_HOLD && holdSatellite != null && holdSatellite.leaving) {
            touch = TOUCH_NONE;
            holdSatellite = null;
        }
        Collections.sort(satellites, (a, b) -> {
            if (a.leaving != b.leaving) {
                return a.leaving ? 1 : -1;
            }
            return Integer.compare(a.index, b.index);
        });
    }

    public Satellite find(long id) {
        for (Satellite s : satellites) {
            if (s.id == id) {
                return s;
            }
        }
        return null;
    }

    // ---- the frame (ProfileOrbit.swift:500-647) ----

    public ArrayList<Moment> step(double rawDt, double now, Pulse pulse) {
        // A long pause is no reason to fly half a turn at once.
        final double dt = Math.min(Math.max(rawDt, 0.0), 1.0 / 30.0);

        final Satellite held = touch == TOUCH_HOLD ? holdSatellite : null;
        if (spinPending != 0.0) {
            // the near side follows the finger at once (ProfileOrbit.swift:841-847; the user did not want a catching up)
            final double turn = spinPending;
            spinPending = 0.0;
            for (Satellite s : satellites) {
                if (s != held) {
                    s.angle -= turn;
                }
            }
        }
        formation();
        int members = 0;
        for (Satellite s : satellites) {
            if (!s.leaving) members++;
        }
        final double tightness = crowdScale(Math.max(members, 1));
        crowd += (tightness - crowd) * (1.0 - Math.exp(-dt / 0.4));
        final double grooveTarget = cruise * direction * pulse.on * 0.35 * pulse.energy;
        groove += (grooveTarget - groove) * (1.0 - Math.exp(-dt / 0.4));
        throb += (pulse.on * pulse.beat - throb) * (1.0 - Math.exp(-dt / 0.08));

        for (Satellite s : satellites) {
            s.held = s == held;
            if (!s.held && !s.landing) {
                if (touch != TOUCH_SPIN) {
                    // Back to the common speed, corrected towards its place in the formation; never to a stop.
                    final double correction = Math.min(Math.max(-0.6 * s.lag, -0.55), 0.55);
                    final double target = cruise * direction * (1.0 + correction * (cruise > 0.0 ? 1.0 : 0.0));
                    s.speed += (target - s.speed) * (1.0 - Math.exp(-dt / 0.9));
                }
                s.speed = Math.min(Math.max(s.speed, -MAX_SPEED), MAX_SPEED);
                s.angle += (s.speed + groove) * dt;
            }

            // Growing overshoots, like jelly; under Reduce Motion no spring overshoots.
            final boolean rm = reduceMotion;
            s.growVelocity += (200.0 * ((s.held ? 1.0 : 0.0) - s.grow) - (rm ? damping(200.0) : 15.0) * s.growVelocity) * dt;
            s.grow += s.growVelocity * dt;
            // Arriving overshoots, leaving does not.
            s.presenceVelocity += (PRESENCE_STIFFNESS * ((s.leaving ? 0.0 : 1.0) - s.presence) - (rm ? damping(PRESENCE_STIFFNESS) : (s.leaving ? 14.0 : PRESENCE_DAMPING)) * s.presenceVelocity) * dt;
            s.presence += s.presenceVelocity * dt;
            if (s.leaving) {
                s.presence = Math.max(s.presence, 0.0);
            }
            final float lift = (float) Math.min(Math.max(s.grow, 0.0), 1.0);

            // The drop follows the touch tether, softly held at the edges. On release its offset springs back.
            s.ring.point(s.angle, centerX, centerY, p3);
            final float homeX = p3[0], homeY = p3[1], homeZ = p3[2];
            float targetX = 0f, targetY = 0f, targetZ = 0f;
            if (s.held) {
                final float margin = s.radius * 0.45f;
                tether(translationW, translationH, t2);
                final float px = softenAxis(homeX + t2[0] - 34f * lift, boundsLeft + margin, boundsRight - margin);
                final float py = softenAxis(homeY + t2[1] - 46f * lift, boundsTop + margin, boundsBottom - margin);
                targetX = px - homeX;
                targetY = py - homeY;
                targetZ = Math.max(0f, 40f - homeZ);
            }
            final float k = s.held ? 260f : 90f;
            final float c = s.held ? (rm ? (float) damping(260.0) : 26f) : (rm ? (float) damping(90.0) : 9f);
            final float cdt = (float) dt;
            s.offsetVX += (targetX - s.offsetX) * (k * cdt) - s.offsetVX * (c * cdt);
            s.offsetVY += (targetY - s.offsetY) * (k * cdt) - s.offsetVY * (c * cdt);
            s.offsetVZ += (targetZ - s.offsetZ) * (k * cdt) - s.offsetVZ * (c * cdt);
            s.offsetX += s.offsetVX * cdt;
            s.offsetY += s.offsetVY * cdt;
            s.offsetZ += s.offsetVZ * cdt;
            s.positionX = homeX + s.offsetX;
            s.positionY = homeY + s.offsetY;
            s.positionZ = homeZ + s.offsetZ;

            double beatPulse = 0.0;
            if (!s.held && pulse.on > 0.001) {
                beatPulse = pulse.ripple(Math.hypot(homeX - centerX, homeY - centerY) / 650.0);
            }
            final double stiffness = 170.0 - 35.0 * s.ringIndex;
            s.jellyVelocity += (stiffness * (throb - s.jelly) - (rm ? damping(stiffness) : 12.0) * s.jellyVelocity) * dt;
            s.jelly += s.jellyVelocity * dt;
            // Back on its ring: it knocks no more.
            final double offsetLength = length3(s.offsetX, s.offsetY, s.offsetZ);
            final double offsetSpeed = length3(s.offsetVX, s.offsetVY, s.offsetVZ);
            if (s.launched && offsetLength < 3.0 && offsetSpeed < 30.0) {
                s.launched = false;
            }
            if (s.landing && Math.abs(s.grow) < 0.025 && Math.abs(s.growVelocity) < 0.3 && offsetLength < 3.0 && offsetSpeed < 30.0) {
                s.landing = false;
            }

            // Perspective: smaller behind the avatar, larger in front; none on the held drop.
            final double depth = homeZ / s.ring.radius;
            final double perspective = 1.0 + 0.32 * depth * (1.0 - lift);
            s.radius = (float) (s.ring.size * crowd * (1.0 + 2.0 * lift) * perspective * Math.max(s.presence, 0.0) * (1.0 + 0.12 * beatPulse + 0.02 * pulse.on * pulse.bass));
        }
        for (int i = satellites.size() - 1; i >= 0; --i) {
            final Satellite s = satellites.get(i);
            if (s.leaving && s.presence < 0.02) {
                if (s == holdSatellite) {
                    holdSatellite = null;
                    touch = TOUCH_NONE;
                }
                satellites.remove(i);
            }
        }

        strike(dt);

        moments.clear();
        for (Satellite s : satellites) {
            final float px = s.positionX, py = s.positionY;
            // Screen velocity, smoothed over frames.
            if (s.hasLast && dt > 0.0) {
                final float rawX = (float) ((px - s.lastX) / dt), rawY = (float) ((py - s.lastY) / dt);
                final float kv = (float) (1.0 - Math.exp(-dt / 0.05));
                s.velocityX += (rawX - s.velocityX) * kv;
                s.velocityY += (rawY - s.velocityY) * kv;
            }
            s.lastX = px;
            s.lastY = py;
            s.hasLast = true;

            // The liquid lags: its pull springs towards minus the velocity; a held drop is also stretched home.
            float lagX = -s.velocityX * 0.03f, lagY = -s.velocityY * 0.03f;
            if (s.held) {
                final float away = (float) Math.hypot(s.offsetX, s.offsetY);
                if (away > 1f) {
                    final float tension = Math.min(away / 220f, 1f) * s.radius * 0.4f;
                    lagX -= s.offsetX / away * tension;
                    lagY -= s.offsetY / away * tension;
                }
            }
            final float cdt = (float) dt;
            final float pullDamping = reduceMotion ? (float) damping(170.0) : 9f;
            s.pullVX += (170f * (lagX - s.pullX) - pullDamping * s.pullVX) * cdt;
            s.pullVY += (170f * (lagY - s.pullY) - pullDamping * s.pullVY) * cdt;
            s.pullX += s.pullVX * cdt;
            s.pullY += s.pullVY * cdt;

            double bounce = 0.0;
            if (!Double.isNaN(s.pop)) {
                final double t = now - s.pop;
                bounce = Math.exp(-6.0 * t) * Math.sin(16.0 * t);
                if (t > 1.5) {
                    s.pop = Double.NaN;
                }
            }

            final Moment m = s.moment;
            m.id = s.id;
            m.x = px;
            m.y = py;
            m.z = s.positionZ + (s.held || s.landing ? 500f : 0f);
            m.radius = (float) (s.radius * (1.0 + 0.1 * bounce));
            m.pullX = s.pullX;
            m.pullY = s.pullY;
            m.squashX = s.squashX;
            m.squashY = s.squashY;
            m.pop = bounce;
            m.isPlaying = s.held;
            m.grow = s.grow;
            m.held = s.held;
            m.glow = Math.min(0.25 * pulse.on * pulse.bass + 0.55 * throb, 1.0);
            m.liquid = Math.min(1.0 + 0.4 * pulse.on * pulse.bass + 0.5 * Math.abs(s.jelly), 1.5);
            m.beat = throb;
            m.presence = s.presence;
            m.ringIndex = s.ringIndex;
            moments.add(m);
        }
        Collections.sort(moments, (a, b) -> Float.compare(a.z, b.z));
        return moments;
    }

    /** A little past critical damping for a unit-mass spring of stiffness k: no overshoot under Reduce Motion. */
    static double damping(double k) {
        return 2.2 * Math.sqrt(k);
    }

    private static double length3(float x, float y, float z) {
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** Whether anything still moves (ProfileOrbit.swift:655-669). With a cruise, always. */
    public boolean isMoving() {
        if (touch != TOUCH_NONE) {
            return true;
        }
        if (cruise != 0.0) {
            return !satellites.isEmpty();
        }
        for (Satellite s : satellites) {
            if (Math.abs(s.speed) > 1e-3 || length3(s.offsetX, s.offsetY, s.offsetZ) > 0.05 || length3(s.offsetVX, s.offsetVY, s.offsetVZ) > 0.5
                || Math.abs(s.grow) > 1e-3 || Math.abs(s.growVelocity) > 1e-2 || Math.abs(s.presence - (s.leaving ? 0.0 : 1.0)) > 1e-3
                || Math.abs(s.presenceVelocity) > 1e-2 || Math.hypot(s.pullX, s.pullY) > 0.05 || Math.hypot(s.pullVX, s.pullVY) > 0.5
                || !Double.isNaN(s.pop) || Math.abs(s.jelly) > 1e-3 || Math.hypot(s.squashX, s.squashY) > 1e-3) {
                return true;
            }
        }
        return false;
    }

    /** A coordinate softly held at the edges: no more than about 16 pt past them (ProfileOrbit.swift:672-690). */
    private static float softenAxis(float v, float lo, float hi) {
        if (v < lo) {
            return lo - 16f * (float) Math.tanh((lo - v) / 16f);
        }
        if (v > hi) {
            return hi + 16f * (float) Math.tanh((v - hi) / 16f);
        }
        return v;
    }

    /** How far each drop is from its place in the formation, radians, > 0 ahead along the motion (ProfileOrbit.swift:698-728). */
    private void formation() {
        final ArrayList<Satellite> order = new ArrayList<>();
        for (Satellite s : satellites) {
            s.lag = 0.0;
            if (!s.leaving) order.add(s);
        }
        final int n = order.size();
        if (n <= 1) {
            return;
        }
        final double share = 2.0 * Math.PI / n;
        Collections.sort(order, (a, b) -> Double.compare(wrap(a.angle), wrap(b.angle)));
        double sx = 0.0, sy = 0.0;
        for (int k = 0; k < n; ++k) {
            final Satellite s = order.get(k);
            sx += Math.cos(s.angle - share * k);
            sy += Math.sin(s.angle - share * k);
        }
        final double phase = Math.atan2(sy, sx);
        for (int k = 0; k < n; ++k) {
            final Satellite s = order.get(k);
            s.lag = wrap(s.angle - phase - share * k) * direction;
        }
    }

    private static double wrap(double a) {
        double x = a % (2.0 * Math.PI);
        if (x > Math.PI) {
            x -= 2.0 * Math.PI;
        }
        if (x <= -Math.PI) {
            x += 2.0 * Math.PI;
        }
        return x;
    }

    /** A thrown drop knocks others on its depth with a damped spring, and goes around the avatar (ProfileOrbit.swift:731-788). */
    private void strike(double dt) {
        if (dt <= 0.0) {
            return;
        }
        for (Satellite s : satellites) {
            s.dentX = s.dentY = 0f;
        }
        for (Satellite a : satellites) {
            if (!a.launched || a.held) continue;
            for (Satellite b : satellites) {
                if (b == a || b.held) continue;
                final float gap = a.radius + b.radius + 4f;
                final float depth = 1f - Math.min(Math.abs(a.positionZ - b.positionZ) / (gap * 1.5f), 1f);
                if (depth <= 0f) continue;
                float dx = b.positionX - a.positionX, dy = b.positionY - a.positionY;
                float distance = (float) Math.hypot(dx, dy);
                if (distance < 0.01f) {
                    dx = 1f;
                    dy = 0f;
                    distance = 0.01f;
                }
                final float overlap = gap - distance;
                if (overlap <= 0f) continue;
                final float nx = dx / distance, ny = dy / distance;
                final float closing = (b.offsetVX - a.offsetVX) * nx + (b.offsetVY - a.offsetVY) * ny;
                final float force = (260f * overlap - 40f * Math.min(closing, 0f)) * depth;
                push(a, nx * -force * 0.5f, ny * -force * 0.5f, dt);
                push(b, nx * force * 0.5f, ny * force * 0.5f, dt);
                final float dent = Math.min(overlap / Math.max(Math.min(a.radius, b.radius), 1f), 0.3f);
                a.dentX += nx * dent;
                a.dentY += ny * dent;
                b.dentX -= nx * dent;
                b.dentY -= ny * dent;
            }
            if (Math.abs(a.positionZ) >= avatarRadius) continue;
            final float dx = a.positionX - centerX, dy = a.positionY - centerY;
            final float distance = Math.max((float) Math.hypot(dx, dy), 0.01f);
            final float overlap = avatarRadius + a.radius * 0.7f - distance;
            if (overlap > 0f) {
                final float nx = dx / distance, ny = dy / distance;
                final float closing = a.offsetVX * nx + a.offsetVY * ny;
                final float force = 260f * overlap - 40f * Math.min(closing, 0f);
                push(a, nx * force, ny * force, dt);
            }
        }
        // The dent springs, so it does not flicker at the touching point.
        final float k = (float) (1.0 - Math.exp(-dt / 0.08));
        for (Satellite s : satellites) {
            s.squashX += (s.dentX - s.squashX) * k;
            s.squashY += (s.dentY - s.squashY) * k;
        }
    }

    /** A knock, pt/s²: half of its part along the ring goes into the drop's speed, the rest into its offset (ProfileOrbit.swift:791-800). */
    private void push(Satellite s, float fx, float fy, double dt) {
        s.ring.tangent(s.angle, centerX, centerY, t2);
        final float length = Math.max((float) Math.hypot(t2[0], t2[1]), 1f);
        final float tx = t2[0] / length, ty = t2[1] / length;
        final float along = fx * tx + fy * ty;
        s.speed += along / length * 0.5 * dt;
        final float acrossX = fx - tx * along * 0.5f, acrossY = fy - ty * along * 0.5f;
        s.offsetVX += acrossX * (float) dt;
        s.offsetVY += acrossY * (float) dt;
    }

    // ---- the finger (ProfileOrbit.swift:802-923) ----

    /** The drop a touch at (x, y) takes: within REACH radii, the nearest by depth; the avatar covers the ones behind it. */
    public Satellite hit(float x, float y) {
        final boolean onAvatar = Math.hypot(x - centerX, y - centerY) < avatarRadius;
        Satellite best = null;
        for (Satellite s : satellites) {
            if (s.leaving || s.presence <= 0.5 || (onAvatar && s.positionZ < 0f) || Math.hypot(x - s.positionX, y - s.positionY) >= s.radius * REACH) continue;
            if (best == null || s.positionZ > best.positionZ) {
                best = s;
            }
        }
        return best;
    }

    /** The finger moved: its first call takes a drop or starts a spin (and returns which); later ones carry it. */
    public int drag(float translationW, float translationH, float startX, float startY, double now) {
        int event = EVENT_NONE;
        if (touch == TOUCH_NONE) {
            final Satellite hit = hit(startX, startY);
            if (hit != null) {
                touch = TOUCH_HOLD;
                holdSatellite = hit;
                holdSince = now;
                hit.speed = 0.0;
                hit.launched = false;
                hit.landing = false;
                eventId = hit.id;
                event = EVENT_GRABBED;
            } else {
                touch = TOUCH_SPIN;
                for (Satellite s : satellites) {
                    s.speed = 0.0;
                    s.landing = false;
                }
                event = EVENT_SPIN_STARTED;
            }
            lastTranslationW = 0f;
        }
        this.translationW = translationW;
        this.translationH = translationH;
        if (touch == TOUCH_SPIN) {
            // The near side follows the finger.
            spinPending += (translationW - lastTranslationW) / REFERENCE;
        }
        lastTranslationW = translationW;
        return event;
    }

    /** The finger lifted: (vx, vy) points per second. */
    public int release(float translationW, float translationH, float vx, float vy, double now) {
        final int was = touch;
        final Satellite s = holdSatellite;
        touch = TOUCH_NONE;
        holdSatellite = null;
        if (was == TOUCH_HOLD && s != null) {
            final boolean tapSized = Math.hypot(translationW, translationH) < 8.0;
            // Back to the nearest place on the near half, the offset recomputed from it so the drop does not jump.
            s.angle = s.ring.nearestFront(s.positionX, s.positionY, centerX, centerY);
            s.ring.point(s.angle, centerX, centerY, p3);
            s.offsetX = s.positionX - p3[0];
            s.offsetY = s.positionY - p3[1];
            s.offsetZ = s.positionZ - p3[2];

            // The finger's velocity along the ring becomes the drop's speed; the rest a flight back to it.
            s.ring.tangent(s.angle, centerX, centerY, t2);
            final float tx = t2[0], ty = t2[1];
            final float along = (vx * tx + vy * ty) / Math.max(tx * tx + ty * ty, 1f);
            s.speed = Math.min(Math.max(along, -MAX_SPEED), MAX_SPEED);
            float restX = vx - tx * along, restY = vy - ty * along;
            final float restSpeed = (float) Math.hypot(restX, restY);
            if (restSpeed > 1500f) {
                restX *= 1500f / restSpeed;
                restY *= 1500f / restSpeed;
            }
            s.offsetVX = restX;
            s.offsetVY = restY;
            s.offsetVZ = 0f;
            s.launched = true;
            eventId = s.id;
            if (now - holdSince < TAP_DURATION && tapSized) {
                if (!reduceMotion) {
                    s.pop = now;
                }
                return EVENT_TAPPED;
            }
            return EVENT_RELEASED;
        } else if (was == TOUCH_SPIN) {
            final double speed = Math.min(Math.max(-vx / REFERENCE, -MAX_SPEED), MAX_SPEED);
            for (Satellite sat : satellites) {
                sat.speed = speed;
            }
            if (Math.abs(speed) > 0.25) {
                direction = speed > 0.0 ? 1.0 : -1.0;
            }
            return Math.abs(vx) > 300f ? EVENT_SPIN_RELEASED_FAST : EVENT_SPIN_RELEASED;
        }
        return EVENT_NONE;
    }

    /** The gesture ended without a release: a held drop goes back to the near half of its ring without the finger's speed. */
    public void cancelTouch() {
        if (touch == TOUCH_HOLD && holdSatellite != null) {
            final Satellite s = holdSatellite;
            s.angle = s.ring.nearestFront(s.positionX, s.positionY, centerX, centerY);
            s.ring.point(s.angle, centerX, centerY, p3);
            s.offsetX = s.positionX - p3[0];
            s.offsetY = s.positionY - p3[1];
            s.offsetZ = s.positionZ - p3[2];
            s.offsetVX = s.offsetVY = s.offsetVZ = 0f;
            s.speed = 0.0;
        }
        touch = TOUCH_NONE;
        holdSatellite = null;
    }

    /** A finger holds a drop or spins the rings. */
    public boolean hasTouch() {
        return touch != TOUCH_NONE;
    }

    public boolean isHolding() {
        return touch == TOUCH_HOLD;
    }
}
