package ca.artemis.game;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;

import org.lwjgl.glfw.GLFW;

import ca.artemis.engine.ArtemisEngine;
import ca.artemis.engine.sessions.Session;
import ca.artemis.engine.sessions.SessionManager;
import ca.artemis.engine.render.entity.EntityRenderData;
import ca.artemis.game.scenes.MainScene;
import ca.artemis.engine.render.ArtemisRenderingEngine;
import ca.artemis.engine.render.world.FlyCamera;
import ca.artemis.game.world.Screenshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class GameManager implements AutoCloseable {

    private static GameManager currentInstance;

    private final ArtemisEngine engine;
    private final ArtemisRenderingEngine renderingEngine;
    private final SessionManager sessionManager;

    private long lastTime = System.nanoTime();
    private float frameCounter = 0;
    private int frames;
    private int totalFrames;
    private static final int autoShotFrames = Integer.parseInt(System.getProperty("autoshotframe", "180"));
    private List<String[]> shotQueue;
    private ca.artemis.game.world.RouteCapture routeCapture;
    private boolean routeCaptureChecked;
    private int pendingCaptureFrame = -1;
    private String pendingCapturePath;
    private long cpuAcquireNanos;
    private long cpuSessionNanos;
    private long cpuRenderNanos;
    private long cpuEngineNanos;
    private long cpuFrameNanos;
    private int cpuProfileFrames;

    private GameManager() {
        this.engine = ArtemisEngine.instance();
        this.renderingEngine = new ArtemisRenderingEngine(engine.getContext(), engine.getWindow());
        this.sessionManager = new SessionManager();

        sessionManager.loadInitialSession(() -> new MainScene(engine, renderingEngine));
    }

    @Override
    public void close() throws Exception {
        VK11.vkDeviceWaitIdle(engine.getContext().getDevice().getHandle());

        sessionManager.close();
        renderingEngine.close();
        engine.close();
    }

    public void update() {
        long frameStart = System.nanoTime();
        long sessionStart = frameStart;
        long sessionEnd = frameStart;
        long renderStart = frameStart;
        long renderEnd = frameStart;
        long acquireStart = frameStart;
        long acquireEnd = frameStart;
        boolean renderedFrame = false;
        if(sessionManager.updatePublicSession()) {
            lastTime = System.nanoTime();
        }
        if(sessionManager.hasActiveSession()) {
            try(MemoryStack stack = MemoryStack.stackPush()) {
                acquireStart = System.nanoTime();
                boolean frameAcquired = renderingEngine.update(stack);
                acquireEnd = System.nanoTime();
                if(frameAcquired) {
                    long currentTime = System.nanoTime();
                    float deltaTime = (currentTime - lastTime) / 1_000_000_000f;
                    lastTime = currentTime;
                    frameCounter += deltaTime;


                    Session session = sessionManager.getActiveSession();
                    sessionStart = System.nanoTime();
                    session.update(stack, deltaTime);
                    sessionEnd = System.nanoTime();

                    if(frameCounter >= 1) {
                        System.out.println(frames + " fps");
                        frames = 0;
                        frameCounter -= 1;
                    }

                    renderStart = System.nanoTime();
                    renderingEngine.render(stack);
                    renderEnd = System.nanoTime();
                    renderedFrame = true;
                    frames++;
                    totalFrames++;

                    if(engine.getKeyboard().isKeyPressed(GLFW.GLFW_KEY_F12)) {
                        try {
                            Path screenshotDirectory = RuntimePaths.screenshotDirectory();
                            Files.createDirectories(screenshotDirectory);
                            Screenshot.captureWorld(engine.getContext(), renderingEngine,
                                screenshotDirectory.resolve("shot_" + System.currentTimeMillis() + ".png").toString());
                        } catch(Exception e) {
                            System.out.println("[screenshot] unable to create screenshot directory: " + e.getMessage());
                        }
                    }
                    String autoShot = System.getProperty("autoscreenshot");
                    if(autoShot != null && totalFrames == autoShotFrames) {
                        Screenshot.captureWorld(engine.getContext(), renderingEngine, autoShot);
                    }
                    // multi-shot variant: -Dautoscreenshots=frame1:path1,frame2:path2 (no teleport, follow-cam as-is)
                    String multi = System.getProperty("autoscreenshots");
                    if(multi != null) {
                        for(String spec : multi.split(",")) {
                            String[] fp = spec.split(":", 2);
                            if(fp.length == 2 && totalFrames == Integer.parseInt(fp[0])) {
                                Screenshot.captureWorld(engine.getContext(), renderingEngine, fp[1]);
                            }
                        }
                    }
                    RenderDocTrigger.frame(totalFrames);
                    if(!routeCaptureChecked) {
                        routeCaptureChecked = true;
                        routeCapture = ca.artemis.game.world.RouteCapture.tryCreate(engine);
                    }
                    if(routeCapture != null) {
                        routeCapture.update(totalFrames, renderingEngine);
                    } else {
                        processShotQueue();
                    }
                    String autoExit = System.getProperty("autoexit");
                    if(autoExit != null && totalFrames >= Integer.parseInt(autoExit)) {
                        System.out.println("[autoexit] done");
                        try {
                            close();
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                        System.exit(0);
                    }
                }
            }
        }
        long engineStart = System.nanoTime();
        engine.update();
        long frameEnd = System.nanoTime();
        if (renderedFrame) {
            cpuAcquireNanos += acquireEnd - acquireStart;
            cpuSessionNanos += sessionEnd - sessionStart;
            cpuRenderNanos += renderEnd - renderStart;
            cpuEngineNanos += frameEnd - engineStart;
            cpuFrameNanos += frameEnd - frameStart;
            if (++cpuProfileFrames % 120 == 0) {
                double frames = cpuProfileFrames;
                System.out.printf("[frame-cpu] acquire %.2f ms, session-update %.2f ms, submit/render %.2f ms, engine-update %.2f ms, total %.2f ms%n",
                    cpuAcquireNanos / 1e6 / frames, cpuSessionNanos / 1e6 / frames, cpuRenderNanos / 1e6 / frames,
                    cpuEngineNanos / 1e6 / frames, cpuFrameNanos / 1e6 / frames);
                cpuAcquireNanos = cpuSessionNanos = cpuRenderNanos = cpuEngineNanos = cpuFrameNanos = 0;
                cpuProfileFrames = 0;
            }
        }
    }

    /**
     * Scripted validation captures. The spec file defaults to
     * <java.io.tmpdir>/artemis_shots.txt and can be redirected with
     * artemis.shotSpec or ARTEMIS_SHOT_SPEC. Lines:
     *   frame,x,y,z,yawDeg,pitchDeg,outpath
     * At the given frame the camera teleports; the capture happens 2 frames later.
     */
    private void processShotQueue() {
        if (shotQueue == null) {
            shotQueue = new ArrayList<>();
            try {
                Path f = RuntimePaths.shotSpecFile();
                if (Files.exists(f)) {
                    for (String line : Files.readAllLines(f)) {
                        line = line.trim();
                        if (!line.isEmpty() && !line.startsWith("#")) shotQueue.add(line.split(","));
                    }
                }
            } catch (Exception e) {
                System.out.println("[shots] failed to read spec: " + e);
            }
        }
        for (String[] s : shotQueue) {
            if (Integer.parseInt(s[0].trim()) == totalFrames) {
                EntityRenderData rd = renderingEngine.getEntityRenderer().getRenderData();
                FlyCamera cam = rd.getCamera();
                cam.posX = Float.parseFloat(s[1].trim());
                cam.posY = Float.parseFloat(s[2].trim());
                cam.posZ = Float.parseFloat(s[3].trim());
                cam.yaw = (float) Math.toRadians(Double.parseDouble(s[4].trim()));
                cam.pitch = (float) Math.toRadians(Double.parseDouble(s[5].trim()));
                cam.freezeFrames = 3;
                pendingCaptureFrame = totalFrames + 2;
                pendingCapturePath = s[6].trim();
                System.out.println("[shots] teleport for " + pendingCapturePath);
            }
        }
        if (pendingCaptureFrame == totalFrames && pendingCapturePath != null) {
            Screenshot.captureWorld(engine.getContext(), renderingEngine, pendingCapturePath);
            pendingCaptureFrame = -1;
            pendingCapturePath = null;
        }
    }

    public boolean isCloseRequested() {
        return engine.getWindow().isCloseRequested();
    }

    public static GameManager instance() {
        if(currentInstance == null) {
            currentInstance = new GameManager();
        }
        return currentInstance;
    }
}
