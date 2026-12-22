package app.op13.desktop;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import app.op13.desktop.IDeskEvents;
interface IDeskHelper {
    void destroy() = 16777114; // called by Shizuku
    List<Bundle> tasks(int displayId) = 1;
    void focus(int taskId, int displayId) = 2;
    void minimize(int taskId) = 3;
    void setBounds(int taskId, in Rect bounds) = 4;
    void close(int taskId) = 5;
    void fullscreen(int taskId) = 6;
    void setDensity(int displayId, int dpi) = 8;
    void radio(String which, boolean on) = 9;
    void lockPhone() = 10;
    void bindLife(IBinder token) = 12;
    boolean canHostApps(int displayId) = 13;
    int createScreen(in Surface surface, int width, int height, int dpi) = 14;
    void releaseScreen() = 15;
    oneway void motion(in MotionEvent e, int displayId) = 16;
    oneway void press(in MotionEvent e, int displayId, int button) = 17;
    oneway void key(in KeyEvent e, int displayId) = 18;
    void listen(IDeskEvents events) = 19;
    long idleMs() = 20; // time since the last mouse or key event on the desktop, or -1 when unknown
    void nightMode(boolean on) = 21;
    oneway void pointerMove(float dx, float dy) = 22;
    oneway void pointerButton(int button, boolean down) = 23;
    oneway void pointerScroll(float h, float v) = 24;
    void configure(in Bundle settings) = 25;
    void record(boolean on) = 26;
    void setScreen(in Surface surface, int width, int height, int dpi) = 27;
    void grab(boolean on) = 28;
    void monitorMode(int displayId, int width, int height, float hz) = 29;
    boolean audioRoute(int type, String address) = 30;
    void forceStop(String pkg) = 31;
    boolean mirrorPhone(in Surface surface, int width, int height) = 32;
    oneway void phoneMotion(in MotionEvent e) = 33;
    oneway void phoneKey(in KeyEvent e) = 34;
    void viewerSize(int width, int height, int dpi) = 35;
    int[] barColors(int displayId, in int[] rects) = 36; // left, top, right, bottom of each; answers the main colour of each
    boolean hotspot(boolean on) = 37;
    boolean hotspotOn() = 38;
    void dnd(boolean on) = 39;
    Bundle stats() = 40;
    Bitmap snapshot(int taskId, int width) = 41;
}
