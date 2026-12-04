#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

#include "params.h"
#include "packets.h"
#include "proxy.h"
#include "fc_templates.h"

#include <hev-task-system.h>
#include <lwip/init.h>

#include "hev-config.h"
#include "hev-logger.h"
#include "hev-socks5-logger.h"
#include "hev-socks5-tunnel.h"

extern int NOT_EXIT;
extern int get_default_ttl(void);
extern void clear_params(void);
extern struct mphdr *parse_hosts(char *buffer, size_t size);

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

static int base64_digit(char c)
{
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+') return 62;
    if (c == '/') return 63;
    return -1;
}

static unsigned char *decode_base64(const char *source, size_t *decoded_size)
{
    size_t length = strlen(source);
    if (!length || (length % 4) != 0)
        return NULL;

    size_t capacity = (length / 4) * 3;
    if (source[length - 1] == '=') capacity--;
    if (length > 1 && source[length - 2] == '=') capacity--;

    unsigned char *decoded = malloc(capacity ? capacity : 1);
    if (!decoded)
        return NULL;

    uint32_t accumulator = 0;
    int bits = -8;
    size_t written = 0;
    for (size_t i = 0; i < length; i++) {
        if (source[i] == '=')
            break;
        int digit = base64_digit(source[i]);
        if (digit < 0) {
            free(decoded);
            return NULL;
        }
        accumulator = (accumulator << 6) | (uint32_t)digit;
        bits += 6;
        if (bits >= 0) {
            decoded[written++] = (unsigned char)((accumulator >> bits) & 0xff);
            bits -= 8;
        }
    }

    if (written != capacity) {
        free(decoded);
        return NULL;
    }
    *decoded_size = written;
    return decoded;
}

static int set_fake_payload(struct desync_params *profile, const char *encoded)
{
    size_t size = 0;
    unsigned char *payload = decode_base64(encoded, &size);
    if (!payload || !size)
        return -1;
    profile->fake_data.data = (char *)payload;
    profile->fake_data.size = (ssize_t)size;
    return 0;
}

static int set_host_filter(struct desync_params *profile, const char *domains)
{
    profile->file_ptr = strdup(domains);
    if (!profile->file_ptr)
        return -1;
    profile->file_size = (ssize_t)strlen(profile->file_ptr);
    profile->hosts = parse_hosts(profile->file_ptr, (size_t)profile->file_size);
    return profile->hosts ? 0 : -1;
}

static int set_tcp_rule(
    struct desync_params *profile,
    uint16_t first_port,
    uint16_t last_port,
    const char *domains,
    const char *fake_payload,
    long first_position,
    long split_delta)
{
    profile->proto = IS_HTTPS;
    profile->pf[0] = htons(first_port);
    profile->pf[1] = htons(last_port);
    profile->ttl = 8;

    if (set_host_filter(profile, domains) < 0)
        return -1;

    profile->parts = calloc(2, sizeof(*profile->parts));
    if (!profile->parts)
        return -1;
    profile->parts_n = 2;
    profile->parts[0] = (struct part){
        .m = DESYNC_FAKE,
        .flag = OFFSET_SNI,
        .pos = first_position,
    };
    profile->parts[1] = (struct part){
        .m = DESYNC_SPLIT,
        .flag = OFFSET_SNI,
        .pos = first_position + split_delta,
    };
    return set_fake_payload(profile, fake_payload);
}

static int set_udp_rule(
    struct desync_params *profile,
    uint16_t first_port,
    uint16_t last_port,
    int repeats,
    const char *fake_payload)
{
    profile->proto = IS_UDP;
    profile->pf[0] = htons(first_port);
    profile->pf[1] = htons(last_port);
    profile->ttl = 8;
    profile->udp_fake_count = repeats;
    return set_fake_payload(profile, fake_payload);
}

/*
 * Android approximation of Flowseal 1.10.4 ALT11/ALT12/ALT13/EXP.
 *
 * The Windows rules use WinDivert packet manipulation, timestamp fooling,
 * sequence overlap and L7 Discord/STUN classification. ByeDPI operates on
 * SOCKS streams and cannot reproduce those WinDivert-only operations exactly.
 * These rules retain the source payloads, host filters, port groups and UDP
 * fake counts where the Android engine has a corresponding capability.
 */
static int configure_alt_profile(int mode, int position)
{
    static const char google_domains[] =
        "yt3.ggpht.com\n"
        "yt4.ggpht.com\n"
        "yt3.googleusercontent.com\n"
        "googlevideo.com\n"
        "jnn-pa.googleapis.com\n"
        "wide-youtube.l.google.com\n"
        "youtube-nocookie.com\n"
        "youtube-ui.l.google.com\n"
        "youtube.com\n"
        "youtubeembeddedplayer.googleapis.com\n"
        "youtubekids.com\n"
        "youtube.googleapis.com\n"
        "youtubei.googleapis.com\n"
        "youtu.be\n"
        "yt-video-upload.l.google.com\n"
        "ytimg.com\n"
        "ytimg.l.google.com\n"
        "play.google.com\n"
        "stable.dl2.discordapp.net\n"
        "fonts.googleapis.com\n"
        "www.gstatic.com\n"
        "google.ru";

    static const char general_domains[] =
        "cloudflare-ech.com\n"
        "encryptedsni.com\n"
        "cloudflareaccess.com\n"
        "cloudflareapps.com\n"
        "cloudflarebolt.com\n"
        "cloudflareclient.com\n"
        "cloudflareinsights.com\n"
        "cloudflareok.com\n"
        "cloudflarepartners.com\n"
        "cloudflareportal.com\n"
        "cloudflarepreview.com\n"
        "cloudflareresolve.com\n"
        "cloudflaressl.com\n"
        "cloudflarestatus.com\n"
        "cloudflarestorage.com\n"
        "cloudflarestream.com\n"
        "cloudflaretest.com\n"
        "cloudfront.net\n"
        "dis.gd\n"
        "discord-attachments-uploads-prd.storage.googleapis.com\n"
        "discord.app\n"
        "discord.co\n"
        "discord.com\n"
        "discord.design\n"
        "discord.dev\n"
        "discord.gift\n"
        "discord.gifts\n"
        "discord.gg\n"
        "discord.media\n"
        "discord.new\n"
        "discord.store\n"
        "discord.status\n"
        "discord-activities.com\n"
        "discordactivities.com\n"
        "discordapp.com\n"
        "discordapp.net\n"
        "discordcdn.com\n"
        "discordmerch.com\n"
        "discordpartygames.com\n"
        "discordsays.com\n"
        "discordsez.com\n"
        "discordstatus.com\n"
        "zendesk.com\n"
        "frankerfacez.com\n"
        "ffzap.com\n"
        "betterttv.net\n"
        "7tv.app\n"
        "7tv.io\n"
        "localizeapi.com\n"
        "klipy.com\n"
        "live-video.net\n"
        "telegram.org\n"
        "telegram.me\n"
        "t.me\n"
        "web.telegram.org\n"
        "api.telegram.org\n"
        "telegra.ph\n"
        "telesco.pe";

    static const char discord_media[] = "discord.media";

    const long base_position = position > 480 ? 480 : position;
    const long split_delta = mode == 4 ? 8 : 32;
    const int discord_repeats = mode == 4 ? 6 : mode == 5 ? 3 : mode == 6 ? 5 : 4;
    const char *general_payload = mode == 6 ? FC_TLS_SOCHI_B64 : FC_TLS_SFERUM_B64;

    /* Use individual port rules because this pinned upstream compares ports
     * in network byte order. A broad numeric range would match unrelated ports. */
    const uint16_t discord_ports[] = {2053, 2083, 2087, 2096, 8443};
    const int rule_count = 2 + 5 + 1 + 51 + 101 + 1;
    params.dp = calloc((size_t)rule_count, sizeof(*params.dp));
    if (!params.dp)
        return -1;
    params.dp_count = rule_count;
    int i = 0;
    if (set_tcp_rule(&params.dp[i++], 443, 443, google_domains,
                     FC_TLS_GOOGLE_B64, base_position, split_delta) < 0 ||
        set_tcp_rule(&params.dp[i++], 443, 443, general_domains,
                     general_payload, base_position, mode == 6 ? 32 : 8) < 0)
        return -1;
    for (size_t j = 0; j < sizeof(discord_ports)/sizeof(discord_ports[0]); j++) {
        uint16_t port = discord_ports[j];
        if (set_tcp_rule(&params.dp[i++], port, port, discord_media,
                         FC_TLS_GOOGLE_B64, base_position, 8) < 0)
            return -1;
    }
    if (set_udp_rule(&params.dp[i++], 443, 443, 11, FC_QUIC_GOOGLE_B64) < 0)
        return -1;
    /* ByeDPI supports one fake payload per rule. ALT12/EXP cannot reproduce
     * the original multi-payload, L7 and cutoff semantics. */
    for (int port = 19294; port <= 19344; port++) {
        if (set_udp_rule(&params.dp[i++], port, port, discord_repeats,
                         mode == 5 ? FC_STUN_B64 : FC_ACTIVE_DISCORD_B64) < 0)
            return -1;
    }
    for (int port = 50000; port <= 50100; port++) {
        if (set_udp_rule(&params.dp[i++], port, port, discord_repeats,
                         FC_ACTIVE_DISCORD_B64) < 0)
            return -1;
    }
    /* Leave the final rule unmodified for all other traffic. */
    return 0;
}

JNIEXPORT jlong JNICALL
Java_io_github_segiter_freeconnect_NativeEngine_openProxy(
    JNIEnv *env, jobject self, jint mode, jint position)
{
    (void)env;
    (void)self;
    if (mode < 0 || mode > 7 || position < 1 || position > 512)
        return -1;

    params = proxy_defaults;
    params.def_ttl = get_default_ttl();
    params.mempool = mem_pool(0);
    if (!params.mempool || params.def_ttl < 1)
        goto error;

    if (mode >= 4) {
        if (configure_alt_profile(mode, position) < 0)
            goto error;
    } else {
        params.dp = calloc(2, sizeof(*params.dp));
        params.dp_count = 2;
        if (!params.dp)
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
