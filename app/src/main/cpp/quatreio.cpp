// Entrée / sortie audio native (Oboe / AAudio) pour Quatre.
//
// Un seul rappel temps réel, celui de la sortie, fait les deux : il lit l'entrée (sans attendre) et
// sort l'audio. Entrée et sortie avancent donc ensemble, au rythme de la carte. Le traitement reste
// en Kotlin : il dépose ses blocs dans un anneau de sortie et reprend ceux de l'anneau d'entrée.
// Rien n'est alloué ni verrouillé dans le rappel.

#include <jni.h>
#include <oboe/Oboe.h>
#include <android/log.h>
#include <atomic>
#include <memory>
#include <thread>
#include <chrono>
#include <cstring>
#include <algorithm>
#include <vector>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "quatreio", __VA_ARGS__)

namespace {

// Anneau stéréo à un écrivain et un lecteur, sans verrou.
class Ring {
public:
    explicit Ring(int frames) : cap(frames), buf(size_t(frames) * 2, 0.f) {}
    int level() const { return int(w.load(std::memory_order_acquire) - r.load(std::memory_order_acquire)); }
    int space() const { return cap - level(); }
    int push(const float* src, int n) {
        n = std::min(n, space());
        int64_t wi = w.load(std::memory_order_relaxed);
        for (int i = 0; i < n; i++) {
            int k = int((wi + i) % cap) * 2;
            buf[k] = src[i * 2]; buf[k + 1] = src[i * 2 + 1];
        }
        w.store(wi + n, std::memory_order_release);
        return n;
    }
    int pop(float* dst, int n) {
        n = std::min(n, level());
        int64_t ri = r.load(std::memory_order_relaxed);
        for (int i = 0; i < n; i++) {
            int k = int((ri + i) % cap) * 2;
            dst[i * 2] = buf[k]; dst[i * 2 + 1] = buf[k + 1];
        }
        r.store(ri + n, std::memory_order_release);
        return n;
    }
    void clear() { r.store(w.load(std::memory_order_acquire), std::memory_order_release); }
private:
    const int cap;
    std::vector<float> buf;
    std::atomic<int64_t> w{0}, r{0};
};

class Duplex : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    std::shared_ptr<oboe::AudioStream> out, in;
    Ring outRing{32768}, inRing{32768};
    std::vector<float> inTmp, inSt;
    int inCh = 0;
    std::atomic<int> target{512};          // réserve visée dans l'anneau de sortie (échantillons)
    std::atomic<int> underruns{0};         // l'anneau de sortie était à sec
    std::atomic<int> inOverflows{0};
    std::atomic<int> maxInBurst{0};
    std::atomic<bool> fed{false};          // Kotlin a commencé à écrire
    std::atomic<bool> lost{false};         // flux perdu (carte débranchée…)
    std::atomic<bool> running{false};
    bool drained = false;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* data, int32_t n) override {
        auto* o = static_cast<float*>(data);
        // entrée : tout ce qui est disponible, sans attendre
        if (in) {
            if (!drained) {
                // au démarrage, on vide ce qui traîne pour partir avec la latence la plus basse
                int64_t guard = 0;
                while (guard++ < 64) {
                    auto res = in->read(inTmp.data(), int32_t(inTmp.size() / std::max(1, inCh)), 0);
                    if (!res || res.value() <= 0) break;
                }
                drained = true;
            } else {
                int want = std::min<int>(int(inTmp.size() / std::max(1, inCh)), n * 2);
                auto res = in->read(inTmp.data(), want, 0);
                if (res && res.value() > 0) {
                    int got = res.value();
                    if (got > maxInBurst.load(std::memory_order_relaxed)) maxInBurst.store(got);
                    for (int i = 0; i < got; i++) {
                        float l = inTmp[size_t(i) * inCh];
                        float r = inCh > 1 ? inTmp[size_t(i) * inCh + 1] : l;
                        inSt[size_t(i) * 2] = l; inSt[size_t(i) * 2 + 1] = r;
                    }
                    int pushed = inRing.push(inSt.data(), got);
                    if (pushed < got) inOverflows++;
                }
            }
        }
        // sortie : ce que Kotlin a préparé ; silence (compté) s'il n'y a pas assez
        int got = outRing.pop(o, n);
        if (got < n) {
            std::memset(o + size_t(got) * 2, 0, sizeof(float) * size_t(n - got) * 2);
            if (fed.load(std::memory_order_relaxed)) underruns++;
        }
        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream*, oboe::Result err) override {
        LOG("flux perdu : %s", oboe::convertToText(err));
        lost = true;
    }
};

std::unique_ptr<Duplex> g;

void closeAll() {
    if (!g) return;
    if (g->out) { g->out->stop(); g->out->close(); }
    if (g->in) { g->in->stop(); g->in->close(); }
    g.reset();
}

} // namespace

extern "C" {

// Renvoie le nombre de canaux d'entrée (0 = pas d'entrée), ou -1 si la sortie n'a pas pu s'ouvrir.
JNIEXPORT jint JNICALL
Java_app_quatre_audio_NativeAudio_open(JNIEnv*, jobject, jint sampleRate, jboolean withInput,
                                       jint inputDeviceId, jboolean unprocessed) {
    closeAll();
    g = std::make_unique<Duplex>();
    oboe::AudioStreamBuilder ob;
    ob.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(sampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(g.get())
        ->setErrorCallback(g.get());
    if (ob.openStream(g->out) != oboe::Result::OK || !g->out) { LOG("sortie impossible"); g.reset(); return -1; }
    int burst = std::max(32, int(g->out->getFramesPerBurst()));
    g->out->setBufferSizeInFrames(burst * 2);

    if (withInput) {
        oboe::AudioStreamBuilder ib;
        ib.setDirection(oboe::Direction::Input)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)
            ->setFormatConversionAllowed(true)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setChannelConversionAllowed(true)
            ->setSampleRate(g->out->getSampleRate())
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setInputPreset(unprocessed ? oboe::InputPreset::Unprocessed : oboe::InputPreset::VoiceRecognition)
            ->setBufferCapacityInFrames(burst * 16);
        if (inputDeviceId > 0) ib.setDeviceId(inputDeviceId);
        auto res = ib.openStream(g->in);
        if (res != oboe::Result::OK || !g->in) {
            // certains appareils USB refusent le mode rapide exclusif : second essai en mode ordinaire
            LOG("entrée rapide refusée (%s), essai en mode partagé", oboe::convertToText(res));
            g->in.reset();
            ib.setSharingMode(oboe::SharingMode::Shared)->setPerformanceMode(oboe::PerformanceMode::None);
            res = ib.openStream(g->in);
        }
        if (res != oboe::Result::OK || !g->in) {
            LOG("entrée impossible : sortie seule");
            g->in.reset();
        }
    }
    if (g->in) {
        g->inCh = std::max(1, int(g->in->getChannelCount()));
        int cap = std::max(burst * 16, 8192);
        g->inTmp.assign(size_t(cap) * g->inCh, 0.f);
        g->inSt.assign(size_t(cap) * 2, 0.f);
    }
    g->target = burst * 2;
    LOG("ouvert : %d Hz, rafale %d, entrée %d can. (périph. %d), sortie exclusive=%d",
        g->out->getSampleRate(), burst, g->inCh, g->in ? g->in->getDeviceId() : -1,
        g->out->getSharingMode() == oboe::SharingMode::Exclusive);
    return g->in ? g->inCh : 0;
}

JNIEXPORT jboolean JNICALL
Java_app_quatre_audio_NativeAudio_start(JNIEnv*, jobject) {
    if (!g) return JNI_FALSE;
    g->outRing.clear(); g->inRing.clear();
    g->fed = false; g->drained = false;
    if (g->in && g->in->requestStart() != oboe::Result::OK) { LOG("entrée : démarrage refusé"); }
    if (g->out->requestStart() != oboe::Result::OK) return JNI_FALSE;
    g->running = true;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_app_quatre_audio_NativeAudio_pause(JNIEnv*, jobject) {
    if (!g || !g->running) return;
    g->out->requestStop();
    if (g->in) g->in->requestStop();
    g->running = false;
}

JNIEXPORT void JNICALL
Java_app_quatre_audio_NativeAudio_close(JNIEnv*, jobject) { closeAll(); }

// Écrit n échantillons stéréo ; attend que la réserve de sortie ait la place. -1 = flux perdu.
JNIEXPORT jint JNICALL
Java_app_quatre_audio_NativeAudio_write(JNIEnv* env, jobject, jfloatArray arr, jint n) {
    if (!g) return -1;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(300);
    while (g->outRing.level() + n > std::max(int(g->target), int(n))) {
        if (g->lost) return -1;
        if (std::chrono::steady_clock::now() > deadline) break;
        std::this_thread::sleep_for(std::chrono::microseconds(500));
    }
    if (g->lost) return -1;
    float* p = env->GetFloatArrayElements(arr, nullptr);
    int pushed = g->outRing.push(p, n);
    env->ReleaseFloatArrayElements(arr, p, JNI_ABORT);
    g->fed = true;
    return pushed;
}

// Lit jusqu'à max échantillons stéréo d'entrée déjà arrivés (sans attendre).
JNIEXPORT jint JNICALL
Java_app_quatre_audio_NativeAudio_read(JNIEnv* env, jobject, jfloatArray arr, jint max) {
    if (!g || !g->in) return 0;
    jsize len = env->GetArrayLength(arr) / 2;
    int n = std::min<int>(max, len);
    float* p = env->GetFloatArrayElements(arr, nullptr);
    int got = g->inRing.pop(p, n);
    env->ReleaseFloatArrayElements(arr, p, 0);
    return got;
}

JNIEXPORT void JNICALL
Java_app_quatre_audio_NativeAudio_setTarget(JNIEnv*, jobject, jint frames) { if (g) g->target = frames; }

// 0 sampleRate, 1 rafale, 2 sous-alimentations, 3 débordements d'entrée, 4 plus gros paquet d'entrée,
// 5 id du périphérique d'entrée, 6 sortie exclusive (1/0), 7 id du périphérique de sortie
JNIEXPORT jint JNICALL
Java_app_quatre_audio_NativeAudio_info(JNIEnv*, jobject, jint what) {
    if (!g || !g->out) return 0;
    switch (what) {
        case 0: return g->out->getSampleRate();
        case 1: return g->out->getFramesPerBurst();
        case 2: return g->underruns.load();
        case 3: return g->inOverflows.load();
        case 4: return g->maxInBurst.load();
        case 5: return g->in ? g->in->getDeviceId() : -1;
        case 6: return g->out->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
        case 7: return g->out->getDeviceId();
        default: return 0;
    }
}

} // extern "C"
