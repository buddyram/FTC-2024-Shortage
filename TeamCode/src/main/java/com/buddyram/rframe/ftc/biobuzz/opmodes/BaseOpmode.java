package com.buddyram.rframe.ftc.biobuzz.opmodes;

import com.acmerobotics.dashboard.FtcDashboard;
import com.acmerobotics.dashboard.telemetry.TelemetryPacket;
import com.buddyram.rframe.BaseLogger;
import com.buddyram.rframe.CachedOdometry;
import com.buddyram.rframe.Logger;
import com.buddyram.rframe.Pose3D;
import com.buddyram.rframe.RobotException;
import com.buddyram.rframe.SmartLogWrapper;
import com.buddyram.rframe.Utils;
import com.buddyram.rframe.Vector3D;
import com.buddyram.rframe.drive.HolonomicPositionDriveAdapter;
import com.buddyram.rframe.drive.MecanumDriveTrain;
import com.buddyram.rframe.ftc.GoBildaPinpointOdometry;
import com.buddyram.rframe.ftc.Motor;
import com.buddyram.rframe.ftc.RPMMotor;
import com.buddyram.rframe.ftc.biobuzz.Globals;
import com.buddyram.rframe.ftc.biobuzz.BiobuzzBot;
import com.buddyram.rframe.ftc.biobuzz.Robot.intake.Intake;
import com.buddyram.rframe.ftc.biobuzz.Robot.intake.Sweeper;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Blocker;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Flywheel;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Hood;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Launcher;
import com.buddyram.rframe.ftc.biobuzz.Robot.launcher.Turret;
import com.buddyram.rframe.ftc.biobuzz.Robot.vision.HiveVision;
import com.qualcomm.hardware.gobilda.GoBildaPinpointDriver;
import com.qualcomm.hardware.limelightvision.LLResult;
import com.qualcomm.hardware.limelightvision.LLResultTypes;
import com.qualcomm.hardware.limelightvision.Limelight3A;
import com.qualcomm.robotcore.eventloop.opmode.Autonomous;
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode;
import com.qualcomm.robotcore.hardware.DcMotor;
import com.qualcomm.robotcore.hardware.DcMotorEx;
import com.qualcomm.robotcore.hardware.DcMotorSimple;
import com.qualcomm.robotcore.hardware.Gamepad;
import com.qualcomm.robotcore.hardware.Servo;
import com.qualcomm.robotcore.hardware.ServoImplEx;

import org.firstinspires.ftc.robotcore.external.navigation.AngleUnit;
import org.firstinspires.ftc.robotcore.external.navigation.DistanceUnit;
import org.firstinspires.ftc.robotcore.external.navigation.Position;

import java.util.ArrayList;
import java.util.List;

public abstract class BaseOpmode extends LinearOpMode {
    BiobuzzBot biobuzzBot;
    CachedOdometry<Pose3D> cachedOdometry;
    // The bare drivetrain: drive instructions are relative to the robot. biobuzzBot.getDrive() goes through
    // HolonomicPositionDriveAdapter, which subtracts the heading and so drives relative to the field.
    MecanumDriveTrain robotCentricDrive;
    private boolean rumbling = true; // so the first call sets the LED red if not ready yet
    private Limelight3A limelight;
    private long lastVisionFrame = -1;
    private static final long VISION_STALE_MS = 200;

    public static final Pose3D DEFAULT_POSITION = new Pose3D(
            new Vector3D(0, 0, 0), // position
            new Vector3D(0, 0, 0), // rotation
            new Vector3D(0, 0, 0), // position velocity
            new Vector3D(0, 0, 0) // rotation velocity
    );

    public static Pose3D currentPosition = DEFAULT_POSITION;

    public static final double START_HOOD = 0.55; // starting hood position for the manual / test opmodes
    public static final Pose3D ZERO = new Pose3D(new Vector3D(), new Vector3D(), new Vector3D(), new Vector3D());
    // Blue start: bottom right corner, facing left (heading 90 = facing -x), START_FORWARD in out from the wall.
    // Wall offsets are the old Teleop corner reset (7.98, 8.94) swapped, since the robot is turned 90.
    private static final double START_FORWARD = 24;
    private static final Pose3D BLUE_START = new Pose3D(
            new Vector3D(144 - 8.94 - START_FORWARD, 7.98, 0), new Vector3D(0, 0, 90), new Vector3D(), new Vector3D());

    /**
     * Start pose for the alliance. The BIOBUZZ field is rotated, not mirrored, for red (loading zones,
     * gardens and HIVES all swap that way): the blue pose turned 180 degrees around the field center.
     */
    public static Pose3D startFor(boolean isRed) {
        if (!isRed) return BLUE_START;
        return new Pose3D(
                new Vector3D(144 - BLUE_START.position.x, 144 - BLUE_START.position.y, 0),
                new Vector3D(0, 0, Utils.normalizeAngle(BLUE_START.rotation.z + 180)),
                new Vector3D(), new Vector3D());
    }
    public void runOpMode() throws InterruptedException {
        this.initializeHardware();
        Thread rememberLastPosition = new Thread(() -> {
            while(!Thread.currentThread().isInterrupted()) {
                if (opModeIsActive()) {
                    this.cachedOdometry.refresh();
                    this.biobuzzBot.updateGlobals();
                    if (this.biobuzzBot.launcher != null) {
                        this.biobuzzBot.launcher.wheel.update();
                        this.biobuzzBot.controlIntake();
                        this.biobuzzBot.autoAim();
                        this.biobuzzBot.adjustFlywheelSpeed();
                    }
                    updateVision();
                    sendPoseToDashboard();
                    Thread.yield();
                }
            }
        });
        rememberLastPosition.setPriority(Thread.MIN_PRIORITY);
        rememberLastPosition.start();
        this.waitForStart();


        try {
            this.execute();
        } catch (RobotException e) {
            throw new RuntimeException(e);
        } finally {
            rememberLastPosition.interrupt();
            rememberLastPosition.join();
            if (this.biobuzzBot.launcher != null) this.biobuzzBot.launcher.turret.setAngle(0);
            this.cachedOdometry.cleanup();
            if (this.limelight != null) this.limelight.stop();
            Thread.sleep(100);

        }

    }


    private long lastPoseSentMs = 0;

    /** Pose (and the goal the turret aims at) for tools/robot-pose-viewer.html, through FTC Dashboard, ~20 Hz. */
    private void sendPoseToDashboard() {
        long now = System.currentTimeMillis();
        if (now - lastPoseSentMs < 50) return;
        lastPoseSentMs = now;
        Pose3D pose = this.cachedOdometry.get();
        if (pose == null) return;
        TelemetryPacket packet = new TelemetryPacket(false);
        packet.put("pose_x", pose.position.x);
        packet.put("pose_y", pose.position.y);
        packet.put("pose_heading", pose.rotation.z);
        Vector3D goal = this.biobuzzBot.getTargetGoal();
        packet.put("goal_x", goal.x);
        packet.put("goal_y", goal.y);
        FtcDashboard.getInstance().sendTelemetryPacket(packet);
    }

    private void updateVision() {
        if (this.limelight == null) return;
        LLResult result = this.limelight.getLatestResult();
        Pose3D pose = this.cachedOdometry.get();
        if (result == null || pose == null || result.getControlHubTimeStamp() == lastVisionFrame) return;
        lastVisionFrame = result.getControlHubTimeStamp();

        if (result.getPipelineIndex() != HiveVision.PIPELINE || result.getStaleness() >= VISION_STALE_MS) return;

        List<HiveVision.Tag> tags = new ArrayList<>();
        if (result.isValid()) {
            for (LLResultTypes.FiducialResult tag : result.getFiducialResults()) {
                org.firstinspires.ftc.robotcore.external.navigation.Pose3D seen = tag.getTargetPoseCameraSpace();
                Position at = seen.getPosition().toUnit(DistanceUnit.INCH);
                tags.add(new HiveVision.Tag(tag.getFiducialId(), at.x, at.y, at.z,
                        seen.getOrientation().getPitch(AngleUnit.DEGREES)));
            }
        }
        this.biobuzzBot.hiveVision.update(pose, tags, System.currentTimeMillis());
    }

    public abstract void execute() throws RobotException, InterruptedException;

    /**
     * Rumbles gamepad 1 the whole time the shot is ready (flywheel at speed, turret on a reachable aim, robot
     * still) and turns its LED green, red otherwise, with the reasons on telemetry. Only sends a command when
     * that changes, since a new rumble every loop floods the gamepad. Returns whether it's ready.
     */
    protected boolean rumbleWhenReadyToShoot() {
        List<String> reasons = this.biobuzzBot.notReadyReasons();
        boolean ready = reasons.isEmpty();
        if (ready) {
            telemetry.addLine(">> READY TO SHOOT");
        } else {
            for (String reason : reasons) {
                telemetry.addLine(">> NOT READY: " + reason);
            }
        }
        if (ready && !rumbling) {
            gamepad1.rumble(Gamepad.RUMBLE_DURATION_CONTINUOUS);
            gamepad1.setLedColor(0, 255, 0, Gamepad.LED_DURATION_CONTINUOUS);
        } else if (!ready && rumbling) {
            gamepad1.stopRumble();
            gamepad1.setLedColor(255, 0, 0, Gamepad.LED_DURATION_CONTINUOUS);
        }
        rumbling = ready;
        if (this.biobuzzBot.hiveVision != null) {
            for (String line : this.biobuzzBot.hiveVision.describe()) telemetry.addLine(line);
        }
        return ready;
    }

    protected Vector3D getBlueStartPosition() { return startFor(false).position; }
    protected double getBlueStartHeading() { return startFor(false).rotation.z; }
    protected Vector3D getRedStartPosition() { return startFor(true).position; }
    protected double getRedStartHeading() { return startFor(true).rotation.z; }
    public void initializeHardware() throws InterruptedException {
        Boolean reset = null;
        if (Globals.DID_RUN_AUTO == null) {
            telemetry.addData("DID RUN AUTO? YES: SQUARE , NO: TRIANGLE", "");
            telemetry.update();
            while (reset == null) {
                if (gamepad1.square) {
                    reset = false;
                } else if (gamepad1.triangle) {
                    reset = true;
                }
            }
        } else {
            telemetry.addData("USED CACHE", "");
            reset = !Globals.DID_RUN_AUTO;
        }



        DcMotor motorFR = hardwareMap.get(DcMotor.class, "dfr");
        DcMotor motorFL = hardwareMap.get(DcMotor.class, "dfl");
        DcMotor motorBR = hardwareMap.get(DcMotor.class, "dbr");
        DcMotor motorBL = hardwareMap.get(DcMotor.class, "dbl");
        motorFR.setZeroPowerBehavior(DcMotor.ZeroPowerBehavior.BRAKE);
        motorFL.setZeroPowerBehavior(DcMotor.ZeroPowerBehavior.BRAKE);
        motorBR.setZeroPowerBehavior(DcMotor.ZeroPowerBehavior.BRAKE);
        motorBL.setZeroPowerBehavior(DcMotor.ZeroPowerBehavior.BRAKE);
        int isRed = -1;
        if (Globals.IS_RED == null) {
            telemetry.addLine("O for red and X for blue.");
            telemetry.update();
            while (isRed == -1) {
                if (gamepad1.cross || gamepad2.cross) {
                    isRed = 0;
                }
                if (gamepad1.circle || gamepad2.circle) {
                    isRed = 1;
                }
            }
            Globals.IS_RED = isRed == 1;
        } else {
            isRed = Globals.IS_RED ? 1 : 0;
        }
        telemetry.addData("isRed", isRed);

        // Pinpoint odometry setup
        GoBildaPinpointDriver odo = hardwareMap.get(GoBildaPinpointDriver.class, "odo");
        // From the CAD: the forward pod sits 152 mm left of center (left = positive), the strafe pod ~3 mm behind
        odo.setOffsets(151.9422952843, -2.8999939136, DistanceUnit.MM);
        odo.setEncoderResolution(GoBildaPinpointDriver.GoBildaOdometryPods.goBILDA_4_BAR_POD);
        odo.setEncoderDirections(GoBildaPinpointDriver.EncoderDirection.FORWARD, GoBildaPinpointDriver.EncoderDirection.FORWARD);

        GoBildaPinpointOdometry pinpointOdometry = new GoBildaPinpointOdometry(odo);

        // Autos always start from the start corner. Anything else carries on from the last opmode: the Pinpoint
        // keeps tracking between opmodes, so don't reset it (that re-zeroes the IMU and loses any motion after
        // the last saved pose). Only if it doesn't match the saved pose (it rebooted) do we fall back to that.
        boolean carryOver = Globals.POSITION != null && !getClass().isAnnotationPresent(Autonomous.class);
        if (carryOver) {
            Pose3D pinpointPose = pinpointOdometry.get();
            double moved = pinpointPose.position.distance(Globals.POSITION.position);
            double turned = Math.abs(Utils.normalizeAngle(pinpointPose.rotation.z - Globals.POSITION.rotation.z));
            if (turned > 180) turned = 360 - turned;
            if (moved < 6 && turned < 10) {
                telemetry.addData("Odometry", "kept Pinpoint position from last opmode");
            } else {
                pinpointOdometry.setPosition(Globals.POSITION);
                telemetry.addData("Odometry", "Pinpoint was reset, used saved position");
            }
        } else {
            odo.resetPosAndIMU();
            Thread.sleep(500); // IMU calibration takes ~0.25 s, a position written during it can be lost
            if (isRed != 1) {
                pinpointOdometry.setPosition(new Pose3D(
                        getBlueStartPosition(),
                        new Vector3D(0, 0, getBlueStartHeading()),
                        new Vector3D(),
                        new Vector3D()
                ));
            } else {
                pinpointOdometry.setPosition(new Pose3D(
                        getRedStartPosition(),
                        new Vector3D(0, 0, getRedStartHeading()),
                        new Vector3D(),
                        new Vector3D()
                ));
            }
            telemetry.addData("Odometry", "used starting position");
        }

        telemetry.update();
        Thread.sleep(1000);

        this.biobuzzBot = new BiobuzzBot() {
            @Override
            public boolean isActive() {
                return opModeIsActive();
            }
        };
        MecanumDriveTrain drive = new MecanumDriveTrain(
                new Motor(motorFL, -1),
                new Motor(motorFR, 1),
                new Motor(motorBL, -1),
                new Motor(motorBR, 1),
                1
        );

        this.cachedOdometry = new CachedOdometry<>(pinpointOdometry);
        this.robotCentricDrive = drive;
        HolonomicPositionDriveAdapter adapter = new HolonomicPositionDriveAdapter(drive, this.cachedOdometry);
        adapter.init();



        Launcher launcher = new Launcher(biobuzzBot, null, null, null, null);
        Intake intake = null;
        try {
            DcMotorEx motorFly = hardwareMap.get(DcMotorEx.class, "LFly");
            // Reversed so positive RPM spins the right way and reads back positive
            motorFly.setMode(DcMotor.RunMode.RUN_USING_ENCODER);
            motorFly.setVelocity(0);
            motorFly.setPIDFCoefficients(DcMotor.RunMode.RUN_USING_ENCODER, Flywheel.PIDF);

            DcMotor motorInt = hardwareMap.get(DcMotor.class, "intake");
            motorInt.setPower(0);
            ServoImplEx turret = hardwareMap.get(ServoImplEx.class, "turret");

            Servo blockerServo = hardwareMap.get(Servo.class, "blocker");
            Servo hood = hardwareMap.get(Servo.class, "hood");
            launcher = new Launcher(
                    this.biobuzzBot,
                    new Flywheel(this.biobuzzBot, new RPMMotor(motorFly, 28)),
                    new Turret(this.biobuzzBot, turret),
                    new Hood(this.biobuzzBot, hood),
                    new Blocker(this.biobuzzBot, blockerServo)
            );
            intake = new Intake(
                    this.biobuzzBot,
                    new Sweeper(this.biobuzzBot, motorInt));
            telemetry.addData("Subsystems", "Initialized");
        } catch (Exception e) {
            telemetry.addData("Subsystems", "Not found - drivetrain only");
        }

        Logger logger = new SmartLogWrapper(
                new BaseLogger() {
                    public void log(String caption, Object value) {
                        telemetry.addData(caption, value);
                    }

                    public void flush() {
                        telemetry.update();
                    }
                }
        );
        this.biobuzzBot.init(logger, this.cachedOdometry, adapter, launcher, intake, pinpointOdometry, isRed == 1);
        try {
            this.limelight = hardwareMap.get(Limelight3A.class, "limelight");
            this.limelight.pipelineSwitch(HiveVision.PIPELINE);
            this.limelight.start();
            this.biobuzzBot.hiveVision = new HiveVision();
            telemetry.addData("Limelight", "started, HIVE vision on");
        } catch (Exception e) {
            this.limelight = null;
            telemetry.addData("Limelight", "not found - no HIVE vision");
        }
        while (! this.isStarted()) {
            this.cachedOdometry.refresh();
            telemetry.addData("POS", this.cachedOdometry.get());
            telemetry.addData("Pinpoint Status", odo.getDeviceStatus());
            telemetry.update();
        }
    }
}
