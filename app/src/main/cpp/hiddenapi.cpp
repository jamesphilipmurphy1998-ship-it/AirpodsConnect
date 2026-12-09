// Asks ART to allow reflective access to the Bluetooth socket classes so the app can open the
// AirPods control channel (L2CAP PSM 0x1001) for ear detection. Runs once at library load, from a
// native thread, because the exemption call is only honoured when not made by app Java code.
#include <jni.h>
#include <pthread.h>

static JavaVM* gVm = nullptr;

static void* exempt(void*) {
    JNIEnv* env = nullptr;
    if (gVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;

    jclass vmRuntime = env->FindClass("dalvik/system/VMRuntime");
    if (vmRuntime != nullptr) {
        jmethodID getRuntime =
            env->GetStaticMethodID(vmRuntime, "getRuntime", "()Ldalvik/system/VMRuntime;");
        jmethodID setExemptions =
            env->GetMethodID(vmRuntime, "setHiddenApiExemptions", "([Ljava/lang/String;)V");
        if (getRuntime != nullptr && setExemptions != nullptr) {
            jobject runtime = env->CallStaticObjectMethod(vmRuntime, getRuntime);
            jclass stringClass = env->FindClass("java/lang/String");
            jobjectArray prefixes = env->NewObjectArray(2, stringClass, nullptr);
            env->SetObjectArrayElement(prefixes, 0, env->NewStringUTF("Landroid/bluetooth/BluetoothSocket;"));
            env->SetObjectArrayElement(prefixes, 1, env->NewStringUTF("Landroid/bluetooth/BluetoothDevice;"));
            env->CallVoidMethod(runtime, setExemptions, prefixes);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    gVm->DetachCurrentThread();
    return nullptr;
}

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    gVm = vm;
    pthread_t t;
    if (pthread_create(&t, nullptr, exempt, nullptr) == 0) pthread_join(t, nullptr);
    return JNI_VERSION_1_6;
}
