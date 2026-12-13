# Limelight in BIOBUZZ

## Why this is separate from `LimelightOdometry`

`LimelightOdometry` (last season, DECODE) finds the robot from AprilTags that are fixed to the field.
In BIOBUZZ the only AprilTags are on the HIVES, and a HIVE tips, so the tags move.
`LimelightOdometry` is left as it is for the DECODE op modes. BIOBUZZ uses `HiveVision`.

## What works now

`HiveVision` reads the tags on the bottom of each CELL and reports, on the Driver Station:

- **Each CELL's state:** UP, DOWN, or UNKNOWN (not in view for 2 seconds).
  Decided from the height of the tags off the floor, after 5 camera frames agree.
- **Under the HIVE:** detection is off, and "Under the HIVE" is a not-ready reason, so the autos hold fire.
  The area is the frame's base plus 6 in, from odometry. The driver can still feed by hand.
- **No tags:** a CELL counts as DOWN only when odometry says the camera should see it (30 to 70 in away,
  within 15 degrees of straight ahead, on that CELL's side) and it stays missing for 0.5 s.
  Those limits are estimates. Another robot blocking the view looks the same as a tipped HIVE.
- **The other CELL:** when one CELL of a HIVE is seen up, the other is DOWN.
- **The robot's position**, when an up CELL is in view, and how far odometry disagrees with it.
  This is display only. Odometry is still what the robot drives by.

`BaseOpmode` starts the Limelight if the robot configuration has a device named `limelight`.
Without one, every op mode runs as before.

Tag IDs (Competition Manual 9.9): red scoring-side CELL 30-33, red audience-side 34-37,
blue audience-side 38-41, blue scoring-side 42-45. Tags are 36h11, 3.25 in.

## Set up before trusting it

1. Limelight pipeline slot 1 (`HIVE_tags`): AprilTags, 36h11, marker size 82.55 mm, 3D on, IDs 30-45.
   A copy of that pipeline is in `doc/limelight/HIVE_tags_pipeline.json`; upload it to slot 1 from the
   Limelight's web page if the slot is ever wiped (a firmware update can do that).
2. Measure the camera's place on the robot and fill in `CAMERA_FORWARD`, `CAMERA_LEFT`,
   `CAMERA_HEIGHT`, `CAMERA_TILT_UP` and `CAMERA_ROLL_CLOCKWISE` in `HiveVision`. Roll is seen from behind
   the camera: 0 is upright, 90 is standing on its side with the real "up" at the left of the picture.
3. Run `BIOBUZZ Hive Tag Test`. Press CROSS with the CELL up and CIRCLE with it down; each saves how often
   the tags were seen and their height over the last 60 frames.
   Set `UP_MIN_HEIGHT` halfway between.
   No field needed: park facing an up CELL, press TRIANGLE, then tip the HIVE without moving the robot.
   The tip test assumes a parked position 45 in from the CELL, so it checks tipping, not odometry.
4. Park the robot at a known spot facing an up CELL. Read "tags at" on the Driver Station.
   Set `UP_TAG_OFFSET_X` and `UP_TAG_OFFSET_Y` so "odometry off by" reads about 0.

## Planned, not built

- **Hold auto-shoot while our CELL is down.** Add a "CELL is down" reason to
  `BiobuzzBot.notReadyReasons()` using `hiveVision.stateOf(...)`.
- **Aim from the tags.** The tags are on the CELL we shoot at, so they give its direction and
  distance directly. Use them to correct the turret angle and the flywheel distance.
- **Correct odometry from vision.** Only after the position above has been checked against a tape measure.
- **Find POLLEN by colour.** A colour pipeline per ball colour, in other Limelight pipeline slots.
- **Which way to turn.** From the ball's left/right angle in the image (`tx`), tell the driver or the
  auto which direction to turn to face it.
