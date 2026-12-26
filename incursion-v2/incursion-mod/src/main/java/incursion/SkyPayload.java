package incursion;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Cada celda: (altura+64)<<6 | colorDeMapa. 0 = vacío. */
public record SkyPayload(int total, int left, int level, int radius, int step, byte[] cells) implements CustomPayload {
    public static final Id<SkyPayload> ID = new Id<>(Identifier.of("incursion", "sky"));
    public static final PacketCodec<PacketByteBuf, SkyPayload> CODEC = PacketCodec.of(
        (p, b) -> { b.writeInt(p.total); b.writeInt(p.left); b.writeInt(p.level); b.writeInt(p.radius); b.writeInt(p.step); b.writeByteArray(p.cells); },
        b -> new SkyPayload(b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readByteArray()));
    @Override public Id<? extends CustomPayload> getId() { return ID; }
}
