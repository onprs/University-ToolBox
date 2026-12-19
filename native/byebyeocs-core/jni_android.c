//go:build android && cgo

#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "jni_android.h"

static JavaVM* g_jvm = NULL;
static jclass g_bridge_cls = NULL;
static jmethodID g_mid_host_http = NULL;
static jmethodID g_mid_host_http_cancel = NULL;
static jmethodID g_mid_cache_load = NULL;
static jmethodID g_mid_cache_store = NULL;
static jmethodID g_mid_host_event = NULL;
static jmethodID g_mid_pocketuni_event = NULL;
static pthread_key_t g_detach_key;
static pthread_once_t g_detach_once = PTHREAD_ONCE_INIT;

static void detach_current_thread_destructor(void* value) {
    if (value != NULL && g_jvm != NULL) {
        (*g_jvm)->DetachCurrentThread(g_jvm);
    }
}

static void init_detach_key(void) {
    pthread_key_create(&g_detach_key, detach_current_thread_destructor);
}

static JNIEnv* acquire_jni_env(void) {
    if (g_jvm == NULL) {
        return NULL;
    }
    JNIEnv* env = NULL;
    jint rc = (*g_jvm)->GetEnv(g_jvm, (void**)&env, JNI_VERSION_1_6);
    if (rc == JNI_OK) {
        return env;
    }
    if (rc == JNI_EDETACHED) {
        pthread_once(&g_detach_once, init_detach_key);
        if ((*g_jvm)->AttachCurrentThread(g_jvm, &env, NULL) != JNI_OK) {
            return NULL;
        }
        pthread_setspecific(g_detach_key, (void*)1);
        return env;
    }
    return NULL;
}

jbyteArray byebyeocs_jbytes_new(JNIEnv* env, const unsigned char* data, int len) {
    if (len < 0) {
        len = 0;
    }
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (arr == NULL) {
        return NULL;
    }
    if (len > 0 && data != NULL) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte*)data);
    }
    return arr;
}

unsigned char* byebyeocs_jbytes_copy(JNIEnv* env, jbyteArray arr, int* out_len) {
    *out_len = 0;
    if (arr == NULL) {
        return NULL;
    }
    jsize n = (*env)->GetArrayLength(env, arr);
    if (n <= 0) {
        return NULL;
    }
    unsigned char* buf = (unsigned char*)malloc((size_t)n);
    if (buf == NULL) {
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, arr, 0, n, (jbyte*)buf);
    *out_len = (int)n;
    return buf;
}

jint byebyeocs_jni_init(JavaVM* vm) {
    g_jvm = vm;
    JNIEnv* env = NULL;
    if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) != JNI_OK || env == NULL) {
        return JNI_ERR;
    }
    jclass localCls = (*env)->FindClass(
        env,
        "io/github/onprs/universitytoolbox/core/byebyeocsnative/ByebyeocsJniBridge"
    );
    if (localCls == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return JNI_ERR;
    }
    g_bridge_cls = (jclass)(*env)->NewGlobalRef(env, localCls);
    (*env)->DeleteLocalRef(env, localCls);
    if (g_bridge_cls == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return JNI_ERR;
    }

    g_mid_host_http = (*env)->GetStaticMethodID(
        env, g_bridge_cls, "onHostHttpRequest", "(Ljava/lang/String;Ljava/lang/String;[B)[B"
    );
    g_mid_host_http_cancel = (*env)->GetStaticMethodID(
        env, g_bridge_cls, "onHostHttpCancel", "(Ljava/lang/String;)V"
    );
    g_mid_cache_load = (*env)->GetStaticMethodID(
        env, g_bridge_cls, "onHostCacheLoad", "([B)[B"
    );
    g_mid_cache_store = (*env)->GetStaticMethodID(
        env, g_bridge_cls, "onHostCacheStore", "([B[B)V"
    );
    g_mid_host_event = (*env)->GetStaticMethodID(
        env, g_bridge_cls, "onHostEvent", "(J[B)V"
    );
    g_mid_pocketuni_event = (*env)->GetStaticMethodID(
        env, g_bridge_cls, "onPocketUniEvent", "(J[B)V"
    );
    if (g_mid_host_http == NULL || g_mid_host_http_cancel == NULL ||
        g_mid_cache_load == NULL || g_mid_cache_store == NULL ||
        g_mid_host_event == NULL || g_mid_pocketuni_event == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteGlobalRef(env, g_bridge_cls);
        g_bridge_cls = NULL;
        g_mid_host_http = NULL;
        g_mid_host_http_cancel = NULL;
        g_mid_cache_load = NULL;
        g_mid_cache_store = NULL;
        g_mid_host_event = NULL;
        g_mid_pocketuni_event = NULL;
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

int byebyeocs_jni_host_http(
    const char* channel,
    const char* hop_id,
    const unsigned char* req_bytes,
    int req_len,
    unsigned char** out_resp,
    int* out_len,
    char** out_err
) {
    *out_resp = NULL;
    *out_len = 0;
    *out_err = NULL;

    JNIEnv* env = acquire_jni_env();
    if (env == NULL || g_bridge_cls == NULL || g_mid_host_http == NULL) {
        *out_err = strdup("JNI 宿主传输器尚未初始化");
        return -1;
    }

    jstring jchannel = (*env)->NewStringUTF(env, channel != NULL ? channel : "");
    jstring jhop = (*env)->NewStringUTF(env, hop_id != NULL ? hop_id : "");
    jbyteArray jreq = byebyeocs_jbytes_new(env, req_bytes, req_len);
    if (jchannel == NULL || jhop == NULL || jreq == NULL) {
        if (jchannel != NULL) (*env)->DeleteLocalRef(env, jchannel);
        if (jhop != NULL) (*env)->DeleteLocalRef(env, jhop);
        if (jreq != NULL) (*env)->DeleteLocalRef(env, jreq);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        *out_err = strdup("JNI 请求缓冲区分配失败");
        return -1;
    }

    jbyteArray jresp = (jbyteArray)(*env)->CallStaticObjectMethod(
        env, g_bridge_cls, g_mid_host_http, jchannel, jhop, jreq
    );
    (*env)->DeleteLocalRef(env, jchannel);
    (*env)->DeleteLocalRef(env, jhop);
    (*env)->DeleteLocalRef(env, jreq);

    if ((*env)->ExceptionCheck(env)) {
        jthrowable exc = (*env)->ExceptionOccurred(env);
        (*env)->ExceptionClear(env);
        if (exc != NULL) {
            jclass throwableCls = (*env)->GetObjectClass(env, exc);
            jmethodID midMsg = throwableCls != NULL
                ? (*env)->GetMethodID(env, throwableCls, "getMessage", "()Ljava/lang/String;")
                : NULL;
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                midMsg = NULL;
            }
            jstring jmsg = midMsg != NULL ? (jstring)(*env)->CallObjectMethod(env, exc, midMsg) : NULL;
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                jmsg = NULL;
            }
            if (jmsg != NULL) {
                const char* utf = (*env)->GetStringUTFChars(env, jmsg, NULL);
                if (utf != NULL) {
                    *out_err = strdup(utf);
                    (*env)->ReleaseStringUTFChars(env, jmsg, utf);
                }
                (*env)->DeleteLocalRef(env, jmsg);
            }
            if (throwableCls != NULL) (*env)->DeleteLocalRef(env, throwableCls);
            (*env)->DeleteLocalRef(env, exc);
        }
        if (*out_err == NULL) {
            *out_err = strdup("宿主 OkHttp 请求执行异常");
        }
        if (jresp != NULL) (*env)->DeleteLocalRef(env, jresp);
        return -1;
    }

    if (jresp == NULL) {
        *out_err = strdup("宿主 OkHttp 返回空响应");
        return -1;
    }

    int resp_len = 0;
    unsigned char* resp_buf = byebyeocs_jbytes_copy(env, jresp, &resp_len);
    (*env)->DeleteLocalRef(env, jresp);
    if (resp_buf == NULL || resp_len <= 0) {
        if (resp_buf != NULL) free(resp_buf);
        *out_err = strdup("宿主 OkHttp 返回空字节响应");
        return -1;
    }

    *out_resp = resp_buf;
    *out_len = resp_len;
    return 0;
}

void byebyeocs_jni_host_http_cancel(const char* hop_id) {
    JNIEnv* env = acquire_jni_env();
    if (env == NULL || g_bridge_cls == NULL || g_mid_host_http_cancel == NULL || hop_id == NULL) {
        return;
    }
    jstring jhop = (*env)->NewStringUTF(env, hop_id);
    if (jhop == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return;
    }
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_host_http_cancel, jhop);
    (*env)->DeleteLocalRef(env, jhop);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
}

int byebyeocs_jni_host_cache_load(
    const unsigned char* key_bytes,
    int key_len,
    unsigned char** out_entry,
    int* out_len
) {
    *out_entry = NULL;
    *out_len = 0;

    JNIEnv* env = acquire_jni_env();
    if (env == NULL || g_bridge_cls == NULL || g_mid_cache_load == NULL) {
        return 1;
    }
    jbyteArray jkey = byebyeocs_jbytes_new(env, key_bytes, key_len);
    if (jkey == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return -1;
    }
    jbyteArray jentry = (jbyteArray)(*env)->CallStaticObjectMethod(env, g_bridge_cls, g_mid_cache_load, jkey);
    (*env)->DeleteLocalRef(env, jkey);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        if (jentry != NULL) (*env)->DeleteLocalRef(env, jentry);
        return -1;
    }
    if (jentry == NULL) {
        return 1;
    }
    int entry_len = 0;
    unsigned char* buf = byebyeocs_jbytes_copy(env, jentry, &entry_len);
    (*env)->DeleteLocalRef(env, jentry);
    if (buf == NULL || entry_len <= 0) {
        if (buf != NULL) free(buf);
        return 1;
    }
    *out_entry = buf;
    *out_len = entry_len;
    return 0;
}

int byebyeocs_jni_host_cache_store(
    const unsigned char* key_bytes,
    int key_len,
    const unsigned char* entry_bytes,
    int entry_len
) {
    JNIEnv* env = acquire_jni_env();
    if (env == NULL || g_bridge_cls == NULL || g_mid_cache_store == NULL) {
        return 0;
    }
    jbyteArray jkey = byebyeocs_jbytes_new(env, key_bytes, key_len);
    jbyteArray jentry = byebyeocs_jbytes_new(env, entry_bytes, entry_len);
    if (jkey == NULL || jentry == NULL) {
        if (jkey != NULL) (*env)->DeleteLocalRef(env, jkey);
        if (jentry != NULL) (*env)->DeleteLocalRef(env, jentry);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return -1;
    }
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_cache_store, jkey, jentry);
    (*env)->DeleteLocalRef(env, jkey);
    (*env)->DeleteLocalRef(env, jentry);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return -1;
    }
    return 0;
}

void byebyeocs_jni_host_event(
    int64_t handle,
    const unsigned char* event_bytes,
    int event_len
) {
    JNIEnv* env = acquire_jni_env();
    if (env == NULL || g_bridge_cls == NULL || g_mid_host_event == NULL) {
        return;
    }
    jbyteArray jev = byebyeocs_jbytes_new(env, event_bytes, event_len);
    if (jev == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return;
    }
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_host_event, (jlong)handle, jev);
    (*env)->DeleteLocalRef(env, jev);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
}

void byebyeocs_jni_pocketuni_event(
    int64_t handle,
    const unsigned char* event_bytes,
    int event_len
) {
    JNIEnv* env = acquire_jni_env();
    if (env == NULL || g_bridge_cls == NULL || g_mid_pocketuni_event == NULL) {
        return;
    }
    jbyteArray jev = byebyeocs_jbytes_new(env, event_bytes, event_len);
    if (jev == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return;
    }
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_pocketuni_event, (jlong)handle, jev);
    (*env)->DeleteLocalRef(env, jev);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
}
