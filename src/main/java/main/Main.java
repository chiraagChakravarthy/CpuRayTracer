package main;

import apps.TestApp;

public class Main {
    public static void main(String[] args) {
        TestApp app = new TestApp();
        CpuWindowWithMouse window = new CpuWindowWithMouse(app);
        window.run();
    }
}
