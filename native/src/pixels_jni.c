#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>

typedef uint8_t (*IconKernel)(const int32_t*,int32_t*,int,int,int,int,int,int,int,int,int,int);

typedef struct {int32_t locations[11];float values[38];int32_t check_error;} VideoDraw;
typedef uint8_t (*VideoKernel)(const VideoDraw*);

// Reusable icon scratch buffer guarded by s_scratch_lock across lp_icon and lp_trim.
static pthread_mutex_t s_scratch_lock = PTHREAD_MUTEX_INITIALIZER;
static jint *s_icon_out = NULL;
static size_t s_icon_cap = 0;

static int clear_exception(JNIEnv *e) {
    if ((*e)->ExceptionCheck(e)) {
        (*e)->ExceptionClear(e);
        return 1;
    }
    return 0;
}

static jint* ensure_scratch(jint **buf, size_t *cap, size_t count) {
    if (count == 0 || count > 4194304) return NULL;
    if (*cap < count || !*buf) {
        jint *next = (jint*)realloc(*buf, count * sizeof(jint));
        if (!next) return NULL;
        *buf = next;
        *cap = count;
    }
    return *buf;
}

void lp_trim(void) {
    pthread_mutex_lock(&s_scratch_lock);
    free(s_icon_out);
    s_icon_out = NULL;
    s_icon_cap = 0;
    pthread_mutex_unlock(&s_scratch_lock);
}

jboolean lp_video(JNIEnv *e,jint program,jint position,jint source,jint next,jint source_matrix,
        jint next_matrix,jint blend_uniform,jint crop_uniform,jint flip_uniform,jint texture,jint next_texture,
        jfloatArray matrix,jfloatArray second_matrix,jfloatArray crop,jfloat blend,jfloat flip,
        jboolean check_error,VideoKernel kernel) {
    if (!matrix || !second_matrix || !crop) return JNI_FALSE;
    if ((*e)->GetArrayLength(e,matrix)<16 || (*e)->GetArrayLength(e,second_matrix)<16
        || (*e)->GetArrayLength(e,crop)<4) {
        clear_exception(e);
        return JNI_FALSE;
    }
    VideoDraw draw={{program,position,source,next,source_matrix,next_matrix,
        blend_uniform,crop_uniform,flip_uniform,texture,next_texture},{0},check_error};
    (*e)->GetFloatArrayRegion(e,matrix,0,16,draw.values);
    if (clear_exception(e)) return JNI_FALSE;
    (*e)->GetFloatArrayRegion(e,second_matrix,0,16,draw.values+16);
    if (clear_exception(e)) return JNI_FALSE;
    (*e)->GetFloatArrayRegion(e,crop,0,4,draw.values+32);
    if (clear_exception(e)) return JNI_FALSE;
    draw.values[36]=blend;draw.values[37]=flip;
    jboolean ok=kernel(&draw);
    return clear_exception(e) ? JNI_FALSE : ok;
}

static int valid(int w,int h,jsize len) {
    return w>0 && h>0 && (int64_t)w*h<=4194304 && (int64_t)w*h<=len;
}

// Never pin critical arrays. Commit output only after the Rust kernel succeeds.
jboolean lp_icon(JNIEnv *e,jintArray pixels,jint w,jint h,jint color,jboolean transparent,
        jboolean glass,jboolean found,jint r,jint g,jint b,IconKernel kernel) {
    if (!pixels) return JNI_FALSE;
    jsize len=(*e)->GetArrayLength(e,pixels);
    if (clear_exception(e) || !valid(w,h,len) || len>4194304
        || r<0 || r>255 || g<0 || g>255 || b<0 || b>255) return JNI_FALSE;
    jint *in=(*e)->GetIntArrayElements(e,pixels,NULL);
    if (!in) {
        clear_exception(e);
        return JNI_FALSE;
    }
    pthread_mutex_lock(&s_scratch_lock);
    jint *out=ensure_scratch(&s_icon_out,&s_icon_cap,(size_t)len);
    jboolean ok=out ? kernel(in,out,len,w,h,color,transparent,glass,found,r,g,b) : JNI_FALSE;
    (*e)->ReleaseIntArrayElements(e,pixels,in,JNI_ABORT);
    if (ok) (*e)->SetIntArrayRegion(e,pixels,0,len,out);
    if (clear_exception(e)) ok=JNI_FALSE;
    pthread_mutex_unlock(&s_scratch_lock);
    return ok;
}
