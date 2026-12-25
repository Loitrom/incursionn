package incursion;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record ConfigPayload(int radius, int step) implements CustomPayload {
    public static final Id<ConfigPayload> ID = new Id<>(Identifier.of("incursion", "config"));
    public static final PacketCodec<PacketByteBuf, ConfigPayload> CODEC = PacketCodec.of(
        (p, b) -> { b.writeInt(p.radius); b.writeInt(p.step); },
        b -> new ConfigPayload(b.readInt(), b.readInt()));
    @Override public Id<? extends CustomPayload> getId() { return ID; }
}
