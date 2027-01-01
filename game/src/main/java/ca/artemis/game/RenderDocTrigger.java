package ca.artemis.game;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * Triggers a RenderDoc frame capture from inside the process via the renderdoc
 * in-application API (renderdoc_app.h) using the JDK foreign-function interface.
 * Requires the game to be launched under renderdoc injection, e.g.:
 *   renderdoccmd capture -w -c /tmp/cap -- java -Dartemis.renderdoc=160 -jar game.jar
 * Captures land next to the -c template with the frame number appended.
 * The in-application library is resolved through artemis.renderdoc.library /
 * ARTEMIS_RENDERDOC_LIBRARY when set, otherwise through the platform library path.
 */
public class RenderDocTrigger {

    private static MethodHandle triggerCapture;
    private static int triggerFrame = -1;
    private static boolean fired;

    static {
        String prop = System.getProperty("artemis.renderdoc");
        if (prop != null) {
            try {
                triggerFrame = Integer.parseInt(prop);
                loadRenderDocLibrary();
                Linker linker = Linker.nativeLinker();
                SymbolLookup lookup = SymbolLookup.loaderLookup();
                MemorySegment getApiSym = lookup.find("RENDERDOC_GetAPI").orElseThrow();
                MethodHandle getApi = linker.downcallHandle(getApiSym,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment outPtr = arena.allocate(ValueLayout.ADDRESS);
                    int ret = (int) getApi.invokeExact(10000, outPtr);
                    if (ret != 1) {
                        System.out.println("[renderdoc] GetAPI failed - process not injected?");
                    } else {
                        MemorySegment table = outPtr.get(ValueLayout.ADDRESS, 0).reinterpret(256);
                        MemorySegment triggerSym = table.get(ValueLayout.ADDRESS, 15 * 8);
                        triggerCapture = linker.downcallHandle(triggerSym, FunctionDescriptor.ofVoid());
                        System.out.println("[renderdoc] API hooked, capture triggers at frame " + triggerFrame);
                    }
                }
            } catch (Throwable t) {
                System.out.println("[renderdoc] init failed: " + t);
            }
        }
    }

    private static void loadRenderDocLibrary() {
        String library = System.getProperty("artemis.renderdoc.library");
        if(library == null || library.isBlank()) {
            library = System.getenv("ARTEMIS_RENDERDOC_LIBRARY");
        }
        try {
            if(library != null && !library.isBlank()) {
                System.load(library);
            } else {
                System.loadLibrary("renderdoc");
            }
        } catch(UnsatisfiedLinkError e) {
            System.out.println("[renderdoc] library load did not resolve; trying already-injected copy");
        }
    }

    public static void frame(int totalFrames) {
        if (triggerCapture != null && !fired && totalFrames >= triggerFrame) {
            fired = true;
            try {
                triggerCapture.invokeExact();
                System.out.println("[renderdoc] capture triggered at frame " + totalFrames);
            } catch (Throwable t) {
                System.out.println("[renderdoc] trigger failed: " + t);
            }
        }
    }
}
