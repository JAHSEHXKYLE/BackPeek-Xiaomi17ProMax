package com.xiaomieyes.rear;

import android.os.IBinder;

interface IRearShellService {
    void destroy() = 16777114;
    String execCommand(String cmd) = 1;
    int detectRearDisplayId() = 2;
    boolean launchOnDisplay(int displayId, String component) = 3;
    boolean setRearWakeLock(IBinder owner, int displayId, boolean hold) = 4;
    boolean wakeDisplay(int displayId) = 5;
    boolean sleepDisplay(int displayId) = 6;
    int isDisplayInteractive(int displayId) = 7;
    boolean moveTaskToDisplay(int taskId, int displayId) = 8;
    boolean isPackageForegroundOnDisplay(int displayId, String packageName) = 9;
    boolean stopXiaomiSubScreenIfUnder() = 10;
    boolean restoreXiaomiSubScreen(int displayId) = 11;
}
