# Inside the test worlds

These are original game captures. The [smoke driver](../src/smoke/java/dev/felle/optimizations/smoke/SmokeClient.java) produced the wall, particle, recording and menu shots in run `mxfzjedt`.

## Fixed crowd

![128 mannequins in the neutral client benchmark](images/crowd.png)

A separate neutral launch with 128 mannequins. The driver takes the screenshot outside the timing window.

## A visual regression check

| Switches off | Switches on |
| --- | --- |
| ![Baseline with armored target](images/pixel-off.png) | ![Enabled path in the same scene](images/pixel-on.png) |

At this size the frames look similar. The pixel check found **153 different pixels** inside x 644–819 and y 341–558, with a maximum channel change of 151. The pair alone cannot identify the cause. The next check would repeat the baseline against itself and isolate one switch at a time.

```sh
java tools/PixelDiff.java docs/images/pixel-off.png docs/images/pixel-on.png diff.png
```

## Visibility and effects

| Closed wall | Open wall |
| --- | --- |
| ![Sign and chest in front of the wall](images/on.png) | ![Rows of chests beyond the wall](images/wall-open.png) |
| Particle burst | In-game recording summary |
| ![Particle burst near the sign](images/extras.png) | ![Diagnostic text after capture](images/record.png) |

The recording screen demonstrates the reporting interface. Its frame rate is specific to this tiny scene.

## Optional Sodium integration

| Feature controls | Particle settings |
| --- | --- |
| ![FellesOptimizations page inside Sodium](images/settings.png) | ![Particle settings in Sodium](images/particle-settings.png) |

The [options adapter](../src/client/java/dev/felle/optimizations/compat/SodiumOptionsPage.java) lives in the client source set. A dedicated server can run without Sodium.
