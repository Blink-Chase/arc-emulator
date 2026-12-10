#include "diagnostics.h"
#include <android/log.h>
#include <mutex>
#include <string>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <cerrno>
#include <ctime>
#include <unordered_map>

namespace {
std::mutex mutex;
int fd = -1;
std::string path;
std::string launch;
std::string lastCheckpoint;
size_t bytes = 0;
long rateSecond = 0;
unsigned rateCount = 0;
std::unordered_map<std::string, std::string> options;
// Preserve full paths and filenames in developer diagnostics; credentials are filtered in Kotlin policy.
std::string Redact(std::string value) {
    return value;
}
void Write(const char *message, int priority, bool sync) {
    if (fd < 0) return;
    if (bytes >= 256 * 1024) {
        close(fd);
        rename(path.c_str(), (path + ".1").c_str());
        fd = open(path.c_str(), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
        bytes = 0;
        if (fd < 0) return;
    }
    timeval now{};
    gettimeofday(&now, nullptr);
    char prefix[100];
    const char *severity = priority >= ANDROID_LOG_FATAL ? "Fatal" :
        priority >= ANDROID_LOG_ERROR ? "Error" : priority >= ANDROID_LOG_WARN ? "Warning" :
        priority >= ANDROID_LOG_INFO ? "Info" : "Debug";
    snprintf(prefix, sizeof(prefix), "%lld.%03ld %s pid=%d tid=%d ",
        (long long)now.tv_sec, now.tv_usec / 1000, severity, getpid(), gettid());
    std::string line = std::string(prefix) + Redact(message) + "\n";
    const char *p = line.data();
    size_t left = line.size();
    while (left) {
        const ssize_t n = write(fd, p, left);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        left -= n; p += n; bytes += n;
    }
    if (sync) fdatasync(fd);
}
}
void ArcDiagnosticOpen(const char *file) {
    std::lock_guard<std::mutex> lock(mutex);
    if (fd >= 0) close(fd);
    path = file;
    const auto slash = path.rfind('/');
    const auto parent = slash == std::string::npos || slash == 0 ? std::string::npos : path.rfind('/', slash - 1);
    const auto directory = slash == std::string::npos ? std::string() : path.substr(parent == std::string::npos ? 0 : parent + 1,
        slash - (parent == std::string::npos ? 0 : parent + 1));
    launch = directory.size() == 36 ? directory.substr(0, 8) : "unknown";
    lastCheckpoint.clear();
    fd = open(file, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    struct stat info{};
    bytes = fd >= 0 && fstat(fd, &info) == 0 ? info.st_size : 0;
    rateCount = 0;
    options.clear();
}
void ArcLog(int priority, const char *format, ...) {
    char message[4096];
    va_list args; va_start(args, format);
    vsnprintf(message, sizeof(message), format, args); va_end(args);
    __android_log_write(priority, "ArcNative", message);
    if (priority == ANDROID_LOG_DEBUG) return;
    // Never persist frame/poll/input telemetry by default.
    if (strstr(message, "GET_VARIABLE requested") || strstr(message, "INPUT_DIAG") ||
        strstr(message, "VIDEO: refresh #") || strstr(message, "AUDIO: Buffer Usage")) return;
    std::lock_guard<std::mutex> lock(mutex);
    if (!path.empty() && (strncmp(message, "IDENTITY ", 9) == 0 ||
        strncmp(message, "GPU ", 4) == 0 || strncmp(message, "RENDERER ", 9) == 0)) {
        const std::string infoPath = path + ".info";
        struct stat info{};
        if (stat(infoPath.c_str(), &info) != 0 || info.st_size < 65536) {
            int out = open(infoPath.c_str(), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
            if (out >= 0) {
                const std::string line = Redact(message) + "\n";
                write(out, line.data(), line.size()); fsync(out); close(out);
            }
        }
    }
    const long second = time(nullptr);
    if (second != rateSecond) { rateSecond = second; rateCount = 0; }
    if (++rateCount > 40) return;
    Write(message, priority, false);
}
void ArcCheckpoint(const char *state) {
    std::lock_guard<std::mutex> lock(mutex);
    if (lastCheckpoint != state) {
        __android_log_print(strstr(state, "failed") ? ANDROID_LOG_WARN : ANDROID_LOG_INFO,
            "ArcNative", "launch=%s stage=%s", launch.c_str(), state);
        lastCheckpoint = state;
    }
    const std::string line = std::string("CHECKPOINT ") + state;
    Write(line.c_str(), ANDROID_LOG_INFO, true);
    // Independent atomic checkpoint survives journal rotation, no signal handler involved.
    if (path.empty()) return;
    const std::string checkpoint = path + ".checkpoint";
    const std::string temp = checkpoint + ".tmp";
    int out = open(temp.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (out >= 0) {
        if (write(out, state, strlen(state)) == static_cast<ssize_t>(strlen(state))) {
            fsync(out); close(out); rename(temp.c_str(), checkpoint.c_str());
        } else close(out);
    }
    const std::string value(state);
    if (value.size() >= 3 && value.compare(value.size() - 3, 3, "_ok") == 0) {
        const std::string success = path + ".last-success";
        out = open((success + ".tmp").c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (out >= 0) {
            if (write(out, state, strlen(state)) == static_cast<ssize_t>(strlen(state))) {
                fsync(out); close(out); rename((success + ".tmp").c_str(), success.c_str());
            } else close(out);
        }
    }
}
void ArcOption(const char *key, const char *value) {
    if (!key || !value) return;
    std::lock_guard<std::mutex> lock(mutex);
    if (options[key] == value) return;
    options[key] = value;
    Write((std::string("OPTION ") + key + "=" + value).c_str(), ANDROID_LOG_INFO, false);
    if (!path.empty() && options.size() < 1024) {
        int out = open((path + ".options").c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (out >= 0) {
            std::string snapshot;
            for (const auto &option : options) snapshot += "OPTION " + option.first + "=" + option.second + "\n";
            snapshot = Redact(snapshot);
            if (snapshot.size() <= 65536) write(out, snapshot.data(), snapshot.size());
            close(out);
        }
    }
}
