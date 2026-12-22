/* JNI for UsbRadio.kt: librtlsdr on an Android USB file descriptor, samples delivered through a pipe. */
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include "rtl-sdr-android.h"

/* Small transfers keep tuning and display latency low; many of them ride out scheduling hiccups. */
#define TRANSFERS 32
#define TRANSFER_BYTES 16384
#define PIPE_BYTES (1 << 20)

typedef struct {
    rtlsdr_dev_t *dev;
    int rd, wr, capacity;
    volatile int stop;
} dongle_t;

#define FN(ret, name) JNIEXPORT ret JNICALL Java_com_example_bandscope_UsbRadio_##name

static void on_samples(unsigned char *buf, uint32_t len, void *p) {
    dongle_t *d = p;
    if (d->stop) {
        rtlsdr_cancel_async(d->dev);
        return;
    }
    int queued = 0;
    ioctl(d->rd, FIONREAD, &queued);
    if (queued + (int) len > d->capacity / 2) return; /* app is behind: drop a whole block, so I and Q stay paired */
    ssize_t n;
    do n = write(d->wr, buf, len); while (n < 0 && errno == EINTR);
}

/* Returns 0 on failure. Heap pointers can look negative as a jlong, so there are no error codes here. */
FN(jlong, open)(JNIEnv *env, jobject self, jint fd, jstring path) {
    dongle_t *d = calloc(1, sizeof *d);
    int ends[2];
    if (!d) return 0;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    int r = rtlsdr_open2(&d->dev, fd, p);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (r < 0) {
        free(d);
        return 0;
    }
    if (pipe2(ends, O_CLOEXEC) < 0) {
        rtlsdr_close(d->dev);
        free(d);
        return 0;
    }
    d->rd = ends[0];
    d->wr = ends[1];
    fcntl(d->wr, F_SETPIPE_SZ, PIPE_BYTES);
    d->capacity = fcntl(d->wr, F_GETPIPE_SZ);
    fcntl(d->wr, F_SETFL, O_NONBLOCK);
    return (jlong) d;
}

FN(jint, tuner)(JNIEnv *env, jobject self, jlong h) { return rtlsdr_get_tuner_type(((dongle_t *) h)->dev); }

FN(jint, readFd)(JNIEnv *env, jobject self, jlong h) { return dup(((dongle_t *) h)->rd); }

/* Streams until cancelled or unplugged, then closes the pipe so the reader sees the end. */
FN(void, run)(JNIEnv *env, jobject self, jlong h) {
    dongle_t *d = (dongle_t *) h;
    rtlsdr_reset_buffer(d->dev);
    if (!d->stop) rtlsdr_read_async(d->dev, on_samples, d, TRANSFERS, TRANSFER_BYTES);
    close(d->wr);
    d->wr = -1;
}

FN(void, cancel)(JNIEnv *env, jobject self, jlong h) {
    dongle_t *d = (dongle_t *) h;
    d->stop = 1; /* covers a stream that is still starting */
    rtlsdr_cancel_async(d->dev);
}

/* Same command numbers as rtl_tcp. */
FN(jint, control)(JNIEnv *env, jobject self, jlong h, jint cmd, jint v) {
    rtlsdr_dev_t *dev = ((dongle_t *) h)->dev;
    switch (cmd) {
        case 0x01: return rtlsdr_set_center_freq(dev, (uint32_t) v);
        case 0x02: return rtlsdr_set_sample_rate(dev, (uint32_t) v);
        case 0x03: return rtlsdr_set_tuner_gain_mode(dev, v);
        case 0x04: return rtlsdr_set_tuner_gain(dev, v);
        case 0x05: return rtlsdr_set_freq_correction(dev, v);
        case 0x08: return rtlsdr_set_agc_mode(dev, v);
        case 0x0e: return rtlsdr_set_bias_tee(dev, v);
        default: return -1;
    }
}

/* Only after run() has returned, or if it never started. */
FN(void, release)(JNIEnv *env, jobject self, jlong h) {
    dongle_t *d = (dongle_t *) h;
    rtlsdr_close(d->dev);
    close(d->rd);
    if (d->wr >= 0) close(d->wr); /* never streamed */
    free(d);
}
