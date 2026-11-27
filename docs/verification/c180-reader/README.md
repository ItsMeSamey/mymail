# C180 passive reader document response

The C178 held swipe rendered Android's `ERR_INVALID_RESPONSE` page instead of the message. Chromium supplies a fixed empty metadata URL for this inline load and carries the HTML separately. The passive interceptor had returned an empty response for that main-frame request.

The current passive client now serves only its own successfully projected, policy-bearing HTML for that exact metadata request on its renderer. Encoding runs on the interception worker. Each response has an independent stream and `Cache-Control: no-store`; commit or retirement clears the bound document. Repeated requests cannot consume a one-shot allowance. Other requests remain blocked. An unprojectable passive body takes the existing native preview before navigation; selected loading keeps its existing fallback.

## Observed regression and host result

The original payload hypothesis run `c180-inline-baseline.07cqz29c` remains archived: three tests, one assertion failure, zero errors/skips, 73.49 seconds, stable patch `83d59093253b35bbbbf27182027baf2e2260809912ef07444942b90a92d129bd`. Chromium source and the physical empty-URL observation then identified the metadata request actually involved.

The corrected baseline `c180-inline-baseline.2vbt_dbo` reproduced the absent body for that exact request (PressedPlainNavigationTest line 110): three tests, one failure, zero errors/skips, 262.64 seconds including the fresh UI compile. Its stable patch was `83396a64254cdb9e5f852bb5eb2d19783f39c6b3fbdaf1e856a0fae7c56af173`.

Candidate `c180-inline-candidate.ag51l30j` passed 68 checks: 60 reader lifecycle, five WebView and three plain-navigation tests, zero failures/errors/skips or reported uncaught exceptions, 124.85 seconds. Input and after-run patch SHA-256 matched `8af885b7aecf4c14c4e6c575a9427c7fdbd9e4e7bf21d218a79a703608a09f12`, based on `95304da212a4a9c26dd6ae7a1c6dd2c56b61d3df`. Independent source and archived-result reviews approved packaging. These host tests do not execute a real Chromium renderer.

The revised physical fixture requires exact held body text with excluded alternative/origin text absent, current renderer and commit ownership, stable geometry and a served-response witness. It checks cancelled and retried multipart gestures and a fresh selected reader. Plain routes may still prove a native fallback; such a result is not proof of a passive WebView body. The original failed C178 run remains unchanged. The Android fixture still needs compilation and actual rendered qualification.

## Shared UI and delivery state

The latest observed published UI revision is `5fd1733a2bd89a6ec9d734d521c7effb2dbc628c`, tree `bba547639e211fd68d4530265e43609b3e348b74`. All 1,274 source inputs matched Git and the separate revision cache. The sole upstream delta adds Gallery Heal icon styling; Mail/Reverb code and licensed bytes are unchanged. Email's exact manifest SHA-256 is `3403612f3cb971454b2238f55f2c4ae5e30e194ec5a450c5fcafa988edbb6f23`.

Personal CM remains the preserving C177 installation; isolated QA remains C178. C180 packaging, physical rendering and delivery are pending. Normal-speed transitions, production latency and private-provider flows remain unqualified. No real messages were sent or private provider material accessed.

## Actual C180 device observations

The optimized QA pair built in `c180-reader-qa.qavMDtqE` (4m05s), with stable inputs, matching QA certificate, absent INTERNET permission, 16 KiB alignment and reader ABI checks. Target: 13,659,920 bytes, SHA-256 `a9b433e970f09b5a9374f60afe802cc6091a6d8337f246cc296093363508295f`; runner: 9,255,172 bytes, SHA-256 `619759db341831cad303eaa3b86cf35e3087eddb620505409e5c59d84c3a51f6`. Native uploads, preserving replacements and independent readback matched. Personal C177 remained unchanged.

The first target attempt stopped before Package Manager because the coordinator omitted the receipt directory. Its original failure and empty drain are retained. Source ordering and an independent identical installed baseline confirmed no replacement occurred. The task directory was created and the corrected replacement completed.

Multipart `d372fc0b2380ee68` is UNQUALIFIED. One inline response was served, none blocked, and public URL equaled the current commit token. The provider retained a data alias as originalUrl. The fixture wrongly required originalUrl to equal the token too and stopped before probing the body. Transcript: 7,051 bytes, SHA-256 `08beb507d63c6300e48bec29c33c67f64c4942ae7786ce07ffc4b9a42cdf2bd1`. Display 364 released; 83 frames, 17 inputs, zero escapes/lingering QA, caller unchanged.

Light/2×-text/LTR run `3dbc61a12c382cbb` PASSED actual content, held/settled geometry, image-consent ownership and Back with same-renderer fresh-document handoff. Display 365 released after 148 frames and 20 inputs, zero escapes/lingering QA, caller unchanged. Activity configuration restored; application/system remained `(0.9, 32, en-AU)`. Animations remained 0.5×. Transcript: 5,475 bytes, SHA-256 `36c8c9d7f7237b20d21196c5423402d719122077b6c00b1e8ca469c5aed3bdf6`.

Native image/download tools retrieved the 720×1008 light/2× captures: header `3736775881bf06eedc2c80ec90c43b69c8ee3ad7167a31ca1324afb5159d8b2f`, held `be1911248a0b90484ebdbd685f179954cefa1844412e42347aa68bf6d2ee6ef7`, settled `1768f19187ac0f89fd938c0f74dae69036285e82c74c7b61d7622dccc2b75ccc`. Coordinator and independent visual review confirm a rendered body, 32-pixel gutter, continuous grain, naked subject and distinct right-side star. A visible metadata inconsistency remains: the held neighbor shows sender text where the settled page shows its recipient. Static evidence does not qualify animation smoothness, focus order, other themes/RTL or production latency.
