
package com.danil.intro;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.sounds.SoundSource;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class IntroScreen extends Screen {

    private static final int GIF_WIDTH = 1920;
    private static final int GIF_HEIGHT = 1080;

    private static final String[] GIF_FILES = {
            "intro1.gif",
            "intro2.gif",
            "intro3.gif",
            "intro4.gif",
            "intro5.gif",
            "intro6.gif",
            "intro7.gif",
            "intro8.gif"
    };

    private final int[] pixelBuffer =
            new int[GIF_WIDTH * GIF_HEIGHT];

    private final ExecutorService gifLoader =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(
                        runnable,
                        "IntroAnim-GIF-Loader"
                );
                thread.setDaemon(true);
                return thread;
            });

    private int preparedGifIndex = 0;

    private List<PreparedGif> preparedGifs;

    private GifSequence gif;

    private DynamicTexture dynamicTexture;

    private ResourceLocation textureLocation;

    private CompletableFuture<List<PreparedGif>> loadingFuture;

    private long nextFrameTime = 0;

    private boolean finished = false;
    private boolean initialized = false;
    private boolean playbackStarted = false;

    private volatile boolean disposed = false;

    public IntroScreen() {
        super(Component.empty());
    }

    @Override
    protected void init() {
        super.init();

        if (initialized || finished) {
            return;
        }

        initialized = true;

        try {
            textureLocation = new ResourceLocation(
                    IntroAnimMod.MODID,
                    "intro_frame"
            );

            NativeImage image = new NativeImage(
                    GIF_WIDTH,
                    GIF_HEIGHT,
                    false
            );

            dynamicTexture = new DynamicTexture(image);
            dynamicTexture.setFilter(true, false);

            Minecraft.getInstance()
                    .getTextureManager()
                    .register(textureLocation, dynamicTexture);

            // Все восемь GIF готовятся в фоне.
            // Музыка запустится только после подготовки первого кадра
            // и установки его на экран.
            stopMinecraftMusic();
            loadingFuture = CompletableFuture.supplyAsync(
                    this::loadAllGifs,
                    gifLoader
            );

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    private void stopMinecraftMusic() {
        Minecraft mc = Minecraft.getInstance();

        mc.getMusicManager().stopPlaying();

        mc.getSoundManager().stop(
                null,
                SoundSource.MUSIC
        );
    }

    @Override
    public void tick() {
        super.tick();

        if (!finished) {
            stopMinecraftMusic();
        }
    }

    /** Загружает и подготавливает все восемь GIF в фоновом потоке. */
    private List<PreparedGif> loadAllGifs() {
        List<PreparedGif> result = new ArrayList<>();

        try {
            for (String fileName : GIF_FILES) {
                if (disposed || Thread.currentThread().isInterrupted()) {
                    closePreparedList(result);
                    return null;
                }

                ResourceLocation location = new ResourceLocation(
                        IntroAnimMod.MODID,
                        "textures/" + fileName
                );

                Resource resource = Minecraft.getInstance()
                        .getResourceManager()
                        .getResource(location)
                        .orElseThrow(() -> new IllegalStateException("GIF not found: " + fileName));

                InputStream input = resource.open();
                GifSequence sequence = null;

                try {
                    sequence = new GifSequence(input);
                    BufferedImage firstFrame = sequence.nextFrame();

                    if (firstFrame == null) {
                        throw new IllegalStateException("GIF contains no frames: " + fileName);
                    }

                    result.add(new PreparedGif(sequence, firstFrame, sequence.getLastDelay()));
                    sequence = null; // потоком владеет PreparedGif/GifSequence
                } finally {
                    if (sequence != null) {
                        try { sequence.close(); } catch (Exception ignored) { }
                    }
                }
            }

            if (disposed) {
                closePreparedList(result);
                return null;
            }
            return result;

        } catch (Exception e) {
            closePreparedList(result);
            throw new RuntimeException("Failed to prepare intro GIFs", e);
        }
    }

    private void closePreparedList(List<PreparedGif> list) {
        if (list == null) return;
        for (PreparedGif item : list) {
            if (item != null) item.close();
        }
        list.clear();
    }

    private boolean takePreparedGifs() {
        if (preparedGifs != null) return true;
        if (loadingFuture == null || !loadingFuture.isDone()) return false;

        try {
            preparedGifs = loadingFuture.join();
            loadingFuture = null;

            if (preparedGifs == null || preparedGifs.isEmpty() || disposed || finished) {
                finishIntro();
                return false;
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
            return false;
        }
    }

    private void startFirstGif() {
        if (preparedGifs == null || preparedGifs.isEmpty()) {
            finishIntro();
            return;
        }

        PreparedGif first = preparedGifs.get(preparedGifIndex++);
        gif = first.sequence;
        uploadFrame(first.firstFrame);

        // Первый кадр уже установлен. Музыка запускается в том же клиентском вызове.
        stopMinecraftMusic();
        IntroAnimMod.playIntroSound();
        playbackStarted = true;

        nextFrameTime = System.nanoTime()
                + Math.max(10, first.delay) * 1_000_000L;
    }

    private void updateFrame() {
        if (finished || disposed) return;

        try {
            if (gif == null) {
                if (takePreparedGifs()) startFirstGif();
                return;
            }

            long now = System.nanoTime();
            if (now < nextFrameTime) return;

            BufferedImage latestFrame = null;

            while (!finished && gif != null && now >= nextFrameTime) {
                BufferedImage frame = gif.nextFrame();

                if (frame == null) {
                    closeCurrentGif();

                    if (preparedGifs == null || preparedGifIndex >= preparedGifs.size()) {
                        finishIntro();
                        return;
                    }

                    PreparedGif next = preparedGifs.get(preparedGifIndex++);
                    gif = next.sequence;
                    uploadFrame(next.firstFrame);

                    // Продолжаем общую временную шкалу без паузы и сброса таймера.
                    nextFrameTime += Math.max(10, next.delay) * 1_000_000L;
                    now = System.nanoTime();
                    continue;
                }

                latestFrame = frame;
                nextFrameTime += Math.max(10, gif.getLastDelay()) * 1_000_000L;
                now = System.nanoTime();
            }

            if (latestFrame != null && !finished) uploadFrame(latestFrame);

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    private void uploadFrame(BufferedImage frame) {

        if (dynamicTexture == null || disposed) {
            return;
        }

        NativeImage pixels = dynamicTexture.getPixels();

        if (pixels == null) {
            finishIntro();
            return;
        }

        frame.getRGB(
                0,
                0,
                GIF_WIDTH,
                GIF_HEIGHT,
                pixelBuffer,
                0,
                GIF_WIDTH
        );

        int index = 0;

        for (int y = 0; y < GIF_HEIGHT; y++) {
            for (int x = 0; x < GIF_WIDTH; x++) {

                int argb = pixelBuffer[index++];

                int abgr =
                        (argb & 0xFF00FF00)
                        | ((argb & 0x00FF0000) >>> 16)
                        | ((argb & 0x000000FF) << 16);

                pixels.setPixelRGBA(x, y, abgr);
            }
        }

        dynamicTexture.upload();
    }

    @Override
    public void render(
            GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    ) {

        updateFrame();

        graphics.fill(
                0,
                0,
                this.width,
                this.height,
                0xFF000000
        );

        if (dynamicTexture != null && textureLocation != null) {

            graphics.blit(
                    textureLocation,
                    0,
                    0,
                    this.width,
                    this.height,
                    0.0F,
                    0.0F,
                    GIF_WIDTH,
                    GIF_HEIGHT,
                    GIF_WIDTH,
                    GIF_HEIGHT
            );
        }
    }

    private void finishIntro() {
        if (finished) return;
        finished = true;

        if (playbackStarted) IntroAnimMod.stopIntroSound();
        closeCurrentGif();
        closeRemainingPreparedGifs();

        Minecraft.getInstance().setScreen(new TitleScreen());
    }

    private void closeCurrentGif() {

        if (gif != null) {

            try {
                gif.close();
            } catch (Exception e) {
                e.printStackTrace();
            }

            gif = null;
        }
    }

    private void closeRemainingPreparedGifs() {
        if (preparedGifs == null) return;
        while (preparedGifIndex < preparedGifs.size()) {
            PreparedGif item = preparedGifs.get(preparedGifIndex++);
            if (item != null && item.sequence != gif) item.close();
        }
        preparedGifs = null;
    }

    private void stopLoader() {

        disposed = true;

        if (loadingFuture != null) {

            CompletableFuture<List<PreparedGif>> future =
                    loadingFuture;

            loadingFuture = null;

            if (future.isDone() && !future.isCompletedExceptionally()
                    && !future.isCancelled()) {
                closePreparedList(future.getNow(null));
            }

            future.cancel(true);
        }

        gifLoader.shutdownNow();
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public void onClose() {
        finishIntro();
    }

    @Override
    public void removed() {

        super.removed();

        stopLoader();

        closeCurrentGif();
        closeRemainingPreparedGifs();

        if (dynamicTexture != null) {

            if (textureLocation != null) {
                Minecraft.getInstance()
                        .getTextureManager()
                        .release(textureLocation);
            }

            dynamicTexture = null;
            textureLocation = null;
        }
    }

    private static class PreparedGif {

        private final GifSequence sequence;
        private final BufferedImage firstFrame;
        private final int delay;

        private PreparedGif(
                GifSequence sequence,
                BufferedImage firstFrame,
                int delay
        ) {
            this.sequence = sequence;
            this.firstFrame = firstFrame;
            this.delay = delay;
        }

        private void close() {
            try {
                sequence.close();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private static class GifSequence {

        private final InputStream input;
        private final ImageInputStream imageInput;
        private final ImageReader reader;
        private final BufferedImage canvas;
        private final int frameCount;

        private int frameIndex = 0;
        private int lastDelay = 10;

        private String previousDisposal = "none";

        private int previousLeft;
        private int previousTop;
        private int previousWidth;
        private int previousHeight;

        private BufferedImage previousSnapshot;

        GifSequence(InputStream input) throws Exception {

            this.input = input;

            imageInput = ImageIO.createImageInputStream(input);

            if (imageInput == null) {
                input.close();

                throw new IllegalStateException(
                        "Cannot open GIF image stream"
                );
            }

            Iterator<ImageReader> readers =
                    ImageIO.getImageReaders(imageInput);

            if (!readers.hasNext()) {
                imageInput.close();
                input.close();

                throw new IllegalStateException(
                        "No GIF reader found"
                );
            }

            reader = readers.next();

            reader.setInput(imageInput, false, false);

            frameCount = reader.getNumImages(true);

            canvas = new BufferedImage(
                    GIF_WIDTH,
                    GIF_HEIGHT,
                    BufferedImage.TYPE_INT_ARGB
            );
        }

        int getLastDelay() {
            return lastDelay;
        }

        BufferedImage nextFrame() throws Exception {

            if (frameIndex >= frameCount) {
                return null;
            }

            applyPreviousDisposal();

            BufferedImage frame = reader.read(frameIndex);

            IIOMetadata metadata =
                    reader.getImageMetadata(frameIndex);

            IIOMetadataNode root = (IIOMetadataNode)
                    metadata.getAsTree(
                            "javax_imageio_gif_image_1.0"
                    );

            IIOMetadataNode descriptor =
                    findNode(root, "ImageDescriptor");

            IIOMetadataNode control =
                    findNode(root, "GraphicControlExtension");

            int left = getInt(
                    descriptor,
                    "imageLeftPosition",
                    0
            );

            int top = getInt(
                    descriptor,
                    "imageTopPosition",
                    0
            );

            int delay = getInt(
                    control,
                    "delayTime",
                    1
            );

            lastDelay = Math.max(1, delay) * 10;

            String disposal = getString(
                    control,
                    "disposalMethod",
                    "none"
            );

            BufferedImage snapshot = null;

            if ("restoreToPrevious".equals(disposal)) {
                snapshot = copyImage(canvas);
            }

            Graphics2D g = canvas.createGraphics();

            g.setComposite(AlphaComposite.SrcOver);

            g.drawImage(frame, left, top, null);

            g.dispose();

            previousLeft = left;
            previousTop = top;

            previousWidth = frame.getWidth();
            previousHeight = frame.getHeight();

            previousDisposal = disposal;
            previousSnapshot = snapshot;

            frameIndex++;

            return canvas;
        }

        private void applyPreviousDisposal() {

            Graphics2D g = canvas.createGraphics();

            if ("restoreToBackgroundColor".equals(
                    previousDisposal
            )) {

                g.setComposite(AlphaComposite.Clear);

                g.fillRect(
                        previousLeft,
                        previousTop,
                        previousWidth,
                        previousHeight
                );

            } else if ("restoreToPrevious".equals(
                    previousDisposal
            ) && previousSnapshot != null) {

                g.setComposite(AlphaComposite.Src);

                g.drawImage(
                        previousSnapshot,
                        0,
                        0,
                        null
                );

                previousSnapshot = null;
            }

            g.dispose();
        }

        private static BufferedImage copyImage(
                BufferedImage source
        ) {

            BufferedImage copy = new BufferedImage(
                    source.getWidth(),
                    source.getHeight(),
                    BufferedImage.TYPE_INT_ARGB
            );

            Graphics2D g = copy.createGraphics();

            g.setComposite(AlphaComposite.Src);

            g.drawImage(source, 0, 0, null);

            g.dispose();

            return copy;
        }

        private static IIOMetadataNode findNode(
                IIOMetadataNode root,
                String name
        ) {

            for (int i = 0; i < root.getLength(); i++) {

                if (root.item(i) instanceof IIOMetadataNode node) {

                    if (name.equals(node.getNodeName())) {
                        return node;
                    }

                    IIOMetadataNode result =
                            findNode(node, name);

                    if (result != null) {
                        return result;
                    }
                }
            }

            return null;
        }

        private static int getInt(
                IIOMetadataNode node,
                String attribute,
                int fallback
        ) {

            if (node == null) {
                return fallback;
            }

            try {
                return Integer.parseInt(
                        node.getAttribute(attribute)
                );
            } catch (Exception e) {
                return fallback;
            }
        }

        private static String getString(
                IIOMetadataNode node,
                String attribute,
                String fallback
        ) {

            if (node == null) {
                return fallback;
            }

            String value = node.getAttribute(attribute);

            return value == null || value.isEmpty()
                    ? fallback
                    : value;
        }

        void close() throws Exception {

            reader.dispose();
            imageInput.close();
            input.close();
        }
    }
}
