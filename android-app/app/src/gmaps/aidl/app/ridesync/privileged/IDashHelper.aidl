package app.ridesync.privileged;

import android.os.Bundle;
import android.os.IBinder;
import android.view.Surface;

interface IDashHelper {
    void destroy() = 16777114;
    void setClient(IBinder client) = 1;
    int createDisplay(in Surface surface, int width, int height, int dpi) = 2;
    String launchMaps(int displayId) = 3;
    String mapsTask() = 4;
    String moveTask(int taskId, int displayId) = 5;
    String stopMaps() = 6;
    boolean setPanel(boolean on) = 7;
    Bundle feed() = 8;
    void release() = 9;
    void setDataConsent(boolean calls, boolean media) = 10;
    void mediaAction(int action) = 11;
    void key(int code) = 12;
    boolean mapsOwnsDisplay() = 13;
    boolean resumeMaps() = 14;
    String startNavigation(int displayId, String destination) = 15;
}
