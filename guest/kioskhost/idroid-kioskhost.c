// SPDX-License-Identifier: GPL-3.0-or-later
/*
 * idroid-kioskhost — Clean-room minimal single-app container supervisor for Machbox.
 * Replaces SpringBoard under the `container` launchd profile.
 */

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#define KIOSK_CONFIG_PATH "/private/var/mobile/Library/Machbox/target.env"
#define KIOSK_READY_PATH  "/private/var/run/machbox-kiosk.ready"
#define KIOSK_MAX_PATH    1024

static volatile sig_atomic_t g_stop = 0;
static volatile pid_t g_child_pid = -1;

static void on_signal(int sig) {
    g_stop = sig;
    pid_t pid = g_child_pid;
    if (pid > 0) kill(pid, sig);
}

static void mkdir_p(const char *path) {
    char tmp[KIOSK_MAX_PATH];
    size_t len = strlen(path);
    if (len == 0 || len >= sizeof(tmp)) return;
    memcpy(tmp, path, len + 1);
    for (char *p = tmp + 1; *p; ++p) {
        if (*p == '/') {
            *p = '\0';
            mkdir(tmp, 0755);
            *p = '/';
        }
    }
    mkdir(tmp, 0755);
}

static void trim_crlf(char *s) {
    size_t n = strlen(s);
    while (n > 0 && (s[n - 1] == '\n' || s[n - 1] == '\r')) s[--n] = '\0';
}

static void load_target_env(const char *path) {
    FILE *f = fopen(path, "r");
    if (!f) return;
    char line[KIOSK_MAX_PATH * 2];
    while (fgets(line, sizeof(line), f)) {
        trim_crlf(line);
        if (line[0] == '\0' || line[0] == '#') continue;
        char *eq = strchr(line, '=');
        if (!eq || eq == line) continue;
        *eq = '\0';
        setenv(line, eq + 1, 1);
    }
    fclose(f);
}

static void write_ready_marker(pid_t child, const char *bundle_id, const char *exec_path) {
    int fd = open(KIOSK_READY_PATH, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) return;
    char buf[KIOSK_MAX_PATH + 256];
    int n = snprintf(buf, sizeof(buf), "pid=%ld\nbundle=%s\nexec=%s\n",
                     (long)child, bundle_id ? bundle_id : "", exec_path ? exec_path : "");
    if (n > 0) (void)write(fd, buf, (size_t)n);
    close(fd);
}

static void ensure_container_layout(const char *data_root) {
    if (!data_root || !data_root[0]) return;
    const char *subdirs[] = {
        "Documents", "Library", "Library/Caches",
        "Library/Preferences", "Library/Application Support", "tmp",
    };
    mkdir_p(data_root);
    char full[KIOSK_MAX_PATH];
    for (size_t i = 0; i < sizeof(subdirs) / sizeof(subdirs[0]); ++i) {
        int n = snprintf(full, sizeof(full), "%s/%s", data_root, subdirs[i]);
        if (n > 0 && (size_t)n < sizeof(full)) mkdir_p(full);
    }
    setenv("HOME", data_root, 1);
    setenv("CFFIXED_USER_HOME", data_root, 1);
    int n = snprintf(full, sizeof(full), "%s/tmp", data_root);
    if (n > 0 && (size_t)n < sizeof(full)) setenv("TMPDIR", full, 1);
}

int main(int argc, char **argv) {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = on_signal;
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);

    const char *cfg_path = getenv("MACHBOX_TARGET_ENV");
    if (!cfg_path || !cfg_path[0]) cfg_path = KIOSK_CONFIG_PATH;
    load_target_env(cfg_path);

    const char *exec_path = getenv("MACHBOX_APP_EXEC");
    const char *bundle_path = getenv("MACHBOX_APP_BUNDLE");
    const char *bundle_id = getenv("MACHBOX_BUNDLE_ID");
    const char *data_root = getenv("MACHBOX_CONTAINER_DATA");

    if ((!exec_path || !exec_path[0]) && argc > 1) exec_path = argv[1];
    if (!exec_path || !exec_path[0]) {
        fprintf(stderr, "idroid-kioskhost: no MACHBOX_APP_EXEC configured; idling.\n");
        while (!g_stop) sleep(5);
        return 0;
    }

    ensure_container_layout(data_root);
    setenv("RB_DISABLE_GPU", "1", 0);
    setenv("CA_DISABLE_COMPUTE_BLUR", "1", 0);
    setenv("CA_DISABLE_BACKDROP_COMPUTE", "1", 0);
    setenv("CA_DISABLE_PRECOMPILED_PIPELINES", "1", 0);
    setenv("CA_DISABLE_COMPRESSED_CG_IMAGES", "1", 0);

    if (bundle_path && bundle_path[0]) (void)chdir(bundle_path);

    fprintf(stderr, "idroid-kioskhost: launching %s (bundle=%s)\n",
            exec_path, bundle_id ? bundle_id : "(unknown)");
    fflush(stderr);

    pid_t pid = fork();
    if (pid < 0) return 1;
    if (pid == 0) {
        char *child_argv[2] = {(char *)exec_path, NULL};
        execv(exec_path, child_argv);
        fprintf(stderr, "idroid-kioskhost: execv(%s) failed: %s\n", exec_path, strerror(errno));
        _exit(127);
    }

    g_child_pid = pid;
    write_ready_marker(pid, bundle_id, exec_path);
    int status = 0;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno == EINTR) continue;
        break;
    }
    g_child_pid = -1;
    unlink(KIOSK_READY_PATH);
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 0;
}
