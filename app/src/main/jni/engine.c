#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>

#include "params.h"
#include "packets.h"
#include "proxy.h"

#include <hev-task-system.h>
#include <lwip/init.h>

#include "hev-config.h"
#include "hev-logger.h"
#include "hev-socks5-logger.h"
#include "hev-socks5-tunnel.h"

extern int NOT_EXIT;
extern int get_default_ttl(void);
extern void clear_params(void);

static struct params proxy_defaults;
static pthread_mutex_t tunnel_lock = PTHREAD_MUTEX_INITIALIZER;
static int tunnel_ready;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved)
{
    (void)vm;
    (void)reserved;
    proxy_defaults = params;
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_openProxy(
    JNIEnv *env, jobject self, jint mode, jint position)
{
    (void)env;
    (void)self;
    if (mode < 0 || mode > 3 || position < 1 || position > 512)
        return -1;

    params = proxy_defaults;
    params.def_ttl = get_default_ttl();
    params.mempool = mem_pool(0);
    params.dp = calloc(2, sizeof(*params.dp));
    params.dp_count = 2;
    if (!params.mempool || !params.dp || params.def_ttl < 1)
        goto error;

    struct desync_params *profile = params.dp;
    profile->proto = IS_HTTPS;
    profile->pf[0] = profile->pf[1] = htons(443);
    profile->ttl = 8;
    if (mode == 1) {
        profile->tlsrec = calloc(1, sizeof(*profile->tlsrec));
        if (!profile->tlsrec)
            goto error;
        profile->tlsrec_n = 1;
        profile->tlsrec[0] = (struct part){ .flag = OFFSET_SNI, .pos = position };
    } else {
        profile->parts = calloc(1, sizeof(*profile->parts));
        if (!profile->parts)
            goto error;
        profile->parts_n = 1;
        profile->parts[0] = (struct part){
            .m = mode == 2 ? DESYNC_FAKE : DESYNC_SPLIT,
            .flag = mode == 3 ? 0 : OFFSET_SNI,
            .pos = position,
        };
    }

    struct sockaddr_ina address = {
        .in = {
            .sin_family = AF_INET,
            .sin_addr.s_addr = htonl(INADDR_LOOPBACK),
        },
    };
    signal(SIGPIPE, SIG_IGN);
    int descriptor = listen_socket(&address);
    if (descriptor < 0)
        goto error;

    socklen_t address_length = sizeof(address.in);
    if (getsockname(descriptor, &address.sa, &address_length) < 0) {
        close(descriptor);
        goto error;
    }
    return ((jlong)descriptor << 16) | ntohs(address.in.sin_port);

error:
    clear_params();
    return -1;
}

JNIEXPORT jint JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_runProxy(
    JNIEnv *env, jobject self, jint descriptor)
{
    (void)env;
    (void)self;
    int worker_fd = dup(descriptor);
    if (worker_fd < 0)
        return -1;
    NOT_EXIT = 1;
    return event_loop(worker_fd);
}

JNIEXPORT void JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_stopProxy(
    JNIEnv *env, jobject self, jint descriptor)
{
    (void)env;
    (void)self;
    shutdown(descriptor, SHUT_RDWR);
}

JNIEXPORT void JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_closeProxy(
    JNIEnv *env, jobject self, jint descriptor)
{
    (void)env;
    (void)self;
    close(descriptor);
    clear_params();
}

static int run_tunnel(JNIEnv *env, jobject self, int fd, const unsigned char *config,
                      unsigned int length)
{
    int result = hev_config_init_from_str(config, length);
    if (result < 0)
        return -1;

    result = -2;
    if (hev_logger_init(hev_config_get_misc_log_level(), "stderr") < 0)
        goto config_done;
    if (hev_socks5_logger_init(hev_config_get_misc_log_level(), "stderr") < 0)
        goto logger_done;
    if (hev_task_system_init() < 0)
        goto socks_logger_done;

    lwip_init();
    result = hev_socks5_tunnel_init(fd);
    if (result < 0)
        goto tasks_done;

    jclass type = (*env)->GetObjectClass(env, self);
    jmethodID started = (*env)->GetMethodID(env, type, "onTunnelReady", "()V");
    if (started) {
        pthread_mutex_lock(&tunnel_lock);
        tunnel_ready = 1;
        pthread_mutex_unlock(&tunnel_lock);

        (*env)->CallVoidMethod(env, self, started);
        if (!(*env)->ExceptionCheck(env))
            result = hev_socks5_tunnel_run();
        else
            result = -3;

        pthread_mutex_lock(&tunnel_lock);
        tunnel_ready = 0;
        pthread_mutex_unlock(&tunnel_lock);
    } else {
        result = -3;
    }
    hev_socks5_tunnel_fini();

tasks_done:
    hev_task_system_fini();
socks_logger_done:
    hev_socks5_logger_fini();
logger_done:
    hev_logger_fini();
config_done:
    hev_config_fini();
    return result;
}

JNIEXPORT jint JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_runTunnel(
    JNIEnv *env, jobject self, jint fd, jstring config)
{
    const char *content = (*env)->GetStringUTFChars(env, config, NULL);
    if (!content)
        return -1;
    int result = run_tunnel(env, self, fd, (const unsigned char *)content, strlen(content));
    (*env)->ReleaseStringUTFChars(env, config, content);
    return result;
}

JNIEXPORT void JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_stopTunnel(JNIEnv *env, jobject self)
{
    (void)env;
    (void)self;
    pthread_mutex_lock(&tunnel_lock);
    if (tunnel_ready)
        hev_socks5_tunnel_stop();
    pthread_mutex_unlock(&tunnel_lock);
}
