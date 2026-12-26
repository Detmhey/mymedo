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


    private static final int FRAME_RATE = 30;

    private static final int[] GIF_FRAME_COUNTS = {
            300, 300, 300, 300, 300, 300, 300, 120
    };

    private static final int TOTAL_FRAME_COUNT = 2220;
    private static final long TOTAL_DURATION_NANOS =
            (TOTAL_FRAME_COUNT * 1_000_000_000L) / FRAME_RATE;

    // Небольшой запас готовых кадров, чтобы декодер успевал за 30 FPS.
    private static final int FRAME_QUEUE_CAPACITY = 6;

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


    private long timelineStartNanos = 0L;
    private int activeGifIndex = -1;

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


    private void requestNextGif() {
        if (disposed || finished || loadingFuture != null) {
            return;
        }

        if (currentGif >= GIF_FILES.length) {
            return;
        }

        int gifIndex = currentGif++;
        String fileName = GIF_FILES[gifIndex];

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


                    // здесь, в потоке загрузчика, а не в render-потоке Minecraft.
                    NativeImage firstPrepared = convertToNativeImage(first);

                    PreparedGif prepared = new PreparedGif(
                            sequence,
                            firstPrepared,
                            gifIndex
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
        activeGifIndex = prepared.gifIndex;

  
        NativeImage firstFrame = prepared.firstFrame;
        prepared.firstFrame = null;
        uploadFrame(firstFrame);

        if (!soundStarted) {

            stopMinecraftMusic();
            timelineStartNanos = System.nanoTime();
            IntroAnimMod.playIntroSound();
            soundStarted = true;
        }

        frameStream = new FrameStream(gif);
        startFrameDecoder(frameStream);
        requestNextGif();
    }

    private static long getFirstGlobalFrame(int gifIndex) {
        long frame = 0L;
        for (int i = 0; i < gifIndex; i++) {
            frame += GIF_FRAME_COUNTS[i];
        }
        return frame;
    }

    private static int getGifIndexForGlobalFrame(long globalFrame) {
        long remaining = globalFrame;
        for (int i = 0; i < GIF_FRAME_COUNTS.length; i++) {
            if (remaining < GIF_FRAME_COUNTS[i]) {
                return i;
            }
            remaining -= GIF_FRAME_COUNTS[i];
        }
        return GIF_FRAME_COUNTS.length;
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


                    NativeImage preparedFrame = convertToNativeImage(frame);
                    FrameData data = new FrameData(
                            preparedFrame,
                            stream.sequence.getLastFrameIndex()
                    );

                    while (!disposed && !finished && !stream.cancelled) {
                        if (stream.frames.offer(data, 100, TimeUnit.MILLISECONDS)) {
                            data = null;
                            break;
                        }
                    }
                    if (data != null) {
                        data.image.close();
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

            if (!soundStarted) {
                return;
            }

            long elapsed = Math.max(0L, now - timelineStartNanos);
            if (elapsed >= TOTAL_DURATION_NANOS) {
                finishIntro();
                return;
            }

            long globalFrame = (elapsed * FRAME_RATE) / 1_000_000_000L;
            int wantedGif = getGifIndexForGlobalFrame(globalFrame);

            if (wantedGif >= GIF_FILES.length) {
                finishIntro();
                return;
            }

            if (wantedGif != activeGifIndex) {
                PreparedGif prepared = takePreparedGif();
                if (prepared == null) {

                    return;
                }

                if (prepared.gifIndex != wantedGif) {
                    prepared.close();
                    throw new IllegalStateException(
                            "Unexpected GIF order. Expected " + wantedGif
                                    + ", got " + prepared.gifIndex
                    );
                }

                closeCurrentGif();
                startPreparedGif(prepared);
            }

            long firstFrame = getFirstGlobalFrame(activeGifIndex);
            int localTargetFrame = (int) Math.max(
                    0L,
                    Math.min(
                            GIF_FRAME_COUNTS[activeGifIndex] - 1L,
                            globalFrame - firstFrame
                    )
            );

            NativeImage latestDueFrame = null;
            FrameData data;
            while ((data = frameStream.frames.peek()) != null
                    && data.frameIndex <= localTargetFrame) {
                data = frameStream.frames.poll();
                if (data == null) {
                    break;
                }

                if (latestDueFrame != null) {
                    latestDueFrame.close();
                }
                latestDueFrame = data.image;
            }

            if (latestDueFrame != null) {
                uploadFrame(latestDueFrame);
            }

            if (frameStream.error != null) {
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

    private void uploadFrame(NativeImage frame) {
        if (frame == null) {
            return;
        }

        if (dynamicTexture == null || disposed) {
            frame.close();
            return;
        }


        NativeImage previous = dynamicTexture.getPixels();
        dynamicTexture.setPixels(frame);
        dynamicTexture.upload();

        if (previous != null && previous != frame) {
            previous.close();
        }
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
            FrameData queued;
            while ((queued = frameStream.frames.poll()) != null) {
                queued.image.close();
            }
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
            FrameData queued;
            while ((queued = frameStream.frames.poll()) != null) {
                queued.image.close();
            }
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

    private static NativeImage convertToNativeImage(BufferedImage source) {
        NativeImage result = new NativeImage(
                GIF_WIDTH,
                GIF_HEIGHT,
                false
        );

        try {
            int width = Math.min(source.getWidth(), GIF_WIDTH);
            int height = Math.min(source.getHeight(), GIF_HEIGHT);
            int[] row = new int[width];

            for (int y = 0; y < height; y++) {
                source.getRGB(0, y, width, 1, row, 0, width);
                for (int x = 0; x < width; x++) {
                    int argb = row[x];
                    int abgr = (argb & 0xFF00FF00)
                            | ((argb & 0x00FF0000) >>> 16)
                            | ((argb & 0x000000FF) << 16);
                    result.setPixelRGBA(x, y, abgr);
                }
            }
            return result;
        } catch (RuntimeException | Error t) {
            result.close();
            throw t;
        }
    }

    private static class PreparedGif {
        private final GifSequence sequence;
        private NativeImage firstFrame;
        private final int gifIndex;

        private PreparedGif(
                GifSequence sequence,
                NativeImage firstFrame,
                int gifIndex
        ) {
            this.sequence = sequence;
            this.firstFrame = firstFrame;
            this.gifIndex = gifIndex;
        }

        private void close() {
            if (firstFrame != null) {
                firstFrame.close();
                firstFrame = null;
            }
            try {
                sequence.close();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private static class FrameData {
        private final NativeImage image;
        private final int frameIndex;

        private FrameData(NativeImage image, int frameIndex) {
            this.image = image;
            this.frameIndex = frameIndex;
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
        private int lastFrameIndex = -1;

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

        int getLastFrameIndex() {
            return lastFrameIndex;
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

            lastFrameIndex = frameIndex;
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
