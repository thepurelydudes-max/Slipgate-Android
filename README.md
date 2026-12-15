# Slipgate Android — direct port preview

Experimental Android adaptation of the original Slipgate 1.9.1 source tag, not another Android VPN application. The original source includes Windows strategies, artwork, host lists, and the original strategy test controller. This branch is separate from main until validated.

## Real original engine
Windows winws uses WinDivert. Android/Linux counterpart nfqws is from the SAME original engine family (bol-van/zapret), not ByeDPI, sing-box, or an Android fork. Official Android ARM64 binary v72.13 is obtained from its pinned official release and checksum verified in CI. The original Windows bundle contains winws generation 1 strategies even though the release notes mention Zapret2; this preview ports that generation only. The original binary cannot execute on Android.

The adapter converts actual original BAT arguments, preserves domain/IP lists and original binary payloads, and replaces the Windows-specific capture filters with temporary IPv4 NFQUEUE rules. Extra game-filter groups are disabled. The engine validates flags with --dry-run before adding its own chains. The root script cleans only its own chains; queue bypass is fail-open. **ROOT and kernel NFQUEUE support are required for real packet-level operation.** No root is requested automatically; user must initiate it. A rooted device must still be tested; firmware compatibility is unknown. The native engine is not rewritten or simulated.

## No ROOT
DNS/Hosts only, using the existing Android VpnService in DNS-only mode. No full traffic relay or claim of no-root DPI bypass in this preview. Real geo-blocks may need trusted external DNS/SNI infrastructure not supplied by this application. No automatic external proxy. DoH, Telegram WS, IPv6 packet filtering, actual Zapret2 Lua profiles and the complete original Electron UI are NOT ported yet.

## UI and testing
Mobile layout adapted from original home/power/status design with original artwork, navigation, original strategy list, DNS/Hosts and logs. Not a byte-for-byte React renderer. Test workflow adapted from original zapret-tester.ts: baseline, each compatible strategy, repeat promising profiles, report improvements and regressions. Requires root and tests only HTTPS content reachability; not video playback or account access. No profile is reported successful merely because the engine starts.

## Sources and licenses
Original: https://github.com/tenstepsbeforedecay/Slipgate/tree/1.9.1 (GPL-3.0). Original COPYRIGHT, THIRD-PARTY-NOTICES and LICENSE are included in APK assets, alongside original BAT strategies. Original engine source: https://github.com/bol-van/zapret/tree/v72.13 and release archive https://github.com/bol-van/zapret/releases/tag/v72.13 (see engine's LICENSE.txt). Adaptation source here under GPL-3.0. No other Android VPN implementation used.

Build with GitHub Actions. This is a preview and not a proven full replacement for Windows Slipgate. No real device test has been performed.
