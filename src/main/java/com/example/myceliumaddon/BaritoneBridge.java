package com.example.myceliumaddon;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.selection.ISelection;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * The only class that touches baritone.api.*. Baritone is a separate mod now, so the module
 * checks {@link #isAvailable()} before ever loading this class.
 */
final class BaritoneBridge {
    private BaritoneBridge() {}

    static boolean isAvailable() {
        try {
            Class.forName("baritone.api.BaritoneAPI", false, BaritoneBridge.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static IBaritone baritone() {
        return BaritoneAPI.getProvider().getPrimaryBaritone();
    }

    /** Every selection made with Baritone's #sel command, as {min, max} corner pairs (inclusive). */
    static List<BlockPos[]> selections() {
        List<BlockPos[]> out = new ArrayList<>();
        ISelection[] all = baritone().getSelectionManager().getSelections();
        for (ISelection s : all) {
            out.add(new BlockPos[]{new BlockPos(s.min()), new BlockPos(s.max())});
        }
        return out;
    }

    /** Ask Baritone to walk to within {@code range} blocks of {@code pos}. */
    static void goNear(BlockPos pos, int range) {
        baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(pos, range));
    }

    static boolean isBusy() {
        IBaritone b = baritone();
        return b.getPathingBehavior().isPathing() || b.getCustomGoalProcess().isActive();
    }

    static void cancel() {
        baritone().getPathingBehavior().cancelEverything();
    }
}
