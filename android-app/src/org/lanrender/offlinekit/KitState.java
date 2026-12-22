package org.lanrender.offlinekit;

/** Last known kit-building state, shared by the service and the activity. */
final class KitState {
    static volatile boolean running;
    static volatile boolean launching;
    static volatile boolean finished;
    static volatile boolean success;
    static volatile boolean cancelRequested;
    static volatile String phase = "";
    static volatile String error = "";
    static volatile long doneBytes;
    static volatile long totalBytes;
    static volatile int doneFiles;
    static volatile int totalFiles;

    private KitState() {
    }

    static void reset() {
        launching = false;
        running = false;
        cancelRequested = false;
        finished = false;
        success = false;
        error = "";
        phase = "";
        doneBytes = 0;
        totalBytes = 0;
        doneFiles = 0;
        totalFiles = 0;
    }

    static void startRun() {
        reset();
        launching = false;
        running = true;
        phase = "Starting...";
    }

    static void finishSuccess() {
        running = false;
        finished = true;
        success = true;
        cancelRequested = false;
        phase = "Done";
    }

    static void finishError(String message) {
        running = false;
        finished = true;
        success = false;
        cancelRequested = false;
        error = message == null ? "Stopped." : message;
        phase = "Stopped";
    }
}
