package apps;// ========= App interface =========

import main.MouseDelta;
import java.nio.ByteBuffer;

public interface AppInterface {
    void update();

    void onMouseDelta(MouseDelta ev);

    void onMousePos(double x, double y);

    /**
     * Called once at startup and again whenever the window is resized.
     * The app can reinitialize any resolution-dependent resources here.
     */
    void initRender(int width, int height);

    /**
     * Called every tick to fill the provided RGBA8 buffer of size width*height*4 bytes.
     */
    void render(ByteBuffer target, int width, int height);
}