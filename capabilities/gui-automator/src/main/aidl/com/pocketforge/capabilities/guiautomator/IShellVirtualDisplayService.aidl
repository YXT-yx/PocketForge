package com.pocketforge.capabilities.guiautomator;

import android.view.Surface;

interface IShellVirtualDisplayService {
    String createDisplay(int width, int height, int dpi, in Surface surface) = 1;
    String resizeAndSetSurface(int displayId, int width, int height, int dpi, in Surface surface) = 2;
    String releaseDisplay(int displayId) = 3;
    String injectTap(int displayId, float x, float y) = 4;
    String injectSwipe(int displayId, float startX, float startY, float endX, float endY, int durationMs) = 5;
    String injectKeyEvent(int displayId, int keyCode) = 6;
    boolean moveTaskToDisplay(int taskId, int displayId) = 7;
    String execShell(String command) = 8;
    String getDiagnostics() = 9;
    String injectText(int displayId, String text, boolean pressEnter) = 10;
    String dumpDisplayNodesJson(int displayId) = 11;
    void destroy() = 16777114;
}
