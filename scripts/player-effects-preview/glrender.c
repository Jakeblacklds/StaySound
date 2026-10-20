// Offscreen fragment-shader renderer: compiles a GLSL ES 3.00 fragment shader as desktop
// GLSL 4.10 and writes the frame as PPM. Usage: glrender frag.glsl uniforms.txt W H out.ppm
#define GL_SILENCE_DEPRECATION
#include <OpenGL/OpenGL.h>
#include <OpenGL/gl3.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char *slurp(const char *path) {
  FILE *f = fopen(path, "rb"); if (!f) { perror(path); exit(2); }
  fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET);
  char *b = malloc(n + 1); fread(b, 1, n, f); b[n] = 0; fclose(f); return b;
}
static GLuint compile(GLenum type, const char *src) {
  GLuint s = glCreateShader(type); glShaderSource(s, 1, &src, NULL); glCompileShader(s);
  GLint ok; glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
  if (!ok) { char log[8192]; glGetShaderInfoLog(s, 8192, NULL, log); fprintf(stderr, "COMPILE ERROR:\n%s\n", log); exit(3); }
  return s;
}
int main(int argc, char **argv) {
  if (argc < 6) return 1;
  int W = atoi(argv[3]), H = atoi(argv[4]);
  CGLPixelFormatAttribute attrs[] = { kCGLPFAOpenGLProfile, (CGLPixelFormatAttribute)kCGLOGLPVersion_GL4_Core, kCGLPFAColorSize, 24, kCGLPFAAlphaSize, 8, kCGLPFAAccelerated, 0 };
  CGLPixelFormatObj pf; GLint n; if (CGLChoosePixelFormat(attrs, &pf, &n) || !pf) { fprintf(stderr, "no pixel format\n"); return 4; }
  CGLContextObj ctx; if (CGLCreateContext(pf, NULL, &ctx)) { fprintf(stderr, "no context\n"); return 4; }
  CGLSetCurrentContext(ctx);
  GLuint fbo, tex; glGenFramebuffers(1, &fbo); glBindFramebuffer(GL_FRAMEBUFFER, fbo);
  glGenTextures(1, &tex); glBindTexture(GL_TEXTURE_2D, tex);
  glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, W, H, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
  glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
  glViewport(0, 0, W, H);

  char *frag = slurp(argv[1]);
  // Swap the ES header for a desktop one; the body is the shipping source.
  char *body = strstr(frag, "\n"); const char *head = "#version 410 core\n";
  char *src = malloc(strlen(body) + 64); strcpy(src, head); strcat(src, body + 1);
  const char *vs = "#version 410 core\nconst vec2 P[3] = vec2[3](vec2(-1.,-1.), vec2(3.,-1.), vec2(-1.,3.));\nvoid main(){ gl_Position = vec4(P[gl_VertexID], 0., 1.); }\n";
  GLuint prog = glCreateProgram(); glAttachShader(prog, compile(GL_VERTEX_SHADER, vs)); glAttachShader(prog, compile(GL_FRAGMENT_SHADER, src));
  glLinkProgram(prog); GLint ok; glGetProgramiv(prog, GL_LINK_STATUS, &ok);
  if (!ok) { char log[4096]; glGetProgramInfoLog(prog, 4096, NULL, log); fprintf(stderr, "LINK ERROR:\n%s\n", log); return 3; }
  glUseProgram(prog);
  GLuint vao; glGenVertexArrays(1, &vao); glBindVertexArray(vao);

  FILE *u = fopen(argv[2], "r"); char name[128], kind[8]; int unit = 0;
  while (fscanf(u, "%127s %7s", name, kind) == 2) {
    GLint loc = glGetUniformLocation(prog, name);
    if (kind[0] == 't') {
      char path[1024]; int tw, th; fscanf(u, "%1023s %d %d", path, &tw, &th);
      FILE *tf = fopen(path, "rb"); unsigned char *px = malloc(tw * th * 4); fread(px, 1, tw * th * 4, tf); fclose(tf);
      GLuint t; glGenTextures(1, &t); glActiveTexture(GL_TEXTURE1 + unit); glBindTexture(GL_TEXTURE_2D, t);
      glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, tw, th, 0, GL_RGBA, GL_UNSIGNED_BYTE, px);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
      glUniform1i(loc, 1 + unit); unit++; continue;
    }
    int count; fscanf(u, "%d", &count); float v[256]; for (int i = 0; i < count; i++) fscanf(u, "%f", &v[i]);
    if (loc < 0) { fprintf(stderr, "warn: uniform %s unused\n", name); continue; }
    if (kind[0] == 'a') glUniform1fv(loc, count, v);
    else if (count == 1) glUniform1f(loc, v[0]); else if (count == 2) glUniform2f(loc, v[0], v[1]);
    else if (count == 3) glUniform3f(loc, v[0], v[1], v[2]); else glUniform4f(loc, v[0], v[1], v[2], v[3]);
  }
  fclose(u);
  glClearColor(0, 0, 0, 0); glClear(GL_COLOR_BUFFER_BIT);
  glDrawArrays(GL_TRIANGLES, 0, 3); glFinish();
  unsigned char *out = malloc(W * H * 4); glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, out);
  FILE *o = fopen(argv[5], "wb"); fwrite(out, 1, W * H * 4, o); fclose(o);
  return 0;
}
