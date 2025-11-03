package apps;

import main.CpuWindowWithMouse;
import main.MouseDelta;
import java.nio.ByteBuffer;

public class TestApp implements AppInterface {
    @Override
    public void update() {

    }

    @Override
    public void onMouseDelta(MouseDelta ev) {

    }

    @Override
    public void onMousePos(double x, double y) {

    }

    @Override
    public void initRender(int width, int height) { }

    @Override
    public void render(ByteBuffer target, int width, int height) {
        // simple gradient demo
        int stride = width * 4;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int o = y * stride + x * 4;
                int r = (x * 255) / Math.max(1, width - 1);
                int g = (y * 255) / Math.max(1, height - 1);
                int b = 128;
                target.put(o,     (byte) r);
                target.put(o + 1, (byte) g);
                target.put(o + 2, (byte) b);
                target.put(o + 3, (byte) 255);
            }
        }
    }
}
