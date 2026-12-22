package multiforgeaudit;

import net.minecraftforge.fml.common.Mod;
import org.spongepowered.asm.mixin.MixinEnvironment;

/**
 * Test-only mod: forces every registered Mixin to apply during mod loading, which happens
 * before the server checks eula.txt, so broken injectors are caught without opening a world.
 */
@Mod("multiforgeaudit")
public final class MixinAuditMod {

    public MixinAuditMod() {
        try {
            MixinEnvironment.getCurrentEnvironment().audit();
            System.out.println("MIXIN_AUDIT_PASSED");
        } catch (Throwable t) {
            System.out.println("MIXIN_AUDIT_FAILED: " + t);
            t.printStackTrace(System.out);
        }
    }
}
