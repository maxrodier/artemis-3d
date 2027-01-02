package ca.artemis.game.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Synthetic-geometry JUnit tests for the capsule mover (hand-built soups, no assets needed). */
public class PhysicsTests {

    static int passed, failed;
    static final float DT = 1f / 60f;

    static void check(String name, boolean ok, String detail) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  " + detail));
    }

    static TriangleSoup ground() {
        TriangleSoup s = new TriangleSoup();
        s.addQuad(-50, -50, 0, 50, -50, 0, 50, 50, 0, -50, 50, 0);
        s.setRegion(-1000, -1000, -1000, 1000, 1000, 1000);
        return s;
    }

    static CharacterBody body(float x, float y, float z, boolean grounded) {
        CharacterBody b = new CharacterBody();
        b.set(x, y, z);
        b.grounded = grounded;
        return b;
    }

    static void run(CharacterMover m, CharacterBody b, float vx, float vy, float seconds) {
        int n = Math.round(seconds / DT);
        for (int i = 0; i < n; i++) m.step(b, vx, vy, DT);
    }

    static int run() {
        passed = 0;
        failed = 0;
        // 1. fall and land
        {
            TriangleSoup s = ground(); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 3f, false);
            run(m, b, 0, 0, 1.5f);
            check("falls and lands on ground", b.grounded && Math.abs(b.z) < 0.02f, "z=" + b.z + " grounded=" + b.grounded);
        }
        // 2. standing still on ground is stable (no jitter)
        {
            TriangleSoup s = ground(); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            float z0 = b.z; float maxDev = 0;
            for (int i = 0; i < 300; i++) { m.step(b, 0, 0, DT); maxDev = Math.max(maxDev, Math.abs(b.z - z0)); }
            check("idle on ground does not jitter", maxDev < 0.006f && b.grounded, "dev=" + maxDev);
        }
        // 3. walls stop movement, no penetration
        {
            TriangleSoup s = ground(); s.addBox(5, -10, 0, 6, 10, 3); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            run(m, b, 4f, 0f, 3f);
            check("wall stops walking", b.x < 5f - CharacterMover.RADIUS + 0.02f && b.x > 5f - CharacterMover.RADIUS - 0.1f, "x=" + b.x);
            check("wall: no penetration", m.penetration(b) < 0.01f, "pen=" + m.penetration(b));
            check("wall: flagged blocked", b.blocked, "blocked=" + b.blocked);
        }
        // 4. sliding along a wall at an angle keeps tangential speed
        {
            TriangleSoup s = ground(); s.addBox(5, -30, 0, 6, 30, 3); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            run(m, b, 3f, 3f, 2f);
            check("wall slide keeps tangential motion", b.y > 4.5f && m.penetration(b) < 0.01f, "y=" + b.y);
        }
        // 5. concave corner does not trap or penetrate
        {
            TriangleSoup s = ground(); s.addBox(5, -30, 0, 6, 30, 3); s.addBox(-30, 5, 0, 30, 6, 3);
            CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            run(m, b, 3f, 3f, 4f);
            check("corner: stays outside geometry", m.penetration(b) < 0.01f && b.x < 5 && b.y < 5, "pos=" + b.x + "," + b.y + " pen=" + m.penetration(b));
        }
        // 6. step-up on a 0.3m step, blocked by a 0.8m step
        {
            TriangleSoup s = ground(); s.addBox(5, -10, 0, 20, 10, 0.3f); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            run(m, b, 2f, 0f, 4f);
            check("steps up a 0.3m ledge", b.x > 5.5f && Math.abs(b.z - 0.3f) < 0.03f && b.grounded, "x=" + b.x + " z=" + b.z);
            TriangleSoup s2 = ground(); s2.addBox(5, -10, 0, 20, 10, 0.8f); CharacterMover m2 = new CharacterMover(s2);
            CharacterBody b2 = body(0, 0, 0.004f, true);
            run(m2, b2, 2f, 0f, 4f);
            check("0.8m ledge blocks walking", b2.x < 5f && b2.z < 0.05f, "x=" + b2.x + " z=" + b2.z);
        }
        // 6b. brushing a low ledge at a grazing angle must not step onto it; slide along instead
        {
            TriangleSoup s = ground(); s.addBox(5, -10, 0, 20, 10, 0.3f); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(3.5f, 0, 0.004f, true);
            run(m, b, 0.7f, 3f, 3f);
            check("grazing a low ledge slides along without stepping up",
                b.x < 5f && b.z < 0.05f && b.y > 3f, "pos=" + b.x + "," + b.y + "," + b.z);
        }
        // 7. walkable slope (30 deg) climbed, steep slope (65 deg) refused
        {
            for (int pass = 0; pass < 2; pass++) {
                double deg = pass == 0 ? 30 : 65;
                float run_ = 20f, rise = (float) (run_ * Math.tan(Math.toRadians(deg)));
                TriangleSoup s = ground();
                s.addQuad(5, -10, 0, 5 + run_, -10, rise, 5 + run_, 10, rise, 5, 10, 0);
                CharacterMover m = new CharacterMover(s);
                CharacterBody b = body(0, 0, 0.004f, true);
                run(m, b, 2f, 0f, 5f);
                if (pass == 0) check("climbs 30 degree slope", b.x > 7f && b.z > 1f && b.grounded, "x=" + b.x + " z=" + b.z);
                else check("refuses 65 degree slope", b.z < 0.5f && m.penetration(b) < 0.02f, "x=" + b.x + " z=" + b.z);
            }
        }
        // 8. standing on a slope is stable
        {
            TriangleSoup s = new TriangleSoup();
            s.addQuad(-20, -20, -10, 20, -20, 0, 20, 20, 0, -20, 20, -10);
            s.setRegion(-1000, -1000, -1000, 1000, 1000, 1000);
            CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, -4.9f, false);
            run(m, b, 0, 0, 1f);
            float z0 = b.z, x0 = b.x;
            run(m, b, 0, 0, 3f);
            check("rests on 26 degree slope without creeping", b.grounded && Math.abs(b.z - z0) < 0.01f && Math.abs(b.x - x0) < 0.01f, "dz=" + (b.z - z0) + " dx=" + (b.x - x0));
        }
        // 9. ceiling stops a jump
        {
            TriangleSoup s = ground(); s.addBox(-10, -10, 2.2f, 10, 10, 3f); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            b.vz = 7f; b.grounded = false;
            float maxZ = 0;
            for (int i = 0; i < 90; i++) { m.step(b, 0, 0, DT); maxZ = Math.max(maxZ, b.z); }
            check("ceiling clamps jump height", maxZ + CharacterMover.HEIGHT <= 2.2f + 0.02f, "maxZ=" + maxZ);
            check("lands again after ceiling bonk", b.grounded, "grounded=" + b.grounded);
        }
        // 10. jump arc reaches the expected apex
        {
            TriangleSoup s = ground(); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, 0.004f, true);
            b.vz = 5.5f; b.grounded = false;
            float maxZ = 0;
            for (int i = 0; i < 80; i++) { m.step(b, 0, 0, DT); maxZ = Math.max(maxZ, b.z); }
            float expect = 5.5f * 5.5f / (2 * CharacterMover.GRAVITY);
            check("jump apex matches v^2/2g", Math.abs(maxZ - expect) < 0.05f && b.grounded, "apex=" + maxZ + " expect=" + expect);
        }
        // 11. walks off a ledge and falls
        {
            TriangleSoup s = new TriangleSoup();
            s.addBox(-50, -50, -1, 0, 50, 0); // platform ending at x=0
            s.addQuad(-50, -50, -4, 50, -50, -4, 50, 50, -4, -50, 50, -4); // far lower floor
            s.setRegion(-1000, -1000, -1000, 1000, 1000, 1000);
            CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(-3, 0, 0.004f, true);
            run(m, b, 3f, 0f, 3f);
            check("walks off ledge and lands lower", b.grounded && Math.abs(b.z + 4f) < 0.05f, "z=" + b.z);
        }
        // 12. vault onto a 1.0m ledge, none onto 2.0m
        {
            TriangleSoup s = ground(); s.addBox(3, -10, 0, 20, 10, 1.0f); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(2.2f, 0, 0.004f, true);
            float[] v = m.findVault(b, 1, 0);
            check("finds vault target on 1.0m ledge", v != null && Math.abs(v[2] - 1.0f) < 0.05f, v == null ? "null" : "z=" + v[2]);
            TriangleSoup s2 = ground(); s2.addBox(3, -10, 0, 20, 10, 2.0f); CharacterMover m2 = new CharacterMover(s2);
            check("no vault onto 2.0m wall", m2.findVault(body(2.2f, 0, 0.004f, true), 1, 0) == null, "found");
            TriangleSoup s3 = ground(); s3.addBox(3, -10, 0, 20, 10, 1.0f); s3.addBox(2.5f, -10, 1.6f, 20, 10, 2.5f);
            CharacterMover m3 = new CharacterMover(s3);
            check("no vault under a low ceiling", m3.findVault(body(2.2f, 0, 0.004f, true), 1, 0) == null, "found");
        }
        // 13. spawning inside geometry is resolved
        {
            TriangleSoup s = ground(); s.addBox(-1, -1, 0, 1, 1, 3); CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0.5f, 0, 0.004f, true);
            m.step(b, 0, 0, DT);
            check("depenetrates from inside a box", m.penetration(b) < 0.02f, "pen=" + m.penetration(b));
        }
        // 14. swimming holds the buoyant height and is blocked by walls
        {
            TriangleSoup s = new TriangleSoup();
            s.addQuad(-50, -50, -3, 50, -50, -3, 50, 50, -3, -50, 50, -3);
            s.addBox(8, -20, -3, 9, 20, 2);
            s.setRegion(-1000, -1000, -1000, 1000, 1000, 1000);
            CharacterMover m = new CharacterMover(s);
            CharacterBody b = body(0, 0, -2f, false);
            for (int i = 0; i < 120; i++) m.swimStep(b, 0, 0, DT, -1.25f);
            check("swim settles at buoyant height", Math.abs(b.z + 1.25f) < 0.02f && !b.grounded, "z=" + b.z);
            for (int i = 0; i < 240; i++) m.swimStep(b, 3f, 0, DT, -1.25f);
            check("swimming is blocked by a wall", b.x < 8f - CharacterMover.RADIUS + 0.02f && m.penetration(b) < 0.02f, "x=" + b.x);
            check("swim keeps height while moving", Math.abs(b.z + 1.25f) < 0.05f, "z=" + b.z);
        }
        // 15. creature-sized capsule (long low body): different radius/height, same behaviour
        {
            TriangleSoup s = ground(); s.addBox(5, -10, 0, 6, 10, 3);
            s.addBox(-10, 3, 0, 10, 4, 0.9f); // low wall a tall human capsule would also hit
            CharacterMover m = new CharacterMover(s, 0.8f, 1.0f, 0.3f);
            CharacterBody b = body(0, 0, 0.004f, true);
            run(m, b, 4f, 0f, 3f);
            check("big creature stops at wall using its own radius", Math.abs(b.x - (5f - 0.8f)) < 0.05f && m.penetration(b) < 0.01f, "x=" + b.x);
            check("capsule height is clamped to at least 2 radii", m.radius() == 0.8f && Math.abs(m.height() - 1.6f) < 1e-6f, "");
        }
        System.out.println(passed + " passed, " + failed + " failed");
        return failed;
    }

    @Test
    void physicsRegressionSuite() {
        assertEquals(0, run());
    }
}
