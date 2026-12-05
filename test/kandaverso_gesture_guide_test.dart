import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mrss/kandaverso_gesture_guide.dart';

void main() {
  testWidgets(
    'KandaVersoGestureGuideSheet renders all 7 stages cleanly and switches on step taps',
    (WidgetTester tester) async {
      await tester.pumpWidget(
        const MaterialApp(
          home: Scaffold(
            body: KandaVersoGestureGuideSheet(
              moodColors: [
                Color(0xFFFF2E93),
                Color(0xFFFF6EC7),
                Color(0xFF00F0FF),
              ],
              moodLabel: 'Neon Impact',
            ),
          ),
        ),
      );

      // Initial stage 1 renders cleanly
      await tester.pump(const Duration(milliseconds: 500));
      expect(find.text('KandaVerso Gesture Guide'), findsOneWidget);
      expect(find.text('Neon Impact'), findsOneWidget);
      expect(find.text('1. Open KandaVerso'), findsOneWidget);
      expect(tester.takeException(), isNull);

      // Pump smoothly across all 7 stages (4s per stage) and verify stage titles & zero exceptions
      const expectedTitles = <String>[
        '1. Open KandaVerso',
        '2. Smart Dual Camera Rings',
        '3. Tap Center to Play / Pause',
        '4. Swipe to Sync & Tap Pill to Reset',
        '5. Hold Left / Right Edges to Seek',
        '6. Tap Bottom Corners for Prev / Next',
        '7. Tap Top-Right × to Exit',
      ];

      for (int i = 0; i < expectedTitles.length; i++) {
        final Finder chip = find.byKey(ValueKey<String>('kv_guide_step_$i'));
        await tester.ensureVisible(chip);
        await tester.tap(chip);
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 350));
        expect(find.text(expectedTitles[i]), findsOneWidget);
        // Pump mid-stage animation frames (tap, drag trail, hold charge ring, corner skip, exit fade)
        await tester.pump(const Duration(milliseconds: 1400));
        await tester.pump(const Duration(milliseconds: 1400));
        expect(tester.takeException(), isNull);
      }

      // Verify Play/Pause toggle and Next/Previous buttons work cleanly
      await tester.tap(find.byKey(const ValueKey<String>('kv_guide_play_pause')));
      await tester.pump();
      expect(find.byIcon(Icons.play_arrow_rounded), findsOneWidget);

      await tester.tap(find.byKey(const ValueKey<String>('kv_guide_next')));
      await tester.pump(const Duration(milliseconds: 300));
      expect(find.text('1. Open KandaVerso'), findsOneWidget);

      await tester.tap(find.byKey(const ValueKey<String>('kv_guide_prev')));
      await tester.pump(const Duration(milliseconds: 300));
      expect(find.text('7. Tap Top-Right × to Exit'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'KandaVersoGestureGuideSheet honors reduced motion (disableAnimations=true)',
    (WidgetTester tester) async {
      await tester.pumpWidget(
        const MediaQuery(
          data: MediaQueryData(disableAnimations: true),
          child: MaterialApp(
            home: Scaffold(body: KandaVersoGestureGuideSheet()),
          ),
        ),
      );

      await tester.pump();
      expect(find.text('1. Open KandaVerso'), findsOneWidget);
      final Finder nextBtn = find.byKey(const ValueKey<String>('kv_guide_next'));
      await tester.ensureVisible(nextBtn);
      await tester.tap(nextBtn);
      await tester.pump();
      expect(find.text('2. Smart Dual Camera Rings'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );
}
