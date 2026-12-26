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
    private static int levels = 4, step = 2, left, total;
    private static volatile int generation;
    private static int usedStep = 2;
    private static final byte[][] skyB = new byte[4][], skyA = new byte[4][];
    private static final java.util.Set<java.util.UUID> crossed = new java.util.HashSet<>();

    @Override public void onInitialize() {
        PayloadTypeRegistry.playS2C().register(SkyPayload.ID, SkyPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(ConfigPayload.ID, ConfigPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ConfigPayload.ID, (p, ctx) -> {
            if (!ctx.player().hasPermissionLevel(2)) return;
            levels = Math.max(1, Math.min(4, p.radius()));
            step = p.step() <= 1 ? 1 : 2;
            reload(ctx.server());
            ctx.player().sendMessage(Text.literal("Cargando cielo en segundo plano..."));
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
            if (skyB[0] == null) reload(server); else send(handler.player);
        });
        ServerTickEvents.END_SERVER_TICK.register(IncursionMod::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            generation++;
            java.util.Arrays.fill(skyA, null); java.util.Arrays.fill(skyB, null);
            crossed.clear(); left = total = 0;
        });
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
        Path a = root(server), b = dirB(server);
        int gen = ++generation, count = levels, near = step;
        Thread worker = new Thread(() -> {
            for (int l = 0; l < count && gen == generation; l++) {
                int level = l, s = WorldReader.step(l, near);
                byte[] newB = WorldReader.read(b, WorldReader.RADII[l], s);
                byte[] newA = WorldReader.read(a, WorldReader.RADII[l], s);
                server.execute(() -> {
                    if (gen != generation) return;
                    if (level == 0) {
                        usedStep = near;
                        java.util.Arrays.fill(skyA, null); java.util.Arrays.fill(skyB, null);
                    }
                    skyB[level] = newB; skyA[level] = newA;
                    server.getPlayerManager().getPlayerList().forEach(p -> send(p, level));
                });
            }
        }, "incursion-lector");
        worker.setDaemon(true);
        worker.start();
    }

    private static void send(ServerPlayerEntity p, int l) {
        byte[] cells = p.getServerWorld().getRegistryKey() == WORLD_B ? skyA[l] : skyB[l];
        if (cells == null) return;
        ServerPlayNetworking.send(p, new SkyPayload(total, left, l, WorldReader.RADII[l],
            WorldReader.step(l, usedStep), cells));
    }

    private static void send(ServerPlayerEntity p) { for (int l = 0; l < 4; l++) send(p, l); }

    private static void sendAll(MinecraftServer s) { s.getPlayerManager().getPlayerList().forEach(IncursionMod::send); }

    private static int height(byte[][] data, int x, int z) {
        for (int l = 0; l < 4; l++) {
            int r = WorldReader.RADII[l], s = WorldReader.step(l, usedStep);
            if (data[l] == null || x < -r || x >= r || z < -r || z >= r) continue;
            int k = ((z + r) / s * (2 * r / s) + (x + r) / s) * 3;
            int v = ((data[l][k] & 255) << 16) | ((data[l][k + 1] & 255) << 8) | (data[l][k + 2] & 255);
            if (v != 0) return (v >> 15) - 64;
        }
        return 63;
    }

    /** Mitad de la distancia entre el suelo de aquí y la superficie que hay encima. */
    private static int limit(boolean inB, int x, int z) {
        float progress = total > 0 ? 1f - (float) left / total : 0;
        float base = 430 - 250 * progress * progress;
        int here = height(inB ? skyB : skyA, x, z), there = height(inB ? skyA : skyB, x, z);
        return (int) Math.max(here + 12, Math.min(310, (here + base - (there - 63)) / 2));
    }

    private static void tick(MinecraftServer server) {
        if (skyB[0] == null) return;
        ServerWorld a = server.getOverworld(), b = server.getWorld(WORLD_B);
        for (ServerPlayerEntity p : java.util.List.copyOf(server.getPlayerManager().getPlayerList())) {
            ServerWorld from = p.getServerWorld();
            if (from != a && from != b) continue;
            int px = p.getBlockX(), pz = p.getBlockZ(), limit = limit(from == b, px, pz);
            // Tras cruzar hay que bajar un poco antes de poder volver
            if (p.getY() < limit - 8) crossed.remove(p.getUuid());
            if (b != null && p.getY() > limit && crossed.add(p.getUuid())) {
                ServerWorld to = from == a ? b : a;
                to.getChunk(px >> 4, pz >> 4);
                int ground = to.getTopY(Heightmap.Type.MOTION_BLOCKING, px, pz);
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOW_FALLING, 600));
                p.teleport(to, p.getX(), Math.max(limit(to == b, px, pz) - 4, ground + 3), p.getZ(), p.getYaw(), -p.getPitch());
                p.fallDistance = 0;
                send(p);
            } else if (left > 0 && left < total / 20 && left % 10 == 0) {
                int x = px + from.random.nextBetween(-48, 48), z = pz + from.random.nextBetween(-48, 48);
                from.createExplosion(null, x, from.getTopY(Heightmap.Type.WORLD_SURFACE, x, z), z, 6f,
                    World.ExplosionSourceType.TNT);
            }
        }
        if (left > 0 && --left == 0) { total = 0; sendAll(server); }
    }
}
