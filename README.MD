# framework2d

A data-driven 2D game engine. Games are defined almost entirely in XML map files; the Java code is the engine that parses and runs them. The shipped game (Battle Checkers) is now represented by a thin libGDX runtime bridge plus three XML map definitions.

The project has been shifted from the old Eclipse/ANT Android-only layout to a Gradle multi-module layout:

- `core` — shared engine and runtime code.
- `lwjgl3` — x86 desktop launcher.
- `android` — Android launcher/APK module.

The legacy Eclipse/ANT build files have been removed; Gradle is the only build path.

## Current stack

- Gradle wrapper: `8.7`.
- Java source/target: `1.8`; recommended build JDK: JDK 17.
- libGDX: `1.14.2`.
- Desktop backend: `gdx-backend-lwjgl3` + `gdx-platform:natives-desktop`.
- Android backend: `gdx-backend-android` + `gdx-platform:natives-<abi>`.
- Android Gradle Plugin: `8.5.2`.
- Android compile SDK: `34`.
- Android target SDK: `34`.
- Android min SDK: `21`.
- Java compile encoding: `UTF-8`, configured in the root `build.gradle`; all sources are UTF-8 without BOM.

## Requirements

- JDK 17, or another JDK compatible with Gradle 8.7 and AGP 8.5.2.
- Android SDK with `platforms;android-34` and `build-tools;34.0.0` if building the Android module.
- A machine-local `local.properties` file pointing `sdk.dir` to your Android SDK.

## Project layout

```text
core/src/       Shared framework2d engine + libGDX compat/input/runtime bridge
lwjgl3/src/     Desktop launcher
android/src/    Android launcher
android/AndroidManifest.xml Active Android manifest

assets/config.xml         Engine runtime config
assets/xml/*.xml          Game maps
assets/Images/*.png       Game images loaded by the migrated resource loader
assets/Sounds/*.{ogg,wav} Game sounds loaded by the migrated resource loader

plans/                    Working plans, e.g. planned data-binding work
```

## Build

Compile the shared engine:

```powershell
.\gradlew.bat :core:compileJava
```

Build the desktop module:

```powershell
.\gradlew.bat :lwjgl3:build
```

Run the desktop application:

```powershell
.\gradlew.bat :lwjgl3:run
```

Run the desktop smoke test, which exits after a fixed number of frames:

```powershell
.\gradlew.bat :lwjgl3:run --args="--smoke"
```

Build the Android debug APK:

```powershell
.\gradlew.bat :android:assembleDebug
```

Expected artifacts:

```text
lwjgl3/build/libs/lwjgl3-0.2.jar
android/build/outputs/apk/debug/android-debug.apk
```

The Android module copies libGDX native libraries into `android/jniLibs/<abi>/` during `preBuild`.

## Runtime bridge

The old Android `SurfaceView` path has been replaced by a libGDX render bridge:

- `core/src/ru/fungames/checkers/CheckersGame.java`
  - Creates `GameCore`.
  - Parses the default map.
  - Finds `GraphicalPeriphery` and `TouchPeriphery` engines.
  - Renders through a compat `Canvas` backed by `SpriteBatch`.
- `core/src/ru/framework2d/gdx/TouchBridge.java`
  - Converts libGDX touch callbacks into engine `MotionEvent` objects.
  - Converts y-up libGDX screen coordinates to the engine's y-down coordinate space.
- `core/src/ru/framework2d/compat/`
  - Drop-in replacements for the Android API classes used by the engine, such as `Canvas`, `Paint`, `Bitmap`, `Color`, `Path`, `Matrix`, `Region`, `GradientDrawable`, and `MotionEvent`.
  - `Log` delegates to `Gdx.app`.

The current active desktop launcher loads `checkers_tree` by default:

```java
CheckersGame.DEFAULT_MAP = "checkers_tree"
```

The legacy `MainActivity` map picker and `PlayGround` activity have been removed; the libGDX launcher is the only app shell.

## Resources

The migrated `GameResources` loader uses libGDX `FileHandle`s:

- Config: internal `config.xml`.
- Maps: internal `xml/<name>.xml`.
- Images: internal `Images/<name>.png`, then internal root `<name>.png`.
- Sounds: internal `Sounds/<name>.ogg` or `Sounds/<name>.wav`.
- Optional external overrides under `sPart/...` when the runtime/storage supports it.
- Missing images fall back to `image_not_found.png`, or to a 1×1 placeholder texture if even that cannot be loaded.

The old Android asset-to-SD copying behavior from the pre-migration app is not part of the current runtime bridge.

## Map format

`GameCore.createObjectsModel(...)` -> `MapParser.parseMap(...)` walks an `XmlPullParser` and dispatches tags:

- `<direct>` / `<handler>` / `<sub>` / `<interaction>` — engines, reflected by class name (`package` + `subpackage` + `engineName`, relative to the parent engine's package).
- Any other tag — components; a handler claiming `canCreateThisComponent(name)` creates it. Tag names are case-sensitive and matched against the class simple name or its `SHORT_CLASS_NAME`.
- `<context name= value= [transferValue=]/>` aliases data fields into shared `DataContext`s.
- Attribute values are evaluated as arithmetic (`width/24`, `100*8/9`), with `<replace name= value=/>` substitutions; `DisplayWidth`/`DisplayHeight` are pre-seeded from `Gdx.graphics.getWidth()` / `Gdx.graphics.getHeight()`. Prefix a value with `%s` to force a literal string.
- `<prototype>` defines a template; `HandlerRespawns` instantiates copies from it.
- A component data field can be bound to a live expression with a `<dataName>_binding="..."` attribute; the expression is re-evaluated on every `commit()` of that data, and the result is written back before handler propagation. Refs to entities parsed later in the map are deferred and re-resolve at runtime (see `plans/binding-plan.md`, `assets/xml/binding_test.xml`).

The active runtime currently uses `checkers_tree.xml` because its engine tags match the current `EnginesManager.connectEngine` schema. `minigun_cavalry.xml` uses the same schema and adds a computer player for the red side; the other shipped maps remain as data files, but they use older/preview engine tag styles and are not loaded by the current bridge.

## Verification state

Current verified local build/compile commands:

```powershell
.\gradlew.bat :core:compileJava
.\gradlew.bat :core:test
.\gradlew.bat :core:lockSelfTest
.\gradlew.bat :core:check
.\gradlew.bat :lwjgl3:build
.\gradlew.bat :android:assembleDebug
```

The desktop smoke run currently loads `checkers_tree`, renders frames, exits, and reports no exceptions in the smoke log. Visual correctness of advanced drawing effects (shadows, reliefs, lights, clipping, gradients) still needs manual comparison/refinement.

The `:core` module has a headless JUnit regression suite (`:core:test`) plus the lock-layer self-test (`:core:lockSelfTest`); `:core:check` runs both. There is still no lint task or remote CI. See `plans/tests-plan.md` for coverage and harness rules.

## Sound

The `core/src/ru/framework2d/sound/` package contains the active sound subsystem:

- `DirectSound` — the sound engine node used from map files.
- `HandlerSounds` — plays collision-triggered audio and polls motion-driven audio once per engine tick.
- `AudioComponent` — the `audio` component; defines `source`, `sound`, `sounds`, `playback`, `volume`, `fullVolumeSpeed`, `minVolume`, `parallelSounds`, `parallelWindow`, `motionSpeed`, and `motionSounds`.
- `SoundPlayer` — playback helper backed by `GameResources.getSound(...)` and libGDX `Sound`: `play`, `loop`, `setVolume`, `stop`.

Collision audio (`source = "%scollision"`, the default) is triggered through `PhysicalShape.collision` and scaled by `PhysicalShape.collisionSpeed`: faster relative impact speed plays louder, down to `minVolume` for slow hits. A random collision sound set can be defined in map XML with `sounds = "%sname1,name2"` and `playback = "%srandom"`; otherwise `sound` is played. Rapid collision sounds are limited per audio component: `parallelWindow = "50"` and `parallelSounds = "3"` allow up to three playbacks started within 50 ms, while `parallelSounds = "1"` keeps a simple repeat window and `parallelWindow = "0"` disables it. `assets/xml/sound_test.xml` is a smoke map for verifying this behavior with `--smoke --map=sound_test`.

Motion audio (`source = "%smotion"`) follows the entity instead of a signal: `HandlerSounds` polls the component every engine tick, starts a looping `sound`/random `sounds` clip while `movement.currentSpeed` of the entity stays at or above `motionSpeed`, re-ramps the running volume from the same `fullVolumeSpeed`/`minVolume` curve while the entity moves, and stops the loop when the entity stops. The polling is required because the physics engine slows a body to rest (a `<surface>` medium, `HandlerMediums`) without publishing anything. At most `motionSounds` entities of that kind sound at the same time, hard-capped at three; a stopped checker hands its slot to the next mover. One entity may carry both kinds, which is how a checker gets an impact thud and a slide at the same time. `assets/xml/sound_motion_test.xml` is the smoke map for it: `--smoke --map=sound_motion_test`, and set `-Dframework2d.log.debug=true` to see the `[Sound]` `loop`/`stop` lines.

## Gotchas

- **All sources are UTF-8 (no BOM).** The relocated engine files under `core/src/ru/framework2d` with Russian comments were re-encoded from cp1251, and the root Gradle build compiles with `options.encoding = 'UTF-8'`. New bridge/shim files are plain ASCII.
- `GameResources.getSprite` caches by sprite name only — two sprites sharing a bitmap but with different grid dimensions get the first definition.
- Logging remains verbose. Useful tags include `"core"`, `"Parser"`, `"Physical"`, `"Logical"`, `"Output"`, `"Resources"`, and `"framework2d"`.
- Typos in identifiers are load-bearing (`DEAFULT_MAP_DIRECTORY`, `spriteCollumnsNum`, `depht`) — do not rename without a repo-wide change.
- The legacy Eclipse/ANT files (`build.xml`, root `src/`, `gen/`, `res/`, `bin/`, `.project`, `.classpath`, `project.properties`, root `AndroidManifest.xml`) have been removed. The active Android module uses `android/AndroidManifest.xml` and `android/res`.
