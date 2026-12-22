// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_AUDIO_CAPTURE_H_
#define ZG_SPEECH_AUDIO_CAPTURE_H_

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace zg::speech {

inline constexpr int kAudioSampleRate = 16000;
inline constexpr size_t kAudioChunkSamples = 800;        // 50 ms at 16 kHz (matches WASAPI period)
inline constexpr size_t kPreStartMaxChunks = 20;         // 1.0 s ring buffer (covers max 600 ms hold threshold)

struct AudioDeviceInfo {
  std::string name;
  bool isDefault = false;
};

/**
 * Thread-safe pre-start ring buffer holding up to maxChunks (default 60 x 100 ms = 6 s).
 * Drops oldest chunks when full and drains chronologically.
 */
class PreStartRingBuffer {
 public:
  explicit PreStartRingBuffer(size_t maxChunks = kPreStartMaxChunks)
      : maxChunks_(maxChunks > 0 ? maxChunks : 1) {}

  void push(std::vector<int16_t> chunk);
  std::vector<std::vector<int16_t>> drain();
  void clear();
  size_t size() const;

 private:
  const size_t maxChunks_;
  mutable std::mutex mutex_;
  std::deque<std::vector<int16_t>> chunks_;
};

/** Compute normalized RMS level: clamp(sqrt(sum((s/32768)^2)/n) * 5.0f, 0.0f, 1.0f). */
float computeNormalizedRms(const int16_t *samples, size_t count);

/** Enumerate OS capture (microphone) devices via miniaudio. */
std::vector<AudioDeviceInfo> listCaptureDevices();

/** Decode any WAV file (auto-resampling/downmixing to 16 kHz mono float32) via miniaudio. */
bool decodeWavFileToMono16k(const std::string &path,
                            std::vector<float> &outSamples,
                            std::string &outError);

/**
 * Cross-platform microphone capture using miniaudio (WASAPI / CoreAudio / Pulse / PipeWire / ALSA).
 * Supports immediate pre-warming into a 6-second ring buffer and seamless consumer attachment.
 */
class AudioCapture {
 public:
  using ChunkCallback = std::function<void(const int16_t *samples, size_t count)>;
  using AmplitudeCallback = std::function<void(float rms)>;

  AudioCapture();
  ~AudioCapture();

  AudioCapture(const AudioCapture &) = delete;
  AudioCapture &operator=(const AudioCapture &) = delete;

  /** Start capturing into the pre-start ring buffer immediately. */
  bool startPrewarm(const std::string &deviceName, std::string &outError);

  /** Clear any stale buffered pre-start audio while keeping the device warm. */
  void resetPreStartBuffer();

  /**
   * Attach a live consumer: drains pre-start buffered chunks first in chronological order,
   * then forwards live 50 ms chunks and ~50 ms amplitude callbacks.
   */
  bool attachConsumer(ChunkCallback chunkCb, AmplitudeCallback ampCb);

  /** Detach the current consumer (device keeps running only if stop() is not called). */
  void detachConsumer();

  /**
   * Stop capture and release the audio device completely.
   * When flushFinal is true, stops the audio device first so in-flight callbacks finish,
   * then flushes any remaining buffered tail samples to the consumer before detaching.
   */
  void stop(bool flushFinal = false);

  bool isRunning() const { return running_.load(std::memory_order_acquire); }
  const std::string &activeDeviceName() const { return activeDeviceName_; }

  // Internal hook called by miniaudio data callback.
  void onAudioFrames(const int16_t *frames, size_t frameCount);

 private:
  struct DeviceState;
  std::unique_ptr<DeviceState> state_;

  std::atomic<bool> running_{false};
  std::string activeDeviceName_;

  std::mutex mutex_;
  PreStartRingBuffer ring_{kPreStartMaxChunks};
  std::vector<int16_t> chunkAccum_;
  std::vector<int16_t> ampAccum_;
  bool consumerAttached_ = false;
  bool draining_ = false;
  std::deque<std::vector<int16_t>> pendingLive_;
  ChunkCallback chunkCb_;
  AmplitudeCallback ampCb_;
  int64_t lastAmpMs_ = 0;
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_AUDIO_CAPTURE_H_
