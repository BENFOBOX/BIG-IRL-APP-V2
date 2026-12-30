#include <android/log.h>
#include <android/multinetwork.h>
#include <jni.h>
#include <librist/librist.h>
#include <librist/peer.h>
#include <librist/stats.h>
#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <stdio.h>
#include <stdarg.h>

#define TAG "BIG_IRL_RIST"
#define MAX_RIST_PATHS 2
#define DIAGNOSTIC_CAPACITY 16384
extern void bigirl_rist_set_android_network_handle(net_handle_t network);

static char diagnostic_trace[DIAGNOSTIC_CAPACITY];
static size_t diagnostic_length;
static pthread_mutex_t diagnostic_mutex = PTHREAD_MUTEX_INITIALIZER;
static void diagnostic_append(const char *format, ...) {
  char line[768];
  va_list args;
  va_start(args, format);
  int written = vsnprintf(line, sizeof(line), format, args);
  va_end(args);
  if (written < 0) return;
  size_t length = strnlen(line, sizeof(line) - 1);
  pthread_mutex_lock(&diagnostic_mutex);
  if (length + 1 >= DIAGNOSTIC_CAPACITY) {
    line[DIAGNOSTIC_CAPACITY - 2] = '\0';
    length = DIAGNOSTIC_CAPACITY - 2;
  }
  if (diagnostic_length + length + 1 >= DIAGNOSTIC_CAPACITY) {
    size_t remove = diagnostic_length + length + 1 - DIAGNOSTIC_CAPACITY;
    if (remove < diagnostic_length) {
      memmove(diagnostic_trace, diagnostic_trace + remove, diagnostic_length - remove);
      diagnostic_length -= remove;
    } else {
      diagnostic_length = 0;
    }
  }
  memcpy(diagnostic_trace + diagnostic_length, line, length);
  diagnostic_length += length;
  diagnostic_trace[diagnostic_length++] = '\n';
  diagnostic_trace[diagnostic_length] = '\0';
  pthread_mutex_unlock(&diagnostic_mutex);
}

static _Thread_local char last_create_error[256];

typedef struct {
  struct rist_ctx *context;
  struct rist_logging_settings *logging;
  JavaVM *jvm;
  jobject callback;
  jmethodID callback_method;
  jmethodID stats_callback_method;
  struct rist_peer_config peer_config;
  /* Slot 0 is Wi-Fi and slot 1 is SIM; an absent path is NULL. */
  struct rist_peer *peers[MAX_RIST_PATHS];
  uint32_t peer_ids[MAX_RIST_PATHS];
  bool peer_connected[MAX_RIST_PATHS];
  int reported_link_mask;
  pthread_mutex_t status_mutex;
} RistSender;

static int sender_stats(void *opaque, const struct rist_stats *stats) {
  RistSender *sender = opaque;
  if (stats == NULL) return 0;
  if (stats->stats_type == RIST_STATS_SENDER_PEER) {
    JNIEnv *env = NULL;
    bool attached = false;
    jint result = (*sender->jvm)->GetEnv(sender->jvm, (void **)&env, JNI_VERSION_1_6);
    if (result == JNI_EDETACHED) {
      if ((*sender->jvm)->AttachCurrentThread(sender->jvm, (void **)&env, NULL) == JNI_OK) {
        attached = true;
      }
    }
    if (env != NULL) {
      const struct rist_stats_sender_peer *peer = &stats->stats.sender_peer;
      int path_mask = 0;
      pthread_mutex_lock(&sender->status_mutex);
      for (int i = 0; i < MAX_RIST_PATHS; ++i) {
        if (sender->peers[i] != NULL && sender->peer_ids[i] == peer->peer_id) {
          path_mask = 1 << i;
          break;
        }
      }
      pthread_mutex_unlock(&sender->status_mutex);
      (*env)->CallVoidMethod(
          env, sender->callback, sender->stats_callback_method,
          (jint)peer->peer_id, (jint)peer->rtt, (jint)path_mask,
          (jlong)peer->sent, (jlong)peer->retransmitted,
          (jlong)peer->bandwidth, (jlong)peer->retry_bandwidth,
          (jlong)peer->received, (jint)peer->rtt_muted);
      if ((*env)->ExceptionCheck(env)) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "RIST stats callback failed");
        (*env)->ExceptionClear(env);
      }
      if (attached) (*sender->jvm)->DetachCurrentThread(sender->jvm);
    }
  }
  rist_stats_free(stats);
  return 0;
}

static int log_message(void *opaque, enum rist_log_level level, const char *message) {
  (void)opaque;
  int priority = level >= RIST_LOG_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN;
  __android_log_print(priority, TAG, "%s", message);
  diagnostic_append("libRIST level=%d | %s", (int)level, message);
  return 0;
}

static void set_create_error(const char *message) {
  snprintf(last_create_error, sizeof(last_create_error), "%s", message);
  diagnostic_append("create error | %s", message);
}

static const char *connection_status_name(enum rist_connection_status status) {
  switch (status) {
    case RIST_CONNECTION_ESTABLISHED:
      return "connection established";
    case RIST_CONNECTION_TIMED_OUT:
      return "connection timed out";
    case RIST_CLIENT_CONNECTED:
      return "client connected";
    case RIST_CLIENT_TIMED_OUT:
      return "client timed out";
    default:
      return "unknown";
  }
}

static void report_link_mask(RistSender *sender, JNIEnv *env) {
  int connected_mask = 0;
  pthread_mutex_lock(&sender->status_mutex);
  for (int i = 0; i < MAX_RIST_PATHS; ++i) {
    if (sender->peer_connected[i]) connected_mask |= 1 << i;
  }
  bool notify = connected_mask != sender->reported_link_mask;
  if (notify) sender->reported_link_mask = connected_mask;
  pthread_mutex_unlock(&sender->status_mutex);
  if (notify) {
    diagnostic_append(
        "path state | wifi=%s sim=%s",
        connected_mask & 1 ? "up" : "down",
        connected_mask & 2 ? "up" : "down");
    (*env)->CallVoidMethod(
        env, sender->callback, sender->callback_method, (jint)connected_mask);
  }
  if ((*env)->ExceptionCheck(env)) {
    __android_log_print(ANDROID_LOG_ERROR, TAG, "RIST connection callback failed");
    (*env)->ExceptionClear(env);
  }
}

static void connection_status(
    void *opaque,
    struct rist_peer *peer,
    enum rist_connection_status status) {
  RistSender *sender = opaque;
  JNIEnv *env = NULL;
  bool attached = false;
  jint result = (*sender->jvm)->GetEnv(sender->jvm, (void **)&env, JNI_VERSION_1_6);
  if (result == JNI_EDETACHED) {
    if ((*sender->jvm)->AttachCurrentThread(
            sender->jvm, (void **)&env, NULL) != JNI_OK) return;
    attached = true;
  } else if (result != JNI_OK) {
    return;
  }

  int peer_index = -1;
  pthread_mutex_lock(&sender->status_mutex);
  for (int i = 0; i < MAX_RIST_PATHS; ++i) {
    if (sender->peers[i] != NULL && sender->peers[i] == peer) {
      peer_index = i;
      break;
    }
  }
  if (peer_index >= 0) {
    if (status == RIST_CONNECTION_ESTABLISHED || status == RIST_CLIENT_CONNECTED) {
      sender->peer_connected[peer_index] = true;
    } else if (status == RIST_CONNECTION_TIMED_OUT || status == RIST_CLIENT_TIMED_OUT) {
      sender->peer_connected[peer_index] = false;
    }
  }
  pthread_mutex_unlock(&sender->status_mutex);

  if (peer_index >= 0) {
    diagnostic_append(
        "peer status | path=%d status=%d (%s)",
        peer_index + 1,
        (int)status,
        connection_status_name(status));
    report_link_mask(sender, env);
  }
  if (attached) (*sender->jvm)->DetachCurrentThread(sender->jvm);
}

/* status_mutex is never held across libRIST calls: libRIST invokes
 * connection_status while holding its own peer list lock. */
static void remove_path(RistSender *sender, int index) {
  pthread_mutex_lock(&sender->status_mutex);
  struct rist_peer *peer = sender->peers[index];
  sender->peers[index] = NULL;
  sender->peer_ids[index] = 0;
  sender->peer_connected[index] = false;
  pthread_mutex_unlock(&sender->status_mutex);
  if (peer == NULL) return;
  int result = rist_peer_destroy(sender->context, peer);
  diagnostic_append("path removed | path=%d result=%d", index + 1, result);
}

static bool add_path(
    RistSender *sender,
    int index,
    net_handle_t network,
    bool use_active_default_network) {
  struct rist_peer_config path_config = sender->peer_config;
  struct rist_peer *peer = NULL;
  bigirl_rist_set_android_network_handle(
      use_active_default_network ? 0 : network);
  int result = rist_peer_create(sender->context, &peer, &path_config);
  int peer_error = errno;
  bigirl_rist_set_android_network_handle(0);
  if (result != 0) {
    snprintf(last_create_error, sizeof(last_create_error),
             "Could not create RIST network path %d (error %d)",
             index + 1, peer_error);
    diagnostic_append("create error | %s", last_create_error);
    return false;
  }

  uint32_t peer_id = rist_peer_get_id(peer);
  pthread_mutex_lock(&sender->status_mutex);
  sender->peers[index] = peer;
  sender->peer_ids[index] = peer_id;
  pthread_mutex_unlock(&sender->status_mutex);

  int socket_fd = -1;
  int socket_result = rist_peer_get_socket(peer, &socket_fd, NULL);
  if (socket_result != 0 || socket_fd < 0) {
    snprintf(last_create_error, sizeof(last_create_error),
             "Could not get RIST socket for path %d (error %d)",
             index + 1, socket_result);
    diagnostic_append("create error | %s", last_create_error);
    remove_path(sender, index);
    return false;
  }

  diagnostic_append(
      "socket created | path=%d network=%s handle=%llu fd=%d",
      index + 1,
      index == 0 ? "wifi" : "sim",
      (unsigned long long)network,
      socket_fd);
  return true;
}

static void destroy_sender(RistSender *sender) {
  if (sender == NULL) return;
  if (sender->context != NULL) rist_destroy(sender->context);
  if (sender->callback != NULL && sender->jvm != NULL) {
    JNIEnv *env = NULL;
    if ((*sender->jvm)->GetEnv(sender->jvm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) {
      (*env)->DeleteGlobalRef(env, sender->callback);
    }
  }
  if (sender->logging != NULL) rist_logging_settings_free2(&sender->logging);
  pthread_mutex_destroy(&sender->status_mutex);
  free(sender);
}

JNIEXPORT jlong JNICALL
Java_uk_co_bigirl_sender_RistNative_createNative(
    JNIEnv *env,
    jobject object,
    jstring endpoint,
    jlong wifi_network_handle,
    jlong cellular_network_handle,
    jboolean use_active_default_network,
    jobject callback) {
  (void)object;
  last_create_error[0] = '\0';
  diagnostic_append("create begin | wifi=%lld cellular=%lld", (long long)wifi_network_handle, (long long)cellular_network_handle);
  if (endpoint == NULL) {
    set_create_error("RIST endpoint is missing");
    return 0;
  }
  if (wifi_network_handle == 0 && cellular_network_handle == 0) {
    set_create_error("No Android network is available for RIST");
    return 0;
  }

  const char *endpoint_text = (*env)->GetStringUTFChars(env, endpoint, NULL);
  if (endpoint_text == NULL) {
    set_create_error("Could not read RIST endpoint");
    return 0;
  }

  RistSender *sender = calloc(1, sizeof(*sender));
  if (sender == NULL) {
    set_create_error("Could not allocate RIST sender");
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }
  if (pthread_mutex_init(&sender->status_mutex, NULL) != 0) {
    set_create_error("Could not initialize RIST sender lock");
    free(sender);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }
  sender->reported_link_mask = -1;
  if ((*env)->GetJavaVM(env, &sender->jvm) != JNI_OK || callback == NULL) {
    set_create_error("Could not initialize RIST callback");
    pthread_mutex_destroy(&sender->status_mutex);
    free(sender);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }
  sender->callback = (*env)->NewGlobalRef(env, callback);
  jclass callback_class = (*env)->GetObjectClass(env, callback);
  if (sender->callback == NULL || callback_class == NULL) {
    set_create_error("Could not retain RIST callback");
    if (callback_class != NULL) (*env)->DeleteLocalRef(env, callback_class);
    destroy_sender(sender);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }
  sender->callback_method = (*env)->GetMethodID(
      env, callback_class, "onLinkMaskNative", "(I)V");
  sender->stats_callback_method = (*env)->GetMethodID(
      env, callback_class, "onStatsNative", "(IIIJJJJJI)V");
  (*env)->DeleteLocalRef(env, callback_class);
  if (sender->callback_method == NULL || sender->stats_callback_method == NULL) {
    set_create_error("Could not find RIST callback method");
    destroy_sender(sender);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }

  int result = rist_logging_set(
      &sender->logging, RIST_LOG_INFO, log_message, NULL, NULL, NULL);
  if (result != 0) {
    snprintf(last_create_error, sizeof(last_create_error),
             "Could not initialize RIST logging (error %d)", result);
    destroy_sender(sender);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }
  result = rist_sender_create(&sender->context, RIST_PROFILE_MAIN, 0, sender->logging);
  if (result != 0) {
    snprintf(last_create_error, sizeof(last_create_error),
             "Could not create RIST sender (error %d)", result);
    destroy_sender(sender);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
    return 0;
  }

  struct rist_peer_config *peer_config = NULL;
  result = rist_parse_address2(endpoint_text, &peer_config);
  (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_text);
  if (result < 0 || peer_config == NULL) {
    snprintf(last_create_error, sizeof(last_create_error),
             "Invalid RIST destination (error %d)", result);
    if (peer_config != NULL) rist_peer_config_free2(&peer_config);
    destroy_sender(sender);
    return 0;
  }

  const net_handle_t networks[MAX_RIST_PATHS] = {
      (net_handle_t)wifi_network_handle,
      (net_handle_t)cellular_network_handle,
  };
  diagnostic_append(
      "socket routing | %s",
      use_active_default_network
          ? "active Android default network"
          : "explicit Android network bind");
  snprintf(
      peer_config->cname,
      sizeof(peer_config->cname),
      "BIG_IRL_%08x",
      (unsigned int)arc4random());
  peer_config->weight = 5;
  sender->peer_config = *peer_config;
  rist_peer_config_free2(&peer_config);

  int path_count = 0;
  for (int i = 0; i < MAX_RIST_PATHS; ++i) {
    if (networks[i] == 0) continue;
    if (!add_path(sender, i, networks[i], use_active_default_network)) {
      destroy_sender(sender);
      return 0;
    }
    ++path_count;
  }

  if (rist_connection_status_callback_set(
          sender->context, connection_status, sender) != 0) {
    set_create_error("Could not register RIST connection callback");
    destroy_sender(sender);
    return 0;
  }
  if (rist_stats_callback_set(sender->context, 1000, sender_stats, sender) != 0) {
    set_create_error("Could not register RIST statistics callback");
    destroy_sender(sender);
    return 0;
  }
  if (rist_start(sender->context) != 0) {
    set_create_error("Could not start RIST transport");
    destroy_sender(sender);
    return 0;
  }
  diagnostic_append("create success | paths=%d", path_count);
  return (jlong)(intptr_t)sender;
}

/* Adds, rebinds or (network_handle 0) removes one path of a running sender.
 * The last remaining path is never removed. */
JNIEXPORT jboolean JNICALL
Java_uk_co_bigirl_sender_RistNative_setPathNative(
    JNIEnv *env,
    jobject object,
    jlong handle,
    jint path_mask,
    jlong network_handle) {
  (void)object;
  RistSender *sender = (RistSender *)(intptr_t)handle;
  if (sender == NULL || sender->context == NULL ||
      (path_mask != 1 && path_mask != 2)) return JNI_FALSE;
  const int index = path_mask - 1;
  if (network_handle == 0 && sender->peers[1 - index] == NULL) return JNI_FALSE;

  remove_path(sender, index);
  if (network_handle == 0) {
    report_link_mask(sender, env);
    return JNI_TRUE;
  }
  /* A replacement path is not connected yet; reporting now could claim that
   * every link is down during a rebind. Its connection event reports it. */
  return add_path(sender, index, (net_handle_t)network_handle, false)
      ? JNI_TRUE
      : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_uk_co_bigirl_sender_RistNative_lastCreateErrorNative(
    JNIEnv *env,
    jobject object) {
  (void)object;
  return last_create_error[0] == '\0'
      ? NULL
      : (*env)->NewStringUTF(env, last_create_error);
}

JNIEXPORT jint JNICALL
Java_uk_co_bigirl_sender_RistNative_sendNative(
    JNIEnv *env,
    jobject object,
    jlong handle,
    jbyteArray payload) {
  (void)object;
  RistSender *sender = (RistSender *)(intptr_t)handle;
  if (sender == NULL || sender->context == NULL || payload == NULL) return -1;

  jsize length = (*env)->GetArrayLength(env, payload);
  jbyte *bytes = (*env)->GetByteArrayElements(env, payload, NULL);
  if (bytes == NULL) return -1;

  struct rist_data_block block = {
      .payload = bytes,
      .payload_len = (size_t)length,
      .ts_ntp = 0,
  };
  int result = rist_sender_data_write(sender->context, &block);
  (*env)->ReleaseByteArrayElements(env, payload, bytes, JNI_ABORT);
  return result;
}

JNIEXPORT void JNICALL
Java_uk_co_bigirl_sender_RistNative_destroyNative(
    JNIEnv *env,
    jobject object,
    jlong handle) {
  (void)env;
  (void)object;
  destroy_sender((RistSender *)(intptr_t)handle);
}

JNIEXPORT jstring JNICALL
Java_uk_co_bigirl_sender_RistNative_diagnosticNative(
    JNIEnv *env,
    jobject object) {
  (void)object;
  pthread_mutex_lock(&diagnostic_mutex);
  jstring result = (*env)->NewStringUTF(env, diagnostic_trace);
  pthread_mutex_unlock(&diagnostic_mutex);
  return result;
}
