import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'kandaverso_brand_text.dart';
import 'kandaverso_gesture_guide.dart';
import 'l10n/app_localizations.dart';

/// Commit 4 / 4.1: KandaVerso settings, live camera ring calibration, and
/// frosted per-song Library & Sync Offsets manager.
///
/// Communicates directly with MainActivity via the existing `com.display.switcher/task`
/// MethodChannel, persisting preferences to `mrss_settings` so RearMediaShadeController
/// on Display 1 updates live in real time without restarting.
class KineticLyricsSettingsPage extends StatefulWidget {
  const KineticLyricsSettingsPage({super.key});

  @override
  State<KineticLyricsSettingsPage> createState() =>
      _KineticLyricsSettingsPageState();
}

class _MoodOption {
  final String id;
  final String labelKey;
  final String labelFallback;
  final String descKey;
  final String descFallback;
  final List<Color> glowColors;
  final Color shadowColor;

  const _MoodOption({
    required this.id,
    required this.labelKey,
    required this.labelFallback,
    required this.descKey,
    required this.descFallback,
    required this.glowColors,
    required this.shadowColor,
  });
}

class _KineticLyricsSettingsPageState extends State<KineticLyricsSettingsPage>
    with WidgetsBindingObserver {
  static const MethodChannel _platform = MethodChannel(
    'com.display.switcher/task',
  );

  bool _loading = true;
  bool _lyricsEnabled = true;
  String _moodPreference = 'AUTO';
  String _edgeGlowStyle = 'BOLD';
  bool _liveAudioBeatEnabled = true;
  String _fetchMode = 'INSTANT_PROGRESSIVE';

  bool _cameraRingsEnabled = true;
  bool _cameraRingsExpanded = false;
  double _topRingOffsetX = 0.0;
  double _topRingOffsetY = 0.0;
  double _topRingSizeDelta = 0.0;
  double _bottomRingOffsetX = 0.0;
  double _bottomRingOffsetY = 0.0;
  double _bottomRingSizeDelta = 0.0;

  bool _hasRecordAudioPermission = false;
  int _cachedTracksCount = 0;
  int _savedOffsetsCount = 0;

  // Coalesced live native update queue + monotonic generation to prevent slider-vs-reset races
  final Map<String, Object> _pendingNativeUpdates = <String, Object>{};
  bool _nativePushInFlight = false;
  int _syncGeneration = 0;

  static const List<_MoodOption> _moodOptions = [
    _MoodOption(
      id: 'AUTO',
      labelKey: 'kv_mood_auto_label',
      labelFallback: 'Auto',
      descKey: 'kv_mood_auto_desc',
      descFallback:
          'Adapts typography automatically to song cadence & album palette.',
      glowColors: [
        Color(0xFFFF3CAC),
        Color(0xFF784BA0),
        Color(0xFF2B86C5),
        Color(0xFF00F5D4),
        Color(0xFFFEE440),
      ],
      shadowColor: Color(0xFF784BA0),
    ),
    _MoodOption(
      id: 'NEON_IMPACT',
      labelKey: 'kv_mood_neon_label',
      labelFallback: 'Neon Impact',
      descKey: 'kv_mood_neon_desc',
      descFallback:
          'Bold condensed punch with beat-reactive pop and electric halo.',
      glowColors: [
        Color(0xFFFF2E93),
        Color(0xFFFF6EC7),
        Color(0xFF00F0FF),
      ],
      shadowColor: Color(0xFFFF2E93),
    ),
    _MoodOption(
      id: 'EDITORIAL_STAGGER',
      labelKey: 'kv_mood_editorial_label',
      labelFallback: 'Editorial',
      descKey: 'kv_mood_editorial_desc',
      descFallback:
          'Alternating left/right serif magazine rhythm with refined motion.',
      glowColors: [
        Color(0xFFF6D365),
        Color(0xFFFFF3D1),
        Color(0xFFD4A373),
      ],
      shadowColor: Color(0xFFD4A373),
    ),
    _MoodOption(
      id: 'CYBER_PULSE',
      labelKey: 'kv_mood_cyber_label',
      labelFallback: 'Cyber Pulse',
      descKey: 'kv_mood_cyber_desc',
      descFallback:
          'Crisp directional word-sweep fill with high-frequency accent bar.',
      glowColors: [
        Color(0xFF00F5FF),
        Color(0xFF6366F1),
        Color(0xFFA855F7),
      ],
      shadowColor: Color(0xFF6366F1),
    ),
    _MoodOption(
      id: 'VELVET_DRIFT',
      labelKey: 'kv_mood_velvet_label',
      labelFallback: 'Velvet Drift',
      descKey: 'kv_mood_velvet_desc',
      descFallback:
          'Soft floating light sans typography for mellow & acoustic tracks.',
      glowColors: [
        Color(0xFFC084FC),
        Color(0xFFF472B6),
        Color(0xFFFB923C),
      ],
      shadowColor: Color(0xFFF472B6),
    ),
    _MoodOption(
      id: 'KINETIC_POSTER',
      labelKey: 'kv_mood_poster_label',
      labelFallback: 'Kinetic Poster',
      descKey: 'kv_mood_poster_desc',
      descFallback:
          '2.5D spring camera slams, 90° whip turns & high-voltage multi-color gradient ribbons.',
      glowColors: [
        Color(0xFFFF5500),
        Color(0xFFFF2E93),
        Color(0xFF7C3AED),
        Color(0xFF00F5D4),
      ],
      shadowColor: Color(0xFFFF5500),
    ),
  ];

  static const List<Map<String, String>> _glowOptions = [
    {'id': 'OFF', 'labelKey': 'kv_glow_off', 'fallback': 'Off'},
    {'id': 'SUBTLE', 'labelKey': 'kv_glow_subtle', 'fallback': 'Subtle'},
    {'id': 'BOLD', 'labelKey': 'kv_glow_bold', 'fallback': 'Bold'},
  ];

  static const List<Map<String, String>> _fetchModeOptions = [
    {
      'id': 'INSTANT_PROGRESSIVE',
      'labelKey': 'kv_fetch_instant_label',
      'labelFallback': 'Instant (Fastest)',
      'descKey': 'kv_fetch_instant_desc',
      'descFallback':
          'Shows line-sync immediately, then upgrades to word-sync live.',
    },
    {
      'id': 'WAIT_FOR_BEST',
      'labelKey': 'kv_fetch_best_label',
      'labelFallback': 'Best Word-Sync',
      'descKey': 'kv_fetch_best_desc',
      'descFallback':
          'Waits briefly for the highest-precision word-level lyrics first.',
    },
  ];

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _loadSettings();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _loadSettings();
    }
  }

  Future<void> _loadSettings() async {
    try {
      final dynamic raw = await _platform.invokeMethod('getLyricsSettings');
      if (!mounted) return;
      if (raw is Map) {
        _applyNativeMap(raw);
      }
    } catch (_) {
      // Keep safe defaults if native bridge is unavailable
    } finally {
      if (mounted && _loading) {
        setState(() => _loading = false);
      }
    }
  }

  void _applyNativeMap(Map<dynamic, dynamic> map) {
    setState(() {
      _lyricsEnabled = (map['lyricsEnabled'] as bool?) ?? _lyricsEnabled;
      _moodPreference = (map['moodPreference'] as String?) ?? _moodPreference;
      _edgeGlowStyle = (map['edgeGlowStyle'] as String?) ?? _edgeGlowStyle;
      _liveAudioBeatEnabled =
          (map['liveAudioBeatEnabled'] as bool?) ?? _liveAudioBeatEnabled;
      _fetchMode = (map['fetchMode'] as String?) ?? _fetchMode;

      _cameraRingsEnabled =
          (map['cameraRingsEnabled'] as bool?) ?? _cameraRingsEnabled;
      _topRingOffsetX = _readDouble(
        map['topRingOffsetX'],
        _topRingOffsetX,
        -100.0,
        100.0,
      );
      _topRingOffsetY = _readDouble(
        map['topRingOffsetY'],
        _topRingOffsetY,
        -100.0,
        100.0,
      );
      _topRingSizeDelta = _readDouble(
        map['topRingSizeDelta'],
        _topRingSizeDelta,
        -60.0,
        80.0,
      );
      _bottomRingOffsetX = _readDouble(
        map['bottomRingOffsetX'],
        _bottomRingOffsetX,
        -100.0,
        100.0,
      );
      _bottomRingOffsetY = _readDouble(
        map['bottomRingOffsetY'],
        _bottomRingOffsetY,
        -100.0,
        100.0,
      );
      _bottomRingSizeDelta = _readDouble(
        map['bottomRingSizeDelta'],
        _bottomRingSizeDelta,
        -60.0,
        80.0,
      );

      _hasRecordAudioPermission =
          (map['hasRecordAudioPermission'] as bool?) ??
          _hasRecordAudioPermission;
      _cachedTracksCount =
          (map['cachedTracksCount'] as num?)?.toInt() ?? _cachedTracksCount;
      _savedOffsetsCount =
          (map['savedOffsetsCount'] as num?)?.toInt() ?? _savedOffsetsCount;
      _loading = false;
    });
  }

  double _readDouble(dynamic raw, double fallback, double min, double max) {
    if (raw is num) {
      return raw.toDouble().clamp(min, max);
    }
    return fallback;
  }

  void _enqueueNativeUpdate(Map<String, Object> updates) {
    _pendingNativeUpdates.addAll(updates);
    if (_nativePushInFlight) return;
    _drainPendingNativeUpdates();
  }

  Future<void> _drainPendingNativeUpdates() async {
    if (_nativePushInFlight || _pendingNativeUpdates.isEmpty) return;
    _nativePushInFlight = true;
    final int startGen = _syncGeneration;
    try {
      while (_pendingNativeUpdates.isNotEmpty) {
        if (_syncGeneration != startGen) {
          break;
        }
        final batch = Map<String, Object>.from(_pendingNativeUpdates);
        _pendingNativeUpdates.clear();
        await _platform.invokeMethod('updateLyricsSettings', batch);
      }
    } catch (_) {
      // Non-fatal if channel temporarily unavailable
    } finally {
      _nativePushInFlight = false;
      if (_pendingNativeUpdates.isNotEmpty) {
        _drainPendingNativeUpdates();
      }
    }
  }

  Future<void> _resetCameraRings() async {
    final int resetGen = ++_syncGeneration;
    setState(() {
      _topRingOffsetX = 0.0;
      _topRingOffsetY = 0.0;
      _topRingSizeDelta = 0.0;
      _bottomRingOffsetX = 0.0;
      _bottomRingOffsetY = 0.0;
      _bottomRingSizeDelta = 0.0;
    });
    _pendingNativeUpdates.remove('topRingOffsetX');
    _pendingNativeUpdates.remove('topRingOffsetY');
    _pendingNativeUpdates.remove('topRingSizeDelta');
    _pendingNativeUpdates.remove('bottomRingOffsetX');
    _pendingNativeUpdates.remove('bottomRingOffsetY');
    _pendingNativeUpdates.remove('bottomRingSizeDelta');
    try {
      final dynamic raw = await _platform.invokeMethod('resetCameraRings');
      if (mounted && raw is Map && _syncGeneration == resetGen) {
        _applyNativeMap(raw);
      }
      _showToast(
        _tr(
          'kv_rings_reset_toast',
          'Camera ring positions reset to hardware defaults',
        ),
      );
    } catch (_) {}
  }

  Future<void> _requestRecordAudioPermission() async {
    try {
      final dynamic granted = await _platform.invokeMethod(
        'requestRecordAudioPermission',
      );
      if (!mounted) return;
      final bool isGranted = granted == true;
      setState(() => _hasRecordAudioPermission = isGranted);
      if (isGranted) {
        _enqueueNativeUpdate({'liveAudioBeatEnabled': _liveAudioBeatEnabled});
        _showToast(
          _tr('kv_beat_perm_granted', 'Live audio beat reactivity enabled'),
        );
      } else {
        _showToast(
          _tr(
            'kv_beat_perm_denied',
            'Permission declined — using musical cadence fallback',
          ),
        );
      }
    } catch (_) {}
  }

  Future<void> _confirmAndClearLyricsCache() async {
    if (_cachedTracksCount <= 0) {
      _showToast(
        _tr('kv_toast_no_cached', 'No cached KandaVerso songs to clear'),
      );
      return;
    }
    final String dialogTitle = _cachedTracksCount == 1
        ? _tr('kv_dialog_clear_cache_title_one', 'Clear 1 cached song?')
        : _trFmt(
            'kv_dialog_clear_cache_title_other',
            'Clear {0} cached songs?',
            [_cachedTracksCount.toString()],
          );
    final bool? confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogCtx) => AlertDialog(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(22)),
        title: Text(dialogTitle),
        content: KandaVersoText(
          _tr(
            'kv_dialog_clear_cache_body',
            'Removes downloaded KandaVerso lyrics from cache. Custom local overrides and your sync offsets are kept intact.',
          ),
          style: const TextStyle(fontSize: 14, color: Colors.black87),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogCtx).pop(false),
            child: Text(_tr('cancel', 'Cancel')),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogCtx).pop(true),
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFFDC2626),
              foregroundColor: Colors.white,
            ),
            child: Text(_tr('kv_dialog_clear_cache_confirm', 'Clear Cache')),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;

    try {
      final dynamic remaining = await _platform.invokeMethod(
        'clearLyricsCache',
      );
      if (!mounted) return;
      setState(() {
        _cachedTracksCount = (remaining as num?)?.toInt() ?? 0;
      });
      _showToast(
        _tr('kv_toast_cache_cleared', 'KandaVerso lyrics cache cleared'),
      );
    } catch (_) {}
  }

  Future<void> _confirmAndClearSavedOffsets() async {
    if (_savedOffsetsCount <= 0) {
      _showToast(_tr('kv_toast_no_offsets', 'No calibrated tracks to reset'));
      return;
    }
    final String dialogTitle = _savedOffsetsCount == 1
        ? _tr('kv_dialog_reset_offsets_title_one', 'Reset 1 calibrated track?')
        : _trFmt(
            'kv_dialog_reset_offsets_title_other',
            'Reset {0} calibrated tracks?',
            [_savedOffsetsCount.toString()],
          );
    final bool? confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogCtx) => AlertDialog(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(22)),
        title: Text(dialogTitle),
        content: KandaVersoText(
          _tr(
            'kv_dialog_reset_offsets_body',
            'Removes all per-track manual KandaVerso swipe-to-sync offsets.',
          ),
          style: const TextStyle(fontSize: 14, color: Colors.black87),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogCtx).pop(false),
            child: Text(_tr('cancel', 'Cancel')),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogCtx).pop(true),
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFFDC2626),
              foregroundColor: Colors.white,
            ),
            child: Text(
              _tr('kv_dialog_reset_offsets_confirm', 'Reset Offsets'),
            ),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;

    try {
      final dynamic remaining = await _platform.invokeMethod(
        'clearSavedSyncOffsets',
      );
      if (!mounted) return;
      setState(() {
        _savedOffsetsCount = (remaining as num?)?.toInt() ?? 0;
      });
      _showToast(
        _tr('kv_toast_offsets_reset', 'KandaVerso sync offsets reset'),
      );
    } catch (_) {}
  }

  Future<void> _openLibrarySheet(int initialTabIndex) async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (sheetCtx) => _KandaVersoLibrarySheet(
        platform: _platform,
        initialTabIndex: initialTabIndex,
        onCachedCountChanged: (count) {
          if (mounted) {
            setState(() => _cachedTracksCount = count);
          }
        },
        onOffsetsCountChanged: (count) {
          if (mounted) {
            setState(() => _savedOffsetsCount = count);
          }
        },
      ),
    );
  }

  void _showToast(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).hideCurrentSnackBar();
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: KandaVersoText(
          message,
          onDarkOrHeader: true,
          style: const TextStyle(color: Colors.white),
        ),
        behavior: SnackBarBehavior.floating,
        duration: const Duration(seconds: 2),
      ),
    );
  }

  String _activeMoodDescription() {
    final _MoodOption opt = _activeMoodOption();
    return _tr(opt.descKey, opt.descFallback);
  }

  _MoodOption _activeMoodOption() {
    for (final opt in _moodOptions) {
      if (opt.id == _moodPreference) {
        return opt;
      }
    }
    return _moodOptions.first;
  }

  Future<void> _openGestureGuideSheet() async {
    final _MoodOption activeMood = _activeMoodOption();
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => KandaVersoGestureGuideSheet(
        moodColors: activeMood.glowColors,
        moodLabel: _tr(activeMood.labelKey, activeMood.labelFallback),
      ),
    );
  }

  String _tr(String key, String fallback) {
    final AppLocalizations? loc = Localizations.of<AppLocalizations>(
      context,
      AppLocalizations,
    );
    if (loc == null) return fallback;
    final String translated = loc.translate(key);
    return translated == key ? fallback : translated;
  }

  String _trFmt(String key, String fallback, List<String> args) {
    String out = _tr(key, fallback);
    for (int i = 0; i < args.length; i++) {
      out = out.replaceAll('{$i}', args[i]);
    }
    return out;
  }

  String _activeFetchModeDescription() {
    for (final opt in _fetchModeOptions) {
      if (opt['id'] == _fetchMode) {
        return _tr(opt['descKey']!, opt['descFallback']!);
      }
    }
    return _tr(
      _fetchModeOptions.first['descKey']!,
      _fetchModeOptions.first['descFallback']!,
    );
  }

  String _formatSignedPx(double value) {
    final int rounded = value.round();
    if (rounded > 0) return '+$rounded px';
    return '$rounded px';
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      extendBodyBehindAppBar: true,
      appBar: AppBar(
        title: const KandaVersoText(
          'KandaVerso',
          onDarkOrHeader: true,
          style: TextStyle(
            fontSize: 21,
            fontWeight: FontWeight.w800,
            letterSpacing: 0.3,
          ),
        ),
        actions: [
          IconButton(
            onPressed: _openGestureGuideSheet,
            tooltip: _tr('kv_guide_sheet_title', 'KandaVerso Gesture Guide'),
            icon: const Icon(Icons.play_circle_outline_rounded, size: 24),
          ),
        ],
        backgroundColor: Colors.transparent,
        foregroundColor: Colors.white,
        elevation: 0,
        scrolledUnderElevation: 0,
        surfaceTintColor: Colors.transparent,
        shadowColor: Colors.transparent,
      ),
      body: Container(
        width: double.infinity,
        height: double.infinity,
        decoration: const BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [
              Color(0xFFFF9D88),
              Color(0xFFFFB5C5),
              Color(0xFFE0B5DC),
              Color(0xFFA8C5E5),
            ],
          ),
        ),
        child: SafeArea(
          child: _loading
              ? const Center(
                  child: CircularProgressIndicator(color: Colors.white),
                )
              : ListView(
                  padding: const EdgeInsets.fromLTRB(18, 8, 18, 28),
                  children: [
                    _buildMasterToggleCard(),
                    const SizedBox(height: 16),
                    IgnorePointer(
                      ignoring: !_lyricsEnabled,
                      child: AnimatedOpacity(
                        duration: const Duration(milliseconds: 200),
                        opacity: _lyricsEnabled ? 1.0 : 0.45,
                        child: Column(
                          children: [
                            _buildMoodPresetCard(),
                            const SizedBox(height: 16),
                            _buildEdgeGlowCard(),
                            const SizedBox(height: 16),
                            _buildCameraRingsCalibrationCard(),
                            const SizedBox(height: 16),
                            _buildBeatReactivityCard(),
                            const SizedBox(height: 16),
                            _buildSyncSpeedCard(),
                          ],
                        ),
                      ),
                    ),
                    const SizedBox(height: 16),
                    _buildStorageCard(),
                  ],
                ),
        ),
      ),
    );
  }

  Widget _buildGlassCard({required Widget child}) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 16),
      decoration: BoxDecoration(
        color: Colors.white.withValues(alpha: 0.28),
        borderRadius: BorderRadius.circular(26),
        border: Border.all(
          color: Colors.white.withValues(alpha: 0.55),
          width: 1.4,
        ),
      ),
      child: child,
    );
  }

  Widget _buildMasterToggleCard() {
    return _buildGlassCard(
      child: Row(
        children: [
          Container(
            width: 38,
            height: 38,
            decoration: BoxDecoration(
              gradient: const LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [Color(0xFF6366F1), Color(0xFFEC4899)],
              ),
              borderRadius: BorderRadius.circular(12),
            ),
            child: const Icon(
              Icons.lyrics_rounded,
              color: Colors.white,
              size: 21,
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                KandaVersoText(
                  _tr('kv_enable_title', 'Enable KandaVerso'),
                  style: const TextStyle(
                    fontSize: 15.5,
                    fontWeight: FontWeight.bold,
                    color: Colors.black87,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  _tr(
                    'kv_enable_sub',
                    'Show rear-screen smart lyrics button & prefetch tracks',
                  ),
                  style: const TextStyle(fontSize: 12, color: Colors.black54),
                ),
              ],
            ),
          ),
          const SizedBox(width: 8),
          _LyricsGradientSwitch(
            value: _lyricsEnabled,
            onChanged: (val) {
              setState(() => _lyricsEnabled = val);
              _enqueueNativeUpdate({'lyricsEnabled': val});
            },
          ),
        ],
      ),
    );
  }

  Widget _buildMoodPresetCard() {
    return _buildGlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(
                Icons.auto_awesome_rounded,
                size: 19,
                color: Colors.black54,
              ),
              const SizedBox(width: 8),
              Text(
                _tr('kv_mood_title', 'Visual Mood Preset'),
                style: const TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.bold,
                  color: Colors.black87,
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 10,
            runSpacing: 10,
            children: _moodOptions.map((opt) {
              final bool selected = _moodPreference == opt.id;
              return GestureDetector(
                onTap: () {
                  if (_moodPreference == opt.id) return;
                  setState(() => _moodPreference = opt.id);
                  _enqueueNativeUpdate({'moodPreference': opt.id});
                },
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 180),
                  curve: Curves.easeOutCubic,
                  padding: EdgeInsets.all(selected ? 2.2 : 1.3),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(16),
                    gradient: LinearGradient(
                      begin: Alignment.topLeft,
                      end: Alignment.bottomRight,
                      colors: selected
                          ? opt.glowColors
                          : opt.glowColors
                                .map((c) => c.withValues(alpha: 0.58))
                                .toList(),
                    ),
                    boxShadow: [
                      BoxShadow(
                        color: opt.shadowColor.withValues(
                          alpha: selected ? 0.52 : 0.16,
                        ),
                        blurRadius: selected ? 14 : 5,
                        spreadRadius: selected ? 0.8 : 0.0,
                      ),
                    ],
                  ),
                  child: AnimatedContainer(
                    duration: const Duration(milliseconds: 180),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 13,
                      vertical: 8,
                    ),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(14),
                      color: selected
                          ? const Color(0xFF14161F)
                          : Colors.white.withValues(alpha: 0.72),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Container(
                          width: 8,
                          height: 8,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            gradient: LinearGradient(colors: opt.glowColors),
                            boxShadow: [
                              BoxShadow(
                                color: opt.shadowColor.withValues(alpha: 0.65),
                                blurRadius: selected ? 6 : 3,
                              ),
                            ],
                          ),
                        ),
                        const SizedBox(width: 7),
                        Text(
                          _tr(opt.labelKey, opt.labelFallback),
                          style: TextStyle(
                            fontSize: 13,
                            fontWeight: selected
                                ? FontWeight.w700
                                : FontWeight.w600,
                            color: selected ? Colors.white : Colors.black87,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              );
            }).toList(),
          ),
          const SizedBox(height: 10),
          Text(
            _activeMoodDescription(),
            style: const TextStyle(fontSize: 12, color: Colors.black54),
          ),
        ],
      ),
    );
  }

  Widget _buildEdgeGlowCard() {
    return _buildGlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(
                Icons.blur_on_rounded,
                size: 19,
                color: Colors.black54,
              ),
              const SizedBox(width: 8),
              Text(
                _tr('kv_glow_title', 'Ambient Edge Glow'),
                style: const TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.bold,
                  color: Colors.black87,
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Row(
            children: _glowOptions.map((opt) {
              final String id = opt['id']!;
              final bool selected = _edgeGlowStyle == id;
              return Expanded(
                child: Padding(
                  padding: EdgeInsets.only(
                    right: opt == _glowOptions.last ? 0 : 8,
                  ),
                  child: GestureDetector(
                    onTap: () {
                      if (_edgeGlowStyle == id) return;
                      setState(() => _edgeGlowStyle = id);
                      _enqueueNativeUpdate({'edgeGlowStyle': id});
                    },
                    child: AnimatedContainer(
                      duration: const Duration(milliseconds: 160),
                      padding: const EdgeInsets.symmetric(vertical: 10),
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        color: selected
                            ? const Color(0xFF4F46E5)
                            : Colors.white.withValues(alpha: 0.42),
                        borderRadius: BorderRadius.circular(14),
                        border: Border.all(
                          color: selected
                              ? const Color(0xFF4F46E5)
                              : Colors.white.withValues(alpha: 0.65),
                        ),
                      ),
                      child: Text(
                        _tr(opt['labelKey']!, opt['fallback']!),
                        style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w600,
                          color: selected ? Colors.white : Colors.black87,
                        ),
                      ),
                    ),
                  ),
                ),
              );
            }).toList(),
          ),
        ],
      ),
    );
  }

  Widget _buildCameraRingsCalibrationCard() {
    final bool showDetails = _cameraRingsEnabled && _cameraRingsExpanded;
    return _buildGlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: InkWell(
                  onTap: _cameraRingsEnabled
                      ? () => setState(
                          () => _cameraRingsExpanded = !_cameraRingsExpanded,
                        )
                      : null,
                  borderRadius: BorderRadius.circular(12),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(vertical: 2),
                    child: Row(
                      children: [
                        const Icon(
                          Icons.camera_rounded,
                          size: 19,
                          color: Colors.black54,
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                _tr('kv_rings_title', 'Camera Progress Rings'),
                                style: const TextStyle(
                                  fontSize: 15,
                                  fontWeight: FontWeight.bold,
                                  color: Colors.black87,
                                ),
                              ),
                              const SizedBox(height: 2),
                              Text(
                                _tr(
                                  'kv_rings_sub',
                                  'Top ring: song progress · Bottom ring: phone volume',
                                ),
                                style: const TextStyle(
                                  fontSize: 11.5,
                                  color: Colors.black54,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
              if (_cameraRingsEnabled) ...[
                const SizedBox(width: 4),
                IconButton(
                  onPressed: () => setState(
                    () => _cameraRingsExpanded = !_cameraRingsExpanded,
                  ),
                  tooltip: _cameraRingsExpanded
                      ? _tr('kv_rings_collapse', 'Collapse calibration')
                      : _tr('kv_rings_expand', 'Expand calibration'),
                  visualDensity: VisualDensity.compact,
                  style: IconButton.styleFrom(
                    backgroundColor: Colors.white.withValues(alpha: 0.42),
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(10),
                    ),
                  ),
                  icon: AnimatedRotation(
                    turns: _cameraRingsExpanded ? 0.5 : 0.0,
                    duration: const Duration(milliseconds: 200),
                    child: const Icon(
                      Icons.keyboard_arrow_down_rounded,
                      size: 20,
                      color: Colors.black87,
                    ),
                  ),
                ),
              ],
              const SizedBox(width: 6),
              _LyricsGradientSwitch(
                value: _cameraRingsEnabled,
                onChanged: (val) {
                  setState(() {
                    _cameraRingsEnabled = val;
                    if (!val) _cameraRingsExpanded = false;
                  });
                  _enqueueNativeUpdate({'cameraRingsEnabled': val});
                },
              ),
            ],
          ),
          AnimatedSize(
            duration: const Duration(milliseconds: 220),
            curve: Curves.easeOutCubic,
            child: showDetails
                ? Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const SizedBox(height: 14),
                      Divider(
                        height: 1,
                        color: Colors.black.withValues(alpha: 0.09),
                      ),
                      const SizedBox(height: 12),
                      _buildRingSectionHeader(
                        _tr(
                          'kv_rings_top_header',
                          'Top Camera Ring (Song Progress)',
                        ),
                        Icons.arrow_upward_rounded,
                      ),
                      const SizedBox(height: 6),
                      _buildCalibrationSlider(
                        label: _tr('kv_rings_axis_x', 'Horizontal (X)'),
                        value: _topRingOffsetX,
                        min: -100.0,
                        max: 100.0,
                        onChanged: (v) {
                          setState(() => _topRingOffsetX = v);
                          _enqueueNativeUpdate({'topRingOffsetX': v});
                        },
                      ),
                      _buildCalibrationSlider(
                        label: _tr('kv_rings_axis_y', 'Vertical (Y)'),
                        value: _topRingOffsetY,
                        min: -100.0,
                        max: 100.0,
                        onChanged: (v) {
                          setState(() => _topRingOffsetY = v);
                          _enqueueNativeUpdate({'topRingOffsetY': v});
                        },
                      ),
                      _buildCalibrationSlider(
                        label: _tr('kv_rings_size', 'Size'),
                        value: _topRingSizeDelta,
                        min: -60.0,
                        max: 80.0,
                        onChanged: (v) {
                          setState(() => _topRingSizeDelta = v);
                          _enqueueNativeUpdate({'topRingSizeDelta': v});
                        },
                      ),
                      const SizedBox(height: 10),
                      Divider(
                        height: 1,
                        color: Colors.black.withValues(alpha: 0.09),
                      ),
                      const SizedBox(height: 12),
                      _buildRingSectionHeader(
                        _tr(
                          'kv_rings_bottom_header',
                          'Bottom Camera Ring (Phone Volume)',
                        ),
                        Icons.arrow_downward_rounded,
                      ),
                      const SizedBox(height: 6),
                      _buildCalibrationSlider(
                        label: _tr('kv_rings_axis_x', 'Horizontal (X)'),
                        value: _bottomRingOffsetX,
                        min: -100.0,
                        max: 100.0,
                        onChanged: (v) {
                          setState(() => _bottomRingOffsetX = v);
                          _enqueueNativeUpdate({'bottomRingOffsetX': v});
                        },
                      ),
                      _buildCalibrationSlider(
                        label: _tr('kv_rings_axis_y', 'Vertical (Y)'),
                        value: _bottomRingOffsetY,
                        min: -100.0,
                        max: 100.0,
                        onChanged: (v) {
                          setState(() => _bottomRingOffsetY = v);
                          _enqueueNativeUpdate({'bottomRingOffsetY': v});
                        },
                      ),
                      _buildCalibrationSlider(
                        label: _tr('kv_rings_size', 'Size'),
                        value: _bottomRingSizeDelta,
                        min: -60.0,
                        max: 80.0,
                        onChanged: (v) {
                          setState(() => _bottomRingSizeDelta = v);
                          _enqueueNativeUpdate({'bottomRingSizeDelta': v});
                        },
                      ),
                      const SizedBox(height: 10),
                      SizedBox(
                        width: double.infinity,
                        child: OutlinedButton.icon(
                          onPressed: _resetCameraRings,
                          icon: const Icon(Icons.restart_alt_rounded, size: 18),
                          label: Text(
                            _tr('kv_rings_reset_btn', 'Reset Ring Positions'),
                          ),
                          style: OutlinedButton.styleFrom(
                            foregroundColor: Colors.black87,
                            backgroundColor: Colors.white.withValues(
                              alpha: 0.35,
                            ),
                            side: BorderSide(
                              color: Colors.white.withValues(alpha: 0.75),
                            ),
                            shape: RoundedRectangleBorder(
                              borderRadius: BorderRadius.circular(14),
                            ),
                            padding: const EdgeInsets.symmetric(vertical: 10),
                          ),
                        ),
                      ),
                    ],
                  )
                : const SizedBox.shrink(),
          ),
        ],
      ),
    );
  }

  Widget _buildRingSectionHeader(String title, IconData icon) {
    return Row(
      children: [
        Icon(icon, size: 15, color: const Color(0xFF4F46E5)),
        const SizedBox(width: 6),
        Text(
          title,
          style: const TextStyle(
            fontSize: 13.5,
            fontWeight: FontWeight.w700,
            color: Colors.black87,
          ),
        ),
      ],
    );
  }

  Widget _buildCalibrationSlider({
    required String label,
    required double value,
    required double min,
    required double max,
    required ValueChanged<double> onChanged,
  }) {
    final double snapped = value.roundToDouble().clamp(min, max);
    return Padding(
      padding: const EdgeInsets.only(bottom: 4),
      child: Column(
        children: [
          Row(
            children: [
              Text(
                label,
                style: const TextStyle(
                  fontSize: 12.5,
                  fontWeight: FontWeight.w500,
                  color: Colors.black87,
                ),
              ),
              const Spacer(),
              _buildStepButton(
                icon: Icons.remove,
                onTap: snapped > min
                    ? () => onChanged((snapped - 1.0).clamp(min, max))
                    : null,
              ),
              Container(
                width: 64,
                alignment: Alignment.center,
                margin: const EdgeInsets.symmetric(horizontal: 6),
                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                decoration: BoxDecoration(
                  color: Colors.black.withValues(alpha: 0.08),
                  borderRadius: BorderRadius.circular(8),
                ),
                child: Text(
                  _formatSignedPx(snapped),
                  style: const TextStyle(
                    fontSize: 11.5,
                    fontWeight: FontWeight.bold,
                    fontFeatures: [FontFeature.tabularFigures()],
                    color: Colors.black87,
                  ),
                ),
              ),
              _buildStepButton(
                icon: Icons.add,
                onTap: snapped < max
                    ? () => onChanged((snapped + 1.0).clamp(min, max))
                    : null,
              ),
            ],
          ),
          SliderTheme(
            data: SliderTheme.of(context).copyWith(
              activeTrackColor: const Color(0xFF6366F1),
              inactiveTrackColor: Colors.black.withValues(alpha: 0.12),
              thumbColor: Colors.white,
              overlayColor: const Color(0x266366F1),
              trackHeight: 3.5,
              thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 8),
            ),
            child: Slider(
              value: snapped,
              min: min,
              max: max,
              divisions: (max - min).round(),
              onChanged: (v) => onChanged(v.roundToDouble().clamp(min, max)),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildStepButton({required IconData icon, VoidCallback? onTap}) {
    final bool enabled = onTap != null;
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(8),
      child: Container(
        width: 26,
        height: 26,
        decoration: BoxDecoration(
          color: Colors.white.withValues(alpha: enabled ? 0.55 : 0.22),
          borderRadius: BorderRadius.circular(8),
          border: Border.all(
            color: Colors.white.withValues(alpha: enabled ? 0.8 : 0.35),
          ),
        ),
        child: Icon(
          icon,
          size: 15,
          color: enabled ? Colors.black87 : Colors.black38,
        ),
      ),
    );
  }

  Widget _buildBeatReactivityCard() {
    final bool showPermBanner =
        _liveAudioBeatEnabled && !_hasRecordAudioPermission;
    return _buildGlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(
                Icons.graphic_eq_rounded,
                size: 19,
                color: Colors.black54,
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      _tr('kv_beat_title', 'Live Beat Reactivity'),
                      style: const TextStyle(
                        fontSize: 15,
                        fontWeight: FontWeight.bold,
                        color: Colors.black87,
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      _tr(
                        'kv_beat_sub',
                        'Sync edge glow & typography pulse to live audio FFT',
                      ),
                      style: const TextStyle(
                        fontSize: 11.5,
                        color: Colors.black54,
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 8),
              _LyricsGradientSwitch(
                value: _liveAudioBeatEnabled,
                onChanged: (val) {
                  setState(() => _liveAudioBeatEnabled = val);
                  _enqueueNativeUpdate({'liveAudioBeatEnabled': val});
                },
              ),
            ],
          ),
          if (showPermBanner) ...[
            const SizedBox(height: 12),
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: const Color(0xFF4F46E5).withValues(alpha: 0.12),
                borderRadius: BorderRadius.circular(14),
                border: Border.all(
                  color: const Color(0xFF4F46E5).withValues(alpha: 0.30),
                ),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  KandaVersoText(
                    _tr(
                      'kv_beat_perm_desc',
                      'Android Visualizer requires RECORD_AUDIO to analyze speaker output. If declined, KandaVerso smoothly falls back to musical cadence mode.',
                    ),
                    style: const TextStyle(fontSize: 12, color: Colors.black87),
                  ),
                  const SizedBox(height: 10),
                  SizedBox(
                    width: double.infinity,
                    child: ElevatedButton.icon(
                      onPressed: _requestRecordAudioPermission,
                      icon: const Icon(Icons.mic_none_rounded, size: 18),
                      label: Text(
                        _tr('kv_beat_perm_btn', 'Grant Audio Permission'),
                      ),
                      style: ElevatedButton.styleFrom(
                        backgroundColor: const Color(0xFF4F46E5),
                        foregroundColor: Colors.white,
                        elevation: 0,
                        shape: RoundedRectangleBorder(
                          borderRadius: BorderRadius.circular(12),
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildSyncSpeedCard() {
    return _buildGlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.speed_rounded, size: 19, color: Colors.black54),
              const SizedBox(width: 8),
              Text(
                _tr('kv_sync_speed_title', 'Sync & Loading Speed'),
                style: const TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.bold,
                  color: Colors.black87,
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Row(
            children: _fetchModeOptions.map((opt) {
              final String id = opt['id']!;
              final bool selected = _fetchMode == id;
              return Expanded(
                child: Padding(
                  padding: EdgeInsets.only(
                    right: opt == _fetchModeOptions.last ? 0 : 8,
                  ),
                  child: GestureDetector(
                    onTap: () {
                      if (_fetchMode == id) return;
                      setState(() => _fetchMode = id);
                      _enqueueNativeUpdate({'fetchMode': id});
                    },
                    child: AnimatedContainer(
                      duration: const Duration(milliseconds: 160),
                      padding: const EdgeInsets.symmetric(
                        vertical: 10,
                        horizontal: 8,
                      ),
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        color: selected
                            ? const Color(0xFF4F46E5)
                            : Colors.white.withValues(alpha: 0.42),
                        borderRadius: BorderRadius.circular(14),
                        border: Border.all(
                          color: selected
                              ? const Color(0xFF4F46E5)
                              : Colors.white.withValues(alpha: 0.65),
                        ),
                      ),
                      child: Text(
                        _tr(opt['labelKey']!, opt['labelFallback']!),
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          fontSize: 12.5,
                          fontWeight: FontWeight.w600,
                          color: selected ? Colors.white : Colors.black87,
                        ),
                      ),
                    ),
                  ),
                ),
              );
            }).toList(),
          ),
          const SizedBox(height: 8),
          Text(
            _activeFetchModeDescription(),
            style: const TextStyle(fontSize: 12, color: Colors.black54),
          ),
          const SizedBox(height: 12),
          InkWell(
            onTap: _openGestureGuideSheet,
            borderRadius: BorderRadius.circular(14),
            child: Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [
                    const Color(0xFF4F46E5).withValues(alpha: 0.14),
                    const Color(0xFFEC4899).withValues(alpha: 0.14),
                  ],
                ),
                borderRadius: BorderRadius.circular(14),
                border: Border.all(
                  color: const Color(0xFF4F46E5).withValues(alpha: 0.32),
                ),
              ),
              child: Row(
                children: [
                  Container(
                    width: 32,
                    height: 32,
                    decoration: BoxDecoration(
                      gradient: LinearGradient(
                        colors: _activeMoodOption().glowColors,
                      ),
                      borderRadius: BorderRadius.circular(10),
                    ),
                    child: const Icon(
                      Icons.play_arrow_rounded,
                      size: 20,
                      color: Colors.white,
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          _tr(
                            'kv_guide_button',
                            'Watch Interactive Gesture Guide',
                          ),
                          style: const TextStyle(
                            fontSize: 13,
                            fontWeight: FontWeight.w700,
                            color: Colors.black87,
                          ),
                        ),
                        const SizedBox(height: 1),
                        Text(
                          _tr(
                            'kv_guide_button_sub',
                            'Animated 7-step Display 1 walkthrough',
                          ),
                          style: const TextStyle(
                            fontSize: 11.5,
                            color: Colors.black54,
                          ),
                        ),
                      ],
                    ),
                  ),
                  const Icon(
                    Icons.chevron_right_rounded,
                    size: 20,
                    color: Color(0xFF4F46E5),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildStorageCard() {
    final String cacheBadge = _cachedTracksCount == 1
        ? _tr('kv_badge_song_one', '1 song')
        : _trFmt('kv_badge_song_other', '{0} songs', [
            _cachedTracksCount.toString(),
          ]);
    final String offsetsBadge = _savedOffsetsCount == 1
        ? _tr('kv_badge_calibrated_one', '1 calibrated')
        : _trFmt('kv_badge_calibrated_other', '{0} calibrated', [
            _savedOffsetsCount.toString(),
          ]);

    return _buildGlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(
                Icons.library_music_rounded,
                size: 19,
                color: Colors.black54,
              ),
              const SizedBox(width: 8),
              KandaVersoText(
                _tr('kv_library_title', 'KandaVerso Library'),
                style: const TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.bold,
                  color: Colors.black87,
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          _buildLibraryTile(
            icon: Icons.queue_music_rounded,
            title: _tr('kv_library_cached_title', 'Cached Lyrics'),
            badgeText: cacheBadge,
            clearTooltip: _tr(
              'kv_library_clear_cache_tooltip',
              'Clear all cached lyrics',
            ),
            canClear: _cachedTracksCount > 0,
            onManageTap: () => _openLibrarySheet(0),
            onClearTap: _confirmAndClearLyricsCache,
          ),
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 10),
            child: Divider(
              height: 1,
              color: Colors.black.withValues(alpha: 0.09),
            ),
          ),
          _buildLibraryTile(
            icon: Icons.tune_rounded,
            title: _tr('kv_library_synced_title', 'Synced Tracks'),
            badgeText: offsetsBadge,
            clearTooltip: _tr(
              'kv_library_reset_offsets_tooltip',
              'Reset all sync offsets',
            ),
            canClear: _savedOffsetsCount > 0,
            onManageTap: () => _openLibrarySheet(1),
            onClearTap: _confirmAndClearSavedOffsets,
          ),
        ],
      ),
    );
  }

  Widget _buildLibraryTile({
    required IconData icon,
    required String title,
    required String badgeText,
    required String clearTooltip,
    required bool canClear,
    required VoidCallback onManageTap,
    required VoidCallback onClearTap,
  }) {
    return Row(
      children: [
        Expanded(
          child: InkWell(
            onTap: onManageTap,
            borderRadius: BorderRadius.circular(12),
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 4),
              child: Row(
                children: [
                  Icon(icon, size: 20, color: Colors.black54),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            Text(
                              title,
                              style: const TextStyle(
                                fontSize: 14,
                                fontWeight: FontWeight.w600,
                                color: Colors.black87,
                              ),
                            ),
                            const SizedBox(width: 8),
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 7,
                                vertical: 2,
                              ),
                              decoration: BoxDecoration(
                                color: Colors.black.withValues(alpha: 0.08),
                                borderRadius: BorderRadius.circular(8),
                              ),
                              child: Text(
                                badgeText,
                                style: const TextStyle(
                                  fontSize: 11,
                                  fontWeight: FontWeight.w600,
                                  color: Colors.black87,
                                ),
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 2),
                        Text(
                          _tr('kv_library_view_manage', 'View / Manage'),
                          style: const TextStyle(
                            fontSize: 11.5,
                            color: Color(0xFF4F46E5),
                            fontWeight: FontWeight.w500,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
        const SizedBox(width: 6),
        IconButton(
          onPressed: canClear ? onClearTap : null,
          tooltip: clearTooltip,
          icon: Icon(
            Icons.delete_outline_rounded,
            size: 20,
            color: canClear ? const Color(0xFFB91C1C) : Colors.black26,
          ),
          style: IconButton.styleFrom(
            backgroundColor: Colors.white.withValues(
              alpha: canClear ? 0.45 : 0.18,
            ),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(11),
            ),
          ),
        ),
      ],
    );
  }
}

/// Frosted modal bottom sheet allowing per-song inspection & deletion of
/// KandaVerso's cached lyrics and calibrated sync offsets.
class _KandaVersoLibrarySheet extends StatefulWidget {
  final MethodChannel platform;
  final int initialTabIndex;
  final ValueChanged<int> onCachedCountChanged;
  final ValueChanged<int> onOffsetsCountChanged;

  const _KandaVersoLibrarySheet({
    required this.platform,
    required this.initialTabIndex,
    required this.onCachedCountChanged,
    required this.onOffsetsCountChanged,
  });

  @override
  State<_KandaVersoLibrarySheet> createState() =>
      _KandaVersoLibrarySheetState();
}

class _KandaVersoLibrarySheetState extends State<_KandaVersoLibrarySheet> {
  late int _activeTab;
  bool _loading = true;
  List<Map<String, dynamic>> _cachedItems = [];
  List<Map<String, dynamic>> _offsetItems = [];
  final TextEditingController _searchController = TextEditingController();
  String _searchQuery = '';

  @override
  void initState() {
    super.initState();
    _activeTab = widget.initialTabIndex.clamp(0, 1);
    _loadBothLists();
  }

  @override
  void dispose() {
    _searchController.dispose();
    super.dispose();
  }

  List<Map<String, dynamic>> _filteredCachedItems() {
    final String q = _searchQuery.trim().toLowerCase();
    if (q.isEmpty) return _cachedItems;
    return _cachedItems.where((item) {
      final String title = (item['title'] ?? '').toString().toLowerCase();
      final String artist = (item['artist'] ?? '').toString().toLowerCase();
      final String source = _formatSourceLabel(
        (item['source'] ?? '').toString(),
      ).toLowerCase();
      final String syncType = (item['syncType'] ?? '').toString().toLowerCase();
      return title.contains(q) ||
          artist.contains(q) ||
          source.contains(q) ||
          syncType.contains(q);
    }).toList();
  }

  List<Map<String, dynamic>> _filteredOffsetItems() {
    final String q = _searchQuery.trim().toLowerCase();
    if (q.isEmpty) return _offsetItems;
    return _offsetItems.where((item) {
      final String title =
          (item['displayTitle'] ?? '').toString().toLowerCase();
      final String trackKey = (item['trackKey'] ?? '').toString().toLowerCase();
      final String appLabel = (item['appLabel'] ?? '').toString().toLowerCase();
      final String pkg = (item['packageName'] ?? '').toString().toLowerCase();
      return title.contains(q) ||
          trackKey.contains(q) ||
          appLabel.contains(q) ||
          pkg.contains(q);
    }).toList();
  }

  Future<void> _loadBothLists() async {
    setState(() => _loading = true);
    try {
      final results = await Future.wait<dynamic>([
        widget.platform.invokeMethod('getCachedLyricsList'),
        widget.platform.invokeMethod('getSavedOffsetsList'),
      ]);
      if (!mounted) return;
      final List<Map<String, dynamic>> cached = _castMapList(results[0]);
      final List<Map<String, dynamic>> offsets = _castMapList(results[1]);
      setState(() {
        _cachedItems = cached;
        _offsetItems = offsets;
        _loading = false;
      });
      widget.onCachedCountChanged(cached.length);
      widget.onOffsetsCountChanged(offsets.length);
    } catch (_) {
      if (mounted) {
        setState(() => _loading = false);
      }
    }
  }

  List<Map<String, dynamic>> _castMapList(dynamic raw) {
    if (raw is! List) return [];
    final List<Map<String, dynamic>> out = [];
    for (final item in raw) {
      if (item is Map) {
        out.add(item.map((k, v) => MapEntry(k.toString(), v)));
      }
    }
    return out;
  }

  Future<void> _deleteCachedItem(String cacheKey) async {
    try {
      final dynamic remaining = await widget.platform.invokeMethod(
        'deleteCachedLyric',
        {'cacheKey': cacheKey},
      );
      if (!mounted) return;
      setState(() {
        _cachedItems.removeWhere((e) => e['cacheKey'] == cacheKey);
      });
      final int count = (remaining as num?)?.toInt() ?? _cachedItems.length;
      widget.onCachedCountChanged(count);
    } catch (_) {}
  }

  Future<void> _deleteOffsetItem(String offsetKey) async {
    try {
      final dynamic remaining = await widget.platform.invokeMethod(
        'deleteSavedOffset',
        {'offsetKey': offsetKey},
      );
      if (!mounted) return;
      setState(() {
        _offsetItems.removeWhere((e) => e['offsetKey'] == offsetKey);
      });
      final int count = (remaining as num?)?.toInt() ?? _offsetItems.length;
      widget.onOffsetsCountChanged(count);
    } catch (_) {}
  }

  String _tr(String key, String fallback) {
    final AppLocalizations? loc = Localizations.of<AppLocalizations>(
      context,
      AppLocalizations,
    );
    if (loc == null) return fallback;
    final String translated = loc.translate(key);
    return translated == key ? fallback : translated;
  }

  String _trFmt(String key, String fallback, List<String> args) {
    String out = _tr(key, fallback);
    for (int i = 0; i < args.length; i++) {
      out = out.replaceAll('{$i}', args[i]);
    }
    return out;
  }

  String _formatSourceLabel(String raw) {
    switch (raw.toUpperCase()) {
      case 'LRC_RED':
      case 'BINIMUM_LRC_RED':
        return 'lrc.red';
      case 'BETTER_LYRICS':
        return 'BetterLyrics';
      case 'LRCLIB':
        return 'LRCLIB';
      case 'KUGOU':
        return 'KuGou';
      case 'NETEASE':
        return 'NetEase';
      case 'CUSTOM_LOCAL':
        return _tr('kv_source_local', 'Local');
      default:
        return raw;
    }
  }

  String _formatSyncPill(int displayLeadMs) {
    if (displayLeadMs == 0) {
      return _tr('kv_sync_pill_zero', 'Sync 0.0s');
    }
    final String sign = displayLeadMs > 0 ? '+' : '-';
    final double sec = displayLeadMs.abs() / 1000.0;
    return _trFmt('kv_sync_pill_signed', 'Sync {0}s', [
      '$sign${sec.toStringAsFixed(1)}',
    ]);
  }

  @override
  Widget build(BuildContext context) {
    final double maxH = MediaQuery.of(context).size.height * 0.78;
    final double keyboardInset = MediaQuery.of(context).viewInsets.bottom;
    return Padding(
      padding: EdgeInsets.only(bottom: keyboardInset),
      child: ClipRRect(
        borderRadius: const BorderRadius.vertical(top: Radius.circular(28)),
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: 20, sigmaY: 20),
          child: Container(
            constraints: BoxConstraints(maxHeight: maxH, minHeight: 280),
            decoration: BoxDecoration(
              color: const Color(0xF2F7F3FA),
              borderRadius: const BorderRadius.vertical(
                top: Radius.circular(28),
              ),
              border: Border(
                top: BorderSide(
                  color: Colors.white.withValues(alpha: 0.85),
                  width: 1.5,
                ),
              ),
            ),
            child: SafeArea(
              top: false,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const SizedBox(height: 10),
                  Container(
                    width: 38,
                    height: 4,
                    decoration: BoxDecoration(
                      color: Colors.black.withValues(alpha: 0.18),
                      borderRadius: BorderRadius.circular(2),
                    ),
                  ),
                  Padding(
                    padding: const EdgeInsets.fromLTRB(20, 14, 12, 10),
                    child: Row(
                      children: [
                        Expanded(
                          child: KandaVersoText(
                            _tr(
                              'kv_library_sheet_title',
                              'Manage KandaVerso Library',
                            ),
                            style: const TextStyle(
                              fontSize: 16.5,
                              fontWeight: FontWeight.bold,
                              color: Colors.black87,
                            ),
                          ),
                        ),
                        IconButton(
                          onPressed: () => Navigator.of(context).pop(),
                          icon: const Icon(Icons.close_rounded, size: 20),
                          color: Colors.black54,
                        ),
                      ],
                    ),
                  ),
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    child: Container(
                      padding: const EdgeInsets.all(4),
                      decoration: BoxDecoration(
                        color: Colors.black.withValues(alpha: 0.07),
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Row(
                        children: [
                          _buildTabPill(
                            index: 0,
                            label: _trFmt(
                              'kv_library_tab_cached',
                              'Cached ({0})',
                              [_cachedItems.length.toString()],
                            ),
                          ),
                          const SizedBox(width: 4),
                          _buildTabPill(
                            index: 1,
                            label: _trFmt(
                              'kv_library_tab_offsets',
                              'Sync Offsets ({0})',
                              [_offsetItems.length.toString()],
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    child: Container(
                      height: 40,
                      decoration: BoxDecoration(
                        color: Colors.white.withValues(alpha: 0.82),
                        borderRadius: BorderRadius.circular(13),
                        border: Border.all(
                          color: Colors.black.withValues(alpha: 0.08),
                        ),
                      ),
                      child: TextField(
                        controller: _searchController,
                        onChanged: (val) => setState(() => _searchQuery = val),
                        style: const TextStyle(
                          fontSize: 13.5,
                          color: Colors.black87,
                        ),
                        textInputAction: TextInputAction.search,
                        decoration: InputDecoration(
                          isDense: true,
                          border: InputBorder.none,
                          contentPadding: const EdgeInsets.symmetric(
                            vertical: 10,
                          ),
                          prefixIcon: const Icon(
                            Icons.search_rounded,
                            size: 19,
                            color: Colors.black45,
                          ),
                          suffixIcon: _searchQuery.isNotEmpty
                              ? IconButton(
                                  onPressed: () {
                                    _searchController.clear();
                                    setState(() => _searchQuery = '');
                                  },
                                  icon: const Icon(
                                    Icons.close_rounded,
                                    size: 17,
                                    color: Colors.black45,
                                  ),
                                  padding: EdgeInsets.zero,
                                )
                              : null,
                          hintText: _activeTab == 0
                              ? _tr(
                                  'kv_library_search_cached',
                                  'Search cached songs or artists...',
                                )
                              : _tr(
                                  'kv_library_search_offsets',
                                  'Search synced tracks or apps...',
                                ),
                          hintStyle: const TextStyle(
                            fontSize: 13,
                            color: Colors.black38,
                          ),
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  Flexible(
                    child: _loading
                        ? const Padding(
                            padding: EdgeInsets.all(36),
                            child: CircularProgressIndicator(
                              color: Color(0xFF4F46E5),
                            ),
                          )
                        : (_activeTab == 0
                              ? _buildCachedList()
                              : _buildOffsetsList()),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildTabPill({required int index, required String label}) {
    final bool selected = _activeTab == index;
    return Expanded(
      child: GestureDetector(
        onTap: () => setState(() => _activeTab = index),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 160),
          padding: const EdgeInsets.symmetric(vertical: 8),
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: selected ? const Color(0xFF4F46E5) : Colors.transparent,
            borderRadius: BorderRadius.circular(11),
          ),
          child: Text(
            label,
            style: TextStyle(
              fontSize: 13,
              fontWeight: FontWeight.w600,
              color: selected ? Colors.white : Colors.black87,
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildCachedList() {
    if (_cachedItems.isEmpty) {
      return _buildEmptyState(
        icon: Icons.music_off_rounded,
        title: _tr('kv_library_empty_cached_title', 'No cached lyrics yet'),
        subtitle: _tr(
          'kv_library_empty_cached_sub',
          'Songs fetched by KandaVerso will appear here for instant offline playback.',
        ),
      );
    }
    final List<Map<String, dynamic>> filtered = _filteredCachedItems();
    if (filtered.isEmpty) {
      return _buildEmptyState(
        icon: Icons.search_off_rounded,
        title: _tr('kv_library_empty_search_songs_title', 'No matching songs'),
        subtitle: _trFmt(
          'kv_library_empty_search_songs_sub',
          'No cached lyrics match "{0}".',
          [_searchQuery.trim()],
        ),
      );
    }
    return ListView.separated(
      padding: const EdgeInsets.fromLTRB(20, 4, 20, 20),
      shrinkWrap: true,
      itemCount: filtered.length,
      separatorBuilder: (_, _) => const SizedBox(height: 8),
      itemBuilder: (ctx, i) {
        final item = filtered[i];
        final String cacheKey = (item['cacheKey'] ?? '').toString();
        final String title =
            (item['title'] ?? _tr('kv_unknown', 'Unknown')).toString();
        final String artist = (item['artist'] ?? '').toString();
        final String source = _formatSourceLabel(
          (item['source'] ?? '').toString(),
        );
        final String syncType = (item['syncType'] ?? 'LINE')
            .toString()
            .toUpperCase();
        final bool isWord = syncType == 'WORD';

        return Container(
          padding: const EdgeInsets.fromLTRB(14, 10, 8, 10),
          decoration: BoxDecoration(
            color: Colors.white.withValues(alpha: 0.78),
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: Colors.black.withValues(alpha: 0.06)),
          ),
          child: Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        fontSize: 14,
                        fontWeight: FontWeight.w600,
                        color: Colors.black87,
                      ),
                    ),
                    if (artist.isNotEmpty) ...[
                      const SizedBox(height: 1),
                      Text(
                        artist,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          fontSize: 12,
                          color: Colors.black54,
                        ),
                      ),
                    ],
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 6,
                      runSpacing: 4,
                      children: [
                        _buildMiniPill(
                          text: source,
                          bg: Colors.black.withValues(alpha: 0.07),
                          fg: Colors.black87,
                        ),
                        _buildMiniPill(
                          text: syncType,
                          bg: isWord
                              ? const Color(0xFF4F46E5).withValues(alpha: 0.14)
                              : const Color(0xFF0D9488).withValues(alpha: 0.14),
                          fg: isWord
                              ? const Color(0xFF4338CA)
                              : const Color(0xFF0F766E),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              IconButton(
                onPressed: () => _deleteCachedItem(cacheKey),
                tooltip: _tr(
                  'kv_library_delete_cached_tooltip',
                  'Delete cached song',
                ),
                icon: const Icon(
                  Icons.delete_outline_rounded,
                  size: 20,
                  color: Color(0xFFB91C1C),
                ),
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _buildOffsetsList() {
    if (_offsetItems.isEmpty) {
      return _buildEmptyState(
        icon: Icons.tune_rounded,
        title: _tr(
          'kv_library_empty_offsets_title',
          'No calibrated tracks yet',
        ),
        subtitle: _tr(
          'kv_library_empty_offsets_sub',
          'Swipe right or left on Display 1 lyrics to calibrate and save per-track sync offsets.',
        ),
      );
    }
    final List<Map<String, dynamic>> filtered = _filteredOffsetItems();
    if (filtered.isEmpty) {
      return _buildEmptyState(
        icon: Icons.search_off_rounded,
        title: _tr(
          'kv_library_empty_search_tracks_title',
          'No matching tracks',
        ),
        subtitle: _trFmt(
          'kv_library_empty_search_tracks_sub',
          'No calibrated tracks match "{0}".',
          [_searchQuery.trim()],
        ),
      );
    }
    return ListView.separated(
      padding: const EdgeInsets.fromLTRB(20, 4, 20, 20),
      shrinkWrap: true,
      itemCount: filtered.length,
      separatorBuilder: (_, _) => const SizedBox(height: 8),
      itemBuilder: (ctx, i) {
        final item = filtered[i];
        final String offsetKey = (item['offsetKey'] ?? '').toString();
        final String title =
            (item['displayTitle'] ?? _tr('kv_unknown_track', 'Unknown Track'))
                .toString();
        final String appLabel =
            (item['appLabel'] ?? _tr('kv_app_music', 'Music')).toString();
        final int displayLeadMs = (item['displayLeadMs'] as num?)?.toInt() ?? 0;

        return Container(
          padding: const EdgeInsets.fromLTRB(14, 10, 8, 10),
          decoration: BoxDecoration(
            color: Colors.white.withValues(alpha: 0.78),
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: Colors.black.withValues(alpha: 0.06)),
          ),
          child: Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        fontSize: 14,
                        fontWeight: FontWeight.w600,
                        color: Colors.black87,
                      ),
                    ),
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 6,
                      runSpacing: 4,
                      children: [
                        _buildMiniPill(
                          text: appLabel,
                          bg: Colors.black.withValues(alpha: 0.07),
                          fg: Colors.black87,
                        ),
                        _buildMiniPill(
                          text: _formatSyncPill(displayLeadMs),
                          bg: const Color(0xFF4F46E5).withValues(alpha: 0.14),
                          fg: const Color(0xFF4338CA),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              IconButton(
                onPressed: () => _deleteOffsetItem(offsetKey),
                tooltip: _tr(
                  'kv_library_reset_offset_tooltip',
                  'Reset track sync offset',
                ),
                icon: const Icon(
                  Icons.restart_alt_rounded,
                  size: 20,
                  color: Color(0xFFB91C1C),
                ),
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _buildMiniPill({
    required String text,
    required Color bg,
    required Color fg,
  }) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2.5),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        text,
        style: TextStyle(
          fontSize: 11,
          fontWeight: FontWeight.w700,
          color: fg,
          fontFeatures: const [FontFeature.tabularFigures()],
        ),
      ),
    );
  }

  Widget _buildEmptyState({
    required IconData icon,
    required String title,
    required String subtitle,
  }) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 34),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 36, color: Colors.black38),
          const SizedBox(height: 10),
          Text(
            title,
            style: const TextStyle(
              fontSize: 14.5,
              fontWeight: FontWeight.w600,
              color: Colors.black87,
            ),
          ),
          const SizedBox(height: 4),
          KandaVersoText(
            subtitle,
            textAlign: TextAlign.center,
            style: const TextStyle(fontSize: 12, color: Colors.black54),
          ),
        ],
      ),
    );
  }
}

/// Gradient toggle switch matching MRSS's main settings UI aesthetic.
class _LyricsGradientSwitch extends StatelessWidget {
  final bool value;
  final ValueChanged<bool> onChanged;

  const _LyricsGradientSwitch({required this.value, required this.onChanged});

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: () => onChanged(!value),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 220),
        curve: Curves.easeOutCubic,
        width: 52,
        height: 30,
        padding: const EdgeInsets.all(3),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(15),
          gradient: value
              ? const LinearGradient(
                  colors: [Color(0xFF6366F1), Color(0xFFEC4899)],
                )
              : null,
          color: value ? null : Colors.black.withValues(alpha: 0.18),
        ),
        child: AnimatedAlign(
          duration: const Duration(milliseconds: 220),
          curve: Curves.easeOutCubic,
          alignment: value ? Alignment.centerRight : Alignment.centerLeft,
          child: Container(
            width: 24,
            height: 24,
            decoration: const BoxDecoration(
              shape: BoxShape.circle,
              color: Colors.white,
              boxShadow: [
                BoxShadow(
                  color: Color(0x28000000),
                  blurRadius: 4,
                  offset: Offset(0, 1.5),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
