package incursion;

import net.minecraft.nbt.*;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.zip.InflaterInputStream;

/** Lee la superficie de una carpeta que contiene region/, alrededor de 0,0. */
public final class WorldReader {
    public static byte[] read(Path dir, int radius, int step) throws IOException {
        int per = 16 / step, size = radius * 2 * per;
        ByteBuffer out = ByteBuffer.allocate(size * size * 2);
        for (int cz = -radius; cz < radius; cz++)
            for (int cx = -radius; cx < radius; cx++) {
                NbtCompound chunk = chunk(dir, cx, cz);
                if (chunk == null) continue;
                long[] map = chunk.getCompound("Heightmaps").getLongArray("WORLD_SURFACE");
                if (map.length == 0) continue;
                NbtList sections = chunk.getList("sections", NbtElement.COMPOUND_TYPE);
                for (int z = 0; z < 16; z += step)
                    for (int x = 0; x < 16; x += step) {
                        int column = z * 16 + x;
                        int value = (int) ((map[column / 7] >>> (column % 7 * 9)) & 511);
                        if (value == 0) continue;
                        int y = value - 65;
                        int cell = ((cz + radius) * per + z / step) * size + (cx + radius) * per + x / step;
                        out.putShort(cell * 2, (short) (((y + 64) << 6) | color(sections, x, y, z)));
                    }
            }
        return out.array();
    }

    private static NbtCompound chunk(Path dir, int cx, int cz) throws IOException {
        Path file = dir.resolve("region/r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!Files.exists(file)) return null;
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            if (f.length() < 8192) return null;
            f.seek(4L * ((cx & 31) + (cz & 31) * 32));
            int location = f.readInt();
            if (location == 0) return null;
            f.seek((location >>> 8) * 4096L);
            int length = f.readInt();
            if (f.readByte() != 2 || length <= 1) return null;
            byte[] data = new byte[length - 1];
            f.readFully(data);
            try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
                return NbtIo.readCompound(in);
            }
        }
    }

    private static int color(NbtList sections, int x, int y, int z) {
        for (int i = 0; i < sections.size(); i++) {
            NbtCompound section = sections.getCompound(i);
            if (section.getByte("Y") != (y >> 4)) continue;
            NbtCompound states = section.getCompound("block_states");
            NbtList palette = states.getList("palette", NbtElement.COMPOUND_TYPE);
            if (palette.isEmpty()) break;
            int index = 0;
            long[] data = states.getLongArray("data");
            if (data.length > 0) {
                int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
                int pos = ((y & 15) << 8) | (z << 4) | x;
                index = (int) ((data[pos / (64 / bits)] >>> (pos % (64 / bits) * bits)) & ((1L << bits) - 1));
            }
            Identifier id = Identifier.tryParse(palette.getCompound(index).getString("Name"));
            int c = id == null ? 0 : Registries.BLOCK.get(id).getDefaultMapColor().id;
            return c == 0 ? 11 : c; // 11 = gris piedra
        }
        return 11;
    }
}
