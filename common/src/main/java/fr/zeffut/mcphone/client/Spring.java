package fr.zeffut.mcphone.client;

/** Ressort amorti (masse 1) intégré en sous-pas pour rester stable quel que soit le framerate. */
final class Spring {
    float value;
    float velocity;
    private final float stiffness;
    private final float damping;

    Spring(float stiffness, float damping) {
        this.stiffness = stiffness;
        this.damping = damping;
    }

    void update(float target, float dt) {
        int steps = Math.max(1, (int) Math.ceil(dt / 0.004f));
        float h = dt / steps;
        for (int i = 0; i < steps; i++) {
            float accel = stiffness * (target - value) - damping * velocity;
            velocity += accel * h;
            value += velocity * h;
        }
    }

    void impulse(float dv) { velocity += dv; }

    void reset() { value = 0f; velocity = 0f; }
}
