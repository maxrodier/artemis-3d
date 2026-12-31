package ca.artemis.engine.render.scene;

import ca.artemis.engine.core.Keyboard;

/** Weather state consumed by the renderer; implementations own the game-specific climate model. */
public interface RenderWeather {

    void update(float dt, float camX, float camY, float camZ, Keyboard keyboard);

    float getRain();
    float getSnow();
    float getWetness();
    float getSnowCover();
    float getOvercast();
    float getWindX();
    float getWindY();
    float getIndoor();
}
