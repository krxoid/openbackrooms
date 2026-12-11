
package krxoid.memories.openbackrooms.renderer;

import org.joml.Matrix4f;
import org.joml.Vector3f;

public final class Camera {

    private final Vector3f position =
            new Vector3f(0.0f, 1.65f, 4.5f);

    private final Vector3f worldUp =
            new Vector3f(0.0f, 1.0f, 0.0f);

    private final Vector3f front = new Vector3f();
    private final Vector3f right = new Vector3f();
    private final Vector3f up = new Vector3f();

    private float yaw = -90.0f;
    private float pitch = 0.0f;

    private static final float MAX_PITCH = 89.0f;

    public Camera() {
        updateVectors();
    }

    public void rotate(float deltaX, float deltaY) {
        float sensitivity = 0.1f;

        yaw += deltaX * sensitivity;
        pitch -= deltaY * sensitivity;

        pitch = Math.clamp(pitch,
                -MAX_PITCH, MAX_PITCH);

        updateVectors();
    }

    public void move(
            float forwardAmount,
            float rightAmount,
            float verticalAmount,
            float deltaTime
    ) {
        float speed = 4.0f * deltaTime;

        position.fma(
                forwardAmount * speed,
                front
        );

        position.fma(
                rightAmount * speed,
                right
        );

        position.fma(
                verticalAmount * speed,
                worldUp
        );
    }

    private void updateVectors() {
        float yawRadians = (float) Math.toRadians(yaw);
        float pitchRadians = (float) Math.toRadians(pitch);

        front.set(
                (float) (Math.cos(yawRadians) * Math.cos(pitchRadians)),
                (float) Math.sin(pitchRadians),
                (float) (Math.sin(yawRadians) * Math.cos(pitchRadians))
        ).normalize();

        front.cross(worldUp, right).normalize();
        right.cross(front, up).normalize();
    }

    public Matrix4f viewMatrix() {
        return new Matrix4f().lookAt(
                position,
                new Vector3f(position).add(front),
                up
        );
    }

    public Vector3f position() {
        return position;
    }

    public Vector3f front() {
        return new Vector3f(front);
    }

    public Vector3f right() {
        return new Vector3f(right);
    }

    public Vector3f up() {
        return new Vector3f(up);
    }
}
