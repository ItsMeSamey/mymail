# C178 reader diagnostics

C177's actual held multipart swipe still fails: one passive renderer is visible and committed, with the expected header and menu, but its public WebView URL differs from the committed reader token. The original assertion remains mandatory. A timeout now captures the owned held window and probes the expected HTML, excluded plain MIME branch and origin body, with renderer/commit ownership checked before and after. URL observations contain categories only.

An optional existing QA observer records bounded passive main-frame interception categories on the main thread. It does not change request responses or navigation. Without a QA observer, ordinary rendering does not allocate its handler/counters or inspect request URLs for diagnostics. A future swipe timing fixture with an observer can incur this bounded diagnostic work and must say so.

The opt-in visual fixture adds Activity-local light/dark and 1×/2× configurations on the real home reader, validates the resulting native palette, WebView configuration and direction, and captures the settled neighbor. It preserves the existing account, owned-display and caller checks. The screenshots require direct review; DOM/configuration checks do not establish readable pixels.

The frozen host lane `c178-diagnostic-candidate.7ju35yzp` passed six checks, zero failures/errors/skips, in 106.07 seconds with stable inputs. Patch SHA-256: `ab6300b02c870beff056c8e81e131dbfe98c9aeb96b78404cb83b211968127e6`, based on C177 `c25d263ed152e82ecccec5f6f73f7e9c58617ca8`. Controls cover passive responses, bounded main-thread observations, retirement, existing mutable WebView settings and the ordinary two-navigation passive handoff. The latter is a baseline observation for a separate optimization proposal, not an optimized path.

Independent source council review approved this diagnostic/configuration scope. Android compilation and new physical observations remain pending. C176 and C177 failed/unknown runs remain unchanged. This increment does not fix or qualify the held swipe yet. Personal CM remains C166; the C177 production artifact is staged but not installed. [C177 delivery evidence](../c177-reader/README.md)
