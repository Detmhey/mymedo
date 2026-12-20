package com.danil.intro;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundInstance;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.metadata.IIOMetadata;

import org.w3c.dom.Node;
import org.w3c.dom.NamedNodeMap;

import java.awt.Graphics2D;
import java.awt.AlphaComposite;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Iterator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class IntroScreen extends Screen {

    private static final int GIF_WIDTH = 800;
    private static final int GIF_HEIGHT = 450;

    private static final int BUFFER_SIZE = 3;

    private static final ResourceLocation TEXTURE_ID =
            new ResourceLocation("introanim", "intro_frame");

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

    private final BlockingQueue<Frame> frames =
            new ArrayBlockingQueue<>(BUFFER_SIZE);

    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private Thread decoderThread;

    private DynamicTexture dynamicTexture;

    private SimpleSoundInstance introSound;

    private BufferedImage currentFrame;

    private boolean soundStarted = false;
    private boolean finished = false;

    private long soundStartTime;

    private long nextFrameTime;

    public IntroScreen() {
        super(Component.empty());
    }

    @Override
    protected void init() {
        super.init();

        Minecraft mc = Minecraft.getInstance();

        // Останавливаем обычную музыку Minecraft.
        mc.getMusicManager().stopPlaying();
        mc.getSoundManager().stop(null, SoundSource.MUSIC);

        // Запускаем одну общую звуковую дорожку.
        introSound = SimpleSoundInstance.forUI(
                IntroAnimMod.INTRO_SOUND.get(),
                1.0F
        );

        mc.getSoundManager().play(introSound);

        soundStarted = true;
        soundStartTime = System.currentTimeMillis();

        // Запускаем один поток декодирования всех GIF.
        decoderThread = new Thread(
                this::decodeAllGifs,
                "IntroAnim-GIF-Decoder"
        );

        decoderThread.setDaemon(true);
        decoderThread.start();
    }

    private void decodeAllGifs() {

        try {
            for (String file : GIF_FILES) {

                if (stopped.get()) {
                    break;
                }

                ResourceLocation location =
                        new ResourceLocation(
                                "introanim",
                                "textures/" + file
                        );

                try (InputStream input =
                             Minecraft.getInstance()
                                     .getResourceManager()
                                     .getResource(location)
                                     .orElseThrow()
                                     .open()) {

                    decodeGif(input);
                }
            }

        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();

        } catch (Exception e) {
            System.err.println(
                    "[IntroAnim] Ошибка декодирования GIF:"
            );
            e.printStackTrace();

        } finally {
            stopped.set(true);
        }
    }

    private void decodeGif(InputStream input)
            throws Exception {

        try (ImageInputStream stream =
                     ImageIO.createImageInputStream(input)) {

            Iterator<ImageReader> readers =
                    ImageIO.getImageReaders(stream);

            if (!readers.hasNext()) {
                throw new IllegalStateException(
                        "Не найден GIF reader"
                );
            }

            ImageReader reader = readers.next();

            try {
                reader.setInput(stream, false, false);

                int count = reader.getNumImages(true);

                BufferedImage canvas = new BufferedImage(
                        GIF_WIDTH,
                        GIF_HEIGHT,
                        BufferedImage.TYPE_INT_ARGB
                );

                for (int i = 0; i < count; i++) {

                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }

                    BufferedImage image = reader.read(i);

                    IIOMetadata metadata =
                            reader.getImageMetadata(i);

                    Node root = metadata.getAsTree(
                            "javax_imageio_gif_image_1.0"
                    );

                    Node descriptor =
                            findNode(root, "ImageDescriptor");

                    Node control =
                            findNode(root, "GraphicControlExtension");

                    int x = getInt(
                            descriptor,
                            "imageLeftPosition",
                            0
                    );

                    int y = getInt(
                            descriptor,
                            "imageTopPosition",
                            0
                    );

                    int delay = getInt(
                            control,
                            "delayTime",
                            5
                    );

                    String disposal = getString(
                            control,
                            "disposalMethod",
                            "none"
                    );

                    BufferedImage previous = null;

                    if ("restoreToPrevious".equals(disposal)) {
                        previous = copyImage(canvas);
                    }

                    Graphics2D graphics = canvas.createGraphics();

                    graphics.setComposite(
                            AlphaComposite.SrcOver
                    );

                    graphics.drawImage(image, x, y, null);
                    graphics.dispose();

                    // Передаём готовый полный кадр.
                    BufferedImage completeFrame =
                            copyImage(canvas);

                    int frameDelay = Math.max(
                            20,
                            delay * 10
                    );

                    frames.put(
                            new Frame(
                                    completeFrame,
                                    frameDelay
                            )
                    );

                    // Обрабатываем способ очистки GIF.
                    if ("restoreToBackgroundColor".equals(disposal)) {

                        Graphics2D clear = canvas.createGraphics();

                        clear.setComposite(
                                AlphaComposite.Clear
                        );

                        clear.fillRect(
                                x,
                                y,
                                image.getWidth(),
                                image.getHeight()
                        );

                        clear.dispose();

                    } else if ("restoreToPrevious".equals(disposal)
                            && previous != null) {

                        canvas = previous;
                    }
                }

            } finally {
                reader.dispose();
            }
        }
    }

    private static Node findNode(Node root, String name) {

        if (root == null) {
            return null;
        }

        if (name.equals(root.getNodeName())) {
            return root;
        }

        Node child = root.getFirstChild();

        while (child != null) {

            Node result = findNode(child, name);

            if (result != null) {
                return result;
            }

            child = child.getNextSibling();
        }

        return null;
    }

    private static int getInt(
            Node node,
            String attribute,
            int fallback
    ) {

        String value = getString(
                node,
                attribute,
                null
        );

        if (value == null) {
            return fallback;
        }

        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String getString(
            Node node,
            String attribute,
            String fallback
    ) {

        if (node == null) {
            return fallback;
        }

        NamedNodeMap attributes = node.getAttributes();

        if (attributes == null) {
            return fallback;
        }

        Node value = attributes.getNamedItem(attribute);

        return value == null
                ? fallback
                : value.getNodeValue();
    }

    private static BufferedImage copyImage(
            BufferedImage source
    ) {

        BufferedImage copy = new BufferedImage(
                GIF_WIDTH,
                GIF_HEIGHT,
                BufferedImage.TYPE_INT_ARGB
        );

        Graphics2D graphics = copy.createGraphics();

        graphics.drawImage(source, 0, 0, null);

        graphics.dispose();

        return copy;
    }

    @Override
    public void tick() {
        super.tick();

        if (finished) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();

        // Если музыка закончилась — открываем главное меню.
        if (soundStarted
                && System.currentTimeMillis() - soundStartTime > 1000
                && !mc.getSoundManager().isActive(introSound)) {

            finishIntro();
        }
    }

    @Override
    public void render(
            GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    ) {

        if (finished) {
            return;
        }

        long now = System.currentTimeMillis();

        // Получаем следующий кадр только после времени
        // отображения предыдущего кадра.
        if (currentFrame == null || now >= nextFrameTime) {

            Frame next = frames.poll();

            if (next != null) {

                currentFrame = next.image;
                nextFrameTime = now + next.delay;

                uploadFrame(currentFrame);
            }
        }

        // Чёрный фон на случай загрузки первого кадра.
        graphics.fill(
                0,
                0,
                this.width,
                this.height,
                0xFF000000
        );

        if (dynamicTexture != null) {

            RenderSystem.setShaderTexture(
                    0,
                    TEXTURE_ID
            );

            // Выводим весь кадр на весь экран.
            // Исходный GIF: 800 x 450.
            graphics.blit(
                    TEXTURE_ID,
                    0,
                    0,
                    0.0F,
                    0.0F,
                    this.width,
                    this.height,
                    GIF_WIDTH,
                    GIF_HEIGHT
            );
        }
    }

    private void uploadFrame(BufferedImage frame) {

        Minecraft mc = Minecraft.getInstance();

        if (dynamicTexture == null) {

            NativeImage nativeImage = new NativeImage(
                    GIF_WIDTH,
                    GIF_HEIGHT,
                    true
            );

            dynamicTexture = new DynamicTexture(nativeImage);

            mc.getTextureManager().register(
                    TEXTURE_ID,
                    dynamicTexture
            );
        }

        NativeImage pixels = dynamicTexture.getPixels();

        for (int y = 0; y < GIF_HEIGHT; y++) {

            for (int x = 0; x < GIF_WIDTH; x++) {

                int argb = frame.getRGB(x, y);

                int a = (argb >> 24) & 0xFF;
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;

                // NativeImage использует порядок ABGR.
                int abgr =
                        (a << 24)
                                | (b << 16)
                                | (g << 8)
                                | r;

                pixels.setPixelRGBA(x, y, abgr);
            }
        }

        dynamicTexture.upload();
    }

    private void finishIntro() {

        if (finished) {
            return;
        }

        finished = true;

        stopIntro();

        Minecraft.getInstance().setScreen(
                new TitleScreen()
        );
    }

    private void stopIntro() {

        stopped.set(true);

        if (decoderThread != null) {
            decoderThread.interrupt();
        }

        Minecraft mc = Minecraft.getInstance();

        if (introSound != null) {
            mc.getSoundManager().stop(
                    introSound
            );
        }

        frames.clear();

        if (dynamicTexture != null) {

            mc.getTextureManager().release(
                    TEXTURE_ID
            );

            dynamicTexture = null;
        }
    }

    @Override
    public boolean keyPressed(
            int keyCode,
            int scanCode,
            int modifiers
    ) {

        // ESC — немедленный выход из заставки.
        if (keyCode == 256) {

            finishIntro();

            return true;
        }

        return super.keyPressed(
                keyCode,
                scanCode,
                modifiers
        );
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

        if (!finished) {
            stopIntro();
        }
    }

    private static class Frame {

        final BufferedImage image;
        final int delay;

        Frame(
                BufferedImage image,
                int delay
        ) {
            this.image = image;
            this.delay = delay;
        }
    }
}
