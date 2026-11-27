# C179 encrypted-draft recovery

An initial encrypted draft without decoded attachment metadata could enter the composer and crash while iterating an absent attachment list. Unavailable crypto prompts were also swallowed as successful launches, leaving pending draft saves or readers stuck. Initial drafts now require decoded source metadata, failed prompts cancel retained crypto/decode work and clear pending save state while preserving edits, and retry creates a fresh operation. Deferred inactive-reader prompts remain deferred. No account or provider credentials changed.

The archived baseline `c179-crypto-baseline.n_ky7xc0` reproduced five failures in seven tests (zero errors/skips), including the actual attachment-list NullPointerException; plain-draft and deferred-reader controls passed. Its exact patch SHA-256 was `9644d9a3fdfbbeeb27aad881a168378cc7f8637b0b5f0a8b92f65d961117822e`.

Candidate `c179-crypto-candidate.aaorwcp2` passed 90 tests (compose 43, loader 27, helper 18, reader 2), zero failures/errors/skips, in 159.15 seconds. Every original failing method passed, as did both controls. Before/after inputs matched patch SHA-256 `460117ef53e8ee754e905e4df298a5a92eff97546a931bbfc0ff11268aaf68a4`, based on `c734fb1016f64eb32135eba0aac8609c40779c67`. Independent source and archived-result reviews approved this bounded recovery scope.

These are synthetic host checks. Real provider binding, successful external decryption and physical crypto UI remain unqualified. Personal CM remains the preserving C177 installation; isolated QA is C178. No C179 artifact has been installed.
