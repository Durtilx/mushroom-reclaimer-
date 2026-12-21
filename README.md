# Mycelium Reclaimer (Meteor addon, Minecraft 26.1.2)

Select an area with Baritone, enable the module. Every mycelium block in it is shovelled into dirt path,
then hoed. Baritone walks you into reach; the module does the clicking.

## Use

1. Put a **shovel and a hoe in your hotbar**.
2. Select the area with Baritone: `#sel pos1`, `#sel pos2` (or `#sel wand`). `#sel clear` resets it.
3. Enable **mycelium-reclaimer** (World category).

Settings: reach, action-delay, max-attempts, break-obstructions (mushrooms on top), hoe-step, render-target.

## What a hoe really does

In vanilla, a hoe turns **dirt path into farmland, not grass**. Nothing in vanilla turns dirt into a grass block
on demand, either. What happens next is on the game:

- Farmland with no water nearby and no crop dries back to **dirt** on a random tick (usually within a minute or two).
  Near water, or in rain, it stays farmland.
- Dirt becomes grass only by spreading from a nearby grass block, and needs light.
- Mycelium left just outside your selection will spread back onto the new dirt, so select a margin around the patch.

## Build

Requirements: JDK 25, Gradle 9.4+ (Minecraft 26.1 needs Java 25 and Loom 1.15+).

```
gradle wrapper --gradle-version 9.4.1     # once, creates ./gradlew
./gradlew build                           # jar in build/libs/
```

Put the 26.1 Baritone jar in `libs/` first (see `libs/README.txt`). Baritone is no longer bundled with Meteor,
so it must also be in your `mods` folder at runtime, next to Meteor Client 26.1.x and the addon jar.

## Not verified

This was written without being able to compile or run it. The Meteor and Baritone coordinates and class names come
from docs and my knowledge of the APIs, not a build. Most likely things to adjust if the compiler complains:

- `meteor_version` in `gradle.properties` (`26.1.2-SNAPSHOT` vs `26.1-SNAPSHOT`).
- Loom version string in `build.gradle.kts`.
- Baritone API calls in `BaritoneBridge.java` (selection manager, `GoalNear`), if the Meteor fork differs.
