package ca.artemis.game;

import org.lwjgl.glfw.GLFW;

import ca.artemis.engine.ArtemisEngine;

public class Main {

    /**
     * Adanos-style command-line interface. All options map onto system
     * properties consumed downstream, so -D equivalents keep working.
     *
     *   --width px --height px         window/backbuffer size (default 1920x1080)
     *   --field-of-view deg            vertical fov (default 60)
     *   --frames N                     exit after N rendered frames
     *   --headless                     keep the render window hidden
     *   --capture                      route capture mode (requires --route)
     *   --route file                   g3-camera-route-v1 camera script
     *   --output dir                   capture output directory
     *   --origin x y z                 route origin in G3 cm (default 91000 5300 -11500)
     *   --tree species.spt             single-tree preview mode
     *   --lod N                        force preview lod level
     *   --seed N                       preview generation seed
     *   --time-of-day minutes          freeze the day cycle
     */
    public static void main(String[] args) throws Exception {
        parseArgs(args);
        if(Boolean.getBoolean("artemis.forward")) {
            throw new IllegalArgumentException("artemis.forward was removed; the deferred renderer is the only rendering path");
        }
        if("legacy".equals(System.getProperty("artemis.meshBasis"))) {
            throw new IllegalArgumentException("artemis.meshBasis=legacy was removed; world-baked mesh basis is the only supported basis");
        }
        if(TreePreview.requested()) {
            // headless numeric validation: build the species, dump counts, exit.
            // (visual isolated preview is a later milestone; use route captures
            // at tree instances in the meantime)
            int code = TreePreview.runHeadless();
            System.exit(code < 0 ? 1 : 0);
        }
        try(GameManager gameManager = GameManager.instance()) {
            while(!gameManager.isCloseRequested()) {
                tempStuff();
                gameManager.update();
            }
        }
    }

    private static void parseArgs(String[] args) {
        for(int i = 0; i < args.length; i++) {
            String a = args[i];
            try {
                switch(a) {
                    case "--width" -> System.setProperty("artemis.width", args[++i]);
                    case "--height" -> System.setProperty("artemis.height", args[++i]);
                    case "--field-of-view" -> System.setProperty("artemis.fov", args[++i]);
                    case "--frames" -> System.setProperty("autoexit", args[++i]);
                    case "--capture" -> System.setProperty("artemis.capture", "true");
                    case "--headless" -> System.setProperty("artemis.headless", "true");
                    case "--route" -> System.setProperty("artemis.route", args[++i]);
                    case "--output" -> System.setProperty("artemis.captureOutput", args[++i]);
                    case "--origin" -> {
                        System.setProperty("artemis.originX", args[++i]);
                        System.setProperty("artemis.originY", args[++i]);
                        System.setProperty("artemis.originZ", args[++i]);
                    }
                    case "--tree" -> System.setProperty("artemis.treePreview", args[++i]);
                    case "--lod" -> System.setProperty("artemis.treeLod", args[++i]);
                    case "--seed" -> System.setProperty("artemis.treeSeed", args[++i]);
                    case "--time-of-day" -> System.setProperty("artemis.dayMinutes", args[++i]);
                    default -> {
                        if(a.startsWith("--")) System.out.println("[cli] unknown option " + a);
                    }
                }
            } catch(IndexOutOfBoundsException e) {
                System.out.println("[cli] missing value for " + a);
            }
        }
    }

    public static void tempStuff() {
        if(ArtemisEngine.instance().getKeyboard().isKeyPressed(GLFW.GLFW_KEY_F11)) {
            ArtemisEngine.instance().getWindow().toggleFullscreen();
        }
    }
}
