package ca.artemis.engine.render.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;

class SteppedDirectionTest {

    @Test
    void holdsUntilTheDirectionHasTurnedByAStep() {
        SteppedDirection direction = new SteppedDirection(0.2f);
        assertArrayEquals(at(0.0), direction.follow(at(0.0)));
        assertArrayEquals(at(0.0), direction.follow(at(0.19)));
        assertArrayEquals(at(0.21), direction.follow(at(0.21)));
        assertArrayEquals(at(0.21), direction.follow(at(0.05)));
        assertArrayEquals(at(-30.0), direction.follow(at(-30.0)));
    }

    @Test
    void aZeroStepFollowsContinuously() {
        SteppedDirection direction = new SteppedDirection(0f);
        direction.follow(at(0.0));
        assertArrayEquals(at(0.001), direction.follow(at(0.001)));
    }

    private static float[] at(double degrees) {
        double a = Math.toRadians(degrees);
        return new float[] {(float) Math.sin(a), 0f, (float) Math.cos(a)};
    }
}
