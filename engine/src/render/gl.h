// Nagłówki OpenGL zależnie od platformy.
#pragma once

#if defined(__ANDROID__) || defined(VXE_GLES)
#include <GLES3/gl3.h>
#define VXE_GLSL_HEADER "#version 300 es\nprecision highp float;\n"
#else
#include "glload.h"
#define VXE_GLSL_HEADER "#version 330 core\n"
#endif
