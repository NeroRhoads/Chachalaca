// Puente mínimo entre Kotlin y libwebp para leer stickers WebP animados cuadro por cuadro.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "webp/demux.h"

typedef struct {
    uint8_t* datos;
    WebPAnimDecoder* dec;
    int ancho, alto, cuadros;
} Webp;

#define FN(nombre) Java_gonzalo_chachalaca_WebpAnimado_##nombre

// Devuelve un identificador (0 si falla).
JNIEXPORT jlong JNICALL FN(abrir)(JNIEnv* env, jclass cls, jbyteArray bytes) {
    jsize n = (*env)->GetArrayLength(env, bytes);
    if (n <= 0) return 0;
    Webp* w = (Webp*)calloc(1, sizeof(Webp));
    if (!w) return 0;
    w->datos = (uint8_t*)malloc((size_t)n);
    if (!w->datos) { free(w); return 0; }
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte*)w->datos);

    WebPAnimDecoderOptions op;
    if (!WebPAnimDecoderOptionsInit(&op)) { free(w->datos); free(w); return 0; }
    op.color_mode = MODE_BGRA;   // en memoria B,G,R,A = entero ARGB de Android (little endian)
    op.use_threads = 0;
    WebPData d = { w->datos, (size_t)n };
    w->dec = WebPAnimDecoderNew(&d, &op);
    if (!w->dec) { free(w->datos); free(w); return 0; }
    WebPAnimInfo info;
    if (!WebPAnimDecoderGetInfo(w->dec, &info) || info.canvas_width == 0 || info.canvas_height == 0 ||
        info.canvas_width > 4096 || info.canvas_height > 4096) {
        WebPAnimDecoderDelete(w->dec); free(w->datos); free(w); return 0;
    }
    w->ancho = (int)info.canvas_width;
    w->alto = (int)info.canvas_height;
    w->cuadros = (int)info.frame_count;
    return (jlong)(intptr_t)w;
}

// [ancho, alto, cuadros]
JNIEXPORT jintArray JNICALL FN(info)(JNIEnv* env, jclass cls, jlong h) {
    Webp* w = (Webp*)(intptr_t)h;
    jint v[3] = { w->ancho, w->alto, w->cuadros };
    jintArray r = (*env)->NewIntArray(env, 3);
    (*env)->SetIntArrayRegion(env, r, 0, 3, v);
    return r;
}

// Dibuja el siguiente cuadro en pixels (ARGB). Devuelve el momento (ms) en que termina el cuadro, o -1 si ya no hay más.
JNIEXPORT jint JNICALL FN(siguiente)(JNIEnv* env, jclass cls, jlong h, jintArray pixels) {
    Webp* w = (Webp*)(intptr_t)h;
    if (!WebPAnimDecoderHasMoreFrames(w->dec)) return -1;
    uint8_t* buf = NULL;
    int ts = 0;
    if (!WebPAnimDecoderGetNext(w->dec, &buf, &ts) || !buf) return -1;
    (*env)->SetIntArrayRegion(env, pixels, 0, w->ancho * w->alto, (const jint*)buf);
    return ts;
}

JNIEXPORT void JNICALL FN(reiniciar)(JNIEnv* env, jclass cls, jlong h) {
    WebPAnimDecoderReset(((Webp*)(intptr_t)h)->dec);
}

JNIEXPORT void JNICALL FN(cerrar)(JNIEnv* env, jclass cls, jlong h) {
    Webp* w = (Webp*)(intptr_t)h;
    if (!w) return;
    WebPAnimDecoderDelete(w->dec);
    free(w->datos);
    free(w);
}
