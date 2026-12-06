# Copyright and Attribution

Original author: 弋琉希霅.

Original Android project: <https://github.com/JyutdictEB/Jyutdict-Android>.
The upstream repository was previously addressed as `EcRal5t/Jyutdict-Android`.

This is an unofficial downstream edition maintained by Aigooz:
<https://github.com/Aigooz/Jyutdict-Android>.
Downstream modifications are distributed under the same MIT license. The original
copyright notice and full license are preserved in `LICENSE` and the APK.
This edition is not endorsed by the original author or the dictionary providers.

## Third-Party Content

- 泛粤大典 / Jyutdict: <https://www.jyutdict.org/>, online dictionary API and documentation.
- Stephen Li's Taishanese Dictionary: <https://www.taishandict.com/>, on-demand online entries and recordings.
- 黄剑云《台山方言词典》: supported through user-provided local JSON only; extracted book data and PDFs are not distributed in this public repository or APK.

## Third-Party Software

The Android application resolves these third-party software families through
Gradle. Upstream license texts and notices take precedence over this summary:

- AndroidX libraries (ConstraintLayout, Preference, Lifecycle, ViewPager2, Work,
  and the test libraries): Apache License 2.0.
- Material Components for Android: Apache License 2.0.
- JUnit 4: Eclipse Public License 1.0.
- Robolectric: MIT License.
- CommonMark and the GFM tables extension: BSD 2-Clause License.
- opencc4j: Apache License 2.0.
- jsoup: MIT License.

The authoritative dependency set is the resolved Gradle graph, not this summary.
Before public distribution, maintainers must regenerate
`THIRD_PARTY_NOTICES.txt` from the resolved runtime dependencies and their POM or
upstream license metadata, including the applicable license text and notices.
Do not check a stale generated report into the repository. Deliver the generated
file through a stable link in the release notes or another versioned
source-distribution location. The public updater release intentionally validates
exactly `Yueci-Android-dual-release.apk` and `SHA256SUMS`; do not attach an
unverified third file to that Release. If the notice file is later attached as a
Release asset, extend the same change so that the workflow validates the asset
and includes it in the checksum manifest. If the notice file cannot be produced,
the release notes must identify that gap and the release must not claim complete
third-party notice compliance.

Existing upstream documentation and images retain their original attribution.

The MIT license covers this project's software, not ownership or redistribution
rights to dictionary databases, book extracts, site content, audio, trademarks,
or other third-party material. A publicly reachable URL is not a license to mirror
its contents. Obtain permission before redistributing such material. User imports
remain on the user's device and are not uploaded by the import feature.
