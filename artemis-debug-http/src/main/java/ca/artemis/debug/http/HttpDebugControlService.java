package ca.artemis.debug.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;

import ca.artemis.debug.DebugControlContext;
import ca.artemis.debug.DebugControlService;

/**
 * ServiceLoader entry point for the optional loopback HTTP debug-control transport.
 */
public final class HttpDebugControlService implements DebugControlService {

    private static final String ENABLED_PROPERTY = "artemis.debug.http.enabled";
    private static final String PORT_PROPERTY = "artemis.debug.http.port";
    private static final String TOKEN_PROPERTY = "artemis.debug.http.token";
    private static final String TOKEN_FILE_PROPERTY = "artemis.debug.http.token.file";

    private HttpDebugServer server;

    @Override
    public synchronized void start(DebugControlContext context) {
        if(server != null) {
            throw new IllegalStateException("HTTP debug control service has already been started");
        }
        if(!Boolean.parseBoolean(System.getProperty(ENABLED_PROPERTY, "true"))) {
            return;
        }
        int port = Integer.getInteger(PORT_PROPERTY, 0);
        if(port < 0 || port > 65535) {
            throw new IllegalArgumentException(PORT_PROPERTY + " must be between 0 and 65535");
        }

        String configuredToken = System.getProperty(TOKEN_PROPERTY);
        boolean generatedToken = configuredToken == null || configuredToken.isBlank();
        String token = generatedToken ? UUID.randomUUID().toString() : configuredToken;
        Path tokenFile = null;
        try {
            server = new HttpDebugServer(context, port, token);
            server.start();
            if(generatedToken) {
                tokenFile = writeTokenFile(token);
            }
        } catch(IOException e) {
            cleanupFailedStart(e);
            throw new IllegalStateException("Failed to start debug HTTP server", e);
        } catch(RuntimeException e) {
            cleanupFailedStart(e);
            throw e;
        }

        if(tokenFile == null) {
            System.out.println("Debug HTTP server listening at http://127.0.0.1:" + server.getPort() + HttpDebugServer.API_ROOT);
        } else {
            System.out.println("Debug HTTP server listening at http://127.0.0.1:" + server.getPort() + HttpDebugServer.API_ROOT
                + " (token file: " + tokenFile.toAbsolutePath() + ")");
        }
    }


    private void cleanupFailedStart(Exception failure) {
        if(server != null) {
            try {
                server.close();
            } catch(RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            server = null;
        }
    }

    private static Path writeTokenFile(String token) throws IOException {
        Path tokenFile = Path.of(System.getProperty(TOKEN_FILE_PROPERTY, "target/artemis-debug/debug-token"))
            .toAbsolutePath()
            .normalize();
        Path parent = tokenFile.getParent();
        if(parent != null) {
            Files.createDirectories(parent);
        }
        Path temporaryFile = Files.createTempFile(parent, ".debug-token", ".tmp");
        boolean moved = false;
        try {
            Files.writeString(temporaryFile, token + System.lineSeparator(), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(temporaryFile, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch(UnsupportedOperationException e) {
            }
            moveTokenFile(temporaryFile, tokenFile);
            moved = true;
            return tokenFile;
        } catch(IOException | RuntimeException e) {
            if(!moved) {
                try {
                    Files.deleteIfExists(temporaryFile);
                } catch(IOException cleanupFailure) {
                    e.addSuppressed(cleanupFailure);
                }
            }
            throw e;
        }
    }


    private static void moveTokenFile(Path temporaryFile, Path tokenFile) throws IOException {
        try {
            Files.move(temporaryFile, tokenFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch(AtomicMoveNotSupportedException e) {
            Files.move(temporaryFile, tokenFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public synchronized void close() {
        if(server != null) {
            server.close();
            server = null;
        }
    }
}
