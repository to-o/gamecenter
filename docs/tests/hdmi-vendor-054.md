# 0.5.4 Qualcomm HDMI hotplug candidate
- Target: SM-F7310 / Android 16 / F7310ZCS7FZA1, Sony TV, DP-1.
- 0.5.3: physical 3840x2160@60, logical 1920x1080, DMS requested 1080p60. SurfaceControl policy returned true but actual mode stayed 4K.
- Manual probe PASS: DRM DP-1 advertises 1920x1080@60 with selector 5; root setprop vendor.display.hdmi_cfg_idx 1920:1080:60:5 then user replug. Android and SurfaceFlinger confirmed physical 1920x1080@60, Jarn Deck resumed, property remained set.
- Initial handshake/no transient 4K NOT TESTED; candidate APK lifecycle and install NOT TESTED at commit time.
- Implementation: validated firmware profile only, no fixed display ID, no native helper or Xposed; selector is the observed DRM flag. Other firmware uses existing DMS fallback. Other TVs are unvalidated; general selector discovery deferred.
- Manual run pre-arms property once. Existing matching or conflicting nonempty values are not owned; explicit stop compare-restores only owned value. Boot-scoped root journal records absent/empty original. Unexpected death requires manual stop/recovery; no automatic restart. Replug required if already connected in 4K. Standard logical fallback remains.
- Reference: LibreDeX UserService.applyExternalDisplayMode, https://github.com/taowen/android-change-resolution (MIT); independent implementation, no bundled third-party source/binary.
