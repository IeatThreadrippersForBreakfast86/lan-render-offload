package org.lanrender.offlinekit;

import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Downloads everything needed for the offline Prism instance and streams one kit ZIP.
 *
 * The ZIP contains the small Windows kit files plus prism-pack.tar. The tar holds
 * the Prism instance files, libraries, assets, Java 21, the Mojang mappings file
 * and the local performance engine mods; the A8 installer builds the last
 * NeoForge client files locally with the bundled Java.
 *
 * This class has no Android dependencies so it can also be tested on a desktop JVM.
 */
public final class KitBuilder {
    public interface Progress {
        void update(String phase, long doneBytes, long totalBytes, int doneFiles, int totalFiles);
    }

    public interface CancelCheck {
        boolean isCancelled();
    }

    public static class CancelledException extends Exception {
        public CancelledException() {
            super("Cancelled");
        }
    }

    static final String META_MC = "https://meta.prismlauncher.org/v1/net.minecraft/1.21.1.json";
    static final String META_LWJGL = "https://meta.prismlauncher.org/v1/org.lwjgl3/3.3.3.json";
    static final String META_NEO = "https://meta.prismlauncher.org/v1/net.neoforged/21.1.268.json";
    static final String ASSET_OBJECT_BASE = "https://resources.download.minecraft.net/";
    static final String NEOFORM_VERSION = "1.21.1-20240808.144430";
    static final String NEO_VERSION = "21.1.268";
    static final String INSTALLER_PATH = "libraries/net/neoforged/neoforge/" + NEO_VERSION + "/neoforge-" + NEO_VERSION + "-installer.jar";
    static final String JRE_NAME = "OpenJDK21U-jre_x64_linux_hotspot_21.0.13.1_2.tar.gz";
    static final String JRE_URL = "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/" + JRE_NAME;
    static final long JRE_SIZE = 52190567L;
    static final String JRE_SHA256 = "18f44fab9065217f3ba61d0eef8a7b5f3c3713aa7293001b0d4ac10ede3850f0";
    static final String MOJMAPS_PATH = "libraries/net/minecraft/client/" + NEOFORM_VERSION + "/client-" + NEOFORM_VERSION + "-mappings.txt";
    static final String MOJMAPS_URL = "https://piston-data.mojang.com/v1/objects/2244b6f072256667bcd9a73df124d6c58de77992/client.txt";
    static final long MOJMAPS_SIZE = 9598610L;
    static final String MOJMAPS_SHA1 = "2244b6f072256667bcd9a73df124d6c58de77992";
    static final String[] KIT_FILES = {
        "START-HERE.bat", "README.txt", "run-receiver.bat", "mmc-pack.json",
        "prism-offline.exe", "lanrender-receiver.exe", "lanrender-0.2.0.jar"
    };
    static final class PerfMod {
        final String file;
        final String url;
        final String sha1;
        final long size;
        final String source;

        PerfMod(String file, String url, String sha1, long size, String source) {
            this.file = file;
            this.url = url;
            this.sha1 = sha1;
            this.size = size;
            this.source = source;
        }
    }
    // Fixed local performance engine for the A8. The jars go into the tar under
    // instance/minecraft/performance-mods/ and the installer copies them into
    // mods/ only for local mode; Sodium owns terrain rendering and conflicts
    // with the LAN offload chunk hook.
    static final PerfMod[] PERFORMANCE_MODS = {
        new PerfMod("sodium-neoforge-0.8.15+mc1.21.1.jar",
                "https://cdn.modrinth.com/data/AANobbMI/versions/npJ9iftz/sodium-neoforge-0.8.15%2Bmc1.21.1.jar",
                "68c5a80d9b4d9a11ff585862cc2ad4b5d44f1d2e", 1298426L, "Sodium 0.8.15"),
        new PerfMod("lithium-neoforge-0.15.4+mc1.21.1.jar",
                "https://cdn.modrinth.com/data/gvQqBUqZ/versions/DDUrRVCA/lithium-neoforge-0.15.4%2Bmc1.21.1.jar",
                "97212e45c963730bbfc7c44780df99317814c21b", 774220L, "Lithium 0.15.4"),
        new PerfMod("ferritecore-7.0.3-neoforge.jar",
                "https://cdn.modrinth.com/data/uXXizFIs/versions/x7kQWVju/ferritecore-7.0.3-neoforge.jar",
                "9563692efb708b6b568df27a01ec52f6311928ef", 121559L, "FerriteCore 7.0.3"),
        new PerfMod("modernfix-neoforge-5.28.0+mc1.21.1.jar",
                "https://cdn.modrinth.com/data/nmDcB62a/versions/bxqTIGhS/modernfix-neoforge-5.28.0%2Bmc1.21.1.jar",
                "394ceee6751bb4139972337828d6b2fb61272a85", 643128L, "ModernFix 5.28.0"),
        new PerfMod("ImmediatelyFast-NeoForge-1.6.15+1.21.1.jar",
                "https://cdn.modrinth.com/data/5ZwdcRci/versions/EJzmEPZV/ImmediatelyFast-NeoForge-1.6.15%2B1.21.1.jar",
                "f991166f7c82b493481c876e3c83c9fac4159671", 368896L, "ImmediatelyFast 1.6.15"),
        new PerfMod("entityculling-neoforge-1.12.3-mc1.21.1.jar",
                "https://cdn.modrinth.com/data/NNAgCjsB/versions/pp9lpd91/entityculling-neoforge-1.12.3-mc1.21.1.jar",
                "70b0e98f8f44c7b2d00d9249a2c88b07ae2cf604", 1526850L, "EntityCulling 1.12.3"),
        new PerfMod("moreculling-neoforge-1.21.1-1.0.11.jar",
                "https://cdn.modrinth.com/data/51shyZVL/versions/ucyxnpWe/moreculling-neoforge-1.21.1-1.0.11.jar",
                "ea5ea2c826af8d8d4682d6cd867acb8e8ea983e7", 337255L, "MoreCulling 1.0.11"),
        new PerfMod("cloth-config-15.0.166-neoforge.jar",
                "https://cdn.modrinth.com/data/9s6osm5g/versions/hKRoaPL6/cloth-config-15.0.166-neoforge.jar",
                "f884a24fd4ff2f6ad94bc6524e5a03611f4eeb28", 1164704L, "Cloth Config 15.0.166"),
        new PerfMod("dynamic-fps-3.11.4+minecraft-1.21.0-neoforge.jar",
                "https://cdn.modrinth.com/data/LQ3K71Q1/versions/T238FZpQ/dynamic-fps-3.11.4%2Bminecraft-1.21.0-neoforge.jar",
                "35b17e95b2b65930116ccc83e0cc358ac1bfcf9e", 220193L, "Dynamic FPS 3.11.4")
    };
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final class TaskOrder implements Comparator<Task> {
        public int compare(Task a, Task b) {
            return a.path.compareTo(b.path);
        }
    }

    // A named class is used here because D8 8.2.2 fails on an anonymous class
    // created in a static field initializer (its EnclosingMethod has no name).
    static final Comparator<Task> TASK_ORDER = new TaskOrder();

    static final class Task {
        final String path;
        final String url;
        final String sha1;
        final String sha256;
        final long size;
        final String source;

        Task(String path, String url, String sha1, String sha256, long size, String source) {
            this.path = path;
            this.url = url;
            this.sha1 = sha1 == null ? "" : sha1;
            this.sha256 = sha256 == null ? "" : sha256;
            this.size = size;
            this.source = source;
        }
    }

    private final File tmpDir;
    private final File kitDir;
    private final Progress progress;
    private final CancelCheck cancel;
    private final ExecutorService pool = Executors.newFixedThreadPool(8);
    private final AtomicInteger doneFiles = new AtomicInteger();
    private final AtomicLong doneBytes = new AtomicLong();
    private long totalBytes;
    private int totalFiles;
    private int batchSeq;

    private KitBuilder(File tmpDir, File kitDir, Progress progress, CancelCheck cancel) {
        if (tmpDir == null || kitDir == null) {
            throw new IllegalArgumentException("tmpDir and kitDir are required");
        }
        this.tmpDir = tmpDir;
        this.kitDir = kitDir;
        this.progress = progress == null ? new Progress() {
            public void update(String phase, long doneBytes, long totalBytes, int doneFiles, int totalFiles) {
            }
        } : progress;
        this.cancel = cancel == null ? new CancelCheck() {
            public boolean isCancelled() {
                return false;
            }
        } : cancel;
    }

    public static void build(OutputStream out, File tmpDir, File kitDir, Progress progress, CancelCheck cancel) throws Exception {
        new KitBuilder(tmpDir, kitDir, progress, cancel).run(out);
    }

    private void run(OutputStream out) throws Exception {
        try {
            progress.update("Preparing kit...", 0, 0, 0, 0);
            deleteTree(tmpDir);
            if (!tmpDir.mkdirs() && !tmpDir.isDirectory()) {
                throw new IOException("Cannot create temp folder: " + tmpDir);
            }
            for (String name : KIT_FILES) {
                File f = new File(kitDir, name);
                if (!f.isFile() || f.length() == 0) {
                    throw new IOException("Kit file is missing: " + name);
                }
            }
            long free = tmpDir.getUsableSpace();
            if (free > 0 && free < 400L * 1024L * 1024L) {
                throw new IOException("Not enough free app storage (" + (free >> 20) + " MiB). Free at least 400 MiB and try again.");
            }

            progress.update("Fetching Prism metadata...", 0, 0, 0, 0);
            byte[] mcRaw = fetchMetaBytes(META_MC, "net.minecraft", "1.21.1");
            byte[] lwjglRaw = fetchMetaBytes(META_LWJGL, "org.lwjgl3", "3.3.3");
            byte[] neoRaw = fetchMetaBytes(META_NEO, "net.neoforged", NEO_VERSION);
            JSONObject mcMeta = new JSONObject(new String(mcRaw, UTF8));
            JSONObject lwjglMeta = new JSONObject(new String(lwjglRaw, UTF8));
            JSONObject neoMeta = new JSONObject(new String(neoRaw, UTF8));

            Map<String, Task> libMap = new LinkedHashMap<String, Task>();
            addMetaLibraries(mcMeta, "Minecraft", libMap);
            addMetaLibraries(lwjglMeta, "LWJGL 3", libMap);
            addMetaLibraries(neoMeta, "NeoForge", libMap);
            if (!libMap.containsKey(INSTALLER_PATH)) {
                throw new IOException("NeoForge installer jar is missing from the " + NEO_VERSION + " metadata");
            }

            JSONObject ai = mcMeta.optJSONObject("assetIndex");
            if (ai == null) {
                throw new IOException("Minecraft metadata has no asset index");
            }
            String aiId = ai.optString("id", "");
            String aiSha1 = ai.optString("sha1", "");
            long aiSize = ai.optLong("size", 0);
            String aiUrl = ai.optString("url", "");
            if (aiId.isEmpty() || !aiId.matches("[A-Za-z0-9._-]+") || aiSha1.length() != 40 || aiUrl.isEmpty()) {
                throw new IOException("Minecraft asset index metadata is incomplete");
            }
            progress.update("Fetching asset index...", 0, 0, 0, 0);
            byte[] idxRaw = fetchBytes(aiUrl, 8 << 20);
            if (!sha1Hex(idxRaw).equalsIgnoreCase(aiSha1)) {
                throw new IOException("Asset index checksum mismatch");
            }
            if (aiSize > 0 && idxRaw.length != aiSize) {
                throw new IOException("Asset index size mismatch");
            }
            String idxPath = "assets/indexes/" + aiId + ".json";
            JSONObject idxJson = new JSONObject(new String(idxRaw, UTF8));
            JSONObject objects = idxJson.optJSONObject("objects");
            if (objects == null || objects.length() < 100) {
                throw new IOException("Asset index " + aiId + " has too few objects");
            }
            TreeMap<String, Task> assetTree = new TreeMap<String, Task>();
            Iterator<String> keys = objects.keys();
            while (keys.hasNext()) {
                String assetName = keys.next();
                JSONObject obj = objects.optJSONObject(assetName);
                if (obj == null) {
                    continue;
                }
                String hash = obj.optString("hash", "");
                long size = obj.optLong("size", 0);
                if (hash.length() < 2 || size <= 0) {
                    throw new IOException("Asset " + assetName + " has an invalid hash or size");
                }
                String path = "assets/objects/" + hash.substring(0, 2) + "/" + hash;
                Task prev = assetTree.get(path);
                if (prev != null) {
                    if (prev.size != size) {
                        throw new IOException("Asset " + assetName + " has two different sizes");
                    }
                    continue;
                }
                assetTree.put(path, new Task(path, ASSET_OBJECT_BASE + hash.substring(0, 2) + "/" + hash,
                        hash, null, size, "asset " + assetName));
            }
            if (assetTree.isEmpty()) {
                throw new IOException("Asset index has no downloadable objects");
            }

            List<Task> libs = new ArrayList<Task>(libMap.values());
            Collections.sort(libs, TASK_ORDER);
            List<Task> assets = new ArrayList<Task>(assetTree.values());
            Task jre = new Task("jre/" + JRE_NAME, JRE_URL, "", JRE_SHA256, JRE_SIZE, "Java 21 runtime");
            Task mojmap = new Task(MOJMAPS_PATH, MOJMAPS_URL, MOJMAPS_SHA1, null, MOJMAPS_SIZE, "Mojang mappings");
            List<Task> perfMods = new ArrayList<Task>();
            for (PerfMod m : PERFORMANCE_MODS) {
                String path = "instance/minecraft/performance-mods/" + m.file;
                perfMods.add(new Task(path, m.url, m.sha1, null, m.size, "performance mod " + m.source));
            }

            totalBytes = 0;
            totalFiles = 0;
            for (Task t : libs) {
                totalBytes += Math.max(0, t.size);
                totalFiles++;
            }
            for (Task t : assets) {
                totalBytes += Math.max(0, t.size);
                totalFiles++;
            }
            for (Task t : perfMods) {
                totalBytes += Math.max(0, t.size);
                totalFiles++;
            }
            totalBytes += jre.size + mojmap.size;
            totalFiles += 2;
            progress.update("Preparing kit...", 0, totalBytes, 0, totalFiles);

            ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(out, 1 << 20));
            addZipFile(zos, "lanrender-offline/START-HERE.bat", new File(kitDir, "START-HERE.bat"));
            addZipFile(zos, "lanrender-offline/README.txt", new File(kitDir, "README.txt"));
            addZipFile(zos, "lanrender-offline/run-receiver.bat", new File(kitDir, "run-receiver.bat"));
            addZipFile(zos, "lanrender-offline/lanrender-receiver.exe", new File(kitDir, "lanrender-receiver.exe"));
            addZipFile(zos, "lanrender-offline/prism-offline.exe", new File(kitDir, "prism-offline.exe"));

            // The tar is already-compressed data (jars, assets, tar.gz). Store it
            // inside the ZIP without wasting phone CPU on deflate compression.
            zos.setLevel(0);
            zos.putNextEntry(new ZipEntry("lanrender-offline/prism-pack.tar"));
            TarWriter tar = new TarWriter(zos);
            tar.addFile("instance/mmc-pack.json", new File(kitDir, "mmc-pack.json"));
            tar.addBytes("instance/patches/net.minecraft.json", mcRaw);
            tar.addBytes("instance/patches/org.lwjgl3.json", lwjglRaw);
            tar.addBytes("instance/patches/net.neoforged.json", neoRaw);
            tar.addFile("instance/minecraft/mods/lanrender-0.2.0.jar", new File(kitDir, "lanrender-0.2.0.jar"));
            tar.addBytes(idxPath, idxRaw);
            processBatch(perfMods, false, tar, "Downloading performance mods...");

            processChunks(assets, 100, false, tar, "Downloading Minecraft assets...");
            processBatch(Collections.singletonList(mojmap), false, tar, "Downloading Mojang mappings...");
            processChunks(libs, 60, true, tar, "Downloading game libraries...");
            processBatch(Collections.singletonList(jre), false, tar, "Downloading Java 21 runtime...");

            tar.finish();
            zos.closeEntry();
            progress.update("Finishing kit ZIP...", totalBytes, totalBytes, totalFiles, totalFiles);
            zos.finish();
            zos.flush();
        } finally {
            pool.shutdownNow();
        }
    }

    private byte[] fetchMetaBytes(String url, String uid, String want) throws Exception {
        byte[] raw = fetchBytes(url, 8 << 20);
        JSONObject o = new JSONObject(new String(raw, UTF8));
        if (!uid.equals(o.optString("uid")) || !want.equals(o.optString("version"))) {
            throw new IOException("Metadata " + url + " returned uid/version " + o.optString("uid") + " " + o.optString("version"));
        }
        if (raw.length == 0 || raw[raw.length - 1] != '\n') {
            byte[] withNl = new byte[raw.length + 1];
            System.arraycopy(raw, 0, withNl, 0, raw.length);
            withNl[raw.length] = '\n';
            raw = withNl;
        }
        return raw;
    }

    private static void addMetaLibraries(JSONObject meta, String source, Map<String, Task> map) throws IOException {
        addLibraryArray(meta.optJSONArray("libraries"), source + " libraries", map);
        addLibraryArray(meta.optJSONArray("mavenFiles"), source + " mavenFiles", map);
        JSONObject mainJar = meta.optJSONObject("mainJar");
        if (mainJar != null) {
            addLibrary(mainJar, source + " mainJar", map);
        }
    }

    private static void addLibraryArray(org.json.JSONArray arr, String source, Map<String, Task> map) throws IOException {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject lib = arr.optJSONObject(i);
            if (lib != null) {
                addLibrary(lib, source, map);
            }
        }
    }

    private static void addLibrary(JSONObject lib, String source, Map<String, Task> map) throws IOException {
        String name = lib.optString("name", "");
        JSONObject downloads = lib.optJSONObject("downloads");
        JSONObject art = downloads == null ? null : downloads.optJSONObject("artifact");
        if (art == null || art.optString("url", "").isEmpty()) {
            throw new IOException(source + ": library " + name + " has no artifact download");
        }
        String url = art.optString("url", "");
        String rel = art.optString("path", "");
        if (rel.isEmpty()) {
            rel = mavenPath(name);
        }
        String full = "libraries/" + safeRelPath(rel);
        String sha1 = art.optString("sha1", "");
        long size = art.optLong("size", 0);
        Task t = new Task(full, url, sha1, null, size, source + " " + name);
        Task prev = map.get(full);
        if (prev != null) {
            if (!prev.sha1.isEmpty() && !sha1.isEmpty() && !prev.sha1.equalsIgnoreCase(sha1)) {
                throw new IOException("Two artifacts use " + full + ": " + prev.source + " and " + t.source);
            }
            return;
        }
        map.put(full, t);
    }

    static String mavenPath(String spec) throws IOException {
        String ext = "jar";
        int at = spec.lastIndexOf('@');
        if (at >= 0) {
            ext = spec.substring(at + 1);
            spec = spec.substring(0, at);
        }
        if (ext.isEmpty()) {
            throw new IOException("Bad Maven coordinate " + spec);
        }
        String[] p = spec.split(":", -1);
        if (p.length < 3 || p.length > 4 || p[0].isEmpty() || p[1].isEmpty() || p[2].isEmpty()) {
            throw new IOException("Bad Maven coordinate " + spec);
        }
        String classifier = p.length == 4 ? p[3] : "";
        String file = p[1] + "-" + p[2] + (classifier.isEmpty() ? "" : "-" + classifier) + "." + ext;
        return p[0].replace('.', '/') + "/" + p[1] + "/" + p[2] + "/" + file;
    }

    static String safeRelPath(String rel) throws IOException {
        if (rel == null || rel.isEmpty() || rel.startsWith("/") || rel.indexOf('\\') >= 0 || rel.indexOf('\0') >= 0) {
            throw new IOException("Unsafe path: " + rel);
        }
        String[] parts = rel.split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Unsafe path: " + rel);
            }
        }
        return rel;
    }

    private void processChunks(List<Task> tasks, int chunkSize, boolean lookForLzma, TarWriter tar, String phase) throws Exception {
        for (int start = 0; start < tasks.size(); start += chunkSize) {
            int end = Math.min(tasks.size(), start + chunkSize);
            processBatch(new ArrayList<Task>(tasks.subList(start, end)), lookForLzma, tar, phase);
        }
    }

    private void processBatch(final List<Task> batch, boolean lookForLzma, final TarWriter tar, final String phase) throws Exception {
        progress.update(phase, doneBytes.get(), totalBytes, doneFiles.get(), totalFiles);
        final int seq = ++batchSeq;
        final File[] files = new File[batch.size()];
        List<Future<Void>> futures = new ArrayList<Future<Void>>(batch.size());
        for (int i = 0; i < batch.size(); i++) {
            final Task task = batch.get(i);
            final File dest = new File(tmpDir, "b" + seq + "_" + i + ".part");
            files[i] = dest;
            futures.add(pool.submit(new Callable<Void>() {
                public Void call() throws Exception {
                    downloadTask(task, dest);
                    int filesDone = doneFiles.incrementAndGet();
                    long bytesDone = doneBytes.addAndGet(task.size > 0 ? task.size : dest.length());
                    progress.update(phase, bytesDone, totalBytes, filesDone, totalFiles);
                    return null;
                }
            }));
        }
        try {
            for (Future<Void> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
                    for (Future<Void> x : futures) {
                        x.cancel(true);
                    }
                    Throwable cause = ee.getCause();
                    if (cause instanceof CancelledException) {
                        throw (CancelledException) cause;
                    }
                    if (cause instanceof Exception) {
                        throw (Exception) cause;
                    }
                    throw new IOException(cause == null ? "Download failed" : cause.toString());
                }
            }
        } catch (InterruptedException ie) {
            for (Future<Void> x : futures) {
                x.cancel(true);
            }
            Thread.currentThread().interrupt();
            throw new CancelledException();
        }

        File lzma = null;
        if (lookForLzma) {
            for (int i = 0; i < batch.size(); i++) {
                if (batch.get(i).path.equals(INSTALLER_PATH)) {
                    lzma = new File(tmpDir, "client.lzma");
                    extractZipEntry(files[i], "data/client.lzma", lzma);
                }
            }
        }
        for (int i = 0; i < batch.size(); i++) {
            File f = files[i];
            long size = f.length();
            if (batch.get(i).size > 0 && size != batch.get(i).size) {
                throw new IOException("Size mismatch for " + batch.get(i).path);
            }
            tar.addFile(batch.get(i).path, f, size);
            if (!f.delete()) {
                f.deleteOnExit();
            }
        }
        if (lzma != null && lzma.isFile()) {
            tar.addFile("data/client.lzma", lzma, lzma.length());
            if (!lzma.delete()) {
                lzma.deleteOnExit();
            }
        }
    }

    private void downloadTask(Task task, File dest) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 4; attempt++) {
            checkCancel();
            HttpURLConnection c = null;
            try {
                long existing = dest.length();
                c = openConnection(task.url, existing);
                int code = c.getResponseCode();
                if (code == 416) {
                    dest.delete();
                    throw new IOException("HTTP 416 for " + task.url);
                }
                if (code == 200) {
                    existing = 0;
                } else if (code != 206 || existing == 0) {
                    throw new IOException("HTTP " + code + " for " + task.url);
                }
                InputStream in = c.getInputStream();
                FileOutputStream fos = new FileOutputStream(dest, existing > 0);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        checkCancel();
                        fos.write(buf, 0, n);
                    }
                } finally {
                    try {
                        fos.close();
                    } finally {
                        in.close();
                    }
                }
                long len = dest.length();
                if (task.size > 0 && len != task.size) {
                    dest.delete();
                    throw new IOException("Size mismatch for " + task.path + ": got " + len + ", want " + task.size);
                }
                try {
                    if (!task.sha1.isEmpty()) {
                        verifyDigest(dest, "SHA-1", task.sha1);
                    } else if (!task.sha256.isEmpty()) {
                        verifyDigest(dest, "SHA-256", task.sha256);
                    }
                } catch (IOException ve) {
                    dest.delete();
                    throw ve;
                }
                return;
            } catch (CancelledException ce) {
                throw ce;
            } catch (Exception e) {
                last = e;
                sleepBeforeRetry(attempt);
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        dest.delete();
        throw new IOException("Download failed for " + task.path + ": " + (last == null ? "unknown" : last.getMessage()), last);
    }

    private byte[] fetchBytes(String url, int maxBytes) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 4; attempt++) {
            checkCancel();
            HttpURLConnection c = null;
            try {
                c = openConnection(url, 0);
                int code = c.getResponseCode();
                if (code != 200) {
                    throw new IOException("HTTP " + code + " for " + url);
                }
                long cl = c.getContentLengthLong();
                if (cl > maxBytes) {
                    throw new IOException("Response too large: " + url);
                }
                InputStream in = c.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream(cl > 0 ? (int) cl : 4096);
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        checkCancel();
                        bos.write(buf, 0, n);
                        if (bos.size() > maxBytes) {
                            throw new IOException("Response too large: " + url);
                        }
                    }
                } finally {
                    in.close();
                }
                return bos.toByteArray();
            } catch (CancelledException ce) {
                throw ce;
            } catch (Exception e) {
                last = e;
                sleepBeforeRetry(attempt);
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        throw new IOException("Download failed: " + url + ": " + (last == null ? "unknown" : last.getMessage()), last);
    }

    private static HttpURLConnection openConnection(String url, long rangeStart) throws IOException {
        URL u = new URL(url);
        for (int hop = 0; hop < 8; hop++) {
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                throw new IOException("Only HTTPS downloads are allowed: " + u);
            }
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(30000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "LanRenderKit/1.1 (Android)");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (rangeStart > 0) {
                c.setRequestProperty("Range", "bytes=" + rangeStart + "-");
            }
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) {
                    throw new IOException("Redirect without Location from " + u);
                }
                u = new URL(u, loc);
                continue;
            }
            return c;
        }
        throw new IOException("Too many redirects for " + url);
    }

    private void checkCancel() throws CancelledException {
        if (Thread.currentThread().isInterrupted() || cancel.isCancelled()) {
            throw new CancelledException();
        }
    }

    private void sleepBeforeRetry(int attempt) throws CancelledException {
        if (attempt >= 4) {
            return;
        }
        try {
            Thread.sleep(1000L * attempt);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new CancelledException();
        }
        if (cancel.isCancelled()) {
            throw new CancelledException();
        }
    }

    private static void verifyDigest(File f, String algo, String want) throws Exception {
        MessageDigest md = MessageDigest.getInstance(algo);
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) {
                md.update(buf, 0, n);
            }
        } finally {
            in.close();
        }
        String got = hex(md.digest());
        if (!got.equalsIgnoreCase(want)) {
            throw new IOException("Checksum mismatch for " + f.getName() + " (" + algo + "): got " + got + ", want " + want);
        }
    }

    private static String sha1Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        return hex(md.digest(data));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format(Locale.US, "%02x", x & 0xff));
        }
        return sb.toString();
    }

    private static void extractZipEntry(File zip, String entryName, File dest) throws IOException {
        ZipFile zf = new ZipFile(zip);
        try {
            ZipEntry e = zf.getEntry(entryName);
            if (e == null) {
                throw new IOException(entryName + " not found in " + zip.getName());
            }
            InputStream in = zf.getInputStream(e);
            FileOutputStream out = new FileOutputStream(dest);
            try {
                copyStream(in, out);
            } finally {
                try {
                    out.close();
                } finally {
                    in.close();
                }
            }
        } finally {
            zf.close();
        }
        if (dest.length() == 0) {
            throw new IOException(entryName + " is empty");
        }
    }

    private static void addZipFile(ZipOutputStream zos, String entryName, File f) throws IOException {
        zos.putNextEntry(new ZipEntry(entryName));
        InputStream in = new FileInputStream(f);
        try {
            copyStream(in, zos);
        } finally {
            in.close();
        }
        zos.closeEntry();
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    deleteTree(k);
                }
            }
        }
        f.delete();
    }

    static final class TarWriter {
        private final OutputStream out;
        private final byte[] zeros = new byte[512];
        private final byte[] buf = new byte[65536];

        TarWriter(OutputStream out) {
            this.out = out;
        }

        void addBytes(String name, byte[] data) throws IOException {
            addStream(name, new ByteArrayInputStream(data), data.length);
        }

        void addFile(String name, File file) throws IOException {
            addFile(name, file, file.length());
        }

        void addFile(String name, File file, long size) throws IOException {
            InputStream in = new FileInputStream(file);
            try {
                addStream(name, in, size);
            } finally {
                in.close();
            }
        }

        private void addStream(String name, InputStream in, long size) throws IOException {
            out.write(tarHeader(name, size));
            long remaining = size;
            while (remaining > 0) {
                int want = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, want);
                if (n < 0) {
                    throw new EOFException("Unexpected end of file for " + name);
                }
                out.write(buf, 0, n);
                remaining -= n;
            }
            int pad = (int) ((512 - (size % 512)) % 512);
            if (pad > 0) {
                out.write(zeros, 0, pad);
            }
        }

        void finish() throws IOException {
            out.write(zeros);
            out.write(zeros);
            out.flush();
        }

        private static byte[] tarHeader(String name, long size) throws IOException {
            byte[] nameBytes = name.getBytes(UTF8);
            if (nameBytes.length == 0) {
                throw new IOException("Empty tar entry name");
            }
            String rest = name;
            String prefix = "";
            if (nameBytes.length > 100) {
                int idx = name.lastIndexOf('/');
                boolean found = false;
                while (idx > 0) {
                    String p = name.substring(0, idx);
                    String r = name.substring(idx + 1);
                    if (r.getBytes(UTF8).length <= 100 && p.getBytes(UTF8).length <= 155) {
                        prefix = p;
                        rest = r;
                        found = true;
                        break;
                    }
                    idx = name.lastIndexOf('/', idx - 1);
                }
                if (!found) {
                    throw new IOException("Tar entry name is too long: " + name);
                }
            }
            byte[] h = new byte[512];
            putString(h, 0, 100, rest);
            putOctal(h, 100, 8, 0644L);
            putOctal(h, 108, 8, 0);
            putOctal(h, 116, 8, 0);
            putOctal(h, 124, 12, size);
            putOctal(h, 136, 12, 1700000000L);
            Arrays.fill(h, 148, 156, (byte) ' ');
            h[156] = '0';
            System.arraycopy("ustar".getBytes(UTF8), 0, h, 257, 5);
            h[262] = 0;
            h[263] = '0';
            h[264] = '0';
            putString(h, 345, 155, prefix);
            long sum = 0;
            for (int i = 0; i < 512; i++) {
                sum += (h[i] & 0xff);
            }
            String chk = Long.toOctalString(sum);
            while (chk.length() < 6) {
                chk = "0" + chk;
            }
            if (chk.length() > 6) {
                throw new IOException("Tar checksum overflow");
            }
            byte[] cb = chk.getBytes(UTF8);
            System.arraycopy(cb, 0, h, 148, 6);
            h[154] = 0;
            h[155] = ' ';
            return h;
        }

        private static void putString(byte[] h, int off, int len, String s) throws IOException {
            byte[] b = s.getBytes(UTF8);
            if (b.length > len) {
                throw new IOException("Tar field too long: " + s);
            }
            System.arraycopy(b, 0, h, off, b.length);
        }

        private static void putOctal(byte[] h, int off, int len, long v) throws IOException {
            if (v < 0) {
                throw new IOException("Negative tar value");
            }
            String s = Long.toOctalString(v);
            int digits = len - 1;
            if (s.length() > digits) {
                throw new IOException("Tar number too large: " + v);
            }
            StringBuilder sb = new StringBuilder();
            for (int i = s.length(); i < digits; i++) {
                sb.append('0');
            }
            sb.append(s);
            byte[] b = sb.toString().getBytes(UTF8);
            System.arraycopy(b, 0, h, off, b.length);
            h[off + len - 1] = 0;
        }
    }
}
