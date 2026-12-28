The `termux/termux-app` repository is released under [GPLv3 only](https://www.gnu.org/licenses/gpl-3.0.html) license.

### Exceptions

- [Terminal Emulator for Android](https://github.com/jackpal/Android-Terminal-Emulator) code is used which is released under [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0) license. Check [`terminal-view`](terminal-view) and [`terminal-emulator`](terminal-emulator) libraries.
- Check [`termux-shared/LICENSE.md`](termux-shared/LICENSE.md) for `termux-shared` library related exceptions.

### WizkTerm additions

- [TermuxAm 0.8.1](https://github.com/termux/TermuxAm/tree/v0.8.1) is used under the [Apache License 2.0](https://github.com/termux/TermuxAm/blob/v0.8.1/LICENSE). The helper is built with WizkTerm's application ID.
- The package relocator includes code from [AntiGem](tools/termux-relocate/NOTICE.md), distributed under GPLv3.
- Background power management adapts [WorkPowerPolicy](https://github.com/antigem/antigem/blob/1de089c28782b9ef540c21890d8149dd1f26fc0a/chat-engine/src/main/java/ai/antigem/domain/power/WorkPowerPolicy.kt) and [Android power handling](https://github.com/antigem/antigem/tree/1de089c28782b9ef540c21890d8149dd1f26fc0a/app/src/main/java/ai/antigem/data/power) from AntiGem, copyright 2026 Santosh Kurmi, under GPLv3. WizkTerm uses Java and tracks terminal process groups and app tasks.
