package ca.artemis.game.world;

import org.lwjgl.glfw.GLFW;
import ca.artemis.engine.core.Keyboard;
import ca.artemis.game.anim.AnimController;
import ca.artemis.game.physics.CharacterBody;
import ca.artemis.game.physics.CharacterMover;
import ca.artemis.game.physics.TriangleSoup;

/**
 * Keyboard-driven hero: WASD moves relative to the camera yaw, shift runs, space jumps.
 * Clips are in-place (Gothic 3 locomotion is entity-driven), so translation happens here
 * at the filename-encoded clip speeds: walk 160 cm/s, run 400 cm/s.
 *
 * Render-space conventions: z is up, yaw 0 faces +Y (same as FlyCamera). The cooked rig
 * faces -Y at identity instance transform, hence FACING_OFFSET.
 */
public class HeroController {

    public static final float WALK_SPEED = Float.parseFloat(System.getProperty("artemis.walkSpeed", "2.0"));
    public static final float RUN_SPEED = Float.parseFloat(System.getProperty("artemis.runSpeed", "5.0"));
    /** Jump takeoff velocity; gravity lives in CharacterMover. 6.6 m/s at g=18 gives a ~1.2m apex. */
    public static final float JUMP_VELOCITY = 6.6f;
    private static final float JUMP_BUFFER = 0.18f;   // a space press counts this long
    private static final float COYOTE_TIME = 0.10f;   // can still jump this long after leaving a ledge
    private static final float AIR_CONTROL = 0.6f;    // fraction of ground speed kept while airborne
    private static final float STEP = 1f / 60f;       // fixed physics step
    private static final float VAULT_SECONDS = 0.45f;
    private static final float SWIM_ENTER_DEPTH = 1.0f;   // waist-deep: deeper than this and the hero swims
    private static final float SWIM_EXIT_DEPTH = 0.85f;   // hysteresis: shallower than this and he wades again
    private static final float SWIM_FEET_BELOW_SURFACE = 1.45f;  // head and shoulders out of the water
    private static final float SWIM_SLOW = 1.5f, SWIM_FAST = 4.0f;
    private static final float WADE_MIN_DEPTH = 0.3f;
    private static final float WADE_NO_RUN_DEPTH = 0.5f;  // past knee depth running is impossible
    private static final float FACING_OFFSET = (float) Math.PI;
    private static final float TURN_RATE = 10f; // rad/s toward target facing

    /** Rendered (interpolated) position; the simulated position lives in {@link #body}. */
    public float posX, posY, posZ;
    public float yaw;
    private final AnimController anim;
    /** Collision source; when null the hero has no physics and stays where it spawns. */
    public TerrainHeight terrain;

    public final CharacterBody body = new CharacterBody();
    private final TriangleSoup soup = new TriangleSoup();
    private final CharacterMover mover = new CharacterMover(soup);
    private float prevX, prevY, prevZ;
    private float visualZ = Float.NaN;
    private float accumulator;
    private float jumpBuffer, coyote;
    private boolean vaulting;
    private float vaultT, vaultFx, vaultFy, vaultFz, vaultTx, vaultTy, vaultTz;
    private float wishX, wishY;      // desired horizontal velocity for the fixed steps
    private boolean wantsMove;
    private boolean swimming;
    private float wadeDepth;        // water depth at the feet while on land, for slowing down
    private boolean runInput;

    // validation hooks (scripted captures can't inject real input):
    // -Dartemis.heroWalk / heroRun = perpetually move forward, -Dartemis.heroJumpSec = auto-jump interval
    private static final boolean AUTO_WALK = Boolean.getBoolean("artemis.heroWalk");
    private static final boolean AUTO_RUN = Boolean.getBoolean("artemis.heroRun");
    private static final float AUTO_JUMP_SEC = Float.parseFloat(System.getProperty("artemis.heroJumpSec", "0"));
    private static final boolean DEBUG = Boolean.getBoolean("artemis.physicsDebug");
    private float jumpTimer;
    private int debugCounter;

    public HeroController(float x, float y, float z, AnimController anim) {
        this.posX = x; this.posY = y; this.posZ = z;
        this.anim = anim;
        body.set(x, y, z);
        prevX = x; prevY = y; prevZ = z;
    }

    public AnimController anim() {
        return anim;
    }

    public boolean isGrounded() {
        return body.grounded;
    }

    public boolean isSwimming() {
        return swimming;
    }

    public boolean isVaulting() {
        return vaulting;
    }

    /**
     * Advance one render frame: read input, run fixed physics steps, interpolate the rendered
     * pose. camYaw supplies the movement reference frame (camera forward).
     */
    public void update(float dt, Keyboard kb, float camYaw) {
        float ix = 0, iy = 0;
        if (kb.isKeyDown(GLFW.GLFW_KEY_W)) iy += 1;
        if (kb.isKeyDown(GLFW.GLFW_KEY_S)) iy -= 1;
        if (kb.isKeyDown(GLFW.GLFW_KEY_D)) ix += 1;
        if (kb.isKeyDown(GLFW.GLFW_KEY_A)) ix -= 1;
        boolean moving = ix != 0 || iy != 0;
        boolean run = kb.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT);
        if (AUTO_WALK || AUTO_RUN) { iy = 1; moving = true; run = AUTO_RUN; }
        if (AUTO_JUMP_SEC > 0) {
            jumpTimer += dt;
            if (jumpTimer >= AUTO_JUMP_SEC) { jumpTimer = 0; jumpBuffer = JUMP_BUFFER; }
        }
        if (kb.isKeyPressed(GLFW.GLFW_KEY_SPACE)) jumpBuffer = JUMP_BUFFER;

        float wx = 0, wy = 0;
        if (moving) {
            // camera forward is (sin(yaw), cos(yaw)) in the xy plane, right is (cos, -sin)
            float fsin = (float) Math.sin(camYaw), fcos = (float) Math.cos(camYaw);
            wx = fsin * iy + fcos * ix;
            wy = fcos * iy - fsin * ix;
            float len = (float) Math.sqrt(wx * wx + wy * wy);
            wx /= len; wy /= len;
            yaw = turnToward(yaw, (float) Math.atan2(wx, wy), TURN_RATE * dt);
        }
        float speed = run ? RUN_SPEED : WALK_SPEED;
        wishX = wx * speed; wishY = wy * speed;
        wantsMove = moving;
        runInput = run;

        if (terrain != null && dt > 0) {
            accumulator += Math.min(dt, 0.1f);
            while (accumulator >= STEP) {
                prevX = body.x; prevY = body.y; prevZ = body.z;
                simulate(STEP);
                accumulator -= STEP;
            }
            float a = accumulator / STEP;
            posX = prevX + (body.x - prevX) * a;
            posY = prevY + (body.y - prevY) * a;
            float targetZ = prevZ + (body.z - prevZ) * a;
            // step-ups raise the body up to 0.45m within a single physics step; smooth that
            // rise visually (walking up slopes rarely exceeds the rate cap, jumps bypass it
            // entirely because the body is airborne)
            if (Float.isNaN(visualZ) || Math.abs(targetZ - visualZ) > 2f) {
                visualZ = targetZ;
            } else if (body.grounded && !vaulting && targetZ > visualZ) {
                visualZ = Math.min(targetZ, visualZ + 4.5f * dt);
            } else {
                visualZ = targetZ;
            }
            posZ = visualZ;
        }
        if (kb.isKeyPressed(GLFW.GLFW_KEY_F8)) {
            soup.dumpObj(String.format(java.util.Locale.ROOT, "/tmp/soup_%.0f_%.0f.obj", body.x, body.y));
        }
        jumpBuffer = Math.max(0f, jumpBuffer - dt);

        // animation follows the physical state
        anim.setPlaybackRate(
            anim.state() == AnimController.State.WALK ? WALK_SPEED / 1.6f :
            anim.state() == AnimController.State.RUN ? RUN_SPEED / 4.0f : 1f);
        if (swimming) {
            anim.request(!moving ? AnimController.State.SWIM_IDLE : run ? AnimController.State.SWIM_FAST : AnimController.State.SWIM_SLOW);
        } else if (anim.state() == AnimController.State.JUMP) {
            if (body.grounded && !vaulting && anim.finished()) {
                anim.request(moving ? (run ? AnimController.State.RUN : AnimController.State.WALK)
                                    : AnimController.State.IDLE);
            }
        } else {
            if (!body.grounded && !vaulting && body.vz < -4f) {
                anim.request(AnimController.State.JUMP);   // long fall
            } else if (moving && body.grounded) {
                anim.request(run ? AnimController.State.RUN : AnimController.State.WALK);
            } else if (!moving && body.grounded) {
                anim.request(AnimController.State.IDLE);
            }
        }
    }

    private void simulate(float dt) {
        if (!mover.covered(body, 1.5f)) {
            terrain.gather(body.x - 6f, body.y - 6f, body.z - 4f, body.x + 6f, body.y + 6f, body.z + 6f, soup);
        }
        if (vaulting) {
            vaultT += dt;
            float u = Math.min(1f, vaultT / VAULT_SECONDS);
            // rise first, then move across the lip
            float up = Math.min(1f, u * 1.6f), fwd = Math.max(0f, (u - 0.35f) / 0.65f);
            body.x = vaultFx + (vaultTx - vaultFx) * fwd;
            body.y = vaultFy + (vaultTy - vaultFy) * fwd;
            body.z = vaultFz + (vaultTz - vaultFz) * up;
            if (u >= 1f) { vaulting = false; body.grounded = true; body.vz = 0; }
            return;
        }
        // water: swim when the floor is deep enough below the surface, wade (slowed) otherwise
        float surf = terrain.waterSurfaceAt(body.x, body.y, body.z + 3f);
        float column = 0f;
        wadeDepth = 0f;
        if (!Float.isNaN(surf)) {
            float floor = terrain.heightAt(body.x, body.y, surf);
            column = Float.isNaN(floor) ? 99f : surf - floor;
            float feetDepth = surf - body.z;
            if (!swimming && feetDepth >= SWIM_ENTER_DEPTH) {
                swimming = true; body.vz *= 0.3f; coyote = 0;
                if (DEBUG) System.out.printf("[phys] swim enter depth=%.2f%n", feetDepth);
            } else if (swimming && column < SWIM_EXIT_DEPTH) {
                swimming = false; body.grounded = false; body.vz = 0;
                if (DEBUG) System.out.printf("[phys] swim exit column=%.2f%n", column);
            }
            if (!swimming && feetDepth > WADE_MIN_DEPTH) wadeDepth = feetDepth;
        } else if (swimming) {
            swimming = false; body.grounded = false; body.vz = 0;
        }
        if (swimming) {
            float speed = runInput ? SWIM_FAST : SWIM_SLOW;
            float fl = (float) Math.hypot(wishX, wishY);
            float vx = fl > 1e-3f ? wishX / fl * speed : 0f, vy = fl > 1e-3f ? wishY / fl * speed : 0f;
            mover.swimStep(body, vx, vy, dt, surf - SWIM_FEET_BELOW_SURFACE);
            if (body.blocked && wantsMove && fl > 1e-3f && (wishX * -body.wallNx + wishY * -body.wallNy) / fl > 0.5f) {
                float[] t = mover.findVault(body, wishX / fl, wishY / fl, 1.0f);
                if (t != null) {
                    swimming = false; vaulting = true; vaultT = 0;
                    vaultFx = body.x; vaultFy = body.y; vaultFz = body.z;
                    vaultTx = t[0]; vaultTy = t[1]; vaultTz = t[2];
                    body.vz = 0;
                    anim.request(AnimController.State.JUMP);
                }
            }
            debugLog();
            return;
        }
        if (body.grounded) coyote = COYOTE_TIME; else coyote = Math.max(0f, coyote - dt);

        if (jumpBuffer > 0 && (body.grounded || coyote > 0) && anim.state() != AnimController.State.JUMP) {
            body.vz = JUMP_VELOCITY;
            body.grounded = false;
            jumpBuffer = 0; coyote = 0;
            anim.request(AnimController.State.JUMP);
        }
        float k = body.grounded ? 1f : AIR_CONTROL;
        if (wadeDepth > WADE_NO_RUN_DEPTH) {
            float fl = (float) Math.hypot(wishX, wishY);
            if (fl > WALK_SPEED) { wishX *= WALK_SPEED / fl; wishY *= WALK_SPEED / fl; }
        }
        if (wadeDepth > 0f) k *= Math.max(0.55f, 1f - wadeDepth * 0.45f);
        float vx = wishX * k, vy = wishY * k;
        mover.step(body, vx, vy, dt);

        // jumping into a ledge: vault onto it
        if (!body.grounded && body.blocked && wantsMove && body.vz > -1.5f) {
            float fl = (float) Math.hypot(wishX, wishY);
            if (fl > 1e-3f && (wishX * -body.wallNx + wishY * -body.wallNy) / fl > 0.5f) {
                float[] t = mover.findVault(body, wishX / fl, wishY / fl);
                if (t != null) {
                    vaulting = true; vaultT = 0;
                    vaultFx = body.x; vaultFy = body.y; vaultFz = body.z;
                    vaultTx = t[0]; vaultTy = t[1]; vaultTz = t[2];
                    body.vz = 0;
                    anim.request(AnimController.State.JUMP);
                    if (DEBUG) System.out.printf(java.util.Locale.ROOT,
                        "[phys] vault at (%.2f,%.2f,%.2f) rise=%.2f%n", t[0], t[1], t[2], t[2] - body.z);
                }
            }
        }
        debugLog();
    }

    private void debugLog() {
        if (DEBUG && ++debugCounter % 30 == 0) {
            System.out.printf("[phys] pos=(%.2f,%.2f,%.3f) vz=%.2f grounded=%b blocked=%b swim=%b soup=%d%n",
                body.x, body.y, body.z, body.vz, body.grounded, body.blocked, swimming, soup.count);
        }
    }

    /** Snap directly onto the terrain (spawn-time; bypasses smoothing). */
    public void snapToGround() {
        if (terrain == null) return;
        float ground = terrain.probeColumn(body.x, body.y);
        if (!Float.isNaN(ground)) {
            body.set(body.x, body.y, ground + 0.02f);
            body.grounded = false;
            posX = body.x; posY = body.y; posZ = body.z;
            prevX = posX; prevY = posY; prevZ = posZ;
        }
    }

    /** Rotate angle 'from' toward 'to' by at most maxStep, taking the short way around. */
    private static float turnToward(float from, float to, float maxStep) {
        float d = to - from;
        while (d > Math.PI) d -= 2 * Math.PI;
        while (d < -Math.PI) d += 2 * Math.PI;
        if (Math.abs(d) <= maxStep) return to;
        return from + Math.signum(d) * maxStep;
    }

    /**
     * Compose the instance matrix: T(pos) · Rz(yaw + FACING_OFFSET) · M_base, where M_base
     * is the cooked-mesh conversion (uniform cm→m scale + axis rotation). Uniform scale
     * commutes with the z rotation, so a plain column-major Rz premultiply is correct.
     * Writes 16 floats column-major into out.
     */
    public void writeInstanceMatrix(float[] base, float[] out) {
        // yaw is clockwise-positive seen from above (camera convention: forward =
        // (sin yaw, cos yaw)), opposite to the rotation matrix's positive direction —
        // hence the negation. Without it facing is (−sin yaw, cos yaw): correct along
        // ±Y but mirrored sideways (the "walking backward" bug).
        float c = (float) Math.cos(-(yaw + FACING_OFFSET));
        float s = (float) Math.sin(-(yaw + FACING_OFFSET));
        // Rz = [c -s 0; s c 0; 0 0 1] row-major reading; column-major columns:
        // col0 = (c, s, 0, 0), col1 = (-s, c, 0, 0), col2 = (0,0,1,0)
        for (int col = 0; col < 3; col++) {
            for (int row = 0; row < 3; row++) {
                float b0 = base[col * 4];
                float b1 = base[col * 4 + 1];
                float r;
                if (row == 0) r = c * b0 - s * b1;
                else if (row == 1) r = s * b0 + c * b1;
                else r = base[col * 4 + 2];
                out[col * 4 + row] = r;
            }
        }
        out[3] = 0; out[7] = 0; out[11] = 0;
        out[12] = posX; out[13] = posY; out[14] = posZ; out[15] = 1;
    }
}
