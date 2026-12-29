package com.xstrike.blackops;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;

/** Single-view raycasting FPS: menu, shop, missions, AI, touch controls, local save. */
public class GameView extends View {
    private static final int MENU = 0, PLAY = 1, PAUSE = 2, SHOP = 3, RESULT = 4;

    private static final String[] MISSION = {"DEAD HARBOR", "DUST PROTOCOL", "SILENT CANOPY"};
    private static final int[][] WALL = {{90, 110, 125}, {170, 130, 80}, {70, 115, 75}};
    private static final String[][] MAPS = {
        {"################", "#P.....#.......#", "#.##...#..E....#", "#.##......###..#",
         "#.....E........#", "####..###..##..#", "#.........E#...#", "#..##..........#",
         "#..#....E...##X#", "################"},
        {"################", "#P...#.....E...#", "#....#.###.....#", "#..........#E..#",
         "###.####...#...#", "#...E..#.......#", "#.##...#..####.#", "#.#..E.....E...#",
         "#......##.....X#", "################"},
        {"################", "#P..#....#..E..#", "#.......E......#", "#.#..##....##..#",
         "#.#......E...#.#", "#....##..#.....#", "#.E...#......E.#", "###......##....#",
         "#....E.......#X#", "################"}};

    // Weapons: name, price, damage, magazine, shot delay (ms), reload (ms), automatic
    private static final String[] W_NAME = {"P9 Sidekick", "Vektor Pulse", "AR-27 Ranger", "KSG Breach"};
    private static final int[] W_PRICE = {0, 150, 300, 450};
    private static final int[] W_DMG = {34, 22, 34, 100};
    private static final int[] W_MAG = {12, 30, 30, 6};
    private static final int[] W_DELAY = {280, 90, 120, 800};
    private static final int[] W_RELOAD = {1100, 1500, 1800, 2400};
    private static final boolean[] W_AUTO = {false, true, true, false};

    private static final class Npc {
        float x, y, lastX, lastY, depth, screenX, size;
        int hp = 100;
        long nextShot, alertUntil, flashUntil;
        boolean visible;
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final SharedPreferences save;
    private final ToneGenerator tone;
    private final ArrayList<Npc> npcs = new ArrayList<Npc>();
    private final float[] zbuf = new float[240];

    private int state = MENU, mission, credits, owned, weapon, unlocked, ammo, earned;
    private float px, py, angle, hp = 100, moveX, moveY, fx, fy, lastLookX, sens;
    private long last, nextFire, reloadEnd, flashUntil, hitUntil, hurtUntil, noticeUntil;
    private int moveId = -1, lookId = -1, fireId = -1;
    private boolean won, aiming;
    private String notice = "";
    private float w, h, u;

    public GameView(Context c) {
        super(c);
        save = c.getSharedPreferences("xstrike", Context.MODE_PRIVATE);
        credits = save.getInt("credits", 0);
        owned = save.getInt("owned", 1);
        weapon = save.getInt("weapon", 0);
        unlocked = save.getInt("unlocked", 0);
        sens = save.getFloat("sens", 1f);
        ToneGenerator t = null;
        try { t = new ToneGenerator(AudioManager.STREAM_MUSIC, 60); } catch (RuntimeException e) { }
        tone = t;
    }

    private void persist() {
        save.edit().putInt("credits", credits).putInt("owned", owned).putInt("weapon", weapon)
            .putInt("unlocked", unlocked).putFloat("sens", sens).apply();
    }

    private void release() { moveId = lookId = fireId = -1; moveX = moveY = 0; }

    public void pause() { if (state == PLAY) state = PAUSE; release(); persist(); invalidate(); }

    public boolean back() {
        if (state == MENU) return false;
        state = state == PLAY ? PAUSE : MENU;
        release();
        invalidate();
        return true;
    }

    private void start(int m) {
        mission = m;
        npcs.clear();
        String[] map = MAPS[m];
        for (int y = 0; y < map.length; y++)
            for (int x = 0; x < map[y].length(); x++) {
                char c = map[y].charAt(x);
                if (c == 'P') { px = x + .5f; py = y + .5f; }
                if (c == 'E') {
                    Npc n = new Npc();
                    n.x = x + .5f;
                    n.y = y + .5f;
                    npcs.add(n);
                }
            }
        angle = .3f;
        hp = 100;
        ammo = W_MAG[weapon];
        earned = 0;
        reloadEnd = nextFire = 0;
        aiming = false;
        release();
        state = PLAY;
        last = System.currentTimeMillis();
    }

    private boolean solid(float x, float y) {
        int ix = (int) x, iy = (int) y;
        String[] m = MAPS[mission];
        return iy < 0 || iy >= m.length || ix < 0 || ix >= m[0].length() || m[iy].charAt(ix) == '#';
    }

    private boolean sees(float ax, float ay, float bx, float by) {
        float d = (float) Math.hypot(bx - ax, by - ay);
        for (float t = 0; t < d; t += .08f)
            if (solid(ax + (bx - ax) * t / d, ay + (by - ay) * t / d)) return false;
        return true;
    }

    private void walk(float dx, float dy) {
        float r = .2f;
        if (!solid(px + dx + Math.signum(dx) * r, py)) px += dx;
        if (!solid(px, py + dy + Math.signum(dy) * r)) py += dy;
    }

    private int alive() {
        int n = 0;
        for (Npc e : npcs) if (e.hp > 0) n++;
        return n;
    }

    private void beep(int type, int ms) { if (tone != null) tone.startTone(type, ms); }

    private void reload(long now) {
        if (reloadEnd == 0 && ammo < W_MAG[weapon]) reloadEnd = now + W_RELOAD[weapon];
    }

    private void fire(long now) {
        if (reloadEnd != 0 || now < nextFire) return;
        if (ammo <= 0) { reload(now); return; }
        ammo--;
        nextFire = now + W_DELAY[weapon];
        flashUntil = now + 60;
        beep(ToneGenerator.TONE_PROP_BEEP, 30);
        Npc best = null;
        for (Npc e : npcs) {
            if (e.hp <= 0) continue;
            float d = (float) Math.hypot(e.x - px, e.y - py);
            float off = wrap((float) Math.atan2(e.y - py, e.x - px) - angle);
            float tol = (float) Math.atan2(weapon == 3 ? .55f : .3f, d) * (aiming ? 1f : 1.25f);
            if (Math.abs(off) < tol && sees(px, py, e.x, e.y)
                    && (best == null || d < Math.hypot(best.x - px, best.y - py))) best = e;
            // gunfire alerts nearby enemies
            if (d < 7) { e.alertUntil = now + 5000; e.lastX = px; e.lastY = py; }
        }
        if (best != null) {
            best.hp -= W_DMG[weapon];
            hitUntil = now + 120;
            // a dead NPC is skipped above, so it can only pay out once
            if (best.hp <= 0) {
                credits += 40;
                earned += 40;
                notice = "+40 CREDITS";
                noticeUntil = now + 1200;
                persist();
            }
        }
    }

    private static float wrap(float a) {
        while (a > Math.PI) a -= 2 * Math.PI;
        while (a < -Math.PI) a += 2 * Math.PI;
        return a;
    }

    private void update(float dt, long now) {
        if (reloadEnd != 0 && now >= reloadEnd) { ammo = W_MAG[weapon]; reloadEnd = 0; }
        float c = (float) Math.cos(angle), s = (float) Math.sin(angle);
        float speed = (aiming ? 1.4f : 2.6f) * dt;
        walk((c * -moveY - s * moveX) * speed, (s * -moveY + c * moveX) * speed);
        if (fireId >= 0 && W_AUTO[weapon]) fire(now);

        for (Npc e : npcs) {
            if (e.hp <= 0) continue;
            float d = (float) Math.hypot(px - e.x, py - e.y);
            boolean see = d < 8 && sees(e.x, e.y, px, py);
            if (see) {
                if (now > e.alertUntil) e.nextShot = now + 900; // reaction time
                e.alertUntil = now + 4000;
                e.lastX = px;
                e.lastY = py;
                if (now >= e.nextShot) {
                    e.nextShot = now + 1100 + (long) (Math.random() * 700);
                    e.flashUntil = now + 90;
                    if (Math.random() < .75 - d * .07) {
                        hp -= 6 + mission * 2;
                        hurtUntil = now + 200;
                    }
                }
            }
            if (now < e.alertUntil) {
                float dx = e.lastX - e.x, dy = e.lastY - e.y;
                float l = (float) Math.hypot(dx, dy);
                if (l > (see ? 2.5f : .1f)) {
                    float step = 1.1f * dt / l;
                    if (!solid(e.x + dx * step + Math.signum(dx) * .25f, e.y)) e.x += dx * step;
                    if (!solid(e.x, e.y + dy * step + Math.signum(dy) * .25f)) e.y += dy * step;
                }
            }
        }
        if (hp <= 0) finish(false);
        else if (alive() == 0 && MAPS[mission][(int) py].charAt((int) px) == 'X') finish(true);
    }

    private void finish(boolean win) {
        won = win;
        if (win) {
            credits += 100;
            earned += 100;
            unlocked = Math.max(unlocked, Math.min(mission + 1, MISSION.length - 1));
        }
        state = RESULT;
        release();
        persist();
    }

    private void text(Canvas c, String s, float x, float y, float size, int color) {
        p.setColor(color);
        p.setTextSize(size * u);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        c.drawText(s, x, y, p);
    }

    private void box(Canvas c, RectF r, String label, boolean on) {
        p.setColor(on ? Color.argb(190, 40, 70, 90) : Color.argb(120, 60, 60, 60));
        c.drawRoundRect(r, u * 2, u * 2, p);
        text(c, label, r.centerX(), r.centerY() + u * 1.7f, 4.5f, on ? Color.WHITE : Color.GRAY);
    }

    private RectF row(int i) { return new RectF(w * .28f, h * (.24f + i * .145f), w * .72f, h * (.35f + i * .145f)); }
    private RectF btn(float cx, float cy, float r) { return new RectF(w * cx - r * u, h * cy - r * u, w * cx + r * u, h * cy + r * u); }
    private RectF fireBtn() { return btn(.89f, .68f, 9); }
    private RectF aimBtn() { return btn(.89f, .40f, 6); }
    private RectF reloadBtn() { return btn(.77f, .85f, 6); }
    private RectF pauseBtn() { return btn(.95f, .09f, 5); }

    private void drawWorld(Canvas c, long now) {
        float horizon = h / 2;
        p.setColor(Color.rgb(18, 24, 36));
        c.drawRect(0, 0, w, horizon, p);
        p.setColor(Color.rgb(42, 40, 38));
        c.drawRect(0, horizon, w, h, p);

        float fov = aiming ? .75f : 1.15f;
        float plane = (w / 2) / (float) Math.tan(fov / 2);
        float colW = w / zbuf.length;
        int[] col = WALL[mission];
        for (int i = 0; i < zbuf.length; i++) {
            float off = (float) Math.atan(((i + .5f) * colW - w / 2) / plane);
            float rx = (float) Math.cos(angle + off), ry = (float) Math.sin(angle + off);
            float d = 0;
            while (d < 20 && !solid(px + rx * d, py + ry * d)) d += .025f;
            float depth = Math.max(.1f, d * (float) Math.cos(off));
            zbuf[i] = depth;
            float hx = px + rx * d, hy = py + ry * d;
            boolean side = Math.abs(hx - Math.round(hx)) < Math.abs(hy - Math.round(hy));
            float shade = Math.max(.2f, 1f - depth / 11f) * (side ? .75f : 1f);
            p.setColor(Color.rgb((int) (col[0] * shade), (int) (col[1] * shade), (int) (col[2] * shade)));
            float half = plane / depth / 2;
            c.drawRect(i * colW, horizon - half, (i + 1) * colW + 1, horizon + half, p);
        }

        // extraction marker and enemies (billboards, far to near)
        String[] m = MAPS[mission];
        for (int y = 0; y < m.length; y++)
            for (int x = 0; x < m[y].length(); x++)
                if (m[y].charAt(x) == 'X' && sees(px, py, x + .5f, y + .5f) && alive() == 0) {
                    float off = wrap((float) Math.atan2(y + .5f - py, x + .5f - px) - angle);
                    float d = (float) Math.hypot(x + .5f - px, y + .5f - py) * (float) Math.cos(off);
                    if (d > .2f) {
                        float sx = w / 2 + (float) Math.tan(off) * plane, s = plane / d;
                        p.setColor(Color.argb(150, 60, 255, 120));
                        c.drawRect(sx - s * .2f, horizon - s / 2, sx + s * .2f, horizon + s / 2, p);
                    }
                }
        ArrayList<Npc> draw = new ArrayList<Npc>();
        for (Npc e : npcs) {
            if (e.hp <= 0) continue;
            float off = wrap((float) Math.atan2(e.y - py, e.x - px) - angle);
            e.depth = (float) Math.hypot(e.x - px, e.y - py) * (float) Math.cos(off);
            e.visible = Math.abs(off) < 1.2f && e.depth > .25f;
            if (!e.visible) continue;
            e.screenX = w / 2 + (float) Math.tan(off) * plane;
            e.size = plane / e.depth;
            int at = 0;
            while (at < draw.size() && draw.get(at).depth > e.depth) at++;
            draw.add(at, e);
        }
        for (Npc e : draw) {
            float s = e.size, x = e.screenX, top = horizon - s * .35f;
            int column = (int) (x / colW);
            if (column < 0 || column >= zbuf.length || zbuf[column] < e.depth) continue;
            p.setColor(Color.rgb(45, 52, 40));
            c.drawRect(x - s * .16f, top + s * .2f, x + s * .16f, top + s * .55f, p);
            c.drawRect(x - s * .14f, top + s * .55f, x - s * .03f, top + s * .85f, p);
            c.drawRect(x + s * .03f, top + s * .55f, x + s * .14f, top + s * .85f, p);
            p.setColor(Color.rgb(185, 140, 110));
            c.drawCircle(x, top + s * .11f, s * .09f, p);
            p.setColor(Color.rgb(200, 40, 40));
            c.drawRect(x - s * .15f, top - s * .05f, x - s * .15f + s * .3f * e.hp / 100f, top - s * .02f, p);
            if (now < e.flashUntil) {
                p.setColor(Color.rgb(255, 210, 60));
                c.drawCircle(x + s * .15f, top + s * .32f, s * .08f, p);
            }
        }
    }

    private void drawHud(Canvas c, long now) {
        float cx = w / 2, cy = h / 2, gunX = aiming ? cx : w * .62f;
        if (now < flashUntil) {
            p.setColor(Color.argb(220, 255, 200, 60));
            c.drawCircle(gunX, h * .7f, u * 6, p);
        }
        float kick = now < flashUntil ? u * 2 : 0;
        p.setColor(Color.rgb(35, 37, 40));
        c.drawRect(gunX - u * 3, h * .72f + kick, gunX + u * 3, h, p);
        p.setColor(Color.rgb(60, 63, 68));
        c.drawRect(gunX - u * 5, h * .84f + kick, gunX + u * 5, h, p);

        p.setColor(now < hitUntil ? Color.RED : Color.WHITE);
        p.setStrokeWidth(u * .5f);
        c.drawLine(cx - u * 3, cy, cx - u, cy, p);
        c.drawLine(cx + u, cy, cx + u * 3, cy, p);
        c.drawLine(cx, cy - u * 3, cx, cy - u, p);
        c.drawLine(cx, cy + u, cx, cy + u * 3, p);
        if (now < hurtUntil) c.drawColor(Color.argb(70, 200, 0, 0));

        String ammoText = reloadEnd != 0 ? "RELOADING" : ammo + " / " + W_MAG[weapon];
        text(c, "HP " + (int) Math.max(0, hp), w * .09f, h * .10f, 5, Color.WHITE);
        text(c, ammoText, w * .62f, h * .10f, 5, Color.WHITE);
        text(c, alive() > 0 ? "ENEMIES " + alive() : "GO TO GREEN EXTRACTION", w * .32f, h * .10f, 4.5f, Color.rgb(140, 255, 170));
        if (now < noticeUntil) text(c, notice, cx, h * .28f, 5, Color.YELLOW);

        p.setColor(Color.argb(60, 255, 255, 255));
        float jx = moveId >= 0 ? fx : w * .14f, jy = moveId >= 0 ? fy : h * .72f;
        c.drawCircle(jx, jy, u * 11, p);
        p.setColor(Color.argb(130, 255, 255, 255));
        c.drawCircle(jx + moveX * u * 11, jy + moveY * u * 11, u * 4.5f, p);
        box(c, fireBtn(), "FIRE", true);
        box(c, aimBtn(), "AIM", true);
        box(c, reloadBtn(), "R", true);
        box(c, pauseBtn(), "II", true);
    }

    @Override protected void onDraw(Canvas c) {
        w = getWidth();
        h = getHeight();
        u = h / 100f;
        long now = System.currentTimeMillis();
        if (state == PLAY) {
            update(Math.min(.05f, (now - last) / 1000f), now);
            last = now;
        }
        if (state == PLAY || state == PAUSE) {
            drawWorld(c, now);
            drawHud(c, now);
        } else c.drawColor(Color.rgb(10, 14, 20));

        if (state == MENU) {
            text(c, "X-STRIKE: BLACK OPS", w / 2, h * .14f, 9, Color.WHITE);
            for (int i = 0; i < MISSION.length; i++)
                box(c, row(i), i <= unlocked ? MISSION[i] : MISSION[i] + " (LOCKED)", i <= unlocked);
            box(c, row(3), "SHOP  -  " + credits + " CR", true);
            box(c, row(4), "LOOK SENSITIVITY x" + sens, true);
        } else if (state == SHOP) {
            text(c, "SHOP  -  " + credits + " CR", w / 2, h * .14f, 8, Color.WHITE);
            for (int i = 0; i < W_NAME.length; i++) {
                String tag = weapon == i ? "EQUIPPED" : (owned & (1 << i)) != 0 ? "OWNED" : W_PRICE[i] + " CR";
                box(c, row(i), W_NAME[i] + "  [" + tag + "]", true);
            }
            box(c, row(4), "BACK", true);
        } else if (state == PAUSE) {
            c.drawColor(Color.argb(170, 0, 0, 0));
            text(c, "PAUSED", w / 2, h * .18f, 9, Color.WHITE);
            box(c, row(1), "RESUME", true);
            box(c, row(2), "MAIN MENU", true);
        } else if (state == RESULT) {
            text(c, won ? "MISSION COMPLETE" : "MISSION FAILED", w / 2, h * .2f, 9, won ? Color.GREEN : Color.RED);
            text(c, "Earned " + earned + " CR", w / 2, h * .32f, 5, Color.WHITE);
            box(c, row(2), "RETRY", true);
            box(c, row(3), "MAIN MENU", true);
        }
        if (state == PLAY) postInvalidateOnAnimation();
    }

    private void tap(float x, float y) {
        if (state == MENU) {
            for (int i = 0; i <= unlocked; i++) if (row(i).contains(x, y)) { start(i); return; }
            if (row(3).contains(x, y)) state = SHOP;
            else if (row(4).contains(x, y)) { sens = sens >= 2f ? .5f : sens + .25f; persist(); }
        } else if (state == SHOP) {
            for (int i = 0; i < W_NAME.length; i++) {
                if (!row(i).contains(x, y)) continue;
                if ((owned & (1 << i)) != 0) weapon = i;
                else if (credits >= W_PRICE[i]) { credits -= W_PRICE[i]; owned |= 1 << i; weapon = i; }
                persist();
            }
            if (row(4).contains(x, y)) state = MENU;
        } else if (state == PAUSE) {
            if (row(1).contains(x, y)) { state = PLAY; last = System.currentTimeMillis(); }
            else if (row(2).contains(x, y)) state = MENU;
        } else if (state == RESULT) {
            if (row(2).contains(x, y)) start(mission);
            else if (row(3).contains(x, y)) state = MENU;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked(), i = ev.getActionIndex(), id = ev.getPointerId(i);
        float x = ev.getX(i), y = ev.getY(i);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (state != PLAY) tap(x, y);
            else if (pauseBtn().contains(x, y)) { state = PAUSE; release(); }
            else if (fireBtn().contains(x, y)) { fireId = id; fire(System.currentTimeMillis()); }
            else if (aimBtn().contains(x, y)) aiming = !aiming;
            else if (reloadBtn().contains(x, y)) reload(System.currentTimeMillis());
            else if (x < w / 2 && moveId < 0) { moveId = id; fx = x; fy = y; }
            else if (x >= w / 2 && lookId < 0) { lookId = id; lastLookX = x; }
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int k = 0; k < ev.getPointerCount(); k++) {
                int pid = ev.getPointerId(k);
                if (pid == moveId) {
                    moveX = Math.max(-1, Math.min(1, (ev.getX(k) - fx) / (u * 11)));
                    moveY = Math.max(-1, Math.min(1, (ev.getY(k) - fy) / (u * 11)));
                } else if (pid == lookId || pid == fireId) {
                    if (pid == lookId) {
                        angle = wrap(angle + (ev.getX(k) - lastLookX) / w * 3.5f * sens * (aiming ? .6f : 1f));
                        lastLookX = ev.getX(k);
                    }
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            release();
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            if (id == moveId) { moveId = -1; moveX = moveY = 0; }
            if (id == lookId) lookId = -1;
            if (id == fireId) fireId = -1;
        }
        invalidate();
        return true;
    }
}
