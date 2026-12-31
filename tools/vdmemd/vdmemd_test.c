/* Unit tests for tools/vdmemd/vdmemd.c */
#define _GNU_SOURCE
#include <assert.h>
#include <errno.h>
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/types.h>
#include <unistd.h>

/* Mock state for kill / getpriority / setpriority */
#define MAX_MOCK_TIDS 64
#define MAX_MOCK_SIGS 64

typedef struct {
    pid_t tid;
    int nice_val;
    int set_calls;
    int sched_policy;
    int sched_calls;
    int ioprio;
    int ioprio_calls;
} MockTid;

typedef struct {
    pid_t pid;
    int sig;
} MockSig;

static MockTid g_mock_tids[MAX_MOCK_TIDS];
static int g_mock_tid_count = 0;

static MockSig g_mock_sigs[MAX_MOCK_SIGS];
static int g_mock_sig_count = 0;
static int g_mock_fadvise_count = 0;
static int g_mock_willneed_count = 0;

static void mock_reset(void)
{
    g_mock_tid_count = 0;
    g_mock_sig_count = 0;
    g_mock_fadvise_count = 0;
    g_mock_willneed_count = 0;
}

static int mock_fadvise(int fd)
{
    (void)fd;
    g_mock_fadvise_count++;
    return 0;
}

static int mock_fadvise_willneed(int fd)
{
    (void)fd;
    g_mock_willneed_count++;
    return 0;
}

static MockTid *mock_get_or_add_tid(pid_t tid)
{
    for (int i = 0; i < g_mock_tid_count; i++) {
        if (g_mock_tids[i].tid == tid)
            return &g_mock_tids[i];
    }
    assert(g_mock_tid_count < MAX_MOCK_TIDS);
    MockTid *t = &g_mock_tids[g_mock_tid_count++];
    memset(t, 0, sizeof(*t));
    t->tid = tid;
    t->sched_policy = -1;
    t->ioprio = -1;
    return t;
}

static void mock_set_tid_nice(pid_t tid, int nice_val)
{
    MockTid *t = mock_get_or_add_tid(tid);
    t->nice_val = nice_val;
}

static MockTid *mock_find_tid(pid_t tid)
{
    for (int i = 0; i < g_mock_tid_count; i++) {
        if (g_mock_tids[i].tid == tid)
            return &g_mock_tids[i];
    }
    return NULL;
}

static int mock_kill(pid_t pid, int sig)
{
    if (sig != 0) {
        assert(g_mock_sig_count < MAX_MOCK_SIGS);
        g_mock_sigs[g_mock_sig_count].pid = pid;
        g_mock_sigs[g_mock_sig_count].sig = sig;
        g_mock_sig_count++;
    }
    return 0;
}

static int mock_getpriority(int which, id_t who)
{
    (void)which;
    MockTid *t = mock_find_tid((pid_t)who);
    if (!t) {
        errno = ESRCH;
        return -1;
    }
    errno = 0;
    return t->nice_val;
}

static int mock_setpriority(int which, id_t who, int prio)
{
    (void)which;
    MockTid *t = mock_find_tid((pid_t)who);
    if (!t) {
        errno = ESRCH;
        return -1;
    }
    t->nice_val = prio;
    t->set_calls++;
    return 0;
}

static int count_sig(pid_t pid, int sig)
{
    int c = 0;
    for (int i = 0; i < g_mock_sig_count; i++) {
        if (g_mock_sigs[i].pid == pid && g_mock_sigs[i].sig == sig)
            c++;
    }
    return c;
}

static int mock_sched_setscheduler(pid_t pid, int policy, const struct sched_param *param)
{
    (void)param;
    MockTid *t = mock_get_or_add_tid(pid);
    t->sched_policy = policy;
    t->sched_calls++;
    return 0;
}

static int mock_ioprio_set(int which, int who, int ioprio)
{
    (void)which;
    MockTid *t = mock_get_or_add_tid((pid_t)who);
    t->ioprio = ioprio;
    t->ioprio_calls++;
    return 0;
}

#define VDMEMD_TEST 1
#define vd_kill mock_kill
#define vd_getpriority mock_getpriority
#define vd_setpriority mock_setpriority
#define vd_sched_setscheduler mock_sched_setscheduler
#define vd_ioprio_set mock_ioprio_set
#define vd_fadvise mock_fadvise
#define vd_fadvise_willneed mock_fadvise_willneed
#include "vdmemd.c"

static void write_str(const char *path, const char *content)
{
    FILE *f = fopen(path, "wb");
    assert(f != NULL);
    fputs(content, f);
    fclose(f);
}

static void mkdir_p(const char *path)
{
    char tmp[512];
    snprintf(tmp, sizeof(tmp), "%s", path);
    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            mkdir(tmp, 0755);
            *p = '/';
        }
    }
    mkdir(tmp, 0755);
}

static void setup_mock_proc(const char *proc_root, pid_t pid, uid_t uid,
                            const char *pkg, int adj, const char *pidns)
{
    char dir[512], path[640], buf[256];
    snprintf(dir, sizeof(dir), "%s/%d", proc_root, (int)pid);
    mkdir_p(dir);

    snprintf(path, sizeof(path), "%s/status", dir);
    snprintf(buf, sizeof(buf), "Name:\tapp\nUid:\t%u\t%u\t%u\t%u\n",
             (unsigned)uid, (unsigned)uid, (unsigned)uid, (unsigned)uid);
    write_str(path, buf);

    snprintf(path, sizeof(path), "%s/cmdline", dir);
    write_str(path, pkg);

    snprintf(path, sizeof(path), "%s/oom_score_adj", dir);
    snprintf(buf, sizeof(buf), "%d\n", adj);
    write_str(path, buf);

    if (pidns) {
        snprintf(dir, sizeof(dir), "%s/%d/ns", proc_root, (int)pid);
        mkdir_p(dir);
        snprintf(path, sizeof(path), "%s/%d/ns/pid", proc_root, (int)pid);
        unlink(path);
        assert(symlink(pidns, path) == 0);
    }
}

static void setup_mock_thread(const char *proc_root, pid_t pid, pid_t tid,
                              const char *comm, int nice_val)
{
    char dir[512], path[640], buf[128];
    snprintf(dir, sizeof(dir), "%s/%d/task/%d", proc_root, (int)pid, (int)tid);
    mkdir_p(dir);
    snprintf(path, sizeof(path), "%s/comm", dir);
    snprintf(buf, sizeof(buf), "%s\n", comm);
    write_str(path, buf);
    mock_set_tid_nice(tid, nice_val);
}

static void reset_vdmemd_state(const char *work_dir, const char *ctl_dir, const char *proc_root)
{
    g_proc_count = 0;
    g_exclude_count = 0;
    g_stop = 0;
    g_init_pid = 0;
    g_has_pidns = 0;
    g_has_root_id = 0;
    g_core_libs_warmed = 0;
    g_init_pidns[0] = '\0';
    g_freeze_enabled = 1;
    g_parasite_enabled = 1;
    g_last_parasite_kill_ms = 0;
    g_parasite_key_count = 0;
    g_last_fadvise_ms = 0;
    g_last_compact_ms = 0;
    touch_ts_unmap();
    g_touch_ts_path = "";
    g_compact_path = "";
    g_grace_ms = 10000;
    g_emer_mb = 40;
    snprintf(g_work_dir, sizeof(g_work_dir), "%s", work_dir);
    snprintf(g_ctl_dir, sizeof(g_ctl_dir), "%s", ctl_dir);
    g_proc_root = proc_root;
    mock_reset();
}

static void set_file_mtime(const char *path, time_t sec)
{
    struct timeval tv[2];
    tv[0].tv_sec = sec;
    tv[0].tv_usec = 0;
    tv[1].tv_sec = sec;
    tv[1].tv_usec = 0;
    assert(utimes(path, tv) == 0);
}

int main(void)
{
    char base[] = "/tmp/vdmemd_test_XXXXXX";
    assert(mkdtemp(base) != NULL);

    char work_dir[256], ctl_dir[256], proc_dir[256], path[512];
    snprintf(work_dir, sizeof(work_dir), "%s/work", base);
    snprintf(ctl_dir, sizeof(ctl_dir), "%s/ctl", base);
    snprintf(proc_dir, sizeof(proc_dir), "%s/proc", base);
    mkdir_p(work_dir);
    mkdir_p(ctl_dir);
    mkdir_p(proc_dir);

    snprintf(path, sizeof(path), "%s/meminfo", proc_dir);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
    snprintf(path, sizeof(path), "%s/vmstat", proc_dir);
    write_str(path, "pgmajfault 100\n");

    /* 1. Fail-closed container boundary test */
    reset_vdmemd_state(work_dir, ctl_dir, proc_dir);
    setup_mock_proc(proc_dir, 1003, 10052, "com.example.cached", 900, "pid:[4026532222]");
    refresh_container_id();
    assert(g_has_pidns == 0 && g_has_root_id == 0);
    assert(pid_in_container(1003) == 0);

    /* Now create container init pid=500 with matching pidns */
    setup_mock_proc(proc_dir, 500, 0, "init", -1000, "pid:[4026532222]");
    snprintf(path, sizeof(path), "%s/pid", work_dir);
    write_str(path, "500\n");
    refresh_container_id();
    assert(g_has_pidns == 1);
    assert(pid_in_container(1003) == 1);

    /* Host process with different pidns must be rejected */
    setup_mock_proc(proc_dir, 1099, 10099, "com.host.app", 900, "pid:[4026531836]");
    assert(pid_in_container(1099) == 0);

    /* 2. Freeze threshold test: adj=200/500 NOT frozen, adj=900 frozen */
    reset_vdmemd_state(work_dir, ctl_dir, proc_dir);
    setup_mock_proc(proc_dir, 1001, 10050, "com.example.audio", 200, "pid:[4026532222]");
    setup_mock_proc(proc_dir, 1002, 10051, "com.example.service", 500, "pid:[4026532222]");
    setup_mock_proc(proc_dir, 1003, 10052, "com.example.cached", 900, "pid:[4026532222]");
    setup_mock_proc(proc_dir, 2001, 10053, "com.example.reader", 0, "pid:[4026532222]");

    /* Threads for fg app 2001 */
    setup_mock_thread(proc_dir, 2001, 2001, "example.reader", 0);
    setup_mock_thread(proc_dir, 2001, 2002, "RenderThread", 0);
    setup_mock_thread(proc_dir, 2001, 2003, "RenderThread", 1);
    setup_mock_thread(proc_dir, 2001, 2004, "HeapTaskDaemon", 10);
    setup_mock_thread(proc_dir, 2001, 2005, "AudioTrack", -16);
    setup_mock_thread(proc_dir, 2001, 2006, "Binder:2001_1", 0);
    setup_mock_thread(proc_dir, 2001, 2007, "RenderThread", -8);

    /* Write $X/fg */
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.example.reader\n");

    uint64_t prev_pgmaj = 100;
    int have_pgmaj = 1;
    int64_t last_kill_ms = 0;

    /* Tick 1 at t=1000ms */
    vdmemd_tick(1000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(1001, SIGSTOP) == 0);
    assert(count_sig(1002, SIGSTOP) == 0);
    assert(count_sig(1003, SIGSTOP) == 0);

    /* Check surgical thread nice boost on 2001 */
    assert(mock_find_tid(2001)->nice_val == -5 && mock_find_tid(2001)->set_calls == 1);
    assert(mock_find_tid(2002)->nice_val == -5 && mock_find_tid(2002)->set_calls == 1);
    assert(mock_find_tid(2003)->nice_val == -5 && mock_find_tid(2003)->set_calls == 1);
    assert(mock_find_tid(2004)->nice_val == 10 && mock_find_tid(2004)->set_calls == 0);
    assert(mock_find_tid(2005)->nice_val == -16 && mock_find_tid(2005)->set_calls == 0);
    assert(mock_find_tid(2006)->nice_val == 0 && mock_find_tid(2006)->set_calls == 0);
    assert(mock_find_tid(2007)->nice_val == -8 && mock_find_tid(2007)->set_calls == 0);

    /* Tick 2 at t=12000ms (past 10s grace) */
    vdmemd_tick(12000, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(1001, SIGSTOP) == 0); /* adj=200 protected */
    assert(count_sig(1002, SIGSTOP) == 0); /* adj=500 protected */
    assert(count_sig(1003, SIGSTOP) == 1); /* adj=900 frozen */
    assert(count_sig(1099, SIGSTOP) == 0); /* host process untouched */

    /* 3. Switch 2001 to background -> restore ONLY boosted tids to their original nice */
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.veradroid.home\n");
    snprintf(path, sizeof(path), "%s/2001/oom_score_adj", proc_dir);
    write_str(path, "700\n");

    vdmemd_tick(13000, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(mock_find_tid(2001)->nice_val == 0);
    assert(mock_find_tid(2002)->nice_val == 0);
    assert(mock_find_tid(2003)->nice_val == 1);  /* restored to original 1, not 0 */
    assert(mock_find_tid(2004)->nice_val == 10 && mock_find_tid(2004)->set_calls == 0);
    assert(mock_find_tid(2005)->nice_val == -16 && mock_find_tid(2005)->set_calls == 0);
    assert(mock_find_tid(2006)->nice_val == 0 && mock_find_tid(2006)->set_calls == 0);
    assert(mock_find_tid(2007)->nice_val == -8 && mock_find_tid(2007)->set_calls == 0);

    /* 4. saver_frozen & idlefz prevent SIGCONT wakeup while Android is frozen */
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.example.cached\n"); /* would thaw 1003 if not frozen */

    snprintf(path, sizeof(path), "%s/saver_frozen", work_dir);
    write_str(path, "");
    assert(android_is_frozen() == 1);
    vdmemd_tick(14000, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(1003, SIGCONT) == 0);
    unlink(path);

    snprintf(path, sizeof(path), "%s/idlefz", work_dir);
    write_str(path, "");
    assert(android_is_frozen() == 1);
    vdmemd_tick(15000, 5, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(1003, SIGCONT) == 0);
    unlink(path);
    assert(android_is_frozen() == 0);

    /* 5. $X/fg vs $W/appprof.pkg freshness test */
    char fg_buf[MAX_PKG_LEN];
    char fg_path[512], ap_path[512];
    snprintf(fg_path, sizeof(fg_path), "%s/fg", ctl_dir);
    snprintf(ap_path, sizeof(ap_path), "%s/appprof.pkg", work_dir);
    write_str(ap_path, "com.old.pkg\n");
    write_str(fg_path, "com.new.fg\n");
    set_file_mtime(ap_path, 1700000000);
    set_file_mtime(fg_path, 1700000010);
    read_fg_pkg(fg_buf, sizeof(fg_buf));
    assert(strcmp(fg_buf, "com.new.fg") == 0);

    write_str(ap_path, "home\n");
    set_file_mtime(ap_path, 1700000020);
    read_fg_pkg(fg_buf, sizeof(fg_buf));
    assert(strcmp(fg_buf, "com.veradroid.home") == 0);

    /* 6. SIGTERM thaws all frozen processes and restores boosted tids */
    /* Re-boost 2001 first */
    snprintf(path, sizeof(path), "%s/2001/oom_score_adj", proc_dir);
    write_str(path, "0\n");
    vdmemd_tick(16000, 6, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(mock_find_tid(2001)->nice_val == -5);
    assert(count_sig(1003, SIGCONT) == 0);

    on_signal(SIGTERM);
    assert(g_stop == 1);
    thaw_all_frozen();
    assert(count_sig(1003, SIGCONT) == 1);
    assert(mock_find_tid(2001)->nice_val == 0);
    assert(mock_find_tid(2002)->nice_val == 0);
    assert(mock_find_tid(2003)->nice_val == 1);
    assert(mock_find_tid(2004)->set_calls == 0);
    assert(mock_find_tid(2005)->set_calls == 0);

    /* 7. Parasite subprocess hunter: strict suffix match + 15s age + adj > 0 + cooldown */
    assert(is_parasite_proc("com.tencent.weread.eink:push") == 1);
    assert(is_parasite_proc("com.tencent.weread.eink:PushCore") == 1);
    assert(is_parasite_proc("com.dragon.read:pushservice") == 1);
    assert(is_parasite_proc("com.dragon.read:channel") == 1);
    assert(is_parasite_proc("com.dragon.read:ad") == 1);
    assert(is_parasite_proc("com.jd.app.reader:beacon") == 1);
    assert(is_parasite_proc("com.jd.app.reader:Bugly") == 1);
    assert(is_parasite_proc("com.jd.app.reader:stat") == 1);
    assert(is_parasite_proc("com.tencent.weread.eink:wns") == 1);
    assert(is_parasite_proc("com.tencent.weread.eink:xg_vip") == 1);
    assert(is_parasite_proc("com.dragon.read:mipush") == 1);
    assert(is_parasite_proc("com.dragon.read:hms") == 1);
    assert(is_parasite_proc("com.dragon.read:tinker") == 1);
    assert(is_parasite_proc("com.dragon.read:report") == 1);
    assert(is_parasite_proc("com.dragon.read:daemon") == 1);
    /* Strictly forbidden targets */
    assert(is_parasite_proc("com.tencent.weread.eink") == 0);
    assert(is_parasite_proc("com.veradroid.home:push") == 0);
    assert(is_parasite_proc("com.veradroid.ime:daemon") == 0);
    assert(is_parasite_proc("com.android.systemui:push") == 0);
    assert(is_parasite_proc("com.tencent.weread.eink:seg") == 0);
    assert(is_parasite_proc("com.tencent.weread.eink:remote") == 0);
    assert(is_parasite_proc("com.tencent.weread.eink:media") == 0);
    assert(is_parasite_proc("com.tencent.weread.eink:player") == 0);
    assert(is_parasite_proc("com.tencent.weread.eink:audio") == 0);
    assert(is_parasite_proc("com.tencent.weread.eink:push_custom") == 0);

    char proc_p[256];
    snprintf(proc_p, sizeof(proc_p), "%s/proc_parasite", base);
    mkdir_p(proc_p);
    snprintf(path, sizeof(path), "%s/meminfo", proc_p);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
    snprintf(path, sizeof(path), "%s/vmstat", proc_p);
    write_str(path, "pgmajfault 100\n");

    reset_vdmemd_state(work_dir, ctl_dir, proc_p);
    setup_mock_proc(proc_p, 500, 0, "init", -1000, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3001, 10060, "com.tencent.weread.eink", 0, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3002, 10060, "com.tencent.weread.eink:push", 900, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3003, 10060, "com.tencent.weread.eink:bugly", 900, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3004, 10060, "com.tencent.weread.eink:beacon", 0, "pid:[4026532222]"); /* adj==0 forbidden */
    setup_mock_proc(proc_p, 3005, 10060, "com.tencent.weread.eink:seg", 900, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3006, 10060, "com.tencent.weread.eink:player", 500, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3007, 10001, "com.veradroid.home:push", 900, "pid:[4026532222]");
    setup_mock_proc(proc_p, 3008, 10060, "com.tencent.weread.eink:channel", 200, "pid:[4026532222]"); /* adj 200 = visible / foreground service: a download may run here (audit r108 #8) */

    /* While com.tencent.weread.eink is foreground, its parasite subprocesses must NOT be killed */
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.tencent.weread.eink\n");

    /* First seen at t=1000ms -> not old enough */
    vdmemd_tick(1000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(3002, SIGKILL) == 0);
    assert(count_sig(3003, SIGKILL) == 0);

    /* At t=16500ms (age 15.5s >= 15s) -> still protected because fg == com.tencent.weread.eink */
    vdmemd_tick(16500, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(3002, SIGKILL) == 0);
    assert(count_sig(3003, SIGKILL) == 0);

    /* Switch foreground away to home -> now bg parasites are hunted with cooldown */
    write_str(path, "com.veradroid.home\n");

    /* At t=17000ms -> one parasite killed, second gated by cooldown */
    vdmemd_tick(17000, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(3002, SIGKILL) + count_sig(3003, SIGKILL) == 1);

    /* At t=19500ms (past 2s cooldown) -> second parasite killed */
    vdmemd_tick(19500, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(3002, SIGKILL) == 1);
    assert(count_sig(3003, SIGKILL) == 1);
    /* Forbidden targets untouched */
    assert(count_sig(3001, SIGKILL) == 0);
    assert(count_sig(3004, SIGKILL) == 0);
    assert(count_sig(3005, SIGKILL) == 0);
    assert(count_sig(3006, SIGKILL) == 0);
    assert(count_sig(3007, SIGKILL) == 0);
    assert(count_sig(3008, SIGKILL) == 0);
    /* the same subprocess killed PARASITE_MAX_KILLS times is left alone from then on */
    assert(parasite_kills_of("com.tencent.weread.eink:push") == 1);
    parasite_note_kill("com.tencent.weread.eink:push");
    assert(parasite_kills_of("com.tencent.weread.eink:push") >= PARASITE_MAX_KILLS);
    assert(parasite_kills_of("com.dragon.read:ad") == 0);

    /* 8. 256MB (MemTotal < 400MB) single-task exclusive escort */
    char proc_256[256];
    snprintf(proc_256, sizeof(proc_256), "%s/proc_256", base);
    mkdir_p(proc_256);
    snprintf(path, sizeof(path), "%s/meminfo", proc_256);
    write_str(path, "MemTotal:       262144 kB\nMemAvailable:   81920 kB\n");
    snprintf(path, sizeof(path), "%s/vmstat", proc_256);
    write_str(path, "pgmajfault 100\n");

    reset_vdmemd_state(work_dir, ctl_dir, proc_256);
    setup_mock_proc(proc_256, 500, 0, "init", -1000, "pid:[4026532222]");
    setup_mock_proc(proc_256, 4001, 10070, "com.tencent.weread.eink", 0, "pid:[4026532222]");
    setup_mock_proc(proc_256, 4002, 10071, "com.dragon.read", 900, "pid:[4026532222]");
    setup_mock_proc(proc_256, 4003, 10072, "com.example.audio", 200, "pid:[4026532222]");
    setup_mock_proc(proc_256, 4004, 10001, "com.veradroid.home", 900, "pid:[4026532222]");

    /* When fg is home -> do NOT single-task kill */
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.veradroid.home\n");
    vdmemd_tick(1000, 1, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(4002, SIGKILL) == 0);

    /* When fg is 3rd-party reading app -> SIGKILL cached (adj>=900) 3rd-party bg app immediately */
    write_str(path, "com.tencent.weread.eink\n");
    vdmemd_tick(2000, 2, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(4002, SIGKILL) == 1);
    assert(count_sig(4001, SIGKILL) == 0);
    assert(count_sig(4003, SIGKILL) == 0); /* adj=200 protected */
    assert(count_sig(4004, SIGKILL) == 0); /* com.veradroid.home protected */

    /* 9. Cold log page cache eviction (posix_fadvise) with 60s cooldown */
    char log_dir[256];
    snprintf(log_dir, sizeof(log_dir), "%s/logs", base);
    mkdir_p(log_dir);
    snprintf(path, sizeof(path), "%s/boot.log", log_dir);
    write_str(path, "sample log data for fadvise test\n");
    g_fadvise_dir = log_dir;
    g_last_fadvise_ms = 0;
    g_mock_fadvise_count = 0;

    /* 256MB with avail=80MB (>= 50MB) -> no fadvise */
    vdmemd_tick(3000, 3, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_fadvise_count == 0);

    /* Drop avail to 40MB (< 50MB) -> triggers fadvise */
    snprintf(path, sizeof(path), "%s/meminfo", proc_256);
    write_str(path, "MemTotal:       262144 kB\nMemAvailable:   40960 kB\n");
    vdmemd_tick(4000, 4, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_fadvise_count == 1);

    /* 10s later -> gated by 60s cooldown */
    vdmemd_tick(14000, 5, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_fadvise_count == 1);

    /* 61s later -> triggers again */
    vdmemd_tick(65000, 6, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_fadvise_count == 2);

    /* 10. SCHED_IDLE + IOPRIO_CLASS_IDLE demotion, fg BE(0) boost, and SIGTERM restore */
    char proc_sched[256];
    snprintf(proc_sched, sizeof(proc_sched), "%s/proc_sched", base);
    mkdir_p(proc_sched);
    snprintf(path, sizeof(path), "%s/meminfo", proc_sched);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
    snprintf(path, sizeof(path), "%s/vmstat", proc_sched);
    write_str(path, "pgmajfault 100\n");

    reset_vdmemd_state(work_dir, ctl_dir, proc_sched);
    setup_mock_proc(proc_sched, 500, 0, "init", -1000, "pid:[4026532222]");
    setup_mock_proc(proc_sched, 5001, 10080, "com.example.reader", 0, "pid:[4026532222]");
    setup_mock_thread(proc_sched, 5001, 5001, "example.reader", 0);
    setup_mock_thread(proc_sched, 5001, 5002, "RenderThread", 0);
    setup_mock_proc(proc_sched, 5003, 10081, "com.example.audio", 200, "pid:[4026532222]");
    setup_mock_proc(proc_sched, 5004, 10082, "com.example.bgprev", 900, "pid:[4026532222]");
    setup_mock_proc(proc_sched, 5009, 10084, "com.example.prevapp", 700, "pid:[4026532222]");
    setup_mock_proc(proc_sched, 5005, 10083, "com.example.bgcached", 900, "pid:[4026532222]");
    setup_mock_proc(proc_sched, 5006, 10001, "com.veradroid.home", 900, "pid:[4026532222]");

    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.example.reader\n");

    vdmemd_tick(1000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    /* Foreground main + RenderThread get BE(0) ioprio alongside nice -5 */
    assert(mock_find_tid(5001)->nice_val == -5);
    assert(mock_find_tid(5001)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_BE, 0));
    assert(mock_find_tid(5002)->nice_val == -5);
    assert(mock_find_tid(5002)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_BE, 0));
    /* Perceptible audio (adj=200) and whitelisted home (adj=900) are NOT demoted */
    assert(mock_find_tid(5003) == NULL);
    assert(mock_find_tid(5006) == NULL);
    /* adj=700 (previous app / service B) is NOT demoted: system_server calls its binder threads synchronously (audit r108 #9A) */
    assert(mock_find_tid(5009) == NULL);
    /* Cached background 3rd-party (adj=900) demoted to SCHED_IDLE + IOPRIO_CLASS_IDLE */
    assert(mock_find_tid(5004) != NULL);
    assert(mock_find_tid(5004)->sched_policy == SCHED_IDLE);
    assert(mock_find_tid(5004)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_IDLE, 0));
    assert(mock_find_tid(5005) != NULL);
    assert(mock_find_tid(5005)->sched_policy == SCHED_IDLE);
    assert(mock_find_tid(5005)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_IDLE, 0));

    /* Bring 5004 back to foreground -> immediately restored to SCHED_OTHER + boosted to BE(0) */
    write_str(path, "com.example.bgprev\n");
    snprintf(path, sizeof(path), "%s/5004/oom_score_adj", proc_sched);
    write_str(path, "0\n");
    vdmemd_tick(2000, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(mock_find_tid(5004)->sched_policy == SCHED_OTHER);
    assert(mock_find_tid(5004)->nice_val == -5);
    assert(mock_find_tid(5004)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_BE, 0));

    /* Move 5004 to perceptible bg (adj=200) -> restored to nice=0 and BE(4) */
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.example.reader\n");
    snprintf(path, sizeof(path), "%s/5004/oom_score_adj", proc_sched);
    write_str(path, "200\n");
    vdmemd_tick(2500, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(mock_find_tid(5004)->sched_policy == SCHED_OTHER);
    assert(mock_find_tid(5004)->nice_val == 0);
    assert(mock_find_tid(5004)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_BE, 4));

    /* 5005 still demoted; SIGTERM/thaw_all_frozen must restore 5005 to SCHED_OTHER + BE(4) */
    assert(mock_find_tid(5005)->sched_policy == SCHED_IDLE);
    thaw_all_frozen();
    assert(mock_find_tid(5005)->sched_policy == SCHED_OTHER);
    assert(mock_find_tid(5005)->ioprio == IOPRIO_PRIO_VALUE(IOPRIO_CLASS_BE, 4));

    /* 11. 600ms touch sprint window suppression + emergency OOM still active */
    char touch_ts_file[256], compact_file[256];
    snprintf(touch_ts_file, sizeof(touch_ts_file), "%s/touch_ts", base);
    snprintf(compact_file, sizeof(compact_file), "%s/compact_memory", base);
    {
        int tfd = open(touch_ts_file, O_RDWR | O_CREAT | O_TRUNC, 0644);
        assert(tfd >= 0);
        uint64_t ts_val = 20000;
        assert(write(tfd, &ts_val, sizeof(ts_val)) == (ssize_t)sizeof(ts_val));
        close(tfd);
    }
    write_str(compact_file, "0\n");

    char proc_sprint[256];
    snprintf(proc_sprint, sizeof(proc_sprint), "%s/proc_sprint", base);
    mkdir_p(proc_sprint);
    snprintf(path, sizeof(path), "%s/meminfo", proc_sprint);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   102400 kB\n"); /* 100MB (< 40%) */
    snprintf(path, sizeof(path), "%s/vmstat", proc_sprint);
    write_str(path, "pgmajfault 100\n");

    reset_vdmemd_state(work_dir, ctl_dir, proc_sprint);
    g_touch_ts_path = touch_ts_file;
    g_compact_path = compact_file;
    g_fadvise_dir = log_dir;
    setup_mock_proc(proc_sprint, 500, 0, "init", -1000, "pid:[4026532222]");
    setup_mock_proc(proc_sprint, 6001, 10090, "com.example.reader", 0, "pid:[4026532222]");
    setup_mock_proc(proc_sprint, 6002, 10091, "com.example.bg", 900, "pid:[4026532222]");
    snprintf(path, sizeof(path), "%s/fg", ctl_dir);
    write_str(path, "com.example.reader\n");

    /* Warm up proc table before touch (t=1000ms, touch_ts=20000 so now < touch_ts -> not in sprint) */
    vdmemd_tick(1000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_proc_count == 2);

    /* Now during 600ms sprint window (touch_ts=20000, now=20400 -> delta=400ms < 600ms):
     * drop avail to 50MB (<90MB fadvise thresh), add a new parasite pid 6003,
     * verify bg freeze, parasite scan, fadvise, and compact are all skipped! */
    setup_mock_proc(proc_sprint, 6003, 10091, "com.example.bg:push", 900, "pid:[4026532222]");
    snprintf(path, sizeof(path), "%s/meminfo", proc_sprint);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:    51200 kB\n");
    g_mock_fadvise_count = 0;
    vdmemd_tick(20400, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(6002, SIGSTOP) == 0);   /* bg freeze skipped during sprint */
    assert(g_proc_count == 2);               /* /proc scan skipped during sprint */
    assert(g_mock_fadvise_count == 0);       /* fadvise skipped during sprint */

    /* Emergency OOM deadlock guard MUST STILL WORK during 600ms sprint window! */
    snprintf(path, sizeof(path), "%s/meminfo", proc_sprint);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:    20480 kB\n"); /* 20MB < 40MB */
    snprintf(path, sizeof(path), "%s/vmstat", proc_sprint);
    write_str(path, "pgmajfault 200\n"); /* delta=100 >= 32 */
    vdmemd_tick(20500, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(count_sig(6002, SIGKILL) == 1);   /* emergency OOM kill fired even in sprint! */
    assert(count_sig(6001, SIGKILL) == 0);   /* foreground protected */

    /* After 600ms sprint expires (now=20700 -> delta=700ms >= 600ms): normal scan & fadvise resume */
    snprintf(path, sizeof(path), "%s/meminfo", proc_sprint);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:    51200 kB\n");
    vdmemd_tick(20700, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_proc_count == 3);               /* /proc scan resumed, saw 6003 */
    assert(g_mock_fadvise_count == 1);       /* fadvise resumed */

    /* 12. Reading-idle async compact_memory gating conditions */
    char cbuf[16];
    /* At t=24000 (idle 4000ms < 5000ms): must NOT compact */
    write_str(compact_file, "0\n");
    g_last_compact_ms = 0;
    vdmemd_tick(24000, 5, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(read_file_buf(compact_file, cbuf, sizeof(cbuf)) > 0 && cbuf[0] == '0');

    /* At t=26000 (idle 6000ms >= 5000ms) but MemAvailable = 250MB (>= 40% of 512MB): must NOT compact */
    snprintf(path, sizeof(path), "%s/meminfo", proc_sprint);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   256000 kB\n");
    vdmemd_tick(26000, 6, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(read_file_buf(compact_file, cbuf, sizeof(cbuf)) > 0 && cbuf[0] == '0');

    /* Drop MemAvailable to 150MB (< 40% of 512MB = 204.8MB), but Android frozen -> must NOT compact */
    snprintf(path, sizeof(path), "%s/meminfo", proc_sprint);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   153600 kB\n");
    snprintf(path, sizeof(path), "%s/idlefz", work_dir);
    write_str(path, "");
    vdmemd_tick(26500, 7, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(read_file_buf(compact_file, cbuf, sizeof(cbuf)) > 0 && cbuf[0] == '0');
    unlink(path);

    /* Unfrozen + idle >= 5000ms + MemAvailable < 40% -> MUST write "1\n" to compact_memory */
    vdmemd_tick(27000, 8, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(read_file_buf(compact_file, cbuf, sizeof(cbuf)) > 0 && strcmp(cbuf, "1\n") == 0);

    /* 100s later (< 180s cooldown) -> must NOT re-trigger */
    write_str(compact_file, "0\n");
    vdmemd_tick(127000, 9, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(read_file_buf(compact_file, cbuf, sizeof(cbuf)) > 0 && cbuf[0] == '0');

    /* 180s later (>= 180s cooldown) -> MUST re-trigger */
    vdmemd_tick(207000, 10, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(read_file_buf(compact_file, cbuf, sizeof(cbuf)) > 0 && strcmp(cbuf, "1\n") == 0);
    touch_ts_unmap();

    /* 13. Core runtime libraries POSIX_FADV_WILLNEED warm-up:
     * skip on <400MB (256MB devices), warm all 4 core libs once on >=400MB (512MB/1GB devices) */
    char proc_warm[256];
    snprintf(proc_warm, sizeof(proc_warm), "%s/proc_warm", base);
    mkdir_p(proc_warm);
    snprintf(path, sizeof(path), "%s/vmstat", proc_warm);
    write_str(path, "pgmajfault 10\n");
    setup_mock_proc(proc_warm, 500, 0, "init", -1000, "pid:[4026532333]");

    /* Create mock <root>/system/lib core .so files under proc_warm/500/root/system/lib */
    char lib_dir[320];
    snprintf(lib_dir, sizeof(lib_dir), "%s/500/root/system/lib", proc_warm);
    mkdir_p(lib_dir);
    snprintf(path, sizeof(path), "%s/libart.so", lib_dir);
    write_str(path, "ELF_ART");
    snprintf(path, sizeof(path), "%s/libskia.so", lib_dir);
    write_str(path, "ELF_SKIA");
    snprintf(path, sizeof(path), "%s/libhwui.so", lib_dir);
    write_str(path, "ELF_HWUI");
    snprintf(path, sizeof(path), "%s/libandroid_runtime.so", lib_dir);
    write_str(path, "ELF_RUNTIME");

    /* 13a. 256MB device (MemTotal < 400MB): MUST skip warm-up */
    snprintf(path, sizeof(path), "%s/meminfo", proc_warm);
    write_str(path, "MemTotal:       262144 kB\nMemAvailable:   122880 kB\n");
    reset_vdmemd_state(work_dir, ctl_dir, proc_warm);
    vdmemd_tick(1000, 1, 256, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_willneed_count == 0);
    assert(g_core_libs_warmed == 1);

    /* 13b. 512MB device (MemTotal >= 400MB): MUST warm all 4 libs exactly once */
    snprintf(path, sizeof(path), "%s/meminfo", proc_warm);
    write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
    reset_vdmemd_state(work_dir, ctl_dir, proc_warm);
    vdmemd_tick(1000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_willneed_count == 4);
    assert(g_core_libs_warmed == 1);

    /* Subsequent ticks must NOT re-warm */
    vdmemd_tick(2000, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
    assert(g_mock_willneed_count == 4);

    /* audit r108 #9B: the state letter comes from /proc/<pid>/stat (comm may hold spaces and parentheses) */
    {
        char sp[256];
        snprintf(sp, sizeof(sp), "%s/proc_state", base);
        mkdir_p(sp);
        g_proc_root = sp;
        snprintf(path, sizeof(path), "%s/7001", sp);
        mkdir_p(path);
        snprintf(path, sizeof(path), "%s/7001/stat", sp);
        write_str(path, "7001 (a (b) c) T 1 7001 0 0 -1\n");
        assert(proc_state_char(7001) == 'T');
        write_str(path, "7001 (reader) S 1 7001 0 0 -1\n");
        assert(proc_state_char(7001) == 'S');
        assert(proc_state_char(7002) == 0);
    }

    /* 14. Touch-sprint emergency kill re-verifies live oom_score_adj and container membership */
    {
        char proc_em[256];
        snprintf(proc_em, sizeof(proc_em), "%s/proc_emer", base);
        mkdir_p(proc_em);
        snprintf(path, sizeof(path), "%s/meminfo", proc_em);
        write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
        snprintf(path, sizeof(path), "%s/vmstat", proc_em);
        write_str(path, "pgmajfault 100\n");

        reset_vdmemd_state(work_dir, ctl_dir, proc_em);
        prev_pgmaj = 0; have_pgmaj = 0; last_kill_ms = 0;
        setup_mock_proc(proc_em, 500, 0, "init", -1000, "pid:[4026532222]");
        setup_mock_proc(proc_em, 8001, 10090, "com.example.reader", 0, "pid:[4026532222]");
        setup_mock_proc(proc_em, 8002, 10091, "com.example.stale", 900, "pid:[4026532222]");
        setup_mock_proc(proc_em, 8003, 10092, "com.example.recycled", 900, "pid:[4026532222]");
        snprintf(path, sizeof(path), "%s/fg", ctl_dir);
        write_str(path, "com.example.reader\n");

        /* Normal tick populates g_procs with 8002 (adj=900) and 8003 (adj=900) */
        vdmemd_tick(10000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(count_sig(8002, SIGKILL) == 0);
        assert(count_sig(8003, SIGKILL) == 0);

        /* Now enter touch sprint (skip /proc scan), drop avail below emergency & spike pgmajfault,
         * but 8002's live adj dropped to 100 and 8003's PID was recycled into host namespace. */
        snprintf(path, sizeof(path), "%s/touch_ts", ctl_dir);
        write_str(path, "10200\n");
        snprintf(path, sizeof(path), "%s/meminfo", proc_em);
        write_str(path, "MemTotal:       524288 kB\nMemAvailable:   20480 kB\n");
        snprintf(path, sizeof(path), "%s/vmstat", proc_em);
        write_str(path, "pgmajfault 500\n");
        snprintf(path, sizeof(path), "%s/8002/oom_score_adj", proc_em);
        write_str(path, "100\n");
        snprintf(path, sizeof(path), "%s/8003/ns/pid", proc_em);
        unlink(path);
        symlink("pid:[4026531836]", path);

        /* Tick 2: best_idx=8002 skipped (live_adj=100 < 500) */
        vdmemd_tick(10300, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(count_sig(8002, SIGKILL) == 0);
        assert(count_sig(8003, SIGKILL) == 0);

        /* Tick 3: best_idx=8003 skipped (outside container pid ns) */
        snprintf(path, sizeof(path), "%s/vmstat", proc_em);
        write_str(path, "pgmajfault 900\n");
        vdmemd_tick(10400, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(count_sig(8002, SIGKILL) == 0);
        assert(count_sig(8003, SIGKILL) == 0);

        /* Restore 8002 to adj=900 -> now emergency kill succeeds */
        snprintf(path, sizeof(path), "%s/8002/oom_score_adj", proc_em);
        write_str(path, "900\n");
        snprintf(path, sizeof(path), "%s/touch_ts", ctl_dir);
        write_str(path, "0\n");
        vdmemd_tick(11000, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        snprintf(path, sizeof(path), "%s/vmstat", proc_em);
        write_str(path, "pgmajfault 1400\n");
        vdmemd_tick(16000, 5, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(count_sig(8002, SIGKILL) == 1);
    }

    /* 15. perf/sys: adaptive active window. A full /proc walk on every tick only for LAUNCH_FAST_MS after the foreground
     * package changed; otherwise at most every ACTIVE_SCAN_MS while the user touches. A fg change always walks at once. */
    {
        char proc_ad[256], tsf[256];
        snprintf(proc_ad, sizeof(proc_ad), "%s/proc_adaptive", base);
        mkdir_p(proc_ad);
        snprintf(path, sizeof(path), "%s/meminfo", proc_ad);
        write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
        snprintf(path, sizeof(path), "%s/vmstat", proc_ad);
        write_str(path, "pgmajfault 100\n");
        snprintf(tsf, sizeof(tsf), "%s/touch_ts_ad", base);
        int tfd = open(tsf, O_RDWR | O_CREAT | O_TRUNC, 0644);
        assert(tfd >= 0);
        uint64_t ts_val = 100000;
        assert(write(tfd, &ts_val, sizeof(ts_val)) == (ssize_t)sizeof(ts_val));

        reset_vdmemd_state(work_dir, ctl_dir, proc_ad);
        prev_pgmaj = 100; have_pgmaj = 1; last_kill_ms = 0;
        g_adaptive = 1;
        g_last_scan_ms = 0; g_last_scan_fg[0] = '\0'; g_fg_change_ms = 0; g_prev_fg[0] = '\0';
        g_touch_ts_retry_ms = -10000;
        g_touch_ts_path = tsf;
        setup_mock_proc(proc_ad, 500, 0, "init", -1000, "pid:[4026532222]");
        setup_mock_proc(proc_ad, 9001, 10101, "com.example.reader", 0, "pid:[4026532222]");
        snprintf(path, sizeof(path), "%s/fg", ctl_dir);
        write_str(path, "com.example.reader\n");

        vdmemd_tick(100700, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* fg changed: walk */
        assert(g_proc_count == 1);
        setup_mock_proc(proc_ad, 9002, 10102, "com.example.bg1", 900, "pid:[4026532222]");
        vdmemd_tick(101000, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* launch window: walk every tick */
        assert(g_proc_count == 2);
        setup_mock_proc(proc_ad, 9003, 10103, "com.example.bg2", 900, "pid:[4026532222]");
        vdmemd_tick(103800, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* 2.8 s since the last walk: walk */
        assert(g_proc_count == 3);
        setup_mock_proc(proc_ad, 9004, 10104, "com.example.bg3", 900, "pid:[4026532222]");
        vdmemd_tick(104100, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* active, 300 ms since the walk: skip */
        assert(g_proc_count == 3);
        vdmemd_tick(104500, 5, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* 700 ms: still skip */
        assert(g_proc_count == 3);
        vdmemd_tick(104850, 6, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* >= 1 s: walk */
        assert(g_proc_count == 4);
        /* the user opens another app: the new foreground package is walked at once and thawed / boosted */
        setup_mock_proc(proc_ad, 9005, 10105, "com.example.other", 0, "pid:[4026532222]");
        write_str(path, "com.example.other\n");
        vdmemd_tick(104950, 7, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(g_proc_count == 5);
        /* emergency memory always walks */
        setup_mock_proc(proc_ad, 9006, 10106, "com.example.bg4", 900, "pid:[4026532222]");
        vdmemd_tick(108200, 8, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* idle now (8.2 s after touch), 3.25 s: walk */
        assert(g_proc_count == 6);
        setup_mock_proc(proc_ad, 9007, 10107, "com.example.bg5", 900, "pid:[4026532222]");
        vdmemd_tick(108700, 9, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* idle, 500 ms: skip */
        assert(g_proc_count == 6);
        snprintf(path, sizeof(path), "%s/meminfo", proc_ad);
        write_str(path, "MemTotal:       524288 kB\nMemAvailable:    20480 kB\n");
        vdmemd_tick(108900, 10, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);  /* emergency: walk */
        assert(g_proc_count == 7);
        /* host processes (other pid namespace) are rejected without reading their status */
        setup_mock_proc(proc_ad, 9100, 0, "kindle.daemon", 0, "pid:[4026531836]");
        snprintf(path, sizeof(path), "%s/9100/status", proc_ad);
        unlink(path);
        assert(pid_in_container(9100) == 0);
        close(tfd);
        touch_ts_unmap();
        g_adaptive = 0;
    }

    /* 16. #624: quiet list (only the foreground package tracked, nothing stopped / demoted by us): the /proc walk runs at most
     * every ACTIVE_SCAN_QUIET_MS while the user touches and every IDLE_SCAN_QUIET_MS otherwise; with a background app
     * around the old intervals (ACTIVE_SCAN_MS / IDLE_SCAN_MS) stay. */
    {
        char proc_q[256], tsf[256];
        snprintf(proc_q, sizeof(proc_q), "%s/proc_quiet", base);
        mkdir_p(proc_q);
        snprintf(path, sizeof(path), "%s/meminfo", proc_q);
        write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
        snprintf(path, sizeof(path), "%s/vmstat", proc_q);
        write_str(path, "pgmajfault 100\n");
        snprintf(tsf, sizeof(tsf), "%s/touch_ts_q", base);
        int tfd = open(tsf, O_RDWR | O_CREAT | O_TRUNC, 0644);
        assert(tfd >= 0);
        uint64_t ts_val = 200000;
        assert(write(tfd, &ts_val, sizeof(ts_val)) == (ssize_t)sizeof(ts_val));

        reset_vdmemd_state(work_dir, ctl_dir, proc_q);
        prev_pgmaj = 100; have_pgmaj = 1; last_kill_ms = 0;
        g_adaptive = 1;
        g_last_scan_ms = 0; g_last_scan_fg[0] = '\0'; g_fg_change_ms = 0; g_prev_fg[0] = '\0';
        g_touch_ts_retry_ms = -10000;
        g_touch_ts_path = tsf;
        setup_mock_proc(proc_q, 500, 0, "init", -1000, "pid:[4026532222]");
        setup_mock_proc(proc_q, 9201, 10201, "com.example.reader", 0, "pid:[4026532222]");
        /* the launcher is always in the list (whitelisted, never stopped): it must not keep the list from being quiet */
        setup_mock_proc(proc_q, 9204, 10204, "com.veradroid.home", 600, "pid:[4026532222]");
        snprintf(path, sizeof(path), "%s/fg", ctl_dir);
        write_str(path, "com.example.reader\n");

        vdmemd_tick(200700, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* fg changed: walk */
        assert(g_last_scan_ms == 200700 && g_proc_count == 2);
        vdmemd_tick(201500, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* launch window: walk every tick */
        assert(g_last_scan_ms == 201500);
        vdmemd_tick(203800, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* active, quiet, 2.3 s since the walk: skip (was: walk) */
        assert(g_last_scan_ms == 201500);
        vdmemd_tick(204600, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* 3.1 s: walk */
        assert(g_last_scan_ms == 204600);
        vdmemd_tick(206000, 5, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* idle (6 s after the touch), 1.4 s: skip */
        assert(g_last_scan_ms == 204600);
        vdmemd_tick(212000, 6, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* idle, quiet, 7.4 s: still skip (was: walk at 2 s) */
        assert(g_last_scan_ms == 204600);
        /* a background app starts: found by the next quiet walk, after that the list is not quiet any more */
        setup_mock_proc(proc_q, 9203, 10203, "com.example.bg", 900, "pid:[4026532222]");
        vdmemd_tick(214700, 7, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* 10.1 s: walk */
        assert(g_last_scan_ms == 214700 && g_proc_count == 3);
        vdmemd_tick(216000, 8, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* idle, not quiet, 1.3 s: skip */
        assert(g_last_scan_ms == 214700);
        vdmemd_tick(216800, 9, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);   /* idle, not quiet, 2.1 s: walk (old interval) */
        assert(g_last_scan_ms == 216800);
        /* the background app is stopped once its grace period (10 s) is over; from then on it is only watched */
        vdmemd_tick(219000, 10, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        vdmemd_tick(221100, 11, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        vdmemd_tick(223200, 12, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(count_sig(9203, SIGSTOP) == 0);
        vdmemd_tick(225300, 13, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);  /* 10.6 s in the background: stopped */
        assert(g_last_scan_ms == 225300 && count_sig(9203, SIGSTOP) == 1);
        vdmemd_tick(227500, 14, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);  /* quiet again: 2.2 s, skip */
        assert(g_last_scan_ms == 225300);
        vdmemd_tick(232000, 15, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);  /* 6.7 s, still skip */
        assert(g_last_scan_ms == 225300);
        /* the system raises the stopped app (a broadcast for it): seen on the next tick, walked and thawed at once */
        setup_mock_proc(proc_q, 9203, 10203, "com.example.bg", 0, "pid:[4026532222]");
        vdmemd_tick(233000, 16, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(g_last_scan_ms == 233000 && count_sig(9203, SIGCONT) >= 1);
        close(tfd);
        touch_ts_unmap();
        g_adaptive = 0;
    }

    /* 17. Kernels without /proc/<pid>/ns/pid (3.0): the container is told by init's root directory. vdmemd starts before the
     * container has changed its root; the root must be looked at again on later walks or no app is ever recognised
     * (走查 2.0.205, kv-5136). */
    {
        char proc_r[256], root_host[256], root_ct[256];
        snprintf(proc_r, sizeof(proc_r), "%s/proc_rootid", base);
        snprintf(root_host, sizeof(root_host), "%s/root_host", base);
        snprintf(root_ct, sizeof(root_ct), "%s/root_ct", base);
        mkdir_p(proc_r); mkdir_p(root_host); mkdir_p(root_ct);
        snprintf(path, sizeof(path), "%s/meminfo", proc_r);
        write_str(path, "MemTotal:       524288 kB\nMemAvailable:   262144 kB\n");
        snprintf(path, sizeof(path), "%s/vmstat", proc_r);
        write_str(path, "pgmajfault 100\n");
        reset_vdmemd_state(work_dir, ctl_dir, proc_r);
        prev_pgmaj = 100; have_pgmaj = 1; last_kill_ms = 0;
        g_last_scan_ms = 0; g_last_scan_fg[0] = '\0'; g_fg_change_ms = 0; g_prev_fg[0] = '\0';
        setup_mock_proc(proc_r, 700, 0, "init", -1000, NULL);
        setup_mock_proc(proc_r, 9301, 10301, "com.example.reader", 0, NULL);
        snprintf(path, sizeof(path), "%s/700/root", proc_r);
        assert(symlink(root_host, path) == 0);          /* init has not changed its root yet */
        snprintf(path, sizeof(path), "%s/9301/root", proc_r);
        assert(symlink(root_ct, path) == 0);
        snprintf(path, sizeof(path), "%s/pid", work_dir);
        write_str(path, "700\n");
        snprintf(path, sizeof(path), "%s/fg", ctl_dir);
        write_str(path, "com.example.reader\n");
        vdmemd_tick(300000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(g_has_pidns == 0 && g_has_root_id == 1 && g_proc_count == 0);
        snprintf(path, sizeof(path), "%s/700/root", proc_r);
        unlink(path);
        assert(symlink(root_ct, path) == 0);            /* now it has */
        vdmemd_tick(300250, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(g_proc_count == 1);
        snprintf(path, sizeof(path), "%s/pid", work_dir);
        write_str(path, "500\n");
    }

    /* 18. Free-page headroom on kernels without watermark_scale_factor / extra_free_kbytes (prefree_tick): only while the
     * user reads (no touch for 2 s), only when MemFree is below the target, at most once every 10 s, never more than 24 MB,
     * not when memory is at the emergency level, off by default. */
    {
        char proc_p[256], tsf[256];
        snprintf(proc_p, sizeof(proc_p), "%s/proc_prefree", base);
        mkdir_p(proc_p);
        snprintf(path, sizeof(path), "%s/vmstat", proc_p);
        write_str(path, "pgmajfault 100\n");
        snprintf(tsf, sizeof(tsf), "%s/touch_ts_p", base);
        int tfd = open(tsf, O_RDWR | O_CREAT | O_TRUNC, 0644);
        assert(tfd >= 0);
        uint64_t ts_val = 400000;
        assert(write(tfd, &ts_val, sizeof(ts_val)) == (ssize_t)sizeof(ts_val));
        reset_vdmemd_state(work_dir, ctl_dir, proc_p);
        prev_pgmaj = 100; have_pgmaj = 1; last_kill_ms = 0;
        g_touch_ts_retry_ms = -10000;
        g_touch_ts_path = tsf;
        g_prefree_count = 0; g_last_prefree_ms = 0; g_prefree_last_need_kb = 0;
        snprintf(path, sizeof(path), "%s/meminfo", proc_p);
        write_str(path, "MemTotal:       514724 kB\nMemFree:           6000 kB\nBuffers:          10000 kB\nCached:          200000 kB\n");
        g_prefree_kb = 0;                                                        /* off: nothing */
        vdmemd_tick(403000, 1, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(g_prefree_count == 0);
        g_prefree_kb = 16000;
        vdmemd_tick(401000, 2, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);    /* 1 s after the touch: not yet */
        assert(g_prefree_count == 0);
        vdmemd_tick(402500, 3, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);    /* 2.5 s: MemFree 6 MB < 16 MB -> 10 MB */
        assert(g_prefree_count == 1 && g_prefree_last_need_kb == 10000);
        vdmemd_tick(405000, 4, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);    /* cooldown */
        assert(g_prefree_count == 1);
        vdmemd_tick(413000, 5, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);    /* 10.5 s later, still low: again */
        assert(g_prefree_count == 2);
        write_str(path, "MemTotal:       514724 kB\nMemFree:          20000 kB\nBuffers:          10000 kB\nCached:          200000 kB\n");
        vdmemd_tick(424000, 6, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);    /* enough free: nothing */
        assert(g_prefree_count == 2);
        g_prefree_kb = 60000;                                                    /* far below a huge target: capped */
        vdmemd_tick(435000, 7, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);
        assert(g_prefree_count == 3 && g_prefree_last_need_kb == PREFREE_MAX_KB);
        g_prefree_kb = 16000;
        write_str(path, "MemTotal:       514724 kB\nMemFree:           3000 kB\nBuffers:           2000 kB\nCached:           30000 kB\n");
        vdmemd_tick(446000, 8, 512, &prev_pgmaj, &have_pgmaj, &last_kill_ms);    /* MemAvailable 35 MB < emergency + 8: not now */
        assert(g_prefree_count == 3);
        g_prefree_kb = 0;
        close(tfd);
        touch_ts_unmap();
    }

    /* 19. Kernel 3.0 (no MemAvailable, reading /proc/meminfo walks all pages and tasks): meminfo is read once, then /proc/vmstat
     * gives the same numbers (values of a kv: Buffers + Cached 327128 kB == (active_file + inactive_file + shmem) * 4). */
    {
        char proc_v[256];
        int tot = 0, av = 0;
        uint64_t pf = 0;
        snprintf(proc_v, sizeof(proc_v), "%s/proc_vmstat", base);
        mkdir_p(proc_v);
        reset_vdmemd_state(work_dir, ctl_dir, proc_v);
        g_mem_vmstat = 0;
        snprintf(path, sizeof(path), "%s/meminfo", proc_v);
        write_str(path, "MemTotal:       514724 kB\nMemFree:          39052 kB\nBuffers:          13860 kB\nCached:          313268 kB\n");
        char vms[256];
        snprintf(vms, sizeof(vms), "%s/vmstat", proc_v);
        write_str(vms, "nr_free_pages 9763\nnr_inactive_file 33910\nnr_active_file 36949\nnr_shmem 10923\npgfault 9\npgmajfault 15796\n");
        assert(read_meminfo(&tot, &av) == 0 && tot == 502 && av == 357 && g_cur_free_kb == 39052 && g_mem_vmstat == 1);
        write_str(path, "MemTotal:       514724 kB\nMemFree:              1 kB\nBuffers:              1 kB\nCached:               1 kB\n");
        tot = av = 0;
        assert(read_meminfo(&tot, &av) == 0 && tot == 502 && av == 357 && g_cur_free_kb == 39052);      /* meminfo not looked at */
        assert(read_pgmajfault(&pf) == 0 && pf == 15796);
        write_str(vms, "pgmajfault 15800\n");                                                          /* no such lines: meminfo again */
        assert(read_meminfo(&tot, &av) == 0 && av == 0 && g_cur_free_kb == 1);
        assert(read_pgmajfault(&pf) == 0 && pf == 15800);
        g_mem_vmstat = 0;
        write_str(path, "MemTotal:       514724 kB\nMemFree:          39052 kB\nMemAvailable:    300000 kB\nBuffers: 1 kB\nCached: 1 kB\n");
        write_str(vms, "nr_free_pages 1\nnr_inactive_file 1\nnr_active_file 1\nnr_shmem 1\npgmajfault 1\n");
        assert(read_meminfo(&tot, &av) == 0 && av == 292 && g_mem_vmstat == 0);                         /* newer kernels: unchanged */
        assert(read_meminfo(&tot, &av) == 0 && av == 292 && g_cur_free_kb == 39052);
    }

    /* Cleanup temp dir */
    char cmd[320];
    snprintf(cmd, sizeof(cmd), "rm -rf %s", base);
    (void)system(cmd);

    printf("vdmemd_test: ALL PASS\n");
    return 0;
}
