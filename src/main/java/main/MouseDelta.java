package main;

public final class MouseDelta {
        public double dx, dy;
        public long timeNanos;
        public int mods;
        public void set(double dx, double dy, long t, int m) {
            this.dx = dx;
            this.dy = dy;
            this.timeNanos = t;
            this.mods = m;
        }
    }