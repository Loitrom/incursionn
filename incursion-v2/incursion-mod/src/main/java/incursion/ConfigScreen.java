package incursion;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public class ConfigScreen extends Screen {
    private static int radius = 4, step = 2;

    public ConfigScreen() { super(Text.literal("Incursion")); }

    @Override protected void init() {
        int x = width / 2 - 100, y = height / 2 - 40;
        addDrawableChild(ButtonWidget.builder(size(), b -> {
            radius = radius % 4 + 1;
            b.setMessage(size());
        }).dimensions(x, y, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(quality(), b -> {
            step = step == 2 ? 1 : 2;
            b.setMessage(quality());
        }).dimensions(x, y + 24, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Aplicar"), b -> {
            ClientPlayNetworking.send(new ConfigPayload(radius, step));
            close();
        }).dimensions(x, y + 56, 200, 20).build());
    }

    private static Text size() { return Text.literal("Tamaño: " + 2 * WorldReader.RADII[radius - 1] + " bloques"); }
    private static Text quality() { return Text.literal("Detalle cercano: " + (step == 2 ? "normal" : "máximo")); }
}
