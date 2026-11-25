#include <jni.h>
#include <cstdlib>

extern "C" JNIEXPORT void JNICALL
Java_com_blinkchase_arc_DebugCrashTrigger_abortForDiagnosticTest(JNIEnv*, jobject) {
    // A real process-level SIGABRT. No core callback or memory corruption is used.
    std::abort();
}
