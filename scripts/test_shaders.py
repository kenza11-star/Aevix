import ctypes as ct
from pathlib import Path
import re
import sys

egl = ct.CDLL("libEGL.so.1")
def e(name, result, *args):
    method = getattr(egl, name)
    method.argtypes = args
    method.restype = result
    return method

pointer = ct.c_void_p
integer = ct.c_int
unsigned = ct.c_uint
floating = ct.c_float
get_proc = e("eglGetProcAddress", pointer, ct.c_char_p)
platform_display = ct.CFUNCTYPE(pointer, unsigned, pointer, pointer)(get_proc(b"eglGetPlatformDisplayEXT"))
display = platform_display(0x31DD, None, None)
assert display
assert e("eglInitialize", unsigned, pointer, pointer, pointer)(display, None, None)
assert e("eglBindAPI", unsigned, unsigned)(0x30A0)
attrs = (integer * 11)(0x3033, 1, 0x3040, 64, 0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3038)
config, count = pointer(), integer()
assert e("eglChooseConfig", unsigned, pointer, pointer, pointer, integer, pointer)(display, attrs, ct.byref(config), 1, ct.byref(count))
assert count.value == 1
context = e("eglCreateContext", pointer, pointer, pointer, pointer, pointer)(display, config, None, (integer * 3)(0x3098, 3, 0x3038))
assert context
surface = e("eglCreatePbufferSurface", pointer, pointer, pointer, pointer)(display, config, (integer * 5)(0x3057, 32, 0x3056, 24, 0x3038))
assert surface
assert e("eglMakeCurrent", unsigned, pointer, pointer, pointer, pointer)(display, surface, surface, context)

def gl(name, result, *args):
    return ct.CFUNCTYPE(result, *args)(get_proc(name.encode()))

source = (Path(__file__).resolve().parents[1] / "app/src/main/cpp/shaders.hpp").read_text()
create_shader = gl("glCreateShader", unsigned, unsigned)
shader_source = gl("glShaderSource", None, unsigned, integer, pointer, pointer)
compile_shader = gl("glCompileShader", None, unsigned)
shader_iv = gl("glGetShaderiv", None, unsigned, unsigned, pointer)
shader_log = gl("glGetShaderInfoLog", None, unsigned, integer, pointer, pointer)
compiled = {}
for name, text in re.findall(r'const char\* (\w+) = R"glsl\((.*?)\)glsl"', source, re.S):
    shader = create_shader(0x8B31 if name == "vertex" else 0x8B30)
    shader_source(shader, 1, (ct.c_char_p * 1)(text.encode()), None)
    compile_shader(shader)
    success = integer()
    shader_iv(shader, 0x8B81, ct.byref(success))
    if not success.value:
        buf = ct.create_string_buffer(2048)
        shader_log(shader, 2048, None, buf)
        sys.exit(f"{name}: {buf.value.decode()}")
    compiled[name] = shader

new_program = gl("glCreateProgram", unsigned)
attach_shader = gl("glAttachShader", None, unsigned, unsigned)
link_program = gl("glLinkProgram", None, unsigned)
program_iv = gl("glGetProgramiv", None, unsigned, unsigned, pointer)
program_log = gl("glGetProgramInfoLog", None, unsigned, integer, pointer, pointer)
programs = {}
for name, fragment in compiled.items():
    if name == "vertex":
        continue
    program = new_program()
    attach_shader(program, compiled["vertex"])
    attach_shader(program, fragment)
    link_program(program)
    success = integer()
    program_iv(program, 0x8B82, ct.byref(success))
    if not success.value:
        buf = ct.create_string_buffer(2048)
        program_log(program, 2048, None, buf)
        sys.exit(f"{name}: {buf.value.decode()}")
    programs[name] = program
print(f"Compiled and linked {len(programs)} GLES3 shader programs through Mesa EGL")

use = gl("glUseProgram", None, unsigned)
location = gl("glGetUniformLocation", integer, unsigned, ct.c_char_p)
uniform1f = gl("glUniform1f", None, integer, floating)
uniform2f = gl("glUniform2f", None, integer, floating, floating)
uniform3f = gl("glUniform3f", None, integer, floating, floating, floating)
uniform1i = gl("glUniform1i", None, integer, integer)
gen_tex = gl("glGenTextures", None, integer, pointer)
bind_tex = gl("glBindTexture", None, unsigned, unsigned)
tex_param = gl("glTexParameteri", None, unsigned, unsigned, integer)
tex_image = gl("glTexImage2D", None, unsigned, integer, integer, integer, integer, integer, unsigned, unsigned, pointer)
new_fb = gl("glGenFramebuffers", None, integer, pointer)
bind_fb = gl("glBindFramebuffer", None, unsigned, unsigned)
attach_tex = gl("glFramebufferTexture2D", None, unsigned, unsigned, unsigned, unsigned, integer)
fb_status = gl("glCheckFramebufferStatus", unsigned, unsigned)
draw = gl("glDrawArrays", None, unsigned, integer, integer)
read_pixels = gl("glReadPixels", None, integer, integer, integer, integer, unsigned, unsigned, pointer)
get_error = gl("glGetError", unsigned)
get_string = gl("glGetString", ct.c_char_p, unsigned)
gl("glDisable", None, unsigned)(0x0BD0)
gl("glViewport", None, integer, integer, integer, integer)(0, 0, 32, 24)

w, h = 32, 24
pixels = (ct.c_ubyte * (w * h * 4))()
for y in range(h):
    for x in range(w):
        alpha = (0 if x < 4 or y < 3 else 128 if x < 10 else 255)
        red = int((x / (w - 1)) * alpha)
        green = int((y / (h - 1)) * alpha)
        blue = int(((x + y) % 6) / 5 * alpha)
        if y > 12 and x > 23:
            red, green, blue = 0, alpha, 0
        pixels[4*(y*w+x):4*(y*w+x)+4] = (red, green, blue, alpha)

texture_ids = (unsigned * 2)()
gen_tex(2, texture_ids)
for texture_id, data in zip(texture_ids, (pixels, None)):
    bind_tex(0x0DE1, texture_id)
    for k, v in [(0x2801, 0x2601), (0x2800, 0x2601), (0x2802, 0x812F), (0x2803, 0x812F)]:
        tex_param(0x0DE1, k, v)
    tex_image(0x0DE1, 0, 0x8058, w, h, 0, 0x1908, 0x1401, data)
framebuffer = unsigned()
new_fb(1, ct.byref(framebuffer))
bind_fb(0x8D40, framebuffer)
attach_tex(0x8D40, 0x8CE0, 0x0DE1, texture_ids[1], 0)
assert fb_status(0x8D40) == 0x8CD5
bind_tex(0x0DE1, texture_ids[0])
fx = programs["effects"]
use(fx)
def loc(name):
    return location(fx, name.encode())

uniform2f(loc("uOrigin"), 0, 0)
uniform2f(loc("uEdgeX"), 1, 0)
uniform2f(loc("uEdgeY"), 0, 1)
uniform2f(loc("uSize"), w, h)
uniform2f(loc("uAxis"), 1, 0)
uniform1f(loc("uSeconds"), 0.43)
uniform1i(loc("uSource"), 0)
checks = [
    (.1,0,0), (.5,1,0), (30,1,0), (1,0,0), (1,0,0), (.3,0,0), (4,0,0), (.5,.02,0),
    (.65,.3,0), (5,0,0), (.2,.1,0), (.4,0,0), (180,35,.8), (1.2,1,.8), (5,0,0), (6,0,0),
    (12,30,0), (.3,0,0), (20,0,0), (.7,1,0), (8,.65,.35), (8,6,45), (1,1,0), (2,45,.75),
    (3,1,0), (6,1,0), (3,0,0), (3,0,0), (.5,.1,0), (120,.2,.1), (.5,0,.02), (.5,-90,.02),
    (.5,0,0), (2,1,.5), (1,.35,0), (9,7,0), (12,1,0), (12,4,1), (9,6,1), (100,.65,0),
    (.5,.6,0), (12,6,0), (12,0,0), (2,2,1), (6,0,0), (0,.5,0), (.15,0,12), (8,.6,0),
    (8,45,.65), (8,45,1), (5,.5,0), (9,.6,0), (14,.7,0), (0,.95,.6), (0,.95,.6), (4,.35,1),
]
out = (ct.c_ubyte * (w*h*4))()
for opcode, params in enumerate(checks, 1):
    uniform1i(loc("uOp"), opcode)
    uniform3f(loc("uParams"), *params)
    draw(0x0005, 0, 4)
    read_pixels(0, 0, w, h, 0x1908, 0x1401, out)
    assert get_error() == 0, opcode
    assert bytes(pixels) != bytes(out), f"effect {opcode}: unchanged output"
    assert all(max(out[i:i+3]) <= out[i+3] for i in range(0, len(out), 4)), f"effect {opcode}: non-premultiplied pixel"
    first = bytes(out)
    draw(0x0005, 0, 4)
    read_pixels(0, 0, w, h, 0x1908, 0x1401, out)
    assert first == bytes(out), f"effect {opcode}: non-deterministic output"

print(f"Rendered {len(checks)} non-identity, premultiplied, deterministic effect samples through {get_string(0x1F01).decode()}")
