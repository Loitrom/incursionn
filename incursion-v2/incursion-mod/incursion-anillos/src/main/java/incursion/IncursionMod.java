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
import java.util.*;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.item.*;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Rarity;
import net.minecraft.block.*;
import net.minecraft.particle.*;
import net.minecraft.sound.*;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.chunk.WorldChunk;
import static net.minecraft.server.command.CommandManager.*;

public class IncursionMod implements ModInitializer {
    public static final RegistryKey<World> WORLD_B =
        RegistryKey.of(RegistryKeys.WORLD, Identifier.of("incursion", "mundo_b"));
    static int left, total;
    private static int distance = 12;
    private static float slow;
    static boolean active;
    private static boolean far = false;
    private static volatile int generation;
    private static final byte[][] farB = new byte[4][], farA = new byte[4][];
    private static final Set<UUID> crossed = new HashSet<>();
    private static final Map<UUID, Set<Long>> sentA = new HashMap<>(), sentB = new HashMap<>();
    private static final Map<Long, byte[]> surfaceA = new HashMap<>(), surfaceB = new HashMap<>();
    private static final Map<Long, Integer> groundA = new HashMap<>(), groundB = new HashMap<>();
    private static int cursor, scan;
    // Huella de lo último enviado de cada chunk, para reenviarlo solo si cambia
    private static final Map<UUID, Map<Long, Integer>> seenA = new HashMap<>(), seenB = new HashMap<>();
    private static final ChunkTicketType<ChunkPos> TICKET =
        ChunkTicketType.create("incursion", Comparator.comparingLong((ChunkPos c) -> c.toLong()), 100);

    private static int fuse;
    private static ServerWorld bombWorld;
    private static BlockPos bombPos;

    public static final Item BOMB = new BombItem(new Item.Settings().maxCount(1).fireproof().rarity(Rarity.EPIC));

    private static class BombItem extends Item {
        BombItem(Settings settings) { super(settings); }

        @Override public ActionResult useOnBlock(ItemUsageContext ctx) {
            if (!(ctx.getWorld() instanceof ServerWorld world)) return ActionResult.SUCCESS;
            boolean valid = world.getRegistryKey() == World.OVERWORLD || world.getRegistryKey() == WORLD_B;
            if (!active || !valid || fuse > 0) return ActionResult.FAIL;
            bombWorld = world;
            bombPos = ctx.getBlockPos().up();
            fuse = 60 * 20;
            ctx.getStack().decrementUnlessCreative(1, ctx.getPlayer());
            announce(world.getServer(), "§cBomba de antimateria activada. 60 segundos para salir de este mundo.");
            return ActionResult.SUCCESS;
        }
    }

    private static void announce(MinecraftServer server, String text) {
        server.getPlayerManager().broadcast(Text.literal(text), false);
    }

    private static void tickBomb(MinecraftServer server) {
        if (fuse <= 0) return;
        fuse--;
        double x = bombPos.getX() + 0.5, y = bombPos.getY() + 0.5, z = bombPos.getZ() + 0.5;
        if (fuse % 5 == 0) bombWorld.spawnParticles(ParticleTypes.END_ROD, x, y, z, 10, 0.3, 0.3, 0.3, 0.05);
        int seconds = fuse / 20;
        if (fuse % 20 == 0 && seconds > 0 && (seconds == 30 || seconds <= 10)) announce(server, "§c" + seconds + "...");
        if (fuse == 0) destroy(server);
    }

    /** No borra archivos: el mundo queda marcado como destruido y /incursion restaurar lo deshace. */
    private static void destroy(MinecraftServer server) {
        boolean isB = bombWorld.getRegistryKey() == WORLD_B;
        active = false;
        generation++;
        left = total = 0;
        try {
            Files.writeString(root(server).resolve("incursion_destruido.txt"), isB ? "B" : "A");
        } catch (IOException e) {
            announce(server, "No pude guardar el estado: " + e.getMessage());
        }
        for (ServerPlayerEntity p : List.copyOf(server.getPlayerManager().getPlayerList())) {
            packet(p, -1, 0, 0, new byte[0]);
            ServerWorld world = p.getServerWorld();
            p.playSoundToPlayer(SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, SoundCategory.MASTER, 1f, 0.4f);
            if (world != bombWorld) continue;
            world.spawnParticles(ParticleTypes.EXPLOSION_EMITTER, p.getX(), p.getY(), p.getZ(), 20, 8, 4, 8, 0);
            if (isB) p.damage(world.getDamageSources().genericKill(), Float.MAX_VALUE);
            else p.changeGameMode(GameMode.SPECTATOR);
        }
        announce(server, "§5El mundo " + (isB ? "B" : "A") + " ha sido destruido. La incursión se ha detenido.");
    }

    /** Altura de la superficie del otro mundo sobre esta columna. */
    static int skyHeight(ServerWorld world, int x, int z) {
        float progress = total > 0 ? 1f - (float) left / total : 0;
        byte[] d = (world.getRegistryKey() == WORLD_B ? surfaceA : surfaceB).get(ChunkPos.toLong(x >> 4, z >> 4));
        int there = 63, k = ((z & 15) * 16 + (x & 15)) * 3;
        if (d != null) {
            int v = ((d[k] & 255) << 16) | ((d[k + 1] & 255) << 8) | (d[k + 2] & 255);
            if (v != 0) there = (v >> 15) - 64;
        }
        return (int) (430 - 370 * progress * progress - (there - 63));
    }

    @Override public void onInitialize() {
        Rings.init();
        Registry.register(Registries.ITEM, Identifier.of("incursion", "bomba"), BOMB);
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> entries.add(BOMB));
        PayloadTypeRegistry.playS2C().register(SkyPayload.ID, SkyPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(ConfigPayload.ID, ConfigPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ConfigPayload.ID, (p, ctx) -> {
            if (!ctx.player().hasPermissionLevel(2)) return;
            distance = Math.max(4, Math.min(32, p.radius()));
            far = p.step() == 1;
            reload(ctx.server());
        });
        CommandRegistrationCallback.EVENT.register((d, access, env) -> d.register(literal("incursion")
            .requires(s -> s.hasPermissionLevel(2))
            .then(literal("importar").then(argument("mundo", StringArgumentType.greedyString())
                .executes(c -> importWorld(c.getSource(), StringArgumentType.getString(c, "mundo")))))
            .then(literal("start").then(argument("minutos", IntegerArgumentType.integer(1, 60))
                .executes(c -> { total = left = IntegerArgumentType.getInteger(c, "minutos") * 1200;
                    c.getSource().getServer().getPlayerManager().getPlayerList().forEach(p -> packet(p, -3, 0, 0, new byte[0])); return 1; })))
            .then(literal("restaurar").executes(c -> {
                try { Files.deleteIfExists(root(c.getSource().getServer()).resolve("incursion_destruido.txt")); }
                catch (IOException e) { return 0; }
                reload(c.getSource().getServer());
                return 1; }))
            .then(literal("energia").then(argument("segundos", IntegerArgumentType.integer(10, 3600))
                .executes(c -> { Rings.maxEnergy = IntegerArgumentType.getInteger(c, "segundos") * 20; return 1; })))
            .then(literal("stop").executes(c -> { left = total = 0; c.getSource().getServer().getPlayerManager().getPlayerList().forEach(p -> packet(p, -3, 0, 0, new byte[0])); return 1; }))));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (!active) reload(server); else send(handler.player);
        });
        ServerTickEvents.END_SERVER_TICK.register(IncursionMod::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            generation++;
            Arrays.fill(farA, null); Arrays.fill(farB, null);
            surfaceA.clear(); surfaceB.clear(); groundA.clear(); groundB.clear();
            seenA.clear(); seenB.clear(); sentA.clear(); sentB.clear(); crossed.clear(); fuse = 0; active = false; Rings.reset(); left = total = 0;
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
        // Guarda la semilla de B (sirve también para un mundo ya importado)
        try {
            var level = net.minecraft.nbt.NbtIo.readCompressed(other.resolve("level.dat"),
                net.minecraft.nbt.NbtSizeTracker.ofUnlimitedBytes());
            long seed = level.getCompound("Data").getCompound("WorldGenSettings").getLong("seed");
            Files.createDirectories(dest);
            Files.writeString(dest.resolve("semilla.txt"), Long.toString(seed));
            source.sendFeedback(() -> Text.literal("Semilla de B guardada. Sal del mundo y vuelve a entrar."), false);
        } catch (IOException e) {
            source.sendError(Text.literal("No pude leer la semilla de B: " + e.getMessage()));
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
        if (Files.exists(root(server).resolve("incursion_destruido.txt"))) return;
        active = true;
        Arrays.fill(farA, null); Arrays.fill(farB, null);
        sendAll(server);
        int gen = ++generation;
        if (!far) return;
        server.saveAll(true, true, false);
        Path a = root(server), b = dirB(server);
        Thread worker = new Thread(() -> {
            for (int l = 1; l < 4 && gen == generation; l++) {
                int level = l, step = WorldReader.step(l, 2);
                byte[] newB = WorldReader.read(b, WorldReader.RADII[l], step);
                byte[] newA = WorldReader.read(a, WorldReader.RADII[l], step);
                server.execute(() -> {
                    if (gen != generation) return;
                    farB[level] = newB; farA[level] = newA;
                    server.getPlayerManager().getPlayerList().forEach(p -> sendFar(p, level));
                });
            }
        }, "incursion-lector");
        worker.setDaemon(true);
        worker.start();
    }

    // level: -1 reiniciar, -2 un chunk (radius=x, step=z), -3 solo el reloj, 1..3 fondo lejano
    private static void packet(ServerPlayerEntity p, int level, int x, int z, byte[] data) {
        ServerPlayNetworking.send(p, new SkyPayload(total, left, level, x, z, data));
    }

    private static void sendFar(ServerPlayerEntity p, int l) {
        byte[] data = p.getServerWorld().getRegistryKey() == WORLD_B ? farA[l] : farB[l];
        if (data != null) packet(p, l, WorldReader.RADII[l], WorldReader.step(l, 2), data);
    }

    private static void send(ServerPlayerEntity p) {
        sentA.remove(p.getUuid());
        sentB.remove(p.getUuid());
        seenA.remove(p.getUuid());
        seenB.remove(p.getUuid());
        packet(p, -1, 0, 0, new byte[0]);
        for (int l = 1; l < 4; l++) sendFar(p, l);
    }

    private static void sendAll(MinecraftServer s) { s.getPlayerManager().getPlayerList().forEach(IncursionMod::send); }

    private static byte[] surface(WorldChunk chunk) {
        byte[] out = new byte[768];
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int y = chunk.sampleHeightmap(Heightmap.Type.MOTION_BLOCKING, x, z);
                pos.set(chunk.getPos().getStartX() + x, y, chunk.getPos().getStartZ() + z);
                int id = Registries.BLOCK.getRawId(chunk.getBlockState(pos).getBlock());
                if (id == 0) continue;
                int v = ((y + 64) << 15) | id, k = (z * 16 + x) * 3;
                out[k] = (byte) (v >> 16); out[k + 1] = (byte) (v >> 8); out[k + 2] = (byte) v;
            }
        return out;
    }

    /** Pide al otro mundo los chunks cercanos (generándolos si hace falta) y los envía poco a poco. */
    private static void stream(ServerPlayerEntity p, ServerWorld world, boolean own) {
        boolean isB = world.getRegistryKey() == WORLD_B;
        int cx = p.getBlockX() >> 4, cz = p.getBlockZ() >> 4;
        Set<Long> done = (isB ? sentB : sentA).computeIfAbsent(p.getUuid(), u -> new HashSet<>());
        done.removeIf(k -> Math.max(Math.abs(ChunkPos.getPackedX(k) - cx), Math.abs(ChunkPos.getPackedZ(k) - cz)) > distance + 2);
        Map<Long, byte[]> cache = isB ? surfaceB : surfaceA;
        int pending = 0, sentNow = 0;
        for (int r = 0; r <= distance; r++)
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    ChunkPos pos = new ChunkPos(cx + dx, cz + dz);
                    if (done.contains(pos.toLong())) continue;
                    // En el mundo que pisas solo se aprovechan los chunks ya cargados
                    if (!own) world.getChunkManager().addTicket(TICKET, pos, 0, pos);
                    WorldChunk chunk = world.getChunkManager().getWorldChunk(pos.x, pos.z);
                    if (chunk != null) {
                        byte[] data = surface(chunk);
                        cache.put(pos.toLong(), data);
                        packet(p, isB ? -4 : -2, pos.x, pos.z, data);
                        done.add(pos.toLong());
                        sentNow++;
                    } else if (!own) pending++;
                    if (pending >= 8 || sentNow >= 4) return;
                }
    }

    /** Mitad de la distancia entre el suelo de aquí y la superficie que hay encima. */
    private static int limit(ServerWorld world, int x, int z) {
        boolean inB = world.getRegistryKey() == WORLD_B;
        float progress = total > 0 ? 1f - (float) left / total : 0;
        float base = 430 - 370 * progress * progress;
        long key = ChunkPos.toLong(x >> 4, z >> 4);
        // El suelo se anota la primera vez, para que construir una torre no mueva el límite
        int here = (inB ? groundB : groundA).computeIfAbsent(key,
            k -> world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z));
        int there = 63, k = ((z & 15) * 16 + (x & 15)) * 3;
        byte[] d = (inB ? surfaceA : surfaceB).get(key);
        if (d != null) {
            int v = ((d[k] & 255) << 16) | ((d[k + 1] & 255) << 8) | (d[k + 2] & 255);
            if (v != 0) there = (v >> 15) - 64;
        }
        float middle = (here + base - (there - 63)) / 2;
        // Cuando los mundos ya casi se tocan no se puede cruzar
        return middle < here + 12 ? Integer.MAX_VALUE : (int) Math.min(310, middle);
    }

    /** Destruye el terreno que ocupa el otro mundo y deja en el borde sus bloques. */
    private static void collide(ServerWorld world, ServerPlayerEntity p) {
        float progress = 1f - (float) left / total;
        float base = 430 - 370 * progress * progress;
        Map<Long, byte[]> sky = world.getRegistryKey() == WORLD_B ? surfaceA : surfaceB;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        int flags = Block.NOTIFY_LISTENERS | Block.FORCE_STATE;
        // Barrido completo de 193x193 columnas en poco más de un segundo
        for (int n = 0; n < 1500; n++) {
            cursor = (cursor + 1) % (193 * 193);
            int x = p.getBlockX() + cursor % 193 - 96;
            int z = p.getBlockZ() + cursor / 193 - 96;
            byte[] d = sky.get(ChunkPos.toLong(x >> 4, z >> 4));
            if (d == null || world.getChunkManager().getWorldChunk(x >> 4, z >> 4) == null) continue;
            int k = ((z & 15) * 16 + (x & 15)) * 3;
            int v = ((d[k] & 255) << 16) | ((d[k + 1] & 255) << 8) | (d[k + 2] & 255);
            if (v == 0) continue;
            int skyY = (int) (base - ((v >> 15) - 64 - 63));
            int top = world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z) - 1;
            if (top <= skyY) continue; // todavía no se tocan
            // El otro mundo no cede: el tuyo se rompe justo hasta donde él llega
            int contact = skyY;
            int target = Math.max(contact, top - 32);
            BlockState broken = world.getBlockState(pos.set(x, top, z));
            for (int y = top; y >= target; y--) {
                BlockState state = world.getBlockState(pos.set(x, y, z));
                if (state.getHardness(world, pos) < 0) continue; // lecho de roca
                world.setBlockState(pos, y == contact ? Registries.BLOCK.get(v & 32767).getDefaultState()
                    : Blocks.AIR.getDefaultState(), flags);
            }
            if (world.random.nextInt(12) == 0 && !broken.isAir())
                world.spawnParticles(new BlockStateParticleEffect(ParticleTypes.BLOCK, broken),
                    x, target + 2, z, 12, 0.5, 0.5, 0.5, 0.2);
            if (world.random.nextInt(60) == 0)
                world.spawnParticles(ParticleTypes.EXPLOSION, x, target + 1, z, 1, 0, 0, 0, 0);
            if (world.random.nextInt(500) == 0)
                world.playSound(null, pos.set(x, target, z), SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER,
                    SoundCategory.BLOCKS, 2f, 0.6f);
        }
    }

    /** Si el otro mundo llega hasta tu cuerpo, mueres aplastado. */
    private static void crush(ServerWorld world, ServerPlayerEntity p) {
        int x = p.getBlockX(), z = p.getBlockZ();
        byte[] d = (world.getRegistryKey() == WORLD_B ? surfaceA : surfaceB).get(ChunkPos.toLong(x >> 4, z >> 4));
        if (d == null || !p.isAlive()) return;
        int k = ((z & 15) * 16 + (x & 15)) * 3;
        int v = ((d[k] & 255) << 16) | ((d[k + 1] & 255) << 8) | (d[k + 2] & 255);
        if (v == 0) return;
        float progress = 1f - (float) left / total;
        int skyY = (int) (430 - 370 * progress * progress - ((v >> 15) - 64 - 63));
        // En creativo y espectador el juego ignora este daño
        if (skyY <= p.getY() + p.getHeight()) p.damage(world.getDamageSources().cramming(), Float.MAX_VALUE);
    }

    /** Revisa los chunks del cielo cercanos (3 por tick) y reenvía los que hayan cambiado. */
    private static void watch(ServerPlayerEntity p, ServerWorld world) {
        boolean isB = world.getRegistryKey() == WORLD_B;
        int r = Math.min(6, distance), side = 2 * r + 1;
        int cx = p.getBlockX() >> 4, cz = p.getBlockZ() >> 4;
        Map<Long, Integer> seen = (isB ? seenB : seenA).computeIfAbsent(p.getUuid(), u -> new HashMap<>());
        seen.keySet().removeIf(k -> Math.max(Math.abs(ChunkPos.getPackedX(k) - cx), Math.abs(ChunkPos.getPackedZ(k) - cz)) > r);
        for (int n = 0; n < 3; n++) {
            scan = (scan + 1) % (side * side);
            ChunkPos pos = new ChunkPos(cx + scan % side - r, cz + scan / side - r);
            world.getChunkManager().addTicket(TICKET, pos, 0, pos);
            WorldChunk chunk = world.getChunkManager().getWorldChunk(pos.x, pos.z);
            if (chunk == null) continue;
            byte[] top = surface(chunk), full = detail(world, chunk);
            int hash = 31 * Arrays.hashCode(top) + Arrays.hashCode(full);
            Integer old = seen.put(pos.toLong(), hash);
            if (old != null && old == hash) continue;
            (isB ? surfaceB : surfaceA).put(pos.toLong(), top);
            packet(p, isB ? -4 : -2, pos.x, pos.z, top);
            packet(p, isB ? -6 : -5, pos.x, pos.z, full);
        }
    }

    /** Todos los bloques con alguna cara a la vista: 6 bytes por bloque (xz, y, id, caras). */
    private static byte[] detail(ServerWorld world, WorldChunk chunk) {
        int lowest = 319, highest = -64;
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int y = chunk.sampleHeightmap(Heightmap.Type.WORLD_SURFACE, x, z);
                lowest = Math.min(lowest, y);
                highest = Math.max(highest, y);
            }
        var out = new java.io.ByteArrayOutputStream();
        BlockPos.Mutable pos = new BlockPos.Mutable(), next = new BlockPos.Mutable();
        Direction[] faces = {Direction.UP, Direction.DOWN, Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH};
        for (int y = Math.max(-64, Math.max(lowest - 8, highest - 80)); y <= highest; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    pos.set(chunk.getPos().getStartX() + x, y, chunk.getPos().getStartZ() + z);
                    BlockState state = chunk.getBlockState(pos);
                    // Se omiten aire y plantas sin colisión
                    if (state.isAir() || state.getFluidState().isEmpty() && state.getCollisionShape(world, pos).isEmpty()) continue;
                    int mask = 0;
                    for (int f = 0; f < 6; f++) {
                        next.set(pos, faces[f]);
                        WorldChunk other = world.getChunkManager().getWorldChunk(next.getX() >> 4, next.getZ() >> 4);
                        if (other == null) continue;
                        BlockState n = other.getBlockState(next);
                        if (!n.isOpaque() && n.getBlock() != state.getBlock()) mask |= 1 << f;
                    }
                    if (mask == 0) continue;
                    int id = Registries.BLOCK.getRawId(state.getBlock());
                    out.write(z * 16 + x);
                    out.write((y + 64) >> 8); out.write(y + 64);
                    out.write(id >> 8); out.write(id);
                    out.write(mask);
                }
        return out.toByteArray();
    }

    private static void tick(MinecraftServer server) {
        tickBomb(server);
        Rings.tick(server);
        if (!active) return;
        ServerWorld a = server.getOverworld(), b = server.getWorld(WORLD_B);
        if (b == null) return;
        for (ServerPlayerEntity p : List.copyOf(server.getPlayerManager().getPlayerList())) {
            ServerWorld from = p.getServerWorld();
            if (from != a && from != b) continue;
            ServerWorld to = from == a ? b : a;
            stream(p, from, true);
            stream(p, to, false);
            watch(p, to);
            int px = p.getBlockX(), pz = p.getBlockZ(), limit = limit(from, px, pz);
            if (p.getY() < limit - 8) crossed.remove(p.getUuid());
            if (p.getY() > limit && crossed.add(p.getUuid())) {
                to.getChunk(px >> 4, pz >> 4);
                int ground = to.getTopY(Heightmap.Type.MOTION_BLOCKING, px, pz);
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOW_FALLING, 600));
                p.teleport(to, p.getX(), Math.max(Math.min(limit(to, px, pz), limit) - 4, ground + 3), p.getZ(), p.getYaw(), -p.getPitch());
                p.fallDistance = 0;
                // No se borra nada: solo se refresca poco a poco el mundo que acabas de dejar
                (from == a ? sentA : sentB).remove(p.getUuid());
                (from == a ? seenA : seenB).remove(p.getUuid());
                for (int l = 1; l < 4; l++) sendFar(p, l);
            }
            if (total > 0 && Rings.brake() < 0.9f) {
                collide(p.getServerWorld(), p);
                crush(p.getServerWorld(), p);
            }
        }
        // Los anillos frenan de verdad: la cuenta atrás avanza más despacio o se para
        slow += 1 - Rings.brake();
        boolean step = slow >= 1;
        if (step) slow -= 1;
        if (Rings.brake() > 0)
            server.getPlayerManager().getPlayerList().forEach(p -> packet(p, -3, 0, 0, new byte[0]));
        if (step && left > 0 && --left == 0) {
            // total no se borra: el otro mundo se queda donde ha chocado
            server.getPlayerManager().getPlayerList().forEach(p -> packet(p, -3, 0, 0, new byte[0]));
        }
    }
}
