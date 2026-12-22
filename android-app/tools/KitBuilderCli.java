package org.lanrender.offlinekit;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Desktop test harness for KitBuilder. Not included in the APK.
 * Usage: java -cp classes:json.jar org.lanrender.offlinekit.KitBuilderCli out.zip kitDir tmpDir
 */
public final class KitBuilderCli {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("usage: KitBuilderCli <out.zip> <kitDir> <tmpDir>");
            System.exit(2);
        }
        final File out = new File(args[0]);
        final File kitDir = new File(args[1]);
        final File tmpDir = new File(args[2]);
        final long start = System.currentTimeMillis();
        final long[] lastPrint = {0};
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 20)) {
            KitBuilder.build(os, tmpDir, kitDir, new KitBuilder.Progress() {
                public void update(String phase, long doneBytes, long totalBytes, int doneFiles, int totalFiles) {
                    long now = System.currentTimeMillis();
                    if (now - lastPrint[0] > 2000 || doneFiles >= totalFiles) {
                        lastPrint[0] = now;
                        String pct = totalBytes > 0 ? String.format(Locale.US, "%.1f%%", doneBytes * 100.0 / totalBytes) : "--";
                        System.out.println(phase + " " + doneFiles + "/" + totalFiles + " " + pct + " ("
                                + (doneBytes >> 20) + "/" + (totalBytes >> 20) + " MiB)");
                    }
                }
            }, new KitBuilder.CancelCheck() {
                public boolean isCancelled() {
                    return false;
                }
            });
        }
        System.out.println("done in " + ((System.currentTimeMillis() - start) / 1000) + "s, " + out.length() + " bytes");
    }
}
