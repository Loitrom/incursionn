package incursion;

import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.*;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.registry.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.*;
import net.minecraft.text.Text;
import net.minecraft.util.*;
import net.minecraft.world.*;
import java.util.*;

/** Los diez anillos y el anclaje de incursión (lógica del servidor). */
public final class Rings {
    public static final Item RIGHT = new RingItem(), LEFT = new RingItem();
    public static int maxEnergy = 60 * 20;
    private static final int DEPLOY = 140; // ticks hasta que los anillos empiezan a frenar
    private static final Map<UUID, Integer> energy = new HashMap<>();
    private static UUID owner;
    private static int age;
    private static float brake;
    private static Anchor last;

    public record Anchor(boolean on, UUID owner, double x, double ground, double sky, double z, float energy)
            implements CustomPayload {
        public static final Id<Anchor> ID = new Id<>(Identifier.of("incursion", "anclaje"));
        public static final PacketCodec<PacketByteBuf, Anchor> CODEC = PacketCodec.of(
            (a, b) -> { b.writeBoolean(a.on); b.writeUuid(a.owner); b.writeDouble(a.x); b.writeDouble(a.ground);
                b.writeDouble(a.sky); b.writeDouble(a.z); b.writeFloat(a.energy); },
            b -> new Anchor(b.readBoolean(), b.readUuid(), b.readDouble(), b.readDouble(), b.readDouble(),
                b.readDouble(), b.readFloat()));
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }

    private static class RingItem extends Item {
        RingItem() { super(new Item.Settings().maxCount(1).fireproof().rarity(Rarity.EPIC)); }
        @Override public UseAction getUseAction(ItemStack stack) { return UseAction.BOW; }
        @Override public int getMaxUseTime(ItemStack stack, LivingEntity user) { return 72000; }
        @Override public TypedActionResult<ItemStack> use(World world, PlayerEntity user, Hand hand) {
            ItemStack stack = user.getStackInHand(hand);
            if (!pair(user)) {
                if (!world.isClient) user.sendMessage(Text.literal("Necesitas un brazalete en cada mano"), true);
                return TypedActionResult.fail(stack);
            }
            user.setCurrentHand(hand);
            return TypedActionResult.consume(stack);
        }
    }

    private static boolean pair(PlayerEntity p) {
        Item a = p.getMainHandStack().getItem(), b = p.getOffHandStack().getItem();
        return a == RIGHT && b == LEFT || a == LEFT && b == RIGHT;
    }

    public static float brake() { return brake; }

    public static void reset() { energy.clear(); owner = null; age = 0; brake = 0; last = null; }

    public static void init() {
        Registry.register(Registries.ITEM, Identifier.of("incursion", "anillos_derecha"), RIGHT);
        Registry.register(Registries.ITEM, Identifier.of("incursion", "anillos_izquierda"), LEFT);
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(e -> { e.add(RIGHT); e.add(LEFT); });
        PayloadTypeRegistry.playS2C().register(Anchor.ID, Anchor.CODEC);
    }

    private static boolean holding(ServerPlayerEntity p) {
        boolean approaching = IncursionMod.active && IncursionMod.total > 0 && IncursionMod.left > 0;
        return approaching && p.isAlive() && p.isUsingItem() && pair(p)
            && (p.getActiveItem().getItem() == RIGHT || p.getActiveItem().getItem() == LEFT)
            && energy.getOrDefault(p.getUuid(), maxEnergy) > 0;
    }

    public static void tick(MinecraftServer server) {
        ServerPlayerEntity p = owner == null ? null : server.getPlayerManager().getPlayer(owner);
        if (p != null && !holding(p)) p = null;
        if (p == null && owner != null) end(server);
        for (ServerPlayerEntity other : server.getPlayerManager().getPlayerList()) {
            UUID id = other.getUuid();
            int e = energy.getOrDefault(id, maxEnergy);
            if (!id.equals(owner) && server.getTicks() % 4 == 0) energy.put(id, Math.min(maxEnergy, e + 1));
            // Para empezar hace falta al menos un 20 % de energía
            if (owner == null && holding(other) && e > maxEnergy / 5) {
                owner = id;
                p = other;
                age = 0;
                sound(other, SoundEvents.BLOCK_BEACON_ACTIVATE);
            }
        }
        if (p == null) return;
        age++;
        int e = energy.getOrDefault(owner, maxEnergy);
        if (age > DEPLOY) energy.put(owner, --e);
        float charge = (float) e / maxEnergy;
        // Sube poco a poco al llegar y se debilita cuando queda menos del 25 %
        brake = Math.max(0, Math.min(1, (age - DEPLOY) / 60f)) * Math.min(1, charge / 0.25f);

        ServerWorldData data = ServerWorldData.of(p);
        last = new Anchor(true, owner, p.getX(), data.ground, data.sky, p.getZ(), charge);
        broadcast(server, last);
        if (age % 10 == 0) {
            String state = age <= DEPLOY ? "§eDesplegando anillos"
                : charge < 0.25f ? "§c¡SOBRECARGA! La incursión se reanuda" : "§bIncursión estabilizada";
            p.sendMessage(Text.literal(state + " §f| Energía " + Math.round(charge * 100) + " % (" + e / 20 + " s)"), true);
        }
        if (e <= 0) p.stopUsingItem();
    }

    private record ServerWorldData(double ground, double sky) {
        static ServerWorldData of(ServerPlayerEntity p) {
            var world = p.getServerWorld();
            int x = p.getBlockX(), z = p.getBlockZ();
            double ground = world.getTopY(Heightmap.Type.MOTION_BLOCKING, x, z);
            return new ServerWorldData(ground, Math.max(ground + 24, IncursionMod.skyHeight(world, x, z)));
        }
    }

    private static void end(MinecraftServer server) {
        ServerPlayerEntity p = server.getPlayerManager().getPlayer(owner);
        if (p != null) sound(p, SoundEvents.BLOCK_BEACON_DEACTIVATE);
        if (last != null) broadcast(server, new Anchor(false, owner, last.x, last.ground, last.sky, last.z, last.energy));
        owner = null;
        brake = 0;
    }

    private static void sound(ServerPlayerEntity p, SoundEvent sound) {
        p.getServerWorld().playSound(null, p.getBlockPos(), sound, SoundCategory.PLAYERS, 3f, 0.7f);
    }

    private static void broadcast(MinecraftServer server, Anchor anchor) {
        server.getPlayerManager().getPlayerList().forEach(p -> ServerPlayNetworking.send(p, anchor));
    }
}
