import 'package:flutter/material.dart';

/// DOOM design system — Dr. Doom / Latverian monarch aesthetic.
/// Palette: cloak green, gunmetal armor, gold trim, emerald energy.
class AppTheme {
  AppTheme._();

  // Core Dr. Doom palette
  static const doomGreen = Color(0xFF1F8F5F);
  static const doomGreenBright = Color(0xFF5BE3A1);
  static const doomGreenDeep = Color(0xFF0E3B2C);
  static const doomGold = Color(0xFFD4AF37);
  static const doomGoldSoft = Color(0xFFE6C86E);
  static const doomSteel = Color(0xFF9AA6B2);
  static const doomSteelDark = Color(0xFF3A434D);
  static const doomBg = Color(0xFF070B0A);
  static const doomSurface = Color(0xFF0F1715);
  static const doomSurface2 = Color(0xFF16211D);
  static const doomCard = Color(0xFF121B18);
  static const doomText = Color(0xFFF2F5F3);
  static const doomTextMuted = Color(0xFF9AA7A1);
  static const doomDanger = Color(0xFFFF5C6C);
  static const doomSuccess = Color(0xFF5BE3A1);

  // Legacy names kept for compatibility with existing widgets.
  static const slate50 = Color(0xFFF4F7F5);
  static const slate100 = Color(0xFFE7ECE9);
  static const slate200 = Color(0xFFCFD8D3);
  static const slate300 = Color(0xFFAAB8B0);
  static const slate400 = Color(0xFF82938A);
  static const slate500 = Color(0xFF64756D);
  static const slate600 = Color(0xFF4A5A53);
  static const slate700 = Color(0xFF2E3A35);
  static const slate800 = Color(0xFF1A2521);
  static const slate900 = Color(0xFF101816);
  static const slate950 = Color(0xFF070B0A);

  static const indigo = doomGreen;
  static const indigoLight = doomGreenBright;
  static const success = doomSuccess;
  static const danger = doomDanger;
  static const warning = Color(0xFFE6C86E);

  static ThemeData dark() {
    final scheme = ColorScheme.fromSeed(
      seedColor: doomGreen,
      brightness: Brightness.dark,
      surface: doomSurface,
    ).copyWith(
      primary: doomGreenBright,
      onPrimary: const Color(0xFF062016),
      primaryContainer: doomGreenDeep,
      onPrimaryContainer: doomGreenBright,
      secondary: doomGold,
      onSecondary: const Color(0xFF1A1400),
      secondaryContainer: const Color(0xFF3A2F0A),
      onSecondaryContainer: doomGoldSoft,
      tertiary: doomSteel,
      surface: doomSurface,
      surfaceContainerHighest: doomSurface2,
      onSurface: doomText,
      onSurfaceVariant: doomTextMuted,
      outline: const Color(0xFF2A3A34),
      outlineVariant: const Color(0xFF1E2B27),
      error: doomDanger,
      onError: Colors.white,
    );
    return _base(scheme).copyWith(
      scaffoldBackgroundColor: doomBg,
      cardColor: doomCard,
      dialogTheme: DialogThemeData(
        backgroundColor: doomCard,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(24),
          side: const BorderSide(color: Color(0xFF2A3A34)),
        ),
      ),
    );
  }

  static ThemeData light() {
    final scheme = ColorScheme.fromSeed(
      seedColor: const Color(0xFF1F7A55),
      brightness: Brightness.light,
      surface: const Color(0xFFF5F8F6),
    ).copyWith(
      primary: const Color(0xFF1A6A4A),
      secondary: const Color(0xFF8A6A12),
      surface: const Color(0xFFF5F8F6),
      surfaceContainerHighest: Colors.white,
      onSurface: const Color(0xFF121A17),
      onSurfaceVariant: const Color(0xFF4C5A54),
      outline: const Color(0xFFCAD5CF),
    );
    return _base(scheme).copyWith(
      scaffoldBackgroundColor: const Color(0xFFEEF3F0),
      cardColor: Colors.white,
    );
  }

  static ThemeData _base(ColorScheme scheme) {
    final isDark = scheme.brightness == Brightness.dark;
    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      fontFamily: null,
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
          letterSpacing: 0.4,
        ),
      ),
      cardTheme: CardThemeData(
        elevation: 0,
        margin: EdgeInsets.zero,
        color: isDark ? doomCard : Colors.white,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(20),
          side: BorderSide(
            color: isDark ? const Color(0xFF263531) : scheme.outline.withValues(alpha: 0.4),
          ),
        ),
      ),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: isDark ? const Color(0xFF121D19) : Colors.white,
        hintStyle: TextStyle(color: scheme.onSurfaceVariant.withValues(alpha: 0.75)),
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(16),
          borderSide: BorderSide.none,
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(16),
          borderSide: BorderSide(color: scheme.outline.withValues(alpha: 0.45)),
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
          backgroundColor: scheme.primary,
          foregroundColor: scheme.onPrimary,
          shape:
              RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 14),
          textStyle: const TextStyle(fontWeight: FontWeight.w800, letterSpacing: 0.3),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          foregroundColor: scheme.primary,
          side: BorderSide(color: scheme.primary.withValues(alpha: 0.5)),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 14),
        ),
      ),
      chipTheme: ChipThemeData(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
        side: BorderSide(color: scheme.outline.withValues(alpha: 0.35)),
        backgroundColor: isDark ? const Color(0xFF15201C) : null,
        labelStyle: TextStyle(color: scheme.onSurface, fontWeight: FontWeight.w600),
      ),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        backgroundColor: isDark ? const Color(0xFF182420) : null,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
      ),
      dividerTheme: DividerThemeData(
        color: scheme.outline.withValues(alpha: 0.25),
        thickness: 1,
      ),
      navigationBarTheme: NavigationBarThemeData(
        backgroundColor: isDark ? const Color(0xFF0C1311) : scheme.surface,
        indicatorColor: scheme.primary.withValues(alpha: 0.18),
        iconTheme: WidgetStateProperty.resolveWith((states) {
          final selected = states.contains(WidgetState.selected);
          return IconThemeData(color: selected ? scheme.primary : scheme.onSurfaceVariant);
        }),
        labelTextStyle: WidgetStatePropertyAll(
          TextStyle(fontSize: 12, fontWeight: FontWeight.w700, color: scheme.onSurfaceVariant),
        ),
      ),
      floatingActionButtonTheme: FloatingActionButtonThemeData(
        backgroundColor: scheme.primary,
        foregroundColor: scheme.onPrimary,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
      ),
      listTileTheme: ListTileThemeData(
        iconColor: scheme.primary,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
      ),
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.selected)) return scheme.primary;
          return scheme.onSurfaceVariant;
        }),
        trackColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.selected)) return scheme.primary.withValues(alpha: 0.35);
          return scheme.outline.withValues(alpha: 0.3);
        }),
      ),
    );
  }
}
