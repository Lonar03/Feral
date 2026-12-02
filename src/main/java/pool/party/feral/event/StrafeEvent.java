package pool.party.feral.event;

import pool.party.feral.platform.ornithe.ForgeEvents;

public class StrafeEvent extends ForgeEvents.Event {
    private float forward;
    private float strafe;
    private float friction;
    private float yaw;
    private Runnable afterMovement;

    public StrafeEvent(float strafe, float forward, float friction, float yaw) {
        this.strafe = strafe;
        this.forward = forward;
        this.friction = friction;
        this.yaw = yaw;
    }

    public float getStrafe() {
        return this.strafe;
    }

    public void setStrafe(float strafe) {
        this.strafe = strafe;
    }

    public float getForward() {
        return this.forward;
    }

    public void setForward(float forward) {
        this.forward = forward;
    }

    public float getFriction() {
        return this.friction;
    }

    public void setFriction(float friction) {
        this.friction = friction;
    }

    public float getYaw() {
        return this.yaw;
    }

    public void setYaw(float yaw) {
        this.yaw = yaw;
    }

    public void afterMovement(Runnable action) {
        Runnable previous = this.afterMovement;
        this.afterMovement = previous == null
                ? action
                : () -> {
                    previous.run();
                    action.run();
                };
    }

    public void completeMovement() {
        if (this.afterMovement != null) this.afterMovement.run();
    }
}
