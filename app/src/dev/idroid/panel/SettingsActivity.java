// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The app's settings: what the launcher's shortcut opens (a long press on the app's icon,
 * res/xml/shortcuts.xml). Checking for a new version (UpdateCheck), reporting a problem on
 * GitHub with this device's facts filled in, about the app, and the licenses. A task of its
 * own (AndroidManifest.xml), so that opening it leaves iOS's where it is.
 */
public final class SettingsActivity extends Activity {
    private enum Page { MAIN, GPU, ABOUT, LICENSES, TEXT }

    private static final int REQ_PICK_DRIVER = 2001;
    private static final int WHITE = 0xFFF5F5F7, GREY = 0xFF8E8E93, GREEN = 0xFF3DDC84, RED = 0xFFFF453A,
            CARD = 0xFF1C1C1E, LINE = 0xFF38383A;
    static final String SITE = "https://idroid.run";
    static final String SOURCE = "https://github.com/" + UpdateCheck.REPO;

    private Page page = Page.MAIN;
    private String textAsset;  // the TEXT page's: an asset of the APK (the licenses)
    private TextView back, title;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView updateDetail, logsDetail, gpuTestDetail, gpuImportDetail, gpuCacheDetail;
    private boolean checking, collecting, probingGpu, importingDriver, gpuTestPassed, gpuImportError;
    private String gpuTestStatus, gpuImportStatus;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(12), dp(16), dp(4));
        back = new TextView(this);
        back.setText("‹");
        back.setTextSize(34);
        back.setTextColor(GREEN);
        back.setPadding(dp(8), 0, dp(12), dp(4));
        back.setOnClickListener(v -> goBack());
        bar.addView(back);
        title = new TextView(this);
        title.setTextSize(28);
        title.setTextColor(WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);

        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        if (saved != null) {
            page = Page.valueOf(saved.getString("page", Page.MAIN.name()));
            textAsset = saved.getString("text");
        }
        if (Build.VERSION.SDK_INT >= 33) takeBack();
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page.name());
        out.putString("text", textAsset);
    }

    @android.annotation.TargetApi(33)
    private void takeBack() {
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {  // before Android 13
        goBack();
    }

    private void goBack() {
        switch (page) {
            case MAIN: finish(); return;
            case TEXT: go(Page.LICENSES); return;
            default: go(Page.MAIN);
        }
    }

    private void go(Page p) {
        page = p;
        render();
        scroll.scrollTo(0, 0);
    }

    private void render() {
        body.removeAllViews();
        updateDetail = logsDetail = gpuTestDetail = gpuImportDetail = gpuCacheDetail = null;
        switch (page) {
            case MAIN: main(); break;
            case GPU: gpu(); break;
            case ABOUT: about(); break;
            case LICENSES: licenses(); break;
            case TEXT: text(); break;
        }
    }

    // ---- the pages ----

    private void main() {
        title.setText(R.string.settings_title);
        LinearLayout g = group(null);
        String gpuDetail = GpuDriver.modeLabel(this);
        String active = GpuDriver.lastActive(this);
        if (!active.isEmpty()) gpuDetail = gpuDetail + " · " + active;
        row(g, getString(R.string.settings_gpu), gpuDetail, v -> go(Page.GPU));
        g = group(null);
        updateDetail = row(g, getString(R.string.settings_update), getString(R.string.settings_version, version()), v -> checkUpdate());
        if (checking) updateDetail.setText(R.string.update_checking);
        g = group(null);
        row(g, getString(R.string.settings_feedback), getString(R.string.settings_feedback_detail), v -> feedback());
        logsDetail = row(g, getString(R.string.settings_logs), getString(R.string.settings_logs_detail), v -> shareLogs());
        if (collecting) logsDetail.setText(R.string.logs_collecting);
        g = group(null);
        row(g, getString(R.string.settings_about), null, v -> go(Page.ABOUT));
        row(g, getString(R.string.settings_licenses), null, v -> go(Page.LICENSES));
    }

    private void gpu() {
        title.setText(R.string.settings_gpu);
        paragraph(getString(R.string.gpu_settings_intro));
        if (GpuDriver.isSnapdragon8Gen2()) {
            TextView note = label(body, getString(R.string.gpu_status_sd8g2), 14, GREEN);
            note.setPadding(dp(4), dp(10), dp(4), 0);
        } else if (GpuDriver.isAdrenoDevice()) {
            TextView note = label(body, getString(R.string.gpu_status_adreno), 14, GREEN);
            note.setPadding(dp(4), dp(10), dp(4), 0);
        }
        String active = GpuDriver.lastActive(this);
        if (!active.isEmpty()) {
            TextView st = label(body, getString(R.string.gpu_status_active, active), 13, GREY);
            st.setPadding(dp(4), dp(6), dp(4), 0);
        }

        GpuDriver.Mode current = GpuDriver.mode(this);
        LinearLayout g = group(getString(R.string.gpu_settings_section_mode));
        choiceRow(g, getString(R.string.gpu_mode_auto), getString(R.string.gpu_mode_auto_detail),
                current == GpuDriver.Mode.AUTO, v -> selectGpuMode(GpuDriver.Mode.AUTO));
        if (GpuDriver.hasBundledTurnip(this)) {
            choiceRow(g, getString(R.string.gpu_mode_turnip), GpuDriver.bundledTurnipName(this),
                    current == GpuDriver.Mode.TURNIP_BUNDLED, v -> selectGpuMode(GpuDriver.Mode.TURNIP_BUNDLED));
        }
        GpuDriver.CustomInfo custom = GpuDriver.customInfo(this);
        if (custom != null) {
            choiceRow(g, getString(R.string.gpu_mode_custom), custom.summary(),
                    current == GpuDriver.Mode.CUSTOM, v -> selectGpuMode(GpuDriver.Mode.CUSTOM));
        }
        choiceRow(g, getString(R.string.gpu_mode_system), getString(R.string.gpu_mode_system_detail),
                current == GpuDriver.Mode.SYSTEM, v -> selectGpuMode(GpuDriver.Mode.SYSTEM));

        g = group(getString(R.string.gpu_settings_section_actions));
        if (GpuDriver.hasAdrenotools(this)) {
            gpuImportDetail = row(g, getString(R.string.gpu_import_driver),
                    importingDriver ? getString(R.string.gpu_importing)
                            : (gpuImportStatus != null ? gpuImportStatus : getString(R.string.gpu_import_detail)),
                    v -> pickDriverZip());
            if (gpuImportError && gpuImportDetail != null) gpuImportDetail.setTextColor(RED);
            else if (gpuImportStatus != null && !importingDriver && gpuImportDetail != null) gpuImportDetail.setTextColor(GREEN);
            if (custom != null) {
                row(g, getString(R.string.gpu_remove_custom), custom.summary(), v -> {
                    GpuDriver.clearCustomDriver(this);
                    gpuImportStatus = null;
                    gpuImportError = false;
                    render();
                });
            }
        }
        gpuTestDetail = row(g, getString(R.string.gpu_test_now),
                probingGpu ? getString(R.string.gpu_test_running)
                        : (gpuTestStatus != null ? gpuTestStatus : getString(R.string.gpu_test_detail)),
                v -> testGpu());
        if (gpuTestDetail != null && gpuTestStatus != null && !probingGpu) {
            gpuTestDetail.setTextColor(gpuTestPassed ? GREEN : RED);
        }
        gpuCacheDetail = row(g, getString(R.string.gpu_clear_cache), getString(R.string.gpu_clear_cache_detail), v -> {
            GpuDriver.clearShaderCache(this);
            if (gpuCacheDetail != null) {
                gpuCacheDetail.setText(R.string.gpu_cache_cleared);
                gpuCacheDetail.setTextColor(GREEN);
            }
        });

        if (GpuDriver.hasAdrenotools(this)) {
            g = group(getString(R.string.gpu_settings_section_tweaks));
            boolean oneUi = GpuDriver.isOneUiUbwcFixEnabled(this);
            toggleRow(g, getString(R.string.gpu_oneui_ubwc), getString(R.string.gpu_oneui_ubwc_detail), oneUi, v -> {
                GpuDriver.setOneUiUbwcFixEnabled(this, !GpuDriver.isOneUiUbwcFixEnabled(this));
                render();
            });
            boolean turbo = GpuDriver.isTurboEnabled(this);
            toggleRow(g, getString(R.string.gpu_turbo), getString(R.string.gpu_turbo_detail), turbo, v -> {
                GpuDriver.setTurboEnabled(this, !GpuDriver.isTurboEnabled(this));
                render();
            });
        }
    }

    private void selectGpuMode(GpuDriver.Mode m) {
        GpuDriver.setMode(this, m);
        gpuTestStatus = null;
        render();
    }

    private void pickDriverZip() {
        if (importingDriver) return;
        android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(android.content.Intent.EXTRA_MIME_TYPES,
                new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQ_PICK_DRIVER);
        } catch (android.content.ActivityNotFoundException e) {
            gpuImportStatus = getString(R.string.gpu_import_failed, "no file picker");
            gpuImportError = true;
            render();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_DRIVER || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        importingDriver = true;
        gpuImportError = false;
        gpuImportStatus = null;
        if (page == Page.GPU) render();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            GpuDriver.CustomInfo info = null;
            String err = null;
            try {
                info = GpuDriver.importZip(app, uri);
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            }
            final GpuDriver.CustomInfo imported = info;
            final String error = err;
            runOnUiThread(() -> {
                importingDriver = false;
                if (isFinishing() || isDestroyed()) return;
                if (imported != null) {
                    gpuImportStatus = getString(R.string.gpu_import_ok, imported.summary());
                    gpuImportError = false;
                    gpuTestStatus = null;
                } else {
                    gpuImportStatus = getString(R.string.gpu_import_failed, error);
                    gpuImportError = true;
                }
                if (page == Page.GPU) render();
            });
        }, "gpu-import").start();
    }

    private void testGpu() {
        if (probingGpu) return;
        probingGpu = true;
        gpuTestStatus = null;
        if (gpuTestDetail != null) {
            gpuTestDetail.setText(R.string.gpu_test_running);
            gpuTestDetail.setTextColor(GREY);
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            Gpu.Probe res = Gpu.probe(app);
            String active = GpuDriver.lastActive(app);
            String detail = GpuDriver.lastDetail(app);
            runOnUiThread(() -> {
                probingGpu = false;
                if (isFinishing() || isDestroyed()) return;
                gpuTestPassed = res == Gpu.Probe.YES;
                if (gpuTestPassed) {
                    gpuTestStatus = getString(R.string.gpu_test_ok, active.isEmpty() ? getString(R.string.gpu_ok) : active);
                } else if (res == Gpu.Probe.NO_HOST) {
                    gpuTestStatus = getString(R.string.gpu_no_host);
                } else {
                    gpuTestStatus = getString(R.string.gpu_test_refused,
                            detail.isEmpty() ? "see files/gpu-probe.log" : detail);
                }
                if (page == Page.GPU) render();
            });
        }, "gpu-test").start();
    }

    private void choiceRow(LinearLayout group, String label, String detail, boolean selected, View.OnClickListener click) {
        addDivider(group);
        LinearLayout r = rowBase(click);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        label(texts, label, 17, WHITE);
        if (detail != null) label(texts, detail, 13, GREY);
        r.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView check = new TextView(this);
        check.setText(selected ? "✓" : "");
        check.setTextSize(20);
        check.setTextColor(GREEN);
        check.setTypeface(Typeface.DEFAULT_BOLD);
        check.setPadding(dp(8), 0, dp(4), 0);
        r.addView(check);
        group.addView(r);
    }

    private void toggleRow(LinearLayout group, String label, String detail, boolean on, View.OnClickListener click) {
        addDivider(group);
        LinearLayout r = rowBase(click);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        label(texts, label, 17, WHITE);
        if (detail != null) label(texts, detail, 13, GREY);
        r.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView state = new TextView(this);
        state.setText(on ? R.string.gpu_toggle_on : R.string.gpu_toggle_off);
        state.setTextSize(14);
        state.setTextColor(on ? GREEN : GREY);
        state.setTypeface(Typeface.DEFAULT_BOLD);
        state.setPadding(dp(8), 0, dp(4), 0);
        r.addView(state);
        group.addView(r);
    }

    private void addDivider(LinearLayout group) {
        if (group.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = dp(16);
            group.addView(line, lp);
        }
    }

    private LinearLayout rowBase(View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(12), dp(12), dp(12));
        r.setMinimumHeight(dp(52));
        r.setBackground(ripple());
        r.setOnClickListener(click);
        return r;
    }

    private void about() {
        title.setText(R.string.settings_about);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(0, dp(16), 0, dp(8));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        head.addView(icon, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView name = label(head, "iDroid", 24, WHITE);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(0, dp(10), 0, 0);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        label(head, getString(R.string.settings_version, version()), 14, GREY).setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(head);

        paragraph(getString(R.string.about_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.about_site), "idroid.run", v -> UpdateCheck.open(this, SITE));
        row(g, getString(R.string.about_source), "github.com/" + UpdateCheck.REPO, v -> UpdateCheck.open(this, SOURCE));
        row(g, getString(R.string.about_releases), null, v -> UpdateCheck.open(this, SOURCE + "/releases"));
        paragraph(getString(R.string.about_firmware));
        paragraph(getString(R.string.about_trademark));
    }

    private void licenses() {
        title.setText(R.string.settings_licenses);
        paragraph(getString(R.string.licenses_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.licenses_gpl), "GPL-3.0-or-later", v -> showText("LICENSE"));
        if (hasAsset("NOTICES.txt"))
            row(g, getString(R.string.licenses_notices), null, v -> showText("NOTICES.txt"));

        g = group(getString(R.string.licenses_components));
        row(g, "reims-vgpu", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> UpdateCheck.open(this, "https://github.com/steelbrain/reims-vgpu"));
        row(g, "metal2vulkan", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> UpdateCheck.open(this, "https://github.com/steelbrain/metal2vulkan"));
        row(g, "libadrenotools", "BSD-2-Clause",
                v -> UpdateCheck.open(this, "https://github.com/bylaws/libadrenotools"));
        row(g, "liblinkernsbypass", "BSD-2-Clause",
                v -> UpdateCheck.open(this, "https://github.com/bylaws/liblinkernsbypass"));
        row(g, "Mesa Turnip (Freedreno)", "MIT",
                v -> UpdateCheck.open(this, "https://mesa3d.org"));
        row(g, "go-apfs", "Apache-2.0", v -> UpdateCheck.open(this, "https://github.com/blacktop/go-apfs"));
        row(g, "lzfse-cgo (LZFSE)", "MIT, BSD-3-Clause", v -> UpdateCheck.open(this, "https://github.com/blacktop/lzfse-cgo"));
        row(g, "go-plist", "BSD", v -> UpdateCheck.open(this, "https://github.com/blacktop/go-plist"));
        row(g, "golang-lru", "MPL-2.0", v -> UpdateCheck.open(this, "https://github.com/hashicorp/golang-lru"));
        row(g, "Go", "BSD-3-Clause", v -> UpdateCheck.open(this, "https://go.dev/LICENSE"));
        row(g, getString(R.string.licenses_robot), "CC BY 3.0",
                v -> UpdateCheck.open(this, "https://developer.android.com/distribute/marketing-tools/brand-guidelines"));
    }

    private void showText(String asset) {
        textAsset = asset;
        go(Page.TEXT);
    }

    private void text() {
        title.setText("LICENSE".equals(textAsset) ? R.string.licenses_gpl : R.string.licenses_notices);
        TextView t = label(body, reflow(readAsset(textAsset)), 13, WHITE);
        t.setTextIsSelectable(true);
    }

    /**
     * A license file's lines, broken for a terminal's 80 columns, made into paragraphs that the
     * screen breaks: a line goes on the one before it unless it is blank, or indented (a
     * paragraph's or a section's start), or the one before is blank or a part's heading
     * ("== name", scripts/build-apk.sh).
     */
    static String reflow(String text) {
        StringBuilder out = new StringBuilder();
        String before = "";
        for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
            boolean joins = !before.trim().isEmpty() && !line.trim().isEmpty() && !line.startsWith(" ")
                    && !line.startsWith("\t") && !line.startsWith("==") && !before.startsWith("==");
            if (joins) out.append(' ').append(line.trim());
            else out.append(out.length() > 0 ? "\n" : "").append(line.trim());
            before = line;
        }
        return out.toString();
    }

    // ---- what the rows do ----

    private void checkUpdate() {
        if (checking) return;
        checking = true;
        if (updateDetail != null) {
            updateDetail.setText(R.string.update_checking);
            updateDetail.setTextColor(GREY);
        }
        UpdateCheck.check(this, (newer, error) -> {
            checking = false;
            if (isFinishing() || isDestroyed()) return;
            if (updateDetail != null) {
                if (error != null) {
                    updateDetail.setText(getString(R.string.update_failed, error));
                    updateDetail.setTextColor(RED);
                } else if (newer == null) {
                    updateDetail.setText(getString(R.string.update_latest, version()));
                    updateDetail.setTextColor(GREEN);
                } else {
                    updateDetail.setText(getString(R.string.update_available, newer.version));
                    updateDetail.setTextColor(GREEN);
                }
            }
            if (newer != null) UpdateCheck.offer(this, newer, false);
        });
    }

    /** A new issue on GitHub, its text started with this device's facts. */
    /** The logs in an archive (LogShare), made on a thread of its own, then the share sheet. */
    private void shareLogs() {
        if (collecting) return;
        collecting = true;
        if (logsDetail != null) {
            logsDetail.setText(R.string.logs_collecting);
            logsDetail.setTextColor(GREY);
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            java.io.File zip = null;
            String error = null;
            try {
                zip = LogShare.collect(app);
            } catch (IOException | RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
            final java.io.File z = zip;
            final String err = error;
            runOnUiThread(() -> {
                collecting = false;
                if (isFinishing() || isDestroyed()) return;
                if (logsDetail != null) {
                    logsDetail.setText(z != null ? getString(R.string.settings_logs_detail) : getString(R.string.logs_failed, err));
                    logsDetail.setTextColor(z != null ? GREY : RED);
                }
                if (z != null) LogShare.share(this, z);
            });
        }, "logs").start();
    }

    private void feedback() {
        String issue = getString(R.string.feedback_template, version(), device(this));
        UpdateCheck.open(this, SOURCE + "/issues/new?body=" + Uri.encode(issue));
    }

    /** This device and app, as a Markdown list: a new issue's text, the logs' device.txt. */
    static String device(android.content.Context c) {
        StringBuilder s = new StringBuilder();
        s.append("- iDroid: ").append(UpdateCheck.currentVersion(c)).append('\n');
        s.append("- Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        if (Build.VERSION.SDK_INT >= 31) s.append("- SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        else s.append("- Hardware: ").append(Build.HARDWARE).append('\n');
        s.append("- Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        s.append("- ROM: ").append(Build.DISPLAY).append('\n');
        s.append("- Kernel: ").append(Setup.kernelRelease()).append('\n');
        s.append("- Memory: ").append(Setup.bytes(Setup.totalMemory(c))).append('\n');
        Setup.CpuCheck cpu = Setup.checkCpu();
        String missing = cpu.missingRequired;
        s.append("- CPU: ").append(missing == null ? "ok" : missing.isEmpty() ? "not arm64" : "missing " + missing)
                .append(cpu.emulated == null ? "" : ", in software: " + cpu.emulated).append('\n');
        s.append("- Setup: ").append(Setup.needed(c) ? "not done" : "done")
                .append(", firmware ").append(Kernel.hasFirmware(c) ? "installed" : "not installed").append('\n');
        String activeGpu = GpuDriver.lastActive(c);
        s.append("- GPU driver: ").append(GpuDriver.mode(c).name());
        if (!activeGpu.isEmpty()) s.append(" (").append(activeGpu).append(')');
        s.append('\n');
        return s.toString();
    }

    private String version() {
        return UpdateCheck.currentVersion(this);
    }

    // ---- the pieces ----

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private TextView label(LinearLayout parent, CharSequence s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        parent.addView(t);
        return t;
    }

    private void paragraph(CharSequence s) {
        TextView t = label(body, s, 14, GREY);
        t.setPadding(dp(4), dp(16), dp(4), 0);
    }

    /** A card of rows, with a heading above it if one is given. */
    private LinearLayout group(String heading) {
        if (heading != null) {
            TextView h = label(body, heading.toUpperCase(java.util.Locale.getDefault()), 13, GREY);
            h.setPadding(dp(16), dp(24), dp(16), 0);
        }
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(12));
        g.setBackground(bg);
        g.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(heading != null ? 8 : 20);
        body.addView(g, lp);
        return g;
    }

    /** A row of a card: its label, a line under it if given (returned, to change), and a chevron. */
    private TextView row(LinearLayout group, String label, String detail, View.OnClickListener click) {
        if (group.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = dp(16);
            group.addView(line, lp);
        }
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(12), dp(12), dp(12));
        r.setMinimumHeight(dp(52));
        r.setBackground(ripple());
        r.setOnClickListener(click);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        label(texts, label, 17, WHITE);
        TextView d = detail != null ? label(texts, detail, 13, GREY) : null;
        r.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextSize(22);
        chevron.setTextColor(GREY);
        chevron.setPadding(dp(8), 0, 0, dp(2));
        r.addView(chevron);
        group.addView(r);
        return d;
    }

    private Drawable ripple() {
        return new RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), null,
                new android.graphics.drawable.ColorDrawable(Color.WHITE));
    }

    private boolean hasAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            return getString(R.string.licenses_missing, name);
        }
    }
}
