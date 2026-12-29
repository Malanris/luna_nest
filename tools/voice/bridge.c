/* JNI bridge for TinyASR; GPL-3.0-or-later. */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include "tinyasr.h"

#define MAX_SAMPLES (16000 * 20)
#define MAX_JSON (1024 * 1024)

static void fail(JNIEnv *env) {
    jclass ex = (*env)->FindClass(env, "java/io/IOException");
    if (ex) (*env)->ThrowNew(env, ex, "Local speech recognition failed");
}

/* One JSON array per line. Parse UTF-8 bytes in Kotlin rather than JNI modified UTF-8. */
static int drain(tinyasr_file *file, char *out, size_t *used) {
    const char *json;
    while ((json = tinyasr_file_next(file)) != NULL) {
        size_t n = strlen(json);
        if (n + 1 > MAX_JSON - *used) return 0;
        memcpy(out + *used, json, n);
        *used += n;
        out[(*used)++] = '\n';
    }
    return 1;
}

JNIEXPORT jbyteArray JNICALL
Java_protect_card_1locker_voice_TinyAsrNative_recognize(
    JNIEnv *env, jobject self, jstring model, jstring vad, jstring language, jshortArray pcm) {
    (void)self;
    if (!model || !vad || !language || !pcm) { fail(env); return NULL; }
    jsize count = (*env)->GetArrayLength(env, pcm);
    if (count < 1 || count > MAX_SAMPLES) { fail(env); return NULL; }
    const char *m = (*env)->GetStringUTFChars(env, model, NULL);
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    tinyasr_models *models = NULL;
    tinyasr_file *file = NULL;
    char *result = NULL;
    size_t used = 0;
    jbyteArray bytes = NULL;
    char error[256] = {0};
    if (!m || !v || !lang) goto done;
    if (strcmp(lang,"ru") && strcmp(lang,"en") && strcmp(lang,"uk")) goto done;
    models = tinyasr_load_file(m, v, error, sizeof(error));
    if (!models) goto done;
    tinyasr_set_threads(models, 2);
    file = tinyasr_file_new(models, lang, 4, error, sizeof(error));
    if (!file) goto done;
    result = malloc(MAX_JSON);
    if (!result) goto done;
    jshort samples[3200];
    float floats[3200];
    for (jsize offset = 0; offset < count; ) {
        jsize n = count - offset < 3200 ? count-offset : 3200;
        (*env)->GetShortArrayRegion(env, pcm, offset, n, samples);
        if ((*env)->ExceptionCheck(env)) goto done;
        for (jsize i=0; i<n; i++) floats[i] = samples[i] / 32768.0f;
        tinyasr_file_push(file, floats, (size_t)n);
        if (!drain(file,result,&used)) goto done;
        offset += n;
    }
    tinyasr_file_finish(file);
    if (!drain(file,result,&used)) goto done;
    bytes = (*env)->NewByteArray(env, (jsize)used);
    if (bytes && used) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)used, (jbyte*)result);
done:
    if (file) tinyasr_file_free(file);
    if (models) tinyasr_free(models);
    if (result) { memset(result,0,used); free(result); }
    if (m) (*env)->ReleaseStringUTFChars(env,model,m);
    if (v) (*env)->ReleaseStringUTFChars(env,vad,v);
    if (lang) (*env)->ReleaseStringUTFChars(env,language,lang);
    if (!bytes && !(*env)->ExceptionCheck(env)) fail(env);
    return bytes;
}
