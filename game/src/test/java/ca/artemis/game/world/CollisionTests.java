package ca.artemis.game.world;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Plain-java regression runner (no JUnit in the offline repo). Needs the cooked assets.
 * Run: java -cp game/target/classes:game/target/test-classes:engine-core/target/classes ca.artemis.game.world.CollisionTests
 */
public class CollisionTests {

    static final Path COOKED = Path.of("/var/home/maxime/Data/Gothic3_Remake/assets/cooked");
    static int failed, passed;

    static void check(String name, boolean ok, String detail) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  " + detail));
    }

    public static void main(String[] args) throws Exception {
        if (!Files.exists(COOKED.resolve("meshes.cmesh"))) {
            System.out.println("SKIP: cooked assets not found");
            return;
        }
        TerrainHeight th = new TerrainHeight(COOKED);

        float snow = th.probeColumn(-752, 800);
        check("snowfield height ~82.3", Math.abs(snow - 82.28f) < 0.1f, "got " + snow);
        float myr = th.probeColumn(0, 150);
        check("myrtana meadow height ~74.2", Math.abs(myr - 74.16f) < 0.2f, "got " + myr);
        float h = th.heightAt(-752, 800, 82.3f);
        check("heightAt matches probeColumn", Math.abs(h - snow) < 0.05f, "got " + h);

        float[] n = new float[3];
        float open = th.raycastHorizontal(-752, 800, 83.3f, 1, 0, 2f, n);
        check("open field horizontal ray misses", Float.isNaN(open), "hit at " + open);

        // Myrtana ruin wall at (-762.8, 600.8): rays aimed at it from 6m away must mostly hit,
        // with near-horizontal normals
        int hits = 0, flat = 0;
        for (int k = 0; k < 16; k++) {
            double a = k * Math.PI / 8;
            float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
            float sx = -762.8f - dx * 6, sy = 600.8f - dy * 6;
            float g = th.probeColumn(sx, sy);
            float d = th.raycastHorizontal(sx, sy, g + 1.0f, dx, dy, 10f, n);
            if (!Float.isNaN(d)) { hits++; if (Math.abs(n[2]) < 0.3f) flat++; }
        }
        check("ruin wall blocks >=12/16 rays", hits >= 12, hits + "/16");
        check("ruin wall hit normals are vertical walls", flat >= hits - 2, flat + "/" + hits);

        // ---- capsule mover on the real world ----
        ca.artemis.game.physics.TriangleSoup soup = new ca.artemis.game.physics.TriangleSoup();
        ca.artemis.game.physics.CharacterMover mover = new ca.artemis.game.physics.CharacterMover(soup);
        ca.artemis.game.physics.CharacterBody b = new ca.artemis.game.physics.CharacterBody();
        long g0 = System.nanoTime();
        th.gather(-760 - 12, 800 - 12, 70, -760 + 12, 800 + 12, 95, soup);
        System.out.printf("gather 24x24m: %d tris in %.1f ms%n", soup.count, (System.nanoTime() - g0) / 1e6);
        check("gather finds terrain triangles", soup.count > 50, "count " + soup.count);
        b.set(-752, 800, th.probeColumn(-752, 800) + 0.02f);
        float z0 = 0; float maxDev = 0;
        for (int i = 0; i < 240; i++) {
            mover.step(b, 0, 0, 1f / 60f);
            if (i == 60) z0 = b.z;
            if (i > 60) maxDev = Math.max(maxDev, Math.abs(b.z - z0));
        }
        check("settles on real terrain without jitter", b.grounded && maxDev < 0.01f, "dev " + maxDev + " grounded " + b.grounded);
        check("settled height matches raycast", Math.abs(b.z - snow) < 0.1f, "z " + b.z + " ray " + snow);

        // run into the Myrtana ruin wall from 8m away; must never penetrate
        float wallX = -762.8f, wallY = 600.8f;
        float sx = wallX - 8, sy = wallY;
        th.gather(sx - 12, sy - 12, th.probeColumn(sx, sy) - 6, wallX + 12, sy + 12, th.probeColumn(sx, sy) + 8, soup);
        b.set(sx, sy, th.probeColumn(sx, sy) + 0.02f); b.grounded = false; b.vz = 0;
        float worst = 0; long t0 = System.nanoTime();
        for (int i = 0; i < 60 * 6; i++) {
            mover.step(b, 4f, 0f, 1f / 60f);
            worst = Math.max(worst, mover.penetration(b));
        }
        System.out.printf("360 mover steps incl. penetration checks: %.1f ms%n", (System.nanoTime() - t0) / 1e6);
        check("running into ruin wall never penetrates", worst < 0.03f, "worst " + worst);
        check("ruin wall actually stops the hero", b.x < wallX + 6f, "x " + b.x);

        // Montera entrance stairs (bevelled stone risers, ~75 deg over 10cm bands):
        // climbing east from the base must reach the city level at z ~76
        {
            th.gather(64, 201, 66, 88, 214, 82, soup);
            b.set(69.5f, 207.4f, 71.05f); b.grounded = true; b.vz = 0;
            int airborne = 0;
            for (int i = 0; i < 60 * 8; i++) {
                mover.step(b, 2f, 0f, 1f / 60f);
                if (!b.grounded) airborne++;
            }
            check("climbs Montera entrance stairs", b.x > 78f && b.z > 75.5f,
                "end x=" + b.x + " z=" + b.z);
            check("stair climb stays grounded", airborne < 60 * 8 / 10, "airborne " + airborne);
        }

        float lake = th.waterSurfaceAt(-469, -75, 40f);
        check("lake surface ~ -4.53", Math.abs(lake + 4.53f) < 0.1f, "got " + lake);
        check("meadow has no water", Float.isNaN(th.waterSurfaceAt(0, 150, 100f)), "got " + th.waterSurfaceAt(0, 150, 100f));

        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
