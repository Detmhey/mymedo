
package com.danil.intro;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import net.minecraft.sounds.SoundSource;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

@OnlyIn(Dist.CLIENT)
public class IntroScreen extends Screen {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int WIDTH = 800;
    private static final int HEIGHT = 450;
    private static final int PIXELS = WIDTH * HEIGHT;

    private static final int BUFFER_COUNT = 6;

    private static final ResourceLocation TEXTURE_ID =
            new ResourceLocation("introanim", "intro_screen");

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

    private final BlockingQueue<Frame> readyFrames =
            new ArrayBlockingQueue<>(BUFFER_COUNT);

    private final BlockingQueue<int[]> freeBuffers =
            new ArrayBlockingQueue<>(BUFFER_COUNT);

    private volatile boolean decoderFinished = false;
    private volatile boolean cancelled = false;

    private Thread decoderThread;

    private DynamicTexture dynamicTexture;

    private boolean textureRegistered = false;
    private boolean textureReady = false;
    private boolean finished = false;

    private long nextFrameTime = 0L;

    public IntroScreen() {
        super(Component.empty());
    }

    @Override
    protected void init() {

        Minecraft mc = Minecraft.getInstance();

        for (int i = 0; i < BUFFER_COUNT; i++) {
            freeBuffers.offer(new int[PIXELS]);
        }

        // Создаём одну текстуру на всю анимацию.
        NativeImage nativeImage = new NativeImage(
                WIDTH,
                HEIGHT,
                false
        );

        dynamicTexture = new DynamicTexture(nativeImage);

        mc.getTextureManager().register(
                TEXTURE_ID,
                dynamicTexture
        );

        textureRegistered = true;

        startDecoder(mc.getResourceManager());

        IntroAnimMod.playSound();
    }

    private void startDecoder(ResourceManager resourceManager) {

        decoderThread = new Thread(() -> {

            try {

                for (String file : GIF_FILES) {

                    if (cancelled || Thread.currentThread().isInterrupted()) {
                        break;
                    }

                    LOGGER.info("Decoding GIF: {}", file);

                    decodeGif(resourceManager, file);
                }

                LOGGER.info("All GIF files decoded.");

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();

            } catch (Exception e) {

                LOGGER.error("GIF decoding failed.", e);

            } finally {

                decoderFinished = true;

                LOGGER.info("GIF decoder stopped.");
            }

        }, "IntroAnim-GIF-Decoder");

        decoderThread.setDaemon(true);
        decoderThread.start();
    }

    private void decodeGif(
            ResourceManager resourceManager,
            String file
    ) throws Exception {

        ResourceLocation location =
                new ResourceLocation("introanim", "textures/" + file);

        Resource resource = resourceManager.getResource(location)
                .orElseThrow(() ->
                        new IOException("GIF not found: " + location)
                );

        try (
                InputStream input = resource.open();
                ImageInputStream imageInput =
                        ImageIO.createImageInputStream(input)
        ) {

            if (imageInput == null) {
                throw new IOException("Cannot open GIF: " + file);
            }

            Iterator<ImageReader> readers =
                    ImageIO.getImageReaders(imageInput);

            if (!readers.hasNext()) {
                throw new IOException("No GIF reader for: " + file);
            }

            ImageReader reader = readers.next();

            try {

                reader.setInput(imageInput, false, false);

                int frameCount = reader.getNumImages(true);

                BufferedImage canvas = new BufferedImage(
                        WIDTH,
                        HEIGHT,
                        BufferedImage.TYPE_INT_ARGB
                );

                String previousDisposal = "none";

                int previousX = 0;
                int previousY = 0;
                int previousWidth = 0;
                int previousHeight = 0;

                BufferedImage previousSnapshot = null;

                for (int i = 0; i < frameCount; i++) {

                    if (cancelled || Thread.currentThread().isInterrupted()) {
                        break;
                    }

                    IIOMetadata metadata =
                            reader.getImageMetadata(i);

                    FrameInfo info = readFrameInfo(metadata);

                    // Применяем способ очистки предыдущего кадра.
                    if ("restoreToBackgroundColor".equals(previousDisposal)) {

                        Graphics2D g = canvas.createGraphics();

                        try {
                            g.setComposite(AlphaComposite.Clear);

                            g.fillRect(
                                    previousX,
                                    previousY,
                                    previousWidth,
                                    previousHeight
                            );

                        } finally {
                            g.dispose();
                        }

                    } else if (
                            "restoreToPrevious".equals(previousDisposal)
                                    && previousSnapshot != null
                    ) {

                        Graphics2D g = canvas.createGraphics();

                        try {
                            g.setComposite(AlphaComposite.Src);

                            g.drawImage(
                                    previousSnapshot,
                                    0,
                                    0,
                                    null
                            );

                        } finally {
                            g.dispose();
                        }
                    }

                    BufferedImage snapshotBefore = null;

                    if ("restoreToPrevious".equals(info.disposal)) {
                        snapshotBefore = copyImage(canvas);
                    }

                    BufferedImage image = reader.read(i);

                    Graphics2D graphics = canvas.createGraphics();

                    try {

                        graphics.setComposite(AlphaComposite.SrcOver);

                        graphics.drawImage(
                                image,
                                info.x,
                                info.y,
                                null
                        );

                    } finally {
                        graphics.dispose();
                    }

                    int[] pixels = freeBuffers.take();

                    boolean published = false;

                    try {

                        canvas.getRGB(
                                0,
                                0,
                                WIDTH,
                                HEIGHT,
                                pixels,
                                0,
                                WIDTH
                        );

                        long duration = Math.max(
                                10L,
                                info.delayMillis
                        );

                        readyFrames.put(
                                new Frame(pixels, duration)
                        );

                        published = true;

                    } finally {

                        if (!published) {
                            freeBuffers.offer(pixels);
                        }
                    }

                    previousDisposal = info.disposal;

                    previousX = info.x;
                    previousY = info.y;
                    previousWidth = info.width;
                    previousHeight = info.height;

                    previousSnapshot = snapshotBefore;
                }

            } finally {

                reader.dispose();
            }
        }
    }

    private static BufferedImage copyImage(BufferedImage source) {

        BufferedImage copy = new BufferedImage(
                source.getWidth(),
                source.getHeight(),
                BufferedImage.TYPE_INT_ARGB
        );

        Graphics2D g = copy.createGraphics();

        try {

            g.setComposite(AlphaComposite.Src);

            g.drawImage(source, 0, 0, null);

        } finally {
            g.dispose();
        }

        return copy;
    }

    private static FrameInfo readFrameInfo(IIOMetadata metadata) {

        FrameInfo info = new FrameInfo();

        try {

            org.w3c.dom.Node root =
                    metadata.getAsTree("javax_imageio_gif_image_1.0");

            org.w3c.dom.Node descriptor =
                    findNode(root, "ImageDescriptor");

            org.w3c.dom.Node control =
                    findNode(root, "GraphicControlExtension");

            if (descriptor != null) {

                info.x = getAttribute(descriptor, "imageLeftPosition", 0);
                info.y = getAttribute(descriptor, "imageTopPosition", 0);

                info.width = getAttribute(
                        descriptor,
                        "imageWidth",
                        WIDTH
                );

                info.height = getAttribute(
                        descriptor,
                        "imageHeight",
                        HEIGHT
                );
            }

            if (control != null) {

                int delay = getAttribute(
                        control,
                        "delayTime",
                        4
                );

                info.delayMillis = Math.max(10, delay * 10);

                org.w3c.dom.NamedNodeMap attributes =
                        control.getAttributes();

                org.w3c.dom.Node disposal =
                        attributes.getNamedItem("disposalMethod");

                if (disposal != null) {
                    info.disposal = disposal.getNodeValue();
                }
            }

        } catch (Exception e) {

            info.delayMillis = 40;
        }

        return info;
    }

    private static org.w3c.dom.Node findNode(
            org.w3c.dom.Node root,
            String name
    ) {

        if (root == null) {
            return null;
        }

        if (name.equals(root.getNodeName())) {
            return root;
        }

        org.w3c.dom.NodeList children = root.getChildNodes();

        for (int i = 0; i < children.getLength(); i++) {

            org.w3c.dom.Node result =
                    findNode(children.item(i), name);

            if (result != null) {
                return result;
            }
        }

        return null;
    }

    private static int getAttribute(
            org.w3c.dom.Node node,
            String name,
            int defaultValue
    ) {

        if (node == null || node.getAttributes() == null) {
            return defaultValue;
        }

        org.w3c.dom.Node attribute =
                node.getAttributes().getNamedItem(name);

        if (attribute == null) {
            return defaultValue;
        }

        try {
            return Integer.parseInt(attribute.getNodeValue());

        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    @Override
    public void render(
            GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    ) {

        graphics.fill(
                0,
                0,
                this.width,
                this.height,
                0xFF000000
        );

        long now = System.nanoTime();

        if (!textureReady || now >= nextFrameTime) {

            Frame frame = readyFrames.poll();

            if (frame != null) {

                uploadFrame(frame);

                nextFrameTime = now
                        + TimeUnit.MILLISECONDS.toNanos(frame.durationMillis);

                textureReady = true;

                freeBuffers.offer(frame.pixels);

            } else if (
                    decoderFinished
                            && readyFrames.isEmpty()
                            && (!textureReady || now >= nextFrameTime)
            ) {

                finishIntro();

                return;
            }
        }

        if (textureReady && textureRegistered) {

            float scale = Math.min(
                    this.width / (float) WIDTH,
                    this.height / (float) HEIGHT
            );

            int drawWidth = Math.round(WIDTH * scale);
            int drawHeight = Math.round(HEIGHT * scale);

            int x = (this.width - drawWidth) / 2;
            int y = (this.height - drawHeight) / 2;

            graphics.blit(
                    TEXTURE_ID,
                    x,
                    y,
                    0.0F,
                    0.0F,
                    drawWidth,
                    drawHeight,
                    WIDTH,
                    HEIGHT
            );
        }
    }

    private void uploadFrame(Frame frame) {

        NativeImage pixels = dynamicTexture.getPixels();

        for (int y = 0; y < HEIGHT; y++) {

            int row = y * WIDTH;

            for (int x = 0; x < WIDTH; x++) {

                int argb = frame.pixels[row + x];

                // BufferedImage ARGB -> NativeImage ABGR.
                int abgr =
                        (argb & 0xFF00FF00)
                                | ((argb & 0x00FF0000) >>> 16)
                                | ((argb & 0x000000FF) << 16);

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

        LOGGER.info("Intro finished. Opening title screen.");

        IntroAnimMod.stopSound();

        stopDecoder();

        Minecraft.getInstance().setScreen(
                new TitleScreen()
        );
    }

    private void stopDecoder() {

        cancelled = true;

        if (decoderThread != null) {
            decoderThread.interrupt();
        }
    }

    @Override
    public boolean keyPressed(
            int keyCode,
            int scanCode,
            int modifiers
    ) {

        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {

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
        return false;
    }

    @Override
    public void removed() {

        IntroAnimMod.stopSound();

        stopDecoder();

        if (textureRegistered) {

            Minecraft.getInstance()
                    .getTextureManager()
                    .release(TEXTURE_ID);

            textureRegistered = false;
        }

        super.removed();
    }

    private static class Frame {

        final int[] pixels;
        final long durationMillis;

        Frame(int[] pixels, long durationMillis) {

            this.pixels = pixels;
            this.durationMillis = durationMillis;
        }
    }

    private static class FrameInfo {

        int x = 0;
        int y = 0;

        int width = WIDTH;
        int height = HEIGHT;

        int delayMillis = 40;

        String disposal = "none";
    }
}
