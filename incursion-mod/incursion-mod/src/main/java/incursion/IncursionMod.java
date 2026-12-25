package incursion;

import com.mojang.brigadier.arguments.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.entity.effect.*;
import net.minecraft.registry.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.world.*;
import java.io.IOException;
import java.nio.file.*;
import static net.minecraft.server.command.CommandManager.*;

public class IncursionMod implements ModInitializer {
    public static final RegistryKey<World> WORLD_B =
        RegistryKey.of(RegistryKeys.WORLD, Identifier.of("incursion", "mundo_b"));
    private static int radius = 16, step = 4, left, total;
    private static byte[] skyB, skyA; // superficie de B (se ve desde A) y al revés

    @Override public void onInitialize() {
        PayloadTypeRegistry.playS2C().register(SkyPayload.ID, SkyPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(ConfigPayload.ID, ConfigPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ConfigPayload.ID, (p, ctx) -> {
            if (!ctx.player().hasPermissionLevel(2)) return;
            radius = p.radius() >= 32 ? 32 : p.radius() >= 24 ? 24 : 16;
            step = p.step() <= 1 ? 1 : p.step() == 2 ? 2 : 4;
            if (radius * 32 / step > 512) step *= 2; // límite de tamaño del paquete
            reload(ctx.server());
            ctx.player().sendMessage(Text.literal("Cielo: " + radius * 32 + " bloques, detalle 1:" + step));
        });
        CommandRegistrationCallback.EVENT.register((d, access, env) -> d.register(literal("incursion")
            .requires(s -> s.hasPermissionLevel(2))
            .then(literal("importar").then(argument("mundo", StringArgumentType.greedyString())
                .executes(c -> importWorld(c.getSource(), StringArgumentType.getString(c, "mundo")))))
            .then(literal("start").then(argument("minutos", IntegerArgumentType.integer(1, 60))
                .executes(c -> { total = left = IntegerArgumentType.getInteger(c, "minutos") * 1200;
                    sendAll(c.getSource().getServer()); return 1; })))
            .then(literal("stop").executes(c -> { left = total = 0; sendAll(c.getSource().getServer()); return 1; }))));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (skyB == null) reload(server); else send(handler.player);
        });
        ServerTickEvents.END_SERVER_TICK.register(IncursionMod::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> { skyA = skyB = null; left = total = 0; });
    }

    private static Path root(MinecraftServer s) { return s.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize(); }
    private static Path dirB(MinecraftServer s) { return root(s).resolve("dimensions/incursion/mundo_b"); }

    private static int importWorld(ServerCommandSource source, String name) {
        MinecraftServer server = source.getServer();
        Path base = root(server).getParent();
        Path other = base.resolve(name).normalize(), dest = dirB(server);
        if (!base.equals(other.getParent()) || other.equals(root(server)) || !Files.isDirectory(other.resolve("region"))) {
            source.sendError(Text.literal("No encuentro ese mundo: " + name));
            return 0;
        }
        if (Files.exists(dest.resolve("region"))) {
            source.sendError(Text.literal("Este mundo ya tiene un mundo B importado."));
            return 0;
        }
        try {
            for (String folder : new String[]{"region", "entities", "poi"}) {
                Path from = other.resolve(folder);
                if (!Files.isDirectory(from)) continue;
                Files.createDirectories(dest.resolve(folder));
                try (var files = Files.newDirectoryStream(from)) {
                    for (Path f : files) Files.copy(f, dest.resolve(folder).resolve(f.getFileName()));
                }
            }
        } catch (IOException e) {
            source.sendError(Text.literal("Error al copiar: " + e.getMessage()));
            return 0;
        }
        reload(server);
        source.sendFeedback(() -> Text.literal("Mundo B importado. Sube por encima de Y=250 para cruzar."), false);
        return 1;
    }

    private static void reload(MinecraftServer server) {
        if (!Files.isDirectory(dirB(server).resolve("region"))) return;
        server.saveAll(true, true, false);
        try {
            skyB = WorldReader.read(dirB(server), radius, step);
            skyA = WorldReader.read(root(server), radius, step);
            sendAll(server);
        } catch (IOException e) {
            server.getPlayerManager().broadcast(Text.literal("Incursion: " + e.getMessage()), false);
        }
    }

    private static void send(ServerPlayerEntity p) {
        if (skyB == null) return;
        byte[] cells = p.getServerWorld().getRegistryKey() == WORLD_B ? skyA : skyB;
        ServerPlayNetworking.send(p, new SkyPayload(total, left, radius * 32 / step, step, cells));
    }

    private static void sendAll(MinecraftServer s) { s.getPlayerManager().getPlayerList().forEach(IncursionMod::send); }

    private static void tick(MinecraftServer server) {
        if (skyB == null) return;
        ServerWorld a = server.getOverworld(), b = server.getWorld(WORLD_B);
        for (ServerPlayerEntity p : java.util.List.copyOf(server.getPlayerManager().getPlayerList())) {
            ServerWorld from = p.getServerWorld();
            if (b != null && p.getY() > 250 && (from == a || from == b)) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOW_FALLING, 600));
                p.teleport(from == a ? b : a, p.getX(), 248, p.getZ(), p.getYaw(), -p.getPitch());
                p.fallDistance = 0;
                send(p);
            } else if (left > 0 && left < total / 20 && left % 10 == 0 && (from == a || from == b)) {
                int x = p.getBlockX() + from.random.nextBetween(-48, 48);
                int z = p.getBlockZ() + from.random.nextBetween(-48, 48);
                from.createExplosion(null, x, from.getTopY(Heightmap.Type.WORLD_SURFACE, x, z), z, 6f,
                    World.ExplosionSourceType.TNT);
            }
        }
        if (left > 0 && --left == 0) { total = 0; sendAll(server); }
    }
}
