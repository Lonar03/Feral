package pool.party.feral.script.model;

import java.awt.image.BufferedImage;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.script.ScriptDefaults;
import pool.party.feral.utility.NetworkUtils;

public class Image {
    private static final Map<String, BufferedImage> imageCache = new HashMap<>();
    private static final Map<String, List<WeakReference<Image>>> pending = new HashMap<>();
    private static final ReferenceQueue<Image> collected = new ReferenceQueue<>();
    private static final Map<Reference<? extends Image>, Integer> textures = new HashMap<>();

    static {
        ForgeEvents.MinecraftForge.EVENT_BUS.register(new Cleanup());
    }

    public String url;
    public volatile BufferedImage bufferedImage;
    public int height;
    public int width;
    public int textureId = -1;
    public boolean cached;

    public Image(String url, boolean cached) {
        this.url = url;
        this.cached = cached;
        if (!cached) {
            ScriptDefaults.client.async(() -> setImage(NetworkUtils.getImageFromURL(url)));
            return;
        }

        List<WeakReference<Image>> waiters;
        synchronized (imageCache) {
            BufferedImage cachedImage = imageCache.get(url);
            if (cachedImage != null) {
                setImage(cachedImage);
                return;
            }
            waiters = pending.computeIfAbsent(url, ignored -> new ArrayList<>());
            waiters.add(new WeakReference<>(this));
            if (waiters.size() > 1) return;
        }
        ScriptDefaults.client.async(() -> {
            BufferedImage result = null;
            try {
                result = NetworkUtils.getImageFromURL(url);
            } finally {
                synchronized (imageCache) {
                    // A reload can start another request for the same URL.
                    if (pending.remove(url, waiters) && result != null) imageCache.put(url, result);
                }
                for (WeakReference<Image> reference : waiters) {
                    Image image = reference.get();
                    if (image != null) image.setImage(result);
                }
            }
        });
    }

    private void setImage(BufferedImage image) {
        if (image != null) {
            this.height = image.getHeight();
            this.width = image.getWidth();
            this.bufferedImage = image;
        }
    }

    public float[] getDimensions() {
        int scaleFactor = new Window(Minecraft.getInstance()).getScale();
        return new float[] {this.width / scaleFactor, this.height / scaleFactor};
    }

    public boolean isLoaded() {
        return this.bufferedImage != null;
    }

    public static void clearCache() {
        synchronized (imageCache) {
            imageCache.clear();
            pending.clear();
        }
    }

    // Called on the render thread after upload. The reference does not keep the script image alive.
    public void trackTexture(int id) {
        this.textureId = id;
        textures.put(new WeakReference<>(this, collected), id);
    }

    public static final class Cleanup {
        @ForgeEvents.SubscribeEvent
        public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
            if (event.phase != ForgeEvents.TickEvent.Phase.END) return;
            Reference<? extends Image> reference;
            while ((reference = collected.poll()) != null) {
                GlStateManager.deleteTextures(textures.remove(reference));
            }
        }
    }

    @Override
    public String toString() {
        return "Image(" + this.height + "," + this.width + "," + this.url + ")";
    }
}
