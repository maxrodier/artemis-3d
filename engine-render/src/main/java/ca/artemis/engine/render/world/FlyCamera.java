package ca.artemis.engine.render.world;

import org.lwjgl.glfw.GLFW;

import ca.artemis.engine.maths.Matrix4f;
import ca.artemis.engine.core.Keyboard;
import ca.artemis.engine.core.Mouse;

/**
 * God-like free-fly camera for a Z-up world.
 * WASD = move, Space = up, C = down, Shift = boost, mouse = look.
 */
public class FlyCamera {

    private static final float MOUSE_SENS = 0.0022f;
    private static final float BASE_SPEED = 5.0f;
    private static final float BOOST_MULT = 24.0f;

    public float posX, posY, posZ;
    public float yaw = 0.0f;    // radians, 0 = looking +Y
    public float pitch = 0.0f;  // radians, + = looking up (+Z)

    private long lastTime = System.nanoTime();
    private boolean cursorCaptured = true;
    private final long windowId;

    public FlyCamera(float x, float y, float z, float yaw, float pitch, long windowId) {
        this.posX = x; this.posY = y; this.posZ = z;
        this.yaw = yaw; this.pitch = pitch;
        this.windowId = windowId;
        GLFW.glfwSetInputMode(windowId, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);
    }

    // scripted captures: input ignored while > 0 so user input can't fight the teleport
    public int freezeFrames = 0;

    /** When true, WASD/Space/C movement input is ignored (mouse look still applies). */
    public boolean suppressMovement = false;

    public void update(Keyboard kb, Mouse mouse) {
        if (freezeFrames > 0) {
            freezeFrames--;
            lastTime = System.nanoTime();
            return;
        }
        // left click toggles mouse capture
        if (mouse.isButtonPressed(GLFW.GLFW_MOUSE_BUTTON_LEFT)) {
            cursorCaptured = !cursorCaptured;
            GLFW.glfwSetInputMode(windowId, GLFW.GLFW_CURSOR,
                cursorCaptured ? GLFW.GLFW_CURSOR_DISABLED : GLFW.GLFW_CURSOR_NORMAL);
        }
        // look (only while captured, so releasing the cursor doesn't spin the camera)
        if (cursorCaptured) {
            yaw += mouse.getDx() * MOUSE_SENS;
            pitch -= mouse.getDy() * MOUSE_SENS;
            float lim = (float) (Math.PI / 2 - 0.01);
            pitch = Math.max(-lim, Math.min(lim, pitch));
        }

        long now = System.nanoTime();
        float dt = Math.min((now - lastTime) / 1_000_000_000f, 0.1f);
        lastTime = now;

        if (suppressMovement) return; // hero-control mode: WASD belongs to the character

        float speed = BASE_SPEED * (kb.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) ? BOOST_MULT : 1.0f) * dt;

        float cp = (float) Math.cos(pitch);
        float fx = (float) Math.sin(yaw) * cp;
        float fy = (float) Math.cos(yaw) * cp;
        float fz = (float) Math.sin(pitch);

        // move along full view direction (pitch included) + strafe + vertical
        float rX = (float) Math.cos(yaw);
        float rY = -(float) Math.sin(yaw);

        float mx = 0, my = 0, mz = 0;
        if (kb.isKeyDown(GLFW.GLFW_KEY_W)) { mx += fx; my += fy; mz += fz; }
        if (kb.isKeyDown(GLFW.GLFW_KEY_S)) { mx -= fx; my -= fy; mz -= fz; }
        if (kb.isKeyDown(GLFW.GLFW_KEY_D)) { mx += rX; my += rY; }
        if (kb.isKeyDown(GLFW.GLFW_KEY_A)) { mx -= rX; my -= rY; }
        if (kb.isKeyDown(GLFW.GLFW_KEY_SPACE)) mz += 1;
        if (kb.isKeyDown(GLFW.GLFW_KEY_C)) mz -= 1;

        float len = (float) Math.sqrt(mx*mx + my*my + mz*mz);
        if (len > 1e-5f) {
            posX += mx / len * speed;
            posY += my / len * speed;
            posZ += mz / len * speed;
        }
    }

    public float[] forward() {
        float cp = (float) Math.cos(pitch);
        return new float[]{
            (float) Math.sin(yaw) * cp,
            (float) Math.cos(yaw) * cp,
            (float) Math.sin(pitch)
        };
    }

    public float[] viewMatrix() {
        float[] f = forward();
        return Matrix4f.lookAt(posX, posY, posZ,
            posX + f[0], posY + f[1], posZ + f[2]);
    }

    public float[] eye() {
        return new float[]{posX, posY, posZ};
    }
}
