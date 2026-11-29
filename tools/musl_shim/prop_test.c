/* 验证 prop_shim 的属性读取与 getprop 是否一致 */
#include <stdio.h>
#include <string.h>
#include <sys/system_properties.h>

int main(void) {
    static const char *keys[] = {
        "ro.product.brand",
        "ro.product.manufacturer",
        "ro.soc.model",
        "ro.board.platform",
        "ro.chipname",
        "ro.product.model",
        "ro.build.version.sdk",
        "ro.build.version.release",
        "sys.boot_completed",
        "persist.sys.timezone",
        "ro.hardware",
        "ro.product.device",
    };
    char v[PROP_VALUE_MAX];
    for (size_t i = 0; i < sizeof keys / sizeof *keys; i++) {
        memset(v, 0, sizeof v);
        int n = __system_property_get(keys[i], v);
        printf("%-28s len=%2d [%s]\n", keys[i], n, v);
    }
    return 0;
}
