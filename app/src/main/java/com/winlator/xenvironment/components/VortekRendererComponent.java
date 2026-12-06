package com.winlator.xenvironment.components;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;
import android.view.WindowManager;

import androidx.annotation.Keep;

import com.winlator.contentdialog.VortekConfigDialog;
import com.winlator.core.GPUHelper;
import com.winlator.core.GeneralComponents;
import com.winlator.core.KeyValueSet;
import com.winlator.renderer.GPUImage;
import com.winlator.wc3.LauncherConfig;
import com.winlator.xconnector.ConnectedClient;
import com.winlator.xconnector.ConnectionHandler;
import com.winlator.xconnector.RequestHandler;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xconnector.XConnectorEpoll;
import com.winlator.xconnector.XInputStream;
import com.winlator.xenvironment.EnvironmentComponent;
import com.winlator.xserver.Drawable;
import com.winlator.xserver.Window;
import com.winlator.xserver.XServer;

import java.io.IOException;

public class VortekRendererComponent extends EnvironmentComponent implements ConnectionHandler, RequestHandler {
    private static final byte REQUEST_CODE_CREATE_CONTEXT = 1;
    private static final byte REQUEST_CODE_SEND_EXTRA_DATA = 2;
    public static final short IMAGE_CACHE_SIZE = 256;
    public static final int VK_MAX_VERSION = GPUHelper.vkMakeVersion(1, 3, 128);
    private final XServer xServer;
    private final UnixSocketConfig socketConfig;
    private XConnectorEpoll connector;
    private final Options options;

    static {
        System.loadLibrary("vortekrenderer");
    }

    public static class Options {
        public int vkMaxVersion = VK_MAX_VERSION;
        public short maxDeviceMemory = 0;
        public short imageCacheSize = IMAGE_CACHE_SIZE;
        public byte resourceMemoryType = 0;
        public byte presentMode = (byte)VortekConfigDialog.DEFAULT_PRESENT_MODE.ordinal();
        public short maxFramerate = 0;
        /**
         * 设备当前显示模式的刷新率（Hz），0 表示取不到。
         *
         * <p>native 侧原先在「FIFO + 帧率 0」时硬编码 60 来模拟 vsync，导致 120Hz 屏也
         * 只能跑到 60；改成跟随这个值后，FIFO 才真的是"跟随屏幕"。
         */
        public short displayRefreshRate = 0;
        public String[] exposedDeviceExtensions = null;
        public String libvulkanPath = null;

        public static Options fromKeyValueSet(Context context, KeyValueSet config) {
            Options options = new Options();
            // 先取刷新率：即使配置为空也要拿到，FIFO 的节流频率依赖它
            options.displayRefreshRate = queryDisplayRefreshRate(context);
            if (config == null || config.isEmpty()) return options;

            String exposedDeviceExtensions = config.get("exposedDeviceExtensions", "all");
            if (!exposedDeviceExtensions.isEmpty() && !exposedDeviceExtensions.equals("all")) {
                options.exposedDeviceExtensions = exposedDeviceExtensions.split("\\|");
            }

            String vkMaxVersion = config.get("vkMaxVersion", VortekConfigDialog.DEFAULT_VK_MAX_VERSION);
            if (!vkMaxVersion.equals(VortekConfigDialog.DEFAULT_VK_MAX_VERSION)) {
                String[] parts = vkMaxVersion.split("\\.");
                options.vkMaxVersion = GPUHelper.vkMakeVersion(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), 128);
            }

            options.maxDeviceMemory = (short)config.getInt("maxDeviceMemory");
            options.imageCacheSize = (short)config.getInt("imageCacheSize", VortekRendererComponent.IMAGE_CACHE_SIZE);
            options.resourceMemoryType = (byte)config.getInt("resourceMemoryType");
            options.presentMode = (byte)config.getInt("presentMode", VortekConfigDialog.DEFAULT_PRESENT_MODE.ordinal());
            options.maxFramerate = (short)config.getInt("framerate");
            options.displayRefreshRate = queryDisplayRefreshRate(context);

            // 启动器的「解锁帧率」开关：即便容器里存着 FIFO / 60，也强制走不节流的 MAILBOX
            if (isFpsUnlocked(config)) {
                options.presentMode = (byte)LauncherConfig.VORTEK_PRESENT_MODE_MAILBOX;
                options.maxFramerate = 0;
            }

            String adrenotoolsDriver = config.get("adrenotoolsDriver");
            options.libvulkanPath = GeneralComponents.getDefinitivePath(GeneralComponents.Type.ADRENOTOOLS_DRIVER, context, adrenotoolsDriver);
            return options;
        }

        /** 配置里是否带着「解锁帧率」标记（纯 Java，便于单测）。 */
        static boolean isFpsUnlocked(KeyValueSet config) {
            return config != null && config.getBoolean(LauncherConfig.VORTEK_KEY_UNLOCK_FPS);
        }

        /**
         * 读取设备当前显示模式的刷新率。
         *
         * <p>取不到时返回 0，由 native 侧回退到 60，避免除零。
         */
        static short queryDisplayRefreshRate(Context context) {
            if (context == null) return 0;
            Display display = null;
            DisplayManager displayManager = (DisplayManager)context.getSystemService(Context.DISPLAY_SERVICE);
            if (displayManager != null) display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display = context.getDisplay();
            if (display == null) {
                WindowManager windowManager = (WindowManager)context.getSystemService(Context.WINDOW_SERVICE);
                if (windowManager != null) display = windowManager.getDefaultDisplay();
            }
            if (display == null) return 0;

            Display.Mode mode = display.getMode();
            float refreshRate = mode != null ? mode.getRefreshRate() : display.getRefreshRate();
            short result = refreshRate > 0 ? (short)Math.round(refreshRate) : 0;
            android.util.Log.i("VortekCtx", "displayRefreshRate=" + result
                + " mode=" + (mode != null ? mode.getModeId() : -1) + " raw=" + refreshRate);
            return result;
        }
    }

    public VortekRendererComponent(XServer xServer, UnixSocketConfig socketConfig, Options options) {
        this.xServer = xServer;
        this.socketConfig = socketConfig;
        this.options = options;

        String nativeLibraryDir = xServer.activity.getApplicationInfo().nativeLibraryDir;
        initVulkanWrapper(nativeLibraryDir, options.libvulkanPath);
    }

    @Override
    public void start() {
        if (connector != null) return;
        connector = new XConnectorEpoll(socketConfig, this, this);
        connector.setInitialInputBufferCapacity(8);
        connector.setInitialOutputBufferCapacity(0);
        connector.start();
    }

    @Override
    public void stop() {
        if (connector != null) {
            connector.destroy();
            connector = null;
        }
    }

    @Keep
    private short getWindowWidth(int windowId) {
        Window window = xServer.windowManager.getWindow(windowId);
        return window != null ? window.getWidth() : 0;
    }

    @Keep
    private short getWindowHeight(int windowId) {
        Window window = xServer.windowManager.getWindow(windowId);
        return window != null ? window.getHeight() : 0;
    }

    @Keep
    private long getWindowHardwareBuffer(int windowId, boolean useHALPixelFormatBGRA8888) {
        Window window = xServer.windowManager.getWindow(windowId);
        if (window != null) {
            GPUImage texture = GPUImage.createOrObtain(xServer, window.getContent(), false, useHALPixelFormatBGRA8888);
            return texture.getHardwareBufferPtr();
        }
        return 0;
    }

    @Keep
    private void updateWindowContent(int windowId) {
        Window window = xServer.windowManager.getWindow(windowId);
        if (window != null) {
            Drawable drawable = window.getContent();
            synchronized (drawable.renderLock) {
                drawable.forceUpdate();
            }
        }
    }

    @Override
    public void handleConnectionShutdown(ConnectedClient client) {
        if (client.getTag() != null) {
            long contextPtr = (long)client.getTag();
            destroyVkContext(contextPtr);
        }
    }

    @Override
    public void handleNewConnection(ConnectedClient client) {}

    @Override
    public boolean handleRequest(ConnectedClient client) throws IOException {
        XInputStream inputStream = client.getInputStream();
        if (inputStream.available() < 8) return false;
        int requestCode = inputStream.readInt();
        int requestLength = inputStream.readInt();

        if (requestCode == REQUEST_CODE_CREATE_CONTEXT) {
            long contextPtr = createVkContext(client.fd, options);
            if (contextPtr > 0) {
                client.setTag(contextPtr);
            }
            else connector.killConnection(client);
        }
        else if (requestCode > Short.MAX_VALUE && (requestCode >> 16) == REQUEST_CODE_SEND_EXTRA_DATA) {
            int requestId = requestCode & 0xffff;
            long contextPtr = (long)client.getTag();
            boolean success = handleExtraDataRequest(contextPtr, requestId, requestLength);
            if (!success) throw new IOException("Failed to handle extra data request.");
        }

        return true;
    }

    private native long createVkContext(int clientFd, Options options);

    private native void destroyVkContext(long contextPtr);

    private native void initVulkanWrapper(String nativeLibraryDir, String libvulkanPath);

    private native boolean handleExtraDataRequest(long contextPtr, int requestCode, int requestLength);
}
