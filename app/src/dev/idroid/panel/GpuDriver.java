// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Custom Vulkan driver management for Qualcomm Adreno devices (especially Snapdragon 8 Gen 2 /
 * Adreno 740, whose stock Qualcomm driver lacks {@code shaderInt64}). Uses {@code libadrenotools}
 * to load either the bundled Mesa Turnip driver ({@code libvulkan_freedreno.so} in the app's
 * native library directory) or a user-imported AdrenoTools driver ZIP archive.
 */
final class GpuDriver {
    private static final String TAG = "iDroid";
    private static final String PREFS = "idroid_gpu";
    private static final String KEY_MODE = "mode";
    private static final String KEY_ONEUI_UBWC = "oneui_ubwc";
    private static final String KEY_TURBO = "turbo";
    private static final String KEY_CUSTOM_NAME = "custom_name";
    private static final String KEY_CUSTOM_LIB = "custom_lib";
    private static final String KEY_CUSTOM_VERSION = "custom_version";
    private static final String KEY_LAST_ACTIVE = "last_active";
    private static final String KEY_LAST_DETAIL = "last_detail";

    static final String ADRENOTOOLS_LIB = "libadrenotools.so";
    static final String BUNDLED_TURNIP_LIB = "libvulkan_freedreno.so";
    private static final String BUNDLED_META_ASSET = "gpu/turnip-meta.json";
    private static final long MAX_ZIP_BYTES = 64L * 1024 * 1024;

    enum Mode {
        AUTO,
        TURNIP_BUNDLED,
        CUSTOM,
        SYSTEM
    }

    static final class Selection {
        final String label;
        final boolean custom;
        final String driverDir;
        final String driverLib;

        private Selection(String label, boolean custom, String driverDir, String driverLib) {
            this.label = label;
            this.custom = custom;
            this.driverDir = driverDir;
            this.driverLib = driverLib;
        }

        static Selection system() {
            return new Selection("System Vulkan", false, null, null);
        }

        static Selection custom(String label, String driverDir, String driverLib) {
            return new Selection(label, true, driverDir, driverLib);
        }
    }

    static final class CustomInfo {
        final String name;
        final String libraryName;
        final String version;

        CustomInfo(String name, String libraryName, String version) {
            this.name = name;
            this.libraryName = libraryName;
            this.version = version;
        }

        String summary() {
            if (version != null && !version.isEmpty() && !name.contains(version)) {
                return name + " (" + version + ")";
            }
            return name;
        }
    }

    private GpuDriver() { }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Mode mode(Context c) {
        String raw = prefs(c).getString(KEY_MODE, Mode.AUTO.name());
        try {
            return Mode.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return Mode.AUTO;
        }
    }

    static void setMode(Context c, Mode m) {
        prefs(c).edit().putString(KEY_MODE, m.name()).apply();
    }

    static boolean isOneUiUbwcFixEnabled(Context c) {
        return prefs(c).getBoolean(KEY_ONEUI_UBWC, false);
    }

    static void setOneUiUbwcFixEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_ONEUI_UBWC, enabled).apply();
    }

    static boolean isTurboEnabled(Context c) {
        return prefs(c).getBoolean(KEY_TURBO, false);
    }

    static void setTurboEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_TURBO, enabled).apply();
    }

    static String lastActive(Context c) {
        return prefs(c).getString(KEY_LAST_ACTIVE, "");
    }

    static String lastDetail(Context c) {
        return prefs(c).getString(KEY_LAST_DETAIL, "");
    }

    static void recordResult(Context c, Selection sel, File log, boolean ok) {
        String detail = parseDeviceLine(log);
        String active = ok ? (detail.isEmpty() ? sel.label : sel.label + " · " + detail) : "";
        String info = ok ? detail : parseFailureLine(log);
        prefs(c).edit()
                .putString(KEY_LAST_ACTIVE, active)
                .putString(KEY_LAST_DETAIL, info)
                .apply();
    }

    /** True on Qualcomm Adreno devices where Mesa Turnip / libadrenotools applies. */
    static boolean isAdrenoDevice() {
        if (new File("/dev/kgsl-3d0").exists()) return true;
        String hw = Build.HARDWARE != null ? Build.HARDWARE.toLowerCase(Locale.US) : "";
        String board = Build.BOARD != null ? Build.BOARD.toLowerCase(Locale.US) : "";
        if (hw.contains("qcom") || hw.contains("kalama") || board.contains("kalama")) return true;
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MANUFACTURER != null) {
            String m = Build.SOC_MANUFACTURER.toLowerCase(Locale.US);
            if (m.contains("qualcomm") || m.contains("qti")) return true;
        }
        return false;
    }

    /**
     * True on Snapdragon 8 Gen 2 (SM8550 / kalama / Adreno 740), whose stock Qualcomm driver
     * lacks {@code shaderInt64} so Auto mode should start directly with Mesa Turnip.
     */
    static boolean isSnapdragon8Gen2() {
        String hw = Build.HARDWARE != null ? Build.HARDWARE.toLowerCase(Locale.US) : "";
        String board = Build.BOARD != null ? Build.BOARD.toLowerCase(Locale.US) : "";
        if (hw.contains("kalama") || board.contains("kalama")) return true;
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != null) {
            String soc = Build.SOC_MODEL.toUpperCase(Locale.US);
            if (soc.contains("SM8550") || soc.contains("QCS8550") || soc.contains("QCM8550")) return true;
        }
        return false;
    }

    static boolean hasAdrenotools(Context c) {
        String libs = c.getApplicationInfo().nativeLibraryDir;
        return libs != null
                && new File(libs, ADRENOTOOLS_LIB).isFile()
                && new File(libs, "libhook_impl.so").isFile()
                && new File(libs, "libmain_hook.so").isFile();
    }

    static boolean hasBundledTurnip(Context c) {
        if (!hasAdrenotools(c)) return false;
        String libs = c.getApplicationInfo().nativeLibraryDir;
        return new File(libs, BUNDLED_TURNIP_LIB).isFile();
    }

    static String bundledTurnipName(Context c) {
        try (InputStream in = c.getAssets().open(BUNDLED_META_ASSET)) {
            JSONObject obj = new JSONObject(new String(readAll(in, 65536), StandardCharsets.UTF_8));
            String name = obj.optString("name", "").trim();
            if (!name.isEmpty()) return name;
        } catch (IOException | JSONException ignored) {
            // Fall through to default label.
        }
        return "Mesa Turnip 26.3.0-devel";
    }

    static File customDir(Context c) {
        return new File(Kernel.home(c), "gpu/drivers/custom");
    }

    static CustomInfo customInfo(Context c) {
        if (!hasAdrenotools(c)) return null;
        SharedPreferences p = prefs(c);
        String lib = p.getString(KEY_CUSTOM_LIB, "");
        if (lib.isEmpty()) return null;
        File f = new File(customDir(c), lib);
        if (!f.isFile()) return null;
        String name = p.getString(KEY_CUSTOM_NAME, lib);
        String ver = p.getString(KEY_CUSTOM_VERSION, "");
        return new CustomInfo(name, lib, ver);
    }

    static void clearCustomDriver(Context c) {
        deleteTree(customDir(c));
        SharedPreferences.Editor ed = prefs(c).edit()
                .remove(KEY_CUSTOM_NAME)
                .remove(KEY_CUSTOM_LIB)
                .remove(KEY_CUSTOM_VERSION);
        if (mode(c) == Mode.CUSTOM) ed.putString(KEY_MODE, Mode.AUTO.name());
        ed.apply();
    }

    /** Clears metal2vulkan / reims-vgpu cached shader & pipeline caches under files/gpu/.cache. */
    static void clearShaderCache(Context c) {
        deleteTree(new File(Kernel.home(c), "gpu/.cache"));
    }

    /**
     * Ordered list of driver selections to attempt when starting or probing {@code gpu-host}.
     * In {@link Mode#AUTO}:
     * - Snapdragon 8 Gen 2 tries bundled Turnip first (stock Adreno 740 lacks shaderInt64),
     *   then falls back to System Vulkan.
     * - Other Adreno devices try System Vulkan first, then fall back to bundled Turnip if the
     *   system driver is refused at metal2vulkan's floor.
     * - Non-Adreno devices try System Vulkan only.
     */
    static List<Selection> plan(Context c) {
        List<Selection> list = new ArrayList<>();
        String libs = c.getApplicationInfo().nativeLibraryDir;
        Mode m = mode(c);
        CustomInfo custom = customInfo(c);
        Selection bundled = hasBundledTurnip(c)
                ? Selection.custom(bundledTurnipName(c), libs, BUNDLED_TURNIP_LIB)
                : null;

        switch (m) {
            case SYSTEM:
                list.add(Selection.system());
                break;
            case TURNIP_BUNDLED:
                if (bundled != null) list.add(bundled);
                else list.add(Selection.system());
                break;
            case CUSTOM:
                if (custom != null) {
                    list.add(Selection.custom(custom.summary(), customDir(c).getPath(), custom.libraryName));
                } else if (bundled != null) {
                    list.add(bundled);
                } else {
                    list.add(Selection.system());
                }
                break;
            case AUTO:
            default:
                if (isSnapdragon8Gen2() && bundled != null) {
                    list.add(bundled);
                    list.add(Selection.system());
                } else if (isAdrenoDevice() && bundled != null) {
                    list.add(Selection.system());
                    list.add(bundled);
                } else {
                    list.add(Selection.system());
                }
                break;
        }
        return list;
    }

    /** Applies (or clears) the environment variables read by reims-vgpu's Android rt_driver. */
    static void applyEnv(Context c, File gpuDir, Map<String, String> env, Selection sel) {
        env.remove("IDROID_VK_DRIVER_DIR");
        env.remove("IDROID_VK_DRIVER_LIB");
        env.remove("IDROID_VK_HOOK_DIR");
        env.remove("IDROID_VK_TEMP_DIR");
        env.remove("IDROID_VK_TURBO");
        env.remove("FD_DEV_FEATURES");
        if (!sel.custom) return;

        String dir = sel.driverDir.endsWith("/") ? sel.driverDir : sel.driverDir + "/";
        String libs = c.getApplicationInfo().nativeLibraryDir;
        env.put("IDROID_VK_DRIVER_DIR", dir);
        env.put("IDROID_VK_DRIVER_LIB", sel.driverLib);
        env.put("IDROID_VK_HOOK_DIR", libs);
        env.put("IDROID_VK_TEMP_DIR", new File(gpuDir, "tmp").getPath());
        if (isTurboEnabled(c)) env.put("IDROID_VK_TURBO", "1");
        if (isOneUiUbwcFixEnabled(c)) env.put("FD_DEV_FEATURES", "enable_tp_ubwc_flag_hint=1");
    }

    /**
     * Imports an AdrenoTools driver archive ({@code .zip} containing {@code meta.json} and its
     * {@code .so} driver library) into {@code files/gpu/drivers/custom} and switches mode to
     * {@link Mode#CUSTOM}.
     */
    static CustomInfo importZip(Context c, Uri uri) throws IOException {
        if (!hasAdrenotools(c)) {
            throw new IOException("libadrenotools is not packaged in this build");
        }
        File target = customDir(c);
        File staging = new File(target.getParentFile(), "custom.tmp");
        deleteTree(staging);
        if (!staging.mkdirs()) throw new IOException("cannot create staging directory");

        String stagingCanon = staging.getCanonicalPath() + File.separator;
        String metaJson = null;
        long totalBytes = 0;

        try (InputStream raw = c.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("cannot open selected file");
            try (ZipInputStream zin = new ZipInputStream(raw)) {
                ZipEntry entry;
                byte[] buf = new byte[65536];
                while ((entry = zin.getNextEntry()) != null) {
                    if (entry.isDirectory()) continue;
                    String name = entry.getName();
                    if (name.startsWith("/") || name.contains("..")) {
                        throw new IOException("invalid path in archive: " + name);
                    }
                    File out = new File(staging, name);
                    if (!out.getCanonicalPath().startsWith(stagingCanon)) {
                        throw new IOException("archive entry escapes target directory");
                    }
                    File parent = out.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IOException("cannot create directory " + parent.getName());
                    }
                    if ("meta.json".equals(name)) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        int n;
                        while ((n = zin.read(buf)) > 0) {
                            totalBytes += n;
                            if (totalBytes > MAX_ZIP_BYTES) throw new IOException("archive exceeds 64 MB");
                            baos.write(buf, 0, n);
                        }
                        metaJson = baos.toString("UTF-8");
                        try (FileOutputStream fos = new FileOutputStream(out)) {
                            fos.write(baos.toByteArray());
                        }
                    } else if (name.endsWith(".so")) {
                        try (FileOutputStream fos = new FileOutputStream(out)) {
                            int n;
                            while ((n = zin.read(buf)) > 0) {
                                totalBytes += n;
                                if (totalBytes > MAX_ZIP_BYTES) throw new IOException("archive exceeds 64 MB");
                                fos.write(buf, 0, n);
                            }
                        }
                        out.setReadable(true, false);
                        out.setExecutable(true, false);
                    }
                    zin.closeEntry();
                }
            }
        } catch (IOException e) {
            deleteTree(staging);
            throw e;
        }

        if (metaJson == null) {
            deleteTree(staging);
            throw new IOException("missing meta.json (not an AdrenoTools driver package)");
        }
        String name, libName, version;
        try {
            JSONObject obj = new JSONObject(metaJson);
            libName = obj.optString("libraryName", "").trim();
            name = obj.optString("name", "").trim();
            version = obj.optString("driverVersion", "").trim();
            if (version.isEmpty()) version = obj.optString("packageVersion", "").trim();
        } catch (JSONException e) {
            deleteTree(staging);
            throw new IOException("invalid meta.json: " + e.getMessage());
        }
        if (libName.isEmpty() || libName.contains("/") || libName.contains("..")) {
            deleteTree(staging);
            throw new IOException("invalid libraryName in meta.json");
        }
        File libFile = new File(staging, libName);
        if (!libFile.isFile()) {
            deleteTree(staging);
            throw new IOException("driver library " + libName + " not found in archive");
        }
        if (name.isEmpty()) name = libName;

        staging.setReadable(true, false);
        staging.setExecutable(true, false);
        deleteTree(target);
        if (!staging.renameTo(target)) {
            deleteTree(staging);
            throw new IOException("cannot install custom driver");
        }

        prefs(c).edit()
                .putString(KEY_CUSTOM_NAME, name)
                .putString(KEY_CUSTOM_LIB, libName)
                .putString(KEY_CUSTOM_VERSION, version)
                .putString(KEY_MODE, Mode.CUSTOM.name())
                .apply();
        Log.i(TAG, "imported custom Vulkan driver: " + name + " (" + libName + ")");
        return new CustomInfo(name, libName, version);
    }

    static String modeLabel(Context c) {
        switch (mode(c)) {
            case TURNIP_BUNDLED: return c.getString(R.string.gpu_mode_turnip);
            case CUSTOM:
                CustomInfo info = customInfo(c);
                return info != null ? info.summary() : c.getString(R.string.gpu_mode_custom);
            case SYSTEM: return c.getString(R.string.gpu_mode_system);
            case AUTO:
            default: return c.getString(R.string.gpu_mode_auto);
        }
    }

    /** Extracts the opened Vulkan GPU & driver string from reims-vgpu's log. */
    private static String parseDeviceLine(File log) {
        String text = readTail(log, 65536);
        String marker = "the rt platform's device: ";
        int i = text.lastIndexOf(marker);
        if (i < 0) return "";
        int start = i + marker.length();
        int end = text.indexOf('\n', start);
        String line = end >= 0 ? text.substring(start, end) : text.substring(start);
        int reg = line.indexOf(", registry ID");
        if (reg > 0) line = line.substring(0, reg);
        return line.trim();
    }

    /** Extracts the refusal or custom-load error from gpu-host's log. */
    private static String parseFailureLine(File log) {
        String text = readTail(log, 65536);
        for (String marker : new String[]{
                "not a candidate for the rt platform's device: ",
                "custom Vulkan driver ",
                "the GPU's host did not start"
        }) {
            int i = text.lastIndexOf(marker);
            if (i >= 0) {
                int end = text.indexOf('\n', i);
                String line = end >= 0 ? text.substring(i, end) : text.substring(i);
                return line.trim();
            }
        }
        return "";
    }

    private static String readTail(File f, int max) {
        if (f == null || !f.isFile()) return "";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            if (len > max) raf.seek(len - max);
            byte[] b = new byte[(int) Math.min(len, max)];
            raf.readFully(b);
            return new String(b, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > limit) throw new IOException("too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        f.delete();
    }
}
