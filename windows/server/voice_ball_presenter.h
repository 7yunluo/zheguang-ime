// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Abstract presenter & user-interaction callbacks for the caret-following voice ball
// and waveform capsule window (B-plan: hidden during normal typing, visible in voice mode
// or while actively recording/finalizing).

#ifndef ZG_WINDOWS_SERVER_VOICE_BALL_PRESENTER_H_
#define ZG_WINDOWS_SERVER_VOICE_BALL_PRESENTER_H_

#include <string>

#include "ipc_protocol.h"

namespace zg::server {

enum class VoiceBallMode {
  Hidden,
  IdleBall,
  Loading,
  ListeningPtt,
  ListeningToggle,
  Finishing,
  ErrorNotice,
};

struct VoiceBallView {
  VoiceBallMode mode = VoiceBallMode::Hidden;
  zg::ipc::WireRect caret{};
  bool hasValidCaret = false;
  float rms = 0.0f;
  std::string draftTextUTF8;
  std::string hintTextUTF8;
  bool suppressIdleBall = false;  // e.g., high-ZBID host or full-screen app
};

class IVoiceBallActions {
 public:
  virtual ~IVoiceBallActions() = default;

  virtual void onVoiceBallPressDown() = 0;
  virtual void onVoiceBallPressCancelled() {}
  virtual void onVoiceBallShortClick() = 0;
  virtual void onVoiceBallHoldStart() = 0;
  virtual void onVoiceBallHoldRelease(bool cancelled) = 0;
  virtual void onVoiceBallFinishClick() = 0;
  virtual void onVoiceBallCancelClick() = 0;
  virtual void onVoiceBallExitModeClick() = 0;
  virtual void onVoiceBallOpenSettingsClick() = 0;
};

class IVoiceBallPresenter {
 public:
  virtual ~IVoiceBallPresenter() = default;

  virtual void present(const VoiceBallView& view) = 0;
  virtual void hide() = 0;
  virtual void onSkinSettingsChanged() = 0;
  virtual void setHiddenForFullscreen(bool hidden) = 0;
};

class NullVoiceBallPresenter final : public IVoiceBallPresenter {
 public:
  void present(const VoiceBallView&) override {}
  void hide() override {}
  void onSkinSettingsChanged() override {}
  void setHiddenForFullscreen(bool) override {}
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_VOICE_BALL_PRESENTER_H_
