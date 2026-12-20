
package com.danil.intro;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.sounds.SoundSource;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.util.FastColor;
import net.minecraft.util.RandomSource;
import com.mojang.blaze3d.platform.NativeImage;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import org.w3c.dom.Node;
import org.w3c.dom.NamedNodeMap;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Iterator;

public class IntroScreen extends Screen {

    private static final int GIF_WIDTH = 800;
    private static final int GIF_HEIGHT = 450;

    private static final int TOTAL_GIFS = 8;

    private static final ResourceLocation FRAME_TEXTURE =
            new ResourceLocation("introanim", "intro_frame");

    private final Minecraft mc = Minecraft.getInstance();

    private BufferedImage canvas;

    private ImageReader reader;
    private ImageInputStream imageStream;
    private InputStream resourceStream;

    private int currentGif = 0;
    private int currentFrame = 0;
    private int frameCount = 0;

    private int frameDelay = 33;
    private long nextFrameTime = 0;

    private Rectangle previousFrameRect;
    private String previousDisposal = "none";
    private BufferedImage previousSnapshot;

    private DynamicTexture dynamicTexture;

    private SoundInstance introSound;

    private boolean animationFinished = false;
    private boolean closed = false;

    public IntroScreen() {
        super(Component.empty());
    }

    @Override
    protected void init() {
        canvas = new BufferedImage(
                GIF_WIDTH,
                GIF_HEIGHT,
                BufferedImage.TYPE_INT_ARGB
        );

        createTexture();

        introSound = SimpleSoundInstance.forUI(
                IntroAnimMod.INTRO_SOUND.get(),
                1.0F,
                1.0F
        );

        mc.getSoundManager().play(introSound);

        openGif(0);
        nextFrameTime = System.currentTimeMillis();
    }

    private void createTexture() {
        NativeImage image = new NativeImage(
                GIF_WIDTH,
                GIF_HEIGHT,
                false
        );

        dynamicTexture = new DynamicTexture(image);

        mc.getTextureManager().register(
                FRAME_TEXTURE,
                dynamicTexture
        );
    }

    private void openGif(int index) {
        closeGif();

        if (index >= TOTAL_GIFS) {
            animationFinished = true;
            return;
        }

        currentGif = index;
        currentFrame = 0;

        try {
            ResourceLocation location = new ResourceLocation(
                    "introanim",
                    "textures/intro" + (index + 1) + ".gif"
            );

            Resource resource = mc.getResourceManager()
                    .getResource(location)
                    .orElseThrow(() ->
                            new IllegalStateException(
                                    "GIF not found: " + location
                            )
                    );

            resourceStream = resource.open();

            imageStream = ImageIO.createImageInputStream(
                    resourceStream
            );

            Iterator<ImageReader> readers =
                    ImageIO.getImageReaders(imageStream);

            if (!readers.hasNext()) {
                throw new IllegalStateException(
                        "No GIF reader found: " + location
                );
            }

            reader = readers.next();
            reader.setInput(imageStream, false, false);

            frameCount = reader.getNumImages(true);

            clearCanvas();

        } catch (Exception e) {
            e.printStackTrace();
            openGif(index + 1);
        }
    }

    private void closeGif() {
        try {
            if (reader != null) {
                reader.dispose();
                reader = null;
            }

            if (imageStream != null) {
                imageStream.close();
                imageStream = null;
            }

            if (resourceStream != null) {
                resourceStream.close();
                resourceStream = null;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void clearCanvas() {
        Graphics2D g = canvas.createGraphics();

        g.setComposite(AlphaComposite.Clear);
        g.fillRect(0, 0, GIF_WIDTH, GIF_HEIGHT);

        g.dispose();

        previousFrameRect = null;
        previousDisposal = "none";
        previousSnapshot = null;
    }

    private void applyPreviousDisposal() {
        if (previousFrameRect == null) {
            return;
        }

        Graphics2D g = canvas.createGraphics();

        if ("restoreToBackgroundColor".equals(previousDisposal)) {
            g.setComposite(AlphaComposite.Clear);
            g.fill(previousFrameRect);
        } else if (
                "restoreToPrevious".equals(previousDisposal)
                        && previousSnapshot != null
        ) {
            g.setComposite(AlphaComposite.Src);
            g.drawImage(previousSnapshot, 0, 0, null);
        }

        g.dispose();
    }

    private void updateFrame() {
        if (animationFinished || reader == null) {
            return;
        }

        try {
            if (currentFrame >= frameCount) {
                openGif(currentGif + 1);
                return;
            }

            applyPreviousDisposal();

            BufferedImage snapshotBefore = null;

            IIOMetadata metadata =
                    reader.getImageMetadata(currentFrame);

            Node root = metadata.getAsTree(
                    "javax_imageio_gif_image_1.0"
            );

            Node descriptor = findNode(
                    root,
                    "ImageDescriptor"
            );

            Node control = findNode(
                    root,
                    "GraphicControlExtension"
            );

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

            int width = getInt(
                    descriptor,
                    "imageWidth",
                    GIF_WIDTH
            );

            int height = getInt(
                    descriptor,
                    "imageHeight",
                    GIF_HEIGHT
            );

            String disposal = getString(
                    control,
                    "disposalMethod",
                    "none"
            );

            int delay = getInt(
                    control,
                    "delayTime",
                    3
            );

            frameDelay = Math.max(20, delay * 10);

            if ("restoreToPrevious".equals(disposal)) {
                snapshotBefore = new BufferedImage(
                        GIF_WIDTH,
                        GIF_HEIGHT,
                        BufferedImage.TYPE_INT_ARGB
                );

                Graphics2D copy = snapshotBefore.createGraphics();
                copy.drawImage(canvas, 0, 0, null);
                copy.dispose();
            }

            BufferedImage frame = reader.read(currentFrame);

            Graphics2D g = canvas.createGraphics();
            g.setComposite(AlphaComposite.SrcOver);
            g.drawImage(frame, left, top, null);
            g.dispose();

            previousFrameRect = new Rectangle(
                    left,
                    top,
                    width,
                    height
            );

            previousDisposal = disposal;
            previousSnapshot = snapshotBefore;

            uploadFrame();

            currentFrame++;

            nextFrameTime = System.currentTimeMillis() + frameDelay;

        } catch (Exception e) {
            e.printStackTrace();
            openGif(currentGif + 1);
        }
    }

    private void uploadFrame() {
        NativeImage pixels = dynamicTexture.getPixels();

        for (int y = 0; y < GIF_HEIGHT; y++) {
            for (int x = 0; x < GIF_WIDTH; x++) {
                int argb = canvas.getRGB(x, y);

                pixels.setPixelRGBA(
                        x,
                        y,
                        FastColor.ABGR32.fromArgb(argb)
                );
            }
        }

        dynamicTexture.upload();
    }

    private Node findNode(Node root, String name) {
        if (root == null) {
            return null;
        }

        if (name.equals(root.getNodeName())) {
            return root;
        }

        for (Node child = root.getFirstChild();
             child != null;
             child = child.getNextSibling()) {

            Node found = findNode(child, name);

            if (found != null) {
                return found;
            }
        }

        return null;
    }

    private int getInt(Node node, String name, int fallback) {
        String value = getString(node, name, null);

        if (value == null) {
            return fallback;
        }

        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String getString(
            Node node,
            String name,
            String fallback
    ) {
        if (node == null) {
            return fallback;
        }

        NamedNodeMap attributes = node.getAttributes();

        if (attributes == null) {
            return fallback;
        }

        Node attribute = attributes.getNamedItem(name);

        return attribute == null
                ? fallback
                : attribute.getNodeValue();
    }

    @Override
    public void tick() {
        super.tick();

        if (closed) {
            return;
        }

        // Не позволяем фоновой музыке Minecraft запускаться.
        mc.getMusicManager().stopPlaying();
        mc.getSoundManager().stop(null, SoundSource.MUSIC);

        // Если музыкальная дорожка закончилась — открываем меню.
        if (introSound == null
                || !mc.getSoundManager().isActive(introSound)) {
            finishIntro();
            return;
        }

        long now = System.currentTimeMillis();

        if (!animationFinished && now >= nextFrameTime) {
            updateFrame();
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
                width,
                height,
                0xFF000000
        );

        if (dynamicTexture != null) {
            // Вписываем картинку целиком, не обрезая её.
            float scale = Math.min(
                    (float) width / GIF_WIDTH,
                    (float) height / GIF_HEIGHT
            );

            int drawWidth = (int) (GIF_WIDTH * scale);
            int drawHeight = (int) (GIF_HEIGHT * scale);

            int x = (width - drawWidth) / 2;
            int y = (height - drawHeight) / 2;

            RenderSystem.setShaderTexture(0, FRAME_TEXTURE);

            graphics.blit(
                    FRAME_TEXTURE,
                    x,
                    y,
                    0.0F,
                    0.0F,
                    drawWidth,
                    drawHeight,
                    GIF_WIDTH,
                    GIF_HEIGHT
            );
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void finishIntro() {
        if (closed) {
            return;
        }

        closed = true;

        stopIntroSound();
        closeGif();

        mc.setScreen(new TitleScreen());
    }

    private void stopIntroSound() {
        if (introSound != null) {
            mc.getSoundManager().stop(introSound);
            introSound = null;
        }
    }

    @Override
    public boolean keyPressed(
            int keyCode,
            int scanCode,
            int modifiers
    ) {
        if (keyCode == 256) {
            finishIntro();
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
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
        stopIntroSound();
        closeGif();

        if (dynamicTexture != null) {
            mc.getTextureManager().release(FRAME_TEXTURE);
            dynamicTexture = null;
        }

        super.removed();
    }
}
