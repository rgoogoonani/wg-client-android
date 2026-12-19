// JNI glue for libawg.so. Natives are registered in JNI_OnLoad so the Go
// exports keep plain C names.
#include <jni.h>
#include <stdlib.h>
#include "_cgo_export.h"

#ifndef AWG_JNI_CLASS
#define AWG_JNI_CLASS "io/github/rgoogoonani/wgclient/engine/awg/AwgNative"
#endif

static JavaVM *g_vm;
static jclass g_cls;
static jmethodID g_protect;

/* Called from Go threads: attach, call AwgNative.protect(fd), detach. */
int awg_protect_fd(int fd)
{
	if (!g_vm || !g_cls || !g_protect)
		return 1;
	JNIEnv *env = NULL;
	int attached = 0;
	if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) == JNI_EDETACHED) {
#ifdef __ANDROID__
		if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK)
#else
		if ((*g_vm)->AttachCurrentThread(g_vm, (void **)&env, NULL) != JNI_OK)
#endif
			return 0;
		attached = 1;
	}
	jboolean ok = (*env)->CallStaticBooleanMethod(env, g_cls, g_protect, (jint)fd);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionClear(env);
		ok = JNI_FALSE;
	}
	if (attached)
		(*g_vm)->DetachCurrentThread(g_vm);
	return ok ? 1 : 0;
}

static jbyteArray to_bytes(JNIEnv *env, char *buf, int len)
{
	if (len < 0) {
		if (buf)
			free(buf);
		return NULL;
	}
	jbyteArray arr = (*env)->NewByteArray(env, len);
	if (arr && len > 0)
		(*env)->SetByteArrayRegion(env, arr, 0, len, (const jbyte *)buf);
	if (buf)
		free(buf);
	return arr;
}

static jint JNICALL n_turnOn(JNIEnv *env, jclass c, jstring ifname, jint tun_fd, jstring settings)
{
	const char *n = (*env)->GetStringUTFChars(env, ifname, 0);
	const char *s = (*env)->GetStringUTFChars(env, settings, 0);
	jint ret = awgTurnOn((char *)n, tun_fd, (char *)s);
	(*env)->ReleaseStringUTFChars(env, settings, s);
	(*env)->ReleaseStringUTFChars(env, ifname, n);
	return ret;
}

static void JNICALL n_turnOff(JNIEnv *env, jclass c, jint handle) { awgTurnOff(handle); }
static void JNICALL n_turnOffAll(JNIEnv *env, jclass c) { awgTurnOffAll(); }
static jint JNICALL n_getSocketV4(JNIEnv *env, jclass c, jint handle) { return awgGetSocketV4(handle); }
static jint JNICALL n_getSocketV6(JNIEnv *env, jclass c, jint handle) { return awgGetSocketV6(handle); }
static jint JNICALL n_bindUpdate(JNIEnv *env, jclass c, jint handle) { return awgBindUpdate(handle); }
static void JNICALL n_setVerbose(JNIEnv *env, jclass c, jboolean v) { awgSetVerbose(v ? 1 : 0); }

static jbyteArray JNICALL n_getConfig(JNIEnv *env, jclass c, jint handle)
{
	int len = 0;
	char *buf = awgGetConfig(handle, &len);
	return to_bytes(env, buf, len);
}

static jint JNICALL n_setConfig(JNIEnv *env, jclass c, jint handle, jstring settings)
{
	const char *s = (*env)->GetStringUTFChars(env, settings, 0);
	jint ret = awgSetConfig(handle, (char *)s);
	(*env)->ReleaseStringUTFChars(env, settings, s);
	return ret;
}

static jbyteArray JNICALL n_version(JNIEnv *env, jclass c)
{
	int len = 0;
	char *buf = awgVersion(&len);
	return to_bytes(env, buf, len);
}

static jbyteArray JNICALL n_lastError(JNIEnv *env, jclass c)
{
	int len = 0;
	char *buf = awgLastError(&len);
	return to_bytes(env, buf, len);
}

static jbyteArray JNICALL n_drainLog(JNIEnv *env, jclass c, jlong after)
{
	int len = 0;
	char *buf = awgDrainLog(after, &len);
	return to_bytes(env, buf, len);
}

static jbyteArray JNICALL n_probe(JNIEnv *env, jclass c, jstring request)
{
	const char *r = (*env)->GetStringUTFChars(env, request, 0);
	int len = 0;
	char *buf = awgProbe((char *)r, &len);
	(*env)->ReleaseStringUTFChars(env, request, r);
	return to_bytes(env, buf, len);
}

static jbyteArray JNICALL n_probeFd(JNIEnv *env, jclass c, jint fd, jstring request)
{
	const char *r = (*env)->GetStringUTFChars(env, request, 0);
	int len = 0;
	char *buf = awgProbeFd(fd, (char *)r, &len);
	(*env)->ReleaseStringUTFChars(env, request, r);
	return to_bytes(env, buf, len);
}

static jbyteArray JNICALL n_measure(JNIEnv *env, jclass c, jstring request)
{
	const char *r = (*env)->GetStringUTFChars(env, request, 0);
	int len = 0;
	char *buf = awgMeasure((char *)r, &len);
	(*env)->ReleaseStringUTFChars(env, request, r);
	return to_bytes(env, buf, len);
}

static jbyteArray JNICALL n_sample(JNIEnv *env, jclass c, jstring request)
{
	const char *r = (*env)->GetStringUTFChars(env, request, 0);
	int len = 0;
	char *buf = awgSample((char *)r, &len);
	(*env)->ReleaseStringUTFChars(env, request, r);
	return to_bytes(env, buf, len);
}

static const JNINativeMethod methods[] = {
	{ "turnOn", "(Ljava/lang/String;ILjava/lang/String;)I", (void *)n_turnOn },
	{ "turnOff", "(I)V", (void *)n_turnOff },
	{ "turnOffAll", "()V", (void *)n_turnOffAll },
	{ "getSocketV4", "(I)I", (void *)n_getSocketV4 },
	{ "getSocketV6", "(I)I", (void *)n_getSocketV6 },
	{ "bindUpdate", "(I)I", (void *)n_bindUpdate },
	{ "setVerbose", "(Z)V", (void *)n_setVerbose },
	{ "getConfigBytes", "(I)[B", (void *)n_getConfig },
	{ "setConfig", "(ILjava/lang/String;)I", (void *)n_setConfig },
	{ "versionBytes", "()[B", (void *)n_version },
	{ "lastErrorBytes", "()[B", (void *)n_lastError },
	{ "drainLogBytes", "(J)[B", (void *)n_drainLog },
	{ "probeBytes", "(Ljava/lang/String;)[B", (void *)n_probe },
	{ "probeFdBytes", "(ILjava/lang/String;)[B", (void *)n_probeFd },
	{ "measureBytes", "(Ljava/lang/String;)[B", (void *)n_measure },
	{ "sampleBytes", "(Ljava/lang/String;)[B", (void *)n_sample },
};

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved)
{
	JNIEnv *env;
	if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
		return JNI_ERR;
	jclass cls = (*env)->FindClass(env, AWG_JNI_CLASS);
	if (cls == NULL)
		return JNI_ERR;
	if ((*env)->RegisterNatives(env, cls, methods, sizeof(methods) / sizeof(methods[0])) != 0)
		return JNI_ERR;
	g_vm = vm;
	g_cls = (jclass)(*env)->NewGlobalRef(env, cls);
	g_protect = (*env)->GetStaticMethodID(env, cls, "protect", "(I)Z");
	if (g_protect == NULL) {
		(*env)->ExceptionClear(env);
		return JNI_ERR;
	}
	return JNI_VERSION_1_6;
}
