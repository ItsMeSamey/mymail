pkgname=smallthingz.bettermail
pkgver=0.1.0
pkgrel=18
conflicts=(itsmesamey.mymail)
replaces=(itsmesamey.mymail)
pkgdesc='Qt mail client with a shared Rust engine'
arch=(x86_64)
url=https://github.com/SmallThingz/bettermail
license=(Apache-2.0)
depends=(qt6-base qt6-svg kcolorscheme kwallet kconfig libglvnd libgcc libstdc++ glibc hicolor-icon-theme)
makedepends=(cargo cmake)
options=(!debug !lto !strip)

build() {
  cmake -S "$startdir/qt" -B "$srcdir/gui" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX=/usr
  cmake --build "$srcdir/gui"
}

package() {
  # Both the normal CMake build and a verified --repackage stage use
  # these exact release outputs. Keep the sibling core executable and
  # desktop resource paths stable; do not strip already accepted ELFs.
  install -Dm755 "$srcdir/gui/BetterMail" "$pkgdir/usr/bin/BetterMail"
  install -Dm755 "$srcdir/gui/cargo/release/bettermail-core" "$pkgdir/usr/bin/bettermail-core"
  install -Dm644 "$startdir/qt/smallthingz.bettermail.desktop" "$pkgdir/usr/share/applications/smallthingz.bettermail.desktop"
  install -Dm644 "$startdir/android/artwork/launcher-mark.svg" "$pkgdir/usr/share/icons/hicolor/scalable/apps/smallthingz.bettermail.svg"
  install -Dm644 "$startdir/LICENSE" "$pkgdir/usr/share/licenses/$pkgname/LICENSE"
  install -Dm644 "$startdir/NOTICE" "$pkgdir/usr/share/licenses/$pkgname/NOTICE"
}
