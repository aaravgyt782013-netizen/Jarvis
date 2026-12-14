import 'package:flutter/material.dart';

/// DOOM design system — fresh dark cyber-clean theme with cyan accents.
class AppTheme {
  AppTheme._();

  // Neutral palette
  static const slate50 = Color(0xFFF7F8FA);
  static const slate100 = Color(0xFFECEFF3);
  static const slate200 = Color(0xFFD9DFE7);
  static const slate300 = Color(0xFFB8C4D3);
  static const slate400 = Color(0xFF8A97A8);
  static const slate500 = Color(0xFF66758A);
  static const slate600 = Color(0xFF4A5A70);
  static const slate700 = Color(0xFF2C3A4D);
  static const slate800 = Color(0xFF172131);
  static const slate900 = Color(0xFF0E1724);
  static const slate950 = Color(0xFF070B12);

  // Brand accents
  static const indigo = Color(0xFF00D4D4);
  static const indigoLight = Color(0xFF5CF2E8);
  static const success = Color(0xFF3DDC97);
  static const danger = Color(0xFFFF5C7A);
  static const warning = Color(0xFFFFC857);

  static ThemeData dark() {
    final scheme = ColorScheme.fromSeed(
      seedColor: indigo,
      brightness: Brightness.dark,
      surface: const Color(0xFF0B121C),
    ).copyWith(
      primary: indigoLight,
      onPrimary: Colors.black,
      secondary: const Color(0xFF7C8CFF),
      surface: const Color(0xFF0B121C),
      surfaceContainerHighest: const Color(0xFF162233),
      onSurface: const Color(0xFFF2F6FA),
      onSurfaceVariant: const Color(0xFF9AA8B8),
      outline: const Color(0xFF263446),
      error: danger,
    );
    return _base(scheme).copyWith(
      scaffoldBackgroundColor: const Color(0xFF05080D),
      cardColor: const Color(0xFF0D1520),
    );
  }

  static ThemeData light() {
    final scheme = ColorScheme.fromSeed(
      seedColor: const Color(0xFF00A8A8),
      brightness: Brightness.light,
      surface: slate50,
    ).copyWith(
      primary: const Color(0xFF008B8B),
      surface: slate50,
      surfaceContainerHighest: Colors.white,
      onSurface: slate900,
      onSurfaceVariant: slate600,
      outline: slate300,
    );
    return _base(scheme).copyWith(
      scaffoldBackgroundColor: const Color(0xFFF4F7FA),
      cardColor: Colors.white,
    );
  }

  static ThemeData _base(ColorScheme scheme) {
    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      appBarTheme: AppBarTheme(
        centerTitle: false,
        elevation: 0,
        scrolledUnderElevation: 0,
        backgroundColor: Colors.transparent,
        foregroundColor: scheme.onSurface,
        titleTextStyle: TextStyle(
          color: scheme.onSurface,
          fontSize: 20,
          fontWeight: FontWeight.w800,
          letterSpacing: -0.2,
        ),
      ),
      cardTheme: CardThemeData(
        elevation: 0,
        margin: EdgeInsets.zero,
        color: scheme.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(20),
          side: BorderSide(color: scheme.outline.withValues(alpha: 0.35)),
        ),
      ),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: scheme.surfaceContainerHighest.withValues(alpha: 0.7),
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(16),
          borderSide: BorderSide.none,
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(16),
          borderSide: BorderSide(color: scheme.outline.withValues(alpha: 0.35)),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(16),
          borderSide: BorderSide(color: scheme.primary, width: 1.4),
        ),
        contentPadding:
            const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          shape:
              RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 14),
          textStyle: const TextStyle(fontWeight: FontWeight.w700),
        ),
      ),
      chipTheme: ChipThemeData(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
        side: BorderSide(color: scheme.outline.withValues(alpha: 0.35)),
      ),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
      ),
      dividerTheme: DividerThemeData(
        color: scheme.outline.withValues(alpha: 0.25),
        thickness: 1,
      ),
      navigationBarTheme: NavigationBarThemeData(
        backgroundColor: scheme.surface,
        indicatorColor: scheme.primary.withValues(alpha: 0.16),
        labelTextStyle: WidgetStatePropertyAll(
          TextStyle(fontSize: 12, fontWeight: FontWeight.w600, color: scheme.onSurfaceVariant),
        ),
      ),
    );
  }
}
