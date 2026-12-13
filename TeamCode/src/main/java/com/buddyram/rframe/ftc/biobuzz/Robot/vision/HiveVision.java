package com.buddyram.rframe.ftc.biobuzz.Robot.vision;

import com.buddyram.rframe.Pose3D;
import com.buddyram.rframe.Vector3D;
import com.buddyram.rframe.ftc.biobuzz.BiobuzzBot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class HiveVision {
    public enum CellState { UP, DOWN, UNKNOWN }

    public static class Tag {
        public final int id;
        final double right, down, forward, tiltDeg;

        public Tag(int id, double right, double down, double forward, double tiltDeg) {
            this.id = id;
            this.right = right;
            this.down = down;
            this.forward = forward;
            this.tiltDeg = tiltDeg;
        }

        private double upInCamera() {
            double roll = Math.toRadians(CAMERA_ROLL_CLOCKWISE);
            return -(right * Math.sin(roll) + down * Math.cos(roll));
        }

        public double heightOffFloor() {
            double camTilt = Math.toRadians(CAMERA_TILT_UP);
            return CAMERA_HEIGHT + forward * Math.sin(camTilt) + upInCamera() * Math.cos(camTilt);
        }

        public double aheadOfCamera() {
            double camTilt = Math.toRadians(CAMERA_TILT_UP);
            return forward * Math.cos(camTilt) - upInCamera() * Math.sin(camTilt);
        }
    }

    public static final int PIPELINE = 1;

    public static final double CAMERA_FORWARD = 6;
    public static final double CAMERA_LEFT = -7;
    public static final double CAMERA_HEIGHT = 6.0;
    public static final double CAMERA_TILT_UP = 45;
    public static final double CAMERA_ROLL_CLOCKWISE = 90;

    public static final double UP_MIN_HEIGHT = 43.95;
    public static final double UP_TAG_OFFSET_X = 0;
    public static final double UP_TAG_OFFSET_Y = 0;

    public static final double VISIBLE_MIN_DISTANCE = 30;
    public static final double VISIBLE_MAX_DISTANCE = 70;
    public static final double VISIBLE_MAX_BEARING = 15;
    private static final long TIPPED_AFTER_MS = 500;
    private static final long NO_FRAMES_MS = 1000;

    private static final int FIRST_TAG = 30;
    private static final int TAGS_PER_CELL = 4;
    private static final int CELLS = 4;
    private static final int STABLE_FRAMES = 5;
    private static final long FORGET_AFTER_MS = 2000;

    private final CellState[] state = new CellState[CELLS];
    private final CellState[] candidate = new CellState[CELLS];
    private final int[] streak = new int[CELLS];
    private final long[] lastSeenMs = new long[CELLS];
    private final double[] height = new double[CELLS];
    private final double[] tilt = new double[CELLS];
    private final int[] tagCount = new int[CELLS];
    private final Vector3D[] tagsAt = new Vector3D[CELLS];
    private final long[] missingSinceMs = new long[CELLS];
    private final int[] missingFrames = new int[CELLS];
    private final String[] reason = new String[CELLS];
    private boolean underHive;
    private long lastUpdateMs;
    private Vector3D visionPosition;
    private double odometryOff;

    public HiveVision() {
        Arrays.fill(state, CellState.UNKNOWN);
        Arrays.fill(candidate, CellState.UNKNOWN);
    }

    private static int cellIndex(boolean red, boolean scoringSide) {
        return red ? (scoringSide ? 0 : 1) : (scoringSide ? 3 : 2);
    }

    private static boolean isRed(int cell) { return cell < 2; }
    private static boolean isScoringSide(int cell) { return cell == 0 || cell == 3; }

    private static String cellName(int cell) {
        return (isRed(cell) ? "RED " : "BLUE ") + (isScoringSide(cell) ? "scoring-side" : "audience-side");
    }

    static Vector3D upTagPosition(int cell) {
        Vector3D aim = BiobuzzBot.cellPosition(isRed(cell), isScoringSide(cell));
        double sign = isRed(cell) ? -1 : 1;
        return new Vector3D(aim.x + sign * UP_TAG_OFFSET_X, aim.y + sign * UP_TAG_OFFSET_Y, 0);
    }

    public static Pose3D parkedFacing(int cell, double lensDistance) {
        double side = isScoringSide(cell) ? 1 : -1;
        Vector3D target = upTagPosition(cell);
        return new Pose3D(
                new Vector3D(target.x + side * (lensDistance + CAMERA_FORWARD), target.y + side * CAMERA_LEFT, 0),
                new Vector3D(0, 0, side * 90), new Vector3D(), new Vector3D());
    }

    static boolean shouldSee(int cell, Pose3D odometry) {
        double heading = Math.toRadians(odometry.rotation.z);
        double fwdX = -Math.sin(heading), fwdY = Math.cos(heading);
        double rightX = Math.cos(heading), rightY = Math.sin(heading);
        Vector3D target = upTagPosition(cell);
        double dx = target.x - (odometry.position.x + fwdX * CAMERA_FORWARD - rightX * CAMERA_LEFT);
        double dy = target.y - (odometry.position.y + fwdY * CAMERA_FORWARD - rightY * CAMERA_LEFT);
        double distance = Math.hypot(dx, dy);
        double bearing = Math.toDegrees(Math.atan2(dx * rightX + dy * rightY, dx * fwdX + dy * fwdY));
        boolean onCellSide = (odometry.position.x > 72) == isScoringSide(cell);
        return onCellSide && distance >= VISIBLE_MIN_DISTANCE && distance <= VISIBLE_MAX_DISTANCE
                && Math.abs(bearing) <= VISIBLE_MAX_BEARING;
    }

    private void forget() {
        Arrays.fill(state, CellState.UNKNOWN);
        Arrays.fill(candidate, CellState.UNKNOWN);
        Arrays.fill(streak, 0);
        Arrays.fill(tagCount, 0);
        Arrays.fill(missingFrames, 0);
        visionPosition = null;
    }

    public synchronized void update(Pose3D odometry, List<Tag> tags, long nowMs) {
        lastUpdateMs = nowMs;
        underHive = BiobuzzBot.isUnderHive(odometry.position);
        if (underHive) {
            forget();
            return;
        }
        double[] sumHeight = new double[CELLS], sumTilt = new double[CELLS], sumX = new double[CELLS], sumY = new double[CELLS];
        int[] count = new int[CELLS];

        double heading = Math.toRadians(odometry.rotation.z);
        double fwdX = -Math.sin(heading), fwdY = Math.cos(heading);
        double rightX = Math.cos(heading), rightY = Math.sin(heading);
        double camRoll = Math.toRadians(CAMERA_ROLL_CLOCKWISE);

        for (Tag tag : tags) {
            int cell = (tag.id - FIRST_TAG) / TAGS_PER_CELL;
            if (tag.id < FIRST_TAG || cell >= CELLS) continue;
            double ahead = CAMERA_FORWARD + tag.aheadOfCamera();
            double right = -CAMERA_LEFT + tag.right * Math.cos(camRoll) - tag.down * Math.sin(camRoll);
            sumHeight[cell] += tag.heightOffFloor();
            sumTilt[cell] += tag.tiltDeg;
            sumX[cell] += odometry.position.x + fwdX * ahead + rightX * right;
            sumY[cell] += odometry.position.y + fwdY * ahead + rightY * right;
            count[cell]++;
        }

        double fixX = 0, fixY = 0;
        int fixes = 0;
        for (int cell = 0; cell < CELLS; cell++) {
            tagCount[cell] = count[cell];
            if (count[cell] == 0) {
                streak[cell] = 0;
                if (!shouldSee(cell, odometry)) {
                    missingFrames[cell] = 0;
                } else {
                    if (missingFrames[cell]++ == 0) missingSinceMs[cell] = nowMs;
                    if (missingFrames[cell] >= STABLE_FRAMES && nowMs - missingSinceMs[cell] >= TIPPED_AFTER_MS) {
                        state[cell] = CellState.DOWN;
                        reason[cell] = "no tags where they should be seen";
                        lastSeenMs[cell] = nowMs;
                    }
                }
                if (nowMs - lastSeenMs[cell] > FORGET_AFTER_MS) {
                    state[cell] = candidate[cell] = CellState.UNKNOWN;
                }
                continue;
            }
            missingFrames[cell] = 0;
            lastSeenMs[cell] = nowMs;
            height[cell] = sumHeight[cell] / count[cell];
            tilt[cell] = sumTilt[cell] / count[cell];
            tagsAt[cell] = new Vector3D(sumX[cell] / count[cell], sumY[cell] / count[cell], height[cell]);

            CellState seen = height[cell] > UP_MIN_HEIGHT ? CellState.UP : CellState.DOWN;
            streak[cell] = seen == candidate[cell] ? streak[cell] + 1 : 1;
            candidate[cell] = seen;
            if (streak[cell] >= STABLE_FRAMES) {
                state[cell] = seen;
                reason[cell] = "tag height";
            }

            if (state[cell] == CellState.UP && seen == CellState.UP) {
                Vector3D expected = upTagPosition(cell);
                fixX += expected.x - tagsAt[cell].x;
                fixY += expected.y - tagsAt[cell].y;
                fixes++;
            }
        }

        for (int cell = 0; cell < CELLS; cell++) {
            int other = cell ^ 1;
            if (count[cell] > 0 && state[cell] == CellState.UP && candidate[cell] == CellState.UP && count[other] == 0) {
                state[other] = CellState.DOWN;
                reason[other] = "other CELL is up";
                lastSeenMs[other] = nowMs;
            }
        }

        if (fixes == 0) {
            visionPosition = null;
        } else {
            fixX /= fixes;
            fixY /= fixes;
            visionPosition = new Vector3D(odometry.position.x + fixX, odometry.position.y + fixY, 0);
            odometryOff = Math.hypot(fixX, fixY);
        }
    }

    public synchronized CellState stateOf(boolean red, boolean scoringSide) {
        return state[cellIndex(red, scoringSide)];
    }

    public synchronized Vector3D getVisionPosition() {
        return visionPosition;
    }

    public synchronized List<String> describe() {
        List<String> lines = new ArrayList<>();
        if (CAMERA_HEIGHT == 0) lines.add("HIVE vision: camera position not measured, up/down not trusted");
        if (System.currentTimeMillis() - lastUpdateMs > NO_FRAMES_MS) {
            lines.add("HIVE vision: no camera frames");
            return lines;
        }
        if (underHive) {
            lines.add("HIVE vision: off, robot is under the HIVE");
            return lines;
        }
        boolean any = false;
        for (int cell = 0; cell < CELLS; cell++) {
            if (state[cell] == CellState.UNKNOWN && tagCount[cell] == 0) continue;
            any = true;
            if (tagCount[cell] == 0) {
                lines.add("HIVE " + cellName(cell) + ": " + state[cell] + " (" + reason[cell] + ")");
                continue;
            }
            lines.add(String.format(Locale.US, "HIVE %s: %s (%d tags, height %.1f in, tilt %.0f deg)",
                    cellName(cell), state[cell], tagCount[cell], height[cell], tilt[cell]));
            lines.add(String.format(Locale.US, "   tags at (%.1f, %.1f)", tagsAt[cell].x, tagsAt[cell].y));
        }
        if (!any) lines.add("HIVE vision: no HIVE tag in view");
        if (visionPosition != null) {
            lines.add(String.format(Locale.US, "Vision position (%.1f, %.1f), odometry off by %.1f in",
                    visionPosition.x, visionPosition.y, odometryOff));
        }
        return lines;
    }

    public static void main(String[] args) {
        HiveVision vision = new HiveVision();
        Vector3D cellAt = BiobuzzBot.cellPosition(false, true);
        Pose3D robot = new Pose3D(new Vector3D(cellAt.x + 40, cellAt.y, 0), new Vector3D(0, 0, 90), new Vector3D(), new Vector3D());
        List<Tag> high = Arrays.asList(tagAt(42, 38, 50));
        List<Tag> low = Arrays.asList(tagAt(42, 38, 20));

        for (int frame = 1; frame < STABLE_FRAMES; frame++) vision.update(robot, high, frame);
        check(vision.stateOf(false, true) == CellState.UNKNOWN, "must not decide before 5 frames");
        vision.update(robot, high, 5);
        check(vision.stateOf(false, true) == CellState.UP, "tags above the threshold mean UP");
        check(vision.stateOf(true, true) == CellState.UNKNOWN, "a tag must not change another CELL");
        check(Math.abs(vision.getVisionPosition().x - (cellAt.x + 38)) < 0.01, "position: 38 in from the tags in x");
        check(Math.abs(vision.getVisionPosition().y - cellAt.y) < 0.01, "position: level with the tags in y");

        vision.update(robot, low, 6);
        check(vision.stateOf(false, true) == CellState.UP, "one low frame must not flip it");
        check(vision.getVisionPosition() == null, "no position from a CELL that looks down");
        for (int frame = 7; frame <= 10; frame++) vision.update(robot, low, frame);
        check(vision.stateOf(false, true) == CellState.DOWN, "5 low frames mean DOWN");

        vision.update(robot, new ArrayList<Tag>(), 10 + FORGET_AFTER_MS + 1);
        check(vision.stateOf(false, true) == CellState.UNKNOWN, "forgotten after 2 s out of view");

        List<Tag> none = new ArrayList<Tag>();
        HiveVision gone = new HiveVision();
        for (int frame = 0; frame < 5; frame++) gone.update(robot, none, 100 * frame);
        check(gone.stateOf(false, true) == CellState.UNKNOWN, "must wait 500 ms before calling it tipped");
        gone.update(robot, none, 500);
        check(gone.stateOf(false, true) == CellState.DOWN, "no tags while facing the CELL means DOWN");
        check(gone.stateOf(false, false) == CellState.UNKNOWN, "the far CELL is not judged from this side");
        for (int frame = 6; frame <= 10; frame++) gone.update(robot, high, 100 * frame);
        check(gone.stateOf(false, true) == CellState.UP, "tags back means UP");
        check(gone.stateOf(false, false) == CellState.DOWN, "one CELL up means the other is down");

        Pose3D away = new Pose3D(robot.position, new Vector3D(0, 0, -90), new Vector3D(), new Vector3D());
        HiveVision turned = new HiveVision();
        for (int frame = 0; frame < 20; frame++) turned.update(away, none, 100 * frame);
        check(turned.stateOf(false, true) == CellState.UNKNOWN, "facing away must not mean DOWN");

        Pose3D under = new Pose3D(new Vector3D(72, 72, 0), robot.rotation, new Vector3D(), new Vector3D());
        for (int frame = 11; frame < 20; frame++) gone.update(under, high, 100 * frame);
        check(gone.stateOf(false, true) == CellState.UNKNOWN, "under the HIVE nothing is detected");
        for (int frame = 20; frame < 24; frame++) gone.update(robot, high, 100 * frame);
        check(gone.stateOf(false, true) == CellState.UNKNOWN, "after driving out, wait for 5 frames");
        gone.update(robot, high, 2400);
        check(gone.stateOf(false, true) == CellState.UP, "after driving out, detection returns");

        for (int cell = 0; cell < CELLS; cell++) {
            Pose3D parked = parkedFacing(cell, 45);
            check(!BiobuzzBot.isUnderHive(parked.position), "parked spot is outside the HIVE");
            check(shouldSee(cell, parked), "parked spot sees its CELL");
            check(shouldSee(cell, parkedFacing(cell, VISIBLE_MIN_DISTANCE + 0.1)), "parked lens distance: near limit");
            check(!shouldSee(cell, parkedFacing(cell, VISIBLE_MIN_DISTANCE - 0.1)), "parked lens distance: too near");
            HiveVision tip = new HiveVision();
            List<Tag> up = Arrays.asList(tagAt(FIRST_TAG + cell * TAGS_PER_CELL, 51, 50));
            for (int frame = 0; frame < 5; frame++) tip.update(parked, up, 100 * frame);
            check(tip.state[cell] == CellState.UP, "parked: UP");
            for (int frame = 5; frame < 11; frame++) tip.update(parked, none, 100 * frame);
            check(tip.state[cell] == CellState.DOWN, "parked: tipped means DOWN");
        }
        System.out.println("HiveVision self-check passed");
    }

    private static Tag tagAt(int id, double aheadOfRobot, double heightOffFloor) {
        double tilt = Math.toRadians(CAMERA_TILT_UP);
        double ahead = aheadOfRobot - CAMERA_FORWARD, up = heightOffFloor - CAMERA_HEIGHT;
        double forward = ahead * Math.cos(tilt) + up * Math.sin(tilt);
        double upInCamera = -ahead * Math.sin(tilt) + up * Math.cos(tilt);
        double roll = Math.toRadians(CAMERA_ROLL_CLOCKWISE);
        double right = CAMERA_LEFT * Math.cos(roll) - upInCamera * Math.sin(roll);
        double down = -CAMERA_LEFT * Math.sin(roll) - upInCamera * Math.cos(roll);
        return new Tag(id, right, down, forward, 0);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
