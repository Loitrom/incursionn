package incursion;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public class ConfigScreen extends Screen {
    static int distance = 12;
    private static boolean far = false;

    public ConfigScreen() { super(Text.literal("Incursion")); }

    @Override protected void init() {
        int x = width / 2 - 100, y = height / 2 - 40;
        addDrawableChild(ButtonWidget.builder(distanceText(), b -> {
            distance = distance >= 32 ? 4 : distance + 4;
            b.setMessage(distanceText());
        }).dimensions(x, y, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(farText(), b -> {
            far = !far;
            b.setMessage(farText());
        }).dimensions(x, y + 24, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Aplicar"), b -> {
            ClientPlayNetworking.send(new ConfigPayload(distance, far ? 1 : 0));
            close();
        }).dimensions(x, y + 56, 200, 20).build());
    }

    private static Text distanceText() { return Text.literal("Distancia del cielo: " + distance + " chunks"); }
    private static Text farText() { return Text.literal("Fondo lejano: " + (far ? "sí" : "no")); }
}
