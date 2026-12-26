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
    /** Radio en bloques de cada nivel de detalle: cerca, media y lejos. */
    public static final int[] RADII = {256, 768, 2048, 5120};

    public static int step(int level, int near) { return level == 0 ? near : level == 1 ? 4 : level == 2 ? 16 : 32; }

    public static byte[] read(Path dir, int radius, int step) {
        int stride = Math.max(1, step / 16), per = 16 * stride / step, inc = Math.min(step, 16);
        int size = 2 * radius / step, half = radius / 16;
        ByteBuffer out = ByteBuffer.allocate(size * size * 3);
        for (int cz = -half; cz < half; cz += stride)
            for (int cx = -half; cx < half; cx += stride) {
                try {
                    NbtCompound chunk = chunk(dir, cx, cz);
                    if (chunk == null) continue;
                    long[] map = chunk.getCompound("Heightmaps").getLongArray("MOTION_BLOCKING");
                    if (map.length == 0) continue;
                    NbtList sections = chunk.getList("sections", NbtElement.COMPOUND_TYPE);
                    for (int z = 0; z < 16; z += inc)
                        for (int x = 0; x < 16; x += inc) {
                            int column = z * 16 + x;
                            int value = (int) ((map[column / 7] >>> (column % 7 * 9)) & 511);
                            if (value == 0) continue;
                            int y = value - 65;
                            int cell = ((cz + half) / stride * per + z / inc) * size + (cx + half) / stride * per + x / inc;
                            int v = ((y + 64) << 15) | block(sections, x, y, z);
                            out.put(cell * 3, (byte) (v >> 16)).put(cell * 3 + 1, (byte) (v >> 8)).put(cell * 3 + 2, (byte) v);
                        }
                } catch (Exception e) {
                    // chunk dañado o a medio guardar: se deja vacío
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

    private static int block(NbtList sections, int x, int y, int z) {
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
            int raw = id == null ? 0 : Registries.BLOCK.getRawId(Registries.BLOCK.get(id));
            return raw == 0 ? 1 : raw; // 1 = piedra
        }
        return 1;
    }
}
