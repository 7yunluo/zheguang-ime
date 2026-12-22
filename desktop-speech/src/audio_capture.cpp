// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "audio_capture.h"

#if defined(_MSC_VER)
#pragma warning(push, 0)
#elif defined(__GNUC__) || defined(__clang__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wall"
#pragma GCC diagnostic ignored "-Wextra"
#endif
#include "miniaudio.h"
#if defined(_MSC_VER)
#pragma warning(pop)
#elif defined(__GNUC__) || defined(__clang__)
#pragma GCC diagnostic pop
#endif

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

#include "core/paths.h"

namespace zg::speech {
namespace {

int64_t steadyNowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

void miniaudioDataCallback(ma_device *device,
                           void * /*output*/,
                           const void *input,
                           ma_uint32 frameCount) {
  auto *self = static_cast<AudioCapture *>(device->pUserData);
  if (!self || !input || frameCount == 0) return;
  self->onAudioFrames(static_cast<const int16_t *>(input), static_cast<size_t>(frameCount));
}

std::string maErrorMessage(ma_result r, const char *prefix) {
  const char *desc = ma_result_description(r);
  std::string msg = prefix;
  if (desc && *desc) {
    msg += ": ";
    msg += desc;
  }
  return msg;
}

}  // namespace

// ---- PreStartRingBuffer ----

void PreStartRingBuffer::push(std::vector<int16_t> chunk) {
  if (chunk.empty()) return;
  std::lock_guard<std::mutex> lock(mutex_);
  if (chunks_.size() >= maxChunks_) {
    chunks_.pop_front();
  }
  chunks_.push_back(std::move(chunk));
}

std::vector<std::vector<int16_t>> PreStartRingBuffer::drain() {
  std::vector<std::vector<int16_t>> out;
  std::lock_guard<std::mutex> lock(mutex_);
  out.reserve(chunks_.size());
  while (!chunks_.empty()) {
    out.push_back(std::move(chunks_.front()));
    chunks_.pop_front();
  }
  return out;
}

void PreStartRingBuffer::clear() {
  std::lock_guard<std::mutex> lock(mutex_);
  chunks_.clear();
}

size_t PreStartRingBuffer::size() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return chunks_.size();
}

// ---- Utility helpers ----

float computeNormalizedRms(const int16_t *samples, size_t count) {
  if (!samples || count == 0) return 0.0f;
  double sumSq = 0.0;
  for (size_t i = 0; i < count; ++i) {
    const double n = static_cast<double>(samples[i]) / 32768.0;
    sumSq += n * n;
  }
  const float rms = static_cast<float>(std::sqrt(sumSq / static_cast<double>(count)));
  return std::clamp(rms * 5.0f, 0.0f, 1.0f);
}

std::vector<AudioDeviceInfo> listCaptureDevices() {
  std::vector<AudioDeviceInfo> devices;
  ma_context ctx{};
  if (ma_context_init(nullptr, 0, nullptr, &ctx) != MA_SUCCESS) {
    return devices;
  }
  ma_device_info *captureInfos = nullptr;
  ma_uint32 captureCount = 0;
  if (ma_context_get_devices(&ctx, nullptr, nullptr, &captureInfos, &captureCount) == MA_SUCCESS) {
    devices.reserve(captureCount);
    for (ma_uint32 i = 0; i < captureCount; ++i) {
      AudioDeviceInfo info;
      info.name = captureInfos[i].name;
      info.isDefault = (captureInfos[i].isDefault != MA_FALSE);
      devices.push_back(std::move(info));
    }
  }
  ma_context_uninit(&ctx);
  return devices;
}

bool decodeWavFileToMono16k(const std::string &path,
                            std::vector<float> &outSamples,
                            std::string &outError) {
  outSamples.clear();
  outError.clear();
  if (path.empty()) {
    outError = "WAV 路径为空";
    return false;
  }

  ma_decoder_config cfg = ma_decoder_config_init(ma_format_f32, 1, kAudioSampleRate);
  ma_decoder decoder{};
#ifdef _WIN32
  const std::wstring wpath = zg::utf8Path(path).wstring();
  const ma_result initRes = ma_decoder_init_file_w(wpath.c_str(), &cfg, &decoder);
#else
  const ma_result initRes = ma_decoder_init_file(path.c_str(), &cfg, &decoder);
#endif
  if (initRes != MA_SUCCESS) {
    outError = maErrorMessage(initRes, "无法解码音频文件");
    return false;
  }

  constexpr ma_uint64 kBlock = 4096;
  float buf[kBlock];
  for (;;) {
    ma_uint64 framesRead = 0;
    const ma_result r = ma_decoder_read_pcm_frames(&decoder, buf, kBlock, &framesRead);
    if (framesRead > 0) {
      outSamples.insert(outSamples.end(), buf, buf + framesRead);
    }
    if (r == MA_AT_END || framesRead == 0) break;
    if (r != MA_SUCCESS) {
      ma_decoder_uninit(&decoder);
      outError = maErrorMessage(r, "读取音频帧失败");
      return false;
    }
  }
  ma_decoder_uninit(&decoder);
  return true;
}

// ---- AudioCapture ----

struct AudioCapture::DeviceState {
  ma_context ctx{};
  ma_device device{};
  bool ctxInit = false;
  bool deviceInit = false;

  void stopDevice() {
    if (deviceInit) {
      ma_device_stop(&device);
    }
  }

  void cleanup() {
    if (deviceInit) {
      ma_device_uninit(&device);
      deviceInit = false;
    }
    if (ctxInit) {
      ma_context_uninit(&ctx);
      ctxInit = false;
    }
  }
};

AudioCapture::AudioCapture() : state_(std::make_unique<DeviceState>()) {}

AudioCapture::~AudioCapture() {
  stop();
}

bool AudioCapture::startPrewarm(const std::string &deviceName, std::string &outError) {
  outError.clear();
  if (running_.load(std::memory_order_acquire)) {
    if (activeDeviceName_ == deviceName) {
      return true;
    }
    stop();
  }

  {
    std::lock_guard<std::mutex> lock(mutex_);
    ring_.clear();
    chunkAccum_.clear();
    chunkAccum_.reserve(kAudioChunkSamples);
    ampAccum_.clear();
    ampAccum_.reserve(800);
    pendingLive_.clear();
    consumerAttached_ = false;
    draining_ = false;
    chunkCb_ = nullptr;
    ampCb_ = nullptr;
    lastAmpMs_ = 0;
  }

  state_->cleanup();
  ma_result res = ma_context_init(nullptr, 0, nullptr, &state_->ctx);
  if (res != MA_SUCCESS) {
    outError = maErrorMessage(res, "无法初始化音频子系统");
    return false;
  }
  state_->ctxInit = true;

  ma_device_id selectedId{};
  bool useSelectedId = false;
  if (!deviceName.empty()) {
    ma_device_info *infos = nullptr;
    ma_uint32 count = 0;
    if (ma_context_get_devices(&state_->ctx, nullptr, nullptr, &infos, &count) == MA_SUCCESS) {
      for (ma_uint32 i = 0; i < count; ++i) {
        if (deviceName == infos[i].name) {
          selectedId = infos[i].id;
          useSelectedId = true;
          break;
        }
      }
    }
  }

  ma_device_config cfg = ma_device_config_init(ma_device_type_capture);
  cfg.capture.format = ma_format_s16;
  cfg.capture.channels = 1;
  cfg.capture.pDeviceID = useSelectedId ? &selectedId : nullptr;
  cfg.sampleRate = kAudioSampleRate;
  cfg.periodSizeInMilliseconds = 50;  // ~800 samples per callback for responsive RMS meter
  cfg.dataCallback = miniaudioDataCallback;
  cfg.pUserData = this;

  res = ma_device_init(&state_->ctx, &cfg, &state_->device);
  if (res != MA_SUCCESS && useSelectedId) {
    // Fallback to OS default device if saved microphone was unplugged.
    cfg.capture.pDeviceID = nullptr;
    res = ma_device_init(&state_->ctx, &cfg, &state_->device);
  }
  if (res != MA_SUCCESS) {
    state_->cleanup();
    outError = maErrorMessage(res, "无法打开麦克风，请检查系统隐私权限或设备占用");
    return false;
  }
  state_->deviceInit = true;

  res = ma_device_start(&state_->device);
  if (res != MA_SUCCESS) {
    state_->cleanup();
    outError = maErrorMessage(res, "无法启动麦克风采集");
    return false;
  }

  activeDeviceName_ = deviceName;
  running_.store(true, std::memory_order_release);
  return true;
}

bool AudioCapture::attachConsumer(ChunkCallback chunkCb, AmplitudeCallback ampCb) {
  if (!running_.load(std::memory_order_acquire)) return false;

  std::vector<std::vector<int16_t>> preBuffered;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    chunkCb_ = std::move(chunkCb);
    ampCb_ = std::move(ampCb);
    consumerAttached_ = true;
    draining_ = true;
    pendingLive_.clear();
    preBuffered = ring_.drain();
  }

  ChunkCallback localChunkCb;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    localChunkCb = chunkCb_;
  }
  if (localChunkCb) {
    for (const auto &chunk : preBuffered) {
      if (!chunk.empty()) localChunkCb(chunk.data(), chunk.size());
    }
  }

  // Drain any live chunks that arrived during pre-buffer delivery in strict FIFO order.
  for (;;) {
    std::deque<std::vector<int16_t>> batch;
    {
      std::lock_guard<std::mutex> lock(mutex_);
      if (!consumerAttached_) return true;
      if (pendingLive_.empty()) {
        draining_ = false;
        break;
      }
      batch.swap(pendingLive_);
      localChunkCb = chunkCb_;
    }
    if (localChunkCb) {
      for (const auto &chunk : batch) {
        if (!chunk.empty()) localChunkCb(chunk.data(), chunk.size());
      }
    }
  }
  return true;
}

void AudioCapture::resetPreStartBuffer() {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!consumerAttached_) {
    ring_.clear();
    chunkAccum_.clear();
  }
}

void AudioCapture::detachConsumer() {
  std::lock_guard<std::mutex> lock(mutex_);
  consumerAttached_ = false;
  draining_ = false;
  pendingLive_.clear();
  chunkCb_ = nullptr;
  ampCb_ = nullptr;
}

void AudioCapture::stop(bool flushFinal) {
  if (flushFinal) {
    // Stop the miniaudio device BEFORE clearing running_ or detaching the consumer so
    // any in-flight WASAPI/CoreAudio callback finishes delivering its final frames.
    if (state_) {
      state_->stopDevice();
    }
    running_.store(false, std::memory_order_release);

    std::deque<std::vector<int16_t>> tailBatches;
    std::vector<int16_t> tailPartial;
    ChunkCallback localChunkCb;
    {
      std::lock_guard<std::mutex> lock(mutex_);
      if (consumerAttached_ && chunkCb_) {
        localChunkCb = chunkCb_;
        tailBatches.swap(pendingLive_);
        tailPartial.swap(chunkAccum_);
      }
      consumerAttached_ = false;
      draining_ = false;
      pendingLive_.clear();
      chunkCb_ = nullptr;
      ampCb_ = nullptr;
    }
    if (localChunkCb) {
      for (const auto &chunk : tailBatches) {
        if (!chunk.empty()) localChunkCb(chunk.data(), chunk.size());
      }
      if (!tailPartial.empty()) {
        localChunkCb(tailPartial.data(), tailPartial.size());
      }
    }
  } else {
    running_.store(false, std::memory_order_release);
    detachConsumer();
  }
  if (state_) {
    state_->cleanup();
  }
  std::lock_guard<std::mutex> lock(mutex_);
  ring_.clear();
  chunkAccum_.clear();
  ampAccum_.clear();
  activeDeviceName_.clear();
}

void AudioCapture::onAudioFrames(const int16_t *frames, size_t frameCount) {
  if (!running_.load(std::memory_order_acquire)) return;

  std::vector<std::vector<int16_t>> readyChunks;
  ChunkCallback chunkCbCopy;
  AmplitudeCallback ampCbCopy;
  bool emitAmp = false;
  float ampValue = 0.0f;

  {
    std::lock_guard<std::mutex> lock(mutex_);
    chunkAccum_.insert(chunkAccum_.end(), frames, frames + frameCount);
    while (chunkAccum_.size() >= kAudioChunkSamples) {
      std::vector<int16_t> chunk(chunkAccum_.begin(),
                                 chunkAccum_.begin() + static_cast<ptrdiff_t>(kAudioChunkSamples));
      chunkAccum_.erase(chunkAccum_.begin(),
                        chunkAccum_.begin() + static_cast<ptrdiff_t>(kAudioChunkSamples));
      if (!consumerAttached_) {
        ring_.push(std::move(chunk));
      } else if (draining_) {
        pendingLive_.push_back(std::move(chunk));
      } else {
        readyChunks.push_back(std::move(chunk));
      }
    }

    if (consumerAttached_ && ampCb_) {
      ampAccum_.insert(ampAccum_.end(), frames, frames + frameCount);
      const int64_t now = steadyNowMs();
      if (now - lastAmpMs_ >= 50 || ampAccum_.size() >= 800) {
        ampValue = computeNormalizedRms(ampAccum_.data(), ampAccum_.size());
        ampAccum_.clear();
        lastAmpMs_ = now;
        emitAmp = true;
        ampCbCopy = ampCb_;
      }
    }

    if (!readyChunks.empty()) {
      chunkCbCopy = chunkCb_;
    }
  }

  if (chunkCbCopy) {
    for (const auto &chunk : readyChunks) {
      chunkCbCopy(chunk.data(), chunk.size());
    }
  }
  if (emitAmp && ampCbCopy) {
    ampCbCopy(ampValue);
  }
}

}  // namespace zg::speech
