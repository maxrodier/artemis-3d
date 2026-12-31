package ca.artemis.engine.sessions;

import java.util.function.Supplier;

import ca.artemis.engine.scenes.Scene;

public class SessionManager implements AutoCloseable {
    
    private Session sessionInWaiting = null;
    private Session activeSession = null;

    @Override
    public void close() throws Exception {
        if(sessionInWaiting != null) {
            sessionInWaiting.close();
        }
        if(activeSession != null) {
            activeSession.close();
        }
    }

    public void loadInitialSession(Supplier<Scene> initialScene) {
        createNewSession(initialScene);
    }

    private void createNewSession(Supplier<Scene> sceneSupplier) {
        this.sessionInWaiting = new Session(sceneSupplier.get());
    }

    public boolean updatePublicSession() {
        if(sessionInWaiting == null) {
            return false;
        }

        Session oldSession = activeSession;
        this.activeSession = sessionInWaiting;
        this.activeSession.init();
        this.sessionInWaiting = null;

        if(oldSession != null) {
            try {
                oldSession.close();
            } catch(Exception e) {
                new RuntimeException("Could not close session.", e);
            }
        }
        
        return true;
    }

    public Session getActiveSession() {
        return activeSession;
    }

    public boolean hasActiveSession() {
        return activeSession != null;
    }

}
