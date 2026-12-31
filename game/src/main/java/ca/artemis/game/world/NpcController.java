package ca.artemis.game.world;

import java.util.Random;
import ca.artemis.game.anim.AnimController;
import ca.artemis.game.physics.CharacterBody;
import ca.artemis.game.physics.CharacterMover;
import ca.artemis.game.physics.TriangleSoup;

/**
 * Simple ambient NPC: wanders within a radius of its spawn point. Picks a random target,
 * walks (sometimes runs) to it, idles a few seconds, repeats. Shares the character physics
 * of the hero: fixed 60Hz steps on a CharacterMover against the same collision world.
 *
 * Clips are in-place, so translation happens here at the filename-encoded speeds:
 * wolf walk 150 cm/s, run 400 cm/s.
 */
public class NpcController {

    private static final float STEP = 1f / 60f;
    private static final float TURN_RATE = 6f;      // rad/s toward the movement direction
    private static final float ARRIVE_DIST = 0.6f;
    private static final float FACING_OFFSET = (float) Math.PI;

    /** Rendered (interpolated) position; the simulated position lives in {@link #body}. */
    public float posX, posY, posZ;
    public float yaw;

    public final CharacterBody body = new CharacterBody();
    private final TriangleSoup soup = new TriangleSoup();
    private final CharacterMover mover;
    private final AnimController anim;
    private final TerrainHeight terrain;
    private final float homeX, homeY;
    private final float wanderRadius;
    private final float walkSpeed, runSpeed;
    private final Random random = new Random();

    private float targetX, targetY;
    private boolean hasTarget;
    private boolean running;
    private float idleTimer;
    private float stuckTimer;
    private float prevX, prevY, prevZ;
    private float visualZ = Float.NaN;
    private float accumulator;

    public NpcController(float x, float y, float z, AnimController anim, TerrainHeight terrain,
                         float capsuleRadius, float capsuleHeight,
                         float wanderRadius, float walkSpeed, float runSpeed, long seed) {
        this.posX = x; this.posY = y; this.posZ = z;
        this.homeX = x; this.homeY = y;
        this.anim = anim;
        this.terrain = terrain;
        this.wanderRadius = wanderRadius;
        this.walkSpeed = walkSpeed;
        this.runSpeed = runSpeed;
        this.random.setSeed(seed);
        this.mover = new CharacterMover(soup, capsuleRadius, capsuleHeight, 0.45f);
        body.set(x, y, z);
        prevX = x; prevY = y; prevZ = z;
        idleTimer = 1f + random.nextFloat() * 3f;
    }

    /** Snap directly onto the terrain (spawn-time; bypasses smoothing). */
    public void snapToGround() {
        if (terrain == null) return;
        float h = terrain.heightAt(body.x, body.y, body.z + 3f);
        if (!Float.isNaN(h)) {
            body.z = h; posZ = h; prevZ = h; visualZ = h;
        }
    }

    public void update(float dt) {
        if (terrain == null || dt <= 0) return;

        // behavior: idle, or walk/run toward the wander target
        float wishX = 0, wishY = 0;
        if (hasTarget) {
            float dx = targetX - body.x, dy = targetY - body.y;
            float dist = (float) Math.hypot(dx, dy);
            if (dist < ARRIVE_DIST) {
                hasTarget = false;
                idleTimer = 2f + random.nextFloat() * 5f;
            } else {
                float speed = running ? runSpeed : walkSpeed;
                wishX = dx / dist * speed;
                wishY = dy / dist * speed;
                yaw = turnToward(yaw, (float) Math.atan2(dx, dy), TURN_RATE * dt);
            }
        } else {
            idleTimer -= dt;
            if (idleTimer <= 0f) {
                // new target within the wander radius of home
                float ang = random.nextFloat() * (float) (Math.PI * 2);
                float r = (0.3f + random.nextFloat() * 0.7f) * wanderRadius;
                targetX = homeX + (float) Math.cos(ang) * r;
                targetY = homeY + (float) Math.sin(ang) * r;
                hasTarget = true;
                running = random.nextFloat() < 0.15f;
            }
        }

        accumulator += Math.min(dt, 0.1f);
        while (accumulator >= STEP) {
            prevX = body.x; prevY = body.y; prevZ = body.z;
            simulate(STEP, wishX, wishY);
            accumulator -= STEP;
        }
        float a = accumulator / STEP;
        posX = prevX + (body.x - prevX) * a;
        posY = prevY + (body.y - prevY) * a;
        float targetZ = prevZ + (body.z - prevZ) * a;
        if (Float.isNaN(visualZ) || Math.abs(targetZ - visualZ) > 2f) {
            visualZ = targetZ;
        } else if (body.grounded && targetZ > visualZ) {
            visualZ = Math.min(targetZ, visualZ + 4.5f * dt);
        } else {
            visualZ = targetZ;
        }
        posZ = visualZ;

        // animation follows the physical state
        boolean moving = hasTarget && (wishX != 0 || wishY != 0);
        float speed = running ? runSpeed : walkSpeed;
        anim.setPlaybackRate(
            anim.state() == AnimController.State.WALK ? speed / 1.5f :
            anim.state() == AnimController.State.RUN ? speed / 4.0f : 1f);
        if (moving && body.grounded) {
            anim.request(running ? AnimController.State.RUN : AnimController.State.WALK);
        } else if (!moving && body.grounded) {
            anim.request(AnimController.State.IDLE);
        }
        anim.update(dt);
    }

    private void simulate(float dt, float wishX, float wishY) {
        if (!mover.covered(body, 1.5f)) {
            terrain.gather(body.x - 5f, body.y - 5f, body.z - 3f, body.x + 5f, body.y + 5f, body.z + 5f, soup);
        }
        float px = body.x, py = body.y;
        mover.step(body, wishX, wishY, dt);
        // stuck against an obstacle: give up on this target after a while
        if (hasTarget) {
            float progressed = (float) Math.hypot(body.x - px, body.y - py);
            float wanted = (float) Math.hypot(wishX, wishY) * dt;
            if (body.blocked && wanted > 1e-4f && progressed < wanted * 0.3f) {
                stuckTimer += dt;
                if (stuckTimer > 1.5f) {
                    hasTarget = false;
                    idleTimer = 1f + random.nextFloat() * 2f;
                    stuckTimer = 0f;
                }
            } else {
                stuckTimer = 0f;
            }
        }
    }

    private static float turnToward(float current, float target, float maxDelta) {
        float d = target - current;
        while (d > Math.PI) d -= (float) (Math.PI * 2);
        while (d < -Math.PI) d += (float) (Math.PI * 2);
        if (Math.abs(d) <= maxDelta) return target;
        return current + Math.signum(d) * maxDelta;
    }

    /** Same instance-matrix composition as the hero: base conversion rotated by facing yaw. */
    public void writeInstanceMatrix(float[] base, float[] out) {
        float c = (float) Math.cos(-(yaw + FACING_OFFSET));
        float s = (float) Math.sin(-(yaw + FACING_OFFSET));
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
