import 'package:flutter/material.dart';

/// Renders text where every occurrence of "KandaVerso" automatically receives
/// KandaVerso's signature luminous glow-gradient typography aligned with MRSS's
/// sunrise-lavender glass palette and neon indigo/rose/cyan accents.
class KandaVersoText extends StatelessWidget {
  final String text;
  final TextStyle? style;
  final TextAlign? textAlign;
  final int? maxLines;
  final TextOverflow? overflow;
  final bool onDarkOrHeader;

  const KandaVersoText(
    this.text, {
    super.key,
    this.style,
    this.textAlign,
    this.maxLines,
    this.overflow,
    this.onDarkOrHeader = false,
  });

  static const String brandName = 'KandaVerso';

  /// Rich luminous gradient for light frosted glass surfaces.
  static const List<Color> surfaceGradientColors = [
    Color(0xFF4338CA), // Royal Indigo
    Color(0xFF9333EA), // Electric Violet
    Color(0xFFEC4899), // Neon Rose
    Color(0xFF0891B2), // Electric Cyan
  ];

  /// Radiant prism gradient for sunrise AppBar headers, dark snackbars & OLED backdrops.
  static const List<Color> headerGradientColors = [
    Color(0xFFFFE4F2), // Rose Pearl
    Color(0xFFF0ABFC), // Neon Orchid
    Color(0xFF67E8F9), // Electric Cyan
    Color(0xFFFDE68A), // Champagne Glow
  ];

  static const List<Shadow> surfaceGlowShadows = [
    Shadow(color: Color(0x55A855F7), blurRadius: 10),
    Shadow(color: Color(0x40EC4899), blurRadius: 5),
  ];

  static const List<Shadow> headerGlowShadows = [
    Shadow(color: Color(0xA67C3AED), blurRadius: 12),
    Shadow(color: Color(0x78EC4899), blurRadius: 6),
  ];

  static TextStyle buildBrandSpanStyle(
    TextStyle? base, {
    required bool onDarkOrHeader,
  }) {
    final double fontSize = base?.fontSize ?? 14.0;
    final List<Color> colors =
        onDarkOrHeader ? headerGradientColors : surfaceGradientColors;
    final List<Shadow> shadows =
        onDarkOrHeader ? headerGlowShadows : surfaceGlowShadows;

    final Paint gradientPaint = Paint()
      ..shader = LinearGradient(
        begin: Alignment.centerLeft,
        end: Alignment.centerRight,
        tileMode: TileMode.mirror,
        colors: colors,
      ).createShader(Rect.fromLTWH(0, 0, fontSize * 6.4, fontSize * 1.3));

    return (base ?? const TextStyle()).copyWith(
      color: null,
      foreground: gradientPaint,
      fontWeight: FontWeight.w800,
      letterSpacing: base?.letterSpacing ?? 0.25,
      shadows: shadows,
    );
  }

  @override
  Widget build(BuildContext context) {
    final TextStyle effectiveBase = style ?? DefaultTextStyle.of(context).style;
    final int firstIdx = text.indexOf(brandName);
    if (firstIdx < 0) {
      return Text(
        text,
        style: effectiveBase,
        textAlign: textAlign,
        maxLines: maxLines,
        overflow: overflow,
      );
    }

    // Standalone "KandaVerso" uses ShaderMask for exact bounding-box gradient fit
    if (text == brandName) {
      final List<Color> colors =
          onDarkOrHeader ? headerGradientColors : surfaceGradientColors;
      final List<Shadow> shadows =
          onDarkOrHeader ? headerGlowShadows : surfaceGlowShadows;
      return ShaderMask(
        blendMode: BlendMode.srcIn,
        shaderCallback: (Rect bounds) => LinearGradient(
          begin: Alignment.centerLeft,
          end: Alignment.centerRight,
          colors: colors,
        ).createShader(Offset.zero & bounds.size),
        child: Text(
          brandName,
          textAlign: textAlign,
          maxLines: maxLines,
          overflow: overflow,
          style: effectiveBase.copyWith(
            color: Colors.white,
            fontWeight: FontWeight.w800,
            letterSpacing: effectiveBase.letterSpacing ?? 0.25,
            shadows: shadows,
          ),
        ),
      );
    }

    final List<InlineSpan> spans = <InlineSpan>[];
    final TextStyle brandStyle = buildBrandSpanStyle(
      effectiveBase,
      onDarkOrHeader: onDarkOrHeader,
    );
    int cursor = 0;
    while (cursor < text.length) {
      final int idx = text.indexOf(brandName, cursor);
      if (idx < 0) {
        spans.add(TextSpan(text: text.substring(cursor)));
        break;
      }
      if (idx > cursor) {
        spans.add(TextSpan(text: text.substring(cursor, idx)));
      }
      spans.add(TextSpan(text: brandName, style: brandStyle));
      cursor = idx + brandName.length;
    }

    return Text.rich(
      TextSpan(style: effectiveBase, children: spans),
      textAlign: textAlign,
      maxLines: maxLines,
      overflow: overflow,
    );
  }
}
