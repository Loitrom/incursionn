package incursion;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.rendering.v1.*;
import net.minecraft.block.MapColor;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.*;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import java.nio.ByteBuffer;

public class IncursionClient implements ClientModInitializer {
    private static SkyPayload sky;
    private static VertexBuffer mesh;
    private static int left;

    @Override public void onInitializeClient() {
        KeyBinding key = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("Incursion: configurar", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "Incursion"));
        ClientPlayNetworking.registerGlobalReceiver(SkyPayload.ID, (p, ctx) -> {
            sky = p; left = p.left(); build();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> c.execute(() -> { sky = null; close(); }));
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            if (left > 0 && !c.isPaused()) left--;
            while (key.wasPressed()) c.setScreen(new ConfigScreen());
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(IncursionClient::render);
    }

    private static void close() { if (mesh != null) { mesh.close(); mesh = null; } }

    // La malla se construye una sola vez y se guarda en la tarjeta gráfica
    private static void build() {
        close();
        int n = sky.size(), s = sky.step();
        ByteBuffer cells = ByteBuffer.wrap(sky.cells());
        BufferBuilder b = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
        boolean any = false;
        for (int j = 0; j < n; j++)
            for (int i = 0; i < n; i++) {
                int v = cells.getShort((j * n + i) * 2) & 0xFFFF;
                if (v == 0) continue;
                any = true;
                int c = MapColor.get(v & 63).color;
                float x = (i - n / 2) * s, z = (j - n / 2) * s, y = -((v >> 6) - 127); // boca abajo
                quad(b, c, 1f, x, y, z, x + s, y, z, x + s, y, z + s, x, y, z + s);
                if (i + 1 < n) {
                    int w = cells.getShort((j * n + i + 1) * 2) & 0xFFFF;
                    float y2 = -((w >> 6) - 127);
                    if (w != 0 && y2 != y) quad(b, c, .7f, x + s, y, z, x + s, y2, z, x + s, y2, z + s, x + s, y, z + s);
                }
                if (j + 1 < n) {
                    int w = cells.getShort(((j + 1) * n + i) * 2) & 0xFFFF;
                    float y2 = -((w >> 6) - 127);
                    if (w != 0 && y2 != y) quad(b, c, .55f, x, y, z + s, x, y2, z + s, x + s, y2, z + s, x + s, y, z + s);
                }
            }
        if (!any) return;
        mesh = new VertexBuffer(VertexBuffer.Usage.STATIC);
        mesh.bind();
        mesh.upload(b.end());
        VertexBuffer.unbind();
    }

    private static void quad(BufferBuilder b, int c, float shade, float... v) {
        int r = (int) ((c >> 16 & 255) * shade), g = (int) ((c >> 8 & 255) * shade), bl = (int) ((c & 255) * shade);
        for (int i = 0; i < 12; i += 3) b.vertex(v[i], v[i + 1], v[i + 2]).color(r, g, bl, 255);
    }

    private static void render(WorldRenderContext context) {
        if (mesh == null || sky == null) return;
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
        mesh.bind();
        mesh.draw(view, context.projectionMatrix(), GameRenderer.getPositionColorProgram());
        VertexBuffer.unbind();
        RenderSystem.enableCull();
    }
}
