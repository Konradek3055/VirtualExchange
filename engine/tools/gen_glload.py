"""Generuje minimalny loader OpenGL 3.3 (src/render/glload.h/.cpp) dla wersji na PC.

    python3 engine/tools/gen_glload.py
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FUNCS = """glCreateShader:GLuint(GLenum)
glShaderSource:void(GLuint,GLsizei,const GLchar* const*,const GLint*)
glCompileShader:void(GLuint)
glGetShaderiv:void(GLuint,GLenum,GLint*)
glGetShaderInfoLog:void(GLuint,GLsizei,GLsizei*,GLchar*)
glCreateProgram:GLuint(void)
glAttachShader:void(GLuint,GLuint)
glLinkProgram:void(GLuint)
glGetProgramiv:void(GLuint,GLenum,GLint*)
glGetProgramInfoLog:void(GLuint,GLsizei,GLsizei*,GLchar*)
glDeleteShader:void(GLuint)
glGetUniformLocation:GLint(GLuint,const GLchar*)
glGenTextures:void(GLsizei,GLuint*)
glDeleteTextures:void(GLsizei,const GLuint*)
glBindTexture:void(GLenum,GLuint)
glPixelStorei:void(GLenum,GLint)
glTexImage2D:void(GLenum,GLint,GLint,GLsizei,GLsizei,GLint,GLenum,GLenum,const void*)
glTexParameteri:void(GLenum,GLenum,GLint)
glGenVertexArrays:void(GLsizei,GLuint*)
glGenBuffers:void(GLsizei,GLuint*)
glBindVertexArray:void(GLuint)
glBindBuffer:void(GLenum,GLuint)
glEnableVertexAttribArray:void(GLuint)
glVertexAttribPointer:void(GLuint,GLint,GLenum,GLboolean,GLsizei,const void*)
glGenFramebuffers:void(GLsizei,GLuint*)
glDeleteFramebuffers:void(GLsizei,const GLuint*)
glBindFramebuffer:void(GLenum,GLuint)
glFramebufferTexture2D:void(GLenum,GLenum,GLenum,GLuint,GLint)
glGenRenderbuffers:void(GLsizei,GLuint*)
glBindRenderbuffer:void(GLenum,GLuint)
glRenderbufferStorage:void(GLenum,GLenum,GLsizei,GLsizei)
glFramebufferRenderbuffer:void(GLenum,GLenum,GLenum,GLuint)
glDrawBuffers:void(GLsizei,const GLenum*)
glReadBuffer:void(GLenum)
glCheckFramebufferStatus:GLenum(GLenum)
glBufferData:void(GLenum,GLsizeiptr,const void*,GLenum)
glDrawElements:void(GLenum,GLsizei,GLenum,const void*)
glGetIntegerv:void(GLenum,GLint*)
glViewport:void(GLint,GLint,GLsizei,GLsizei)
glClear:void(GLbitfield)
glEnable:void(GLenum)
glDisable:void(GLenum)
glDepthMask:void(GLboolean)
glPolygonOffset:void(GLfloat,GLfloat)
glUseProgram:void(GLuint)
glUniformMatrix4fv:void(GLint,GLsizei,GLboolean,const GLfloat*)
glUniformMatrix3fv:void(GLint,GLsizei,GLboolean,const GLfloat*)
glUniform1i:void(GLint,GLint)
glUniform1f:void(GLint,GLfloat)
glUniform2f:void(GLint,GLfloat,GLfloat)
glUniform3f:void(GLint,GLfloat,GLfloat,GLfloat)
glUniform4f:void(GLint,GLfloat,GLfloat,GLfloat,GLfloat)
glActiveTexture:void(GLenum)
glDrawArrays:void(GLenum,GLint,GLsizei)
glDepthFunc:void(GLenum)
glBlendFunc:void(GLenum,GLenum)
glClearColor:void(GLfloat,GLfloat,GLfloat,GLfloat)
glReadPixels:void(GLint,GLint,GLsizei,GLsizei,GLenum,GLenum,void*)
glGetError:GLenum(void)
glGenerateMipmap:void(GLenum)
glTexSubImage2D:void(GLenum,GLint,GLint,GLint,GLsizei,GLsizei,GLenum,GLenum,const void*)
glRenderbufferStorageMultisample:void(GLenum,GLsizei,GLenum,GLsizei,GLsizei)
glBlitFramebuffer:void(GLint,GLint,GLint,GLint,GLint,GLint,GLint,GLint,GLbitfield,GLenum)
glVertexAttrib4f:void(GLuint,GLfloat,GLfloat,GLfloat,GLfloat)
glDisableVertexAttribArray:void(GLuint)
glUniform3fv:void(GLint,GLsizei,const GLfloat*)
glUniform4fv:void(GLint,GLsizei,const GLfloat*)
glUniform1fv:void(GLint,GLsizei,const GLfloat*)
glDeleteRenderbuffers:void(GLsizei,const GLuint*)
glDeleteBuffers:void(GLsizei,const GLuint*)
glDeleteVertexArrays:void(GLsizei,const GLuint*)
glDeleteProgram:void(GLuint)
glCullFace:void(GLenum)
glLineWidth:void(GLfloat)
glColorMask:void(GLboolean,GLboolean,GLboolean,GLboolean)
glScissor:void(GLint,GLint,GLsizei,GLsizei)""".splitlines()
CONSTS = {"GL_FALSE": "0", "GL_TRUE": "1", "GL_TRIANGLES": "0x0004", "GL_UNSIGNED_BYTE": "0x1401", "GL_UNSIGNED_INT": "0x1405",
          "GL_FLOAT": "0x1406", "GL_DEPTH_BUFFER_BIT": "0x00000100", "GL_COLOR_BUFFER_BIT": "0x00004000", "GL_LEQUAL": "0x0203",
          "GL_SRC_ALPHA": "0x0302", "GL_ONE_MINUS_SRC_ALPHA": "0x0303", "GL_ONE": "1", "GL_NONE": "0", "GL_CULL_FACE": "0x0B44",
          "GL_DEPTH_TEST": "0x0B71", "GL_BLEND": "0x0BE2", "GL_UNPACK_ALIGNMENT": "0x0CF5", "GL_TEXTURE_2D": "0x0DE1", "GL_RED": "0x1903",
          "GL_RGBA": "0x1908", "GL_RGBA8": "0x8058", "GL_DEPTH_COMPONENT": "0x1902", "GL_LINEAR": "0x2601", "GL_TEXTURE_MAG_FILTER": "0x2800",
          "GL_TEXTURE_MIN_FILTER": "0x2801", "GL_TEXTURE_WRAP_S": "0x2802", "GL_TEXTURE_WRAP_T": "0x2803", "GL_CLAMP_TO_EDGE": "0x812F",
          "GL_POLYGON_OFFSET_FILL": "0x8037", "GL_TEXTURE0": "0x84C0", "GL_TEXTURE1": "0x84C1", "GL_ARRAY_BUFFER": "0x8892",
          "GL_ELEMENT_ARRAY_BUFFER": "0x8893", "GL_STREAM_DRAW": "0x88E0", "GL_STATIC_DRAW": "0x88E4", "GL_FRAGMENT_SHADER": "0x8B30",
          "GL_VERTEX_SHADER": "0x8B31", "GL_COMPILE_STATUS": "0x8B81", "GL_LINK_STATUS": "0x8B82", "GL_R8": "0x8229",
          "GL_DEPTH_COMPONENT24": "0x81A6", "GL_TEXTURE_COMPARE_MODE": "0x884C", "GL_TEXTURE_COMPARE_FUNC": "0x884D",
          "GL_COMPARE_REF_TO_TEXTURE": "0x884E", "GL_FRAMEBUFFER": "0x8D40", "GL_RENDERBUFFER": "0x8D41", "GL_DEPTH_ATTACHMENT": "0x8D00",
          "GL_COLOR_ATTACHMENT0": "0x8CE0", "GL_FRAMEBUFFER_COMPLETE": "0x8CD5", "GL_FRAMEBUFFER_BINDING": "0x8CA6",
          "GL_MULTISAMPLE": "0x809D", "GL_FRAMEBUFFER_SRGB": "0x8DB9", "GL_LINES": "0x0001", "GL_REPEAT": "0x2901", "GL_NEAREST": "0x2600",
          "GL_LINEAR_MIPMAP_LINEAR": "0x2703", "GL_RGBA32F": "0x8814", "GL_RGBA16F": "0x881A", "GL_HALF_FLOAT": "0x140B", "GL_READ_FRAMEBUFFER": "0x8CA8",
          "GL_DRAW_FRAMEBUFFER": "0x8CA9", "GL_MAX_SAMPLES": "0x8D57", "GL_FRONT": "0x0404", "GL_BACK": "0x0405", "GL_TEXTURE2": "0x84C2",
          "GL_TEXTURE3": "0x84C3", "GL_TEXTURE4": "0x84C4", "GL_TEXTURE5": "0x84C5", "GL_TEXTURE6": "0x84C6", "GL_TEXTURE7": "0x84C7",
          "GL_DYNAMIC_DRAW": "0x88E8", "GL_SCISSOR_TEST": "0x0C11", "GL_DEPTH24_STENCIL8": "0x88F0", "GL_DEPTH_STENCIL_ATTACHMENT": "0x821A",
          "GL_MAX_TEXTURE_SIZE": "0x0D33", "GL_RGB": "0x1907"}
h = ["// Minimalny loader OpenGL 3.3 dla PC (wskaźniki z glfwGetProcAddress). Wygenerowany: tools/gen_glload.py", "#pragma once",
     "#include <cstddef>", "#include <cstdint>",
     "typedef unsigned int GLenum; typedef unsigned char GLboolean; typedef unsigned int GLbitfield; typedef int GLint; typedef int GLsizei;",
     "typedef unsigned int GLuint; typedef float GLfloat; typedef char GLchar; typedef std::ptrdiff_t GLsizeiptr;",
     "#if defined(_WIN32)\n#define VXGL_API __stdcall\n#else\n#define VXGL_API\n#endif"]
h += [f"#define {k} {v}" for k, v in CONSTS.items()]
c = ['#include "glload.h"']
names = []
for line in FUNCS:
    n, sig = line.split(":", 1)
    ret, args = sig.split("(", 1)
    args = args[:-1]
    if args == "void":
        args = ""
    h += [f"typedef {ret} (VXGL_API *PFN_{n})({args});", f"extern PFN_{n} vxgl_{n};", f"#define {n} vxgl_{n}"]
    c.append(f"PFN_{n} vxgl_{n} = nullptr;")
    names.append(n)
h += ["/** Wczytuje funkcje GL; zwraca false, gdy którejś brakuje. */", "bool vxglLoad(void* (*getProc)(const char*));"]
c.append("bool vxglLoad(void* (*getProc)(const char*)) {\n    bool ok = true;")
c += [f'    vxgl_{n} = (PFN_{n})getProc("{n}"); if (!vxgl_{n}) ok = false;' for n in names]
c.append("    return ok;\n}")
(ROOT / "src/render/glload.h").write_text("\n".join(h) + "\n")
(ROOT / "src/render/glload.cpp").write_text("\n".join(c) + "\n")
print("funkcje:", len(names))
