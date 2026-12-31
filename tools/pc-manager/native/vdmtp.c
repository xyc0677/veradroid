/*
 * vdmtp：给 VeraDroid 电脑管理工具（macOS）用的 MTP 小工具，基于 libmtp。
 * 每次调用打开一次设备、做一件事、在 stdout 最后一行输出一个 JSON 对象，然后关掉设备。
 *
 *   vdmtp info                         设备信息（厂商 / 型号 / 序列号 / 存储空间）
 *   vdmtp ls <路径>                     列出文件夹（路径相对主存储根目录，如 /documents）
 *   vdmtp get <路径> <本地文件>          读出一个文件
 *   vdmtp put <本地文件> <文件夹> <名字>  写入一个文件（文件夹不存在就建；同名先删）
 *   vdmtp rm <路径>                     删除文件或文件夹（文件夹连同里面的东西）
 *   vdmtp mkdir <路径>                  建文件夹（mkdir -p）
 *   vdmtp rename <路径> <新名字>          给文件改名
 *
 * 失败时输出 {"ok":false,"error":"<代码>","msg":"..."}；代码：nodevice / busy / connect / notfound / io / usage。
 * put / get 进行中在 stderr 输出 "P <已传> <总数>" 行，供界面显示进度。
 */
#include "config.h"          /* libmtp 源码目录里的，和静态链接的 libmtp.a 是同一份 */
#include "libusb-glue.h"     /* PTP_USB：libmtp 的内部结构，见 no_reset_on_close() */
#include <libmtp.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <stdint.h>
#include <sys/stat.h>

#define ROOT LIBMTP_FILES_AND_FOLDERS_ROOT

static LIBMTP_mtpdevice_t *dev;
static uint32_t storage_id;
static LIBMTP_raw_device_t rawdev;

static void jstr(const char *s) {
    putchar('"');
    if (s) for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
        if (*p == '"' || *p == '\\') { putchar('\\'); putchar(*p); }
        else if (*p == '\n') fputs("\\n", stdout);
        else if (*p == '\r') fputs("\\r", stdout);
        else if (*p == '\t') fputs("\\t", stdout);
        else if (*p < 0x20) printf("\\u%04x", *p);
        else putchar(*p);
    }
    putchar('"');
}

static int fail(const char *code, const char *msg) {
    printf("\n{\"ok\":false,\"error\":\"%s\",\"msg\":", code);
    jstr(msg);
    printf("}\n");
    fflush(stdout);
    return 1;
}

/*
 * 关掉设备时不要重置 USB（反馈 #548）。libmtp 1.1.23 把 PW6 的 1949:9981 记成 Kindle Scribe 并带 FORCE_RESET_ON_CLOSE，
 * 于是每次 LIBMTP_Release_Device 都 libusb_reset_device；在 macOS 上那等于重新枚举，Kindle 不停断开又连上。
 * 只在打开前清 rawdevice 的标志不够：打开时设备自报 android.com 扩展的话，libmtp 会把 ANDROID_BUGS 整组再加回来，
 * 所以打开前清一次（打开失败的路上也会关设备），打开后在 libmtp 自己那份里再清一次。
 */
#define KINDLE_VID 0x1949
static void no_reset_on_close(LIBMTP_device_entry_t *e) {
    if (e->vendor_id == KINDLE_VID) e->device_flags &= ~DEVICE_FLAG_FORCE_RESET_ON_CLOSE;
}

static int open_dev(void) {
    LIBMTP_raw_device_t *raw = NULL;
    int n = 0, pick = 0;
    LIBMTP_error_number_t e = LIBMTP_Detect_Raw_Devices(&raw, &n);
    if (e == LIBMTP_ERROR_NO_DEVICE_ATTACHED || n <= 0) return fail("nodevice", "没有发现 MTP 设备");
    if (e != LIBMTP_ERROR_NONE) return fail("connect", "扫描 USB 设备出错");
    for (int i = 0; i < n; i++) if (raw[i].device_entry.vendor_id == KINDLE_VID) { pick = i; break; }
    no_reset_on_close(&raw[pick].device_entry);
    rawdev = raw[pick];
    dev = LIBMTP_Open_Raw_Device_Uncached(&raw[pick]);
    if (!dev) return fail("busy", "设备被别的程序占用，或打不开");
    no_reset_on_close(&((PTP_USB *)dev->usbinfo)->rawdevice.device_entry);
    if (LIBMTP_Get_Storage(dev, LIBMTP_STORAGE_SORTBY_NOTSORTED) != 0 || !dev->storage) {
        LIBMTP_Release_Device(dev); dev = NULL;
        return fail("nostorage", "读不到设备存储（Kindle 可能锁屏了，请解锁后重试）");
    }
    storage_id = dev->storage->id;
    return 0;
}

static void free_list(LIBMTP_file_t *f) {
    while (f) { LIBMTP_file_t *n = f->next; LIBMTP_destroy_file_t(f); f = n; }
}

static LIBMTP_file_t *children(uint32_t parent) {
    LIBMTP_Clear_Errorstack(dev);
    return LIBMTP_Get_Files_And_Folders(dev, storage_id, parent);
}

/* 在 parent 下找名字（先精确，再不分大小写）。找到返回 1，并给出 id / 是否文件夹 / 大小 */
static int find_child(uint32_t parent, const char *name, uint32_t *id, int *folder, uint64_t *size) {
    LIBMTP_file_t *list = children(parent), *hit = NULL;
    for (LIBMTP_file_t *f = list; f; f = f->next) if (f->filename && strcmp(f->filename, name) == 0) { hit = f; break; }
    if (!hit) for (LIBMTP_file_t *f = list; f; f = f->next) if (f->filename && strcasecmp(f->filename, name) == 0) { hit = f; break; }
    if (hit) { *id = hit->item_id; *folder = hit->filetype == LIBMTP_FILETYPE_FOLDER; if (size) *size = hit->filesize; }
    free_list(list);
    return hit != NULL;
}

/* 路径 → 对象 id。根目录返回 ROOT。mk=1 时沿途建文件夹。找不到返回 0 */
static int resolve(const char *path, uint32_t *out, int *isfolder, int mk) {
    char buf[4096];
    uint32_t cur = ROOT;
    int folder = 1;
    snprintf(buf, sizeof buf, "%s", path);
    for (char *save = NULL, *seg = strtok_r(buf, "/", &save); seg; seg = strtok_r(NULL, "/", &save)) {
        if (!*seg || strcmp(seg, ".") == 0) continue;
        if (!folder) return 0;
        uint32_t id; int fo;
        if (find_child(cur, seg, &id, &fo, NULL)) { cur = id; folder = fo; continue; }
        if (!mk) return 0;
        id = LIBMTP_Create_Folder(dev, seg, cur == ROOT ? 0 : cur, storage_id);
        if (id == 0) return 0;
        cur = id; folder = 1;
    }
    *out = cur;
    if (isfolder) *isfolder = folder;
    return 1;
}

static int progress(uint64_t const sent, uint64_t const total, void const *const data) {
    (void)data;
    fprintf(stderr, "P %llu %llu\n", (unsigned long long)sent, (unsigned long long)total);
    return 0;
}

static int cmd_info(void) {
    char *manu = LIBMTP_Get_Manufacturername(dev), *model = LIBMTP_Get_Modelname(dev);
    char *serial = LIBMTP_Get_Serialnumber(dev), *friendly = LIBMTP_Get_Friendlyname(dev);
    printf("\n{\"ok\":true,\"vid\":%d,\"pid\":%d,\"manufacturer\":", rawdev.device_entry.vendor_id, rawdev.device_entry.product_id);
    jstr(manu); printf(",\"model\":"); jstr(model); printf(",\"serial\":"); jstr(serial); printf(",\"friendly\":"); jstr(friendly);
    printf(",\"storages\":[");
    int first = 1;
    for (LIBMTP_devicestorage_t *s = dev->storage; s; s = s->next) {
        printf("%s{\"id\":%u,\"desc\":", first ? "" : ",", s->id);
        jstr(s->StorageDescription);
        printf(",\"free\":%llu,\"max\":%llu}", (unsigned long long)s->FreeSpaceInBytes, (unsigned long long)s->MaxCapacity);
        first = 0;
    }
    printf("]}\n");
    free(manu); free(model); free(serial); free(friendly);
    return 0;
}

static int cmd_ls(const char *path) {
    uint32_t id; int folder;
    if (!resolve(path, &id, &folder, 0) || !folder) return fail("notfound", "文件夹不存在");
    LIBMTP_file_t *list = children(id);
    printf("\n{\"ok\":true,\"items\":[");
    int first = 1;
    for (LIBMTP_file_t *f = list; f; f = f->next) {
        printf("%s{\"id\":%u,\"name\":", first ? "" : ",", f->item_id);
        jstr(f->filename);
        printf(",\"size\":%llu,\"folder\":%s,\"mtime\":%lld}", (unsigned long long)f->filesize,
               f->filetype == LIBMTP_FILETYPE_FOLDER ? "true" : "false", (long long)f->modificationdate);
        first = 0;
    }
    printf("]}\n");
    free_list(list);
    return 0;
}

static int cmd_get(const char *path, const char *local) {
    uint32_t id; int folder;
    if (!resolve(path, &id, &folder, 0) || folder) return fail("notfound", "文件不存在");
    if (LIBMTP_Get_File_To_File(dev, id, local, progress, NULL) != 0) return fail("io", "读取失败");
    printf("\n{\"ok\":true}\n");
    return 0;
}

static int cmd_put(const char *local, const char *dir, const char *name) {
    struct stat st;
    if (stat(local, &st) != 0) return fail("io", "本地文件不存在");
    uint32_t pid; int folder;
    if (!resolve(dir, &pid, &folder, 1) || !folder) return fail("io", "建不了目标文件夹");
    uint32_t old; int ofo; uint64_t osz;
    if (find_child(pid, name, &old, &ofo, &osz)) {
        if (ofo) return fail("io", "目标位置有同名文件夹");
        if (LIBMTP_Delete_Object(dev, old) != 0) return fail("io", "删不掉旧文件");
    }
    LIBMTP_file_t *f = LIBMTP_new_file_t();
    f->filename = strdup(name);
    f->filesize = (uint64_t)st.st_size;
    f->filetype = LIBMTP_FILETYPE_UNKNOWN;
    f->parent_id = pid == ROOT ? 0 : pid;
    f->storage_id = storage_id;
    int r = LIBMTP_Send_File_From_File(dev, local, f, progress, NULL);
    uint32_t nid = f->item_id;
    LIBMTP_destroy_file_t(f);
    if (r != 0) { LIBMTP_Dump_Errorstack(dev); return fail("io", "写入失败（空间不够或设备断开？）"); }
    printf("\n{\"ok\":true,\"id\":%u}\n", nid);
    return 0;
}

static int del_tree(uint32_t id, int folder) {
    if (folder) {
        LIBMTP_file_t *list = children(id);
        for (LIBMTP_file_t *f = list; f; f = f->next)
            if (del_tree(f->item_id, f->filetype == LIBMTP_FILETYPE_FOLDER) != 0) { free_list(list); return -1; }
        free_list(list);
    }
    return LIBMTP_Delete_Object(dev, id);
}

static int cmd_rm(const char *path) {
    uint32_t id; int folder;
    if (!resolve(path, &id, &folder, 0)) return fail("notfound", "不存在");
    if (id == ROOT) return fail("usage", "不能删根目录");
    if (del_tree(id, folder) != 0) return fail("io", "删除失败");
    printf("\n{\"ok\":true}\n");
    return 0;
}

static int cmd_mkdir(const char *path) {
    uint32_t id; int folder;
    if (!resolve(path, &id, &folder, 1) || !folder) return fail("io", "建文件夹失败");
    printf("\n{\"ok\":true,\"id\":%u}\n", id);
    return 0;
}

static int cmd_rename(const char *path, const char *name) {
    uint32_t id; int folder;
    if (!resolve(path, &id, &folder, 0) || folder) return fail("notfound", "文件不存在");
    LIBMTP_file_t *f = LIBMTP_Get_Filemetadata(dev, id);
    if (!f) return fail("io", "读不到文件信息");
    int r = LIBMTP_Set_File_Name(dev, f, name);
    LIBMTP_destroy_file_t(f);
    if (r != 0) return fail("io", "改名失败");
    printf("\n{\"ok\":true}\n");
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) return fail("usage", "vdmtp info|ls|get|put|rm|mkdir|rename");
    const char *c = argv[1];
    LIBMTP_Init();
    if (open_dev() != 0) return 2;
    int r;
    if (!strcmp(c, "info")) r = cmd_info();
    else if (!strcmp(c, "ls") && argc == 3) r = cmd_ls(argv[2]);
    else if (!strcmp(c, "get") && argc == 4) r = cmd_get(argv[2], argv[3]);
    else if (!strcmp(c, "put") && argc == 5) r = cmd_put(argv[2], argv[3], argv[4]);
    else if (!strcmp(c, "rm") && argc == 3) r = cmd_rm(argv[2]);
    else if (!strcmp(c, "mkdir") && argc == 3) r = cmd_mkdir(argv[2]);
    else if (!strcmp(c, "rename") && argc == 4) r = cmd_rename(argv[2], argv[3]);
    else r = fail("usage", "参数不对");
    fflush(stdout);
    LIBMTP_Release_Device(dev);
    return r;
}
