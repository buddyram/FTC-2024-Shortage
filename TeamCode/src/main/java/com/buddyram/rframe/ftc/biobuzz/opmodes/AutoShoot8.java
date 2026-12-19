package com.buddyram.rframe.ftc.biobuzz.opmodes;

import com.buddyram.rframe.RobotException;
import com.buddyram.rframe.Utils;
import com.buddyram.rframe.Vector3D;
import com.buddyram.rframe.actions.TimeoutWrapperAction;
import com.buddyram.rframe.drive.HolonomicDriveInstruction;
import com.buddyram.rframe.ftc.DriveToAndRotateAction;
import com.buddyram.rframe.ftc.biobuzz.BiobuzzBot;
import com.buddyram.rframe.ftc.biobuzz.Globals;
import com.qualcomm.robotcore.eventloop.opmode.Autonomous;

@Autonomous(name = "BIOBUZZ Auto Shoot 8", group = "Biobuzz")
public class AutoShoot8 extends BaseOpmode {
    private static final double HALF_LENGTH = 15.25 / 2;
    private static final double HALF_WIDTH = 14.0 / 2;
    private static final double START_FORWARD = 24;
    private static final Vector3D BLUE_START = new Vector3D(144 - START_FORWARD - HALF_LENGTH, HALF_WIDTH, 0);
    private static final double START_HEADING = 90;

    private static final Vector3D SHOOT_SIDE = new Vector3D(117, 60, 0);
    private static final double SHOOT_WALL_GAP = 1;
    private static final double SHOOT_HEADING = 90;

    private static final Vector3D OFF_WALL = new Vector3D(122, 50, 0);
    private static final Vector3D GARDEN_TURN = new Vector3D(120, 22, 0);
    private static final Vector3D GARDEN_LINE = new Vector3D(122, 8, 0);
    private static final Vector3D GARDEN_PUSH = new Vector3D(144, 8, 0);
    private static final Vector3D GARDEN_EXIT = new Vector3D(124, 17, 0);
    private static final double GARDEN_HEADING = 270;

    private static final Vector3D PARK_VIA = new Vector3D(110.5, 19, 0);
    private static final Vector3D PARK_POS = new Vector3D(45.5, 5.5, 0);
    private static final double PARK_HEADING = 90;

    private static final double FAST_SPEED = 1.0;
    private static final double SLOW_SPEED = 0.3;
    private static final double SLOW_DIST = 14;
    private static final long DRIVE_TIMEOUT_MS = 5000;
    private static final int BALLS_PER_SHOT = 4;
    private static final double LAST_BALL_SETTLE_MS = 400;
    private static final double INTAKE_SPEED = 0.2;
    private static final long INTAKE_PUSH_MS = 4000;

    private static final double HOOD = 0.55;
    private static final double FLYWHEEL_RPM = 2100;
    private static final int SHOOT_TIME_MS = 5000;
    private static final int SPIN_UP_TIMEOUT_MS = 3000;

    private static final double TURRET_HOLD = 0;

    @Override
    protected Vector3D getBlueStartPosition() { return BLUE_START; }
    @Override
    protected double getBlueStartHeading() { return START_HEADING; }
    @Override
    protected Vector3D getRedStartPosition() { return forAlliance(BLUE_START, true); }
    @Override
    protected double getRedStartHeading() { return forAlliance(START_HEADING, true); }

    @Override
    public void execute() throws RobotException, InterruptedException {
        Globals.DID_RUN_AUTO = true;
        boolean isRed = biobuzzBot.isRed;

        biobuzzBot.overrideHood = HOOD;
        biobuzzBot.overrideRPM = FLYWHEEL_RPM;

        Vector3D cell = biobuzzBot.goalFor(forAlliance(SHOOT_SIDE, isRed));
        double shootX = isRed ? HALF_LENGTH + SHOOT_WALL_GAP : 144 - HALF_LENGTH - SHOOT_WALL_GAP;
        Vector3D shootPos = new Vector3D(shootX, cell.y, 0);
        double shootHeading = forAlliance(SHOOT_HEADING, isRed);

        biobuzzBot.preloadTurretForPosition(shootPos, shootHeading);
        shootFrom(shootPos, shootHeading);

        biobuzzBot.overrideAngle = TURRET_HOLD;
        driveTo(forAlliance(OFF_WALL, isRed), shootHeading, 3);
        driveTo(forAlliance(GARDEN_TURN, isRed), forAlliance(GARDEN_HEADING, isRed), 3);
        driveTo(forAlliance(GARDEN_LINE, isRed), forAlliance(GARDEN_HEADING, isRed), 2);
        biobuzzBot.jamFix = true;
        new TimeoutWrapperAction<BiobuzzBot>(
                new DriveToAndRotateAction<BiobuzzBot>(forAlliance(GARDEN_PUSH, isRed), 2, (dist) -> INTAKE_SPEED, forAlliance(GARDEN_HEADING, isRed)),
                INTAKE_PUSH_MS).run(biobuzzBot);
        halt();
        biobuzzBot.jamFix = false;
        driveTo(forAlliance(GARDEN_EXIT, isRed), forAlliance(GARDEN_HEADING, isRed), 3);

        biobuzzBot.preloadTurretForPosition(shootPos, shootHeading);
        driveTo(forAlliance(OFF_WALL, isRed), shootHeading, 3);
        shootFrom(shootPos, shootHeading);

        biobuzzBot.overrideDistance = null;
        biobuzzBot.overrideAngle = TURRET_HOLD;
        driveTo(forAlliance(PARK_VIA, isRed), forAlliance(PARK_HEADING, isRed), 3);
        driveTo(forAlliance(PARK_POS, isRed), forAlliance(PARK_HEADING, isRed), 3);
        halt();
    }

    private void shootFrom(Vector3D shootPos, double shootHeading) throws RobotException {
        driveTo(shootPos, shootHeading, 2);
        halt();
        biobuzzBot.overrideDistance = biobuzzBot.getOdometry().get().position.distance(biobuzzBot.getTargetGoal());
        biobuzzBot.overrideAngle = null;
        if (biobuzzBot.getLauncher() != null) shoot();
    }

    private void shoot() {
        long start = System.currentTimeMillis();
        while (opModeIsActive() && !biobuzzBot.isReadyToShoot() && System.currentTimeMillis() - start < SPIN_UP_TIMEOUT_MS) {
            showStatus("spinning up / aiming");
            sleep(10);
        }

        long feedStart = System.currentTimeMillis();
        int startBalls = biobuzzBot.getLauncher().wheel.getBallCount();
        while (opModeIsActive() && System.currentTimeMillis() - feedStart < SHOOT_TIME_MS) {
            int shot = biobuzzBot.getLauncher().wheel.getBallCount() - startBalls;
            if (shot >= BALLS_PER_SHOT && biobuzzBot.getLauncher().wheel.msSinceLastBall() > LAST_BALL_SETTLE_MS) break;
            boolean ready = biobuzzBot.isReadyToShoot();
            biobuzzBot.block = !ready;
            biobuzzBot.jamFix = ready;
            showStatus("shooting, " + shot + " balls");
            sleep(5);
        }
        biobuzzBot.block = true;
        biobuzzBot.jamFix = false;
    }

    private void driveTo(Vector3D target, double heading, double accuracy) throws RobotException {
        boolean arrived = new TimeoutWrapperAction<BiobuzzBot>(
                new DriveToAndRotateAction<BiobuzzBot>(target, accuracy, (dist) -> dist > SLOW_DIST ? FAST_SPEED : SLOW_SPEED, heading),
                DRIVE_TIMEOUT_MS).run(biobuzzBot);
        if (!arrived) halt();
    }

    private void halt() {
        biobuzzBot.getDrive().drive(new HolonomicDriveInstruction(0, 0, 0));
    }

    private void showStatus(String state) {
        telemetry.addData("auto", state);
        for (String reason : biobuzzBot.notReadyReasons()) telemetry.addLine(">> NOT READY: " + reason);
        telemetry.update();
    }

    private static Vector3D forAlliance(Vector3D bluePos, boolean isRed) {
        return isRed ? new Vector3D(144 - bluePos.x, 144 - bluePos.y, 0) : bluePos;
    }

    private static double forAlliance(double blueHeading, boolean isRed) {
        return isRed ? Utils.normalizeAngle(blueHeading + 180) : blueHeading;
    }
}
