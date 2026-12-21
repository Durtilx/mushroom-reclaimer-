package com.example.myceliumaddon;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * The selection is cut into grids of at most grid-size x grid-size, starting at the lowest corner.
 * Leftover edge strips become smaller grids (16x4, 3x5, ...), never bigger than grid-size.
 * Each grid is finished completely before the next one. Progress is saved so a job can be resumed.
 *
 * RECLAIMER: mycelium -> dirt path with a shovel. Border blocks of every grid stay path,
 *            inside blocks are hoed afterwards (hoe-step).
 * PATH_CONVERTER: hoe every dirt path block in the selection.
 */
public class MyceliumReclaimer extends Module {
    public enum Mode { RECLAIMER, PATH_CONVERTER }

    private enum Stage { SHOVEL, HOE }

    private record Tile(int x0, int y0, int z0, int x1, int y1, int z1) {
        int width() { return x1 - x0 + 1; }
        int depth() { return z1 - z0 + 1; }
        boolean onBorder(BlockPos p) {
            return p.getX() == x0 || p.getX() == x1 || p.getZ() == z0 || p.getZ() == z1;
        }
    }

    private record Saved(String key, String mode, int grid, String boxes, int tile, boolean inTile, int converted, int skipped) {}

    private static final Logger LOG = LoggerFactory.getLogger("mycelium-reclaimer");
    private static final int MAX_PASSES = 3;
    private static final int SAVE_VERSION = 4;

    private final SettingGroup sg = settings.getDefaultGroup();

    private final Setting<Mode> mode = sg.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("RECLAIMER: mycelium -> path (grid borders stay path) / dirt inside. PATH_CONVERTER: hoe every path block so it becomes dirt.")
        .defaultValue(Mode.RECLAIMER)
        .build());

    private final Setting<Double> reach = sg.add(new DoubleSetting.Builder()
        .name("reach")
        .description("Max distance from your eyes to the block face before clicking. Vanilla survival reach is 4.5.")
        .defaultValue(4.5).min(1.0).sliderMax(6.0)
        .build());

    private final Setting<Integer> actionDelay = sg.add(new IntSetting.Builder()
        .name("action-delay")
        .description("SPEED: ticks to wait between click rounds. Lower is faster; 0 is fastest but can skip blocks on a laggy connection.")
        .defaultValue(2).min(0).sliderMax(20)
        .build());

    private final Setting<Integer> blocksPerTick = sg.add(new IntSetting.Builder()
        .name("blocks-per-tick")
        .description("SPEED: how many in-reach blocks to shovel/hoe in each click round. 1 = one at a time. High values can trip anticheats.")
        .defaultValue(1).min(1).sliderMax(20)
        .build());

    private final Setting<Integer> maxAttempts = sg.add(new IntSetting.Builder()
        .name("max-attempts")
        .description("Clicks per block before it is skipped.")
        .defaultValue(8).min(1).sliderMax(30)
        .build());

    private final Setting<Integer> gridSize = sg.add(new IntSetting.Builder()
        .name("grid-size")
        .description("Largest side of a grid. The selection is cut into grids this size from its lowest corner; leftover edge areas become smaller grids (e.g. 16x4, 3x5). A grid is fully finished before the next one starts.")
        .defaultValue(16).min(1).sliderMax(64)
        .build());

    private final Setting<Boolean> breakObstructions = sg.add(new BoolSetting.Builder()
        .name("break-obstructions")
        .description("Break instantly-breakable blocks on top (mushrooms, grass...). Shovels and hoes need air above.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> hoeStep = sg.add(new BoolSetting.Builder()
        .name("hoe-step")
        .description("RECLAIMER only: hoe the inside blocks after making them path. Turn off to stop at dirt path.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> swapDurability = sg.add(new IntSetting.Builder()
        .name("swap-durability")
        .description("When the held shovel/hoe has this many uses left or fewer, swap to the healthiest one in your inventory. If none is better, the last few uses are squeezed out.")
        .defaultValue(3).min(0).sliderMax(50)
        .build());

    private final Setting<Boolean> render = sg.add(new BoolSetting.Builder()
        .name("render-target")
        .description("Highlight the block currently being worked on.")
        .defaultValue(true)
        .build());

    // job state
    private List<BlockPos[]> boxes = new ArrayList<>();
    private String boxesKey = "";
    private final List<Tile> tiles = new ArrayList<>();
    private int tileIndex;
    private boolean tileStarted;
    private boolean resumeTile;
    private boolean jobLoaded;
    private boolean finished;
    private Object activeLevel;
    private String activeKey = "";

    // per-grid state
    private final List<BlockPos> shovelList = new ArrayList<>();
    private final List<BlockPos> hoeList = new ArrayList<>();
    private final Map<BlockPos, Integer> attempts = new HashMap<>();
    private final Set<BlockPos> skippedPositions = new HashSet<>();
    private BlockPos target;
    private int pass;
    private int pathRequests;
    private int cooldown;
    private int saveTimer;
    private boolean usedBaritone;

    // totals
    private int converted;
    private int skipped;

    public MyceliumReclaimer() {
        super(Categories.World, "mycelium-reclaimer",
            "Clears mycelium grid by grid (border to path, inside to dirt), or turns path blocks into dirt. Baritone walks, this clicks.");
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onActivate() {
        resetState();

        if (mc.player == null || mc.level == null) {
            toggle();
            return;
        }
        if (!BaritoneBridge.isAvailable()) {
            error("Baritone is not installed. Put the Baritone jar for 26.1 in your mods folder.");
            toggle();
            return;
        }

        boxes = new ArrayList<>();
        for (BlockPos[] b : BaritoneBridge.selections()) {
            BlockPos lo = new BlockPos(Math.min(b[0].getX(), b[1].getX()), Math.min(b[0].getY(), b[1].getY()), Math.min(b[0].getZ(), b[1].getZ()));
            BlockPos hi = new BlockPos(Math.max(b[0].getX(), b[1].getX()), Math.max(b[0].getY(), b[1].getY()), Math.max(b[0].getZ(), b[1].getZ()));
            boxes.add(new BlockPos[]{lo, hi});
        }
        if (boxes.isEmpty()) {
            error("No Baritone selection. Use #sel pos1 and #sel pos2 (or #sel wand) first.");
            toggle();
            return;
        }

        boxesKey = boxesToString(boxes);
        buildTiles(gridSize.get());
        activeLevel = mc.level;
        activeKey = worldKey();

        Saved saved = loadProgress();
        if (saved != null && saved.key().equals(activeKey) && saved.mode().equals(mode.get().name())
            && saved.grid() == gridSize.get() && saved.boxes().equals(boxesKey)
            && saved.tile() >= 0 && saved.tile() < tiles.size()) {
            tileIndex = saved.tile();
            resumeTile = saved.inTile();
            converted = saved.converted();
            skipped = saved.skipped();
            info("Resuming saved job: %d of %d grids already done%s.", tileIndex, tiles.size(),
                resumeTile ? ", continuing the unfinished one" : "");
        }

        if (mode.get() == Mode.RECLAIMER) {
            if (!hasTool(ItemTags.SHOVELS)) {
                error("No usable shovel in your inventory.");
                toggle();
                return;
            }
            if (hoeStep.get() && !hasTool(ItemTags.HOES)) {
                error("No usable hoe in your inventory (or turn off hoe-step).");
                toggle();
                return;
            }
        } else if (!hasTool(ItemTags.HOES)) {
            error("No usable hoe in your inventory.");
            toggle();
            return;
        }

        jobLoaded = true;
        info("%d grids to do (largest side %d). Working...", tiles.size(), gridSize.get());
        startTile();
    }

    @Override
    public void onDeactivate() {
        if (usedBaritone && BaritoneBridge.isAvailable()) BaritoneBridge.cancel();
        if (jobLoaded && !finished) saveProgress();
        jobLoaded = false;
        target = null;
    }

    private void resetState() {
        boxes = new ArrayList<>();
        tiles.clear();
        shovelList.clear();
        hoeList.clear();
        attempts.clear();
        skippedPositions.clear();
        target = null;
        tileIndex = 0;
        tileStarted = false;
        resumeTile = false;
        jobLoaded = false;
        finished = false;
        pass = 0;
        pathRequests = 0;
        cooldown = 0;
        saveTimer = 0;
        usedBaritone = false;
        converted = 0;
        skipped = 0;
    }

    // ------------------------------------------------------------------ grids

    /** Cut every box into grids of at most g x g. Leftover strips become smaller grids. */
    private void buildTiles(int g) {
        tiles.clear();
        for (BlockPos[] b : boxes) {
            int minX = b[0].getX(), minY = b[0].getY(), minZ = b[0].getZ();
            int maxX = b[1].getX(), maxY = b[1].getY(), maxZ = b[1].getZ();
            int col = 0;
            for (int x = minX; x <= maxX; x += g, col++) {
                int x1 = Math.min(x + g - 1, maxX);
                List<int[]> zs = new ArrayList<>();
                for (int z = minZ; z <= maxZ; z += g) zs.add(new int[]{z, Math.min(z + g - 1, maxZ)});
                if (col % 2 == 1) Collections.reverse(zs); // snake order = less walking
                for (int[] z : zs) tiles.add(new Tile(x, minY, z[0], x1, maxY, z[1]));
            }
        }
    }

    private void startTile() {
        Tile t = tiles.get(tileIndex);
        shovelList.clear();
        hoeList.clear();
        attempts.clear();
        skippedPositions.clear();
        target = null;
        pass = 0;
        pathRequests = 0;
        tileStarted = true;

        int found = scanTile(t, resumeTile);
        resumeTile = false;
        info("Grid %d/%d: x %d to %d, z %d to %d (%d x %d), %d blocks.", tileIndex + 1, tiles.size(),
            t.x0(), t.x1(), t.z0(), t.z1(), t.width(), t.depth(), found);
    }

    /** Fills the work lists from the current world state. Returns how many blocks were queued. */
    private int scanTile(Tile t, boolean includeInnerPaths) {
        int count = 0;
        Mode m = mode.get();
        BlockPos.MutableBlockPos cur = new BlockPos.MutableBlockPos();
        for (int x = t.x0(); x <= t.x1(); x++) {
            for (int z = t.z0(); z <= t.z1(); z++) {
                for (int y = t.y0(); y <= t.y1(); y++) {
                    cur.set(x, y, z);
                    BlockState s = mc.level.getBlockState(cur);
                    if (m == Mode.RECLAIMER) {
                        if (s.is(Blocks.MYCELIUM)) {
                            BlockPos p = cur.immutable();
                            if (!skippedPositions.contains(p) && !shovelList.contains(p)) { shovelList.add(p); count++; }
                        } else if (includeInnerPaths && hoeStep.get() && s.is(Blocks.DIRT_PATH) && !t.onBorder(cur)) {
                            BlockPos p = cur.immutable();
                            if (!skippedPositions.contains(p) && !hoeList.contains(p)) { hoeList.add(p); count++; }
                        }
                    } else if (s.is(Blocks.DIRT_PATH)) {
                        BlockPos p = cur.immutable();
                        if (!skippedPositions.contains(p) && !hoeList.contains(p)) { hoeList.add(p); count++; }
                    }
                }
            }
        }
        return count;
    }

    private void completeTile() {
        tileStarted = false;
        tileIndex++;
        if (tileIndex >= tiles.size()) {
            finish();
            return;
        }
        saveProgress();
        startTile();
    }

    private void finish() {
        info("Done. %d converted, %d skipped.", converted, skipped);
        finished = true;
        deleteProgress();
        toggle();
    }

    // ------------------------------------------------------------------ main loop

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (!jobLoaded || finished) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        if (mc.level != activeLevel) {
            saveProgress();
            warning("World changed. Progress saved; re-enable the module to resume.");
            toggle();
            return;
        }

        if (++saveTimer >= 200) {
            saveTimer = 0;
            saveProgress();
        }

        if (cooldown > 0) {
            cooldown--;
            return;
        }

        Tile tile = tiles.get(tileIndex);
        prune(tile);

        Stage stage;
        if (!shovelList.isEmpty()) stage = Stage.SHOVEL;
        else if (!hoeList.isEmpty()) stage = Stage.HOE;
        else {
            endOfPass(tile);
            return;
        }

        List<BlockPos> list = stage == Stage.SHOVEL ? shovelList : hoeList;
        TagKey<Item> tag = stage == Stage.SHOVEL ? ItemTags.SHOVELS : ItemTags.HOES;

        int eq = equip(tag);
        if (eq == 0) {
            error("Ran out of a usable %s.", stage == Stage.SHOVEL ? "shovel" : "hoe");
            toggle();
            return;
        }
        if (eq == 2) {
            cooldown = 2; // let the swap settle
            return;
        }

        Vec3 eye = mc.player.getEyePosition();
        double maxReach = reach.get();

        BlockPos nearest = null;
        double best = Double.MAX_VALUE;
        for (BlockPos p : list) {
            double d = eye.distanceTo(faceOf(p));
            if (d < best) {
                best = d;
                nearest = p;
            }
        }
        target = nearest;

        if (best > maxReach) {
            walkTo(nearest);
            return;
        }
        if (BaritoneBridge.isBusy()) BaritoneBridge.cancel();
        pathRequests = 0;

        // SPEED: work on up to blocks-per-tick in-reach blocks, nearest first.
        List<BlockPos> inReach = new ArrayList<>();
        for (BlockPos p : list) if (eye.distanceTo(faceOf(p)) <= maxReach) inReach.add(p);
        inReach.sort(Comparator.comparingDouble(p -> eye.distanceTo(faceOf(p))));

        int n = Math.min(blocksPerTick.get(), inReach.size());
        for (int i = 0; i < n; i++) click(inReach.get(i));

        cooldown = actionDelay.get();
    }

    /** Drop finished blocks from the lists and move shoveled blocks on to the hoe list. */
    private void prune(Tile tile) {
        for (Iterator<BlockPos> it = shovelList.iterator(); it.hasNext(); ) {
            BlockPos p = it.next();
            BlockState s = mc.level.getBlockState(p);
            if (s.is(Blocks.MYCELIUM)) continue;
            it.remove();
            if (s.is(Blocks.DIRT_PATH)) {
                if (mode.get() == Mode.RECLAIMER && hoeStep.get() && !tile.onBorder(p)) hoeList.add(p);
                else converted++;
            }
        }
        for (Iterator<BlockPos> it = hoeList.iterator(); it.hasNext(); ) {
            BlockPos p = it.next();
            if (!mc.level.getBlockState(p).is(Blocks.DIRT_PATH)) {
                it.remove();
                converted++;
            }
        }
    }

    private void endOfPass(Tile tile) {
        if (pass < MAX_PASSES) {
            pass++;
            int found = scanTile(tile, false);
            if (found > 0) {
                info("Re-scan found %d leftover %s in this grid (pass %d).", found,
                    mode.get() == Mode.RECLAIMER ? "mycelium blocks" : "path blocks", pass);
                return;
            }
        }
        completeTile();
    }

    private void walkTo(BlockPos pos) {
        if (BaritoneBridge.isBusy()) return;
        if (pathRequests >= 3) {
            skipPosition(pos, "Baritone could not get in reach");
            pathRequests = 0;
            return;
        }
        pathRequests++;
        usedBaritone = true;
        BaritoneBridge.goNear(pos, 2);
        cooldown = 5;
    }

    private void click(BlockPos p) {
        int a = attempts.merge(p, 1, Integer::sum);
        if (a > maxAttempts.get()) {
            skipPosition(p, "no progress after " + maxAttempts.get() + " attempts");
            return;
        }

        BlockPos above = p.above();
        BlockState as = mc.level.getBlockState(above);
        if (!as.isAir()) {
            if (breakObstructions.get() && as.getDestroySpeed(mc.level, above) == 0.0f) {
                mc.gameMode.startDestroyBlock(above, Direction.UP);
                mc.player.swing(InteractionHand.MAIN_HAND);
            } else {
                skipPosition(p, "blocked from above");
            }
            return;
        }

        BlockHitResult hit = new BlockHitResult(new Vec3(p.getX() + 0.5, p.getY() + 1.0, p.getZ() + 0.5), Direction.UP, p, false);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
        mc.player.swing(InteractionHand.MAIN_HAND);
    }

    private void skipPosition(BlockPos p, String reason) {
        shovelList.remove(p);
        hoeList.remove(p);
        skippedPositions.add(p);
        skipped++;
        if (skipped <= 5) warning("Skipping %s: %s", p.toShortString(), reason);
    }

    private static Vec3 faceOf(BlockPos p) {
        return new Vec3(p.getX() + 0.5, p.getY() + 1.0, p.getZ() + 0.5);
    }

    // ------------------------------------------------------------------ tools

    private static int usesLeft(ItemStack s) {
        return s.isDamageableItem() ? s.getMaxDamage() - s.getDamageValue() : Integer.MAX_VALUE;
    }

    private boolean hasTool(TagKey<Item> tag) {
        Inventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(tag) && usesLeft(s) > 1) return true;
        }
        return false;
    }

    private int bestSlot(TagKey<Item> tag, int threshold) {
        Inventory inv = mc.player.getInventory();
        int best = -1, bestLeft = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.is(tag)) continue;
            int left = usesLeft(s);
            if (left > threshold && left > bestLeft) {
                best = i;
                bestLeft = left;
            }
        }
        return best;
    }

    /** 0 = nothing usable, 1 = ready in hand, 2 = swapped just now. */
    private int equip(TagKey<Item> tag) {
        int th = swapDurability.get();
        ItemStack held = mc.player.getMainHandItem();
        boolean heldOk = held.is(tag);
        if (heldOk && usesLeft(held) > th) return 1;

        int slot = bestSlot(tag, th);
        if (slot == -1) {
            if (heldOk && usesLeft(held) > 1) return 1; // squeeze the last uses
            slot = bestSlot(tag, 1);
            if (slot == -1) return 0;
        }

        if (slot < 9) {
            InvUtils.swap(slot, false);
        } else {
            InvUtils.move().from(slot).toHotbar(mc.player.getInventory().getSelectedSlot());
        }
        return 2;
    }

    // ------------------------------------------------------------------ progress file

    private static Path progressFile() {
        return FabricLoader.getInstance().getGameDir().resolve("meteor-client").resolve("mycelium-reclaimer-progress.txt");
    }

    private String worldKey() {
        ServerData server = mc.getCurrentServer();
        String where = server != null ? server.ip : "singleplayer";
        return where + "|" + mc.level.dimension();
    }

    private static String boxesToString(List<BlockPos[]> list) {
        StringBuilder sb = new StringBuilder();
        for (BlockPos[] b : list) {
            if (sb.length() > 0) sb.append(';');
            sb.append(b[0].getX()).append(',').append(b[0].getY()).append(',').append(b[0].getZ()).append(',')
              .append(b[1].getX()).append(',').append(b[1].getY()).append(',').append(b[1].getZ());
        }
        return sb.toString();
    }

    private void saveProgress() {
        if (!jobLoaded || tiles.isEmpty()) return;
        try {
            Path f = progressFile();
            Files.createDirectories(f.getParent());
            List<String> lines = new ArrayList<>();
            lines.add("version=" + SAVE_VERSION);
            lines.add("key=" + activeKey);
            lines.add("mode=" + mode.get().name());
            lines.add("grid=" + gridSize.get());
            lines.add("boxes=" + boxesKey);
            lines.add("tile=" + tileIndex);
            lines.add("inTile=" + tileStarted);
            lines.add("converted=" + converted);
            lines.add("skipped=" + skipped);
            Files.write(f, lines);
        } catch (Exception e) {
            LOG.warn("Could not save progress", e);
        }
    }

    private Saved loadProgress() {
        try {
            Path f = progressFile();
            if (!Files.isRegularFile(f)) return null;
            Map<String, String> m = new HashMap<>();
            for (String line : Files.readAllLines(f)) {
                int i = line.indexOf('=');
                if (i > 0) m.put(line.substring(0, i), line.substring(i + 1));
            }
            if (!String.valueOf(SAVE_VERSION).equals(m.get("version"))) return null;
            return new Saved(m.get("key"), m.get("mode"), Integer.parseInt(m.get("grid")), m.get("boxes"),
                Integer.parseInt(m.get("tile")), Boolean.parseBoolean(m.get("inTile")),
                Integer.parseInt(m.get("converted")), Integer.parseInt(m.get("skipped")));
        } catch (Exception e) {
            LOG.warn("Ignoring unreadable progress file", e);
            return null;
        }
    }

    private void deleteProgress() {
        try {
            Files.deleteIfExists(progressFile());
        } catch (Exception e) {
            LOG.warn("Could not delete progress file", e);
        }
    }

    // ------------------------------------------------------------------ render

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!render.get() || target == null || !jobLoaded) return;
        event.renderer.box(target, new Color(150, 90, 200, 60), new Color(150, 90, 200, 255), ShapeMode.Both, 0);
    }
}
