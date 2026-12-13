# Juno-Inspired Chat Interface for Mealsy Android

Date: 2026-12-13
Branch: `feat/coaching-context-limits`

## Goal

Redesign Mealsy's Android chat screen (`ChatScreen`, `ChatInputBar`, and shared `:core:ui` chat primitives) to adopt Juno's airy, conversational chat UX while staying 100% inside Mealsy's design system (`MealsyColors`, `MealsyType`/Geist, `MealsyShapes`, 8dp grid, no shadows, no pure black/white, exactly one olive status element per screen).

## Design Decisions

1. **Palette & Design System**: Keep Mealsy's warm cream (`canvas`), beige (`surface`), olive (`olive` / `userBubble`), ink (`ink`), and Geist typography in both light and dark modes.
2. **Header & Navigation**: Focused on Chat (no slide-out sidebar drawer). Centered floating capsule pill (`surface` fill, `hairline` border, `MealsyShapes.pill`) with `Olli` (`OlliSize.Header`), an `8.dp` live status dot (`colors.olive` online — the screen's single olive element — or `colors.inactive` offline), and `"Olli"`. Circular `44.dp` close (`×`) button on the right returning to Home, balanced by a `44.dp` spacer on the left.
3. **Tailed Chat Bubbles & Mini Olli Anchor**:
   - Upgrade `:core:ui` `ChatBubble` with a custom `ChatBubbleShape` (`20.dp` rounded corners, optional `7.dp` curved bottom-start/bottom-end tail when `showTail = true`, tighter `8.dp` inner corners for stacked runs, and a content-lambda overload for `MarkdownText`).
   - User messages: right-aligned `userBubble` with `userBubbleText`, max `78%` width.
   - Coach messages: left-aligned `surface` bubbles with `ink` `MarkdownText`, max `80%` width, inset by a `32.dp` left gutter (`26.dp` `OlliSize.Bubble` + `6.dp` gap). Mini Olli anchors at `Alignment.BottomStart` beside the last bubble of each consecutive coach run and beside `TypingIndicator`.
   - `splitCoachBubbles(text)`: splits plain 2–3 paragraph conversational replies (blank-line separated, without lists/headings/code blocks/tables) into stacked bubbles (`4.dp` gap); keeps structured markdown replies in one bubble. Macro `TagChip`s attach to the last bubble; thumbs up/down feedback sits beneath the last bubble aligned with the bubble body.
   - Tap-to-reveal timestamps: hidden by default; tapping a user, photo, or coach bubble toggles its `hh:mm a` tabular timestamp via `AnimatedVisibility`.
   - Active/Swapping `ConfirmCardView` remains full-width inline; `CardState.Logged` renders as a tailed coach bubble with mini Olli.
4. **Single-Row Floating Pill Composer (`ChatInputBar`)**:
   - Floating `RoundedCornerShape(28.dp)` pill (`surface` fill, `hairline` border darkening to `ink` on focus/active).
   - Left `+` button opens a compact attachment menu (`Take photo` / `Choose from library`).
   - Middle expandable `BasicTextField` (`"Message Olli…"` placeholder, up to 6 lines).
   - Right CTA: `ink` pill button with waveform glyph + `"Talk"` (`canvas` text/icon) when idle (`Mic` / `MicUnavailable`), morphing smoothly to a `40.dp` circular `ink` Send arrow button when text or a photo is ready (`Send`), and recording mode showing terracotta discard + pulsing dot + tabular timer + live waveform + circular finish button inside the same pill.

## Verification

- Unit tests: `splitCoachBubbles`, `ComposerLogicTest`.
- Golden tests (`recordRoborazziDebug` + `verifyRoborazziDebug`): `:core:ui` (`ComponentsGoldenTest`) and `:app` (`ChatScreenGoldenTest`, `ChatInputBarGoldenTest`) in light & dark themes.
- Live visual inspection on connected Pixel 9 in both light and dark themes.
