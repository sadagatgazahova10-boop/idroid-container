// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Machbox main Material 3 shell with 3 focused tabs:
 *  1. Контейнеры (imported .ipa library + SAF importer + BottomSheet settings)
 *  2. Runtime (shared iOS base cache with -minimal and Helio G100 flags)
 *  3. Диагностика (in-APK p0probe + /dev/mali0 + PanVK gpu-host verification)
 */
public final class MainActivity extends AppCompatActivity implements ContainerAdapter.Listener {
    private final ExecutorService ioPool = Executors.newCachedThreadPool();

    private ContainerStore store;
    private RuntimeManager runtime;
    private ContainerAdapter adapter;

    private MaterialToolbar toolbar;
    private View paneLibrary;
    private View paneRuntime;
    private View paneDiagnostics;
    private ExtendedFloatingActionButton fabImport;

    // Library views
    private View emptyLibraryCard;
    private LinearProgressIndicator importProgress;

    // Runtime views
    private TextView txtRuntimeStatus;
    private MaterialSwitch swRuntimeMinimal;
    private LinearProgressIndicator progressRuntime;
    private TextView txtRuntimeProgress;
    private MaterialButton btnRuntimeLocalIpsw;
    private MaterialButton btnRuntimeDownload;
    private MaterialButton btnRuntimeCancel;
    private MaterialButton btnRuntimeClear;
    private TextView txtRuntimeLog;

    // Diagnostics views
    private MaterialButton btnRunDiag;
    private LinearProgressIndicator progressDiag;
    private TextView txtDiagVerdict;
    private TextView txtDiagLog;
    private String lastDiagLog = "";

    private final ActivityResultLauncher<String[]> pickIpaLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onIpaPicked);

    private final ActivityResultLauncher<String[]> pickIpswLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onIpswPicked);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        store = new ContainerStore(this);
        runtime = new RuntimeManager(this);

        toolbar = findViewById(R.id.toolbar);
        paneLibrary = findViewById(R.id.pane_library);
        paneRuntime = findViewById(R.id.pane_runtime);
        paneDiagnostics = findViewById(R.id.pane_diagnostics);
        fabImport = findViewById(R.id.fab_import_ipa);

        setupLibraryPane();
        setupRuntimePane();
        setupDiagnosticsPane();
        setupNavigation();

        refreshLibrary();
        refreshRuntimeStatus();
    }

    private void setupLibraryPane() {
        RecyclerView rv = findViewById(R.id.recycler_containers);
        emptyLibraryCard = findViewById(R.id.card_empty_library);
        importProgress = findViewById(R.id.progress_import);

        adapter = new ContainerAdapter(store.containersRoot(), this);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);

        fabImport.setOnClickListener(v -> pickIpaLauncher.launch(new String[]{"*/*"}));
    }

    private void setupRuntimePane() {
        txtRuntimeStatus = findViewById(R.id.txt_runtime_status);
        swRuntimeMinimal = findViewById(R.id.sw_runtime_minimal);
        progressRuntime = findViewById(R.id.progress_runtime);
        txtRuntimeProgress = findViewById(R.id.txt_runtime_progress);
        btnRuntimeLocalIpsw = findViewById(R.id.btn_runtime_local_ipsw);
        btnRuntimeDownload = findViewById(R.id.btn_runtime_download);
        btnRuntimeCancel = findViewById(R.id.btn_runtime_cancel);
        btnRuntimeClear = findViewById(R.id.btn_runtime_clear);
        txtRuntimeLog = findViewById(R.id.txt_runtime_log);

        btnRuntimeLocalIpsw.setOnClickListener(v -> pickIpswLauncher.launch(new String[]{"*/*"}));
        btnRuntimeDownload.setOnClickListener(v -> startRuntimeDownload());
        btnRuntimeCancel.setOnClickListener(v -> runtime.cancel());
        btnRuntimeClear.setOnClickListener(v -> confirmClearRuntime());
    }

    private void setupDiagnosticsPane() {
        btnRunDiag = findViewById(R.id.btn_run_diagnostics);
        progressDiag = findViewById(R.id.progress_diag);
        txtDiagVerdict = findViewById(R.id.txt_diag_verdict);
        txtDiagLog = findViewById(R.id.txt_diag_log);
        MaterialButton btnCopy = findViewById(R.id.btn_copy_diag_log);

        btnRunDiag.setOnClickListener(v -> runHardwareDiagnostics());
        btnCopy.setOnClickListener(v -> {
            if (lastDiagLog.isEmpty()) return;
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Machbox Diagnostics", lastDiagLog));
                Toast.makeText(this, R.string.diag_copied, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void setupNavigation() {
        BottomNavigationView nav = findViewById(R.id.bottom_nav);
        nav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_library) {
                showPane(paneLibrary, getString(R.string.app_name), true);
                refreshLibrary();
                return true;
            } else if (id == R.id.nav_runtime) {
                showPane(paneRuntime, getString(R.string.tab_runtime), false);
                refreshRuntimeStatus();
                return true;
            } else if (id == R.id.nav_diagnostics) {
                showPane(paneDiagnostics, getString(R.string.tab_diagnostics), false);
                return true;
            }
            return false;
        });
    }

    private void showPane(View active, String title, boolean showFab) {
        paneLibrary.setVisibility(active == paneLibrary ? View.VISIBLE : View.GONE);
        paneRuntime.setVisibility(active == paneRuntime ? View.VISIBLE : View.GONE);
        paneDiagnostics.setVisibility(active == paneDiagnostics ? View.VISIBLE : View.GONE);
        toolbar.setTitle(title);
        if (showFab) fabImport.show();
        else fabImport.hide();
    }

    private void refreshLibrary() {
        List<ContainerRecord> list = store.list();
        adapter.submitList(list);
        emptyLibraryCard.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void refreshRuntimeStatus() {
        txtRuntimeStatus.setText(runtime.statusSummary());
        btnRuntimeClear.setVisibility(runtime.isReady() ? View.VISIBLE : View.GONE);
    }

    private void onIpaPicked(Uri uri) {
        if (uri == null) return;
        importProgress.setVisibility(View.VISIBLE);
        fabImport.setEnabled(false);
        ioPool.execute(() -> {
            try {
                ContainerRecord record = IpaImporter.importFromUri(this, store, uri);
                runOnUiThread(() -> {
                    importProgress.setVisibility(View.GONE);
                    fabImport.setEnabled(true);
                    refreshLibrary();
                    String msg = record.encrypted
                            ? "Импортирован " + record.displayName + " (Внимание: FairPlay cryptid=" + record.cryptId + ")"
                            : "Импортирован контейнер " + record.displayName;
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    importProgress.setVisibility(View.GONE);
                    fabImport.setEnabled(true);
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Ошибка импорта .ipa")
                            .setMessage(e.getMessage())
                            .setPositiveButton("OK", null)
                            .show();
                });
            }
        });
    }

    private void onIpswPicked(Uri uri) {
        if (uri == null) return;
        boolean minimal = swRuntimeMinimal.isChecked();
        setRuntimeBusy(true);
        txtRuntimeLog.setText("Запуск установки из локального .ipsw…\n");
        ioPool.execute(() -> runtime.installFromLocalIpsw(uri, minimal, new RuntimeManager.Callback() {
            @Override
            public void onProgress(int percent, String stage, String logLine) {
                runOnUiThread(() -> updateRuntimeProgress(percent, stage, logLine));
            }

            @Override
            public void onFinished(boolean ok, String message) {
                runOnUiThread(() -> {
                    setRuntimeBusy(false);
                    refreshRuntimeStatus();
                    appendRuntimeLog((ok ? "OK: " : "ERR: ") + message);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        }));
    }

    private void startRuntimeDownload() {
        boolean minimal = swRuntimeMinimal.isChecked();
        setRuntimeBusy(true);
        txtRuntimeLog.setText("Начинаем загрузку iPhone14,7 iOS " + RuntimeManager.IOS_VERSION + "…\n");
        ioPool.execute(() -> runtime.downloadAndInstall(minimal, new RuntimeManager.Callback() {
            @Override
            public void onProgress(int percent, String stage, String logLine) {
                runOnUiThread(() -> updateRuntimeProgress(percent, stage, logLine));
            }

            @Override
            public void onFinished(boolean ok, String message) {
                runOnUiThread(() -> {
                    setRuntimeBusy(false);
                    refreshRuntimeStatus();
                    appendRuntimeLog((ok ? "OK: " : "ERR: ") + message);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        }));
    }

    private void confirmClearRuntime() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Удалить общую базу iOS?")
                .setMessage("Импортированные контейнеры .ipa останутся, но для их запуска потребуется повторная установка базы.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (d, w) -> ioPool.execute(() -> {
                    runtime.clearRuntime();
                    runOnUiThread(this::refreshRuntimeStatus);
                }))
                .show();
    }

    private void setRuntimeBusy(boolean busy) {
        btnRuntimeLocalIpsw.setEnabled(!busy);
        btnRuntimeDownload.setEnabled(!busy);
        swRuntimeMinimal.setEnabled(!busy);
        btnRuntimeCancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        progressRuntime.setVisibility(busy ? View.VISIBLE : View.GONE);
        txtRuntimeProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void updateRuntimeProgress(int percent, String stage, String logLine) {
        progressRuntime.setIndeterminate(false);
        progressRuntime.setProgress(Math.max(0, Math.min(100, percent)));
        txtRuntimeProgress.setText(stage + " (" + percent + "%)");
        if (logLine != null && !logLine.isEmpty()) {
            appendRuntimeLog(logLine);
        }
    }

    private void appendRuntimeLog(String line) {
        String current = txtRuntimeLog.getText().toString();
        if (current.length() > 8000) {
            current = current.substring(current.length() - 4000);
        }
        txtRuntimeLog.setText(current + line + "\n");
    }

    private void runHardwareDiagnostics() {
        btnRunDiag.setEnabled(false);
        progressDiag.setVisibility(View.VISIBLE);
        txtDiagVerdict.setText(R.string.diag_status_running);
        txtDiagLog.setText("Выполняем p0probe + /dev/mali0 + PanVK…");

        ioPool.execute(() -> {
            HardwareDiagnostics.Report report = HardwareDiagnostics.runAll(this);
            runOnUiThread(() -> {
                btnRunDiag.setEnabled(true);
                progressDiag.setVisibility(View.GONE);
                txtDiagVerdict.setText(report.verdict);
                lastDiagLog = report.fullLog;
                txtDiagLog.setText(report.fullLog);
            });
        });
    }

    @Override
    public void onLaunch(ContainerRecord record) {
        if (record.encrypted) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Приложение зашифровано FairPlay")
                    .setMessage(record.displayName + " имеет cryptid=" + record.cryptId
                            + ". Зашифрованные .ipa из App Store не могут исполняться без расшифровки. Всё равно попробовать запустить?")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Запустить", (d, w) -> launchContainerActivity(record))
                    .show();
            return;
        }
        launchContainerActivity(record);
    }

    private void launchContainerActivity(ContainerRecord record) {
        if (!runtime.isReady()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Требуется база iOS (Runtime)")
                    .setMessage("Сначала установите общую iOS-базу во вкладке Runtime (рекомендуется режим -minimal ~5–6 ГБ).")
                    .setPositiveButton("Перейти в Runtime", (d, w) -> {
                        BottomNavigationView nav = findViewById(R.id.bottom_nav);
                        nav.setSelectedItemId(R.id.nav_runtime);
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        Intent intent = new Intent(this, ContainerRunActivity.class);
        intent.putExtra(ContainerRunActivity.EXTRA_CONTAINER_ID, record.id);
        startActivity(intent);
    }

    @Override
    public void onSettings(ContainerRecord record) {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_container_settings, null);
        sheet.setContentView(view);

        TextView title = view.findViewById(R.id.sheet_title);
        TextView subtitle = view.findViewById(R.id.sheet_subtitle);
        RadioGroup rgMode = view.findViewById(R.id.rg_launch_mode);
        RadioGroup rgGfx = view.findViewById(R.id.rg_graphics);
        MaterialSwitch swSmallFloor = view.findViewById(R.id.sw_small_floor);
        MaterialButtonToggleGroup toggleRam = view.findViewById(R.id.toggle_surface_ram);
        MaterialButtonToggleGroup toggleHz = view.findViewById(R.id.toggle_refresh);
        TextView txtDataPath = view.findViewById(R.id.txt_data_path);
        MaterialButton btnDelete = view.findViewById(R.id.btn_sheet_delete);
        MaterialButton btnSave = view.findViewById(R.id.btn_sheet_save);

        title.setText(record.displayName);
        subtitle.setText(record.bundleId + " · " + record.machOSummary);
        txtDataPath.setText(record.dataDir(store.containersRoot()).getPath());

        if (record.config.launchMode == ContainerConfig.LaunchMode.DIRECT_EXEC) {
            rgMode.check(R.id.rb_mode_direct);
        } else if (record.config.launchMode == ContainerConfig.LaunchMode.FULL_IOS) {
            rgMode.check(R.id.rb_mode_full);
        } else {
            rgMode.check(R.id.rb_mode_kiosk);
        }

        if (record.config.graphicsMode == ContainerConfig.GraphicsMode.CPU_SOFTWARE) {
            rgGfx.check(R.id.rb_gfx_cpu);
        } else if (record.config.graphicsMode == ContainerConfig.GraphicsMode.LLVMPIPE) {
            rgGfx.check(R.id.rb_gfx_llvmpipe);
        } else {
            rgGfx.check(R.id.rb_gfx_panvk);
        }

        swSmallFloor.setChecked(record.config.smallFloor);
        toggleRam.check(record.config.surfaceRamMb == 256 ? R.id.btn_ram_256 : R.id.btn_ram_512);
        toggleHz.check(record.config.refreshHz == 30 ? R.id.btn_hz_30 : R.id.btn_hz_60);

        btnSave.setOnClickListener(v -> {
            int mId = rgMode.getCheckedRadioButtonId();
            if (mId == R.id.rb_mode_direct) record.config.launchMode = ContainerConfig.LaunchMode.DIRECT_EXEC;
            else if (mId == R.id.rb_mode_full) record.config.launchMode = ContainerConfig.LaunchMode.FULL_IOS;
            else record.config.launchMode = ContainerConfig.LaunchMode.KIOSK;

            int gId = rgGfx.getCheckedRadioButtonId();
            if (gId == R.id.rb_gfx_cpu) record.config.graphicsMode = ContainerConfig.GraphicsMode.CPU_SOFTWARE;
            else if (gId == R.id.rb_gfx_llvmpipe) record.config.graphicsMode = ContainerConfig.GraphicsMode.LLVMPIPE;
            else record.config.graphicsMode = ContainerConfig.GraphicsMode.AUTO_PANVK;

            record.config.smallFloor = swSmallFloor.isChecked();
            record.config.surfaceRamMb = toggleRam.getCheckedButtonId() == R.id.btn_ram_256 ? 256 : 512;
            record.config.refreshHz = toggleHz.getCheckedButtonId() == R.id.btn_hz_30 ? 30 : 60;

            try {
                store.upsert(record);
                refreshLibrary();
            } catch (IOException e) {
                Toast.makeText(this, "Не удалось сохранить настройки: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
            sheet.dismiss();
        });

        btnDelete.setOnClickListener(v -> {
            sheet.dismiss();
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Удалить контейнер " + record.displayName + "?")
                    .setMessage("Все файлы и изолированные данные этого контейнера будут удалены.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Удалить", (d, w) -> ioPool.execute(() -> {
                        try {
                            store.delete(record.id);
                        } catch (IOException ignored) { }
                        runOnUiThread(this::refreshLibrary);
                    }))
                    .show();
        });

        sheet.show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ioPool.shutdownNow();
    }
}
