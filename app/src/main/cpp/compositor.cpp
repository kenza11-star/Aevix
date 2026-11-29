#include "shaders.hpp"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/bitmap.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

namespace {
constexpr int kMaxSide = 4096;
constexpr int64_t kMaxPixels = 8'847'360;
constexpr int kMaxLayers = 128;
constexpr int kMaxEffects = 12;
constexpr int kLastOpcode = 56;
constexpr size_t kImageCacheBytes = 48 * 1024 * 1024;

void require(bool condition, const char* message) {
    if (!condition) throw std::invalid_argument(message);
}

[[noreturn]] void eglError(const char* operation) {
    throw std::runtime_error(std::string(operation) + " failed (EGL error " +
                             std::to_string(eglGetError()) + ")");
}

void checkGl(const char* operation) {
    const GLenum error = glGetError();
    if (error != GL_NO_ERROR) {
        throw std::runtime_error(std::string(operation) + " failed (GLES error " +
                                 std::to_string(error) + ")");
    }
}

void validateSize(int width, int height) {
    require(width > 0 && height > 0 && width <= kMaxSide && height <= kMaxSide &&
            static_cast<int64_t>(width) * height <= kMaxPixels, "Unsupported renderer dimensions");
}

class EglDisplay {
public:
    EglDisplay() {
        const std::lock_guard lock(mutex_);
        if (owners_ == 0) {
            display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
            if (display_ == EGL_NO_DISPLAY || !eglInitialize(display_, nullptr, nullptr)) {
                eglError("Initialize display");
            }
        }
        ++owners_;
    }

    ~EglDisplay() {
        const std::lock_guard lock(mutex_);
        if (--owners_ == 0) {
            eglTerminate(display_);
            display_ = EGL_NO_DISPLAY;
        }
    }

    EglDisplay(const EglDisplay&) = delete;
    EglDisplay& operator=(const EglDisplay&) = delete;
    EGLDisplay get() const { return display_; }

private:
    inline static std::mutex mutex_;
    inline static EGLDisplay display_ = EGL_NO_DISPLAY;
    inline static int owners_ = 0;
};

class EglContext {
public:
    EglContext(JNIEnv* env, jobject surface, bool encoder) : window_(nullptr, ANativeWindow_release) {
        require(!encoder || surface != nullptr, "Encoder output requires a Surface");
        if (surface) {
            window_.reset(ANativeWindow_fromSurface(env, surface));
            if (!window_) throw std::runtime_error("Could not acquire output Surface");
        }
        try {
            initialize(encoder);
        } catch (...) {
            release();
            throw;
        }
    }

    ~EglContext() { release(); }

    void activate() const {
        if (eglGetCurrentContext() != context_ &&
            !eglMakeCurrent(display_.get(), surface_, surface_, context_)) {
            eglError("Activate renderer context");
        }
    }

    bool tryActivate() const {
        return eglGetCurrentContext() == context_ ||
               eglMakeCurrent(display_.get(), surface_, surface_, context_);
    }

    bool hasWindow() const { return window_ != nullptr; }

    std::array<int, 2> windowSize() const {
        EGLint width = 0;
        EGLint height = 0;
        if (!eglQuerySurface(display_.get(), surface_, EGL_WIDTH, &width) ||
            !eglQuerySurface(display_.get(), surface_, EGL_HEIGHT, &height)) {
            eglError("Query output surface size");
        }
        return {width, height};
    }

    void swap(bool encoder, int64_t timestamp) const {
        if (encoder && !presentationTime_(display_.get(), surface_, timestamp)) {
            eglError("Set encoder frame timestamp");
        }
        if (!eglSwapBuffers(display_.get(), surface_)) eglError("Present renderer frame");
    }

private:
    void initialize(bool encoder) {
        if (!eglBindAPI(EGL_OPENGL_ES_API)) eglError("Select OpenGL ES");
        const EGLint attributes[] = {
            EGL_SURFACE_TYPE, window_ ? EGL_WINDOW_BIT : EGL_PBUFFER_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
            EGL_NONE, EGL_NONE, EGL_NONE,
        };
        auto recordable = std::to_array(attributes);
        if (encoder) {
            recordable[10] = EGL_RECORDABLE_ANDROID;
            recordable[11] = EGL_TRUE;
        }
        EGLConfig config = nullptr;
        EGLint count = 0;
        if (!eglChooseConfig(display_.get(), recordable.data(), &config, 1, &count) || count == 0) {
            eglError(encoder ? "Select a recordable GLES3 configuration" : "Select a GLES3 configuration");
        }

        const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context_ = eglCreateContext(display_.get(), config, EGL_NO_CONTEXT, contextAttributes);
        if (context_ == EGL_NO_CONTEXT) eglError("Create GLES3 context");

        if (window_) {
            EGLint format = 0;
            if (!eglGetConfigAttrib(display_.get(), config, EGL_NATIVE_VISUAL_ID, &format)) {
                eglError("Query Surface pixel format");
            }
            if (!encoder && ANativeWindow_setBuffersGeometry(window_.get(), 0, 0, format) != 0) {
                throw std::runtime_error("Could not configure preview Surface buffers");
            }
            surface_ = eglCreateWindowSurface(display_.get(), config, window_.get(), nullptr);
        } else {
            const EGLint pbuffer[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
            surface_ = eglCreatePbufferSurface(display_.get(), config, pbuffer);
        }
        if (surface_ == EGL_NO_SURFACE) eglError("Create output surface");
        activate();
        if (encoder) {
            presentationTime_ = reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(
                eglGetProcAddress("eglPresentationTimeANDROID"));
            if (!presentationTime_) throw std::runtime_error("Encoder presentation timestamps are unavailable");
        }
    }

    void release() {
        if (context_ != EGL_NO_CONTEXT && eglGetCurrentContext() == context_) {
            eglMakeCurrent(display_.get(), EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
        if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_.get(), surface_);
        if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_.get(), context_);
    }

    EglDisplay display_;
    std::unique_ptr<ANativeWindow, decltype(&ANativeWindow_release)> window_;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
    PFNEGLPRESENTATIONTIMEANDROIDPROC presentationTime_ = nullptr;
};

class Texture {
public:
    ~Texture() { if (id_) glDeleteTextures(1, &id_); }
    Texture() = default;
    Texture(const Texture&) = delete;
    Texture& operator=(const Texture&) = delete;

    void bind(GLenum unit = GL_TEXTURE0) const {
        glActiveTexture(unit);
        glBindTexture(GL_TEXTURE_2D, id_);
    }

    void ensure(int width, int height, GLenum format = GL_RGBA8) {
        if (id_ && width == width_ && height == height_ && format == format_) return;
        if (id_) glDeleteTextures(1, &id_);
        glGenTextures(1, &id_);
        bind();
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexStorage2D(GL_TEXTURE_2D, 1, format, width, height);
        checkGl("Allocate GPU texture");
        width_ = width;
        height_ = height;
        format_ = format;
    }

    void abandon() { id_ = 0; }
    GLuint id() const { return id_; }
    int width() const { return width_; }
    int height() const { return height_; }

private:
    GLuint id_ = 0;
    int width_ = 0;
    int height_ = 0;
    GLenum format_ = GL_RGBA8;
};

class Target {
public:
    ~Target() { if (id_) glDeleteFramebuffers(1, &id_); }
    Target() = default;
    Target(const Target&) = delete;
    Target& operator=(const Target&) = delete;

    void ensure(int width, int height, GLenum format = GL_RGBA8) {
        if (id_ && width == color.width() && height == color.height()) return;
        color.ensure(width, height, format);
        if (!id_) glGenFramebuffers(1, &id_);
        glBindFramebuffer(GL_FRAMEBUFFER, id_);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color.id(), 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            glDeleteFramebuffers(1, &id_);
            id_ = 0;
            throw std::runtime_error("GPU framebuffer format is unavailable");
        }
    }

    void bind() const {
        glBindFramebuffer(GL_FRAMEBUFFER, id_);
        glViewport(0, 0, color.width(), color.height());
    }

    void abandon() { id_ = 0; color.abandon(); }
    GLuint id() const { return id_; }
    Texture color;

private:
    GLuint id_ = 0;
};

struct Geometry {
    float x;
    float y;
    float xx;
    float xy;
    float yx;
    float yy;
    float opacity;
    float blend;
    float clip;
};

constexpr Geometry kCanvas = {0, 0, 1, 0, 0, 1, 1, 0, -1};

GLuint compile(GLenum type, const char* code) {
    const GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &code, nullptr);
    glCompileShader(shader);
    GLint compiled = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (compiled == GL_TRUE) return shader;

    GLint length = 0;
    glGetShaderiv(shader, GL_INFO_LOG_LENGTH, &length);
    std::string info(std::max(length, 1), '\0');
    glGetShaderInfoLog(shader, length, nullptr, info.data());
    glDeleteShader(shader);
    throw std::runtime_error("Shader compilation failed: " + info);
}

struct Shader {
    explicit Shader(GLenum type, const char* code) : id(compile(type, code)) {}
    ~Shader() { glDeleteShader(id); }
    Shader(const Shader&) = delete;
    Shader& operator=(const Shader&) = delete;
    GLuint id;
};

class Program {
public:
    ~Program() { if (id_) glDeleteProgram(id_); }
    Program() = default;
    Program(const Program&) = delete;
    Program& operator=(const Program&) = delete;

    void initialize(const Shader& vertex, const char* fragmentCode) {
        const Shader fragment(GL_FRAGMENT_SHADER, fragmentCode);
        if (id_) glDeleteProgram(id_);
        id_ = glCreateProgram();
        glAttachShader(id_, vertex.id);
        glAttachShader(id_, fragment.id);
        glLinkProgram(id_);
        GLint linked = GL_FALSE;
        glGetProgramiv(id_, GL_LINK_STATUS, &linked);
        if (linked != GL_TRUE) {
            GLint length = 0;
            glGetProgramiv(id_, GL_INFO_LOG_LENGTH, &length);
            std::string info(std::max(length, 1), '\0');
            glGetProgramInfoLog(id_, length, nullptr, info.data());
            throw std::runtime_error("Shader linking failed: " + info);
        }
        origin_ = uniform("uOrigin");
        edgeX_ = uniform("uEdgeX");
        edgeY_ = uniform("uEdgeY");
        window_ = uniform("uWindow");
        glUseProgram(id_);
        glUniform1i(uniform("uSource"), 0);
        glUniform1i(uniform("uCoverage"), 1);
        glUniform1i(uniform("uBackdrop"), 2);
    }

    void use(const Geometry& geometry, bool window = false) const {
        glUseProgram(id_);
        glUniform2f(origin_, geometry.x, geometry.y);
        glUniform2f(edgeX_, geometry.xx, geometry.xy);
        glUniform2f(edgeY_, geometry.yx, geometry.yy);
        glUniform1i(window_, window);
    }

    void abandon() { id_ = 0; }
    GLint uniform(const char* name) const { return glGetUniformLocation(id_, name); }

private:
    GLuint id_ = 0;
    GLint origin_ = -1;
    GLint edgeX_ = -1;
    GLint edgeY_ = -1;
    GLint window_ = -1;
};

void drawQuad() { glDrawArrays(GL_TRIANGLE_STRIP, 0, 4); }

struct ClipUniforms {
    GLint origin;
    GLint inverseX;
    GLint inverseY;
    GLint opacity;
};

struct CompositeUniforms {
    GLint canvas;
    GLint opacity;
    GLint clipped;
    GLint blend;
};

struct EffectUniforms {
    GLint size;
    GLint axis;
    GLint params;
    GLint seconds;
    GLint opcode;
};

class BitmapPixels {
public:
    BitmapPixels(JNIEnv* env, jobject bitmap) : env_(env), bitmap_(bitmap) {
        if (AndroidBitmap_lockPixels(env_, bitmap_, &pixels_) != ANDROID_BITMAP_RESULT_SUCCESS) {
            throw std::runtime_error("Could not lock bitmap pixels");
        }
    }
    ~BitmapPixels() { AndroidBitmap_unlockPixels(env_, bitmap_); }
    BitmapPixels(const BitmapPixels&) = delete;
    BitmapPixels& operator=(const BitmapPixels&) = delete;
    void* get() const { return pixels_; }

private:
    JNIEnv* env_;
    jobject bitmap_;
    void* pixels_ = nullptr;
};

class BitmapReference {
public:
    BitmapReference(JNIEnv* env, jobjectArray array, int index)
        : env_(env), value_(env->GetObjectArrayElement(array, index)) {}
    ~BitmapReference() { if (value_) env_->DeleteLocalRef(value_); }
    BitmapReference(const BitmapReference&) = delete;
    BitmapReference& operator=(const BitmapReference&) = delete;
    jobject get() const { return value_; }

private:
    JNIEnv* env_;
    jobject value_;
};

AndroidBitmapInfo bitmapInfo(JNIEnv* env, jobject bitmap) {
    AndroidBitmapInfo info{};
    require(bitmap && AndroidBitmap_getInfo(env, bitmap, &info) == ANDROID_BITMAP_RESULT_SUCCESS,
            "Could not access source or output bitmap");
    validateSize(static_cast<int>(info.width), static_cast<int>(info.height));
    require(info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 &&
            info.stride % 4 == 0 && info.stride >= info.width * 4,
            "Renderer bitmaps must use software ARGB_8888 pixels");
    require((info.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) != ANDROID_BITMAP_FLAGS_ALPHA_UNPREMUL,
            "Renderer bitmaps must use premultiplied alpha");
    return info;
}

struct CachedImage {
    Texture texture;
    size_t bytes = 0;
    uint64_t used = 0;
};

struct Frame {
    jint background;
    float seconds;
    int64_t timestamp;
    JNIEnv* env;
    jobjectArray images;
    std::vector<jlong> tokens;
    std::vector<Geometry> geometry;
    std::vector<jint> offsets;
    std::vector<jfloat> effects;
    std::array<jfloat, 4> view;
    jobject output;
};

class Renderer {
public:
    Renderer(JNIEnv* env, int width, int height, jobject surface, bool encoder)
        : egl_(env, surface, encoder), width_(width), height_(height), encoder_(encoder) {
        GLint maxTexture = 0;
        glGetIntegerv(GL_MAX_TEXTURE_SIZE, &maxTexture);
        maxTexture_ = maxTexture;
        require(width <= maxTexture_ && height <= maxTexture_, "Canvas exceeds GPU texture limits");

        scene_.ensure(width_, height_);
        const Shader vertex(GL_VERTEX_SHADER, shaders::vertex);
        composite_.initialize(vertex, shaders::composite);
        coverage_.initialize(vertex, shaders::coverage);
        present_.initialize(vertex, shaders::present);
        clipUniforms_ = {coverage_.uniform("uMaskOrigin"), coverage_.uniform("uMaskInverseX"),
                         coverage_.uniform("uMaskInverseY"), coverage_.uniform("uOpacity")};
        compositeUniforms_ = {composite_.uniform("uCanvas"), composite_.uniform("uOpacity"),
                              composite_.uniform("uClipped"), composite_.uniform("uBlend")};
        matte_ = present_.uniform("uMatte");
        glDisable(GL_DITHER);
        checkGl("Initialize GLES compositor");
    }

    ~Renderer() {
        if (egl_.tryActivate()) return;
        // The EGL context owns any GL objects still present after surface/context loss.
        scene_.abandon();
        backdrop_.abandon();
        mask_.abandon();
        for (auto& target : work_) target.abandon();
        temporary_.abandon();
        for (auto& [token, image] : cache_) image->texture.abandon();
        composite_.abandon();
        coverage_.abandon();
        present_.abandon();
        effects_.abandon();
    }

    void render(const Frame& frame) {
        egl_.activate();
        if (!frame.effects.empty() && !effectsReady_) {
            const Shader vertex(GL_VERTEX_SHADER, shaders::vertex);
            effects_.initialize(vertex, shaders::effects);
            effectUniforms_ = {effects_.uniform("uSize"), effects_.uniform("uAxis"), effects_.uniform("uParams"),
                               effects_.uniform("uSeconds"), effects_.uniform("uOp")};
            checkGl("Initialize GLES effects");
            effectsReady_ = true;
        }

        const auto argb = static_cast<uint32_t>(frame.background);
        const auto component = [argb](unsigned int bit) { return static_cast<float>((argb >> bit) & 255) / 255.0f; };
        const float alpha = component(24);
        scene_.bind();
        glDisable(GL_BLEND);
        glClearColor(component(16) * alpha, component(8) * alpha, component(0) * alpha, alpha);
        glClear(GL_COLOR_BUFFER_BIT);

        int preparedClip = -1;
        for (size_t i = 0; i < frame.geometry.size(); ++i) {
            const Geometry& geometry = frame.geometry[i];
            if (geometry.opacity <= 0.0f) continue;
            const int clip = static_cast<int>(geometry.clip);
            if (clip >= 0 && clip != preparedClip) {
                prepareCoverage(frame, clip);
                preparedClip = clip;
            }
            const Texture& image = prepareImage(frame, i);
            compositeLayer(image, geometry);
        }

        checkGl("Composite renderer frame");
        if (frame.output) readback(frame.env, frame.output);
        if (egl_.hasWindow()) show(frame);
    }

private:
    void upload(JNIEnv* env, jobject image, const AndroidBitmapInfo& info, Texture& to) {
        require(info.width <= static_cast<uint32_t>(maxTexture_) &&
                info.height <= static_cast<uint32_t>(maxTexture_), "Image exceeds GPU texture limits");
        to.ensure(static_cast<int>(info.width), static_cast<int>(info.height));

        const BitmapPixels pixels(env, image);
        to.bind();
        glPixelStorei(GL_UNPACK_ROW_LENGTH, static_cast<GLint>(info.stride / 4));
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, to.width(), to.height(), GL_RGBA, GL_UNSIGNED_BYTE, pixels.get());
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        checkGl("Upload renderer bitmap");
    }

    void makeCacheSpace(size_t bytes) {
        while (cacheBytes_ + bytes > kImageCacheBytes || cache_.size() >= kMaxLayers) {
            auto oldest = cache_.begin();
            for (auto it = cache_.begin(); it != cache_.end(); ++it) {
                if (it->second->used < oldest->second->used) oldest = it;
            }
            cacheBytes_ -= oldest->second->bytes;
            cache_.erase(oldest);
        }
    }

    const Texture& sourceImage(const Frame& frame, size_t index) {
        const jlong token = frame.tokens[index];
        if (token != 0) {
            const auto existing = cache_.find(token);
            if (existing != cache_.end()) {
                existing->second->used = ++cacheClock_;
                return existing->second->texture;
            }
        }

        const BitmapReference image(frame.env, frame.images, static_cast<int>(index));
        const auto info = bitmapInfo(frame.env, image.get());
        const size_t bytes = static_cast<size_t>(info.width) * info.height * 4;
        if (token == 0 || bytes > kImageCacheBytes) {
            upload(frame.env, image.get(), info, temporary_);
            return temporary_;
        }

        makeCacheSpace(bytes);
        auto entry = std::make_unique<CachedImage>();
        upload(frame.env, image.get(), info, entry->texture);
        entry->used = ++cacheClock_;
        entry->bytes = bytes;
        const auto inserted = cache_.emplace(token, std::move(entry));
        cacheBytes_ += bytes;
        return inserted.first->second->texture;
    }

    const Texture& prepareImage(const Frame& frame, size_t index) {
        const Texture* image = &sourceImage(frame, index);
        const int start = frame.offsets[index];
        const int end = frame.offsets[index + 1];
        if (start == end) return *image;

        glDisable(GL_BLEND);
        int slot = 0;
        for (int entry = start; entry < end; ++entry) {
            const float* values = &frame.effects[entry * 4];
            const int opcode = static_cast<int>(values[0]);
            const int passes = opcode == 15 || opcode == 16 ? 2 : 1;
            for (int pass = 0; pass < passes; ++pass) {
                auto& target = work_[slot];
                target.ensure(image->width(), image->height());
                target.bind();
                effects_.use(kCanvas);
                image->bind();
                glUniform2f(effectUniforms_.size, static_cast<float>(image->width()), static_cast<float>(image->height()));
                glUniform2f(effectUniforms_.axis, pass == 0 ? 1.0f : 0.0f, pass == 1 ? 1.0f : 0.0f);
                glUniform3fv(effectUniforms_.params, 1, values + 1);
                glUniform1f(effectUniforms_.seconds, frame.seconds);
                glUniform1i(effectUniforms_.opcode, opcode);
                drawQuad();
                image = &target.color;
                slot = 1 - slot;
            }
        }
        return *image;
    }

    void prepareCoverage(const Frame& frame, int clip) {
        mask_.ensure(width_, height_, GL_R8);
        mask_.bind();
        glDisable(GL_BLEND);
        glClearColor(1, 1, 1, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        for (int index = clip; index >= 0; index = static_cast<int>(frame.geometry[index].clip)) {
            const Geometry& geometry = frame.geometry[index];
            const float determinant = geometry.xx * geometry.yy - geometry.yx * geometry.xy;
            if (std::abs(determinant) < 1e-12f || geometry.opacity <= 0.0f) {
                mask_.bind();
                glClearColor(0, 0, 0, 0);
                glClear(GL_COLOR_BUFFER_BIT);
                return;
            }
            const Texture& image = prepareImage(frame, index);
            mask_.bind();
            glEnable(GL_BLEND);
            glBlendFunc(GL_ZERO, GL_SRC_COLOR);
            coverage_.use(kCanvas);
            image.bind();
            glUniform2f(clipUniforms_.origin, geometry.x, geometry.y);
            glUniform2f(clipUniforms_.inverseX, geometry.yy / determinant, -geometry.yx / determinant);
            glUniform2f(clipUniforms_.inverseY, -geometry.xy / determinant, geometry.xx / determinant);
            glUniform1f(clipUniforms_.opacity, geometry.opacity);
            drawQuad();
        }
        glDisable(GL_BLEND);
    }

    void compositeLayer(const Texture& image, const Geometry& geometry) {
        const int blend = static_cast<int>(geometry.blend);
        if (blend != 0) {
            backdrop_.ensure(width_, height_);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, scene_.id());
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, backdrop_.id());
            glBlitFramebuffer(0, 0, width_, height_, 0, 0, width_, height_, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            glDisable(GL_BLEND);
        } else {
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        }
        scene_.bind();
        composite_.use(geometry);
        image.bind();
        mask_.color.bind(GL_TEXTURE1);
        backdrop_.color.bind(GL_TEXTURE2);
        glUniform2f(compositeUniforms_.canvas, static_cast<float>(width_), static_cast<float>(height_));
        glUniform1f(compositeUniforms_.opacity, geometry.opacity);
        glUniform1i(compositeUniforms_.clipped, geometry.clip >= 0.0f);
        glUniform1i(compositeUniforms_.blend, blend);
        drawQuad();
    }

    void readback(JNIEnv* env, jobject output) {
        const auto info = bitmapInfo(env, output);
        require(info.width == static_cast<uint32_t>(width_) && info.height == static_cast<uint32_t>(height_),
                "Readback bitmap must match canvas dimensions");
        const BitmapPixels pixels(env, output);
        scene_.bind();
        glPixelStorei(GL_PACK_ROW_LENGTH, static_cast<GLint>(info.stride / 4));
        // Canvas FBO coordinates increase downward logically, so the first GL row is the first bitmap row.
        glReadPixels(0, 0, width_, height_, GL_RGBA, GL_UNSIGNED_BYTE, pixels.get());
        glPixelStorei(GL_PACK_ROW_LENGTH, 0);
        checkGl("Read renderer pixels");
    }

    void show(const Frame& frame) {
        const auto [surfaceWidth, surfaceHeight] = egl_.windowSize();
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return;
        const float sw = static_cast<float>(surfaceWidth);
        const float sh = static_cast<float>(surfaceHeight);
        const float fit = std::min(sw / static_cast<float>(width_), sh / static_cast<float>(height_));
        const float normalWidth = static_cast<float>(width_) * fit / sw;
        const float normalHeight = static_cast<float>(height_) * fit / sh;
        const float zoom = encoder_ ? 1.0f : frame.view[0];
        const float drawWidth = normalWidth * zoom;
        const float drawHeight = normalHeight * zoom;
        const float panX = encoder_ ? 0.0f : frame.view[1] * normalWidth;
        const float panY = encoder_ ? 0.0f : frame.view[2] * normalHeight;

        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, surfaceWidth, surfaceHeight);
        glDisable(GL_BLEND);
        glClearColor(encoder_ ? 0.0f : 0.06f, encoder_ ? 0.0f : 0.07f, encoder_ ? 0.0f : 0.08f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        present_.use({(1.0f - drawWidth) * 0.5f + panX, (1.0f - drawHeight) * 0.5f + panY,
                      drawWidth, 0, 0, drawHeight, 1, 0, -1}, true);
        scene_.color.bind();
        glUniform1i(matte_, encoder_ ? 0 : (frame.view[3] > 0.5f ? 1 : 2));
        drawQuad();
        checkGl("Draw output Surface");
        egl_.swap(encoder_, frame.timestamp);
    }

    EglContext egl_;
    int width_;
    int height_;
    bool encoder_;
    GLint maxTexture_ = 0;
    Program composite_;
    Program coverage_;
    Program present_;
    Program effects_;
    ClipUniforms clipUniforms_{};
    CompositeUniforms compositeUniforms_{};
    EffectUniforms effectUniforms_{};
    bool effectsReady_ = false;
    GLint matte_ = -1;
    Target scene_;
    Target backdrop_;
    Target mask_;
    Target work_[2];
    Texture temporary_;
    uint64_t cacheClock_ = 0;
    size_t cacheBytes_ = 0;
    std::unordered_map<jlong, std::unique_ptr<CachedImage>> cache_;
};

void checkGeometry(const std::vector<Geometry>& geometry) {
    const auto layers = static_cast<int>(geometry.size());
    for (const Geometry& layer : geometry) {
        const auto bounded = [](float value) { return std::isfinite(value) && std::abs(value) <= 1'000'000.0f; };
        require(bounded(layer.x) && bounded(layer.y) && bounded(layer.xx) && bounded(layer.xy) &&
                bounded(layer.yx) && bounded(layer.yy) && layer.opacity >= 0.0f && layer.opacity <= 1.0f,
                "Invalid layer transform or opacity");
        require(layer.blend >= 0.0f && layer.blend <= 4.0f && std::floor(layer.blend) == layer.blend,
                "Unknown layer blend mode");
        require(layer.clip >= -1.0f && layer.clip < static_cast<float>(layers) &&
                std::floor(layer.clip) == layer.clip, "Invalid layer clipping index");
    }
    for (int i = 0; i < layers; ++i) {
        int depth = 0;
        for (int clip = static_cast<int>(geometry[i].clip); clip >= 0; clip = static_cast<int>(geometry[clip].clip)) {
            require(clip != i && depth++ < 16, "Invalid or too deeply nested layer alpha clip");
        }
    }
}

Frame readFrame(JNIEnv* env, jint background, jfloat seconds, jlong timestamp,
                jobjectArray images, jlongArray tokens, jfloatArray transforms,
                jintArray offsets, jfloatArray effects, jfloatArray view, jobject output) {
    require(images && tokens && transforms && offsets && effects && view, "Incomplete renderer frame");
    const jsize count = env->GetArrayLength(images);
    const jsize values = env->GetArrayLength(effects);
    constexpr jsize stride = 9;
    require(count <= kMaxLayers && env->GetArrayLength(tokens) == count &&
            env->GetArrayLength(transforms) == count * stride && env->GetArrayLength(offsets) == count + 1 &&
            values <= count * kMaxEffects * 4 && values % 4 == 0 && env->GetArrayLength(view) == 4,
            "Invalid renderer frame array sizes");
    require(std::isfinite(seconds) && seconds >= 0.0f && seconds <= 3600.0f && timestamp >= 0,
            "Invalid renderer timestamp");

    Frame frame{background, seconds, timestamp, env, images,
                std::vector<jlong>(count), std::vector<Geometry>(count), std::vector<jint>(count + 1),
                std::vector<jfloat>(values), {}, output};
    if (count > 0) {
        env->GetLongArrayRegion(tokens, 0, count, frame.tokens.data());
        std::vector<jfloat> geometryValues(count * stride);
        env->GetFloatArrayRegion(transforms, 0, count * stride, geometryValues.data());
        static_assert(sizeof(Geometry) == sizeof(jfloat) * stride);
        std::memcpy(frame.geometry.data(), geometryValues.data(), geometryValues.size() * sizeof(jfloat));
    }
    env->GetIntArrayRegion(offsets, 0, count + 1, frame.offsets.data());
    if (values > 0) env->GetFloatArrayRegion(effects, 0, values, frame.effects.data());
    env->GetFloatArrayRegion(view, 0, 4, frame.view.data());
    if (env->ExceptionCheck()) throw std::runtime_error("Could not read renderer arrays");

    checkGeometry(frame.geometry);
    require(frame.offsets.front() == 0 && frame.offsets.back() == values / 4,
            "Effect offsets must span the complete frame packet");
    for (int i = 0; i < count; ++i) {
        const int start = frame.offsets[i];
        const int end = frame.offsets[i + 1];
        require(start >= 0 && end <= values / 4 && end >= start && end - start <= kMaxEffects,
                "Invalid per-layer effect offsets");
    }
    for (int i = 0; i < values; i += 4) {
        const float opcode = frame.effects[i];
        require(opcode >= 1.0f && opcode <= static_cast<float>(kLastOpcode) && std::floor(opcode) == opcode,
                "Unknown shader opcode");
        for (int param = i + 1; param < i + 4; ++param) {
            require(std::isfinite(frame.effects[param]) && std::abs(frame.effects[param]) <= 100'000.0f,
                    "Invalid shader parameter");
        }
    }
    require(frame.view[0] > 0.0f && frame.view[0] <= 64.0f &&
            std::isfinite(frame.view[1]) && std::abs(frame.view[1]) <= 64.0f &&
            std::isfinite(frame.view[2]) && std::abs(frame.view[2]) <= 64.0f &&
            frame.view[3] >= 0.0f && frame.view[3] <= 1.0f, "Invalid renderer viewport");
    return frame;
}

void raise(JNIEnv* env, const char* type, const std::exception& error) {
    if (env->ExceptionCheck()) return;
    jclass exception = env->FindClass(type);
    if (exception) env->ThrowNew(exception, error.what());
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_aevix_editor_NativeGpu_create(JNIEnv* env, jobject, jint width, jint height, jobject surface, jboolean encoder) {
    try {
        validateSize(width, height);
        return reinterpret_cast<jlong>(new Renderer(env, width, height, surface, encoder));
    } catch (const std::invalid_argument& error) {
        raise(env, "java/lang/IllegalArgumentException", error);
    } catch (const std::exception& error) {
        raise(env, "java/lang/IllegalStateException", error);
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aevix_editor_NativeGpu_draw(JNIEnv* env, jobject, jlong handle, jint background, jfloat seconds,
                                    jlong timestamp, jobjectArray images, jlongArray tokens, jfloatArray geometry,
                                    jintArray offsets, jfloatArray effects, jfloatArray view, jobject output) {
    try {
        require(handle != 0, "Renderer is closed");
        auto* renderer = reinterpret_cast<Renderer*>(handle);
        renderer->render(readFrame(env, background, seconds, timestamp, images, tokens, geometry, offsets, effects, view, output));
    } catch (const std::invalid_argument& error) {
        raise(env, "java/lang/IllegalArgumentException", error);
    } catch (const std::exception& error) {
        raise(env, "java/lang/IllegalStateException", error);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_aevix_editor_NativeGpu_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Renderer*>(handle);
}
