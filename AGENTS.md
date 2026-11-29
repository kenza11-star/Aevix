# Aevix agent rules
- Clean-slate native Android editor, original brand/assets/implementation, offline and no monetization. Do not edit old Aevix checkout or overwrite release credentials.
- Use 00_MASTER_PROMPT.txt as task contract; read only the spec relevant to current work after first overview.
- Maintain PROGRESS.md and docs/coverage.csv incrementally. Status values: not_started, implemented, verified, partial, blocked. Verification must point to command/log/fixture.
- Keep output terse; use rg, git diff, targeted reads and incremental tests. Never paste whole files unless asked. No blanket plugin calls or large multi-agent fan-out.
- Root cause first; add regression test; fix minimal relevant code; rerun targeted and impacted integration checks. Never suppress errors to get green.
- No proprietary resource extraction, protection bypass, copied app brand, or unlicensed assets. No user data/secret uploads. No destructive git operation or publish without authorization.
- Test before claiming; never invent results. Preserve known incompatibilities and clear UX messaging.
- Preserve relevant specs under a documented docs/specs location if needed by bundled skills; do not include unrelated user attachments. Resolve spec path relative to repository or task input, not a guessed absolute path.
