/* vdloopdio: switch a loop device to direct I/O (LOOP_SET_DIRECT_IO, Linux >= 4.4) or back.
 *   vdloopdio <loopdev> 1|0         exit 0 = done, 2 = kernel refused (EINVAL: no dio support / unaligned backing),
 *                                   1 = usage / open error. Prints nothing on success.
 *   vdloopdio --drop <file>...      posix_fadvise(DONTNEED) on each file / block device: drops its clean, unmapped
 *                                   page cache (dirty pages are queued for writeback, never discarded). For kernels
 *                                   without loop direct I/O (4.1 / 3.0), where the only way to stop the duplicate
 *                                   copies piling up is to drop them now and then.
 *   vdloopdio --probe <file>        diagnostics only, read-only: one line "size= frags= rand4k_n= avg_us= max_us=": how many
 *                                   pieces the file is in on the user partition (FIBMAP) and what a random 4 KB read costs
 *                                   (at most 100 reads or 3 s). On FAT every uncached read walks the cluster chain, so a
 *                                   fragmented system image costs CPU on each page fault (5x per read on a PW4 emulator).
 * Why (docs/pw5-perf.md): on the 512 MB Kindles the Android system image is ext4 on a loop device whose backing file
 * sits on the vfat userstore, itself a loop device over the eMMC partition. Buffered loop I/O keeps every page of
 * Android's code up to three times in the page cache (ext4 file, vfat file, block device under the userstore loop).
 * busybox losetup has no --direct-io, so the host sets the flag with this. */
#define _GNU_SOURCE
#define _FILE_OFFSET_BITS 64
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <sys/stat.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <errno.h>
#include <string.h>
#ifndef LOOP_SET_DIRECT_IO
#define LOOP_SET_DIRECT_IO 0x4C08
#endif
static long long now_us(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000000 + t.tv_nsec / 1000;
}
static int probe(const char *path)
{
    static char buf[4096];
    int fd = open(path, O_RDONLY), bs = 0;
    struct stat st;
    if (fd < 0 || fstat(fd, &st) < 0) { fprintf(stderr, "%s: %s\n", path, strerror(errno)); return 1; }
    long long t0 = now_us(), size = st.st_size, frags = 0, prev = -1, step, i;
    if (size < 4096) { close(fd); return 1; }
    if (ioctl(fd, 2 /* FIGETBSZ */, &bs) == 0 && bs > 0) {
        step = bs < 4096 ? 4096 / bs : 1;
        for (i = 0; i < size / bs; i += step) {
            int b = (int)i;
            if (ioctl(fd, 1 /* FIBMAP */, &b) < 0) { frags = -1; break; }
            if (b != prev + step) frags++;
            prev = b;
            if (now_us() - t0 > 5000000) { frags = -2; break; }     /* too slow: give up */
        }
    } else frags = -1;
    long long sum = 0, max = 0; int n = 0;
    srand((unsigned)t0); t0 = now_us();
    posix_fadvise(fd, 0, 0, POSIX_FADV_RANDOM);
    while (n < 100 && now_us() - t0 < 3000000) {
        off_t o = (off_t)(rand() % (int)(size / 4096)) * 4096;
        posix_fadvise(fd, o, 4096, POSIX_FADV_DONTNEED);
        long long a = now_us();
        if (pread(fd, buf, 4096, o) != 4096) break;
        a = now_us() - a; sum += a; if (a > max) max = a; n++;
    }
    printf("size=%lldMB frags=%lld rand4k_n=%d avg_us=%lld max_us=%lld\n", size >> 20, frags, n, n ? sum / n : 0, max);
    close(fd);
    return 0;
}
int main(int argc, char **argv)
{
    if (argc == 3 && strcmp(argv[1], "--probe") == 0) return probe(argv[2]);
    if (argc >= 3 && strcmp(argv[1], "--drop") == 0) {
        int rc = 0;
        for (int i = 2; i < argc; i++) {
            int fd = open(argv[i], O_RDONLY);
            if (fd < 0) { fprintf(stderr, "%s: %s\n", argv[i], strerror(errno)); rc = 1; continue; }
            int e = posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
            if (e) { fprintf(stderr, "%s: fadvise: %s\n", argv[i], strerror(e)); rc = 1; }
            close(fd);
        }
        return rc;
    }
    if (argc != 3 || (argv[2][0] != '0' && argv[2][0] != '1')) {
        fprintf(stderr, "usage: %s <loopdev> 1|0 | --drop <file>... | --probe <file>\n", argv[0]);
        return 1;
    }
    int fd = open(argv[1], O_RDONLY);
    if (fd < 0) { fprintf(stderr, "%s: %s\n", argv[1], strerror(errno)); return 1; }
    if (ioctl(fd, LOOP_SET_DIRECT_IO, (unsigned long)(argv[2][0] == '1')) < 0) {
        fprintf(stderr, "%s: LOOP_SET_DIRECT_IO: %s\n", argv[1], strerror(errno));
        close(fd);
        return 2;
    }
    close(fd);
    return 0;
}
