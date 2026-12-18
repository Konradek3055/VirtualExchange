// Minimalny loader OpenGL 3.3 dla PC (wskaźniki z glfwGetProcAddress). Wygenerowany: tools/gen_glload.py
#pragma once
#include <cstddef>
#include <cstdint>
typedef unsigned int GLenum; typedef unsigned char GLboolean; typedef unsigned int GLbitfield; typedef int GLint; typedef int GLsizei;
typedef unsigned int GLuint; typedef float GLfloat; typedef char GLchar; typedef std::ptrdiff_t GLsizeiptr;
#if defined(_WIN32)
#define VXGL_API __stdcall
#else
#define VXGL_API
#endif
#define GL_FALSE 0
#define GL_TRUE 1
#define GL_TRIANGLES 0x0004
#define GL_UNSIGNED_BYTE 0x1401
#define GL_UNSIGNED_INT 0x1405
#define GL_FLOAT 0x1406
#define GL_DEPTH_BUFFER_BIT 0x00000100
#define GL_COLOR_BUFFER_BIT 0x00004000
#define GL_LEQUAL 0x0203
#define GL_SRC_ALPHA 0x0302
#define GL_ONE_MINUS_SRC_ALPHA 0x0303
#define GL_ONE 1
#define GL_NONE 0
#define GL_CULL_FACE 0x0B44
#define GL_DEPTH_TEST 0x0B71
#define GL_BLEND 0x0BE2
#define GL_UNPACK_ALIGNMENT 0x0CF5
#define GL_TEXTURE_2D 0x0DE1
#define GL_RED 0x1903
#define GL_RGBA 0x1908
#define GL_RGBA8 0x8058
#define GL_DEPTH_COMPONENT 0x1902
#define GL_LINEAR 0x2601
#define GL_TEXTURE_MAG_FILTER 0x2800
#define GL_TEXTURE_MIN_FILTER 0x2801
#define GL_TEXTURE_WRAP_S 0x2802
#define GL_TEXTURE_WRAP_T 0x2803
#define GL_CLAMP_TO_EDGE 0x812F
#define GL_POLYGON_OFFSET_FILL 0x8037
#define GL_TEXTURE0 0x84C0
#define GL_TEXTURE1 0x84C1
#define GL_ARRAY_BUFFER 0x8892
#define GL_ELEMENT_ARRAY_BUFFER 0x8893
#define GL_STREAM_DRAW 0x88E0
#define GL_STATIC_DRAW 0x88E4
#define GL_FRAGMENT_SHADER 0x8B30
#define GL_VERTEX_SHADER 0x8B31
#define GL_COMPILE_STATUS 0x8B81
#define GL_LINK_STATUS 0x8B82
#define GL_R8 0x8229
#define GL_DEPTH_COMPONENT24 0x81A6
#define GL_TEXTURE_COMPARE_MODE 0x884C
#define GL_TEXTURE_COMPARE_FUNC 0x884D
#define GL_COMPARE_REF_TO_TEXTURE 0x884E
#define GL_FRAMEBUFFER 0x8D40
#define GL_RENDERBUFFER 0x8D41
#define GL_DEPTH_ATTACHMENT 0x8D00
#define GL_COLOR_ATTACHMENT0 0x8CE0
#define GL_FRAMEBUFFER_COMPLETE 0x8CD5
#define GL_FRAMEBUFFER_BINDING 0x8CA6
#define GL_MULTISAMPLE 0x809D
#define GL_FRAMEBUFFER_SRGB 0x8DB9
#define GL_LINES 0x0001
#define GL_REPEAT 0x2901
#define GL_NEAREST 0x2600
#define GL_LINEAR_MIPMAP_LINEAR 0x2703
#define GL_RGBA32F 0x8814
#define GL_RGBA16F 0x881A
#define GL_HALF_FLOAT 0x140B
#define GL_READ_FRAMEBUFFER 0x8CA8
#define GL_DRAW_FRAMEBUFFER 0x8CA9
#define GL_MAX_SAMPLES 0x8D57
#define GL_FRONT 0x0404
#define GL_BACK 0x0405
#define GL_TEXTURE2 0x84C2
#define GL_TEXTURE3 0x84C3
#define GL_TEXTURE4 0x84C4
#define GL_TEXTURE5 0x84C5
#define GL_TEXTURE6 0x84C6
#define GL_TEXTURE7 0x84C7
#define GL_DYNAMIC_DRAW 0x88E8
#define GL_SCISSOR_TEST 0x0C11
#define GL_DEPTH24_STENCIL8 0x88F0
#define GL_DEPTH_STENCIL_ATTACHMENT 0x821A
#define GL_MAX_TEXTURE_SIZE 0x0D33
#define GL_RGB 0x1907
typedef GLuint (VXGL_API *PFN_glCreateShader)(GLenum);
extern PFN_glCreateShader vxgl_glCreateShader;
#define glCreateShader vxgl_glCreateShader
typedef void (VXGL_API *PFN_glShaderSource)(GLuint,GLsizei,const GLchar* const*,const GLint*);
extern PFN_glShaderSource vxgl_glShaderSource;
#define glShaderSource vxgl_glShaderSource
typedef void (VXGL_API *PFN_glCompileShader)(GLuint);
extern PFN_glCompileShader vxgl_glCompileShader;
#define glCompileShader vxgl_glCompileShader
typedef void (VXGL_API *PFN_glGetShaderiv)(GLuint,GLenum,GLint*);
extern PFN_glGetShaderiv vxgl_glGetShaderiv;
#define glGetShaderiv vxgl_glGetShaderiv
typedef void (VXGL_API *PFN_glGetShaderInfoLog)(GLuint,GLsizei,GLsizei*,GLchar*);
extern PFN_glGetShaderInfoLog vxgl_glGetShaderInfoLog;
#define glGetShaderInfoLog vxgl_glGetShaderInfoLog
typedef GLuint (VXGL_API *PFN_glCreateProgram)();
extern PFN_glCreateProgram vxgl_glCreateProgram;
#define glCreateProgram vxgl_glCreateProgram
typedef void (VXGL_API *PFN_glAttachShader)(GLuint,GLuint);
extern PFN_glAttachShader vxgl_glAttachShader;
#define glAttachShader vxgl_glAttachShader
typedef void (VXGL_API *PFN_glLinkProgram)(GLuint);
extern PFN_glLinkProgram vxgl_glLinkProgram;
#define glLinkProgram vxgl_glLinkProgram
typedef void (VXGL_API *PFN_glGetProgramiv)(GLuint,GLenum,GLint*);
extern PFN_glGetProgramiv vxgl_glGetProgramiv;
#define glGetProgramiv vxgl_glGetProgramiv
typedef void (VXGL_API *PFN_glGetProgramInfoLog)(GLuint,GLsizei,GLsizei*,GLchar*);
extern PFN_glGetProgramInfoLog vxgl_glGetProgramInfoLog;
#define glGetProgramInfoLog vxgl_glGetProgramInfoLog
typedef void (VXGL_API *PFN_glDeleteShader)(GLuint);
extern PFN_glDeleteShader vxgl_glDeleteShader;
#define glDeleteShader vxgl_glDeleteShader
typedef GLint (VXGL_API *PFN_glGetUniformLocation)(GLuint,const GLchar*);
extern PFN_glGetUniformLocation vxgl_glGetUniformLocation;
#define glGetUniformLocation vxgl_glGetUniformLocation
typedef void (VXGL_API *PFN_glGenTextures)(GLsizei,GLuint*);
extern PFN_glGenTextures vxgl_glGenTextures;
#define glGenTextures vxgl_glGenTextures
typedef void (VXGL_API *PFN_glDeleteTextures)(GLsizei,const GLuint*);
extern PFN_glDeleteTextures vxgl_glDeleteTextures;
#define glDeleteTextures vxgl_glDeleteTextures
typedef void (VXGL_API *PFN_glBindTexture)(GLenum,GLuint);
extern PFN_glBindTexture vxgl_glBindTexture;
#define glBindTexture vxgl_glBindTexture
typedef void (VXGL_API *PFN_glPixelStorei)(GLenum,GLint);
extern PFN_glPixelStorei vxgl_glPixelStorei;
#define glPixelStorei vxgl_glPixelStorei
typedef void (VXGL_API *PFN_glTexImage2D)(GLenum,GLint,GLint,GLsizei,GLsizei,GLint,GLenum,GLenum,const void*);
extern PFN_glTexImage2D vxgl_glTexImage2D;
#define glTexImage2D vxgl_glTexImage2D
typedef void (VXGL_API *PFN_glTexParameteri)(GLenum,GLenum,GLint);
extern PFN_glTexParameteri vxgl_glTexParameteri;
#define glTexParameteri vxgl_glTexParameteri
typedef void (VXGL_API *PFN_glGenVertexArrays)(GLsizei,GLuint*);
extern PFN_glGenVertexArrays vxgl_glGenVertexArrays;
#define glGenVertexArrays vxgl_glGenVertexArrays
typedef void (VXGL_API *PFN_glGenBuffers)(GLsizei,GLuint*);
extern PFN_glGenBuffers vxgl_glGenBuffers;
#define glGenBuffers vxgl_glGenBuffers
typedef void (VXGL_API *PFN_glBindVertexArray)(GLuint);
extern PFN_glBindVertexArray vxgl_glBindVertexArray;
#define glBindVertexArray vxgl_glBindVertexArray
typedef void (VXGL_API *PFN_glBindBuffer)(GLenum,GLuint);
extern PFN_glBindBuffer vxgl_glBindBuffer;
#define glBindBuffer vxgl_glBindBuffer
typedef void (VXGL_API *PFN_glEnableVertexAttribArray)(GLuint);
extern PFN_glEnableVertexAttribArray vxgl_glEnableVertexAttribArray;
#define glEnableVertexAttribArray vxgl_glEnableVertexAttribArray
typedef void (VXGL_API *PFN_glVertexAttribPointer)(GLuint,GLint,GLenum,GLboolean,GLsizei,const void*);
extern PFN_glVertexAttribPointer vxgl_glVertexAttribPointer;
#define glVertexAttribPointer vxgl_glVertexAttribPointer
typedef void (VXGL_API *PFN_glGenFramebuffers)(GLsizei,GLuint*);
extern PFN_glGenFramebuffers vxgl_glGenFramebuffers;
#define glGenFramebuffers vxgl_glGenFramebuffers
typedef void (VXGL_API *PFN_glDeleteFramebuffers)(GLsizei,const GLuint*);
extern PFN_glDeleteFramebuffers vxgl_glDeleteFramebuffers;
#define glDeleteFramebuffers vxgl_glDeleteFramebuffers
typedef void (VXGL_API *PFN_glBindFramebuffer)(GLenum,GLuint);
extern PFN_glBindFramebuffer vxgl_glBindFramebuffer;
#define glBindFramebuffer vxgl_glBindFramebuffer
typedef void (VXGL_API *PFN_glFramebufferTexture2D)(GLenum,GLenum,GLenum,GLuint,GLint);
extern PFN_glFramebufferTexture2D vxgl_glFramebufferTexture2D;
#define glFramebufferTexture2D vxgl_glFramebufferTexture2D
typedef void (VXGL_API *PFN_glGenRenderbuffers)(GLsizei,GLuint*);
extern PFN_glGenRenderbuffers vxgl_glGenRenderbuffers;
#define glGenRenderbuffers vxgl_glGenRenderbuffers
typedef void (VXGL_API *PFN_glBindRenderbuffer)(GLenum,GLuint);
extern PFN_glBindRenderbuffer vxgl_glBindRenderbuffer;
#define glBindRenderbuffer vxgl_glBindRenderbuffer
typedef void (VXGL_API *PFN_glRenderbufferStorage)(GLenum,GLenum,GLsizei,GLsizei);
extern PFN_glRenderbufferStorage vxgl_glRenderbufferStorage;
#define glRenderbufferStorage vxgl_glRenderbufferStorage
typedef void (VXGL_API *PFN_glFramebufferRenderbuffer)(GLenum,GLenum,GLenum,GLuint);
extern PFN_glFramebufferRenderbuffer vxgl_glFramebufferRenderbuffer;
#define glFramebufferRenderbuffer vxgl_glFramebufferRenderbuffer
typedef void (VXGL_API *PFN_glDrawBuffers)(GLsizei,const GLenum*);
extern PFN_glDrawBuffers vxgl_glDrawBuffers;
#define glDrawBuffers vxgl_glDrawBuffers
typedef void (VXGL_API *PFN_glReadBuffer)(GLenum);
extern PFN_glReadBuffer vxgl_glReadBuffer;
#define glReadBuffer vxgl_glReadBuffer
typedef GLenum (VXGL_API *PFN_glCheckFramebufferStatus)(GLenum);
extern PFN_glCheckFramebufferStatus vxgl_glCheckFramebufferStatus;
#define glCheckFramebufferStatus vxgl_glCheckFramebufferStatus
typedef void (VXGL_API *PFN_glBufferData)(GLenum,GLsizeiptr,const void*,GLenum);
extern PFN_glBufferData vxgl_glBufferData;
#define glBufferData vxgl_glBufferData
typedef void (VXGL_API *PFN_glDrawElements)(GLenum,GLsizei,GLenum,const void*);
extern PFN_glDrawElements vxgl_glDrawElements;
#define glDrawElements vxgl_glDrawElements
typedef void (VXGL_API *PFN_glGetIntegerv)(GLenum,GLint*);
extern PFN_glGetIntegerv vxgl_glGetIntegerv;
#define glGetIntegerv vxgl_glGetIntegerv
typedef void (VXGL_API *PFN_glViewport)(GLint,GLint,GLsizei,GLsizei);
extern PFN_glViewport vxgl_glViewport;
#define glViewport vxgl_glViewport
typedef void (VXGL_API *PFN_glClear)(GLbitfield);
extern PFN_glClear vxgl_glClear;
#define glClear vxgl_glClear
typedef void (VXGL_API *PFN_glEnable)(GLenum);
extern PFN_glEnable vxgl_glEnable;
#define glEnable vxgl_glEnable
typedef void (VXGL_API *PFN_glDisable)(GLenum);
extern PFN_glDisable vxgl_glDisable;
#define glDisable vxgl_glDisable
typedef void (VXGL_API *PFN_glDepthMask)(GLboolean);
extern PFN_glDepthMask vxgl_glDepthMask;
#define glDepthMask vxgl_glDepthMask
typedef void (VXGL_API *PFN_glPolygonOffset)(GLfloat,GLfloat);
extern PFN_glPolygonOffset vxgl_glPolygonOffset;
#define glPolygonOffset vxgl_glPolygonOffset
typedef void (VXGL_API *PFN_glUseProgram)(GLuint);
extern PFN_glUseProgram vxgl_glUseProgram;
#define glUseProgram vxgl_glUseProgram
typedef void (VXGL_API *PFN_glUniformMatrix4fv)(GLint,GLsizei,GLboolean,const GLfloat*);
extern PFN_glUniformMatrix4fv vxgl_glUniformMatrix4fv;
#define glUniformMatrix4fv vxgl_glUniformMatrix4fv
typedef void (VXGL_API *PFN_glUniformMatrix3fv)(GLint,GLsizei,GLboolean,const GLfloat*);
extern PFN_glUniformMatrix3fv vxgl_glUniformMatrix3fv;
#define glUniformMatrix3fv vxgl_glUniformMatrix3fv
typedef void (VXGL_API *PFN_glUniform1i)(GLint,GLint);
extern PFN_glUniform1i vxgl_glUniform1i;
#define glUniform1i vxgl_glUniform1i
typedef void (VXGL_API *PFN_glUniform1f)(GLint,GLfloat);
extern PFN_glUniform1f vxgl_glUniform1f;
#define glUniform1f vxgl_glUniform1f
typedef void (VXGL_API *PFN_glUniform2f)(GLint,GLfloat,GLfloat);
extern PFN_glUniform2f vxgl_glUniform2f;
#define glUniform2f vxgl_glUniform2f
typedef void (VXGL_API *PFN_glUniform3f)(GLint,GLfloat,GLfloat,GLfloat);
extern PFN_glUniform3f vxgl_glUniform3f;
#define glUniform3f vxgl_glUniform3f
typedef void (VXGL_API *PFN_glUniform4f)(GLint,GLfloat,GLfloat,GLfloat,GLfloat);
extern PFN_glUniform4f vxgl_glUniform4f;
#define glUniform4f vxgl_glUniform4f
typedef void (VXGL_API *PFN_glActiveTexture)(GLenum);
extern PFN_glActiveTexture vxgl_glActiveTexture;
#define glActiveTexture vxgl_glActiveTexture
typedef void (VXGL_API *PFN_glDrawArrays)(GLenum,GLint,GLsizei);
extern PFN_glDrawArrays vxgl_glDrawArrays;
#define glDrawArrays vxgl_glDrawArrays
typedef void (VXGL_API *PFN_glDepthFunc)(GLenum);
extern PFN_glDepthFunc vxgl_glDepthFunc;
#define glDepthFunc vxgl_glDepthFunc
typedef void (VXGL_API *PFN_glBlendFunc)(GLenum,GLenum);
extern PFN_glBlendFunc vxgl_glBlendFunc;
#define glBlendFunc vxgl_glBlendFunc
typedef void (VXGL_API *PFN_glClearColor)(GLfloat,GLfloat,GLfloat,GLfloat);
extern PFN_glClearColor vxgl_glClearColor;
#define glClearColor vxgl_glClearColor
typedef void (VXGL_API *PFN_glReadPixels)(GLint,GLint,GLsizei,GLsizei,GLenum,GLenum,void*);
extern PFN_glReadPixels vxgl_glReadPixels;
#define glReadPixels vxgl_glReadPixels
typedef GLenum (VXGL_API *PFN_glGetError)();
extern PFN_glGetError vxgl_glGetError;
#define glGetError vxgl_glGetError
typedef void (VXGL_API *PFN_glGenerateMipmap)(GLenum);
extern PFN_glGenerateMipmap vxgl_glGenerateMipmap;
#define glGenerateMipmap vxgl_glGenerateMipmap
typedef void (VXGL_API *PFN_glTexSubImage2D)(GLenum,GLint,GLint,GLint,GLsizei,GLsizei,GLenum,GLenum,const void*);
extern PFN_glTexSubImage2D vxgl_glTexSubImage2D;
#define glTexSubImage2D vxgl_glTexSubImage2D
typedef void (VXGL_API *PFN_glRenderbufferStorageMultisample)(GLenum,GLsizei,GLenum,GLsizei,GLsizei);
extern PFN_glRenderbufferStorageMultisample vxgl_glRenderbufferStorageMultisample;
#define glRenderbufferStorageMultisample vxgl_glRenderbufferStorageMultisample
typedef void (VXGL_API *PFN_glBlitFramebuffer)(GLint,GLint,GLint,GLint,GLint,GLint,GLint,GLint,GLbitfield,GLenum);
extern PFN_glBlitFramebuffer vxgl_glBlitFramebuffer;
#define glBlitFramebuffer vxgl_glBlitFramebuffer
typedef void (VXGL_API *PFN_glVertexAttrib4f)(GLuint,GLfloat,GLfloat,GLfloat,GLfloat);
extern PFN_glVertexAttrib4f vxgl_glVertexAttrib4f;
#define glVertexAttrib4f vxgl_glVertexAttrib4f
typedef void (VXGL_API *PFN_glDisableVertexAttribArray)(GLuint);
extern PFN_glDisableVertexAttribArray vxgl_glDisableVertexAttribArray;
#define glDisableVertexAttribArray vxgl_glDisableVertexAttribArray
typedef void (VXGL_API *PFN_glUniform3fv)(GLint,GLsizei,const GLfloat*);
extern PFN_glUniform3fv vxgl_glUniform3fv;
#define glUniform3fv vxgl_glUniform3fv
typedef void (VXGL_API *PFN_glUniform4fv)(GLint,GLsizei,const GLfloat*);
extern PFN_glUniform4fv vxgl_glUniform4fv;
#define glUniform4fv vxgl_glUniform4fv
typedef void (VXGL_API *PFN_glUniform1fv)(GLint,GLsizei,const GLfloat*);
extern PFN_glUniform1fv vxgl_glUniform1fv;
#define glUniform1fv vxgl_glUniform1fv
typedef void (VXGL_API *PFN_glDeleteRenderbuffers)(GLsizei,const GLuint*);
extern PFN_glDeleteRenderbuffers vxgl_glDeleteRenderbuffers;
#define glDeleteRenderbuffers vxgl_glDeleteRenderbuffers
typedef void (VXGL_API *PFN_glDeleteBuffers)(GLsizei,const GLuint*);
extern PFN_glDeleteBuffers vxgl_glDeleteBuffers;
#define glDeleteBuffers vxgl_glDeleteBuffers
typedef void (VXGL_API *PFN_glDeleteVertexArrays)(GLsizei,const GLuint*);
extern PFN_glDeleteVertexArrays vxgl_glDeleteVertexArrays;
#define glDeleteVertexArrays vxgl_glDeleteVertexArrays
typedef void (VXGL_API *PFN_glDeleteProgram)(GLuint);
extern PFN_glDeleteProgram vxgl_glDeleteProgram;
#define glDeleteProgram vxgl_glDeleteProgram
typedef void (VXGL_API *PFN_glCullFace)(GLenum);
extern PFN_glCullFace vxgl_glCullFace;
#define glCullFace vxgl_glCullFace
typedef void (VXGL_API *PFN_glLineWidth)(GLfloat);
extern PFN_glLineWidth vxgl_glLineWidth;
#define glLineWidth vxgl_glLineWidth
typedef void (VXGL_API *PFN_glColorMask)(GLboolean,GLboolean,GLboolean,GLboolean);
extern PFN_glColorMask vxgl_glColorMask;
#define glColorMask vxgl_glColorMask
typedef void (VXGL_API *PFN_glScissor)(GLint,GLint,GLsizei,GLsizei);
extern PFN_glScissor vxgl_glScissor;
#define glScissor vxgl_glScissor
/** Wczytuje funkcje GL; zwraca false, gdy którejś brakuje. */
bool vxglLoad(void* (*getProc)(const char*));
