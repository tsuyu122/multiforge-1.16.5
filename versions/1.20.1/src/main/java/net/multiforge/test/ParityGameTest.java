package net.multiforge.test;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.Explosion;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("multiforge")
@PrefixGameTestTemplate(false)
public final class ParityGameTest {

    @GameTest(template = "empty")
    public static void explosionMatchesVanilla(GameTestHelper helper) {
        for (BlockPos centre : ExplosionParity.centres(helper.absolutePos(new BlockPos(8, 8, 8)))) {
          for (float radius : new float[] { 2.0f, 4.0f, 6.0f }) {
            String error = ExplosionParity.check(helper.getLevel(), centre, () -> new Explosion(
                helper.getLevel(), null, null, null,
                centre.getX() + 0.5, centre.getY() + 0.5, centre.getZ() + 0.5,
                radius, false, Explosion.BlockInteraction.DESTROY));
            if (error != null) {
                helper.fail("radius " + radius + ": " + error);
            }
          }
        }
        BlockPos middle = helper.absolutePos(new BlockPos(8, 8, 8));
        String crowdError = ExplosionParity.checkEntities(helper.getLevel(), middle, () -> new Explosion(
            helper.getLevel(), null, null, null,
            middle.getX() + 0.5, middle.getY() + 0.5, middle.getZ() + 0.5,
            4.0f, false, Explosion.BlockInteraction.DESTROY));
        if (crowdError != null) {
            helper.fail(crowdError);
        }
        helper.succeed();
    }
}
