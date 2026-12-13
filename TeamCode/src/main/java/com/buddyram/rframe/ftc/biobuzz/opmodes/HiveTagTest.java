package com.buddyram.rframe.ftc.biobuzz.opmodes;

import com.buddyram.rframe.ftc.biobuzz.Robot.vision.HiveVision;
import com.qualcomm.hardware.limelightvision.LLResult;
import com.qualcomm.hardware.limelightvision.LLResultTypes;
import com.qualcomm.hardware.limelightvision.Limelight3A;
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode;
import com.qualcomm.robotcore.eventloop.opmode.TeleOp;

import org.firstinspires.ftc.robotcore.external.navigation.AngleUnit;
import org.firstinspires.ftc.robotcore.external.navigation.DistanceUnit;
import org.firstinspires.ftc.robotcore.external.navigation.Pose3D;
import org.firstinspires.ftc.robotcore.external.navigation.Position;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

@TeleOp(name = "BIOBUZZ Hive Tag Test", group = "Biobuzz")
public class HiveTagTest extends LinearOpMode {
    private static final String LIMELIGHT_NAME = "limelight";
    private static final int FIRST_HIVE_TAG = 30;
    private static final int LAST_HIVE_TAG = 45;
    private static final int FRAMES = 60;
    private static final long NO_FRAMES_MS = 1000;
    private static final double PARKED_LENS_DISTANCE = 45;
    private static final String[] CELLS = {"RED far", "RED audience", "BLUE audience", "BLUE far"};

    private final Deque<List<HiveVision.Tag>> frames = new ArrayDeque<>();
    private final List<String> saved = new ArrayList<>();
    private long lastFrame = -1;
    private long lastFrameMs;
    private HiveVision vision;
    private com.buddyram.rframe.Pose3D parked;
    private int parkedCell;

    @Override
    public void runOpMode() {
        Limelight3A limelight = hardwareMap.get(Limelight3A.class, LIMELIGHT_NAME);
        limelight.pipelineSwitch(HiveVision.PIPELINE);
        limelight.start();

        boolean crossBefore = false, circleBefore = false, triangleBefore = false;
        while (!isStopRequested()) {
            addFrame(limelight.getLatestResult());
            boolean cross = gamepad1.cross, circle = gamepad1.circle, triangle = gamepad1.triangle;
            boolean live = System.currentTimeMillis() - lastFrameMs < NO_FRAMES_MS;
            if (live && frames.size() == FRAMES) {
                if (cross && !crossBefore) save("UP");
                if (circle && !circleBefore) save("DOWN");
                if (triangle && !triangleBefore) startTipTest();
            }
            crossBefore = cross;
            circleBefore = circle;
            triangleBefore = triangle;

            telemetry.addLine("CROSS = save, CELL is up    CIRCLE = save, CELL is down");
            telemetry.addLine("TRIANGLE = start tip test, robot parked facing a CELL that is up");
            if (vision != null) {
                telemetry.addLine("TIP TEST on " + CELLS[parkedCell] + ", do not move the robot:");
                for (String line : vision.describe()) if (line.startsWith("HIVE")) telemetry.addLine("  " + line);
            }
            if (!live) {
                telemetry.addLine("NO CAMERA FRAMES on pipeline " + HiveVision.PIPELINE);
            } else {
                telemetry.addLine("last " + frames.size() + " of " + FRAMES + " frames:");
                for (String line : summary()) telemetry.addLine("  " + line);
            }
            for (String line : saved) telemetry.addLine(line);
            telemetry.update();
            sleep(10);
        }
        limelight.stop();
    }

    private void addFrame(LLResult result) {
        if (result == null || result.getPipelineIndex() != HiveVision.PIPELINE) return;
        if (result.getControlHubTimeStamp() == lastFrame) return;
        lastFrame = result.getControlHubTimeStamp();
        lastFrameMs = System.currentTimeMillis();

        List<HiveVision.Tag> tags = new ArrayList<>();
        if (result.isValid()) {
            for (LLResultTypes.FiducialResult tag : result.getFiducialResults()) {
                int id = tag.getFiducialId();
                if (id < FIRST_HIVE_TAG || id > LAST_HIVE_TAG) continue;
                Pose3D seen = tag.getTargetPoseCameraSpace();
                Position at = seen.getPosition().toUnit(DistanceUnit.INCH);
                tags.add(new HiveVision.Tag(id, at.x, at.y, at.z, seen.getOrientation().getPitch(AngleUnit.DEGREES)));
            }
        }
        frames.addLast(tags);
        if (frames.size() > FRAMES) frames.removeFirst();
        if (vision != null) vision.update(parked, tags, lastFrameMs);
    }

    private void startTipTest() {
        int[] upTags = new int[CELLS.length];
        for (List<HiveVision.Tag> frame : frames) {
            for (HiveVision.Tag tag : frame) {
                if (tag.heightOffFloor() > HiveVision.UP_MIN_HEIGHT) upTags[(tag.id - FIRST_HIVE_TAG) / 4]++;
            }
        }
        int best = 0;
        for (int cell = 1; cell < CELLS.length; cell++) if (upTags[cell] > upTags[best]) best = cell;
        if (upTags[best] == 0) {
            vision = null;
            return;
        }
        parkedCell = best;
        parked = HiveVision.parkedFacing(best, PARKED_LENS_DISTANCE);
        vision = new HiveVision();
    }

    private void save(String label) {
        for (String line : summary()) saved.add(label + ": " + line);
        while (saved.size() > 8) saved.remove(0);
    }

    private List<String> summary() {
        int[] seenFrames = new int[CELLS.length], count = new int[CELLS.length];
        double[] height = new double[CELLS.length], ahead = new double[CELLS.length];
        for (List<HiveVision.Tag> frame : frames) {
            boolean[] seen = new boolean[CELLS.length];
            for (HiveVision.Tag tag : frame) {
                int cell = (tag.id - FIRST_HIVE_TAG) / 4;
                seen[cell] = true;
                count[cell]++;
                height[cell] += tag.heightOffFloor();
                ahead[cell] += tag.aheadOfCamera();
            }
            for (int cell = 0; cell < CELLS.length; cell++) if (seen[cell]) seenFrames[cell]++;
        }
        List<String> lines = new ArrayList<>();
        for (int cell = 0; cell < CELLS.length; cell++) {
            if (count[cell] == 0) continue;
            lines.add(String.format(Locale.US, "%s: seen %d%%, height %.1f in, ahead %.1f in",
                    CELLS[cell], 100 * seenFrames[cell] / frames.size(), height[cell] / count[cell], ahead[cell] / count[cell]));
        }
        if (lines.isEmpty()) lines.add("no HIVE tags seen");
        return lines;
    }
}
