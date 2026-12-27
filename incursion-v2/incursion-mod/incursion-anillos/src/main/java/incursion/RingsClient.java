package incursion;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.rendering.v1.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.*;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.feature.*;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;

public final class RingsClient {
    private static Rings.Anchor anchor;
    private static float age;

    public static boolean holding() { return anchor != null && anchor.on(); }

    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(Rings.Anchor.ID, (a, ctx) -> anchor = a);
        ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> { anchor = null; age = 0; });
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            if (anchor == null || c.isPaused()) return;
            // Al soltar, la animación se recorre hacia atrás y los anillos regresan
            age = anchor.on() ? age + 1 : Math.min(age, 140) - 3;
            if (age <= 0) { age = 0; if (!anchor.on()) anchor = null; }
        });
        for (var item : new net.minecraft.item.Item[]{Rings.RIGHT, Rings.LEFT})
            BuiltinItemRendererRegistry.INSTANCE.register(item, (stack, mode, matrices, consumers, light, overlay) -> {
                // En tercera persona los dibuja ArmRings sobre el brazo
                if (mode.name().startsWith("THIRD_PERSON")) return;
                matrices.push();
                matrices.translate(0.5, 0.5, 0.5);
                bracelet(matrices, consumers, 0, -0.26f, 0.13f, 0.28f);
                matrices.pop();
            });
        LivingEntityFeatureRendererRegistrationCallback.EVENT.register((type, renderer, helper, context) -> {
            if (renderer instanceof PlayerEntityRenderer player) helper.register(new ArmRings(player));
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(RingsClient::render);
    }

    /** Cinco anillos dorados alineados en el eje Y. */
    private static void bracelet(MatrixStack matrices, VertexConsumerProvider consumers,
                                 float x, float y, float gap, float radius) {
        Matrix4f m = matrices.peek().getPositionMatrix();
        for (int pass = 0; pass < 2; pass++) {
            VertexConsumer out = consumers.getBuffer(pass == 0 ? RenderLayer.getDebugQuads() : RenderLayer.getLightning());
            for (int i = 0; i < 5; i++) {
                Vector3f c = new Vector3f(x, y + i * gap, 0);
                Vector3f u = new Vector3f(radius, 0, 0), v = new Vector3f(0, 0, radius);
                if (pass == 0) ring(out, m, c, u, v, radius * 0.13f, 0xD9A520, 1f, -1);
                else ring(out, m, c, u, v, radius * 0.05f, 0xFFF2A0, 0.8f, -1);
            }
        }
    }

    private static class ArmRings extends FeatureRenderer<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {
        ArmRings(FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> ctx) {
            super(ctx);
        }

        @Override public void render(MatrixStack matrices, VertexConsumerProvider consumers, int light,
                AbstractClientPlayerEntity player, float limbAngle, float limbDistance, float tickDelta,
                float animationProgress, float headYaw, float headPitch) {
            if (holding() && age > 10 && player.getUuid().equals(anchor.owner())) return;
            for (Hand hand : Hand.values()) {
                var item = player.getStackInHand(hand).getItem();
                if (item != Rings.RIGHT && item != Rings.LEFT) continue;
                Arm arm = hand == Hand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
                matrices.push();
                (arm == Arm.RIGHT ? getContextModel().rightArm : getContextModel().leftArm).rotate(matrices);
                bracelet(matrices, consumers, (arm == Arm.RIGHT ? -1 : 1) / 16f, 0.2f, 0.09f, 0.19f);
                matrices.pop();
            }
        }
    }

    /** Elipse centrada en c con semiejes u y v. comet >= 0 añade una estela que gira. */
    private static void ring(VertexConsumer out, Matrix4f m, Vector3f c, Vector3f u, Vector3f v,
                             float width, int color, float alpha, float comet) {
        Vector3f normal = new Vector3f(u).cross(v);
        if (normal.lengthSquared() < 1e-8f) return;
        normal.normalize(width);
        int segments = 48, r = color >> 16 & 255, g = color >> 8 & 255, b = color & 255;
        for (int k = 0; k < segments; k++) {
            float t0 = (float) (Math.PI * 2 * k / segments), t1 = (float) (Math.PI * 2 * (k + 1) / segments);
            Vector3f d0 = new Vector3f(u).mul((float) Math.cos(t0)).add(new Vector3f(v).mul((float) Math.sin(t0)));
            Vector3f d1 = new Vector3f(u).mul((float) Math.cos(t1)).add(new Vector3f(v).mul((float) Math.sin(t1)));
            float glow = 1;
            if (comet >= 0) {
                float f = (float) k / segments * 2 - comet;
                f -= (float) Math.floor(f);
                glow = 0.3f + 0.7f * f * f * f;
            }
            int a = (int) (255 * Math.max(0, Math.min(1, alpha * glow)));
            Vector3f p0 = new Vector3f(c).add(d0), p1 = new Vector3f(c).add(d1);
            Vector3f w0 = new Vector3f(d0).normalize(width), w1 = new Vector3f(d1).normalize(width);
            // Dos cintas cruzadas para que se vea desde cualquier ángulo
            quad(out, m, p0, p1, normal, normal, r, g, b, a);
            quad(out, m, p0, p1, w0, w1, r, g, b, a);
        }
    }

    private static void quad(VertexConsumer out, Matrix4f m, Vector3f p0, Vector3f p1, Vector3f w0, Vector3f w1,
                             int r, int g, int b, int a) {
        out.vertex(m, p0.x - w0.x, p0.y - w0.y, p0.z - w0.z).color(r, g, b, a);
        out.vertex(m, p1.x - w1.x, p1.y - w1.y, p1.z - w1.z).color(r, g, b, a);
        out.vertex(m, p1.x + w1.x, p1.y + w1.y, p1.z + w1.z).color(r, g, b, a);
        out.vertex(m, p0.x + w0.x, p0.y + w0.y, p0.z + w0.z).color(r, g, b, a);
    }

    private static float smooth(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private static void render(WorldRenderContext context) {
        if (anchor == null || age <= 0) return;
        float time = context.world().getTime() % 24000 + context.tickCounter().getTickDelta(false);
        Vec3d cam = context.camera().getPos();
        var owner = context.world().getPlayerByUuid(anchor.owner());
        float gap = (float) (anchor.sky() - anchor.ground());
        float size = Math.max(12, Math.min(150, gap / 2));
        // Coordenadas relativas a la cámara
        Vector3f center = new Vector3f((float) (anchor.x() - cam.x),
            (float) (anchor.ground() + gap / 2 - cam.y), (float) (anchor.z() - cam.z));
        Vector3f origin = owner == null ? new Vector3f(center)
            : new Vector3f((float) (owner.getX() - cam.x), (float) (owner.getY() + 1 - cam.y), (float) (owner.getZ() - cam.z));
        float unstable = 1 - Math.min(1, anchor.energy() / 0.25f);

        var matrices = context.matrixStack();
        matrices.push();
        Matrix4f m = matrices.peek().getPositionMatrix();
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(770, 1); // suma de luz
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorProgram);
        BufferBuilder out = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);

        float sync = smooth((age - 70) / 30), upright = smooth((age - 105) / 35);
        for (int i = 0; i < 10; i++) {
            float angle = (float) (i * Math.PI / 5);
            // 1) salen de los brazos y giran alrededor del jugador
            float around = angle + age * 0.15f, out1 = 2.5f * smooth(age / 30);
            Vector3f c = new Vector3f(origin).add((float) Math.cos(around) * out1, 0, (float) Math.sin(around) * out1);
            // 2) viajan hasta la incursión mientras crecen
            float travel = smooth((age - 30 - i * 1.5f) / 35);
            float a = angle + time * 0.012f;
            Vector3f dir = new Vector3f((float) Math.cos(a), 0, (float) Math.sin(a));
            Vector3f target = new Vector3f(center).add(dir.x * size * 0.5f, (i % 3 - 1) * size * 0.1f, dir.z * size * 0.5f);
            c.lerp(target, travel);
            float radius = 0.4f + (size * 0.55f - 0.4f) * travel;
            // 3) órbitas entrelazadas en planos inclinados
            float tilt = (i % 2 == 0 ? 1 : -1) * (0.15f + 0.1f * (i % 3)) * sync;
            float spin = angle * sync;
            Vector3f u = new Vector3f((float) Math.cos(spin), 0, (float) Math.sin(spin)).mul(radius);
            Vector3f v = new Vector3f((float) (-Math.sin(spin) * Math.cos(tilt)), (float) Math.sin(tilt),
                (float) (Math.cos(spin) * Math.cos(tilt))).mul(radius);
            // 4) se ponen en vertical, perpendiculares a los dos mundos
            c.lerp(new Vector3f(center).add(dir.x * size * 0.5f, 0, dir.z * size * 0.5f), upright);
            u.lerp(new Vector3f(dir).mul(size * 0.5f), upright);
            v.lerp(new Vector3f(0, gap / 2, 0), upright);
            c.y += (float) Math.sin(time * 1.3f + i * 2) * size * 0.06f * unstable * travel;

            int color = i % 2 == 0 ? 0xFFB020 : 0x30D8FF;
            float width = 0.03f + radius * 0.012f, comet = time * 0.02f * (i % 2 == 0 ? 1 : -1) + i * 0.1f;
            float flicker = 1 - unstable * 0.5f * (float) Math.abs(Math.sin(time * 0.9f + i));
            ring(out, m, c, u, v, width, color, flicker, comet);
            ring(out, m, c, u, v, width * 4, color, 0.18f * flicker, comet);
        }
        float braking = smooth((age - 140) / 40);
        if (braking > 0) {
            // Columna central que late y onda de choque inicial
            float pulse = 1 + 0.3f * (float) Math.sin(time * 0.3f);
            for (int layer = 1; layer <= 3; layer++) {
                Vector3f w = new Vector3f(size * 0.015f * layer * layer * pulse * braking, 0, 0);
                Vector3f z = new Vector3f(0, 0, w.x);
                Vector3f low = new Vector3f(center).sub(0, gap / 2, 0), high = new Vector3f(center).add(0, gap / 2, 0);
                int a = (int) (150 * braking / layer);
                quad(out, m, low, high, w, w, 255, 240, 200, a);
                quad(out, m, low, high, z, z, 190, 240, 255, a);
            }
            float wave = (age - 140) / 30;
            if (wave < 1) ring(out, m, center, new Vector3f(size * 2 * wave, 0, 0), new Vector3f(0, 0, size * 2 * wave),
                size * 0.08f, 0xFFFFFF, 1 - wave, -1);
        }
        BufferRenderer.drawWithGlobalProgram(out.end());
        matrices.pop();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }
}
