pkgname=itsmesamey.mymail
pkgver=0.1.0
pkgrel=4
pkgdesc='Qt mail client with a shared Rust engine'
arch=(x86_64)
url=https://github.com/ItsMeSamey/MyMail
license=(Apache-2.0)
depends=(qt6-base kcolorscheme gcc-libs glibc)
makedepends=(cargo cmake)
options=(!debug !lto)

build() {
  cmake -S "$startdir/qt" -B "$srcdir/gui" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX=/usr
  cmake --build "$srcdir/gui"
}

package() {
  DESTDIR="$pkgdir" cmake --install "$srcdir/gui"
  install -Dm644 "$startdir/NOTICE" "$pkgdir/usr/share/licenses/$pkgname/NOTICE"
}
