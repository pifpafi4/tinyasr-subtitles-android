// Linux/Android variant of jni_md.h.
//
// The JDK installed with Android Studio on Windows ships a win32 jni_md.h that
// expands JNIEXPORT/JNICALL to __declspec(dllexport)/__stdcall, which the NDK
// clang for Android targets rejects. Putting this directory first on the
// include path makes the cross-platform part of the JDK's jni.h use the
// standard GCC visibility attributes instead.
#ifndef _JAVASOFT_JNI_MD_H_
#define _JAVASOFT_JNI_MD_H_

#ifndef JNIEXPORT
#define JNIEXPORT __attribute__((visibility("default")))
#endif
#define JNIIMPORT
#define JNICALL

typedef int jint;
#ifdef _LP64
typedef long jlong;
#else
typedef long long jlong;
#endif
typedef signed char jbyte;

#endif
