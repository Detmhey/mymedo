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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class IntroScreen extends Screen {

    private static final int GIF_WIDTH = 1920;
    private static final int GIF_HEIGHT = 1080;

    private static final int FRAME_QUEUE_CAPACITY = 2;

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

    private final int[] pixelBuffer = new int[GIF_WIDTH * GIF_HEIGHT];


    private final ExecutorService gifLoader =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "IntroAnim-GIF-Loader");
                thread.setDaemon(true);
                return thread;
            });


    private final ExecutorService frameDecoder =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "IntroAnim-Frame-Decoder");
                thread.setDaemon(true);
                return thread;
            });

    private int currentGif = 0;

    private GifSequence gif;
    private FrameStream frameStream;

    private DynamicTexture dynamicTexture;
    private ResourceLocation textureLocation;

    private CompletableFuture<PreparedGif> loadingFuture;

    private long nextFrameTime = 0L;

    private boolean finished = false;
    private boolean initialized = false;
    private boolean soundStarted = false;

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
            dynamicTexture.setFilter(true, true);

            Minecraft.getInstance()
                    .getTextureManager()
                    .register(textureLocation, dynamicTexture);

            stopMinecraftMusic();
            requestNextGif();

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    private void stopMinecraftMusic() {
        Minecraft mc = Minecraft.getInstance();

        mc.getMusicManager().stopPlaying();
        mc.getSoundManager().stop(null, SoundSource.MUSIC);
    }

    @Override
    public void tick() {
        super.tick();

        if (!finished) {
            stopMinecraftMusic();
        }
    }


    private void requestNextGif() {
        if (disposed || finished || loadingFuture != null) {
            return;
        }

        if (currentGif >= GIF_FILES.length) {
            return;
        }

        String fileName = GIF_FILES[currentGif++];

        try {
            ResourceLocation location = new ResourceLocation(
                    IntroAnimMod.MODID,
                    "textures/" + fileName
            );

            Resource resource = Minecraft.getInstance()
                    .getResourceManager()
                    .getResource(location)
                    .orElseThrow(() ->
                            new IllegalStateException("GIF not found: " + fileName)
                    );

            loadingFuture = CompletableFuture.supplyAsync(() -> {
                GifSequence sequence = null;

                try {
                    if (disposed) {
                        return null;
                    }

                    InputStream input = resource.open();
                    sequence = new GifSequence(input);

                    BufferedImage first = sequence.nextFrame();

                    if (first == null) {
                        throw new IllegalStateException(
                                "GIF contains no frames: " + fileName
                        );
                    }

                    BufferedImage firstCopy = copyImage(first);

                    PreparedGif prepared = new PreparedGif(
                            sequence,
                            firstCopy,
                            sequence.getLastDelay()
                    );

                    if (disposed) {
                        prepared.close();
                        return null;
                    }

                    sequence = null;
                    return prepared;

                } catch (Exception e) {
                    if (sequence != null) {
                        try {
                            sequence.close();
                        } catch (Exception ignored) {
                        }
                    }

                    throw new RuntimeException(
                            "Failed to load GIF: " + fileName,
                            e
                    );
                }
            }, gifLoader);

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    private PreparedGif takePreparedGif() {
        if (loadingFuture == null || !loadingFuture.isDone()) {
            return null;
        }

        CompletableFuture<PreparedGif> completed = loadingFuture;
        loadingFuture = null;

        try {
            PreparedGif prepared = completed.join();

            if (prepared == null || disposed || finished) {
                if (prepared != null) {
                    prepared.close();
                }
                return null;
            }

            return prepared;

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
            return null;
        }
    }

    private void startPreparedGif(PreparedGif prepared) {
        if (prepared == null || disposed || finished) {
            if (prepared != null) {
                prepared.close();
            }
            return;
        }

        gif = prepared.sequence;


        uploadFrame(prepared.firstFrame);

        long now = System.nanoTime();
        long delayNanos = Math.max(10, prepared.delay) * 1_000_000L;

        if (!soundStarted) {
            stopMinecraftMusic();
            IntroAnimMod.playIntroSound();
            soundStarted = true;
            nextFrameTime = now + delayNanos;
        } else {
            // Сохраняем общую временную шкалу между GIF.
            nextFrameTime = Math.max(nextFrameTime, now) + delayNanos;
        }

        frameStream = new FrameStream(gif);
        startFrameDecoder(frameStream);

        requestNextGif();
    }


    private void startFrameDecoder(FrameStream stream) {
        frameDecoder.execute(() -> {
            try {
                while (!disposed && !finished && !stream.cancelled) {
                    BufferedImage frame = stream.sequence.nextFrame();

                    if (frame == null) {
                        stream.ended = true;
                        return;
                    }

                    BufferedImage frameCopy = copyImage(frame);
                    FrameData data = new FrameData(
                            frameCopy,
                            stream.sequence.getLastDelay()
                    );

                    while (!disposed && !finished && !stream.cancelled) {
                        if (stream.frames.offer(data, 100, TimeUnit.MILLISECONDS)) {
                            break;
                        }
                    }
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                stream.ended = true;
            } catch (Exception e) {
                stream.error = e;
                stream.ended = true;
            }
        });
    }

    private void updateFrame() {
        if (finished || disposed) {
            return;
        }

        try {
            long now = System.nanoTime();

            if (gif == null) {
                PreparedGif prepared = takePreparedGif();
                if (prepared != null) {
                    startPreparedGif(prepared);
                }
                return;
            }

            if (now < nextFrameTime) {
                return;
            }

            BufferedImage latestFrame = null;


            while (!finished && gif != null && now >= nextFrameTime) {
                FrameData frame = frameStream.frames.poll();

                if (frame == null) {
                    break;
                }

                latestFrame = frame.image;
                nextFrameTime += Math.max(10, frame.delay) * 1_000_000L;
                now = System.nanoTime();
            }

            if (latestFrame != null) {
                uploadFrame(latestFrame);
            }


            if (frameStream.ended && frameStream.frames.isEmpty()
                    && System.nanoTime() >= nextFrameTime) {

                if (frameStream.error != null) {
                    throw new RuntimeException(
                            "GIF frame decoding failed",
                            frameStream.error
                    );
                }

                PreparedGif prepared = takePreparedGif();

                if (prepared == null) {
                    if (loadingFuture == null && currentGif >= GIF_FILES.length) {
                        closeCurrentGif();
                        finishIntro();
                    }
                    return;
                }

                closeCurrentGif();
                startPreparedGif(prepared);

            } else if (frameStream.error != null) {
                throw new RuntimeException(
                        "GIF frame decoding failed",
                        frameStream.error
                );
            }

        } catch (Exception e) {
            e.printStackTrace();
            finishIntro();
        }
    }

    private void uploadFrame(BufferedImage frame) {
        if (dynamicTexture == null || disposed || frame == null) {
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
        if (finished) {
            return;
        }

        finished = true;

        if (soundStarted) {
            IntroAnimMod.stopIntroSound();
            soundStarted = false;
        }

        closeCurrentGif();

        Minecraft.getInstance().setScreen(new TitleScreen());
    }

    private void closeCurrentGif() {
        if (frameStream != null) {
            frameStream.cancelled = true;
            frameStream.frames.clear();
            frameStream = null;
        }

        if (gif != null) {
            try {
                gif.close();
            } catch (Exception e) {
                e.printStackTrace();
            }
            gif = null;
        }
    }

    private void stopLoader() {
        disposed = true;

        if (frameStream != null) {
            frameStream.cancelled = true;
            frameStream.frames.clear();
        }

        if (loadingFuture != null) {
            CompletableFuture<PreparedGif> future = loadingFuture;
            loadingFuture = null;

            if (future.isDone() && !future.isCompletedExceptionally()
                    && !future.isCancelled()) {
                PreparedGif prepared = future.getNow(null);
                if (prepared != null) {
                    prepared.close();
                }
            }

            future.cancel(true);
        }

        gifLoader.shutdownNow();
        frameDecoder.shutdownNow();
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

    private static BufferedImage copyImage(BufferedImage source) {
        BufferedImage copy = new BufferedImage(
                source.getWidth(),
                source.getHeight(),
                BufferedImage.TYPE_INT_ARGB
        );

        Graphics2D graphics = copy.createGraphics();
        graphics.setComposite(AlphaComposite.Src);
        graphics.drawImage(source, 0, 0, null);
        graphics.dispose();

        return copy;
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

    private static class FrameData {
        private final BufferedImage image;
        private final int delay;

        private FrameData(BufferedImage image, int delay) {
            this.image = image;
            this.delay = delay;
        }
    }

    private static class FrameStream {
        private final GifSequence sequence;
        private final ArrayBlockingQueue<FrameData> frames =
                new ArrayBlockingQueue<>(FRAME_QUEUE_CAPACITY);

        private volatile boolean ended = false;
        private volatile boolean cancelled = false;
        private volatile Throwable error;

        private FrameStream(GifSequence sequence) {
            this.sequence = sequence;
        }
    }

    private static class GifSequence {
        private final InputStream input;
        private final ImageInputStream imageInput;
        private final ImageReader reader;
        private final BufferedImage canvas;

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
                throw new IllegalStateException("Cannot open GIF image stream");
            }

            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);

            if (!readers.hasNext()) {
                imageInput.close();
                input.close();
                throw new IllegalStateException("No GIF reader found");
            }

            reader = readers.next();
            reader.setInput(imageInput, false, false);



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
            BufferedImage frame;

            try {
                frame = reader.read(frameIndex);
            } catch (IndexOutOfBoundsException endOfGif) {
                return null;
            }

            if (frame == null) {
                return null;
            }

            IIOMetadata metadata = reader.getImageMetadata(frameIndex);

            IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(
                    "javax_imageio_gif_image_1.0"
            );

            IIOMetadataNode descriptor = findNode(root, "ImageDescriptor");
            IIOMetadataNode control = findNode(root, "GraphicControlExtension");

            int left = getInt(descriptor, "imageLeftPosition", 0);
            int top = getInt(descriptor, "imageTopPosition", 0);

            int delay = getInt(control, "delayTime", 1);
            lastDelay = Math.max(1, delay) * 10;

            String disposal = getString(
                    control,
                    "disposalMethod",
                    "none"
            );

            applyPreviousDisposal();

            BufferedImage snapshot = null;

            if ("restoreToPrevious".equals(disposal)) {
                snapshot = copyImage(canvas);
            }

            Graphics2D graphics = canvas.createGraphics();
            graphics.setComposite(AlphaComposite.SrcOver);
            graphics.drawImage(frame, left, top, null);
            graphics.dispose();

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
            Graphics2D graphics = canvas.createGraphics();

            if ("restoreToBackgroundColor".equals(previousDisposal)) {
                graphics.setComposite(AlphaComposite.Clear);
                graphics.fillRect(
                        previousLeft,
                        previousTop,
                        previousWidth,
                        previousHeight
                );

            } else if ("restoreToPrevious".equals(previousDisposal)
                    && previousSnapshot != null) {
                graphics.setComposite(AlphaComposite.Src);
                graphics.drawImage(previousSnapshot, 0, 0, null);
                previousSnapshot = null;
            }

            graphics.dispose();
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

                    IIOMetadataNode result = findNode(node, name);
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
                return Integer.parseInt(node.getAttribute(attribute));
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

            return value == null || value.isEmpty() ? fallback : value;
        }

        void close() throws Exception {
            reader.dispose();
            imageInput.close();
            input.close();
        }
    }
}
