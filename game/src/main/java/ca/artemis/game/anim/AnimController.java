package ca.artemis.game.anim;

import ca.artemis.engine.anim.AnimationClip;

/**
 * Small animation state machine: looping locomotion states (idle/walk/run) plus one-shot
 * jump, with fixed-duration crossfades between states. Blending happens in local pose
 * space inside PoseSampler.evaluateBlend; this class only tracks clip times and weights.
 */
public class AnimController {

    public enum State { IDLE, WALK, RUN, JUMP, SWIM_IDLE, SWIM_SLOW, SWIM_FAST }

    private static final float FADE_SECONDS = 0.25f;

    private final AnimationClip idle;
    private final AnimationClip walk;
    private final AnimationClip run;
    private final AnimationClip jump;

    private AnimationClip swimIdle, swimSlow, swimFast;

    private State state = State.IDLE;
    private AnimationClip current;
    private float currentTime;
    private AnimationClip previous;
    private float previousTime;
    private float fade;         // 0..1 progress of the crossfade into current
    private boolean fading;
    private float playbackRate = 1f;

    public AnimController(AnimationClip idle, AnimationClip walk, AnimationClip run, AnimationClip jump) {
        this.idle = idle;
        this.walk = walk;
        this.run = run;
        this.jump = jump;
        this.current = idle;
    }

    /** Optional swim clips; swim requests are ignored while a clip is missing. */
    public void setSwimClips(AnimationClip idle, AnimationClip slow, AnimationClip fast) {
        this.swimIdle = idle; this.swimSlow = slow; this.swimFast = fast;
    }

    public State state() {
        return state;
    }

    /** True when a one-shot (jump) has played through; the pose holds on the last frame. */
    public boolean finished() {
        return current != null && currentTime >= current.duration - 1e-3f;
    }

    /** Scales clip time advance; use speed/clipSpeed so locomotion feet track the ground. */
    public void setPlaybackRate(float rate) {
        playbackRate = rate;
    }

    /** Switch locomotion state; same-state requests are ignored. JUMP always retriggers. */
    public void request(State target) {
        if (target == state && target != State.JUMP) return;
        AnimationClip targetClip = clipFor(target);
        if (targetClip == null) return;
        // chain fades sensibly: if mid-fade, freeze the blended pose time-wise by restarting
        // the fade from the outgoing side; simple and robust for a 0.25s window
        previous = current;
        previousTime = currentTime;
        current = targetClip;
        currentTime = 0f;
        state = target;
        fade = 0f;
        fading = true;
    }

    public void update(float dt) {
        dt *= playbackRate;
        currentTime += dt;
        if (state == State.JUMP) {
            // hold the final airborne frame when the one-shot ends; HeroController exits the
            // state on landing. Restarting locomotion here caused a visible second jump clip:
            // airtime (0.73s) is longer than the clip (0.56s), the fall rule then retriggered it.
            if (currentTime >= jump.duration) currentTime = jump.duration - 1e-3f;
        } else if (current != null && current.duration > 0 && currentTime > current.duration) {
            currentTime %= current.duration;
        }
        if (fading) {
            fade += dt / FADE_SECONDS;
            previousTime += dt;
            if (previous != null && previous.duration > 0 && previousTime > previous.duration) {
                previousTime %= previous.duration;
            }
            if (fade >= 1f) {
                fading = false;
                previous = null;
            }
        }
    }

    /** Write the blend operands for PoseSampler.evaluateBlend into out: [0]=timeA [1]=timeB [2]=weightB. */
    public void blendOperands(AnimationClip[] clips, float[] out) {
        if (fading && previous != null) {
            clips[0] = previous;
            clips[1] = current;
            out[0] = previousTime;
            out[1] = currentTime;
            out[2] = fade;
        } else {
            clips[0] = current;
            clips[1] = null;
            out[0] = currentTime;
            out[1] = 0f;
            out[2] = 0f;
        }
    }

    private AnimationClip clipFor(State s) {
        switch (s) {
            case WALK: return walk;
            case RUN: return run;
            case JUMP: return jump;
            case SWIM_IDLE: return swimIdle;
            case SWIM_SLOW: return swimSlow;
            case SWIM_FAST: return swimFast;
            default: return idle;
        }
    }
}
