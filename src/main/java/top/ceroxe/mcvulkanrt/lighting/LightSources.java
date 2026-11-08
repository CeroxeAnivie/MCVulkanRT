package top.ceroxe.mcvulkanrt.lighting;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.multiplayer.ClientLevel;

/** Explicit integration for custom shader-only emitters that expose no native emission data. */
public final class LightSources {
    @FunctionalInterface public interface Provider {
        void capture(ClientLevel level, float partialTick, DynamicLightBuffer target);
    }
    private static final CopyOnWriteArrayList<Registration> PROVIDERS=new CopyOnWriteArrayList<>();
    private static final class Registration implements AutoCloseable {
        final Provider provider;
        Registration(Provider provider) { this.provider=provider; }
        @Override public void close() { PROVIDERS.remove(this); }
    }
    private LightSources() {}
    /** Register once; close the returned registration when the integration unloads. Render-thread callbacks only. */
    public static AutoCloseable register(Provider provider) {
        var registration=new Registration(Objects.requireNonNull(provider));
        PROVIDERS.add(registration);
        return registration;
    }
    static void capture(ClientLevel level,float partialTick,DynamicLightBuffer target) {
        for(var registration:PROVIDERS) registration.provider.capture(level,partialTick,target);
    }
}
