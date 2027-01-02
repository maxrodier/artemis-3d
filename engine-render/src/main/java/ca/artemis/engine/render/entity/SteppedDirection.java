package ca.artemis.engine.render.entity;

/**
 * Follows a unit direction in steps: the value is held until the input has turned by at least the step angle.
 * Used for the shadow sun, so that shadow maps keep the same content between steps.
 */
final class SteppedDirection {

    private final double cosStep;
    private float[] held;

    SteppedDirection(float stepDegrees) {
        cosStep = stepDegrees > 0f ? Math.cos(Math.toRadians(stepDegrees)) : 2.0;
    }

    float[] follow(float[] direction) {
        if (held == null || (double) held[0] * direction[0] + (double) held[1] * direction[1] + (double) held[2] * direction[2] < cosStep) {
            held = direction.clone();
        }
        return held;
    }
}
