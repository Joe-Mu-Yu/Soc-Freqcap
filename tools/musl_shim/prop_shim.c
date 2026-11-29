/* Android __system_property_get 的 musl 静态实现
 *
 * Android 的属性能过 /dev/__properties__/ 下的 prop_area 共享内存区暴露。
 * bionic 的布局（aarch64, LP64）:
 *
 *   struct prop_area {
 *     uint32_t bytes_used;
 *     uint32_t serial;
 *     uint32_t magic;      // 0x504f5250 'PROP'
 *     uint32_t version;    // 0xfc6ed0ab
 *     uint32_t reserved[28];
 *     char data[];         // 从 +128 开始
 *   };
 *
 *   data 起始是 btree 根（offset 0）。节点:
 *     uint32_t namelen;    // +0
 *     uint32_t prop;       // +4   指向 prop_info 的 data 偏移，0=无值
 *     uint32_t left;       // +8
 *     uint32_t right;      // +12
 *     uint32_t children;   // +16
 *     char     name[];     // +20
 *
 *   prop_info:
 *     uint32_t serial;     // +0
 *     char     value[92];  // +4
 *     char     name[];     // +96
 *
 * 查找走二叉搜索树，按完整属性名比较。
 * 解析不到时回退 `getprop`（fork 一次），结果做缓存。
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <dirent.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/system_properties.h>

#define PA_MAGIC    0x504f5250u
#define PA_VERSION  0xfc6ed0abu
#define PA_HDR_SIZE 128u

struct pa_hdr {
    uint32_t bytes_used;
    uint32_t serial;
    uint32_t magic;
    uint32_t version;
    uint32_t reserved[28];
};

/* -2 = 不是有效 prop_area；-1 = 有效但没这个键；>=0 = 找到，返回长度 */
static int pa_lookup(const uint8_t *map, size_t mapsize,
                     const char *name, char *out, int outlen) {
    if (mapsize < PA_HDR_SIZE) return -2;
    const struct pa_hdr *pa = (const struct pa_hdr *)map;
    if (pa->magic != PA_MAGIC || pa->version != PA_VERSION) return -2;

    const uint8_t *data = map + PA_HDR_SIZE;
    size_t datasz = mapsize - PA_HDR_SIZE;
    if (datasz < 4) return -2;

    size_t nlen = strlen(name);
    uint32_t off = 0; /* 根节点在 data+0 */

    for (int guard = 0; guard < 1024 && off; guard++) {
        if ((size_t)off + 20 > datasz) return -1;
        const uint8_t *node = data + off;

        uint32_t namelen, prop, left, right;
        memcpy(&namelen, node + 0, 4);
        memcpy(&prop,    node + 4, 4);
        memcpy(&left,    node + 8, 4);
        memcpy(&right,   node + 12, 4);

        if ((size_t)off + 20 + (size_t)namelen + 1 > datasz) return -1;
        const char *nname = (const char *)(node + 20);
        size_t have = strnlen(nname, namelen);

        int cmp;
        if (have != nlen) cmp = (have < nlen) ? -1 : 1;
        else cmp = memcmp(nname, name, nlen);

        if (cmp == 0) {
            if (!prop) return -1;
            if ((size_t)prop + 4 + (size_t)PROP_VALUE_MAX > datasz) return -1;
            const char *val = (const char *)(data + prop + 4);
            size_t vlen = strnlen(val, PROP_VALUE_MAX);
            if ((int)vlen >= outlen) vlen = (size_t)(outlen - 1);
            memcpy(out, val, vlen);
            out[vlen] = 0;
            return (int)vlen;
        }
        off = (cmp < 0) ? right : left;
    }
    return -1;
}

static int scan_props_dir(const char *dir, const char *name, char *out, int outlen) {
    DIR *d = opendir(dir);
    if (!d) return 0;
    struct dirent *e;
    int found = 0;
    while (!found && (e = readdir(d)) != NULL) {
        if (e->d_name[0] == '.') continue;
        /* 旧的 properties_* 存档文件和 properties_serial 不是 prop_area */
        if (strncmp(e->d_name, "properties_", 11) == 0) continue;

        char path[512];
        if (snprintf(path, sizeof path, "%s/%s", dir, e->d_name) >= (int)sizeof path) continue;

        int fd = open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) continue;
        struct stat st;
        if (fstat(fd, &st) == 0 && st.st_size > 0) {
            void *m = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_SHARED, fd, 0);
            if (m != MAP_FAILED) {
                int r = pa_lookup((const uint8_t *)m, (size_t)st.st_size, name, out, outlen);
                munmap(m, (size_t)st.st_size);
                if (r >= 0) found = 1;
            }
        }
        close(fd);
    }
    closedir(d);
    return found;
}

/* fork 一次 getprop，只在前两种路径都失败时用 */
static int getprop_fallback(const char *name, char *out, int outlen) {
    if (outlen < 1) return 0;
    char cmd[256];
    if (snprintf(cmd, sizeof cmd, "/system/bin/getprop %s 2>/dev/null", name) >= (int)sizeof cmd)
        return 0;
    FILE *f = popen(cmd, "r");
    if (!f) return 0;
    char buf[PROP_VALUE_MAX + 16];
    int n = 0;
    if (fgets(buf, sizeof buf, f)) {
        size_t l = strlen(buf);
        while (l && (buf[l - 1] == '\n' || buf[l - 1] == '\r')) buf[--l] = 0;
        if ((int)l >= outlen) l = (size_t)(outlen - 1);
        memcpy(out, buf, l);
        out[l] = 0;
        n = (int)l;
    }
    pclose(f);
    return n;
}

int __system_property_get(const char *name, char *value) {
    if (!name || !value || PROP_VALUE_MAX < 1) return 0;
    value[0] = 0;

    /* sys.boot_completed 一旦为 1 就永久缓存：它在巡检里被反复调用，
       而开机完成后不会再回退。 */
    static int boot_done = 0;
    if (boot_done && strcmp(name, "sys.boot_completed") == 0) {
        snprintf(value, PROP_VALUE_MAX, "1");
        return 1;
    }

    int r = 0;
    if (!scan_props_dir("/dev/__properties__", name, value, PROP_VALUE_MAX) &&
        !scan_props_dir("/dev/__properties__/properties_serial", name, value, PROP_VALUE_MAX)) {
        r = getprop_fallback(name, value, PROP_VALUE_MAX);
    } else {
        r = (int)strlen(value);
    }

    if (r > 0 && strcmp(name, "sys.boot_completed") == 0 && value[0] == '1')
        boot_done = 1;

    return r;
}
