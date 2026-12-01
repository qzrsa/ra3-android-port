#ifndef _JAVASOFT_JNI_MD_H_
#define _JAVASOFT_JNI_MD_H_

/* Minimal JNI platform definitions for Android (Linux ABI). */
#define JNIIMPORT
#define JNIEXPORT __attribute__((visibility("default")))
#define JNICALL

typedef int jint;
typedef long long jlong;
typedef signed char jbyte;

#endif
