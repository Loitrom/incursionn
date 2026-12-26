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
    private static int left, lastMapColor;

    @Override public void onInitializeClient() {
        KeyBinding key = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("Incursion: configurar", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "Incursion"));
        ClientPlayNetworking.registerGlobalReceiver(SkyPayload.ID, (p, ctx) -> {
            sky = p; left = p.left(); if (p.level() == 0) close(); build(p);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> c.execute(() -> { sky = null; close(); }));
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            if (left > 0 && !c.isPaused()) left--;
            while (key.wasPressed()) c.setScreen(new ConfigScreen());
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(IncursionClient::render);
    }

    private static void close() {
        for (int l = 0; l < 4; l++) if (meshes[l] != null) { meshes[l].close(); meshes[l] = null; }
    }

    // Una malla por nivel, guardada en la tarjeta gráfica
    private static void build(SkyPayload sky) {
        int level = sky.level(), s = sky.step(), n = 2 * sky.radius() / s;
        int hole = level == 0 ? 0 : WorldReader.RADII[level - 1];
        if (meshes[level] != null) { meshes[level].close(); meshes[level] = null; }
        boolean textured = level == 0;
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
        float progress = sky.total() > 0 ? 1f - (float) left / sky.total() : 0;
        float base = 430 - 250 * progress * progress;
        var matrices = context.matrixStack();
        matrices.push();
        matrices.translate(-cam.x, base - cam.y, -cam.z);
        Matrix4f view = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(matrices.peek().getPositionMatrix());
        matrices.pop();
        RenderSystem.enableDepthTest();
        RenderSystem.disableCull();
        // Misma proyección, pero con el plano lejano a 20000 bloques para que no se corte
        float near = 0.05f, far = 20000f;
        Matrix4f projection = new Matrix4f(context.projectionMatrix());
        projection.m22(-(far + near) / (far - near)).m32(-2 * far * near / (far - near));
        RenderSystem.setShaderTexture(0, SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE);
        for (int l = 0; l < meshes.length; l++) {
            if (meshes[l] == null) continue;
            meshes[l].bind();
            meshes[l].draw(view, projection, l == 0 ? GameRenderer.getPositionTexColorProgram()
                : GameRenderer.getPositionColorProgram());
        }
        VertexBuffer.unbind();
        RenderSystem.enableCull();
    }
}
