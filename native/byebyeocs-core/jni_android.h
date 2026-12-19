#ifndef BYEBYEOCS_JNI_ANDROID_H
#define BYEBYEOCS_JNI_ANDROID_H

#include <jni.h>
#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

jint byebyeocs_jni_init(JavaVM* vm);

unsigned char* byebyeocs_jbytes_copy(JNIEnv* env, jbyteArray arr, int* out_len);
jbyteArray byebyeocs_jbytes_new(JNIEnv* env, const unsigned char* data, int len);

int byebyeocs_jni_host_http(
    const char* channel,
    const char* hop_id,
    const unsigned char* req_bytes,
    int req_len,
    unsigned char** out_resp,
    int* out_len,
    char** out_err
);

void byebyeocs_jni_host_http_cancel(const char* hop_id);

int byebyeocs_jni_host_cache_load(
    const unsigned char* key_bytes,
    int key_len,
    unsigned char** out_entry,
    int* out_len
);

int byebyeocs_jni_host_cache_store(
    const unsigned char* key_bytes,
    int key_len,
    const unsigned char* entry_bytes,
    int entry_len
);

void byebyeocs_jni_host_event(
    int64_t handle,
    const unsigned char* event_bytes,
    int event_len
);

void byebyeocs_jni_pocketuni_event(
    int64_t handle,
    const unsigned char* event_bytes,
    int event_len
);

#ifdef __cplusplus
}
#endif

#endif /* BYEBYEOCS_JNI_ANDROID_H */
