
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

import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Iterator;

public class IntroScreen extends Screen {

    private static final int GIF_WIDTH = 800;
    private static final int GIF_HEIGHT = 450;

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

    private int currentGif = 0;

    private GifSequence gif;

    private DynamicTexture dynamicTexture;

    private ResourceLocation textureLocation;

    // Общая временная шкала всей заставки.
    private long nextFrameTime = 0;

    private boolean finished = false;
    private boolean initialized = false;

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

            Minecraft.getInstance()
                    .getTextureManager()
                    .register(textureLocation, dynamicTexture);

            currentGif = 0;

            // Сначала загружаем первую GIF.
            openNextGif();

            // Запускаем музыку.
            IntroAnimMod.playIntroSound();

            // Начало общей временной шкалы.
            nextFrameTime = System.nanoTime();

            stopMinecraftMusic();

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    // ==================================================
    // ОСТАНОВКА МУЗЫКИ MINECRAFT
    // ==================================================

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

    // ==================================================
    // ОТКРЫТИЕ СЛЕДУЮЩЕЙ GIF
    // ==================================================

    private void openNextGif() throws Exception {

        closeCurrentGif();

        if (currentGif >= GIF_FILES.length) {
            finishIntro();
            return;
        }

        String fileName = GIF_FILES[currentGif];

        ResourceLocation location = new ResourceLocation(
                IntroAnimMod.MODID,
                "textures/" + fileName
        );

        Resource resource = Minecraft.getInstance()
                .getResourceManager()
                .getResource(location)
                .orElseThrow(() ->
                        new IllegalStateException(
                                "GIF not found: " + fileName
                        )
                );

        InputStream input = resource.open();

        gif = new GifSequence(input);

        currentGif++;

        // ВАЖНО:
        // Не сбрасываем nextFrameTime.
        // Вся заставка использует одну временную шкалу.
    }

    // ==================================================
    // СИНХРОНИЗИРОВАННОЕ ВОСПРОИЗВЕДЕНИЕ
    // ==================================================

    private void updateFrame() {

        if (finished || gif == null) {
            return;
        }

        try {

            long now = System.nanoTime();

            // Обрабатываем все кадры, которые уже должны
            // были появиться по временной шкале.
            //
            // Это предотвращает накопление задержек.
            while (!finished && gif != null
                    && now >= nextFrameTime) {

                BufferedImage frame = gif.nextFrame();

                // Текущая GIF закончилась.
                if (frame == null) {
                    openNextGif();
                    continue;
                }

                // Показываем актуальный кадр.
                uploadFrame(frame);

                // Настоящая задержка текущего кадра.
                long delay = gif.getLastDelay();

                // GIF хранит время в сотых долях секунды.
                // Нулевая задержка обрабатывается как 10 мс.
                delay = Math.max(10, delay);

                // Следующий кадр рассчитывается от
                // предыдущего запланированного момента,
                // а не от фактического времени обработки.
                nextFrameTime += delay * 1_000_000L;

                now = System.nanoTime();
            }

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    // ==================================================
    // ЗАГРУЗКА КАДРА
    // ==================================================

    private void uploadFrame(BufferedImage frame) {

        if (dynamicTexture == null) {
            finishIntro();
            return;
        }

        NativeImage pixels = dynamicTexture.getPixels();

        if (pixels == null) {
            finishIntro();
            return;
        }

        for (int y = 0; y < GIF_HEIGHT; y++) {
            for (int x = 0; x < GIF_WIDTH; x++) {

                int argb = frame.getRGB(x, y);

                int a = (argb >>> 24) & 255;
                int r = (argb >>> 16) & 255;
                int g = (argb >>> 8) & 255;
                int b = argb & 255;

                int abgr =
                        (a << 24) |
                        (b << 16) |
                        (g << 8) |
                        r;

                pixels.setPixelRGBA(x, y, abgr);
            }
        }

        dynamicTexture.upload();
    }

    // ==================================================
    // ОТОБРАЖЕНИЕ
    // ==================================================

    @Override
    public void render(
            GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    ) {

        updateFrame();

        if (!finished) {
            stopMinecraftMusic();
        }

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

    // ==================================================
    // ЗАВЕРШЕНИЕ
    // ==================================================

    private void finishIntro() {

        if (finished) {
            return;
        }

        finished = true;

        IntroAnimMod.stopIntroSound();

        closeCurrentGif();

        Minecraft.getInstance().setScreen(
                new TitleScreen()
        );
    }

    // ==================================================
    // ЗАКРЫТИЕ GIF
    // ==================================================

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

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public void onClose() {
        finishIntro();
    }

    // ==================================================
    // ОСВОБОЖДЕНИЕ ТЕКСТУРЫ
    // ==================================================

    @Override
    public void removed() {

        super.removed();

        closeCurrentGif();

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

    // ==================================================
    // GIF DECODER
    // ==================================================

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

            imageInput = javax.imageio.ImageIO
                    .createImageInputStream(input);

            if (imageInput == null) {
                input.close();

                throw new IllegalStateException(
                        "Cannot open GIF image stream"
                );
            }

            Iterator<ImageReader> readers =
                    javax.imageio.ImageIO
                            .getImageReaders(imageInput);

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

            // GIF delayTime хранится в сотых долях секунды.
            // 1 = 10 мс.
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

            return copyImage(canvas);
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
