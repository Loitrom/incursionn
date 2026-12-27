package incursion;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.rendering.v1.*;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.texture.*;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.random.Random;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.*;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import java.util.*;

public class IncursionClient implements ClientModInitializer {
    private static SkyPayload sky;
    private static final VertexBuffer[] meshes = new VertexBuffer[4];
    // Índice 0 = mundo A, 1 = mundo B. Se guardan los dos para que cruzar sea inmediato
    private static final List<Map<Long, byte[]>> data = List.of(new HashMap<>(), new HashMap<>());
    private static final List<Map<Long, VertexBuffer>> chunks = List.of(new HashMap<>(), new HashMap<>());
    private static final List<Map<Long, byte[]>> detail = List.of(new HashMap<>(), new HashMap<>());
    private static final List<Set<Long>> dirty = List.of(new LinkedHashSet<>(), new LinkedHashSet<>());
    private static int left, lastMapColor;

    private static float base() {
        float progress = sky != null && sky.total() > 0 ? 1f - (float) left / sky.total() : 0;
        return 430 - 370 * progress * progress;
    }

    @Override public void onInitializeClient() {
        RingsClient.init();
        KeyBinding key = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("Incursion: configurar", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "Incursion"));
        ClientPlayNetworking.registerGlobalReceiver(SkyPayload.ID, (p, ctx) -> {
            sky = p; left = p.left();
            if (p.level() == -1) close();
            else if (p.level() == -2 || p.level() == -4) {
                int w = p.level() == -4 ? 1 : 0, x = p.radius(), z = p.step();
                data.get(w).put(ChunkPos.toLong(x, z), p.cells());
                // También se rehacen los vecinos para cerrar las paredes del borde
                dirty.get(w).add(ChunkPos.toLong(x, z));
                dirty.get(w).add(ChunkPos.toLong(x - 1, z));
                dirty.get(w).add(ChunkPos.toLong(x, z - 1));
            } else if (p.level() == -5 || p.level() == -6) {
                int w = p.level() == -6 ? 1 : 0;
                long k = ChunkPos.toLong(p.radius(), p.step());
                detail.get(w).put(k, p.cells());
                dirty.get(w).add(k);
            } else if (p.level() > 0) build(p);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> c.execute(() -> { sky = null; close(); }));
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            if (left > 0 && !c.isPaused() && !RingsClient.holding()) left--;
            if (c.player != null) update(c.player.getBlockX() >> 4, c.player.getBlockZ() >> 4);
            while (key.wasPressed()) c.setScreen(new ConfigScreen());
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(IncursionClient::render);
    }

    private static void close() {
        for (int l = 0; l < 4; l++) if (meshes[l] != null) { meshes[l].close(); meshes[l] = null; }
        for (int w = 0; w < 2; w++) {
            chunks.get(w).values().forEach(VertexBuffer::close);
            chunks.get(w).clear(); data.get(w).clear(); detail.get(w).clear(); dirty.get(w).clear();
        }
    }

    /** El mundo que se ve en el cielo es el que no estás pisando. */
    private static int skyWorld() {
        var world = MinecraftClient.getInstance().world;
        return world != null && world.getRegistryKey() == IncursionMod.WORLD_B ? 0 : 1;
    }

    private static void update(int cx, int cz) {
        int max = ConfigScreen.distance + 2;
        for (int w = 0; w < 2; w++)
            for (var it = data.get(w).keySet().iterator(); it.hasNext();) {
                long k = it.next();
                if (Math.max(Math.abs(ChunkPos.getPackedX(k) - cx), Math.abs(ChunkPos.getPackedZ(k) - cz)) <= max) continue;
                VertexBuffer old = chunks.get(w).remove(k);
                if (old != null) old.close();
                detail.get(w).remove(k);
                it.remove();
            }
        // Máximo 4 ms por tick construyendo mallas, primero las que se ven
        long end = System.nanoTime() + 4_000_000L;
        for (int w : new int[]{skyWorld(), 1 - skyWorld()})
            for (var it = dirty.get(w).iterator(); it.hasNext() && System.nanoTime() < end;) {
                long k = it.next();
                it.remove();
                if (data.get(w).containsKey(k)) buildChunk(w, k);
            }
    }

    private static int cell(int world, int cx, int cz, int x, int z) {
        if (x > 15) { cx++; x = 0; }
        if (z > 15) { cz++; z = 0; }
        byte[] d = data.get(world).get(ChunkPos.toLong(cx, cz));
        return d == null ? 0 : value(d, z * 16 + x);
    }

    /** Dibuja bloque a bloque, boca abajo, solo las caras a la vista. */
    private static boolean drawDetail(BufferBuilder b, byte[] d, Map<Integer, Look> looks) {
        for (int i = 0; i < d.length; i += 6) {
            int xz = d[i] & 255, h = (((d[i + 1] & 255) << 8) | (d[i + 2] & 255)) - 64;
            Look look = looks.computeIfAbsent(((d[i + 3] & 255) << 8) | (d[i + 4] & 255), IncursionClient::look);
            int mask = d[i + 5];
            float x = xz & 15, z = xz >> 4, y = 63 - h, t = y + 1;
            if ((mask & 1) != 0) quad(b, look.top, look.topColor, 1f, x, y, z, x + 1, y, z, x + 1, y, z + 1, x, y, z + 1);
            if ((mask & 2) != 0) quad(b, look.top, look.topColor, .5f, x, t, z, x + 1, t, z, x + 1, t, z + 1, x, t, z + 1);
            if ((mask & 4) != 0) quad(b, look.side, look.sideColor, .7f, x, y, z, x, y, z + 1, x, t, z + 1, x, t, z);
            if ((mask & 8) != 0) quad(b, look.side, look.sideColor, .7f, x + 1, y, z, x + 1, y, z + 1, x + 1, t, z + 1, x + 1, t, z);
            if ((mask & 16) != 0) quad(b, look.side, look.sideColor, .6f, x, y, z, x + 1, y, z, x + 1, t, z, x, t, z);
            if ((mask & 32) != 0) quad(b, look.side, look.sideColor, .6f, x, y, z + 1, x + 1, y, z + 1, x + 1, t, z + 1, x, t, z + 1);
        }
        return d.length > 0;
    }

    private static void buildChunk(int world, long key) {
        VertexBuffer old = chunks.get(world).remove(key);
        if (old != null) old.close();
        int cx = ChunkPos.getPackedX(key), cz = ChunkPos.getPackedZ(key);
        BufferBuilder b = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_TEXTURE_COLOR);
        Map<Integer, Look> looks = new HashMap<>();
        boolean any = false;
        byte[] full = detail.get(world).get(key);
        if (full != null) any = drawDetail(b, full, looks);
        else for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int v = cell(world, cx, cz, x, z);
                if (v == 0) continue;
                any = true;
                Look look = looks.computeIfAbsent(v & 32767, IncursionClient::look);
                float y = -((v >> 15) - 127);
                quad(b, look.top, look.topColor, 1f, x, y, z, x + 1, y, z, x + 1, y, z + 1, x, y, z + 1);
                for (int axis = 0; axis < 2; axis++) {
                    int o = axis == 0 ? cell(world, cx, cz, x + 1, z) : cell(world, cx, cz, x, z + 1);
                    float y2 = -((o >> 15) - 127);
                    if (o == 0 || y2 == y) continue;
                    int parts = Math.min(24, (int) Math.abs(y2 - y));
                    for (int q = 0; q < parts; q++) {
                        float a0 = y + (y2 - y) * q / parts, a1 = y + (y2 - y) * (q + 1) / parts;
                        if (axis == 0) quad(b, look.side, look.sideColor, .7f, x + 1, a0, z, x + 1, a1, z, x + 1, a1, z + 1, x + 1, a0, z + 1);
                        else quad(b, look.side, look.sideColor, .55f, x, a0, z + 1, x, a1, z + 1, x + 1, a1, z + 1, x + 1, a0, z + 1);
                    }
                }
            }
        if (!any) return;
        VertexBuffer mesh = new VertexBuffer(VertexBuffer.Usage.STATIC);
        mesh.bind();
        mesh.upload(b.end());
        VertexBuffer.unbind();
        chunks.get(world).put(key, mesh);
    }

    // Una malla por nivel, guardada en la tarjeta gráfica
    private static void build(SkyPayload sky) {
        int level = sky.level(), s = sky.step(), n = 2 * sky.radius() / s;
        int hole = level <= 1 ? 0 : WorldReader.RADII[level - 1];
        if (meshes[level] != null) { meshes[level].close(); meshes[level] = null; }
        boolean textured = false;
        byte[] data = sky.cells();
        BufferBuilder b = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS,
            textured ? VertexFormats.POSITION_TEXTURE_COLOR : VertexFormats.POSITION_COLOR);
        Map<Integer, Look> looks = new HashMap<>();
        boolean any = false;
        for (int j = 0; j < n; j++)
            for (int i = 0; i < n; i++) {
                int v = value(data, j * n + i);
                if (v == 0) continue;
                int bx = (i - n / 2) * s, bz = (j - n / 2) * s;
                if (bx >= -hole && bx < hole && bz >= -hole && bz < hole) continue;
                any = true;
                Look look = looks.computeIfAbsent(v & 32767, IncursionClient::look);
                lastMapColor = Registries.BLOCK.get(v & 32767).getDefaultMapColor().color;
                float x = bx, z = bz, y = -((v >> 15) - 127); // boca abajo
                Sprite t = textured ? look.top : null;
                // Con detalle 2 se repite la textura en cada bloque
                int tiles = textured ? s : 1;
                float d = (float) s / tiles;
                for (int u = 0; u < tiles; u++)
                    for (int w = 0; w < tiles; w++) {
                        float x0 = x + u * d, z0 = z + w * d;
                        quad(b, t, look.topColor, 1f, x0, y, z0, x0 + d, y, z0, x0 + d, y, z0 + d, x0, y, z0 + d);
                    }
                Sprite side = textured ? look.side : null;
                for (int axis = 0; axis < 2; axis++) {
                    if (axis == 0 ? i + 1 >= n : j + 1 >= n) continue;
                    int o = value(data, axis == 0 ? j * n + i + 1 : (j + 1) * n + i);
                    float y2 = -((o >> 15) - 127);
                    if (o == 0 || y2 == y) continue;
                    // Las paredes texturizadas se trocean bloque a bloque (máximo 24 trozos)
                    int parts = textured ? Math.min(24, (int) Math.abs(y2 - y)) : 1;
                    for (int q = 0; q < parts; q++) {
                        float a0 = y + (y2 - y) * q / parts, a1 = y + (y2 - y) * (q + 1) / parts;
                        if (axis == 0) quad(b, side, look.sideColor, .7f, x + s, a0, z, x + s, a1, z, x + s, a1, z + s, x + s, a0, z + s);
                        else quad(b, side, look.sideColor, .55f, x, a0, z + s, x, a1, z + s, x + s, a1, z + s, x + s, a0, z + s);
                    }
                }
            }
        if (!any) return;
        VertexBuffer mesh = meshes[level] = new VertexBuffer(VertexBuffer.Usage.STATIC);
        mesh.bind();
        mesh.upload(b.end());
        VertexBuffer.unbind();
    }

    private record Look(Sprite top, Sprite side, int topColor, int sideColor) {}

    private static int value(byte[] d, int cell) {
        int k = cell * 3;
        return ((d[k] & 255) << 16) | ((d[k + 1] & 255) << 8) | (d[k + 2] & 255);
    }

    /** Textura y tinte reales del bloque; el color de mapa se usa a lo lejos. */
    private static Look look(int id) {
        MinecraftClient mc = MinecraftClient.getInstance();
        BlockState state = Registries.BLOCK.get(id).getDefaultState();
        BakedModel model = mc.getBlockRenderManager().getModel(state);
        Sprite[] sprite = new Sprite[2];
        int[] color = new int[2];
        Direction[] faces = {Direction.UP, Direction.NORTH};
        for (int f = 0; f < 2; f++) {
            var quads = model.getQuads(state, faces[f], Random.create(0));
            sprite[f] = quads.isEmpty() ? model.getParticleSprite() : quads.get(0).getSprite();
            color[f] = !quads.isEmpty() && quads.get(0).hasColor()
                ? mc.getBlockColors().getColor(state, null, null, quads.get(0).getColorIndex()) : 0xFFFFFF;
        }
        if (state.isOf(Blocks.WATER)) color[0] = color[1] = 0x3F76E4;
        return new Look(sprite[0], sprite[1], color[0], color[1]);
    }

    private static void quad(BufferBuilder b, Sprite t, int c, float shade, float... v) {
        if (t == null) c = lastMapColor;
        int r = (int) ((c >> 16 & 255) * shade), g = (int) ((c >> 8 & 255) * shade), bl = (int) ((c & 255) * shade);
        for (int i = 0; i < 4; i++) {
            var vertex = b.vertex(v[i * 3], v[i * 3 + 1], v[i * 3 + 2]);
            if (t != null) vertex.texture(i == 1 || i == 2 ? t.getMaxU() : t.getMinU(), i > 1 ? t.getMaxV() : t.getMinV());
            vertex.color(r, g, bl, 255);
        }
    }

    private static void render(WorldRenderContext context) {
        if (sky == null) return;
        Vec3d cam = context.camera().getPos();
        float base = base();
        Matrix4f camera = new Matrix4f(RenderSystem.getModelViewMatrix())
            .mul(context.matrixStack().peek().getPositionMatrix());
        float near = 0.05f, farPlane = 20000f;
        Matrix4f projection = new Matrix4f(context.projectionMatrix());
        projection.m22(-(farPlane + near) / (farPlane - near)).m32(-2 * farPlane * near / (farPlane - near));
        RenderSystem.enableDepthTest();
        RenderSystem.disableCull();
        // Fondo lejano, un poco más alto para que no tape los chunks con textura
        Matrix4f view = new Matrix4f(camera).translate((float) -cam.x, (float) (base + 12 - cam.y), (float) -cam.z);
        for (VertexBuffer mesh : meshes) {
            if (mesh == null) continue;
            mesh.bind();
            mesh.draw(view, projection, GameRenderer.getPositionColorProgram());
        }
        RenderSystem.setShaderTexture(0, SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE);
        for (var entry : chunks.get(skyWorld()).entrySet()) {
            double x = ChunkPos.getPackedX(entry.getKey()) * 16 - cam.x, z = ChunkPos.getPackedZ(entry.getKey()) * 16 - cam.z;
            // Lo que queda fuera de la pantalla no se dibuja
            double wx = x + cam.x, wz = z + cam.z;
            if (context.frustum() != null
                    && !context.frustum().isVisible(new Box(wx, base - 260, wz, wx + 16, base + 130, wz + 16))) continue;
            view.set(camera).translate((float) x, (float) (base - cam.y), (float) z);
            entry.getValue().bind();
            entry.getValue().draw(view, projection, GameRenderer.getPositionTexColorProgram());
        }
        VertexBuffer.unbind();
        RenderSystem.enableCull();
    }
}
