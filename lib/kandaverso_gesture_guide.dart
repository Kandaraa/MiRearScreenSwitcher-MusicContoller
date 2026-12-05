import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/material.dart';

import 'kandaverso_brand_text.dart';
import 'l10n/app_localizations.dart';

/// Prompt 4.2: Procedural 6-Stage Interactive KandaVerso Display 1 Gesture Guide.
///
/// Renders a miniature Xiaomi 17 Pro Display 1 (904x572, 97px rounded bezel,
/// 296px left dual-camera cutout, mood-tinted ambient edge glow, real disco.png
/// toggle icon, and a crisp semi-transparent white vector hand pointer) playing
/// continuously through the full Open -> Control -> Exit lifecycle.
class KandaVersoGestureGuideSheet extends StatefulWidget {
  final List<Color> moodColors;
  final String moodLabel;

  const KandaVersoGestureGuideSheet({
    super.key,
    this.moodColors = const [
      Color(0xFF00F5FF),
      Color(0xFF6366F1),
      Color(0xFFA855F7),
    ],
    this.moodLabel = 'Auto',
  });

  static const int stageCount = 7;

  @override
  State<KandaVersoGestureGuideSheet> createState() =>
      _KandaVersoGestureGuideSheetState();
}

class _KandaVersoGestureGuideSheetState
    extends State<KandaVersoGestureGuideSheet>
    with SingleTickerProviderStateMixin {
  static const Duration _cycleDuration = Duration(seconds: 28);
  static const double _stageSpan = 1.0 / KandaVersoGestureGuideSheet.stageCount;

  late final AnimationController _controller;
  bool _isPlaying = true;
  bool _reducedMotion = false;
  int _staticStage = 0;

  List<Color> get _effectiveMoodColors {
    if (widget.moodColors.length >= 2) {
      return widget.moodColors;
    }
    if (widget.moodColors.length == 1) {
      return [widget.moodColors.first, const Color(0xFF6366F1)];
    }
    return const [
      Color(0xFF00F5FF),
      Color(0xFF6366F1),
      Color(0xFFA855F7),
    ];
  }

  @override
  void initState() {
    super.initState();
    _controller = AnimationController(vsync: this, duration: _cycleDuration);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final bool disableAnim = MediaQuery.disableAnimationsOf(context);
    if (disableAnim != _reducedMotion) {
      _reducedMotion = disableAnim;
      if (_reducedMotion) {
        _controller.stop();
        _isPlaying = false;
        _controller.value = (_staticStage + 0.56) * _stageSpan;
      } else if (!_controller.isAnimating && _isPlaying) {
        _controller.repeat();
      }
    } else if (!_reducedMotion && !_controller.isAnimating && _isPlaying) {
      _controller.repeat();
    }
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  int _currentStageIndex(double value) {
    if (_reducedMotion) return _staticStage;
    final int idx = (value * KandaVersoGestureGuideSheet.stageCount).floor();
    return idx.clamp(0, KandaVersoGestureGuideSheet.stageCount - 1);
  }

  double _currentStageProgress(double value, int stageIdx) {
    if (_reducedMotion) return 0.56;
    final double start = stageIdx * _stageSpan;
    return ((value - start) / _stageSpan).clamp(0.0, 1.0);
  }

  void _jumpToStage(int index) {
    final int clamped = index.clamp(
      0,
      KandaVersoGestureGuideSheet.stageCount - 1,
    );
    setState(() {
      _staticStage = clamped;
      if (_reducedMotion) {
        _controller.value = (clamped + 0.56) * _stageSpan;
      } else {
        _controller.value = clamped * _stageSpan + 0.0005;
        if (_isPlaying) {
          _controller.repeat();
        }
      }
    });
  }

  void _togglePlayPause() {
    if (_reducedMotion) {
      _jumpToStage((_staticStage + 1) % KandaVersoGestureGuideSheet.stageCount);
      return;
    }
    setState(() {
      _isPlaying = !_isPlaying;
      if (_isPlaying) {
        _controller.repeat();
      } else {
        _controller.stop();
      }
    });
  }

  String _tr(BuildContext context, String key, String fallback) {
    final AppLocalizations? loc = Localizations.of<AppLocalizations>(
      context,
      AppLocalizations,
    );
    if (loc == null) return fallback;
    final String translated = loc.translate(key);
    return translated == key ? fallback : translated;
  }

  String _stageShortLabel(BuildContext context, int idx) {
    switch (idx) {
      case 0:
        return _tr(context, 'kv_guide_step_1_short', 'Open');
      case 1:
        return _tr(context, 'kv_guide_step_2_short', 'Rings');
      case 2:
        return _tr(context, 'kv_guide_step_3_short', 'Play');
      case 3:
        return _tr(context, 'kv_guide_step_4_short', 'Sync');
      case 4:
        return _tr(context, 'kv_guide_step_5_short', 'Seek');
      case 5:
        return _tr(context, 'kv_guide_step_6_short', 'Tracks');
      case 6:
      default:
        return _tr(context, 'kv_guide_step_7_short', 'Exit');
    }
  }

  String _stageTitle(BuildContext context, int idx) {
    switch (idx) {
      case 0:
        return _tr(context, 'kv_guide_step_1_title', '1. Open KandaVerso');
      case 1:
        return _tr(
          context,
          'kv_guide_step_2_title',
          '2. Smart Dual Camera Rings',
        );
      case 2:
        return _tr(
          context,
          'kv_guide_step_3_title',
          '3. Tap Center to Play / Pause',
        );
      case 3:
        return _tr(
          context,
          'kv_guide_step_4_title',
          '4. Swipe to Sync & Tap Pill to Reset',
        );
      case 4:
        return _tr(
          context,
          'kv_guide_step_5_title',
          '5. Hold Left / Right Edges to Seek',
        );
      case 5:
        return _tr(
          context,
          'kv_guide_step_6_title',
          '6. Tap Bottom Corners for Prev / Next',
        );
      case 6:
      default:
        return _tr(context, 'kv_guide_step_7_title', '7. Tap Top-Right × to Exit');
    }
  }

  String _stageDescription(BuildContext context, int idx) {
    switch (idx) {
      case 0:
        return _tr(
          context,
          'kv_guide_step_1_desc',
          'Tap the disco ball icon next to the rear clock to launch KandaVerso.',
        );
      case 1:
        return _tr(
          context,
          'kv_guide_step_2_desc',
          'Top camera ring tracks live song progress; bottom camera ring shows your phone volume level.',
        );
      case 2:
        return _tr(
          context,
          'kv_guide_step_3_desc',
          'Single-tap the center lyric zone anytime to pause or resume playback.',
        );
      case 3:
        return _tr(
          context,
          'kv_guide_step_4_desc',
          'Swipe right/left to nudge lyrics forward or back; tap the top sync pill to reset to 0.0s.',
        );
      case 4:
        return _tr(
          context,
          'kv_guide_step_5_desc',
          'Press and hold the right or left edge (280ms) to scrub forward or backward with the top progress ring.',
        );
      case 5:
        return _tr(
          context,
          'kv_guide_step_6_desc',
          'Tap the subtle bottom-left |< or bottom-right >| corner icons anytime to skip to the previous or next track.',
        );
      case 6:
      default:
        return _tr(
          context,
          'kv_guide_step_7_desc',
          'Tap the minimal × in the top-right corner to return to the rear media controls.',
        );
    }
  }

  @override
  Widget build(BuildContext context) {
    final List<Color> colors = _effectiveMoodColors;
    final Color accent = colors.first;

    return ClipRRect(
      borderRadius: const BorderRadius.vertical(top: Radius.circular(28)),
      child: BackdropFilter(
        filter: ImageFilter.blur(sigmaX: 22, sigmaY: 22),
        child: Container(
          decoration: BoxDecoration(
            color: const Color(0xF5F6F2FA),
            borderRadius: const BorderRadius.vertical(top: Radius.circular(28)),
            border: Border(
              top: BorderSide(
                color: Colors.white.withValues(alpha: 0.9),
                width: 1.5,
              ),
            ),
          ),
          child: SafeArea(
            top: false,
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(18, 10, 18, 18),
              child: AnimatedBuilder(
                animation: _controller,
                builder: (context, _) {
                  final double val = _controller.value;
                  final int stage = _currentStageIndex(val);
                  final double t = _currentStageProgress(val, stage);
                  final _SimFrame frame = _SimFrame.compute(stage, t);

                  return Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Center(
                        child: Container(
                          width: 38,
                          height: 4,
                          decoration: BoxDecoration(
                            color: Colors.black.withValues(alpha: 0.18),
                            borderRadius: BorderRadius.circular(2),
                          ),
                        ),
                      ),
                      const SizedBox(height: 12),
                      Row(
                        children: [
                          Container(
                            width: 10,
                            height: 10,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              gradient: LinearGradient(colors: colors),
                            ),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: KandaVersoText(
                              _tr(
                                context,
                                'kv_guide_sheet_title',
                                'KandaVerso Gesture Guide',
                              ),
                              style: const TextStyle(
                                fontSize: 16.5,
                                fontWeight: FontWeight.bold,
                                color: Colors.black87,
                              ),
                            ),
                          ),
                          Container(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 8,
                              vertical: 3,
                            ),
                            decoration: BoxDecoration(
                              color: Colors.black.withValues(alpha: 0.06),
                              borderRadius: BorderRadius.circular(10),
                            ),
                            child: Text(
                              widget.moodLabel,
                              style: const TextStyle(
                                fontSize: 11,
                                fontWeight: FontWeight.w600,
                                color: Colors.black54,
                              ),
                            ),
                          ),
                          const SizedBox(width: 4),
                          IconButton(
                            onPressed: () => Navigator.of(context).pop(),
                            icon: const Icon(Icons.close_rounded, size: 20),
                            color: Colors.black54,
                            visualDensity: VisualDensity.compact,
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      // Top 6-segment story/reel progress bar
                      Row(
                        children: List.generate(
                          KandaVersoGestureGuideSheet.stageCount,
                          (i) {
                            final double fill = i < stage
                                ? 1.0
                                : (i == stage ? t : 0.0);
                            return Expanded(
                              child: Padding(
                                padding: EdgeInsets.only(
                                  right:
                                      i ==
                                          KandaVersoGestureGuideSheet
                                                  .stageCount -
                                              1
                                      ? 0
                                      : 5,
                                ),
                                child: GestureDetector(
                                  onTap: () => _jumpToStage(i),
                                  child: ClipRRect(
                                    borderRadius: BorderRadius.circular(3),
                                    child: Container(
                                      height: 4,
                                      color: Colors.black.withValues(
                                        alpha: 0.12,
                                      ),
                                      alignment: Alignment.centerLeft,
                                      child: FractionallySizedBox(
                                        widthFactor: fill.clamp(0.0, 1.0),
                                        child: Container(
                                          decoration: BoxDecoration(
                                            gradient: LinearGradient(
                                              colors: colors,
                                            ),
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                            );
                          },
                        ),
                      ),
                      const SizedBox(height: 14),
                      // Live miniature Xiaomi 17 Pro Display 1 (904x572)
                      _buildMiniDisplay1(frame, colors),
                      const SizedBox(height: 14),
                      // Synced stage title & concise explanation
                      AnimatedSwitcher(
                        duration: const Duration(milliseconds: 220),
                        child: Column(
                          key: ValueKey<int>(stage),
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            KandaVersoText(
                              _stageTitle(context, stage),
                              style: const TextStyle(
                                fontSize: 15,
                                fontWeight: FontWeight.bold,
                                color: Colors.black87,
                              ),
                            ),
                            const SizedBox(height: 4),
                            KandaVersoText(
                              _stageDescription(context, stage),
                              style: const TextStyle(
                                fontSize: 12.5,
                                height: 1.35,
                                color: Colors.black54,
                              ),
                            ),
                          ],
                        ),
                      ),
                      const SizedBox(height: 14),
                      // Tappable 6-step chip strip
                      SingleChildScrollView(
                        scrollDirection: Axis.horizontal,
                        child: Row(
                          children: List.generate(
                            KandaVersoGestureGuideSheet.stageCount,
                            (i) {
                              final bool selected = i == stage;
                              return Padding(
                                padding: EdgeInsets.only(
                                  right:
                                      i ==
                                          KandaVersoGestureGuideSheet
                                                  .stageCount -
                                              1
                                      ? 0
                                      : 6,
                                ),
                                child: GestureDetector(
                                  key: ValueKey<String>('kv_guide_step_$i'),
                                  onTap: () => _jumpToStage(i),
                                  child: AnimatedContainer(
                                    duration: const Duration(milliseconds: 160),
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 10,
                                      vertical: 6,
                                    ),
                                    decoration: BoxDecoration(
                                      color: selected
                                          ? const Color(0xFF151822)
                                          : Colors.white.withValues(alpha: 0.7),
                                      borderRadius: BorderRadius.circular(12),
                                      border: Border.all(
                                        color: selected
                                            ? accent
                                            : Colors.black.withValues(
                                                alpha: 0.08,
                                              ),
                                        width: selected ? 1.4 : 1.0,
                                      ),
                                    ),
                                    child: Text(
                                      '${i + 1} · ${_stageShortLabel(context, i)}',
                                      style: TextStyle(
                                        fontSize: 11.5,
                                        fontWeight: FontWeight.w600,
                                        color: selected
                                            ? Colors.white
                                            : Colors.black87,
                                      ),
                                    ),
                                  ),
                                ),
                              );
                            },
                          ),
                        ),
                      ),
                      const SizedBox(height: 14),
                      // Playback & Done controls
                      Row(
                        children: [
                          _buildControlIconButton(
                            key: const ValueKey<String>('kv_guide_prev'),
                            icon: Icons.skip_previous_rounded,
                            tooltip: 'Previous step',
                            onTap: () => _jumpToStage(
                              (stage - 1 + KandaVersoGestureGuideSheet.stageCount) %
                                  KandaVersoGestureGuideSheet.stageCount,
                            ),
                          ),
                          const SizedBox(width: 8),
                          _buildControlIconButton(
                            key: const ValueKey<String>('kv_guide_play_pause'),
                            icon: _isPlaying
                                ? Icons.pause_rounded
                                : Icons.play_arrow_rounded,
                            tooltip: _isPlaying ? 'Pause' : 'Play',
                            onTap: _togglePlayPause,
                          ),
                          const SizedBox(width: 8),
                          _buildControlIconButton(
                            key: const ValueKey<String>('kv_guide_next'),
                            icon: Icons.skip_next_rounded,
                            tooltip: 'Next step',
                            onTap: () => _jumpToStage(
                              (stage + 1) %
                                  KandaVersoGestureGuideSheet.stageCount,
                            ),
                          ),
                          const Spacer(),
                          FilledButton(
                            onPressed: () => Navigator.of(context).pop(),
                            style: FilledButton.styleFrom(
                              backgroundColor: const Color(0xFF4F46E5),
                              foregroundColor: Colors.white,
                              shape: RoundedRectangleBorder(
                                borderRadius: BorderRadius.circular(14),
                              ),
                              padding: const EdgeInsets.symmetric(
                                horizontal: 20,
                                vertical: 10,
                              ),
                            ),
                            child: Text(
                              _tr(context, 'kv_guide_done', 'Done'),
                              style: const TextStyle(
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ],
                  );
                },
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildControlIconButton({
    Key? key,
    required IconData icon,
    required String tooltip,
    required VoidCallback onTap,
  }) {
    return IconButton(
      key: key,
      onPressed: onTap,
      tooltip: tooltip,
      icon: Icon(icon, size: 20, color: Colors.black87),
      style: IconButton.styleFrom(
        backgroundColor: Colors.white.withValues(alpha: 0.78),
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(12),
          side: BorderSide(color: Colors.black.withValues(alpha: 0.08)),
        ),
      ),
    );
  }

  Widget _buildMiniDisplay1(_SimFrame frame, List<Color> moodColors) {
    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 420),
        child: Container(
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(30),
            boxShadow: [
              BoxShadow(
                color: moodColors.first.withValues(
                  alpha: 0.14 + 0.18 * frame.lyricsLayerOpacity,
                ),
                blurRadius: 18,
                spreadRadius: 1,
              ),
              BoxShadow(
                color: Colors.black.withValues(alpha: 0.25),
                blurRadius: 16,
                offset: const Offset(0, 8),
              ),
            ],
          ),
          child: AspectRatio(
            aspectRatio: 904 / 572,
            child: LayoutBuilder(
              builder: (context, constraints) {
                final double w = constraints.maxWidth;
                final double h = constraints.maxHeight;
                final double cornerR = h * (97.0 / 572.0);
                final double mainOpacity = (1.0 - frame.lyricsLayerOpacity)
                    .clamp(0.0, 1.0);
                // Position of the real disco.png button in the Rear Main Music Widget
                final double discoSize = h * 0.17;
                final double discoCenterX = w * 0.815;
                final double discoCenterY = h * 0.155;

                return Container(
                  padding: const EdgeInsets.all(3),
                  decoration: BoxDecoration(
                    color: const Color(0xFF1A1C22),
                    borderRadius: BorderRadius.circular(cornerR + 3),
                    border: Border.all(
                      color: Colors.white.withValues(alpha: 0.22),
                      width: 1,
                    ),
                  ),
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(cornerR),
                    child: Stack(
                      fit: StackFit.expand,
                      children: [
                        // 1. Procedural Display 1 base + Main Rear Music Widget + KandaVerso OLED canvas
                        CustomPaint(
                          painter: _Display1ScenePainter(
                            frame: frame,
                            moodColors: moodColors,
                          ),
                        ),
                        // 2. Real assets/disco.png button on the Main Rear Music Widget layer
                        if (mainOpacity > 0.02)
                          Positioned(
                            left: discoCenterX - discoSize * 0.5,
                            top: discoCenterY - discoSize * 0.5,
                            width: discoSize,
                            height: discoSize,
                            child: Opacity(
                              opacity: mainOpacity,
                              child: Transform.scale(
                                scale: frame.discoScale,
                                child: Image.asset(
                                  'assets/disco.png',
                                  fit: BoxFit.contain,
                                  errorBuilder: (_, _, _) => const Icon(
                                    Icons.album_rounded,
                                    color: Color(0xFFEC4899),
                                  ),
                                ),
                              ),
                            ),
                          ),
                        // 3. Translucent white vector pointing hand, ripples, trails & hold charge ring
                        CustomPaint(
                          painter: _HandPointerPainter(
                            frame: frame,
                            accentColor: moodColors.first,
                          ),
                        ),
                      ],
                    ),
                  ),
                );
              },
            ),
          ),
        ),
      ),
    );
  }
}

/// Normalized animation frame state for the 6-stage procedural choreography.
class _SimFrame {
  final int stage;
  final double stageT;
  final double lyricsLayerOpacity; // 0 = Main Music Widget, 1 = KandaVerso OLED
  final double discoScale;
  final double songProgress; // 0..1 sweeping TOP camera ring
  final double volumeLevel; // 0..1 sweeping BOTTOM camera ring
  final bool highlightCameraRings;
  final double cameraCalloutPulse;
  final int activeWordIndex; // 0..4 in demo lyric line
  final double wordSweepProgress; // 0..1
  final bool isPaused;
  final double glowRotationRad;
  final double beatPulse;

  // Center play/pause flash
  final double flashOpacity; // 0..1
  final bool flashShowsPause;

  // Top transient pill ("Sync +1.5s", "01:42 / 03:26 »", etc.)
  final String topPillText;
  final double topPillOpacity;
  final bool topPillHighlight;

  // Zone guide hints
  final bool highlightCenterZone;
  final int highlightSideZone; // -1 = left 25%, +1 = right 25%, 0 = none
  final int highlightCornerNav; // -1 = bottom-left Prev, +1 = bottom-right Next, 0 = none
  final double cornerNavBoost; // 0..1 tap brightness boost on active corner icon

  // Hand pointer (normalized Display 1 coordinates: x in 0..1, y in 0..1)
  final Offset handPos;
  final double handOpacity;
  final double handScale;
  final double tapRippleProgress; // 0..1, <= 0 hidden
  final Offset tapRipplePos;
  final Offset? dragTrailStart;
  final Offset? dragTrailEnd;
  final double dragTrailOpacity;
  final double holdChargeProgress; // 0..1, <= 0 hidden
  final bool holdAccelerating;

  const _SimFrame({
    required this.stage,
    required this.stageT,
    required this.lyricsLayerOpacity,
    required this.discoScale,
    required this.songProgress,
    required this.volumeLevel,
    required this.highlightCameraRings,
    required this.cameraCalloutPulse,
    required this.activeWordIndex,
    required this.wordSweepProgress,
    required this.isPaused,
    required this.glowRotationRad,
    required this.beatPulse,
    required this.flashOpacity,
    required this.flashShowsPause,
    required this.topPillText,
    required this.topPillOpacity,
    required this.topPillHighlight,
    required this.highlightCenterZone,
    required this.highlightSideZone,
    required this.highlightCornerNav,
    required this.cornerNavBoost,
    required this.handPos,
    required this.handOpacity,
    required this.handScale,
    required this.tapRippleProgress,
    required this.tapRipplePos,
    required this.dragTrailStart,
    required this.dragTrailEnd,
    required this.dragTrailOpacity,
    required this.holdChargeProgress,
    required this.holdAccelerating,
  });

  static double _ease(double x) {
    final double c = x.clamp(0.0, 1.0);
    return c * c * (3.0 - 2.0 * c);
  }

  static double _lerp(double a, double b, double t) => a + (b - a) * t;

  static Offset _lerpOffset(Offset a, Offset b, double t) =>
      Offset(_lerp(a.dx, b.dx, t), _lerp(a.dy, b.dy, t));

  static String _formatClock(double secFloat) {
    final int s = secFloat.round().clamp(0, 206);
    final int m = s ~/ 60;
    final int r = s % 60;
    return '${m.toString().padLeft(2, '0')}:${r.toString().padLeft(2, '0')}';
  }

  static _SimFrame compute(int stage, double t) {
    // Key normalized landmarks on Display 1 (904x572, left 32.7% camera cutout)
    const Offset discoPos = Offset(0.815, 0.155);
    const Offset centerSafe = Offset(0.66, 0.54);
    const Offset topPillPos = Offset(0.66, 0.145);
    const Offset closeXPos = Offset(0.942, 0.095);
    const Offset rightSeekPos = Offset(0.875, 0.54);
    const Offset leftSeekPos = Offset(0.435, 0.54);
    const Offset bottomRightNextPos = Offset(0.935, 0.905);
    const Offset bottomLeftPrevPos = Offset(0.402, 0.905);
    const Offset restPos = Offset(0.76, 0.84);

    double lyricsOpacity = 1.0;
    double discoScale = 1.0;
    double songProgress = 0.35;
    double volumeLevel = 0.68;
    bool highlightRings = false;
    double ringPulse = 0.0;
    int activeWord = 2;
    double wordSweep = 0.6;
    bool paused = false;
    double glowRot = (stage + t) * 1.4;
    double beat = 0.5 + 0.5 * math.sin((stage + t) * math.pi * 6.0);

    double flashOpacity = 0.0;
    bool flashPause = true;
    String pillText = '';
    double pillOpacity = 0.0;
    bool pillHighlight = false;
    bool showCenterZone = false;
    int showSideZone = 0;
    int showCornerNav = 0;
    double cornerNavBoost = 0.0;

    Offset handPos = restPos;
    double handOpacity = 1.0;
    double handScale = 1.0;
    double ripple = 0.0;
    Offset ripplePos = centerSafe;
    Offset? trailStart;
    Offset? trailEnd;
    double trailOpacity = 0.0;
    double holdCharge = 0.0;
    bool holdAccel = false;

    switch (stage) {
      case 0:
        // Stage 1: Open KandaVerso (Main Music Widget -> tap disco.png -> OLED lyrics)
        songProgress = _lerp(0.16, 0.24, t);
        if (t < 0.36) {
          lyricsOpacity = 0.0;
          final double p = _ease(t / 0.36);
          handPos = _lerpOffset(const Offset(0.64, 0.80), discoPos, p);
          handOpacity = _ease((t / 0.14).clamp(0.0, 1.0));
        } else if (t < 0.54) {
          final double p = (t - 0.36) / 0.18;
          handPos = discoPos;
          handScale = p < 0.5 ? _lerp(1.0, 0.86, p * 2.0) : _lerp(0.86, 1.0, (p - 0.5) * 2.0);
          discoScale = p < 0.5 ? _lerp(1.0, 0.88, p * 2.0) : _lerp(0.88, 1.14, (p - 0.5) * 2.0);
          ripple = p;
          ripplePos = discoPos;
          lyricsOpacity = _ease(((t - 0.44) / 0.24).clamp(0.0, 1.0));
        } else {
          final double p = _ease((t - 0.54) / 0.46);
          lyricsOpacity = _ease(((t - 0.44) / 0.24).clamp(0.0, 1.0));
          handPos = _lerpOffset(discoPos, restPos, p);
          handOpacity = 1.0 - _ease(((t - 0.72) / 0.28).clamp(0.0, 1.0));
          activeWord = (t > 0.78) ? 1 : 0;
          wordSweep = ((t - 0.55) / 0.45).clamp(0.0, 1.0);
        }
        break;

      case 1:
        // Stage 2: Smart Dual Camera Rings (Top = Song Progress, Bottom = Live Phone Volume)
        lyricsOpacity = 1.0;
        highlightRings = true;
        ringPulse = (t * 2.0) % 1.0;
        songProgress = _lerp(0.24, 0.62, _ease(t));
        // Demonstrate live hardware volume changes on the bottom ring independently
        if (t < 0.55) {
          volumeLevel = _lerp(0.32, 0.88, _ease(t / 0.55));
        } else {
          volumeLevel = _lerp(0.88, 0.64, _ease((t - 0.55) / 0.45));
        }
        final double wordFloat = t * 4.99;
        activeWord = wordFloat.floor().clamp(0, 4);
        wordSweep = wordFloat - activeWord;
        handOpacity = 0.0;
        break;

      case 2:
        // Stage 3: Tap Center to Play / Pause
        lyricsOpacity = 1.0;
        showCenterZone = true;
        if (t < 0.22) {
          final double p = _ease(t / 0.22);
          handPos = _lerpOffset(restPos, centerSafe, p);
          handOpacity = _ease((t / 0.12).clamp(0.0, 1.0));
          songProgress = _lerp(0.38, 0.43, p);
          activeWord = 1;
          wordSweep = p;
        } else if (t < 0.54) {
          // First tap -> Pause
          final double p = (t - 0.22) / 0.32;
          handPos = centerSafe;
          paused = true;
          beat = 0.06;
          songProgress = 0.43;
          glowRot = 2.6;
          activeWord = 1;
          wordSweep = 1.0;
          if (p < 0.35) {
            final double tp = p / 0.35;
            handScale = tp < 0.5
                ? _lerp(1.0, 0.86, tp * 2.0)
                : _lerp(0.86, 1.0, (tp - 0.5) * 2.0);
            ripple = tp;
            ripplePos = centerSafe;
          }
          flashPause = true;
          flashOpacity = (1.0 - p).clamp(0.0, 1.0);
        } else if (t < 0.86) {
          // Second tap -> Play
          final double p = (t - 0.54) / 0.32;
          handPos = centerSafe;
          paused = false;
          songProgress = _lerp(0.43, 0.50, p);
          activeWord = p > 0.45 ? 3 : 2;
          wordSweep = (p * 2.0) % 1.0;
          if (p < 0.35) {
            final double tp = p / 0.35;
            handScale = tp < 0.5
                ? _lerp(1.0, 0.86, tp * 2.0)
                : _lerp(0.86, 1.0, (tp - 0.5) * 2.0);
            ripple = tp;
            ripplePos = centerSafe;
          }
          flashPause = false;
          flashOpacity = (1.0 - p).clamp(0.0, 1.0);
        } else {
          final double p = _ease((t - 0.86) / 0.14);
          handPos = _lerpOffset(centerSafe, restPos, p);
          handOpacity = 1.0 - p;
          songProgress = _lerp(0.50, 0.53, p);
          activeWord = 3;
        }
        break;

      case 3:
        // Stage 4: Swipe Right (+1.5s) -> Swipe Left (-0.8s) -> Tap Pill (Reset 0.0s)
        lyricsOpacity = 1.0;
        songProgress = 0.48;
        const Offset dragLeft = Offset(0.50, 0.56);
        const Offset dragRight = Offset(0.82, 0.56);
        if (t < 0.34) {
          // Swipe RIGHT -> Sync +1.5s
          final double p = _ease(t / 0.34);
          handPos = _lerpOffset(dragLeft, dragRight, p);
          handScale = 0.92;
          trailStart = dragLeft;
          trailEnd = handPos;
          trailOpacity = math.sin(p * math.pi).clamp(0.0, 1.0);
          final double lead = _lerp(0.0, 1.5, p);
          pillText = 'Sync +${lead.toStringAsFixed(1)}s';
          pillOpacity = 1.0;
          pillHighlight = true;
          activeWord = p < 0.35 ? 1 : (p < 0.7 ? 2 : 4);
          wordSweep = 0.85;
        } else if (t < 0.68) {
          // Swipe LEFT -> Sync -0.8s
          final double p = _ease((t - 0.34) / 0.34);
          handPos = _lerpOffset(dragRight, dragLeft, p);
          handScale = 0.92;
          trailStart = dragRight;
          trailEnd = handPos;
          trailOpacity = math.sin(p * math.pi).clamp(0.0, 1.0);
          final double lead = _lerp(1.5, -0.8, p);
          final String sign = lead >= 0 ? '+' : '-';
          pillText = 'Sync $sign${lead.abs().toStringAsFixed(1)}s';
          pillOpacity = 1.0;
          pillHighlight = true;
          activeWord = p < 0.4 ? 3 : (p < 0.75 ? 1 : 0);
          wordSweep = 0.75;
        } else {
          // Glide up & Tap top pill -> resets to Sync 0.0s
          final double p = (t - 0.68) / 0.32;
          if (p < 0.45) {
            handPos = _lerpOffset(dragLeft, topPillPos, _ease(p / 0.45));
            pillText = 'Sync -0.8s';
            pillOpacity = 1.0;
            pillHighlight = false;
            activeWord = 0;
          } else {
            final double tp = (p - 0.45) / 0.55;
            handPos = topPillPos;
            handScale = tp < 0.35
                ? _lerp(1.0, 0.86, tp / 0.35)
                : _lerp(0.86, 1.0, ((tp - 0.35) / 0.4).clamp(0.0, 1.0));
            ripple = (tp / 0.65).clamp(0.0, 1.0);
            ripplePos = topPillPos;
            pillText = 'Sync 0.0s';
            pillOpacity = 1.0;
            pillHighlight = tp < 0.55;
            activeWord = 2;
            wordSweep = 0.65;
          }
        }
        break;

      case 4:
        // Stage 5: Hold Right Edge (Seek Forward) -> Hold Left Edge (Seek Backward)
        lyricsOpacity = 1.0;
        if (t < 0.50) {
          final double p = t / 0.50;
          showSideZone = 1;
          if (p < 0.16) {
            handPos = _lerpOffset(restPos, rightSeekPos, _ease(p / 0.16));
            songProgress = 0.44;
            activeWord = 1;
          } else {
            final double hp = (p - 0.16) / 0.84;
            handPos = rightSeekPos;
            handScale = 0.90;
            holdCharge = (hp / 0.30).clamp(0.0, 1.0);
            holdAccel = hp >= 0.30;
            final double seekFrac = ((hp - 0.25) / 0.75).clamp(0.0, 1.0);
            final double curSec = _lerp(90.0, 118.0, seekFrac);
            songProgress = (curSec / 206.0).clamp(0.0, 1.0);
            pillText = '${_formatClock(curSec)} / 03:26 »';
            pillOpacity = holdAccel ? 1.0 : (holdCharge * 0.7);
            pillHighlight = holdAccel;
            activeWord = (1 + (seekFrac * 3.9)).floor().clamp(0, 4);
            wordSweep = 0.8;
          }
        } else {
          final double p = (t - 0.50) / 0.50;
          showSideZone = -1;
          if (p < 0.18) {
            handPos = _lerpOffset(rightSeekPos, leftSeekPos, _ease(p / 0.18));
            songProgress = 118.0 / 206.0;
            activeWord = 4;
          } else {
            final double hp = (p - 0.18) / 0.82;
            handPos = leftSeekPos;
            handScale = 0.90;
            holdCharge = (hp / 0.30).clamp(0.0, 1.0);
            holdAccel = hp >= 0.30;
            final double seekFrac = ((hp - 0.25) / 0.75).clamp(0.0, 1.0);
            final double curSec = _lerp(118.0, 82.0, seekFrac);
            songProgress = (curSec / 206.0).clamp(0.0, 1.0);
            pillText = '« ${_formatClock(curSec)} / 03:26';
            pillOpacity = holdAccel ? 1.0 : (holdCharge * 0.7);
            pillHighlight = holdAccel;
            activeWord = (4 - (seekFrac * 3.9)).floor().clamp(0, 4);
            wordSweep = 0.5;
          }
        }
        break;

      case 5:
        // Stage 6: Tap Bottom-Right >| (Next Track) -> Tap Bottom-Left |< (Previous Track)
        lyricsOpacity = 1.0;
        if (t < 0.50) {
          final double p = t / 0.50;
          showCornerNav = 1;
          if (p < 0.34) {
            handPos = _lerpOffset(centerSafe, bottomRightNextPos, _ease(p / 0.34));
            handOpacity = _ease((p / 0.16).clamp(0.0, 1.0));
            songProgress = _lerp(0.54, 0.58, p / 0.34);
            activeWord = 3;
          } else if (p < 0.68) {
            final double tp = (p - 0.34) / 0.34;
            handPos = bottomRightNextPos;
            handScale = tp < 0.45
                ? _lerp(1.0, 0.86, tp / 0.45)
                : _lerp(0.86, 1.0, (tp - 0.45) / 0.55);
            ripple = tp;
            ripplePos = bottomRightNextPos;
            cornerNavBoost = (1.0 - tp).clamp(0.0, 1.0);
            songProgress = tp < 0.35 ? 0.58 : _lerp(0.05, 0.12, (tp - 0.35) / 0.65);
            activeWord = tp < 0.35 ? 3 : 0;
            wordSweep = tp < 0.35 ? 0.8 : ((tp - 0.35) / 0.65).clamp(0.0, 1.0);
          } else {
            final double mp = (p - 0.68) / 0.32;
            handPos = _lerpOffset(bottomRightNextPos, bottomLeftPrevPos, _ease(mp));
            songProgress = _lerp(0.12, 0.16, mp);
            activeWord = 1;
          }
        } else {
          final double p = (t - 0.50) / 0.50;
          showCornerNav = -1;
          if (p < 0.24) {
            handPos = bottomLeftPrevPos;
            songProgress = 0.16;
            activeWord = 1;
          } else if (p < 0.68) {
            final double tp = (p - 0.24) / 0.44;
            handPos = bottomLeftPrevPos;
            handScale = tp < 0.45
                ? _lerp(1.0, 0.86, tp / 0.45)
                : _lerp(0.86, 1.0, (tp - 0.45) / 0.55);
            ripple = tp;
            ripplePos = bottomLeftPrevPos;
            cornerNavBoost = (1.0 - tp).clamp(0.0, 1.0);
            songProgress = tp < 0.30 ? 0.16 : _lerp(0.52, 0.56, (tp - 0.30) / 0.70);
            activeWord = tp < 0.30 ? 1 : 2;
            wordSweep = 0.6;
          } else {
            final double ep = _ease((p - 0.68) / 0.32);
            handPos = _lerpOffset(bottomLeftPrevPos, restPos, ep);
            handOpacity = 1.0 - ep;
            songProgress = 0.56;
            activeWord = 2;
          }
        }
        break;

      case 6:
      default:
        // Stage 7: Tap Top-Right × to Exit back to Rear Main Music Widget
        songProgress = 0.56;
        if (t < 0.36) {
          final double p = _ease(t / 0.36);
          lyricsOpacity = 1.0;
          handPos = _lerpOffset(const Offset(0.68, 0.74), closeXPos, p);
          handOpacity = _ease((t / 0.14).clamp(0.0, 1.0));
          activeWord = 2;
        } else if (t < 0.56) {
          final double p = (t - 0.36) / 0.20;
          handPos = closeXPos;
          handScale = p < 0.5
              ? _lerp(1.0, 0.86, p * 2.0)
              : _lerp(0.86, 1.0, (p - 0.5) * 2.0);
          ripple = p;
          ripplePos = closeXPos;
          lyricsOpacity = 1.0 - _ease(((t - 0.45) / 0.24).clamp(0.0, 1.0));
        } else {
          final double p = _ease((t - 0.56) / 0.44);
          lyricsOpacity = 1.0 - _ease(((t - 0.45) / 0.24).clamp(0.0, 1.0));
          handPos = _lerpOffset(closeXPos, restPos, p);
          handOpacity = 1.0 - _ease(((t - 0.72) / 0.28).clamp(0.0, 1.0));
        }
        break;
    }

    return _SimFrame(
      stage: stage,
      stageT: t,
      lyricsLayerOpacity: lyricsOpacity.clamp(0.0, 1.0),
      discoScale: discoScale,
      songProgress: songProgress.clamp(0.0, 1.0),
      volumeLevel: volumeLevel.clamp(0.0, 1.0),
      highlightCameraRings: highlightRings,
      cameraCalloutPulse: ringPulse,
      activeWordIndex: activeWord,
      wordSweepProgress: wordSweep.clamp(0.0, 1.0),
      isPaused: paused,
      glowRotationRad: glowRot,
      beatPulse: beat,
      flashOpacity: flashOpacity,
      flashShowsPause: flashPause,
      topPillText: pillText,
      topPillOpacity: pillOpacity,
      topPillHighlight: pillHighlight,
      highlightCenterZone: showCenterZone,
      highlightSideZone: showSideZone,
      highlightCornerNav: showCornerNav,
      cornerNavBoost: cornerNavBoost,
      handPos: handPos,
      handOpacity: handOpacity.clamp(0.0, 1.0),
      handScale: handScale,
      tapRippleProgress: ripple,
      tapRipplePos: ripplePos,
      dragTrailStart: trailStart,
      dragTrailEnd: trailEnd,
      dragTrailOpacity: trailOpacity,
      holdChargeProgress: holdCharge,
      holdAccelerating: holdAccel,
    );
  }
}

/// Paints the miniature Xiaomi 17 Pro Display 1 (both Main Rear Music Widget
/// and KandaVerso dark OLED kinetic lyrics overlay + dual camera cutout & rings).
class _Display1ScenePainter extends CustomPainter {
  final _SimFrame frame;
  final List<Color> moodColors;

  static const List<String> _demoWords = [
    'Lights',
    'glow',
    'across',
    'the',
    'night',
  ];

  const _Display1ScenePainter({
    required this.frame,
    required this.moodColors,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final double w = size.width;
    final double h = size.height;
    final double cutoutW = w * (296.0 / 904.0);
    final double safeLeft = cutoutW + w * 0.04;
    final double safeRight = w * 0.945;
    final double safeWidth = safeRight - safeLeft;
    final double safeCenterX = (safeLeft + safeRight) * 0.5;
    final double cornerR = h * (97.0 / 572.0);
    final Color primary = moodColors.first;
    final Color secondary = moodColors.length > 1 ? moodColors[1] : primary;

    // 1. Main Rear Music Widget layer (visible in Stage 1 & Stage 6)
    final double mainAlpha = (1.0 - frame.lyricsLayerOpacity).clamp(0.0, 1.0);
    if (mainAlpha > 0.01) {
      _paintMainMusicWidget(
        canvas,
        size,
        safeLeft,
        safeRight,
        safeCenterX,
        primary,
        secondary,
        mainAlpha,
      );
    }

    // 2. KandaVerso pure-OLED overlay layer
    final double lyAlpha = frame.lyricsLayerOpacity;
    if (lyAlpha > 0.01) {
      canvas.drawRect(
        Offset.zero & size,
        Paint()..color = Colors.black.withValues(alpha: lyAlpha),
      );
      _paintAmbientEdgeGlow(canvas, size, cornerR, lyAlpha);
      _paintZoneGuides(canvas, size, safeLeft, safeRight, primary, lyAlpha);
      _paintKineticLyrics(
        canvas,
        size,
        safeLeft,
        safeRight,
        safeWidth,
        safeCenterX,
        primary,
        secondary,
        lyAlpha,
      );
      _paintTopRightMinimalX(canvas, size, lyAlpha);
      _paintBottomCornerTrackIcons(
        canvas,
        size,
        safeLeft,
        primary,
        lyAlpha,
      );
      if (frame.topPillOpacity > 0.01 && frame.topPillText.isNotEmpty) {
        _paintTopPill(canvas, size, safeCenterX, primary, lyAlpha);
      }
      if (frame.flashOpacity > 0.01) {
        _paintCenterPlayPauseFlash(
          canvas,
          Offset(safeCenterX, h * 0.52),
          h * 0.105,
          primary,
          frame.flashOpacity * lyAlpha,
          frame.flashShowsPause,
        );
      }
    }

    // 3. Physical Dual Camera Lenses + Glowing Dual Progress Rings
    _paintDualCamerasAndRings(
      canvas,
      size,
      cutoutW,
      primary,
      secondary,
      lyAlpha,
    );
  }

  void _paintMainMusicWidget(
    Canvas canvas,
    Size size,
    double safeLeft,
    double safeRight,
    double safeCenterX,
    Color primary,
    Color secondary,
    double alpha,
  ) {
    final double w = size.width;
    final double h = size.height;
    final Rect full = Offset.zero & size;

    // Simulated blurred album art gradient backdrop
    final Paint bgPaint = Paint()
      ..shader = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [
          Color.lerp(const Color(0xFF1F1638), primary, 0.35)!
              .withValues(alpha: alpha),
          Color.lerp(const Color(0xFF121828), secondary, 0.28)!
              .withValues(alpha: alpha),
          const Color(0xFF0A0C12).withValues(alpha: alpha),
        ],
      ).createShader(full);
    canvas.drawRect(full, bgPaint);

    // Header row: app badge + "Music" + clock "14:26" (disco.png sits at x=0.815)
    final double headerY = h * 0.155;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(
          center: Offset(safeLeft + h * 0.04, headerY),
          width: h * 0.085,
          height: h * 0.085,
        ),
        Radius.circular(h * 0.022),
      ),
      Paint()..color = const Color(0xFF22C55E).withValues(alpha: 0.9 * alpha),
    );
    _drawText(
      canvas,
      'Music',
      Offset(safeLeft + h * 0.105, headerY),
      fontSize: h * 0.052,
      color: Colors.white.withValues(alpha: 0.78 * alpha),
      weight: FontWeight.w500,
      align: TextAlign.left,
    );
    _drawText(
      canvas,
      '14:26',
      Offset(safeRight, headerY),
      fontSize: h * 0.052,
      color: Colors.white.withValues(alpha: 0.75 * alpha),
      weight: FontWeight.w600,
      align: TextAlign.right,
    );

    // Track title & artist
    _drawText(
      canvas,
      'Midnight Echoes',
      Offset(safeLeft, h * 0.37),
      fontSize: h * 0.088,
      color: Colors.white.withValues(alpha: 0.96 * alpha),
      weight: FontWeight.bold,
      align: TextAlign.left,
    );
    final double artistFontSize = h * 0.06;
    final TextPainter brandArtistTp = TextPainter(
      text: TextSpan(
        style: TextStyle(
          fontSize: artistFontSize,
          color: Colors.white.withValues(alpha: 0.70 * alpha),
          fontWeight: FontWeight.w500,
        ),
        children: [
          TextSpan(
            text: 'KandaVerso',
            style: KandaVersoText.buildBrandSpanStyle(
              TextStyle(fontSize: artistFontSize),
              onDarkOrHeader: true,
            ),
          ),
          const TextSpan(text: ' Studio'),
        ],
      ),
      textDirection: TextDirection.ltr,
      maxLines: 1,
    )..layout();
    canvas.saveLayer(
      Rect.fromLTWH(
        safeLeft - 4,
        h * 0.49 - brandArtistTp.height,
        brandArtistTp.width + 8,
        brandArtistTp.height * 2,
      ),
      Paint()..color = Colors.white.withValues(alpha: alpha),
    );
    brandArtistTp.paint(
      canvas,
      Offset(safeLeft, h * 0.49 - brandArtistTp.height * 0.5),
    );
    canvas.restore();

    // Scrub bar
    final double barY = h * 0.635;
    final double barH = h * 0.018;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTRB(safeLeft, barY - barH * 0.5, safeRight, barY + barH * 0.5),
        Radius.circular(barH),
      ),
      Paint()..color = Colors.white.withValues(alpha: 0.25 * alpha),
    );
    final double fillX = safeLeft + (safeRight - safeLeft) * frame.songProgress;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTRB(safeLeft, barY - barH * 0.5, fillX, barY + barH * 0.5),
        Radius.circular(barH),
      ),
      Paint()..color = Colors.white.withValues(alpha: 0.9 * alpha),
    );
    canvas.drawCircle(
      Offset(fillX, barY),
      h * 0.022,
      Paint()..color = Colors.white.withValues(alpha: alpha),
    );

    // Transport buttons (Prev / Play / Next)
    final double btnY = h * 0.815;
    final double spacing = (safeRight - safeLeft) * 0.24;
    canvas.drawCircle(
      Offset(safeCenterX - spacing, btnY),
      h * 0.065,
      Paint()..color = Colors.white.withValues(alpha: 0.14 * alpha),
    );
    canvas.drawCircle(
      Offset(safeCenterX, btnY),
      h * 0.088,
      Paint()..color = Colors.white.withValues(alpha: 0.24 * alpha),
    );
    canvas.drawCircle(
      Offset(safeCenterX + spacing, btnY),
      h * 0.065,
      Paint()..color = Colors.white.withValues(alpha: 0.14 * alpha),
    );
    // Mini pause bars inside center play button
    final Paint iconPaint = Paint()
      ..color = Colors.white.withValues(alpha: 0.92 * alpha);
    final double bw = h * 0.018;
    final double bh = h * 0.062;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(
          center: Offset(safeCenterX - bw * 1.1, btnY),
          width: bw,
          height: bh,
        ),
        Radius.circular(bw * 0.4),
      ),
      iconPaint,
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(
          center: Offset(safeCenterX + bw * 1.1, btnY),
          width: bw,
          height: bh,
        ),
        Radius.circular(bw * 0.4),
      ),
      iconPaint,
    );
    // Tiny prev / next arrows
    final Path prevTri = Path()
      ..moveTo(safeCenterX - spacing - h * 0.022, btnY)
      ..lineTo(safeCenterX - spacing + h * 0.018, btnY - h * 0.026)
      ..lineTo(safeCenterX - spacing + h * 0.018, btnY + h * 0.026)
      ..close();
    canvas.drawPath(prevTri, iconPaint);
    final Path nextTri = Path()
      ..moveTo(safeCenterX + spacing + h * 0.022, btnY)
      ..lineTo(safeCenterX + spacing - h * 0.018, btnY - h * 0.026)
      ..lineTo(safeCenterX + spacing - h * 0.018, btnY + h * 0.026)
      ..close();
    canvas.drawPath(nextTri, iconPaint);

    // Subtle bottom grab handle
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(
          center: Offset(safeCenterX, h * 0.945),
          width: w * 0.065,
          height: h * 0.012,
        ),
        Radius.circular(h * 0.006),
      ),
      Paint()..color = Colors.white.withValues(alpha: 0.45 * alpha),
    );
  }

  void _paintAmbientEdgeGlow(
    Canvas canvas,
    Size size,
    double cornerR,
    double alpha,
  ) {
    final Rect full = Offset.zero & size;
    final RRect rr = RRect.fromRectAndRadius(full, Radius.circular(cornerR));
    final List<Color> sweepColors = [
      ...moodColors,
      moodColors.first,
    ];
    final Shader shader = SweepGradient(
      colors: sweepColors,
      transform: GradientRotation(frame.glowRotationRad),
    ).createShader(full);

    final double pulse = frame.isPaused ? 0.72 : (0.90 + 0.22 * frame.beatPulse);
    final List<double> widths = [22.0, 13.0, 6.5, 2.8];
    final List<double> opacities = [0.14, 0.28, 0.52, 0.90];
    for (int i = 0; i < widths.length; i++) {
      final Paint p = Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = widths[i] * pulse
        ..shader = shader
        ..color = Colors.white.withValues(
          alpha: (opacities[i] * alpha).clamp(0.0, 1.0),
        );
      canvas.drawRRect(rr, p);
    }
  }

  void _paintZoneGuides(
    Canvas canvas,
    Size size,
    double safeLeft,
    double safeRight,
    Color accent,
    double alpha,
  ) {
    final double h = size.height;
    final double safeW = safeRight - safeLeft;
    if (frame.highlightCenterZone) {
      final Rect centerRect = Rect.fromLTRB(
        safeLeft + safeW * 0.25,
        h * 0.24,
        safeRight - safeW * 0.25,
        h * 0.82,
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(centerRect, const Radius.circular(14)),
        Paint()..color = Colors.white.withValues(alpha: 0.06 * alpha),
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(centerRect, const Radius.circular(14)),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.0
          ..color = Colors.white.withValues(alpha: 0.18 * alpha),
      );
    }
    if (frame.highlightSideZone != 0) {
      final Rect sideRect = frame.highlightSideZone > 0
          ? Rect.fromLTRB(safeRight - safeW * 0.27, h * 0.20, safeRight, h * 0.84)
          : Rect.fromLTRB(safeLeft, h * 0.20, safeLeft + safeW * 0.27, h * 0.84);
      canvas.drawRRect(
        RRect.fromRectAndRadius(sideRect, const Radius.circular(14)),
        Paint()..color = accent.withValues(alpha: 0.13 * alpha),
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(sideRect, const Radius.circular(14)),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.2
          ..color = accent.withValues(alpha: 0.45 * alpha),
      );
    }
  }

  void _paintKineticLyrics(
    Canvas canvas,
    Size size,
    double safeLeft,
    double safeRight,
    double safeWidth,
    double safeCenterX,
    Color primary,
    Color secondary,
    double alpha,
  ) {
    final double h = size.height;
    // Previous dimmed line
    _drawText(
      canvas,
      'Turn up the rhythm in the dark',
      Offset(safeCenterX, h * 0.34),
      fontSize: h * 0.048,
      color: Colors.white.withValues(alpha: 0.28 * alpha),
      weight: FontWeight.w400,
      align: TextAlign.center,
    );

    // Active word-by-word kinetic line
    final double wordSize = h * 0.095;
    final List<TextPainter> painters = [];
    double totalW = 0.0;
    final double spaceW = h * 0.028;
    for (int i = 0; i < _demoWords.length; i++) {
      final bool isActive = i == frame.activeWordIndex;
      final bool isSung = i < frame.activeWordIndex;
      final Color c = isActive
          ? primary.withValues(alpha: alpha)
          : (isSung
                ? secondary.withValues(alpha: 0.88 * alpha)
                : Colors.white.withValues(alpha: 0.36 * alpha));
      final TextPainter tp = TextPainter(
        text: TextSpan(
          text: _demoWords[i],
          style: TextStyle(
            fontSize: isActive ? wordSize * (1.03 + 0.05 * frame.beatPulse) : wordSize,
            fontWeight: FontWeight.w800,
            color: c,
            shadows: isActive
                ? [
                    Shadow(
                      color: primary.withValues(alpha: 0.65 * alpha),
                      blurRadius: 10,
                    ),
                  ]
                : null,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      painters.add(tp);
      totalW += tp.width + (i == _demoWords.length - 1 ? 0 : spaceW);
    }

    double cursorX = safeCenterX - totalW * 0.5;
    final double centerY = h * 0.51;
    for (int i = 0; i < painters.length; i++) {
      final TextPainter tp = painters[i];
      tp.paint(canvas, Offset(cursorX, centerY - tp.height * 0.5));
      cursorX += tp.width + spaceW;
    }

    // Upcoming dimmed line
    _drawText(
      canvas,
      'Feel every heartbeat come alive',
      Offset(safeCenterX, h * 0.68),
      fontSize: h * 0.048,
      color: Colors.white.withValues(alpha: 0.30 * alpha),
      weight: FontWeight.w400,
      align: TextAlign.center,
    );

    // Subtle bottom grey resolved song footer
    _drawText(
      canvas,
      'Midnight Echoes · lrc.red',
      Offset(safeCenterX, h * 0.91),
      fontSize: h * 0.036,
      color: Colors.white.withValues(alpha: 0.36 * alpha),
      weight: FontWeight.w400,
      align: TextAlign.center,
    );
  }

  void _paintTopRightMinimalX(Canvas canvas, Size size, double alpha) {
    final double cx = size.width * 0.942;
    final double cy = size.height * 0.095;
    final double r = size.height * 0.023;
    final Paint shadow = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeWidth = 2.6
      ..color = Colors.black.withValues(alpha: 0.10 * alpha);
    final Paint fg = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeWidth = 1.7
      ..color = Colors.white.withValues(alpha: 0.17 * alpha);
    canvas.drawLine(Offset(cx - r, cy - r + 1), Offset(cx + r, cy + r + 1), shadow);
    canvas.drawLine(Offset(cx + r, cy - r + 1), Offset(cx - r, cy + r + 1), shadow);
    canvas.drawLine(Offset(cx - r, cy - r), Offset(cx + r, cy + r), fg);
    canvas.drawLine(Offset(cx + r, cy - r), Offset(cx - r, cy + r), fg);
  }

  void _paintBottomCornerTrackIcons(
    Canvas canvas,
    Size size,
    double safeLeft,
    Color accent,
    double alpha,
  ) {
    final double w = size.width;
    final double h = size.height;
    final double cy = h * 0.905;
    final double prevCx = safeLeft + w * 0.035;
    final double nextCx = w * 0.935;
    final double halfW = h * 0.024;
    final double halfH = h * 0.021;

    // Optional soft corner hitbox guide during Stage 6
    if (frame.highlightCornerNav != 0) {
      final Rect box = frame.highlightCornerNav < 0
          ? Rect.fromLTRB(safeLeft - w * 0.01, h * 0.80, safeLeft + w * 0.14, h * 0.985)
          : Rect.fromLTRB(w * 0.81, h * 0.80, w * 0.985, h * 0.985);
      final RRect rr = RRect.fromRectAndRadius(box, const Radius.circular(10));
      canvas.drawRRect(
        rr,
        Paint()..color = accent.withValues(alpha: 0.14 * alpha),
      );
      canvas.drawRRect(
        rr,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.2
          ..color = accent.withValues(alpha: 0.50 * alpha),
      );
    }

    final double prevAlpha =
        ((0.17 + (frame.highlightCornerNav < 0 ? 0.55 * frame.cornerNavBoost + 0.18 : 0.0)) *
                alpha)
            .clamp(0.0, 1.0);
    final double nextAlpha =
        ((0.17 + (frame.highlightCornerNav > 0 ? 0.55 * frame.cornerNavBoost + 0.18 : 0.0)) *
                alpha)
            .clamp(0.0, 1.0);

    final Path prevPath = Path()
      ..moveTo(prevCx - halfW, cy - halfH)
      ..lineTo(prevCx - halfW, cy + halfH)
      ..moveTo(prevCx + halfW, cy - halfH)
      ..lineTo(prevCx - halfW * 0.22, cy)
      ..lineTo(prevCx + halfW, cy + halfH)
      ..close();

    final Path nextPath = Path()
      ..moveTo(nextCx - halfW, cy - halfH)
      ..lineTo(nextCx + halfW * 0.22, cy)
      ..lineTo(nextCx - halfW, cy + halfH)
      ..close()
      ..moveTo(nextCx + halfW, cy - halfH)
      ..lineTo(nextCx + halfW, cy + halfH);

    final Paint fgPrev = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..strokeWidth = 1.6
      ..color = Colors.white.withValues(alpha: prevAlpha);
    final Paint fgNext = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..strokeWidth = 1.6
      ..color = Colors.white.withValues(alpha: nextAlpha);

    canvas.drawPath(prevPath, fgPrev);
    canvas.drawPath(nextPath, fgNext);
  }

  void _paintTopPill(
    Canvas canvas,
    Size size,
    double centerX,
    Color accent,
    double layerAlpha,
  ) {
    final double a = (frame.topPillOpacity * layerAlpha).clamp(0.0, 1.0);
    final double h = size.height;
    final TextPainter tp = TextPainter(
      text: TextSpan(
        text: frame.topPillText,
        style: TextStyle(
          fontSize: h * 0.044,
          fontWeight: FontWeight.bold,
          color: Colors.white.withValues(alpha: 0.95 * a),
          fontFeatures: const [FontFeature.tabularFigures()],
        ),
      ),
      textDirection: TextDirection.ltr,
    )..layout();

    final double pillW = tp.width + h * 0.10;
    final double pillH = h * 0.098;
    final Rect rect = Rect.fromCenter(
      center: Offset(centerX, h * 0.145),
      width: pillW,
      height: pillH,
    );
    final RRect rr = RRect.fromRectAndRadius(rect, Radius.circular(pillH * 0.5));
    canvas.drawRRect(
      rr,
      Paint()..color = const Color(0xD812141A).withValues(alpha: 0.90 * a),
    );
    canvas.drawRRect(
      rr,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = frame.topPillHighlight ? 1.5 : 1.0
        ..color = accent.withValues(
          alpha: (frame.topPillHighlight ? 0.92 : 0.45) * a,
        ),
    );
    tp.paint(
      canvas,
      Offset(rect.center.dx - tp.width * 0.5, rect.center.dy - tp.height * 0.5),
    );
  }

  void _paintCenterPlayPauseFlash(
    Canvas canvas,
    Offset center,
    double radius,
    Color accent,
    double alpha,
    bool showPause,
  ) {
    canvas.drawCircle(
      center,
      radius,
      Paint()..color = Colors.black.withValues(alpha: 0.65 * alpha),
    );
    canvas.drawCircle(
      center,
      radius,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.6
        ..color = accent.withValues(alpha: 0.72 * alpha),
    );
    final Paint iconPaint = Paint()..color = Colors.white.withValues(alpha: alpha);
    if (showPause) {
      final double bw = radius * 0.22;
      final double bh = radius * 0.76;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(
            center: Offset(center.dx - bw * 1.0, center.dy),
            width: bw,
            height: bh,
          ),
          Radius.circular(bw * 0.4),
        ),
        iconPaint,
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(
            center: Offset(center.dx + bw * 1.0, center.dy),
            width: bw,
            height: bh,
          ),
          Radius.circular(bw * 0.4),
        ),
        iconPaint,
      );
    } else {
      final double r = radius * 0.42;
      final Path p = Path()
        ..moveTo(center.dx - r * 0.6, center.dy - r)
        ..lineTo(center.dx + r * 0.95, center.dy)
        ..lineTo(center.dx - r * 0.6, center.dy + r)
        ..close();
      canvas.drawPath(p, iconPaint);
    }
  }

  void _paintDualCamerasAndRings(
    Canvas canvas,
    Size size,
    double cutoutW,
    Color primary,
    Color secondary,
    double lyricsAlpha,
  ) {
    final double h = size.height;
    final double topCx = cutoutW * 0.50;
    final double botCx = cutoutW * 0.50 + size.width * (1.0 / 904.0);
    final double topCy = h * 0.242 + h * (8.0 / 572.0);
    final double botCy = h * 0.758 - h * (11.0 / 572.0);
    final double lensR = cutoutW * 0.34;
    final double ringR = cutoutW * 0.415;

    // 1. Physical dual camera lenses (always visible on hardware Display 1)
    for (final Offset center in [Offset(topCx, topCy), Offset(botCx, botCy)]) {
      canvas.drawCircle(center, lensR, Paint()..color = const Color(0xFF050608));
      canvas.drawCircle(
        center,
        lensR * 0.72,
        Paint()..color = const Color(0xFF101521),
      );
      canvas.drawCircle(
        Offset(center.dx - lensR * 0.24, center.dy - lensR * 0.24),
        lensR * 0.16,
        Paint()..color = Colors.white.withValues(alpha: 0.18),
      );
    }

    // 2. Smart Dual Camera Rings: Top = Song Progress, Bottom = Live Phone Volume
    if (lyricsAlpha <= 0.01) return;
    final double songSweepRad = math.pi * 2.0 * frame.songProgress;
    final double volumeSweepRad = math.pi * 2.0 * frame.volumeLevel;
    _drawSingleProgressRing(
      canvas,
      Offset(topCx, topCy),
      ringR,
      primary,
      songSweepRad,
      lyricsAlpha,
    );
    _drawSingleProgressRing(
      canvas,
      Offset(botCx, botCy),
      ringR,
      secondary,
      volumeSweepRad,
      lyricsAlpha,
    );

    // 3. Stage 2 callout highlight pulse + crisp role tags ("TRACK" / "VOL") on lenses
    if (frame.highlightCameraRings) {
      final double pulseR = ringR + frame.cameraCalloutPulse * (cutoutW * 0.11);
      final double pulseAlpha =
          (1.0 - frame.cameraCalloutPulse) * 0.65 * lyricsAlpha;
      for (final MapEntry<Offset, Color> pair in [
        MapEntry(Offset(topCx, topCy), primary),
        MapEntry(Offset(botCx, botCy), secondary),
      ]) {
        canvas.drawCircle(
          pair.key,
          pulseR,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = 1.8
            ..color = pair.value.withValues(alpha: pulseAlpha),
        );
      }
      _drawText(
        canvas,
        'TIME',
        Offset(topCx, topCy),
        fontSize: h * 0.036,
        color: primary.withValues(alpha: 0.95 * lyricsAlpha),
        weight: FontWeight.w800,
        align: TextAlign.center,
      );
      _drawText(
        canvas,
        'VOL ${(frame.volumeLevel * 100).round()}%',
        Offset(botCx, botCy),
        fontSize: h * 0.034,
        color: secondary.withValues(alpha: 0.95 * lyricsAlpha),
        weight: FontWeight.w800,
        align: TextAlign.center,
      );
    }
  }

  void _drawSingleProgressRing(
    Canvas canvas,
    Offset center,
    double radius,
    Color color,
    double sweepRad,
    double alpha,
  ) {
    final Rect rect = Rect.fromCircle(center: center, radius: radius);
    canvas.drawArc(
      rect,
      0,
      math.pi * 2.0,
      false,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 3.2
        ..color = Colors.white.withValues(alpha: 0.18 * alpha),
    );
    if (sweepRad <= 0.01) return;
    canvas.drawArc(
      rect,
      -math.pi * 0.5,
      sweepRad,
      false,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round
        ..strokeWidth = 7.5
        ..color = color.withValues(alpha: 0.32 * alpha),
    );
    canvas.drawArc(
      rect,
      -math.pi * 0.5,
      sweepRad,
      false,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round
        ..strokeWidth = 3.4
        ..color = color.withValues(alpha: 0.96 * alpha),
    );
  }

  void _drawText(
    Canvas canvas,
    String text,
    Offset anchor, {
    required double fontSize,
    required Color color,
    required FontWeight weight,
    required TextAlign align,
  }) {
    final TextPainter tp = TextPainter(
      text: TextSpan(
        text: text,
        style: TextStyle(fontSize: fontSize, color: color, fontWeight: weight),
      ),
      textDirection: TextDirection.ltr,
      textAlign: align,
      maxLines: 1,
    )..layout();
    double dx = anchor.dx;
    if (align == TextAlign.center) {
      dx -= tp.width * 0.5;
    } else if (align == TextAlign.right) {
      dx -= tp.width;
    }
    tp.paint(canvas, Offset(dx, anchor.dy - tp.height * 0.5));
  }

  @override
  bool shouldRepaint(covariant _Display1ScenePainter oldDelegate) => true;
}

/// Paints the semi-transparent white vector pointing hand, tap ripples,
/// swipe motion trail arcs, and the 280ms radial hold-to-seek charge ring.
class _HandPointerPainter extends CustomPainter {
  final _SimFrame frame;
  final Color accentColor;

  const _HandPointerPainter({required this.frame, required this.accentColor});

  @override
  void paint(Canvas canvas, Size size) {
    final double w = size.width;
    final double h = size.height;

    // 1. Swipe motion trail arc
    if (frame.dragTrailStart != null &&
        frame.dragTrailEnd != null &&
        frame.dragTrailOpacity > 0.01) {
      final Offset p0 = Offset(
        frame.dragTrailStart!.dx * w,
        frame.dragTrailStart!.dy * h,
      );
      final Offset p1 = Offset(
        frame.dragTrailEnd!.dx * w,
        frame.dragTrailEnd!.dy * h,
      );
      final Offset ctrl = Offset(
        (p0.dx + p1.dx) * 0.5,
        math.min(p0.dy, p1.dy) - h * 0.06,
      );
      final Path arc = Path()
        ..moveTo(p0.dx, p0.dy)
        ..quadraticBezierTo(ctrl.dx, ctrl.dy, p1.dx, p1.dy);
      final Paint trailPaint = Paint()
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round
        ..strokeWidth = 3.2
        ..shader = LinearGradient(
          colors: [
            Colors.white.withValues(alpha: 0.0),
            Colors.white.withValues(alpha: 0.78 * frame.dragTrailOpacity),
          ],
        ).createShader(Rect.fromPoints(p0, p1));
      canvas.drawPath(arc, trailPaint);
    }

    // 2. Tap ripple ring at fingertip
    if (frame.tapRippleProgress > 0.005 && frame.tapRippleProgress < 0.995) {
      final Offset center = Offset(
        frame.tapRipplePos.dx * w,
        frame.tapRipplePos.dy * h,
      );
      final double rp = frame.tapRippleProgress;
      final double r = h * (0.03 + 0.10 * rp);
      final double a = (1.0 - rp) * 0.85;
      canvas.drawCircle(
        center,
        r,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2.2
          ..color = Colors.white.withValues(alpha: a),
      );
      canvas.drawCircle(
        center,
        r * 0.55,
        Paint()..color = Colors.white.withValues(alpha: a * 0.25),
      );
    }

    // 3. 280ms radial hold-to-seek charge ring around fingertip
    final Offset tip = Offset(frame.handPos.dx * w, frame.handPos.dy * h);
    if (frame.holdChargeProgress > 0.01) {
      final double pulse = frame.holdAccelerating
          ? (1.0 + 0.10 * math.sin(frame.stageT * math.pi * 16.0))
          : 1.0;
      final double chargeR = h * 0.085 * pulse;
      final Rect ringRect = Rect.fromCircle(center: tip, radius: chargeR);
      canvas.drawArc(
        ringRect,
        0,
        math.pi * 2.0,
        false,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2.4
          ..color = Colors.white.withValues(alpha: 0.22),
      );
      canvas.drawArc(
        ringRect,
        -math.pi * 0.5,
        math.pi * 2.0 * frame.holdChargeProgress,
        false,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeCap = StrokeCap.round
          ..strokeWidth = 3.2
          ..color = frame.holdAccelerating
              ? accentColor.withValues(alpha: 0.95)
              : Colors.white.withValues(alpha: 0.92),
      );
    }

    // 4. Translucent white pointing hand vector Path (fingertip anchored at tip)
    if (frame.handOpacity <= 0.01) return;
    final double s = (h / 180.0) * frame.handScale;
    canvas.save();
    canvas.translate(tip.dx, tip.dy);
    canvas.scale(s, s);

    final Path hand = _buildPointingHandPath();

    // Soft drop shadow so the translucent white hand pops over dark OLED and bright accents
    canvas.save();
    canvas.translate(1.2, 2.2);
    canvas.drawPath(
      hand,
      Paint()
        ..color = Colors.black.withValues(alpha: 0.42 * frame.handOpacity)
        ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 3.0),
    );
    canvas.restore();

    // Soft #D9FFFFFF translucent white fill
    canvas.drawPath(
      hand,
      Paint()
        ..style = PaintingStyle.fill
        ..color = Colors.white.withValues(alpha: 0.85 * frame.handOpacity),
    );

    // Crisp #FFFFFF outline
    canvas.drawPath(
      hand,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.6
        ..strokeJoin = StrokeJoin.round
        ..strokeCap = StrokeCap.round
        ..color = Colors.white.withValues(alpha: 0.98 * frame.handOpacity),
    );

    canvas.restore();
  }

  /// Vector silhouette of an upward-pointing hand whose index fingertip sits at (0, 0).
  Path _buildPointingHandPath() {
    final Path p = Path();
    // Index finger tip centered at (0, 0)
    p.moveTo(-3.2, 2.5);
    p.cubicTo(-3.2, -1.2, 3.2, -1.2, 3.2, 2.5);
    // Down right side of index finger
    p.lineTo(3.4, 15.5);
    // Curled middle finger knuckle
    p.cubicTo(4.0, 12.8, 9.2, 12.8, 9.5, 16.0);
    p.lineTo(9.5, 18.0);
    // Curled ring finger knuckle
    p.cubicTo(10.0, 14.8, 15.0, 14.8, 15.2, 18.2);
    p.lineTo(15.2, 20.5);
    // Curled pinky knuckle
    p.cubicTo(15.6, 17.6, 20.2, 18.0, 20.2, 21.4);
    // Outer palm edge curving down into wrist
    p.lineTo(20.0, 30.5);
    p.cubicTo(19.6, 37.0, 14.5, 41.0, 7.5, 41.0);
    p.lineTo(1.0, 41.0);
    // Inner palm curving out into side thumb
    p.cubicTo(-5.0, 40.8, -9.2, 36.2, -12.6, 30.0);
    p.lineTo(-15.0, 25.4);
    p.cubicTo(-16.5, 22.5, -12.6, 19.6, -10.2, 22.0);
    p.lineTo(-4.0, 27.6);
    // Back up left side of index finger
    p.lineTo(-3.4, 14.0);
    p.close();
    return p;
  }

  @override
  bool shouldRepaint(covariant _HandPointerPainter oldDelegate) => true;
}
