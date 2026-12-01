package com.xiaomieyes.rear;

interface IRearShellService {
    void destroy() = 16777114;
    String execCommand(String cmd) = 1;
    int detectRearDisplayId() = 2;
    boolean launchOnDisplay(int displayId, String component) = 3;
}
