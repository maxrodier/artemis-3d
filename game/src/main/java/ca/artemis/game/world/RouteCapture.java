package ca.artemis.game.world;

import ca.artemis.engine.render.ArtemisRenderingEngine;
import ca.artemis.engine.render.entity.EntityRenderData;
import ca.artemis.engine.render.world.FlyCamera;
import ca.artemis.engine.ArtemisEngine;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Adanos-compatible scripted camera capture. Reads g3-camera-route-v1 files:
 *   header line "g3-camera-route-v1"
 *   data lines  frame x y z yaw pitch
 * positions in meters relative to --origin (G3 cm), angles in radians.
 *
 * Coordinate conversion (validated against the reference engine):
 *   render.x = originXcm/100 + route.x     (east)
 *   render.y = originZcm/100 + route.z     (north)
 *   render.z = originYcm/100 + route.y     (up)
 * yaw/pitch pass through unchanged.
 *
 * Per keyframe the camera is teleported and the converged frame written to
 * <output>/route-<frame>.png. Diagnostics mirror the reference:
 * camera-frames.tsv (sampled poses) and capture-settings.tsv.
 */
public class RouteCapture {

    private static final class Key {
        int frame; float x, y, z, yaw, pitch;
    }

    private final List<Key> keys = new ArrayList<>();
    private final Path outDir;
    private final float originXcm, originYcm, originZcm;
    private final PrintWriter cameraFrames;
    private int nextKey = 0;
    private int pendingFrame = -1;
    private int pendingKeyFrame = -1;
    private int activationFrame = -1;
    private boolean done = false;

    public static RouteCapture tryCreate(ArtemisEngine engine) {
        if(!Boolean.parseBoolean(System.getProperty("artemis.capture", "false"))) return null;
        String route = System.getProperty("artemis.route");
        if(route == null) {
            System.out.println("[capture] --capture requires --route");
            return null;
        }
        try {
            return new RouteCapture(engine, Path.of(route));
        } catch(IOException e) {
            System.out.println("[capture] failed to read route: " + e.getMessage());
            return null;
        }
    }

    private RouteCapture(ArtemisEngine engine, Path routeFile) throws IOException {
        this.originXcm = Float.parseFloat(System.getProperty("artemis.originX", "91000"));
        this.originYcm = Float.parseFloat(System.getProperty("artemis.originY", "5300"));
        this.originZcm = Float.parseFloat(System.getProperty("artemis.originZ", "-11500"));
        List<String> lines = Files.readAllLines(routeFile);
        if(lines.isEmpty() || !lines.get(0).trim().equals("g3-camera-route-v1")) {
            throw new IOException("missing g3-camera-route-v1 header");
        }
        for(int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if(line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            if(p.length < 6) throw new IOException("route line " + (i+1) + " needs frame x y z yaw pitch");
            Key k = new Key();
            k.frame = Integer.parseInt(p[0]);
            k.x = Float.parseFloat(p[1]);
            k.y = Float.parseFloat(p[2]);
            k.z = Float.parseFloat(p[3]);
            k.yaw = Float.parseFloat(p[4]);
            k.pitch = Float.parseFloat(p[5]);
            keys.add(k);
        }
        if(keys.isEmpty()) throw new IOException("route has no keyframes");

        this.outDir = Path.of(System.getProperty("artemis.captureOutput", "/tmp/artemis-capture"));
        Files.createDirectories(outDir);
        writeSettings(routeFile);
        this.cameraFrames = new PrintWriter(Files.newBufferedWriter(outDir.resolve("camera-frames.tsv")));
        cameraFrames.println("frame\tx\ty\tz\tyaw\tpitch");
        cameraFrames.flush();
        System.out.println("[capture] route loaded: " + keys.size() + " keyframes -> " + outDir);
    }

    private void writeSettings(Path routeFile) throws IOException {
        try(PrintWriter w = new PrintWriter(Files.newBufferedWriter(outDir.resolve("capture-settings.tsv")))) {
            w.println("schema\tartemis-capture-settings-v1");
            w.println("renderer\tvulkan");
            w.println("width\t" + System.getProperty("artemis.width", "1920"));
            w.println("height\t" + System.getProperty("artemis.height", "1080"));
            w.println("field_of_view\t" + System.getProperty("artemis.fov", ca.artemis.engine.render.RenderConfig.DEFAULT_FOV_DEGREES));
            w.println("origin_cm\t" + (int) originXcm + "\t" + (int) originYcm + "\t" + (int) originZcm);
            w.println("route\t" + routeFile);
            w.println("day_minutes\t" + System.getProperty("artemis.dayMinutes", "running"));
            w.println("keyframes\t" + keys.size());
        }
    }

    /** @return true while the route still has work; false once finished. */
    public boolean update(int totalFrames, ArtemisRenderingEngine renderingEngine) {
        if(done) return false;
        // frame numbers are relative to capture activation, not process start,
        // so the same route file drives engines with different loading times
        if(activationFrame == -1) activationFrame = totalFrames;
        int routeFrame = totalFrames - activationFrame;
        EntityRenderData rd = renderingEngine.getEntityRenderer().getRenderData();
        FlyCamera cam = rd.getCamera();

        if(pendingFrame == routeFrame) {
            String out = outDir.resolve("route-" + pendingKeyFrame + ".png").toString();
            Screenshot.captureWorld(
                ca.artemis.engine.ArtemisEngine.instance().getContext(), renderingEngine, out);
            pendingFrame = -1;
            System.out.println("[capture] wrote route-" + pendingKeyFrame + ".png");
            if(nextKey >= keys.size()) {
                done = true;
                cameraFrames.close();
                System.out.println("[capture] route complete");
                return false;
            }
        }

        if(nextKey < keys.size() && keys.get(nextKey).frame <= routeFrame && pendingFrame == -1) {
            Key k = keys.get(nextKey++);
            cam.posX = originXcm / 100f + k.x;
            cam.posY = originZcm / 100f + k.z;
            cam.posZ = originYcm / 100f + k.y;
            cam.yaw = k.yaw;
            cam.pitch = k.pitch;
            cam.freezeFrames = 3;
            pendingFrame = routeFrame + 2;
            pendingKeyFrame = k.frame;
            cameraFrames.printf(Locale.ROOT, "%d\t%.6f\t%.6f\t%.6f\t%.6f\t%.6f%n",
                k.frame, (double) k.x, (double) k.y, (double) k.z, (double) k.yaw, (double) k.pitch);
            cameraFrames.flush();
            System.out.println("[capture] teleport keyframe " + k.frame);
        }
        return true;
    }

    public boolean isDone() {
        return done;
    }
}
