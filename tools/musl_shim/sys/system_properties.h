/* musl 静态编译用的 bionic 属性头 shim */
#ifndef ANDROID_SHIM_SYSTEM_PROPERTIES_H
#define ANDROID_SHIM_SYSTEM_PROPERTIES_H

#ifdef __cplusplus
extern "C" {
#endif

#define PROP_VALUE_MAX 92
#define PROP_NAME_MAX  32

/* 返回 value 长度（不含结尾 0），失败返回 0 */
int __system_property_get(const char *name, char *value);

#ifdef __cplusplus
}
#endif

#endif
