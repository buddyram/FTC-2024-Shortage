package com.buddyram.rframe.ftc.biobuzz;

import com.buddyram.rframe.Logger;
import com.buddyram.rframe.Odometry;
import com.buddyram.rframe.Pose3D;
import com.buddyram.rframe.RobotException;
import com.buddyram.rframe.Vector3D;
import com.buddyram.rframe.actions.RobotAction;
import com.buddyram.rframe.actions.TimeoutWrapperAction;
import com.buddyram.rframe.drive.HolonomicDriveInstruction;
import com.buddyram.rframe.drive.HolonomicDriveTrain;
import com.buddyram.rframe.drive.Navigatable;
import com.buddyram.rframe.ftc.DriveToAction;
import com.buddyram.rframe.ftc.biobuzz.Robot.intake.Intake;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Launcher;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Flywheel;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Turret;
import com.buddyram.rframe.ftc.biobuzz.Robot.vision.HiveVision;

import java.util.ArrayList;

import java.util.List;

import java.util.Locale;

public class BiobuzzBot implements Navigatable<HolonomicDriveTrain> {
    public enum AutoStep { NEAR, MIDDLE, FAR, OPEN_GATE_LEFT, /* OPEN_GATE_RIGHT , */ OPEN_GATE_BLOCK_AFTER_NEAR, SHOOT, INTAKE_GATE }

    public static class AutoSequenceConfig {
        public final Vector3D shootPos;
        public final Vector3D firstShotPos;
        public final double shootHeading;
        public final AutoStep[] steps;
        public final Vector3D parkPos;
        public final int firstTurretWaitMs;
        public final int turretWaitMs;

        public AutoSequenceConfig(Vector3D firstShotPos, Vector3D shootPos, double shootHeading,
                                  AutoStep[] steps, Vector3D parkPos,
                                  int firstTurretWaitMs, int turretWaitMs) {
            this.firstShotPos = firstShotPos;
            this.shootPos = shootPos;
            this.shootHeading = shootHeading;
            this.steps = steps;
            this.parkPos = parkPos;
            this.firstTurretWaitMs = firstTurretWaitMs;
            this.turretWaitMs = turretWaitMs;
        }

        public AutoSequenceConfig(Vector3D firstShotPos, Vector3D shootPos, double shootHeading,
                                  AutoStep[] steps, Vector3D parkPos) {
            this(firstShotPos, shootPos, shootHeading, steps, parkPos, 1000, 1000);
        }
    }
    public boolean block = true;
    public Logger logger;
    public Odometry<Pose3D> odometry;
    // BIOBUZZ HIVES (Competition Manual 9.6, Event Field Setup Guide 11.1). The manual draws the field from the
    // audience: red wall on the left, blue wall on the right, audience at the bottom, scoring side at the top.
    // Our field frame is the field seen from the blue alliance station instead (see manualToField): blue wall
    // at y = 0, red wall at y = 144, audience side at x = 0, scoring side at x = 144.
    // The HIVE frame sits in the field center with the red HIVE on the red half and the blue HIVE on the blue
    // half. Each HIVE has 2 CELLS 18.8 in apart, one toward the audience and one toward the scoring side,
    // and only the CELL tipped up can be scored. It tips to the other CELL once enough is launched into it.
    // We always aim at our own alliance's HIVE, at the CELL on the side of the field the robot is on.
    private static final double HIVE_OFFSET = 12; // HIVE center from the field center, estimated from the manual's drawings
    private static final double CELL_OFFSET = 18.8 / 2;
    private static final double SIDE_HYSTERESIS = 3; // in past the center line before switching CELLS, so the aim doesn't flicker
    public boolean isRed;
    private boolean aimScoringCell;
    private static final double TURRET_READY_DEG = 2;
    private static final double HIVE_FRAME_X = 49.46;
    private static final double HIVE_FRAME_Y = 38.95;
    private static final double UNDER_HIVE_MARGIN = 6;
    private static final double STILL_SPEED_IN_PER_S = 2;   // "not moving" for the shot-ready check
    private static final double STILL_TURN_DEG_PER_S = 5;
    public double turretOffset = 0;
    public boolean jamFix = false;
    public boolean fastFeed = false; // feed at INTAKING_FAST instead of INTAKING while jamFix is on
    public volatile boolean outtakeOn = false;

    public Odometry<Pose3D> getApriltagOdometry() {
        return apriltagOdometry;
    }

    public Odometry<Pose3D> apriltagOdometry;
    public volatile HiveVision hiveVision;
    public HolonomicDriveTrain drive;


    public Intake getIntake() {
        return intake;
    }

    public Intake intake;

    public boolean aimOn = false;

    public Launcher getLauncher() {
        return launcher;
    }

    public Launcher launcher;


    public BiobuzzBot() {
        this(null, null, null, null, null, null, false);
    }
    public BiobuzzBot(Logger logger, Odometry<Pose3D> odometry, HolonomicDriveTrain drive, Launcher launcher, Intake intake, Odometry<Pose3D> apriltagOdometry, boolean isRed) {
        this.init(logger, odometry, drive, launcher, intake, apriltagOdometry, isRed);
    }

    public void init(Logger logger, Odometry<Pose3D> odometry, HolonomicDriveTrain drive, Launcher launcher, Intake intake, Odometry<Pose3D> apriltagOdometry, boolean isRed) {
        this.logger = logger;
        this.odometry = odometry;
        this.drive = drive;
        this.launcher = launcher;
        this.intake = intake;
        this.apriltagOdometry = apriltagOdometry;
        this.isRed = isRed;
    }

    /**
     * Converts a point in the manual's audience-view drawings (x right toward the blue wall, y up toward the
     * scoring side, inches from the audience-red corner) to our field frame. If the aim ever ends up on the
     * wrong HIVE or CELL, this is the one place that sets how the field is turned.
     */
    public static Vector3D manualToField(double manualX, double manualY) {
        return new Vector3D(manualY, 144 - manualX, 0);
    }

    /** How far toward the scoring side a field point is, in the manual's y (0 audience, 144 scoring). */
    private static double scoringDepth(Vector3D fieldPosition) {
        return fieldPosition.x;
    }

    /** The scoring-side or audience-side CELL of our alliance's HIVE. */
    public Vector3D cellGoal(boolean scoringCell) {
        return cellPosition(isRed, scoringCell);
    }

    public static Vector3D cellPosition(boolean red, boolean scoringCell) {
        return manualToField(
                72 + (red ? -HIVE_OFFSET : HIVE_OFFSET),
                72 + (scoringCell ? CELL_OFFSET : -CELL_OFFSET));
    }

    public static boolean isUnderHive(Vector3D position) {
        return Math.abs(position.x - 72) < HIVE_FRAME_X / 2 + UNDER_HIVE_MARGIN
                && Math.abs(position.y - 72) < HIVE_FRAME_Y / 2 + UNDER_HIVE_MARGIN;
    }

    /** Goal for a shot from position: our HIVE's CELL on that side of the field. */
    public Vector3D goalFor(Vector3D position) {
        return cellGoal(scoringDepth(position) > 72);
    }

    /** Goal for where the robot is now. Keeps the current CELL until the robot is clearly over the center line. */
    public Vector3D getTargetGoal() {
        double depth = scoringDepth(this.odometry.get().position);
        if (depth > 72 + SIDE_HYSTERESIS) aimScoringCell = true;
        else if (depth < 72 - SIDE_HYSTERESIS) aimScoringCell = false;
        return cellGoal(aimScoringCell);
    }

    /**
     * Turret angle wanted right now: the auto-aim angle, the override, or straight ahead when aiming is off.
     * Same choice autoAim() makes.
     */
    public double wantedTurretAngle() {
        if (!aimOn) return 0;
        return overrideAngle != null ? overrideAngle : currentTurretAngle();
    }

    /** Flywheel is up to speed, the turret can reach the aim angle and is on it, and the robot is holding still. */
    public boolean isReadyToShoot() {
        return notReadyReasons().isEmpty();
    }

    /** Why the shot isn't ready yet, for telemetry. Empty when ready to shoot. */
    public List<String> notReadyReasons() {
        List<String> reasons = new ArrayList<>();
        if (launcher == null || launcher.wheel == null || launcher.turret == null) {
            reasons.add("Launcher not found");
            return reasons;
        }
        double target = launcher.wheel.getTarget();
        double rpm = launcher.wheel.getRPM();
        if (target <= 0) {
            reasons.add("Flywheel is off");
        } else if (rpm < target - Flywheel.THRESHOLD) {
            reasons.add(String.format(Locale.US, "Flywheel speed too low (%.0f / %.0f rpm)", rpm, target));
        } else if (rpm > target + Flywheel.THRESHOLD) {
            reasons.add(String.format(Locale.US, "Flywheel speed too high (%.0f / %.0f rpm)", rpm, target));
        }
        double sinceBall = launcher.wheel.msSinceLastBall();
        if (sinceBall < Flywheel.BALL_PAUSE_MS) {
            reasons.add(String.format(Locale.US, "Pause after last ball (%.0f / %.0f ms)", sinceBall, Flywheel.BALL_PAUSE_MS));
        }
        Pose3D pose = this.odometry.get();
        if (isUnderHive(pose.position)) reasons.add("Under the HIVE, drive out to shoot");
        double speed = Math.hypot(pose.positionVelocity.x, pose.positionVelocity.y);
        double turn = Math.abs(pose.rotationVelocity.z);
        if (speed > STILL_SPEED_IN_PER_S || turn > STILL_TURN_DEG_PER_S) {
            reasons.add(String.format(Locale.US, "Robot is moving (%.1f in/s, turning %.0f deg/s)", speed, turn));
        }
        double wanted = wantedTurretAngle();
        double current = launcher.turret.getCurrentAngle();
        if (wanted < Turret.MIN_ANGLE || wanted > Turret.MAX_ANGLE) {
            reasons.add(String.format(Locale.US, "Turret cannot get to position (needs %.0f deg, limit %.0f to %.0f), turn the robot",
                    wanted, Turret.MIN_ANGLE, Turret.MAX_ANGLE));
        } else if (Math.abs(current - wanted) > TURRET_READY_DEG) {
            reasons.add(String.format(Locale.US, "Turret still moving (%.0f / %.0f deg)", current, wanted));
        }
        return reasons;
    }

    public boolean isAimingAtScoringCell() {
        return aimScoringCell;
    }

    @Override
    public Odometry<Pose3D> getOdometry() {
        return this.odometry;
    }

    @Override
    public HolonomicDriveTrain getDrive() {
        return this.drive;
    }

    @Override
    public Logger getLogger() {
        return this.logger;
    }

    @Override
    public boolean isActive() {
        return true;
    }

    public HolonomicDriveInstruction calculateRelativeDriveInstruction(Vector3D relativeTarget, double speed) {
        return this.calculateDriveInstruction(relativeTarget.add(this.odometry.get().position), speed);
    }
    public class AdjustFlywheelSpeedAction implements RobotAction<BiobuzzBot>  {
        @Override
        public boolean run(BiobuzzBot drive) throws RobotException {
            drive.adjustFlywheelSpeed();
            return true;
        }
    }
    public int speed = 0;
    public Double overrideHood = null;
    public Double overrideRPM = null;
    public Double overrideDistance = null;
    public double hoodOffset = 0;
    public void adjustFlywheelSpeed() {
        if (this.launcher == null) return;
        double dist = overrideDistance == null ? this.odometry.get().position.distance(getTargetGoal()) : overrideDistance;
        double rpm = overrideRPM != null ? overrideRPM : Math.max(2350.50621 * Math.pow(1.00529, dist) + speed, 0);
        this.getLauncher().wheel.setRPM(rpm);
        this.launcher.hood.setAngle(calculateHoodAngle(dist) + hoodOffset);
        if (overrideHood != null) {
            this.launcher.hood.setAngle(overrideHood);
        }
    }

    public double calculateHoodAngle(double dist) {
        return -0.000000109377 * Math.pow(dist, 3) + 0.0000691154 * Math.pow(dist, 2) - 0.0111601 * dist + 1.02966;
    }
    public Double overrideAngle = null;

    /**
     * Calculates the turret angle needed to hit the goal from a given position and heading.
     * Use this to preload the turret during a drive so it's ready to shoot on arrival.
     */
    public double calculateTurretAngle(Vector3D fromPosition, double heading) {
        return turretAngleTo(goalFor(fromPosition), fromPosition, heading);
    }

    /** Turret angle to hit the goal from where the robot is now (same HIVE as getTargetGoal). */
    public double currentTurretAngle() {
        Pose3D pos = this.odometry.get();
        return turretAngleTo(getTargetGoal(), pos.position, pos.rotation.z);
    }

    private double turretAngleTo(Vector3D goal, Vector3D fromPosition, double heading) {
        Vector3D posToGoal = goal.sub(fromPosition);
        double angle = (Math.toDegrees(Math.atan2(posToGoal.y, posToGoal.x)) - 90 - heading + turretOffset) % 360;
        if (angle < 0) angle += 360;
        angle = angle > 180 ? angle - 360 : angle;
        return angle;
    }

    /**
     * Preloads the turret angle for a future shooting position/heading.
     * Sets overrideAngle so the turret starts moving immediately, even while driving.
     */
    public void preloadTurretForPosition(Vector3D shootPosition, double shootHeading) {
        this.aimOn = true;
        this.overrideAngle = calculateTurretAngle(shootPosition, shootHeading);
    }

    /**
     * Waits until the turret motor reaches its target position, with a timeout.
     */
    public void
    waitForTurret(int timeoutMs) throws RobotException {
        long start = System.currentTimeMillis();
        while (!this.launcher.turret.isReady()) {
            if (System.currentTimeMillis() - start > timeoutMs) {
                System.out.println("[AUTO] waitForTurret timed out after " + timeoutMs + "ms");
                break;
            }
            try { Thread.sleep(10); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
    }

    /**
     * Waits until the turret's actual angle is within the threshold of the
     * live-calculated target angle (based on current robot position).
     */
    public void waitUntilAimed(double thresholdDegrees, int timeoutMs) {
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < timeoutMs) {
            double targetAngle = currentTurretAngle();
            double currentAngle = this.launcher.turret.getCurrentAngle();
            double diff = targetAngle - currentAngle;
            if (diff > 180) diff -= 360;
            if (diff < -180) diff += 360;
            if (Math.abs(diff) <= thresholdDegrees) {
                return;
            }
            try { Thread.sleep(10); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
        System.out.println("[AUTO] waitUntilAimed timed out after " + timeoutMs + "ms");
    }

    public double autoAim() {
        if (this.launcher == null) return 0;
        double angle = currentTurretAngle();
        if (overrideAngle != null) {
            angle = overrideAngle;
        }
        if (!aimOn) {
            angle = 0;
        }

        this.launcher.turret.setAngle(angle);
        return angle;
    }

    public HolonomicDriveInstruction calculateDriveInstruction(Vector3D target, double speed) {
        double rotationInstruction = 0, driveSpeedInstruction = 0, driveAngleInstruction = 0;
        Pose3D pos = this.odometry.get();
        driveSpeedInstruction = speed;
        driveAngleInstruction = pos.position.calculateRotation(target).z;

        return new HolonomicDriveInstruction(rotationInstruction, driveSpeedInstruction, driveAngleInstruction);
    }

    public void controlIntake() {
    if (this.launcher == null || this.intake == null) return;
    this.launcher.blocker.setAngle(this.block || outtakeOn ? this.launcher.blocker.OPEN : this.launcher.blocker.CLOSED);
    if (outtakeOn) {
        this.intake.enableMode(Intake.Modes.OUTTAKING);
        return;
    }
   if (jamFix) {
            this.intake.enableMode(fastFeed ? Intake.Modes.INTAKING_FAST : Intake.Modes.INTAKING);
            return;
        }
        else {
            this.intake.enableMode(Intake.Modes.IDLE);
        }
    }
    private void logPos(String label) {
        Pose3D pos = this.odometry.get();
        System.out.println("[AUTO] " + label + " pos=(" +
            String.format("%.2f", pos.position.x) + ", " +
            String.format("%.2f", pos.position.y) + ") heading=" +
            String.format("%.2f", pos.rotation.z));
    }

    public void intakeFromGate() throws RobotException {
        BotUtilsNew.driveAndRotateTo(new Vector3D(114, 60, 0), -90).run(this);
        BotUtilsNew.driveAndRotateTo(new Vector3D(128, 57.92, 0), -60.49).run(this); // 127.22, 56.94, -62.39
        double time = System.currentTimeMillis();
        jamFix = true;
        BotUtilsNew.driveTowardsUntil(131, 58.56, (pos) -> System.currentTimeMillis() - time > 1100 , 0.3).run(this);
        jamFix = false;
    }
    public void intakeWhileBlocking() throws RobotException {
        BotUtilsNew.driveAndRotateTo(new Vector3D(126.7, 64.54, 0), 14.35).run(this);
        double time = System.currentTimeMillis();
        BotUtilsNew.driveTowardsUntil(128.68, 64.5, (pos) -> System.currentTimeMillis() - time > 300, 0.8).run(this);
        BotUtilsNew.driveAndRotateTo(new Vector3D(130, 58, 0), 15.92).run(this);
    }

    public void intakeTick(double x, double y) throws RobotException {
        jamFix = true;
        BotUtilsNew.driveAndRotateTo(BotUtilsNew.mirrorIfRed(new Vector3D(45, y, 0), isRed), BotUtilsNew.mirrorIfRed(90 /*+ 20*/, isRed)).run(this);
        logPos("intakeTick approach (45," + y + ")@110");
        new TimeoutWrapperAction<>(BotUtilsNew.driveTo(BotUtilsNew.mirrorIfRed(new Vector3D(x, y, 0), isRed), false), 1600).run(this);
        logPos("intakeTick pickup (" + x + "," + y + ")@90");
    }

    public void intakeTickFar() throws RobotException {
        intakeTick(18, 36);
    }
    public void intakeTickMiddle() throws RobotException {
        intakeTick(15, 56);
    }

    public void intakeTickClose() throws RobotException {
        new TimeoutWrapperAction<>(BotUtilsNew.driveAndRotateTo(BotUtilsNew.mirrorIfRed(new Vector3D(19, 84, 0), isRed), BotUtilsNew.mirrorIfRed(90, isRed)), 1600).run(this);
        logPos("intakeTickClose (12,84)@90");
    }

    public void runStep(AutoStep step) throws RobotException {
        switch (step) {
            case NEAR: intakeTickClose(); break;
            case MIDDLE: intakeTickMiddle(); break;
            case FAR: intakeTickFar(); break;
            case OPEN_GATE_LEFT: openGateLeft(); break;
//            case OPEN_GATE_RIGHT: openGateRight(); break;
            case OPEN_GATE_BLOCK_AFTER_NEAR: intakeWhileBlocking();
            case INTAKE_GATE: intakeFromGate();
        }
    }

    private static final Vector3D SHOOT_POSITION = new Vector3D(50, 84, 0);
    private static final int SHOOT_HEADING = 90;
    public void shootImmediate(Vector3D shootPos, double shootHeading, int turretWaitMs) throws RobotException {
        // Preload turret toward estimated shoot position so it's moving while we drive
        preloadTurretForPosition(BotUtilsNew.mirrorIfRed(shootPos, isRed), BotUtilsNew.mirrorIfRed(shootHeading, isRed));

        // Drive toward shoot position. Stops as soon as it enters a shooting zone.
        Vector3D driveTarget = BotUtilsNew.mirrorIfRed(shootPos, isRed);
        BotUtilsNew.driveTowardsUntil(driveTarget.x, driveTarget.y, (pos) -> UNUSEDGameMap.isInShootingZone(pos.position.x, pos.position.y, pos.rotation.z), 0.9).run(this);
        this.getDrive().drive(new HolonomicDriveInstruction(0, 0, 0));
        logPos("shootImmediate entered shooting zone");

        // Use actual distance for hood/RPM so we don't overshoot at close range
        this.overrideDistance = this.odometry.get().position.distance(getTargetGoal());

        // Switch to live auto-aim and wait until turret is within 3 degrees of real target
        overrideAngle = null;
        waitUntilAimed(3, turretWaitMs);

        // Shoot
        this.jamFix = true;
        this.block = false;
        BotUtilsNew.wait(1300).run(this);
        this.block = true;
    }

    public void shootFrom(Vector3D shootPos, double shootHeading, int turretWaitMs) throws RobotException {
        // Turret should already be preloaded from prior step; drive to shooting position
        this.aimOn = true;
        BotUtilsNew.driveAndRotateTo(BotUtilsNew.mirrorIfRed(shootPos, isRed), BotUtilsNew.mirrorIfRed(shootHeading, isRed), 8).run(this);
        logPos("shootFrom arrived (" + shootPos.x + "," + shootPos.y + ")@" + shootHeading);

        // Switch to live auto-aim and wait for turret/flywheel to settle
        overrideAngle = null;
        waitForTurret(turretWaitMs);

        // Shoot
        this.jamFix = true;
        this.block = false;
        BotUtilsNew.wait(1300).run(this);
        this.block = true;
    }

    public void shootClose() throws RobotException {
        shootFrom(SHOOT_POSITION, SHOOT_HEADING, 1000);
    }

    public void openGateLeft() throws RobotException {
        // Fast approach - just get close to alignment position
        new DriveToAction<BiobuzzBot>(BotUtilsNew.mirrorIfRed(new Vector3D(30, 72, 0), isRed), 8, (dist) -> 0.8, false).run(this);
        logPos("openGateLeft approach");
        // Push with heading alignment, timeout prevents stalling
        jamFix = false;
        new TimeoutWrapperAction<>(BotUtilsNew.driveAndRotateTo(BotUtilsNew.mirrorIfRed(new Vector3D(9, 72, 0), isRed), BotUtilsNew.mirrorIfRed(90, isRed)), 500).run(this);
        logPos("openGateLeft push");
        BotUtilsNew.wait(800).run(this);
        jamFix = true;
        // Fast back away
        new DriveToAction<BiobuzzBot>(BotUtilsNew.mirrorIfRed(new Vector3D(40, 60, 0), isRed), 8, (dist) -> 0.8, false).run(this);
    }

//    public void openGateRight() throws RobotException {
//        // Fast approach - just get close to alignment position
//        new DriveToAction<NewDecodeBot>(BotUtilsNew.mirrorIfRed(new Vector3D(30, 72, 0), isRed), 8, (dist) -> 0.8, false).run(this);
//        logPos("openGateRight approach");
//        // Push with heading alignment, timeout prevents stalling
//        jamFix = false;
//        new TimeoutWrapperAction<>(BotUtilsNew.driveAndRotateTo(BotUtilsNew.mirrorIfRed(new Vector3D(9, 72, 0), isRed), BotUtilsNew.mirrorIfRed(90, isRed)), 500).run(this);
//        logPos("openGateRight push");
//        BotUtilsNew.wait(300).run(this);
//        jamFix = true;
//        // Fast back away
//        new DriveToAction<NewDecodeBot>(BotUtilsNew.mirrorIfRed(new Vector3D(40, 72, 0), isRed), 8, (dist) -> 0.8, false).run(this);
//    }

    public void updateGlobals() {
        Globals.POSITION = this.odometry.get();
    }

    public void runAutoSequence(AutoSequenceConfig config) throws RobotException {
        logPos("AUTO START");

        if (this.launcher != null) {
            Vector3D shootPos = BotUtilsNew.mirrorIfRed(config.shootPos, isRed);
            this.overrideDistance = shootPos.distance(goalFor(shootPos));
            // Preload turret toward first shot position so it's already aimed when we arrive
            preloadTurretForPosition(BotUtilsNew.mirrorIfRed(config.firstShotPos, isRed), BotUtilsNew.mirrorIfRed(config.shootHeading, isRed));
        }

        boolean firstShot = true;
        for (AutoStep step : config.steps) {
            logPos("before " + step);
            if (step == AutoStep.SHOOT) {
                if (this.launcher == null) {
                    logPos("skipping SHOOT (no launcher)");
                    continue;
                }
                if (firstShot) {
                    shootFrom(config.firstShotPos, config.shootHeading,
                            config.firstTurretWaitMs);
                } else {
                    shootImmediate(config.shootPos, config.shootHeading, config.turretWaitMs);
                }
                firstShot = false;
            } else if (step == AutoStep.INTAKE_GATE || step == AutoStep.OPEN_GATE_BLOCK_AFTER_NEAR) {
                if (this.intake == null) {
                    logPos("skipping " + step + " (no intake)");
                    continue;
                }
                runStep(step);
            } else {
                runStep(step);
            }
            logPos("after " + step);
        }

        // Park
        BotUtilsNew.driveAndRotateTo(BotUtilsNew.mirrorIfRed(config.parkPos, isRed), 0).run(this);
        logPos("after final park");
        this.jamFix = false;
        this.aimOn = false;
    }

//    public void runAuto() throws RobotException {
//        runAutoSequence(new AutoSequenceConfig(
//            SHOOT_POSITION, SHOOT_HEADING,
//            new AutoStep[]{AutoStep.SHOOT, AutoStep.MIDDLE, AutoStep.SHOOT, AutoStep.NEAR, AutoStep.SHOOT, AutoStep.FAR, AutoStep.SHOOT},
//            new Vector3D(24, 72, 0)
//        ));
//    }
}
