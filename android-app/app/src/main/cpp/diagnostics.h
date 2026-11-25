#pragma once
#include <cstdarg>
void ArcDiagnosticOpen(const char *path);
void ArcLog(int priority, const char *format, ...);
void ArcCheckpoint(const char *state);
void ArcOption(const char *key, const char *value);
