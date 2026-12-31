package ca.artemis.debug.http;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ca.artemis.debug.DebugCommand;
import ca.artemis.debug.DebugControlContext;
import ca.artemis.debug.DebugControlService;
import ca.artemis.debug.DebugRenderStats;
import ca.artemis.debug.DebugRequestSnapshot;
import ca.artemis.debug.DebugResourceInfo;

class HttpDebugControlServiceTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void serviceLoaderDiscoversHttpDebugService() {
        boolean discovered = ServiceLoader.load(DebugControlService.class).stream()
            .anyMatch(provider -> provider.type() == HttpDebugControlService.class);

        assertTrue(discovered);
    }

    @Test
    void generatedTokenIsWrittenAtomicallyWithOwnerOnlyPermissionsWhenPosixIsSupported() throws Exception {
        Path tokenFile = temporaryDirectory.resolve("nested/debug-token");
        String previousTokenFile = System.getProperty("artemis.debug.http.token.file");
        String previousToken = System.getProperty("artemis.debug.http.token");
        String previousPort = System.getProperty("artemis.debug.http.port");
        System.setProperty("artemis.debug.http.token.file", tokenFile.toString());
        System.clearProperty("artemis.debug.http.token");
        System.setProperty("artemis.debug.http.port", "0");
        try {
            try(HttpDebugControlService service = new HttpDebugControlService()) {
                service.start(new NoOpDebugControlContext());

                assertTrue(Files.isRegularFile(tokenFile));
                assertNotEquals(0, Files.size(tokenFile));
                try {
                    assertEqualsOwnerOnlyPermissions(tokenFile);
                } catch(UnsupportedOperationException e) {
                }
            }
        } finally {
            restoreProperty("artemis.debug.http.token.file", previousTokenFile);
            restoreProperty("artemis.debug.http.token", previousToken);
            restoreProperty("artemis.debug.http.port", previousPort);
        }
    }

    private static void assertEqualsOwnerOnlyPermissions(Path tokenFile) throws Exception {
        String permissions = PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile));
        assertTrue(permissions.equals("rw-------"), "Unexpected token-file permissions: " + permissions);
    }

    private static void restoreProperty(String name, String value) {
        if(value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    private static final class NoOpDebugControlContext implements DebugControlContext {

        @Override
        public DebugRequestSnapshot submit(DebugCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<DebugRequestSnapshot> getRequest(String id) {
            return Optional.empty();
        }

        @Override
        public List<DebugResourceInfo> listResources() {
            return List.of();
        }

        @Override
        public DebugRenderStats getRenderStats() {
            return DebugRenderStats.empty();
        }
    }
}
