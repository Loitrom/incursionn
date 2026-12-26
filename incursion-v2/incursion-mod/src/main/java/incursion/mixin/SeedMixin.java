package incursion.mixin;

import incursion.IncursionMod;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.nio.file.*;

/** El mundo B genera con su propia semilla en vez de con la de A. */
@Mixin(ServerWorld.class)
public abstract class SeedMixin {
    @Unique private Long incursion$seed;

    @Inject(method = "getSeed", at = @At("RETURN"), cancellable = true)
    private void incursion$useOwnSeed(CallbackInfoReturnable<Long> cir) {
        ServerWorld world = (ServerWorld) (Object) this;
        if (world.getRegistryKey() != IncursionMod.WORLD_B) return;
        if (incursion$seed == null) {
            // Si no se conoce la semilla original de B, al menos una distinta de la de A
            long seed = cir.getReturnValue() ^ 0x5DEECE66DL;
            try {
                Path file = world.getServer().getSavePath(WorldSavePath.ROOT)
                    .resolve("dimensions/incursion/mundo_b/semilla.txt");
                if (Files.exists(file)) seed = Long.parseLong(Files.readString(file).trim());
            } catch (Exception e) {
                // archivo ilegible: se usa la semilla alternativa
            }
            incursion$seed = seed;
        }
        cir.setReturnValue(incursion$seed);
    }
}
