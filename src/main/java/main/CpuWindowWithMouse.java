package main;

import apps.AppInterface;
import apps.TestApp;

import java.util.concurrent.atomic.AtomicLong;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;
import org.lwjgl.opengl.GL;
import java.nio.ByteBuffer;

/**
 * LWJGL window with robust mouse capture / un-capture semantics.
 * Provides a clean interface for an "application" that receives mouse input
 * either as deltas (captured) or as absolute position (uncaptured).
 */
public class CpuWindowWithMouse {

    // ========= Config =========
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final double FIXED_HZ = 120.0;
    private static final boolean RECAPTURE_ON_CLIENT_CLICK = true;

    private final AppInterface app;

    public CpuWindowWithMouse(AppInterface app) {
        this.app = app;
    }

    // ========= SPSC ring buffer =========
    public static final class MouseRingBuffer {
        private final MouseDelta[] buf;
        private final int mask;
        private final AtomicLong head = new AtomicLong(0);
        private final AtomicLong tail = new AtomicLong(0);

        MouseRingBuffer(int capacityPow2) {
            if (Integer.bitCount(capacityPow2) != 1)
                throw new IllegalArgumentException("capacity must be power of two");
            buf = new MouseDelta[capacityPow2];
            for (int i = 0; i < capacityPow2; i++) buf[i] = new MouseDelta();
            mask = capacityPow2 - 1;
        }

        void push(double dx, double dy, long t, int mods) {
            long h = head.get();
            long tTail = tail.get();
            if (h - tTail >= buf.length) tail.incrementAndGet(); // drop oldest
            int slot = (int) (h & mask);
            buf[slot].set(dx, dy, t, mods);
            head.lazySet(h + 1);
        }

        interface Consumer {
            void onDelta(MouseDelta ev);
        }

        void drainTo(Consumer c) {
            long tTail = tail.get(), h = head.get();
            while (tTail < h) c.onDelta(buf[(int) (tTail++ & mask)]);
            tail.lazySet(tTail);
        }
    }

    // ========= Window/Input State =========
    private long window = NULL;

    private final MouseRingBuffer mouseRB = new MouseRingBuffer(1 << 12);
    private boolean desiredCaptured = true;
    private boolean actuallyCaptured = false;
    private boolean focused = false;
    private boolean cursorInWindow = false;

    private volatile boolean suppressNextDelta = false;
    private double lastX = Double.NaN, lastY = Double.NaN;
    private int modState = 0;

    // ========= Run =========
    public void run() {
        if (!glfwInit()) throw new IllegalStateException("GLFW init failed");

        glfwWindowHint(GLFW_CLIENT_API, GLFW_OPENGL_API);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 2);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        glfwWindowHint(GLFW_VISIBLE, GLFW_TRUE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);

        window = glfwCreateWindow(WIDTH, HEIGHT, "CPU Window + Robust Mouse Capture", NULL, NULL);
        if (window == NULL) throw new RuntimeException("createWindow failed");

        glfwMakeContextCurrent(window);
        glfwSwapInterval(0); // we run on fixed tick; present when ready
        GL.createCapabilities();

        // Callbacks
        glfwSetWindowFocusCallback(window, this::onFocus);
        glfwSetCursorEnterCallback(window, this::onCursorEnter);
        glfwSetCursorPosCallback(window, this::onCursorPos);
        glfwSetKeyCallback(window, this::onKey);
        glfwSetMouseButtonCallback(window, this::onMouseButton);
        glfwSetWindowSizeCallback(window, (w, width, height) -> {
            if (actuallyCaptured) centerCursorAndForget();
            onResize(width, height);
        });

        if (glfwRawMouseMotionSupported())
            glfwSetInputMode(window, GLFW_RAW_MOUSE_MOTION, GLFW_TRUE);

        focused = glfwGetWindowAttrib(window, GLFW_FOCUSED) == GLFW_TRUE;
        applyCaptureMode();

        final double dt = 1.0 / FIXED_HZ;
        double lastTime = glfwGetTime();

        // GL resources and app init
        queryWindowSize();
        initGLResources();
        app.initRender(backbufferW, backbufferH);

        while (!glfwWindowShouldClose(window)) {
            glfwPollEvents();

            double now = glfwGetTime();
            while (now - lastTime >= dt) {
                tick();
                lastTime += dt;
            }

            // draw current frame
            present();

            glfwWaitEventsTimeout(0.001);
        }

        destroyGLResources();
        glfwDestroyWindow(window);
        glfwTerminate();
    }

    // ========= Main tick =========
    private void tick() {
        // give the app a chance to update logic
        app.update();

        // deliver mouse data depending on capture state
        if (actuallyCaptured) {
            mouseRB.drainTo(app::onMouseDelta);
        } else {
            app.onMousePos(lastX, lastY);
        }

        // ask app to render into backbuffer
        app.render(backbuffer, backbufferW, backbufferH);
    }

    // ========= GL Backbuffer + Presentation =========
    private int texId = 0;
    private int vao = 0;
    private int vbo = 0;
    private int program = 0;
    private int backbufferW = WIDTH;
    private int backbufferH = HEIGHT;
    private ByteBuffer backbuffer;

    private void queryWindowSize() {
        int[] w = new int[1], h = new int[1];
        glfwGetWindowSize(window, w, h);
        backbufferW = Math.max(1, w[0]);
        backbufferH = Math.max(1, h[0]);
    }

    private void initGLResources() {
        // buffer
        backbuffer = ByteBuffer.allocateDirect(backbufferW * backbufferH * 4);

        // texture
        texId = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texId);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, backbufferW, backbufferH, 0, GL_RGBA, GL_UNSIGNED_BYTE, backbuffer);
        glBindTexture(GL_TEXTURE_2D, 0);

        // shaders
        String vs = "#version 150 core\n" +
                "in vec2 aPos;\n" +
                "out vec2 vUV;\n" +
                "void main(){\n" +
                "  vUV = 0.5 * (aPos + 1.0);\n" +
                "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
                "}";
        String fs = "#version 150 core\n" +
                "in vec2 vUV;\n" +
                "uniform sampler2D uTex;\n" +
                "out vec4 oColor;\n" +
                "void main(){ oColor = texture(uTex, vUV); }";
        int vsId = compileShader(GL_VERTEX_SHADER, vs);
        int fsId = compileShader(GL_FRAGMENT_SHADER, fs);
        program = glCreateProgram();
        glAttachShader(program, vsId);
        glAttachShader(program, fsId);
        glBindAttribLocation(program, 0, "aPos");
        glLinkProgram(program);
        glDeleteShader(vsId);
        glDeleteShader(fsId);

        // fullscreen tri
        float[] verts = {
                -1f, -1f,
                 3f, -1f,
                -1f,  3f
        };
        vao = glGenVertexArrays();
        glBindVertexArray(vao);
        vbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, verts, GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 2 * 4, 0);
        glBindVertexArray(0);
    }

    private int compileShader(int type, String src) {
        int id = glCreateShader(type);
        glShaderSource(id, src);
        glCompileShader(id);
        if (glGetShaderi(id, GL_COMPILE_STATUS) == GL_FALSE) {
            String log = glGetShaderInfoLog(id);
            glDeleteShader(id);
            throw new RuntimeException("Shader compile failed: " + log);
        }
        return id;
    }

    private void onResize(int width, int height) {
        backbufferW = Math.max(1, width);
        backbufferH = Math.max(1, height);
        // reallocate CPU buffer
        backbuffer = ByteBuffer.allocateDirect(backbufferW * backbufferH * 4);
        // resize texture
        glBindTexture(GL_TEXTURE_2D, texId);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, backbufferW, backbufferH, 0, GL_RGBA, GL_UNSIGNED_BYTE, backbuffer);
        glBindTexture(GL_TEXTURE_2D, 0);
        glViewport(0, 0, backbufferW, backbufferH);
        app.initRender(backbufferW, backbufferH);
    }

    private void present() {
        glViewport(0, 0, backbufferW, backbufferH);
        glDisable(GL_DEPTH_TEST);
        glClearColor(0f, 0f, 0f, 1f);
        glClear(GL_COLOR_BUFFER_BIT);

        // upload latest pixels
        glBindTexture(GL_TEXTURE_2D, texId);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        backbuffer.rewind();
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, backbufferW, backbufferH, GL_RGBA, GL_UNSIGNED_BYTE, backbuffer);

        // draw tri
        glUseProgram(program);
        glBindVertexArray(vao);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texId);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
        glUseProgram(0);
        glBindTexture(GL_TEXTURE_2D, 0);

        glfwSwapBuffers(window);
    }

    private void destroyGLResources() {
        if (vbo != 0) glDeleteBuffers(vbo);
        if (vao != 0) glDeleteVertexArrays(vao);
        if (program != 0) glDeleteProgram(program);
        if (texId != 0) glDeleteTextures(texId);
    }

    // ========= Input mode handling =========
    private void applyCaptureMode() {
        final boolean canCapture = focused;
        final boolean want = desiredCaptured;
        final int newMode = (want && canCapture) ? GLFW_CURSOR_DISABLED : GLFW_CURSOR_NORMAL;

        glfwSetInputMode(window, GLFW_CURSOR, newMode);
        actuallyCaptured = (newMode == GLFW_CURSOR_DISABLED);

        lastX = Double.NaN;
        lastY = Double.NaN;
        suppressNextDelta = true;

        if (focused) centerCursorAndForget();
    }

    private void forceRecaptureNow() {
        if (!desiredCaptured) return;
        applyCaptureMode();
    }

    // ========= Callbacks =========
    private void onFocus(long win, boolean isFocused) {
        focused = isFocused;

        if (!focused) {
            if (actuallyCaptured) {
                glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
                actuallyCaptured = false;
                centerCursorAndForget();
            }
        } else {
            if (desiredCaptured) applyCaptureMode();
        }
    }

    private void onCursorEnter(long win, boolean entered) {
        cursorInWindow = entered;
        lastX = Double.NaN;
        lastY = Double.NaN;
        suppressNextDelta = true;
    }

    private void onCursorPos(long win, double x, double y) {
        if (suppressNextDelta) {
            lastX = x;
            lastY = y;
            suppressNextDelta = false;
            return;
        }
        if (Double.isNaN(lastX)) {
            lastX = x;
            lastY = y;
            return;
        }

        double dx = x - lastX;
        double dy = y - lastY;
        lastX = x;
        lastY = y;

        if (!focused) return;

        if (actuallyCaptured)
            mouseRB.push(dx, dy, System.nanoTime(), modState);
    }

    private void onKey(long win, int key, int scancode, int action, int mods) {
        if (action == GLFW_PRESS || action == GLFW_REPEAT)
            modState = mods;

        if (key == GLFW_KEY_ESCAPE) return;

        if (action == GLFW_PRESS && key == GLFW_KEY_K) {
            desiredCaptured = !desiredCaptured;
            applyCaptureMode();
        }
    }

    private void onMouseButton(long win, int button, int action, int mods) {
        if (action != GLFW_PRESS) return;
        if (RECAPTURE_ON_CLIENT_CLICK && focused && desiredCaptured && !actuallyCaptured)
            forceRecaptureNow();
    }

    // ========= Helpers =========
    private void getWindowCenter(double[] cx, double[] cy) {
        int[] w = new int[1], h = new int[1];
        glfwGetWindowSize(window, w, h);
        cx[0] = w[0] * 0.5;
        cy[0] = h[0] * 0.5;
    }

    private void centerCursorAndForget() {
        if (!focused) return;
        double[] cx = new double[1], cy = new double[1];
        getWindowCenter(cx, cy);
        suppressNextDelta = true;
        glfwSetCursorPos(window, cx[0], cy[0]);
        lastX = Double.NaN;
        lastY = Double.NaN;
    }

    public static void main(String[] args) {
        AppInterface app = new TestApp();
        new CpuWindowWithMouse(app).run();
    }
}
