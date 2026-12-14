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
import android.widget.ImageView;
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
 * Machbox Material 3 main shell with 3 tabs:
 *  1. Контейнеры (imported .ipa library + SAF importer + BottomSheet settings)
 *  2. База iOS (shared iOS base cache with compact -minimal install + collapsible log)
 *  3. Диагностика (3 clear status badges + collapsible technical log for p0probe/mali0/PanVK)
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
    private TextView badgeRuntimeStatus;
    private TextView txtRuntimeStatus;
    private MaterialSwitch swRuntimeMinimal;
    private LinearProgressIndicator progressRuntime;
    private TextView txtRuntimeProgress;
    private MaterialButton btnRuntimeLocalIpsw;
    private MaterialButton btnRuntimeDownload;
    private MaterialButton btnRuntimeCancel;
    private MaterialButton btnRuntimeClear;
    private View boxRuntimeDetails;
    private ImageView imgRuntimeChevron;
    private TextView txtRuntimeLog;
    private boolean runtimeDetailsExpanded;

    // Diagnostics views
    private MaterialButton btnRunDiag;
    private LinearProgressIndicator progressDiag;
    private TextView badgeDiagCpu;
    private TextView badgeDiagMali;
    private TextView badgeDiagPanvk;
    private View boxDiagDetails;
    private ImageView imgDiagChevron;
    private TextView txtDiagLog;
    private boolean diagDetailsExpanded;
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
        resetDiagBadges();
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
        badgeRuntimeStatus = findViewById(R.id.badge_runtime_status);
        txtRuntimeStatus = findViewById(R.id.txt_runtime_status);
        swRuntimeMinimal = findViewById(R.id.sw_runtime_minimal);
        progressRuntime = findViewById(R.id.progress_runtime);
        txtRuntimeProgress = findViewById(R.id.txt_runtime_progress);
        btnRuntimeLocalIpsw = findViewById(R.id.btn_runtime_local_ipsw);
        btnRuntimeDownload = findViewById(R.id.btn_runtime_download);
        btnRuntimeCancel = findViewById(R.id.btn_runtime_cancel);
        btnRuntimeClear = findViewById(R.id.btn_runtime_clear);
        boxRuntimeDetails = findViewById(R.id.box_runtime_details);
        imgRuntimeChevron = findViewById(R.id.img_runtime_details_chevron);
        txtRuntimeLog = findViewById(R.id.txt_runtime_log);

        View toggleRow = findViewById(R.id.row_runtime_details_toggle);
        toggleRow.setOnClickListener(v -> {
            runtimeDetailsExpanded = !runtimeDetailsExpanded;
            boxRuntimeDetails.setVisibility(runtimeDetailsExpanded ? View.VISIBLE : View.GONE);
            imgRuntimeChevron.setImageResource(
                    runtimeDetailsExpanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more);
        });

        btnRuntimeLocalIpsw.setOnClickListener(v -> pickIpswLauncher.launch(new String[]{"*/*"}));
        btnRuntimeDownload.setOnClickListener(v -> startRuntimeDownload());
        btnRuntimeCancel.setOnClickListener(v -> runtime.cancel());
        btnRuntimeClear.setOnClickListener(v -> confirmClearRuntime());
    }

    private void setupDiagnosticsPane() {
        btnRunDiag = findViewById(R.id.btn_run_diagnostics);
        progressDiag = findViewById(R.id.progress_diag);
        badgeDiagCpu = findViewById(R.id.badge_diag_cpu);
        badgeDiagMali = findViewById(R.id.badge_diag_mali);
        badgeDiagPanvk = findViewById(R.id.badge_diag_panvk);
        boxDiagDetails = findViewById(R.id.box_diag_details);
        imgDiagChevron = findViewById(R.id.img_diag_details_chevron);
        txtDiagLog = findViewById(R.id.txt_diag_log);
        MaterialButton btnCopy = findViewById(R.id.btn_copy_diag_log);

        View toggleRow = findViewById(R.id.row_diag_details_toggle);
        toggleRow.setOnClickListener(v -> {
            diagDetailsExpanded = !diagDetailsExpanded;
            boxDiagDetails.setVisibility(diagDetailsExpanded ? View.VISIBLE : View.GONE);
            imgDiagChevron.setImageResource(
                    diagDetailsExpanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more);
        });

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
        boolean ready = runtime.isReady();
        if (ready) {
            ContainerAdapter.styleBadge(this, badgeRuntimeStatus,
                    getString(R.string.runtime_badge_ready),
                    R.color.status_ok_container, R.color.status_on_ok_container);
        } else {
            ContainerAdapter.styleBadge(this, badgeRuntimeStatus,
                    getString(R.string.runtime_badge_missing),
                    R.color.status_neutral_container, R.color.status_on_neutral_container);
        }
        txtRuntimeStatus.setText(runtime.statusSummary());
        btnRuntimeClear.setVisibility(ready ? View.VISIBLE : View.GONE);
    }

    private void resetDiagBadges() {
        String idle = getString(R.string.diag_badge_idle);
        ContainerAdapter.styleBadge(this, badgeDiagCpu, idle,
                R.color.status_neutral_container, R.color.status_on_neutral_container);
        ContainerAdapter.styleBadge(this, badgeDiagMali, idle,
                R.color.status_neutral_container, R.color.status_on_neutral_container);
        ContainerAdapter.styleBadge(this, badgeDiagPanvk, idle,
                R.color.status_neutral_container, R.color.status_on_neutral_container);
    }

    private void setDiagBadgesRunning() {
        String running = getString(R.string.diag_badge_running);
        ContainerAdapter.styleBadge(this, badgeDiagCpu, running,
                R.color.status_warn_container, R.color.status_on_warn_container);
        ContainerAdapter.styleBadge(this, badgeDiagMali, running,
                R.color.status_warn_container, R.color.status_on_warn_container);
        ContainerAdapter.styleBadge(this, badgeDiagPanvk, running,
                R.color.status_warn_container, R.color.status_on_warn_container);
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
                            ? "Добавлен " + record.displayName + " (обнаружена DRM-защита)"
                            : "Контейнер " + record.displayName + " добавлен";
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    importProgress.setVisibility(View.GONE);
                    fabImport.setEnabled(true);
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Не удалось добавить .ipa")
                            .setMessage(e.getMessage())
                            .setPositiveButton("Понятно", null)
                            .show();
                });
            }
        });
    }

    private void onIpswPicked(Uri uri) {
        if (uri == null) return;
        boolean minimal = swRuntimeMinimal.isChecked();
        setRuntimeBusy(true);
        txtRuntimeLog.setText("Запуск подготовки из локального файла .ipsw…\n");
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
                    appendRuntimeLog((ok ? "Готово: " : "Ошибка: ") + message);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        }));
    }

    private void startRuntimeDownload() {
        boolean minimal = swRuntimeMinimal.isChecked();
        setRuntimeBusy(true);
        txtRuntimeLog.setText("Загрузка образа iOS " + RuntimeManager.IOS_VERSION + "…\n");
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
                    appendRuntimeLog((ok ? "Готово: " : "Ошибка: ") + message);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        }));
    }

    private void confirmClearRuntime() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Удалить системную базу iOS?")
                .setMessage("Ваши контейнеры сохранятся, но для запуска потребуется снова установить базу iOS.")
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
        setDiagBadgesRunning();
        txtDiagLog.setText(getString(R.string.diag_running));

        ioPool.execute(() -> {
            HardwareDiagnostics.Report report = HardwareDiagnostics.runAll(this);
            runOnUiThread(() -> {
                btnRunDiag.setEnabled(true);
                progressDiag.setVisibility(View.GONE);

                if (report.p0Ok) {
                    ContainerAdapter.styleBadge(this, badgeDiagCpu,
                            getString(R.string.diag_badge_ok),
                            R.color.status_ok_container, R.color.status_on_ok_container);
                } else {
                    ContainerAdapter.styleBadge(this, badgeDiagCpu,
                            getString(R.string.diag_badge_fail),
                            R.color.status_error_container, R.color.status_on_error_container);
                }

                if (report.maliAccessibleInApp) {
                    ContainerAdapter.styleBadge(this, badgeDiagMali,
                            getString(R.string.diag_badge_allowed),
                            R.color.status_ok_container, R.color.status_on_ok_container);
                } else {
                    ContainerAdapter.styleBadge(this, badgeDiagMali,
                            getString(R.string.diag_badge_blocked),
                            R.color.status_error_container, R.color.status_on_error_container);
                }

                if (report.panvkPassed) {
                    ContainerAdapter.styleBadge(this, badgeDiagPanvk,
                            getString(R.string.diag_badge_ok),
                            R.color.status_ok_container, R.color.status_on_ok_container);
                } else {
                    ContainerAdapter.styleBadge(this, badgeDiagPanvk,
                            getString(R.string.diag_badge_unavailable),
                            R.color.status_error_container, R.color.status_on_error_container);
                }

                lastDiagLog = report.fullLog;
                txtDiagLog.setText(report.fullLog);
            });
        });
    }

    @Override
    public void onLaunch(ContainerRecord record) {
        if (record.encrypted) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Обнаружена DRM-защита")
                    .setMessage("Приложение «" + record.displayName
                            + "» зашифровано FairPlay. Без предварительной расшифровки оно может не запуститься. Попробовать всё равно?")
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
                    .setTitle("Не установлена база iOS")
                    .setMessage("Перед первым запуском контейнера установите общую системную базу во вкладке «База iOS».")
                    .setPositiveButton("Открыть вкладку", (d, w) -> {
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
        String statusText = record.encrypted
                ? getString(R.string.badge_encrypted)
                : (!record.arm64 ? getString(R.string.badge_not_arm64) : getString(R.string.badge_ready));
        subtitle.setText(record.bundleId + " · v" + record.version + " · " + statusText);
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
                    .setTitle("Удалить «" + record.displayName + "»?")
                    .setMessage("Все файлы и сохранённые данные этого контейнера будут удалены.")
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
